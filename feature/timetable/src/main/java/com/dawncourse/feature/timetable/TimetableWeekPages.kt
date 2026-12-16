package com.dawncourse.feature.timetable

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/** 周菜单与 Pager 共用真实显示周，开学前的第 0 页是唯一的前置假期页。 */
internal data class TimetableWeekPages(
    val firstDisplayedDate: LocalDate?,
    val lastGridWeek: Int,
    val currentWeek: Int,
) {
    val holidayWeek: Int? = currentWeek.takeIf(::isHoliday)
    private val firstWeek = if (currentWeek == 0) 0 else 1
    private val lastWeek = maxOf(lastGridWeek, currentWeek)
    val pageCount = lastWeek - firstWeek + 1
    val currentPage = currentWeek - firstWeek

    fun isHoliday(week: Int): Boolean = week == 0 || week > lastGridWeek

    fun weekAt(page: Int): Int = firstWeek + page

    fun pageFor(week: Int): Int? = if (week in firstWeek..lastWeek) week - firstWeek else null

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
    lastActualDate: LocalDate?,
    fallbackWeek: Int,
): TimetableWeekPages {
    val configured = configuredWeeks.coerceAtLeast(1)
    // 兼容课程超过配置学期周数的旧数据（issue #109），限制异常周数推大菜单的范围。
    val courseWeeks = maxCourseWeek.coerceAtMost(53)
    if (semesterStart == null) {
        return TimetableWeekPages(null, maxOf(configured, courseWeeks), fallbackWeek.coerceAtLeast(1))
    }
    val monday = semesterStart.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val first = if (sundayFirst) monday.minusDays(1) else monday
    fun weekOf(date: LocalDate): Int = ChronoUnit.WEEKS.between(first, date).toInt() + 1

    // 配置周数从学期开始日算起；最后一个教学日可能落在下一个日历页。
    val lastConfiguredDay = semesterStart.plusWeeks(configured.toLong()).minusDays(1)
    val lastActualWeek = lastActualDate?.let { weekOf(it).coerceAtMost(53) } ?: 0
    val lastGridWeek = maxOf(weekOf(lastConfiguredDay), courseWeeks, lastActualWeek)
    val currentWeek = if (today.isBefore(semesterStart)) 0 else weekOf(today)
    return TimetableWeekPages(first, lastGridWeek, currentWeek)
}
