package com.dawncourse.feature.widget

import androidx.annotation.StringRes
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.ActiveTimetableContext
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.repository.CourseCalendarRepository
import com.dawncourse.core.domain.repository.CourseRepository
import com.dawncourse.core.domain.repository.SettingsRepository
import com.dawncourse.core.domain.repository.TimetableProfileRepository
import com.dawncourse.core.domain.usecase.effectiveTeachingWeekCount
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Widget 渲染前由 Repository 构建出的真实时间线数据。 */
data class WidgetTimeline(
    /** 构建时确认的活动课表身份，供 Surface 防止把旧课表时间线误当作当前结果。 */
    val profileId: Long?,
    val displayCourses: List<Course>,
    val today: LocalDate,
    val currentWeek: Int,
    val sectionTimes: List<SectionTime>,
    val emptyMessage: WidgetEmptyMessage?,
    val isBeforeSemesterStart: Boolean,
    val nextUpdateMillis: Long?,
    val sourceCourseCount: Int,
    /** 课次原始日期随课程 ID 保存，供桌面详情入口校验。 */
    internal val rows: List<WidgetCourseRow> = displayCourses.map { WidgetCourseRow(it, today) },
    internal val profileName: String? = null,
    internal val resolvedAtMillis: Long? = null,
    internal val semesterId: Long? = null,
    /** 保持实例用途的顺序与范围，一项对应一条 [rows]。 */
    val displayItems: List<WidgetCourseItem> = emptyList(),
    /** 本地今天尚未结束的课次，包含昨夜开始且仍在进行中的课次。 */
    val todayItems: List<WidgetCourseItem> = emptyList(),
    /** 明日真实课次，补课和改课携带原始课次身份。 */
    val tomorrowItems: List<WidgetCourseItem> = emptyList(),
    val tomorrowDate: LocalDate = today.plusDays(1),
    /** 明日适用教学周；无有效教学周时为 0。 */
    val tomorrowWeek: Int = currentWeek,
    /** 今日有课且已全部结束，或当地已到 20:00 且无剩余课次。 */
    val isTodayFinished: Boolean = false,
    /** 归属今天实际日期的总课次，包含已结束课次。 */
    val todayCourseCount: Int = 0,
    /** 归属明天实际日期的总课次。 */
    val tomorrowCourseCount: Int = 0,
)

/** 空态只携带文案类型与参数，由 Glance 按当前语言解析。 */
sealed interface WidgetEmptyMessage {
    data class Label(@StringRes val resId: Int) : WidgetEmptyMessage
    data class DaysUntilSemesterStart(val days: Long) : WidgetEmptyMessage
}

/**
 * Widget 的生产数据构建链路。
 *
 * 该类集中承载 Hilt -> Repository -> Room Flow 的读取和当天课程筛选；[DawnWidget]
 * 与 benchmark-only Provider 都调用这一实现，避免测试侧复制 Widget 算法。
 */
