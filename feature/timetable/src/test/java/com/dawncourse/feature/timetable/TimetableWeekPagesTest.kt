package com.dawncourse.feature.timetable

import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.CourseOccurrenceOverride
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.usecase.ResolveCourseOccurrencesUseCase
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TimetableWeekPagesTest {
    private val monday = LocalDate.of(2026, 9, 7)
    private val zone = ZoneId.of("Asia/Shanghai")
    private val semester = Semester(5L, 7L, "秋季", monday.atStartOfDay(zone).toInstant().toEpochMilli(), 2)
    private val resolve = ResolveCourseOccurrencesUseCase()

    @Test
    fun holidaySelectionMapsToTheRealPageBeforeAndAfterTerm() {
        val before = pages(today = monday.minusDays(1))
        val inTerm = pages(today = monday)
        val after = pages(today = monday.plusWeeks(4))

        assertEquals(0, before.holidayWeek)
        assertEquals(0, before.pageFor(0))
        assertEquals(1, before.pageFor(1))
        assertNull(inTerm.holidayWeek)
        assertNull(inTerm.pageFor(0))
        assertEquals(0, inTerm.pageFor(1))
        assertEquals(5, after.holidayWeek)
        assertEquals(4, after.currentPage)
        assertEquals(after.currentPage, after.pageFor(5))
        assertEquals(5, after.weekAt(after.currentPage))
        assertTrue(after.isHoliday(5))
        assertNull(after.pageFor(0))
    }

    @Test
    fun holidayItemSelectsTheDisplayedIntermediateHolidayPage() {
        val after = pages(today = monday.plusWeeks(4))
        val displayedPage = 3
        val displayedWeek = after.weekAt(displayedPage)
        val targetWeek = checkNotNull(after.holidayMenuTarget(displayedWeek))

        assertEquals(4, displayedWeek)
        assertEquals(displayedWeek, targetWeek)
        assertEquals(displayedPage, after.pageFor(targetWeek))
        assertFalse(targetWeek == after.currentWeek)
        assertEquals(5, after.holidayMenuTarget(2))
        assertEquals(after.currentWeek, after.holidayMenuTarget(after.currentWeek))
    }

    @Test
    fun sundayFirstRetainsFinalTeachingSundayWithoutAnOccurrence() {
        val lastSunday = monday.plusDays(13)
        val grid = pages(today = lastSunday, sundayFirst = true)
        val afterGrid = pages(today = lastSunday.plusWeeks(1), sundayFirst = true)

        assertEquals(3, grid.lastGridWeek)
        assertEquals(3, grid.currentWeek)
        assertEquals(lastSunday, grid.firstDisplayedDate?.plusWeeks(2))
        assertEquals(grid.currentPage, grid.pageFor(3))
        assertFalse(grid.isHoliday(3))
        assertNull(grid.holidayWeek)
        assertEquals(4, afterGrid.holidayWeek)
        assertTrue(afterGrid.isHoliday(4))
    }

    @Test
    fun midweekStartIncludesItsFinalCalendarPageAndKeepsLateCourseDates() {
        val wednesday = monday.plusDays(2)
        val finalTuesday = wednesday.plusDays(13)
        val configured = pages(start = wednesday, today = finalTuesday)
        val extended = pages(start = wednesday, today = finalTuesday, maxCourseWeek = 5)
        val policy = CourseCalendarPolicy(occurrenceOverrides = listOf(
            CourseOccurrenceOverride("late", 21L, wednesday, monday.plusWeeks(6), additional = true),
        ))
        val movedSemester = semester.copy(startDate = wednesday.atStartOfDay(zone).toInstant().toEpochMilli())
        val movedOccurrences = resolveSemesterOccurrences(resolve, movedSemester, listOf(course(3)), zone, emptyList(), policy)
        val moved = pages(start = wednesday, today = finalTuesday, occurrences = movedOccurrences)

        assertEquals(3, configured.lastGridWeek)
        assertEquals(3, configured.currentWeek)
        assertFalse(configured.isHoliday(3))
        assertEquals(5, extended.lastGridWeek)
        assertEquals(7, moved.lastGridWeek)
        assertFalse(moved.isHoliday(7))
        assertEquals(6, moved.pageFor(7))
    }

    @Test
    fun `开学前一周周日补课可从学期内周菜单选中并保留补课身份`() {
        val sunday = monday.minusDays(1)
        val policy = CourseCalendarPolicy(occurrenceOverrides = listOf(
            CourseOccurrenceOverride(
                id = "before-term", courseId = 21L, originalDate = monday, actualDate = sunday,
                additional = true, startTime = LocalTime.of(8, 0), endTime = LocalTime.of(9, 0),
            ),
        ))
        val times = listOf(SectionTime("08:00", "09:00"))
        val occurrences = resolveSemesterOccurrences(resolve, semester, listOf(course(1)), zone, times, policy)
        val before = pages(today = sunday, occurrences = occurrences)
        val inTerm = pages(today = monday, occurrences = occurrences)

        assertEquals(0, before.weekAt(before.currentPage))
        assertNull(before.holidayMenuTarget(0))
        assertEquals(0, inTerm.firstGridWeek)
        assertEquals(1, inTerm.weekAt(inTerm.currentPage))
        assertFalse(inTerm.isHoliday(0))
        assertFalse(inTerm.showsCoursePreviews(0))
        val selectedWeek = inTerm.weekAt(checkNotNull(inTerm.pageFor(0)))
        val dates = checkNotNull(inTerm.gridDates(selectedWeek, showWeekend = true))
        assertEquals(sunday, dates.last())
        val layout = layoutWeekOccurrences(dates, occurrences, emptyList(), policy, times, zone, 1, 60f)
        val makeup = occurrences.single { it.actualDate == sunday }
        assertEquals("extra-before-term", makeup.id.variant)
        assertEquals(monday, makeup.id.originalDate)
        assertSame(makeup, layout.items.single().occurrence)
    }

    @Test
    fun `学期末跨周尾段可选且两周布局保留同一课次`() {
        val lastSunday = monday.plusDays(13)
        val nextMonday = lastSunday.plusDays(1)
        val clocks = listOf(SectionTime("23:30", "01:00"))
        val policy = CourseCalendarPolicy()
        val occurrences = resolveSemesterOccurrences(resolve, semester, listOf(course(7)), zone, clocks, policy)
        val weekPages = pages(today = lastSunday, occurrences = occurrences)
        val next = pages(today = nextMonday, occurrences = occurrences)

        assertEquals(3, weekPages.lastGridWeek)
        assertEquals(2, weekPages.pageFor(3))
        assertFalse(next.isHoliday(next.currentWeek))
        assertNull(next.holidayWeek)
        assertFalse(weekPages.showsCoursePreviews(3))

        fun layout(week: Int): WeekOccurrenceLayout = layoutWeekOccurrences(
            checkNotNull(weekPages.gridDates(week, showWeekend = true)),
            occurrences, emptyList(), policy, clocks, zone, 1, 60f,
        )
        val original = occurrences.single()
        assertSame(original, layout(2).items.single().occurrence)
        val carried = layout(3).items.single()
        assertSame(original, carried.occurrence)
        assertEquals(lastSunday, carried.occurrence?.id?.originalDate)
        assertEquals(nextMonday.atStartOfDay(zone).toInstant(), carried.intervalStart)
        assertEquals(nextMonday.atTime(1, 0).atZone(zone).toInstant(), carried.intervalEnd)
    }

    @Test
    fun `正好在学期末午夜结束不会将下一周从纯假期变成网格`() {
        val clocks = listOf(SectionTime("23:30", "24:00"))
        val occurrences = resolveSemesterOccurrences(
            resolve, semester, listOf(course(7)), zone, clocks, CourseCalendarPolicy(),
        )
        val after = pages(today = monday.plusWeeks(2), occurrences = occurrences)

        assertEquals(2, after.lastGridWeek)
        assertTrue(after.isHoliday(3))
        assertEquals(3, after.holidayMenuTarget(after.currentWeek))
        assertNull(after.gridDates(3, showWeekend = true))
    }

    private fun pages(
        today: LocalDate,
        start: LocalDate = monday,
        sundayFirst: Boolean = false,
        maxCourseWeek: Int = 0,
        occurrences: List<CourseOccurrence> = emptyList(),
    ): TimetableWeekPages = timetableWeekPages(
        semesterStart = start,
        today = today,
        sundayFirst = sundayFirst,
        configuredWeeks = 2,
        maxCourseWeek = maxCourseWeek,
        occurrences = occurrences,
        zone = zone,
        fallbackWeek = 1,
    )

    private fun course(day: Int) = Course(
        id = 21L, semesterId = semester.id, name = "边界课程", dayOfWeek = day,
        startSection = 1, duration = 1, startWeek = 2, endWeek = 2,
    )
}
