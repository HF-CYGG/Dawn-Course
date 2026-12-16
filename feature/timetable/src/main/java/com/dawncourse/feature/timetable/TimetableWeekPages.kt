package com.dawncourse.feature.timetable

import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.MAX_WEEKS
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/** 周菜单与 Pager 共用显示周。第 0 周仅在有实际课次时进入周网格。 */
internal data class TimetableWeekPages(
    val firstDisplayedDate: LocalDate?,
    val lastGridWeek: Int,
    val currentWeek: Int,
    val firstGridWeek: Int = 1,
    private val lastRegularGridWeek: Int = lastGridWeek,
) {
    val holidayWeek: Int? = currentWeek.takeIf(::isHoliday)
    private val firstWeek = minOf(firstGridWeek, currentWeek)
    private val lastWeek = maxOf(lastGridWeek, currentWeek)
    val pageCount = lastWeek - firstWeek + 1
    val currentPage = currentWeek - firstWeek

    fun isHoliday(week: Int): Boolean = week !in firstGridWeek..lastGridWeek

    fun weekAt(page: Int): Int = firstWeek + page

    fun pageFor(week: Int): Int? = if (week in firstWeek..lastWeek) week - firstWeek else null

    /** 边界补课和跨夜尾段的延伸页只展示实际课次。 */
    fun showsCoursePreviews(week: Int): Boolean = week in 1..lastRegularGridWeek

    /** 周布局与日期表头共用这组日历日。缺少学期时沿用无日期网格。 */
    fun gridDates(week: Int, showWeekend: Boolean): List<LocalDate>? {
        if (isHoliday(week)) return null
        val weekStart = firstDisplayedDate?.plusWeeks((week - 1).toLong()) ?: return null
        return List(if (showWeekend) 7 else 5) { weekStart.plusDays(it.toLong()) }
    }

    /** 菜单优先代表正在查看的真实假期页，周网格内则代表今天的假期页。 */
    fun holidayMenuTarget(displayedWeek: Int): Int? =
        displayedWeek.takeIf { isHoliday(it) && pageFor(it) != null } ?: holidayWeek
}

internal fun timetableWeekPages(
    semesterStart: LocalDate?,
    today: LocalDate,
    sundayFirst: Boolean,
    configuredWeeks: Int,
    maxCourseWeek: Int,
    occurrences: List<CourseOccurrence>,
    zone: ZoneId,
    fallbackWeek: Int,
): TimetableWeekPages {
    val configured = configuredWeeks.coerceAtLeast(1)
    // 兼容课程超过配置学期周数的旧数据（issue #109），限制异常周数推大菜单的范围。
    val courseWeeks = maxCourseWeek.coerceAtMost(MAX_WEEKS)
    if (semesterStart == null) {
        return TimetableWeekPages(null, maxOf(configured, courseWeeks), fallbackWeek.coerceAtLeast(1))
    }
    val monday = semesterStart.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val first = if (sundayFirst) monday.minusDays(1) else monday
    fun weekOf(date: LocalDate): Int = ChronoUnit.WEEKS.between(first, date).toInt() + 1

    val previousWeek = first.minusWeeks(1)
    val beforeFirstWeek = previousWeek.atStartOfDay(zone).toInstant()
    val firstWeekStart = first.atStartOfDay(zone).toInstant()
    val firstGridWeek = if (occurrences.any { occurrence ->
            val start = occurrence.startAt
            val end = occurrence.endAt
            if (start == null || end == null) {
                occurrence.actualDate >= previousWeek && occurrence.actualDate < first
            } else {
                start < firstWeekStart && end > beforeFirstWeek
            }
        }) 0 else 1

    // 配置周数从学期开始日算起；最后一个教学日可能落在下一个日历页。
    val lastConfiguredDay = semesterStart.plusWeeks(configured.toLong()).minusDays(1)
    val lastActualDate = occurrences.maxOfOrNull(CourseOccurrence::actualDate)
    val lastActualWeek = lastActualDate?.let { weekOf(it).coerceAtMost(MAX_WEEKS) } ?: 0
    val lastStartWeek = maxOf(weekOf(lastConfiguredDay), courseWeeks, lastActualWeek)
    // 课次在结束时刻之前持续有效。正好在次周午夜结束时，次周依然是纯假期。
    val gridEnd = first.plusWeeks(lastStartWeek.toLong()).atStartOfDay(zone).toInstant()
    val hasTail = occurrences.any { occurrence ->
        val start = occurrence.startAt
        val end = occurrence.endAt
        start != null && end != null && start < gridEnd && end > gridEnd
    }
    val lastGridWeek = if (hasTail) lastStartWeek + 1 else lastStartWeek
    val currentWeek = if (today.isBefore(semesterStart)) 0 else weekOf(today)
    return TimetableWeekPages(first, lastGridWeek, currentWeek, firstGridWeek, lastStartWeek)
}
