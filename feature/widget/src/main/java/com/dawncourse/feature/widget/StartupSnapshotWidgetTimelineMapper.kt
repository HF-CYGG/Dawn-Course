package com.dawncourse.feature.widget

import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.StartupSnapshot
import com.dawncourse.core.domain.model.StartupSnapshotCourse
import com.dawncourse.core.domain.model.StartupSnapshotWeekType
import com.dawncourse.core.domain.usecase.ResolveCourseOccurrencesUseCase
import com.dawncourse.core.domain.usecase.effectiveTeachingWeekCount
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * 将已解密且通过完整性校验的启动快照投影为 Widget 时间线。
 *
 * 快照协议只允许已确认无独立日历规则的档案。调用方负责复核当前档案、版本、时区与恢复状态。
 * 映射走同一个领域课次解析器，且可附加调用方已读取的简称，无需访问 Room 或 DataStore。
 */
class StartupSnapshotWidgetTimelineMapper {

    /** 使用只读设置中的课程简称，同时生成旧课程行与新的展示项。 */
    @JvmOverloads
    fun map(
        snapshot: StartupSnapshot,
        nowMillis: Long,
        courseShortNames: Map<Long, String> = emptyMap(),
    ): WidgetTimeline {
        val zone = ZoneId.of(snapshot.zoneId)
        val now = Instant.ofEpochMilli(nowMillis)
        val today = now.atZone(zone).toLocalDate()
        if (nowMillis >= snapshot.expiresAtEpochMillis) {
            // 进程内的 Available 可能比文件校验活得更久。失效后不产生任何旧课次投影。
            return WidgetTimeline(
                profileId = null,
                displayCourses = emptyList(),
                today = today,
                currentWeek = 0,
                sectionTimes = emptyList(),
                emptyMessage = WidgetEmptyMessage.Label(R.string.widget_empty_preparing),
                isBeforeSemesterStart = false,
                nextUpdateMillis = null,
                sourceCourseCount = 0,
            )
        }
        val sectionTimes = snapshot.visualSettings.sectionTimes.map { section ->
            SectionTime(startTime = section.startTime, endTime = section.endTime)
        }
        val semester = snapshot.semester?.toSemester()
        if (semester == null) {
            return WidgetTimeline(
                profileId = snapshot.profile.id,
                displayCourses = emptyList(),
                today = today,
                currentWeek = 0,
                sectionTimes = sectionTimes,
                emptyMessage = WidgetEmptyMessage.Label(R.string.widget_empty_no_semester),
                isBeforeSemesterStart = false,
                nextUpdateMillis = null,
                sourceCourseCount = 0,
            )
        }

        val semesterStart = Instant.ofEpochMilli(semester.startDate).atZone(zone).toLocalDate()
        val daysUntilSemesterStart = ChronoUnit.DAYS.between(today, semesterStart).takeIf { it > 0 }
        val currentWeek = widgetTeachingWeek(semesterStart, today)
        val sourceCourses = snapshot.courses.map { it.toCourse(semester.id) }
        val teachingWeeks = semester.effectiveTeachingWeekCount(sourceCourses)
        val tomorrow = today.plusDays(1)
        val occurrences = ResolveCourseOccurrencesUseCase()(
            semester = semester,
            courses = sourceCourses,
            firstDate = today.minusDays(1),
            lastDate = tomorrow,
            zoneId = zone,
            sectionTimes = sectionTimes,
            // 显示代表已在快照工厂确定。备注等保护信息在序列化前已被消费，这里必须保留每个 ID。
            protectedCourseIds = sourceCourses.mapTo(hashSetOf(), Course::id),
        )
        val midnight = tomorrow.atStartOfDay(zone).toInstant()
        val projection = projectWidgetCourses(WidgetPurpose.REMAINING, occurrences, today, now, midnight, zone, courseShortNames)
        val rows = projection.displayItems.map(WidgetCourseItem::row)
        val todayCourseCount = occurrences.count { it.actualDate == today }
        val hasClassesToday = todayCourseCount > 0
        val emptyMessage = when {
            rows.isNotEmpty() -> null
            hasClassesToday -> WidgetEmptyMessage.Label(R.string.widget_empty_day_finished)
            daysUntilSemesterStart != null -> WidgetEmptyMessage.DaysUntilSemesterStart(daysUntilSemesterStart)
            currentWeek > teachingWeeks -> WidgetEmptyMessage.Label(R.string.widget_empty_semester_ended)
            sourceCourses.any { currentWeek in it.startWeek..it.endWeek && it.matchesWeekType(currentWeek) } ->
                WidgetEmptyMessage.Label(R.string.widget_empty_no_classes_today)
            sourceCourses.any { it.endWeek > currentWeek } -> WidgetEmptyMessage.Label(R.string.widget_empty_no_classes_this_week)
            else -> WidgetEmptyMessage.Label(R.string.widget_empty_holiday)
        }
        val nextUpdateMillis = nextWidgetBoundaryMillis(
            occurrences = occurrences.filter { it.actualDate <= today },
            today = today,
            now = now,
            zone = zone,
            hasLiveDisplayItems = projection.displayItems.any { it.status == CourseLiveStatus.LIVE },
            canAutoShowTomorrow = daysUntilSemesterStart == null && !hasClassesToday &&
                projection.todayItems.isEmpty() && projection.tomorrowItems.isNotEmpty(),
        )
        return WidgetTimeline(
            profileId = snapshot.profile.id,
            displayCourses = rows.map(WidgetCourseRow::course),
            today = today,
            currentWeek = currentWeek,
            sectionTimes = sectionTimes,
            emptyMessage = emptyMessage,
            isBeforeSemesterStart = daysUntilSemesterStart != null,
            nextUpdateMillis = nextUpdateMillis,
            sourceCourseCount = sourceCourses.size,
            rows = rows,
            semesterId = semester.id,
            displayItems = projection.displayItems,
            todayItems = projection.todayItems,
            tomorrowItems = projection.tomorrowItems,
            tomorrowDate = tomorrow,
            tomorrowWeek = widgetTomorrowWeek(semesterStart, tomorrow, teachingWeeks, occurrences),
            isTodayFinished = projection.todayItems.isEmpty() &&
                (hasClassesToday || now >= widgetEveningBoundary(today, zone)),
            todayCourseCount = todayCourseCount,
            tomorrowCourseCount = projection.tomorrowItems.size,
        )
    }

    /** 快照枚举不依赖 Room integer，但投影出的 Widget 仍复用领域 Course 周次常量。 */
    private fun StartupSnapshotCourse.toCourse(semesterId: Long): Course = Course(
        id = id,
        semesterId = semesterId,
        name = name,
        teacher = teacher,
        location = location,
        dayOfWeek = dayOfWeek,
        startSection = startSection,
        duration = duration,
        startWeek = startWeek,
        endWeek = endWeek,
        weekType = when (weekType) {
            StartupSnapshotWeekType.ALL -> Course.WEEK_TYPE_ALL
            StartupSnapshotWeekType.ODD -> Course.WEEK_TYPE_ODD
            StartupSnapshotWeekType.EVEN -> Course.WEEK_TYPE_EVEN
        },
        color = color,
    )

    /** 当天无课时用课程周次区分空日、空周和假期。 */
    private fun Course.matchesWeekType(currentWeek: Int): Boolean = when (weekType) {
        Course.WEEK_TYPE_ALL -> true
        Course.WEEK_TYPE_ODD -> currentWeek % 2 != 0
        Course.WEEK_TYPE_EVEN -> currentWeek % 2 == 0
        else -> false
    }
}
