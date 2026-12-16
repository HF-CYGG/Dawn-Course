package com.dawncourse.feature.timetable

import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrenceOverride
import com.dawncourse.core.domain.model.DatedSectionTimes
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.model.TeachingDayOverride
import com.dawncourse.core.domain.usecase.ResolveCourseOccurrencesUseCase
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    fun semesterProjectionKeepsResolverTieOrderWhenJoiningExternalDates() {
        val templates = listOf(course(2, 1, 1), course(10, 1, 1))
        val withinTerm = resolveSemesterOccurrences(resolve, semester, templates, zone, times, CourseCalendarPolicy())
        val outside = monday.minusDays(1)
        val policy = CourseCalendarPolicy(
            teachingDayOverrides = listOf(TeachingDayOverride(outside, teachingDate = monday)),
        )
        val merged = resolveSemesterOccurrences(resolve, semester, templates, zone, times, policy)

        assertEquals(listOf(10L, 2L), withinTerm.take(2).map { it.course.id })
        assertEquals(listOf(10L, 2L), merged.filter { it.actualDate == outside }.map { it.course.id })
        assertTrue(merged.filter { it.actualDate == outside }.all { it.teachingDate == monday })
        assertEquals(withinTerm, merged.filterNot { it.actualDate == outside })
    }

    @Test
    fun weekLayoutClipsFromPreviousDateAcrossFallbackAndUsesActualDateWhenClockIsMissing() {
        val dstZone = ZoneId.of("America/New_York")
        val sunday = LocalDate.of(2026, 11, 1)
        val saturday = sunday.minusDays(1)
        val term = Semester(5, 7, "秋季", saturday.atStartOfDay(dstZone).toInstant().toEpochMilli(), 2)
        val templates = listOf(course(21, 6, 1), course(22, 7, 2), course(23, 6, 3))
        val clocks = listOf(SectionTime("23:30", "02:30"), SectionTime("", ""), SectionTime("23:00", "24:00"))
        val occurrences = resolve(term, templates, saturday, sunday, dstZone, clocks)
        val grid = layoutWeekOccurrences(listOf(sunday), occurrences, emptyList(), CourseCalendarPolicy(), clocks, dstZone, 3, 60f)

        assertEquals(setOf(21L, 22L), grid.items.map { it.course.id }.toSet())
        val crossing = grid.items.single { it.course.id == 21L }
        assertEquals(saturday, crossing.occurrence?.actualDate)
        assertEquals(saturday, crossing.occurrence?.teachingDate)
        assertEquals(Instant.parse("2026-11-01T04:00:00Z"), crossing.intervalStart)
        assertEquals(Instant.parse("2026-11-01T07:30:00Z"), crossing.intervalEnd)
        val untimed = grid.items.single { it.course.id == 22L }
        assertEquals(sunday, untimed.occurrence?.actualDate)
        assertNull(untimed.intervalStart)
        assertNull(untimed.intervalEnd)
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
        assertEquals(afternoonItem.topDp, grid.currentTimePosition(at(tuesday, 15, 10), zone))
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
    fun currentTimeInterpolatesThroughSectionsAndVisibleBreaks() {
        val grid = layoutWeekOccurrences(listOf(monday), emptyList(), emptyList(), CourseCalendarPolicy(), times, zone, 3, 60f)

        assertNull(grid.currentTimePosition(at(monday, 7, 59), zone))
        assertEquals(0f, grid.currentTimePosition(at(monday, 8), zone))
        assertEquals(30f, grid.currentTimePosition(at(monday, 8, 30), zone))
        assertEquals(60f, grid.currentTimePosition(at(monday, 9, 5), zone))
        assertEquals(129f, grid.currentTimePosition(at(monday, 12), zone))
        assertEquals(138f, grid.currentTimePosition(at(monday, 14), zone))
        assertNull(grid.currentTimePosition(at(monday, 16), zone))
    }

    @Test
    fun currentTimeRequiresVisibleDateWithValidClock() {
        val weekdays = List(5) { monday.plusDays(it.toLong()) }
        val friday = weekdays.last()
        val saturday = friday.plusDays(1)
        val policy = CourseCalendarPolicy(datedSectionTimes = listOf(DatedSectionTimes(friday, friday, emptyList())))
        val grid = layoutWeekOccurrences(weekdays, emptyList(), emptyList(), policy, times, zone, 3, 60f)

        assertNull(grid.currentTimePosition(at(friday, 8, 30), zone))
        assertNull(grid.currentTimePosition(at(saturday, 8, 30), zone))
        assertNull(grid.currentTimePosition(at(monday.plusWeeks(1), 8, 30), zone))
    }

    @Test
    fun currentTimeUsesOnlyExtensionsWithMatchingBoundaryAnchors() {
        val tuesday = monday.plusDays(1)
        val template = course(21, 1, 1)
        val partialTimes = listOf(SectionTime("", ""), times[1], SectionTime("", ""))
        val policy = CourseCalendarPolicy(
            datedSectionTimes = listOf(DatedSectionTimes(tuesday, tuesday, partialTimes)),
            occurrenceOverrides = listOf(
                CourseOccurrenceOverride("early", template.id, monday, additional = true, startTime = LocalTime.of(6, 0), endTime = LocalTime.of(7, 0)),
                CourseOccurrenceOverride("late", template.id, monday, additional = true, startTime = LocalTime.of(17, 0), endTime = LocalTime.of(18, 0)),
            ),
        )
        val occurrences = resolve(semester, listOf(template), monday, tuesday, zone, times, policy)
        val grid = layoutWeekOccurrences(listOf(monday, tuesday), occurrences, emptyList(), policy, times, zone, 3, 60f)

        assertEquals(24f, grid.rows.first().top)
        assertEquals(24f, grid.height - grid.rows.last().bottom)
        assertEquals(12f, grid.currentTimePosition(at(monday, 4), zone))
        assertEquals(grid.height - 12f, grid.currentTimePosition(at(monday, 20), zone))
        assertNull(grid.currentTimePosition(at(tuesday, 8), zone))
        assertEquals(grid.rows[1].top, grid.currentTimePosition(at(tuesday, 9, 10), zone))
        assertNull(grid.currentTimePosition(at(tuesday, 20), zone))
    }

    @Test
    fun currentTimeFollowsDrawnEarlyAndLateCoursesWithOnlyAMiddleWindow() {
        val tuesday = monday.plusDays(1)
        val template = course(21, 1, 1)
        val partialTimes = listOf(SectionTime("", ""), times[1], SectionTime("", ""))
        val policy = CourseCalendarPolicy(
            datedSectionTimes = listOf(DatedSectionTimes(tuesday, tuesday, partialTimes)),
            occurrenceOverrides = listOf(
                CourseOccurrenceOverride(
                    "early", template.id, tuesday, additional = true,
                    startTime = LocalTime.of(6, 0), endTime = LocalTime.of(7, 0),
                ),
                CourseOccurrenceOverride(
                    "late", template.id, tuesday, additional = true,
                    startTime = LocalTime.of(17, 0), endTime = LocalTime.of(18, 0),
                ),
            ),
        )
        val occurrences = resolve(semester, listOf(template), tuesday, tuesday, zone, times, policy)
        val grid = layoutWeekOccurrences(listOf(tuesday), occurrences, emptyList(), policy, times, zone, 3, 60f)
        val early = grid.items.single { it.occurrence?.id?.variant == "extra-early" }
        val late = grid.items.single { it.occurrence?.id?.variant == "extra-late" }

        assertEquals(0f, grid.rows.first().top)
        assertEquals(grid.rows.last().bottom, grid.height)
        assertNull(grid.currentTimePosition(at(tuesday, 5, 59), zone))
        assertEquals(early.topDp, grid.currentTimePosition(at(tuesday, 6), zone))
        assertEquals(late.topDp, grid.currentTimePosition(at(tuesday, 17), zone))
        assertTrue(checkNotNull(grid.currentTimePosition(at(tuesday, 17, 30), zone)) < checkNotNull(late.bottomDp))
        assertNull(grid.currentTimePosition(at(tuesday, 18), zone))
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

    private fun at(date: LocalDate, hour: Int, minute: Int = 0): Instant =
        date.atTime(hour, minute).atZone(zone).toInstant()

    private fun course(id: Long, day: Int, section: Int) = Course(
        id = id, semesterId = semester.id, name = "课程 $id", dayOfWeek = day,
        startSection = section, duration = 1, startWeek = 1, endWeek = 16,
    )
}
