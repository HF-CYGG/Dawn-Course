package com.dawncourse.feature.timetable

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimetableWeekPagesTest {
    private val monday = LocalDate.of(2026, 9, 7)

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
        val moved = pages(start = wednesday, today = finalTuesday, lastActualDate = monday.plusWeeks(6))

        assertEquals(3, configured.lastGridWeek)
        assertEquals(3, configured.currentWeek)
        assertFalse(configured.isHoliday(3))
        assertEquals(5, extended.lastGridWeek)
        assertEquals(7, moved.lastGridWeek)
        assertFalse(moved.isHoliday(7))
        assertEquals(6, moved.pageFor(7))
    }

    private fun pages(
        today: LocalDate,
        start: LocalDate = monday,
        sundayFirst: Boolean = false,
        maxCourseWeek: Int = 0,
        lastActualDate: LocalDate? = null,
    ): TimetableWeekPages = timetableWeekPages(
        semesterStart = start,
        today = today,
        sundayFirst = sundayFirst,
        configuredWeeks = 2,
        maxCourseWeek = maxCourseWeek,
        lastActualDate = lastActualDate,
        fallbackWeek = 1,
    )
}
