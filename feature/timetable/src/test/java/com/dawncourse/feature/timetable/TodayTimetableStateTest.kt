package com.dawncourse.feature.timetable

import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.CourseOccurrenceOverride
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.usecase.ResolveCourseOccurrencesUseCase
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TodayTimetableStateTest {
    private val monday = LocalDate.of(2026, 9, 7)
    private val zone = ZoneId.of("Asia/Shanghai")
    private val semester = Semester(5, 7, "秋季", monday.atStartOfDay(zone).toInstant().toEpochMilli(), 2)
    private val resolve = ResolveCourseOccurrencesUseCase()

    @Test
    fun todayGroupsKeepOrderAndPendingTimeContinuesToHideTomorrow() {
        val sections = listOf(
            SectionTime("07:00", "08:00"), SectionTime("08:00", "09:00"),
            SectionTime("08:30", "10:00"), SectionTime("09:00", "10:30"),
            SectionTime("11:00", "12:00"), SectionTime("12:00", "13:00"),
        )
        val courses = (1..7).map { section -> course(section.toLong(), day = 1, section = section) }
        val occurrences = resolveSemesterOccurrences(resolve, semester, courses, zone, sections, CourseCalendarPolicy())
        val during = stateAt(occurrences, monday, hour = 9)

        assertEquals(listOf(3L, 4L), during.active.courseIds())
        assertEquals(listOf(7L, 5L, 6L), during.upcoming.courseIds())
        assertEquals(listOf(1L, 2L), during.ended.courseIds())
        assertNull(during.tomorrow)

        val after = stateAt(occurrences, monday, hour = 13)
        assertTrue(after.active.isEmpty())
        assertEquals(listOf(7L), after.upcoming.courseIds())
        assertNull(after.tomorrow)
    }

    @Test
    fun lastEndRevealsExactTomorrowWithCalendarAdjustmentsAndMidnightReclassifiesIt() {
        val sunday = monday.plusDays(6)
        val mondayOfWeekTwo = sunday.plusDays(1)
        val courses = listOf(
            course(1, day = 7),
            course(2, day = 1).copy(weekType = Course.WEEK_TYPE_EVEN),
            course(3, day = 1).copy(weekType = Course.WEEK_TYPE_ODD),
            course(4, day = 2),
            course(5, day = 1),
        )
        val policy = CourseCalendarPolicy(occurrenceOverrides = listOf(
            CourseOccurrenceOverride("move", 4, mondayOfWeekTwo.plusDays(1), mondayOfWeekTwo, location = "B101"),
            CourseOccurrenceOverride("cancel", 5, mondayOfWeekTwo, cancelled = true),
        ))
        val sections = listOf(SectionTime("08:00", "09:00"))
        val occurrences = resolveSemesterOccurrences(resolve, semester, courses, zone, sections, policy)

        val before = stateAt(occurrences, sunday, hour = 7)
        assertEquals(listOf(1L), before.upcoming.courseIds())
        assertNull(before.tomorrow)
        assertNull(stateAt(occurrences, sunday, hour = 8).tomorrow)

        val atEnd = stateAt(occurrences, sunday, hour = 9)
        assertEquals(listOf(1L), atEnd.ended.courseIds())
        val tomorrow = requireNotNull(atEnd.tomorrow)
        assertEquals(mondayOfWeekTwo, tomorrow.date)
        assertEquals(listOf(2L, 4L), tomorrow.occurrences.courseIds())
        assertEquals("B101", tomorrow.occurrences.last().location)

        val afterMidnight = stateAt(occurrences, mondayOfWeekTwo, hour = 0)
        assertEquals(tomorrow.occurrences, afterMidnight.upcoming)
        assertTrue(afterMidnight.ended.isEmpty())
        assertNull(afterMidnight.tomorrow)
    }

    @Test
    fun freeTodayShowsEmptyTomorrowEvenWhenTheDayAfterHasAClass() {
        val occurrences = resolveSemesterOccurrences(
            resolve, semester, listOf(course(1, day = 3)), zone,
            listOf(SectionTime("08:00", "09:00")), CourseCalendarPolicy(),
        )
        assertTrue(occurrences.any { it.actualDate == monday.plusDays(2) })

        val tomorrow = requireNotNull(stateAt(occurrences, monday, hour = 9).tomorrow)
        assertEquals(monday.plusDays(1), tomorrow.date)
        assertTrue(tomorrow.occurrences.isEmpty())
    }

    @Test
    fun overnightAtSemesterEndHidesTomorrowUntilItsExactEnd() {
        val lastSunday = monday.plusWeeks(1).minusDays(1)
        val today = lastSunday.plusDays(1)
        val nextDate = today.plusDays(1)
        val policy = CourseCalendarPolicy(occurrenceOverrides = listOf(
            CourseOccurrenceOverride("move", 2, monday, nextDate),
        ))
        val occurrences = resolveSemesterOccurrences(
            resolve, semester.copy(weekCount = 1),
            listOf(course(1, day = 7).copy(endWeek = 1), course(2, day = 1, section = 2).copy(endWeek = 1)),
            zone, listOf(SectionTime("23:30", "01:00"), SectionTime("08:00", "09:00")), policy,
        )

        val overnight = stateAt(occurrences, today, hour = 0)
        assertEquals(lastSunday, overnight.active.single().actualDate)
        assertNull(overnight.tomorrow)

        val atEnd = stateAt(occurrences, today, hour = 1)
        assertTrue(atEnd.active.isEmpty())
        assertTrue(atEnd.ended.isEmpty())
        val tomorrow = requireNotNull(atEnd.tomorrow)
        assertEquals(nextDate, tomorrow.date)
        assertEquals(listOf(2L), tomorrow.occurrences.courseIds())
    }

    private fun stateAt(occurrences: List<CourseOccurrence>, date: LocalDate, hour: Int): TodayTimetableState {
        val now = date.atTime(hour, 0).atZone(zone).toInstant()
        return todayTimetableState(occurrences, now.atZone(zone).toLocalDate(), now)
    }

    private fun List<CourseOccurrence>.courseIds(): List<Long> = map { it.id.courseId }

    private fun course(id: Long, day: Int, section: Int = 1): Course = Course(
        id = id,
        semesterId = semester.id,
        name = "课程 $id",
        teacher = "",
        location = "A101",
        dayOfWeek = day,
        startSection = section,
        duration = 1,
        startWeek = 1,
        endWeek = 2,
    )
}