@Singleton
class WidgetTimelineBuilder @Inject constructor(
    private val courseRepository: CourseRepository,
    private val timetableProfileRepository: TimetableProfileRepository,
    private val settingsRepository: SettingsRepository,
    private val calendarRepository: CourseCalendarRepository,
) {
    suspend fun build(
        today: LocalDate = LocalDate.now(),
        now: LocalTime = LocalTime.now()
    ): WidgetTimeline {
        val zone = ZoneId.systemDefault()
        return build(WidgetBinding(), today.atTime(now).atZone(zone).toInstant(), zone)
    }

    /** 固定实例只读取目标课表自己的活动学期。 */
    internal suspend fun build(
        binding: WidgetBinding,
        now: Instant,
        zone: ZoneId,
    ): WidgetTimeline = withContext(Dispatchers.IO) {
        // 读取课程期间可能切换 Profile；只重试一次，第二次仍变化时安全降级为空，
        // 绝不把旧 Profile 的课程绘制到新 Profile 的 Widget 上。
        val first = buildOnce(binding, now, zone)
        if (isStillCurrent(binding, first.contextKey)) return@withContext first.timeline
        val second = buildOnce(binding, now, zone)
        if (isStillCurrent(binding, second.contextKey)) {
            second.timeline
        } else {
            val latest = readContext(binding)
            second.timeline.copy(
                profileId = latest?.profile?.id,
                displayCourses = emptyList(),
                rows = emptyList(),
                displayItems = emptyList(),
                todayItems = emptyList(),
                tomorrowItems = emptyList(),
                tomorrowWeek = 0,
                isTodayFinished = false,
                todayCourseCount = 0,
                tomorrowCourseCount = 0,
                profileName = latest?.profile?.name,
                semesterId = latest?.semester?.id,
                emptyMessage = WidgetEmptyMessage.Label(R.string.widget_empty_switching),
                nextUpdateMillis = null,
                sourceCourseCount = 0
            )
        }
    }

    /** 单次读取必须由 [build] 在完成后复核活动上下文。 */
    private suspend fun buildOnce(
        binding: WidgetBinding,
        now: Instant,
        zone: ZoneId,
    ): WidgetTimelineAttempt {
        val today = now.atZone(zone).toLocalDate()
        // Profile 与其活动学期由领域层在同一选择锁内解析，禁止分别读取旧选择状态。
        val activeContext = readContext(binding)
        val semester = activeContext?.semester
        val settings = settingsRepository.settings.first()
        val sectionTimes = settings.sectionTimes
        val policy = semester?.let { calendarRepository.observePolicy(it.id).first() }
        val courseZone = policy?.resolveZone(zone) ?: zone
        val termStartDate = semester?.let {
            Instant.ofEpochMilli(it.startDate)
                .atZone(courseZone)
                .toLocalDate()
        }
        val daysUntilSemesterStart = termStartDate
            ?.takeIf { startDate -> today.isBefore(startDate) }
            ?.let { startDate -> ChronoUnit.DAYS.between(today, startDate) }
        val isBeforeSemesterStart = daysUntilSemesterStart != null
        val currentWeek = widgetTeachingWeek(termStartDate, today)
        val allCourses = semester?.let { currentSemester ->
            courseRepository.getCoursesBySemester(currentSemester.id).first()
        }.orEmpty()
        val teachingWeekCount = semester?.effectiveTeachingWeekCount(allCourses) ?: 0
        val isSemesterEnded = semester != null && !isBeforeSemesterStart && currentWeek > teachingWeekCount
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val tomorrow = today.plusDays(1)
        val midnight = tomorrow.atStartOfDay(zone).toInstant()
        // 学期与设备日期可能不同。前借一个学期自然日以包含仍在进行的跨午夜课次。
        val firstScopeDate = if (binding.purpose == WidgetPurpose.WEEK) monday else today
        val firstDate = minOf(
            firstScopeDate, today.minusDays(1), now.atZone(courseZone).toLocalDate().minusDays(1),
        )
        val lastDate = when (binding.purpose) {
            WidgetPurpose.WEEK -> monday.plusDays(6)
            WidgetPurpose.NEXT -> maxOf(today, termStartDate
                ?.plusWeeks(teachingWeekCount.toLong())?.minusDays(1) ?: today)
            WidgetPurpose.TWO_DAYS -> tomorrow
            else -> today
        }
        val lastReadDate = maxOf(lastDate, tomorrow, midnight.minusNanos(1).atZone(courseZone).toLocalDate())
        val occurrences = if (semester != null) {
            val protectedCourseIds = settings.courseIdsWithShortNames()
            val datesOutsideTerm = if (binding.purpose == WidgetPurpose.NEXT && policy != null) {
                // 跨越学期的调课日期单独读取，无需查询之间的每一个自然日。
                (policy.occurrenceOverrides.map { it.actualDate } + policy.teachingDayOverrides.map { it.firstDate })
                    .filter { it > lastReadDate }.distinct().sorted()
            } else {
                emptyList()
            }
            val regular = calendarRepository.readOccurrences(
                semester.id, firstDate, lastReadDate, zone, sectionTimes,
                protectedCourseIds = protectedCourseIds,
            ).getOrThrow()
            regular + if (regular.any { it.startAt?.isAfter(now) == true }) emptyList() else {
                findNextOutsideTerm(semester.id, datesOutsideTerm, zone, sectionTimes, protectedCourseIds, now)
            }
        } else {
            emptyList()
        }
        val projection = projectWidgetCourses(
            binding.purpose, occurrences, today, now, midnight, courseZone, settings.courseShortNames,
        )
        val rows = projection.displayItems.map(WidgetCourseItem::row)
        val todayCourseCount = occurrences.count { it.actualDate == today }
        val hasClassesToday = todayCourseCount > 0
        val isTodayFinished = semester != null && projection.todayItems.isEmpty() &&
            (hasClassesToday || now >= widgetEveningBoundary(today, zone))
        val nextUpdate = nextWidgetBoundaryMillis(
            occurrences = occurrences.filter {
                it.actualDate <= lastDate || binding.purpose == WidgetPurpose.NEXT || it.startAt?.isBefore(midnight) == true
            },
            today = today,
            now = now,
            zone = zone,
            hasLiveDisplayItems = projection.displayItems.any { it.status == CourseLiveStatus.LIVE },
            canAutoShowTomorrow = binding.purpose == WidgetPurpose.REMAINING && !isBeforeSemesterStart &&
                !hasClassesToday && projection.todayItems.isEmpty() && projection.tomorrowItems.isNotEmpty(),
        )
        return WidgetTimelineAttempt(
            contextKey = WidgetContextKey(
                profileId = activeContext?.profile?.id,
                semesterId = semester?.id
            ),
            timeline = WidgetTimeline(
                profileId = activeContext?.profile?.id,
                displayCourses = rows.map(WidgetCourseRow::course),
                today = today,
                currentWeek = currentWeek,
                sectionTimes = sectionTimes,
                emptyMessage = if (rows.isNotEmpty()) {
                    null
                } else if (activeContext == null && binding.profileId != null) {
                    WidgetEmptyMessage.Label(R.string.widget_empty_missing_profile)
                } else if (semester == null) {
                    WidgetEmptyMessage.Label(R.string.widget_empty_no_semester)
                } else if (binding.purpose == WidgetPurpose.CURRENT) {
                    WidgetEmptyMessage.Label(R.string.widget_empty_no_current_class)
                } else if (binding.purpose == WidgetPurpose.NEXT) {
                    WidgetEmptyMessage.Label(R.string.widget_empty_no_next_class)
                } else if (binding.purpose == WidgetPurpose.REMAINING && hasClassesToday) {
                    WidgetEmptyMessage.Label(R.string.widget_empty_day_finished)
                } else {
                    emptyMessage(allCourses, currentWeek, isBeforeSemesterStart, isSemesterEnded, daysUntilSemesterStart)
                },
                isBeforeSemesterStart = isBeforeSemesterStart,
                nextUpdateMillis = nextUpdate,
                sourceCourseCount = allCourses.size,
                rows = rows,
                profileName = activeContext?.profile?.name,
                resolvedAtMillis = now.toEpochMilli(),
                semesterId = semester?.id,
                displayItems = projection.displayItems,
                todayItems = projection.todayItems,
                tomorrowItems = projection.tomorrowItems,
                tomorrowDate = tomorrow,
                tomorrowWeek = widgetTomorrowWeek(termStartDate, tomorrow, teachingWeekCount, occurrences),
                isTodayFinished = isTodayFinished,
                todayCourseCount = todayCourseCount,
                tomorrowCourseCount = projection.tomorrowItems.size,
            )
        )
    }

    /** 构建完成后确认 Profile 与学期仍未切换。 */
    private suspend fun isStillCurrent(binding: WidgetBinding, expected: WidgetContextKey): Boolean {
        val current = readContext(binding)
        return expected == WidgetContextKey(
            profileId = current?.profile?.id,
            semesterId = current?.semester?.id
        )
    }

    /** 多个实例共用一次发布时，复核最先完成的实例仍然属于原范围。 */
    internal suspend fun matchesBinding(binding: WidgetBinding, timeline: WidgetTimeline): Boolean =
        isStillCurrent(binding, WidgetContextKey(timeline.profileId, timeline.semesterId))

    /** 只读解析 Widget 的范围，无需改变全局活动课表。 */
    private suspend fun readContext(binding: WidgetBinding): ActiveTimetableContext? {
        val profileId = binding.profileId ?: return timetableProfileRepository.getActiveContext()
        val summary = timetableProfileRepository.observeProfileSummaries().first()
            .firstOrNull { it.profile.id == profileId } ?: return null
        return ActiveTimetableContext(summary.profile, summary.activeSemester)
    }

    /** 只读取最近还有已配置课次的一个跨学期日期。 */
    private suspend fun findNextOutsideTerm(
        semesterId: Long,
        dates: List<LocalDate>,
        zone: ZoneId,
        sectionTimes: List<SectionTime>,
        protectedCourseIds: Set<Long>,
        now: Instant,
    ): List<CourseOccurrence> {
        for (date in dates) {
            val occurrences = calendarRepository.readOccurrences(
                semesterId, date, date, zone, sectionTimes,
                protectedCourseIds = protectedCourseIds,
            ).getOrThrow()
            if (occurrences.any { it.startAt?.isAfter(now) == true }) return occurrences
        }
        return emptyList()
    }

    /** Widget 读取事务外的轻量上下文版本，防止交叉 Profile 的瞬时组合。 */
    private data class WidgetContextKey(
        val profileId: Long?,
        val semesterId: Long?
    )

    /** 单次构建结果与其读入时的上下文身份。 */
    private data class WidgetTimelineAttempt(
        val contextKey: WidgetContextKey,
        val timeline: WidgetTimeline
    )

    private fun emptyMessage(
        allCourses: List<Course>,
        currentWeek: Int,
        isBeforeSemesterStart: Boolean,
        isSemesterEnded: Boolean,
        daysUntilSemesterStart: Long?
    ): WidgetEmptyMessage {
        if (isBeforeSemesterStart) {
            return when (daysUntilSemesterStart) {
                0L -> WidgetEmptyMessage.Label(R.string.widget_empty_semester_tomorrow)
                null -> WidgetEmptyMessage.Label(R.string.widget_empty_semester_not_started)
                else -> WidgetEmptyMessage.DaysUntilSemesterStart(daysUntilSemesterStart)
            }
        }
        if (isSemesterEnded) return WidgetEmptyMessage.Label(R.string.widget_empty_semester_ended)

        val hasCourseThisWeek = allCourses.any { course ->
            currentWeek in course.startWeek..course.endWeek && course.matchesWeekType(currentWeek)
        }
        return if (hasCourseThisWeek) {
            WidgetEmptyMessage.Label(R.string.widget_empty_no_classes_today)
        } else if (allCourses.any { it.endWeek > currentWeek }) {
            WidgetEmptyMessage.Label(R.string.widget_empty_no_classes_this_week)
        } else {
            WidgetEmptyMessage.Label(R.string.widget_empty_holiday)
        }
    }

    private fun Course.matchesWeekType(currentWeek: Int): Boolean = when (weekType) {
        Course.WEEK_TYPE_ALL -> true
        Course.WEEK_TYPE_ODD -> currentWeek % 2 != 0
        Course.WEEK_TYPE_EVEN -> currentWeek % 2 == 0
        else -> true
    }

}

