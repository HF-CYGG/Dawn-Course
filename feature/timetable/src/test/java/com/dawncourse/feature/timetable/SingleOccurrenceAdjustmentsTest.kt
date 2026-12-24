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
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 覆盖实际课次身份、过期操作保护和表单时间校验。 */
class SingleOccurrenceAdjustmentsTest {
    private val monday = LocalDate.parse("2026-09-07")
    private val zone = ZoneId.of("Asia/Shanghai")
    private val semester = Semester(5, 7, "秋季", monday.atStartOfDay(zone).toInstant().toEpochMilli(), 5)
    private val course = Course(
        id = 19, semesterId = semester.id, name = "基础代数", location = "A101",
        dayOfWeek = 1, startSection = 1, duration = 1, startWeek = 1, endWeek = 5,
    )
    private val times = listOf(SectionTime("08:00", "09:00"))
    private val resolve = ResolveCourseOccurrencesUseCase()
    private val adjustments = SingleOccurrenceAdjustments(resolve)

    @Test
    fun wholeDayMoveRetainsOriginalIdentityWhenMovingAgain() {
        val thursday = monday.plusDays(3)
        val friday = monday.plusDays(4)
        val policy = CourseCalendarPolicy(
            teachingDayOverrides = listOf(TeachingDayOverride(thursday, teachingDate = monday, moveOriginal = true)),
            datedSectionTimes = listOf(DatedSectionTimes(friday, friday, listOf(SectionTime("15:00", "16:00")))),
        )
        val source = on(thursday, policy).single()
        val updated = apply(policy, CourseAdjustmentRequest(CourseAdjustmentKind.MOVE, course, source, null, friday))
        val moved = on(friday, updated).single()
        assertEquals(monday, moved.id.originalDate)
        assertEquals(LocalTime.of(15, 0), moved.startAt?.atZone(zone)?.toLocalTime())
        assertTrue(on(thursday, updated).isEmpty())
        assertEquals(monday.plusWeeks(1), on(monday.plusWeeks(1), updated).single().actualDate)
        assertEquals(policy, adjustments.undo(updated, updated.occurrenceOverrides.single()))
    }

    @Test
    fun cancellingTeachingDayCopyLeavesOriginalUntouched() {
        val date = monday.plusDays(3)
        val policy = CourseCalendarPolicy(teachingDayOverrides = listOf(TeachingDayOverride(date, teachingDate = monday)))
        val copy = on(date, policy).single()
        val stopped = apply(policy, CourseAdjustmentRequest(CourseAdjustmentKind.STOP, course, copy, null, date))
        assertEquals("day-$date", stopped.occurrenceOverrides.single().sourceVariant)
        assertTrue(on(date, stopped).isEmpty())
        assertNull(on(monday, stopped).single().id.variant)
        val undone = adjustments.undo(stopped, stopped.occurrenceOverrides.single())
        assertEquals(copy.id, on(date, undone).single().id)
    }

    @Test
    fun additionalChangesTouchOnlyTheSpecifiedRecordAndRejectStaleUndo() {
        val date = monday.plusDays(2)
        val first = CourseOccurrenceOverride(
            "a", course.id, monday, date, additional = true, location = "A201",
            startTime = LocalTime.of(14, 0), endTime = LocalTime.of(15, 30),
        )
        val other = first.copy(id = "b", location = "B201")
        val policy = CourseCalendarPolicy(occurrenceOverrides = listOf(first, other))
        val selected = on(date, policy).single { it.id.variant == "extra-a" }
        val updated = apply(
            policy, CourseAdjustmentRequest(CourseAdjustmentKind.ROOM, course, selected, first, date, "C301"),
        )
        assertEquals(listOf("C301", "B201"), on(date, updated).map { it.location })
        assertEquals("A101", on(monday, updated).single().location)
        val stale = assertThrows(CourseAdjustmentRejected::class.java) { adjustments.undo(updated, first) }
        assertTrue(stale.message.orEmpty().contains("已变更"))
        val changed = updated.occurrenceOverrides.first()
        val stopped = apply(
            updated, CourseAdjustmentRequest(CourseAdjustmentKind.STOP, course, on(date, updated).first(), changed, date),
        )
        assertEquals("extra-b", on(date, stopped).single().id.variant)
        val restored = adjustments.undo(stopped, stopped.occurrenceOverrides.first())
        val restoredOccurrence = on(date, restored).single { it.id.variant == "extra-a" }
        assertEquals("C301", restoredOccurrence.location)
        assertEquals(LocalTime.of(14, 0), restoredOccurrence.startAt?.atZone(zone)?.toLocalTime())
        assertEquals(LocalTime.of(15, 30), restoredOccurrence.endAt?.atZone(zone)?.toLocalTime())
        assertEquals(other, adjustments.undo(restored, restored.occurrenceOverrides.first()).occurrenceOverrides.single())
    }

