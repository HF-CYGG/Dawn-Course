package com.dawncourse.feature.timetable

import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrenceOverride
import com.dawncourse.core.domain.model.DatedSectionTimes
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.model.TeachingDayOverride
import com.dawncourse.core.domain.usecase.ResolveCourseOccurrencesUseCase
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WeekOccurrenceLayoutTest {
    private val monday = LocalDate.of(2026, 9, 7)
    private val zone = ZoneId.of("Asia/Shanghai")
    private val semester = Semester(5, 7, "秋季", monday.atStartOfDay(zone).toInstant().toEpochMilli(), 16)
    private val resolve = ResolveCourseOccurrencesUseCase()
    private val times = listOf(SectionTime("08:00", "09:00"), SectionTime("09:10", "10:00"), SectionTime("14:00", "16:00"))

    @Test
    fun onlyCourseInWeekSeventeenIsResolvedAndPlacedAsCurrent() {
        val late = course(21, 1, 1).copy(startWeek = 17, endWeek = 17)
        val occurrences = resolveSemesterOccurrences(resolve, semester, listOf(late), zone, times, CourseCalendarPolicy())
        val date = monday.plusWeeks(16)
        val grid = layoutWeekOccurrences(listOf(date), occurrences, emptyList(), CourseCalendarPolicy(), times, zone, 3, 60f)
        val item = grid.items.single()

        assertEquals(date, item.occurrence?.actualDate)
        assertEquals(17, item.occurrence?.teachingWeek)
        assertEquals(late.id, item.course.id)
        assertTrue(item.isCurrentWeek)
    }

    @Test
    fun movedCourseUsesActualAfternoonOnSpecialClockAndConflictsOnlyWithRealOverlap() {
        val tuesday = monday.plusDays(1)
        val moved = course(21, 1, 1)
        val morning = course(22, 2, 1)
        val afterLunch = course(23, 2, 3)
        val special = times.toMutableList().apply { this[2] = SectionTime("15:00", "16:00") }
        val policy = CourseCalendarPolicy(
            datedSectionTimes = listOf(DatedSectionTimes(tuesday, tuesday, special)),
            occurrenceOverrides = listOf(
                CourseOccurrenceOverride("move", moved.id, monday, tuesday, startTime = LocalTime.of(15, 10), endTime = LocalTime.of(15, 40)),
                CourseOccurrenceOverride("makeup", moved.id, tuesday, additional = true, startTime = LocalTime.of(9, 40), endTime = LocalTime.of(15, 0)),
            ),
        )
        val occurrences = resolve(semester, listOf(moved, morning, afterLunch), monday, tuesday, zone, times, policy)
        val grid = layoutWeekOccurrences(listOf(monday, tuesday), occurrences, emptyList(), policy, times, zone, 3, 60f)
        val afternoonItem = grid.items.single { it.course.id == moved.id && it.occurrence?.id?.variant == null }
        val crossesBreak = grid.items.single { it.occurrence?.id?.variant == "extra-makeup" }
        val first = grid.items.single { it.course.id == morning.id }
        val third = grid.items.single { it.course.id == afterLunch.id }

        assertEquals(2, afternoonItem.safeDayOfWeek)
        assertEquals(grid.rows[2].top + 10f, afternoonItem.topDp)
        assertEquals(grid.rows[2].top + 40f, afternoonItem.bottomDp)
        assertTrue(afternoonItem.overlapsInGrid(third))
        assertEquals(2, afternoonItem.laneCount)
        assertFalse(afternoonItem.overlapsInGrid(first))
        assertFalse(crossesBreak.overlapsInGrid(third))
        assertTrue(grid.rows[1].gapAfter >= 18f)
        assertTrue(checkNotNull(crossesBreak.topDp) < grid.rows[1].bottom)
        assertEquals(grid.rows[2].top, crossesBreak.bottomDp)
    }

    @Test
    fun closedAndSubstitutedDaysTakeSameDateMakeupWithoutChangingBaseLessons() {
        val tuesday = monday.plusDays(1)
        val wednesday = monday.plusDays(2)
        val thursday = monday.plusDays(3)
        val friday = monday.plusDays(4)
        val template = course(21, 1, 1)
        val policy = CourseCalendarPolicy(teachingDayOverrides = listOf(
            TeachingDayOverride(tuesday),
            TeachingDayOverride(wednesday, teachingDate = monday),
            TeachingDayOverride(friday, teachingDate = thursday, moveOriginal = true),
        ))
        assertFalse(policy.isTeachingDayException(monday))
        assertTrue(policy.isTeachingDayException(tuesday))
        assertTrue(policy.isTeachingDayException(wednesday))
        assertTrue(policy.isTeachingDayException(thursday))

        val edited = listOf(tuesday, wednesday).fold(policy) { current, date ->
            SingleOccurrenceAdjustments(resolve).apply(
                current, semester, template, zone, times,
                CourseAdjustmentRequest(
                    CourseAdjustmentKind.ADD, template, null, null, date,
                    start = LocalTime.of(14, 0), end = LocalTime.of(15, 0),
                ),
                "add-$date",
            )
        }
        val actual = resolve(semester, listOf(template), monday, wednesday, zone, times, edited)
        assertEquals(listOf(monday, tuesday, wednesday, wednesday), actual.map { it.actualDate })
        assertEquals(
            listOf("extra-add-$tuesday", "extra-add-$wednesday"),
            actual.filter { it.id.variant?.startsWith("extra-") == true }.map { it.id.variant },
        )
    }

    private fun course(id: Long, day: Int, section: Int) = Course(
        id = id, semesterId = semester.id, name = "课程 $id", dayOfWeek = day,
        startSection = section, duration = 1, startWeek = 1, endWeek = 16,
    )
}
