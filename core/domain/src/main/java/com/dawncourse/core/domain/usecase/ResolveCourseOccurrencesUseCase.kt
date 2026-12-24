package com.dawncourse.core.domain.usecase

import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.CourseOccurrenceId
import com.dawncourse.core.domain.model.CourseOccurrenceOverride
import com.dawncourse.core.domain.model.MAX_WEEKS
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.model.collapseEquivalentCourses
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import javax.inject.Inject

/** 从同一学期快照解析闭区间内真正发生的课次。 */
class ResolveCourseOccurrencesUseCase @Inject constructor() {
    operator fun invoke(
        semester: Semester,
        courses: List<Course>,
        firstDate: LocalDate,
        lastDate: LocalDate,
        zoneId: ZoneId,
        sectionTimes: List<SectionTime>,
        policy: CourseCalendarPolicy = CourseCalendarPolicy(),
        protectedCourseIds: Set<Long> = emptySet(),
    ): List<CourseOccurrence> {
        val effectiveZone = policy.resolveZone(zoneId)
        val semesterStart = semester.teachingStartDate(effectiveZone)
        val semesterCourses = courses.filter { it.semesterId == semester.id }
        val teachingWeeks = teachingWeekLimit(semester.weekCount, semesterCourses.maxOfOrNull(Course::endWeek))
        val projectionProtectedIds = policy.occurrenceOverrides.mapTo(protectedCourseIds.toHashSet()) { it.courseId }
        // 导入预览为草稿分配临时 ID，草稿的确认由导入入口负责。
        semesterCourses.filter { it.id <= 0 }.mapTo(projectionProtectedIds, Course::id)
        val coursesByDay = semesterCourses.collapseEquivalentCourses(projectionProtectedIds).groupBy(Course::dayOfWeek)
        val coursesById = semesterCourses.filter { it.id > 0 }.associateBy(Course::id)
        val overrides = policy.occurrenceOverrides.filterNot { it.additional }
            .associateBy { CourseOccurrenceId(it.courseId, it.originalDate, it.sourceVariant) }
        val copiedTeachingDates = policy.teachingDayOverrides.mapNotNull { rule ->
            val source = rule.teachingDate
            if (rule.moveOriginal || source == null || source == rule.firstDate || rule.firstDate != rule.lastDate) null
            else "day-${rule.firstDate}" to source
        }.toMap()
        val movedDates = policy.teachingDayOverrides.filter { it.moveOriginal }
            .mapNotNull { it.teachingDate }.toSet()

        // 同一原文可来自不同作息。只复用解析结果，实际日期与时区仍逐课次解释。
        val parsedTimes = HashMap<String, LocalTime?>()
        val parseTime: (String?) -> LocalTime? = { value ->
            if (value == null) {
                null
            } else {
                val cached = parsedTimes[value]
                if (cached != null || value in parsedTimes) cached
                else parseSectionTime(value).also { parsedTimes[value] = it }
            }
        }

        val occurrences = buildList {
            var actualDate = firstDate
            while (!actualDate.isAfter(lastDate)) {
                val date = actualDate
                val rule = policy.teachingDayOverrides.firstOrNull { date in it.firstDate..it.lastDate }
                val teachingDate = if (rule == null) date.takeUnless { it in movedDates } else rule.teachingDate
                if (teachingDate != null) {
                    val teachingWeek = teachingWeek(semesterStart, teachingDate)
                    val variant = if (rule?.moveOriginal == false && teachingDate != date) "day-$date" else null
                    if (teachingWeek in 1..teachingWeeks) {
                        coursesByDay[teachingDate.dayOfWeek.value].orEmpty()
                            .filter { it.occursInWeek(teachingWeek) }
                            .forEach { course ->
                                val id = CourseOccurrenceId(course.id, teachingDate, variant)
                                if (id !in overrides) {
                                    add(occurrence(course, id, date, teachingWeek, null, effectiveZone, sectionTimes, policy, parseTime))
                                }
                            }
                    }
                }
                if (date == lastDate) break
                actualDate = date.plusDays(1)
            }
            policy.occurrenceOverrides.forEach { adjustment ->
                if (adjustment.cancelled || adjustment.actualDate !in firstDate..lastDate) return@forEach
                val course = coursesById[adjustment.courseId] ?: return@forEach
                val original = adjustment.originalDate
                val week = teachingWeek(semesterStart, original)
                if (!adjustment.additional && !course.matchesTeachingDate(original, week, teachingWeeks)) {
                    return@forEach
                }
                val sourceVariant = adjustment.sourceVariant
                // 移走的副本仍依赖产生它的整日规则，源规则消失时保留调整记录供撤销。
                if (sourceVariant != null && copiedTeachingDates[sourceVariant] != original) return@forEach
                val variant = if (adjustment.additional) "extra-${adjustment.id}" else sourceVariant
                val id = CourseOccurrenceId(course.id, original, variant)
                add(occurrence(course, id, adjustment.actualDate, week, adjustment, effectiveZone, sectionTimes, policy, parseTime))
            }
        }
        return occurrences.sortedWith(compareBy({ it.actualDate }, { it.startAt }, { it.course.startSection }, { it.id.stableKey }))
    }

    private fun occurrence(
        course: Course,
        id: CourseOccurrenceId,
        actualDate: LocalDate,
        week: Int,
        adjustment: CourseOccurrenceOverride?,
        zoneId: ZoneId,
        fallbackTimes: List<SectionTime>,
        policy: CourseCalendarPolicy,
        parseTime: (String?) -> LocalTime?,
    ): CourseOccurrence {
        val times = policy.datedSectionTimes.firstOrNull { actualDate in it.firstDate..it.lastDate }?.sectionTimes
            ?: policy.defaultSectionTimes ?: fallbackTimes
        val (start, end) = course.resolveTime(actualDate, zoneId, times, adjustment?.startTime, adjustment?.endTime, parseTime)
        return CourseOccurrence(
            id = id,
            course = course,
            actualDate = actualDate,
            teachingDate = id.originalDate,
            teachingWeek = week,
            location = adjustment?.location ?: course.location,
            startAt = start,
            endAt = end,
        )
    }
}