/** 日历周从学期实际起始日计算，周一仅用作 [WidgetPurpose.WEEK] 的展示范围。 */
internal fun widgetTeachingWeek(termStart: LocalDate?, date: LocalDate): Int =
    if (termStart == null || date < termStart) 0 else (ChronoUnit.DAYS.between(termStart, date) / 7L).toInt() + 1

/** 学期范围外仍可能有调课或补课，此时可用课次所属教学周。 */
internal fun widgetTomorrowWeek(
    termStart: LocalDate?,
    tomorrow: LocalDate,
    teachingWeekCount: Int,
    occurrences: List<CourseOccurrence>,
): Int = widgetTeachingWeek(termStart, tomorrow).takeIf { it in 1..teachingWeekCount }
    ?: occurrences.firstOrNull { it.actualDate == tomorrow && it.teachingWeek in 1..teachingWeekCount }?.teachingWeek
    ?: 0

internal fun widgetEveningBoundary(today: LocalDate, zone: ZoneId): Instant =
    today.atTime(20, 0).atZone(zone).toInstant()

internal fun nextOccurrenceBoundaryMillis(
    occurrences: List<CourseOccurrence>,
    now: Instant,
): Long? {
    val nextStart = occurrences.asSequence()
        .mapNotNull(CourseOccurrence::startAt).filter { it > now }.minOrNull()
    val nextEnd = occurrences.asSequence()
        .mapNotNull(CourseOccurrence::endAt).filter { it > now }.minOrNull()
    val soon = nextStart?.minusSeconds(WIDGET_SOON_SECONDS)?.takeIf { it > now }
    return listOfNotNull(soon, nextStart, nextEnd).minOrNull()?.toEpochMilli()
}