    @Test
    fun undoChoicesPrioritizeTheSelectedActualOccurrenceAndKeepStoppedClassesReachable() {
        val nextMonday = monday.plusWeeks(1)
        val selectedRule = CourseOccurrenceOverride("selected", course.id, monday, location = "新教室")
        val stopped = CourseOccurrenceOverride("stopped", course.id, nextMonday, cancelled = true)
        val otherCourse = stopped.copy(id = "other", courseId = course.id + 1)
        val policy = CourseCalendarPolicy(occurrenceOverrides = listOf(otherCourse, stopped, selectedRule))
        val actual = on(monday, policy).single()

        assertTrue(on(nextMonday, policy).isEmpty())
        assertEquals(listOf(selectedRule, stopped), occurrenceUndoRecords(policy, course.id, actual))
        assertEquals(listOf(stopped), occurrenceUndoRecords(policy, course.id, null))
    }

    @Test
    fun missingTargetTimesRejectsBlankInputAndSupportsExplicitOvernightTimes() {
        val date = monday.plusDays(2)
        val policy = CourseCalendarPolicy(datedSectionTimes = listOf(DatedSectionTimes(date, date, emptyList())))
        val request = CourseAdjustmentRequest(CourseAdjustmentKind.ADD, course, null, null, date)
        assertThrows(CourseAdjustmentRejected::class.java) { apply(policy, request) }
        val added = apply(policy, request.copy(start = LocalTime.of(23, 0), end = LocalTime.of(0, 15)))
        val actual = on(date, added).single()
        assertEquals(date.plusDays(1), actual.endAt?.atZone(zone)?.toLocalDate())
        assertEquals("extra-new", actual.id.variant)
        assertEquals(1, on(monday, added).size)
        assertNull(parseAdjustmentDate("2026-02-30"))
        assertNull(parseAdjustmentTimes("08:00", ""))
        assertNull(parseAdjustmentTimes("08:00", "08:00"))
    }

    @Test
    fun currentScheduleMustStillMatchTheSelectedOccurrenceEvenWhenItsIdIsUnchanged() {
        val source = on(monday, CourseCalendarPolicy()).single()
        val current = CourseCalendarPolicy(defaultSectionTimes = listOf(SectionTime("09:00", "10:00")))
        assertEquals(source.id, on(monday, current).single().id)
        val staleStop = CourseAdjustmentRequest(CourseAdjustmentKind.STOP, course, source, null, monday)
        val rejected = assertThrows(CourseAdjustmentRejected::class.java) { apply(current, staleStop) }
        assertTrue(rejected.message.orEmpty().contains("课次已变更"))
        assertTrue(current.occurrenceOverrides.isEmpty())
    }

    @Test
    fun makeupAndMoveRejectTheNewYorkDstGapOnAShanghaiDevice() {
        val effective = ZoneId.of("America/New_York")
        val springMonday = LocalDate.parse("2027-03-08")
        val dstSunday = springMonday.plusDays(6)
        val springSemester = semester.copy(startDate = springMonday.atStartOfDay(effective).toInstant().toEpochMilli())
        val policy = CourseCalendarPolicy(timeZoneId = effective.id)
        val source = resolve(springSemester, listOf(course), springMonday, springMonday, zone, times, policy).single()
        val missing = LocalTime.of(2, 30)
        val validStart = LocalTime.of(3, 30)
        val end = LocalTime.of(4, 15)
        val move = CourseAdjustmentRequest(CourseAdjustmentKind.MOVE, course, source, null, dstSunday, start = missing, end = end)
        val makeup = move.copy(kind = CourseAdjustmentKind.ADD, source = null)

        listOf(move, makeup).forEach { request ->
            val rejected = assertThrows(CourseAdjustmentRejected::class.java) {
                adjustments.apply(policy, springSemester, zone, times, request, "dst-gap")
            }
            assertTrue(rejected.message.orEmpty().contains("学期时区"))
            val valid = adjustments.apply(policy, springSemester, zone, times, request.copy(start = validStart), "valid")
            val actual = resolve(springSemester, listOf(course), dstSunday, dstSunday, zone, times, valid).single()
            assertEquals(dstSunday.atTime(validStart).atZone(effective).toInstant(), actual.startAt)
        }

        val devicePolicy = policy.copy(timeZoneId = null)
        val accepted = adjustments.apply(devicePolicy, springSemester, zone, times, makeup, "fallback-zone")
        val deviceOccurrence = resolve(springSemester, listOf(course), dstSunday, dstSunday, zone, times, accepted).single()
        assertEquals(dstSunday.atTime(missing).atZone(zone).toInstant(), deviceOccurrence.startAt)
    }

    @Test
    fun makeupUsingDatedSectionTimesAlsoRejectsTheSemesterDstGap() {
        val date = LocalDate.parse("2027-03-14")
        val policy = CourseCalendarPolicy(
            timeZoneId = "America/New_York",
            datedSectionTimes = listOf(DatedSectionTimes(date, date, listOf(SectionTime("02:30", "04:15")))),
        )
        val request = CourseAdjustmentRequest(CourseAdjustmentKind.ADD, course, null, null, date)
        val rejected = assertThrows(CourseAdjustmentRejected::class.java) { apply(policy, request) }
        assertTrue(rejected.message.orEmpty().contains("学期时区"))
        assertTrue(policy.occurrenceOverrides.isEmpty())
    }

    private fun on(date: LocalDate, policy: CourseCalendarPolicy) =
        resolve(semester, listOf(course), date, date, zone, times, policy)

    private fun apply(policy: CourseCalendarPolicy, request: CourseAdjustmentRequest) =
        adjustments.apply(policy, semester, zone, times, request, "new")
}