/** 保留旧学期超出设置周数的有效课程；课程异常值沿用课表的历史周数上限。 */
fun Semester.effectiveTeachingWeekCount(courses: Iterable<Course>): Int = teachingWeekLimit(
    weekCount, courses.asSequence().filter { it.semesterId == id }.maxOfOrNull(Course::endWeek),
)

internal fun teachingWeekLimit(configuredWeeks: Int, maxCourseWeek: Int?): Int =
    maxOf(configuredWeeks, (maxCourseWeek ?: 0).coerceAtMost(MAX_WEEKS))

/**
 * 在指定教学周的 7 天内定位一个公历星期，供生成整日规则的源日期使用。
 * 周区间以学期起点在 [CourseCalendarPolicy.resolveZone] 生效时区中的日期为锚点。
 *
 * @param week 从 1 开始的教学周次。
 * @param zoneId 未固定学期时区时使用的设备时区。
 * @return 源日期，周次超出学期配置周数时返回 `null`。
 * @throws IllegalArgumentException 学期配置了无效的时区 ID。
 */
fun Semester.resolveTeachingWeekSourceDate(
    week: Int,
    dayOfWeek: DayOfWeek,
    zoneId: ZoneId,
    policy: CourseCalendarPolicy,
): LocalDate? {
    if (week !in 1..weekCount) return null
    val weekStart = teachingStartDate(policy.resolveZone(zoneId)).plusWeeks((week - 1).toLong())
    return weekStart.with(TemporalAdjusters.nextOrSame(dayOfWeek))
}

private fun Semester.teachingStartDate(zoneId: ZoneId): LocalDate =
    Instant.ofEpochMilli(startDate).atZone(zoneId).toLocalDate()

/** 判断课程基表是否涵盖某个原教学日，与停课、整日映射和实际开课日期无关。 */
fun Semester.hasTeachingOccurrence(course: Course, date: LocalDate, zoneId: ZoneId): Boolean {
    val start = teachingStartDate(zoneId)
    val teachingWeeks = teachingWeekLimit(weekCount, course.endWeek)
    return course.semesterId == id && course.matchesTeachingDate(date, teachingWeek(start, date), teachingWeeks)
}

private fun Course.matchesTeachingDate(date: LocalDate, week: Int, weekCount: Int): Boolean =
    week in 1..weekCount && dayOfWeek == date.dayOfWeek.value && occursInWeek(week)

/** 教学周沿用学期起始日期定义，周次计算不受夏令时影响。 */
internal fun teachingWeek(start: LocalDate, date: LocalDate): Int =
    Math.floorDiv(ChronoUnit.DAYS.between(start, date), 7L).toInt() + 1

/** 学期内真实出现的单双周。 */
internal fun Course.occursInWeek(week: Int): Boolean =
    week in startWeek..endWeek && when (weekType) {
        Course.WEEK_TYPE_ALL -> true
        Course.WEEK_TYPE_ODD -> week % 2 == 1
        Course.WEEK_TYPE_EVEN -> week % 2 == 0
        else -> false
    }

/** 解析完整的起止区间，缺少任一端时由调用方显示待配置。 */
internal fun Course.resolveTime(
    date: LocalDate,
    zoneId: ZoneId,
    times: List<SectionTime>,
    startOverride: LocalTime? = null,
    endOverride: LocalTime? = null,
): Pair<Instant?, Instant?> = resolveTime(date, zoneId, times, startOverride, endOverride, ::parseSectionTime)

private inline fun Course.resolveTime(
    date: LocalDate,
    zoneId: ZoneId,
    times: List<SectionTime>,
    startOverride: LocalTime?,
    endOverride: LocalTime?,
    parseTime: (String?) -> LocalTime?,
): Pair<Instant?, Instant?> {
    val endSection = (startSection.toLong() + duration - 1L).takeIf { it in 1..Int.MAX_VALUE }?.toInt()
    val start = startOverride ?: parseTime(times.getOrNull(startSection - 1)?.startTime)
    val configuredEnd = endSection?.let { times.getOrNull(it - 1)?.endTime }
    // 历史作息只在结束端接受 24:00，解析为实际日期的次日午夜。
    val endsAtNextMidnight = endOverride == null && configuredEnd == "24:00"
    val end = endOverride ?: if (endsAtNextMidnight) LocalTime.MIDNIGHT else parseTime(configuredEnd)
    if (start == null || end == null || (start == end && !endsAtNextMidnight)) return null to null
    val startAt = date.atTime(start).atZone(zoneId).toInstant()
    val endDate = if (endsAtNextMidnight || end < start) date.plusDays(1) else date
    val endAt = endDate.atTime(end).atZone(zoneId).toInstant()
    return if (endAt > startAt) startAt to endAt else null to null
}

/** 容许旧设置中单数字小时，拒绝非法时刻。 */
internal fun parseSectionTime(value: String?): LocalTime? {
    val parts = value?.split(':') ?: return null
    if (parts.size != 2) return null
    val hour = parts[0].toIntOrNull()?.takeIf { it in 0..23 } ?: return null
    val minute = parts[1].toIntOrNull()?.takeIf { it in 0..59 } ?: return null
    return LocalTime.of(hour, minute)
}