/** 本数据只提交状态边界，午夜继续由宿主沿用既有调度。 */
internal fun nextWidgetBoundaryMillis(
    occurrences: List<CourseOccurrence>,
    today: LocalDate,
    now: Instant,
    zone: ZoneId,
    hasLiveDisplayItems: Boolean,
    canAutoShowTomorrow: Boolean,
): Long? {
    val courseBoundary = nextOccurrenceBoundaryMillis(occurrences, now)
    val evening = widgetEveningBoundary(today, zone).takeIf { canAutoShowTomorrow && it > now }
    // 使用共同的时间网格让重叠课次与多个实例合并唤醒，同时让更近的课次边界优先。
    val progress = if (hasLiveDisplayItems) {
        val nextStep = Math.floorDiv(now.epochSecond, WIDGET_PROGRESS_INTERVAL_SECONDS) + 1L
        Instant.ofEpochSecond(nextStep * WIDGET_PROGRESS_INTERVAL_SECONDS).toEpochMilli()
    } else {
        null
    }
    return listOfNotNull(courseBoundary, evening?.toEpochMilli(), progress).minOrNull()
}

private const val WIDGET_PROGRESS_INTERVAL_SECONDS = 10L * 60L

/** 选择展示范围时保留实际课次身份、地点和作息，待配置课次仍可在日列表里查看。 */
internal fun selectWidgetOccurrences(
    purpose: WidgetPurpose,
    occurrences: List<CourseOccurrence>,
    today: LocalDate,
    now: Instant,
    midnight: Instant,
): List<CourseOccurrence> = when (purpose) {
    WidgetPurpose.REMAINING -> occurrences.filter {
        val endAt = it.endAt
        (it.actualDate == today && (endAt == null || endAt > now)) ||
            (endAt?.isAfter(now) == true && (it.actualDate < today || it.startAt?.isBefore(midnight) == true))
    }
    WidgetPurpose.CURRENT -> occurrences.filter {
        it.startAt?.let { start -> start <= now } == true && it.endAt?.isAfter(now) == true
    }
    WidgetPurpose.NEXT -> listOfNotNull(occurrences.asSequence()
        .filter { it.startAt?.isAfter(now) == true }.minByOrNull { it.startAt ?: Instant.MAX })
    WidgetPurpose.TODAY -> occurrences.filter { it.actualDate == today }
    WidgetPurpose.TWO_DAYS -> occurrences.filter { it.actualDate in today..today.plusDays(1) }
    WidgetPurpose.WEEK -> {
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        occurrences.filter { it.actualDate in monday..monday.plusDays(6) }
    }
}
