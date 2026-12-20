package com.dawncourse.core.domain.usecase

import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrenceId
import com.dawncourse.core.domain.model.CourseOccurrenceOverride
import com.dawncourse.core.domain.model.CourseOccurrenceTimeStatus
import com.dawncourse.core.domain.model.DatedSectionTimes
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.model.TeachingDayOverride
import com.dawncourse.core.domain.model.TriggerKind
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 日期例外、生效作息、课次身份和导出共用事实。 */
class CourseCalendarTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val monday = LocalDate.parse("2026-09-07")
    private val semester = Semester(5, 7, "秋季", monday.atStartOfDay(zone).toInstant().toEpochMilli(), 5)
    private val course = Course(
        id = 19, semesterId = semester.id, name = "线性代数", dayOfWeek = 1,
        startSection = 1, duration = 1, startWeek = 1, endWeek = 5, weekType = Course.WEEK_TYPE_ODD,
    )
    private val times = listOf(SectionTime("08:00", "09:00"))
    private val resolve = ResolveCourseOccurrencesUseCase()

    @Test
    fun pinnedZoneResolvesTimesAcrossDstEvenWhenDeviceIsInAnotherZone() {
        val schoolZone = ZoneId.of("America/New_York")
        val first = LocalDate.parse("2026-03-02")
        val second = first.plusWeeks(1)
        val semester = semester.copy(startDate = first.atStartOfDay(schoolZone).toInstant().toEpochMilli())
        val weeklyCourse = course.copy(weekType = Course.WEEK_TYPE_ALL)
        val policy = CourseCalendarPolicy(timeZoneId = schoolZone.id)

        val occurrences = resolve(semester, listOf(weeklyCourse), first, second, zone, times, policy)
        assertEquals(listOf(1, 2), occurrences.map { it.teachingWeek })
        assertEquals(listOf(Instant.parse("2026-03-02T13:00:00Z"), Instant.parse("2026-03-09T12:00:00Z")),
            occurrences.map { it.startAt })
        assertEquals(occurrences, resolve(semester, listOf(weeklyCourse), first, second, schoolZone, times, policy))
    }

    @Test
    fun nonMondayTeachingWeeksResolveSourceDatesAndKeepTeachingParity() {
        val wednesday = monday.plusDays(2)
        val deviceZone = ZoneId.of("America/Los_Angeles")
        val semester = semester.copy(startDate = wednesday.atStartOfDay(zone).toInstant().toEpochMilli(), weekCount = 2)
        val policy = CourseCalendarPolicy(timeZoneId = zone.id)
        val oddDate = requireNotNull(semester.resolveTeachingWeekSourceDate(1, DayOfWeek.TUESDAY, deviceZone, policy))
        val evenDate = requireNotNull(semester.resolveTeachingWeekSourceDate(2, DayOfWeek.TUESDAY, deviceZone, policy))
        assertEquals(wednesday.plusDays(6), oddDate)
        assertEquals(wednesday.plusDays(13), evenDate)
        assertEquals(wednesday.minusDays(1), semester.resolveTeachingWeekSourceDate(
            1, DayOfWeek.TUESDAY, deviceZone, CourseCalendarPolicy(),
        ))
        assertEquals(null, semester.resolveTeachingWeekSourceDate(0, DayOfWeek.FRIDAY, deviceZone, policy))
        assertEquals(null, semester.resolveTeachingWeekSourceDate(3, DayOfWeek.FRIDAY, deviceZone, policy))

        val odd = course.copy(dayOfWeek = DayOfWeek.TUESDAY.value, endWeek = 2)
        val even = odd.copy(id = 20L, weekType = Course.WEEK_TYPE_EVEN)
        val firstTarget = wednesday.plusDays(10)
        val secondTarget = wednesday.plusDays(11)
        val days = listOf(
            TeachingDayOverride(firstTarget, teachingDate = oddDate, note = "套用第一周"),
            TeachingDayOverride(secondTarget, teachingDate = evenDate),
        )
        val mapped = resolve(semester, listOf(odd, even), firstTarget, secondTarget, deviceZone, times,
            policy.copy(teachingDayOverrides = days))
        assertEquals(listOf(odd.id, even.id), mapped.map { it.id.courseId })
        assertEquals(listOf(1, 2), mapped.map { it.teachingWeek })
        assertEquals(listOf(oddDate, evenDate), mapped.map { it.teachingDate })
    }

    @Test
    fun crossWeekMoveUsesTeachingParityAndActualDatedSchedule() {
        val saturday = monday.plusDays(12)
        val policy = CourseCalendarPolicy(
            defaultSectionTimes = times,
            datedSectionTimes = listOf(DatedSectionTimes(saturday, saturday, listOf(SectionTime("14:00", "15:00")))),
            teachingDayOverrides = listOf(TeachingDayOverride(saturday, teachingDate = monday, moveOriginal = true)),
        )
        val original = resolve(semester, listOf(course), monday, monday, zone, times).single()
        val moved = resolve(semester, listOf(course), monday, saturday, zone, times, policy).single()
        assertEquals(original.id, moved.id)
        assertEquals(saturday, moved.actualDate)
        assertEquals(1, moved.teachingWeek)
        assertEquals(LocalTime.of(14, 0), moved.startAt?.atZone(zone)?.toLocalTime())

        // 编辑整日移动后的这一次课，使用原教学日标识，实际日期仍为移动后的日期。
        val changed = CourseOccurrenceOverride(
            "room-and-time", course.id, moved.id.originalDate, moved.actualDate,
            location = "新教室", startTime = LocalTime.of(13, 30), endTime = LocalTime.of(14, 30),
        )
        val edited = resolve(semester, listOf(course), monday, saturday, zone, times,
            policy.copy(occurrenceOverrides = listOf(changed))).single()
        assertEquals(moved.id, edited.id)
        assertEquals(saturday, edited.actualDate)
        assertEquals("新教室", edited.location)
        assertEquals(LocalTime.of(13, 30), edited.startAt?.atZone(zone)?.toLocalTime())
        assertEquals(LocalTime.of(14, 30), edited.endAt?.atZone(zone)?.toLocalTime())
    }

    @Test
    fun cancellationAffectsOnlyOneCourseOnOneOriginalDate() {
        val laterMonday = monday.plusWeeks(2)
        val neighbor = course.copy(id = 20L)
        val policy = CourseCalendarPolicy(occurrenceOverrides = listOf(
            CourseOccurrenceOverride("cancel", course.id, monday, cancelled = true),
        ))
        val result = resolve(semester, listOf(course, neighbor), monday, laterMonday, zone, times, policy)
        assertEquals(listOf(neighbor.id), result.filter { it.actualDate == monday }.map { it.id.courseId })
        assertEquals(setOf(course.id, neighbor.id), result.filter { it.actualDate == laterMonday }.map { it.id.courseId }.toSet())
    }

    @Test
    fun applyingTeachingDayAsCopyKeepsItsIdentityWhenOriginalIsCancelled() {
        val copiedDate = monday.plusDays(2)
        val policy = CourseCalendarPolicy(
            teachingDayOverrides = listOf(TeachingDayOverride(copiedDate, teachingDate = monday)),
            occurrenceOverrides = listOf(CourseOccurrenceOverride("cancel-original", course.id, monday, cancelled = true)),
        )
        val copied = resolve(semester, listOf(course), monday, copiedDate, zone, times, policy).single()
        assertEquals(monday, copied.id.originalDate)
        assertEquals(copiedDate, copied.actualDate)
        assertEquals("day-$copiedDate", copied.id.variant)
    }

    @Test
    fun copiedOccurrenceAdjustmentKeepsSourceKeyAndRequiresItsTeachingDayRule() {
        val copiedDate = monday.plusDays(2)
        val destination = monday.plusDays(4)
        val copyDay = TeachingDayOverride(copiedDate, teachingDate = monday)
        val baseline = CourseCalendarPolicy(teachingDayOverrides = listOf(copyDay))
        val copy = resolve(semester, listOf(course), copiedDate, copiedDate, zone, times, baseline).single()
        val move = CourseOccurrenceOverride(
            "move-copy", course.id, monday, destination, location = "移动后的教室", sourceVariant = copy.id.variant,
        )
        val movedPolicy = baseline.copy(occurrenceOverrides = listOf(move))
        val results = resolve(semester, listOf(course), monday, destination, zone, times, movedPolicy)
        assertEquals(listOf(monday, destination), results.map { it.actualDate })
        assertEquals(null, results.first().id.variant)
        assertEquals(copy.id.stableKey, results.last().id.stableKey)
        assertEquals("移动后的教室", results.last().location)

        val cancelled = movedPolicy.copy(occurrenceOverrides = listOf(move.copy(cancelled = true)))
        assertEquals(monday, resolve(semester, listOf(course), monday, destination, zone, times, cancelled).single().actualDate)
        val undone = cancelled.copy(occurrenceOverrides = cancelled.occurrenceOverrides.filterNot { it.id == move.id })
        assertEquals(copy.id, resolve(semester, listOf(course), copiedDate, copiedDate, zone, times, undone).single().id)

        for (dayRules in listOf(emptyList(), listOf(copyDay.copy(teachingDate = monday.plusWeeks(2))))) {
            val orphaned = movedPolicy.copy(teachingDayOverrides = dayRules)
            assertTrue(resolve(semester, listOf(course), destination, destination, zone, times, orphaned).isEmpty())
        }
    }

    @Test
    fun rescheduledOccurrenceIsFoundInDestinationOnlyQueryWithOriginalId() {
        val destination = monday.plusDays(2)
        val original = resolve(semester, listOf(course), monday, monday, zone, times).single()
        val policy = CourseCalendarPolicy(occurrenceOverrides = listOf(
            CourseOccurrenceOverride("reschedule", course.id, monday, destination),
        ))
        assertTrue(resolve(semester, listOf(course), monday, monday, zone, times, policy).isEmpty())
        val moved = resolve(semester, listOf(course), destination, destination, zone, times, policy).single()
        assertEquals(original.id, moved.id)
        assertEquals(destination, moved.actualDate)
        assertEquals(monday, moved.teachingDate)
        assertEquals(LocalTime.of(8, 0), moved.startAt?.atZone(zone)?.toLocalTime())
    }

    @Test
    fun explicitMakeupOnClosedDateUsesOwnPlaceAndTimesAndCanBeRemoved() {
        val later = monday.plusDays(2)
        val policy = CourseCalendarPolicy(
            teachingDayOverrides = listOf(TeachingDayOverride(monday, later)),
            occurrenceOverrides = listOf(
                CourseOccurrenceOverride("makeup", course.id, monday, later, additional = true,
                    location = "补课教室", startTime = LocalTime.NOON, endTime = LocalTime.of(13, 0)),
            ),
        )
        val makeup = resolve(semester, listOf(course), monday, later, zone, emptyList(), policy).single()
        assertEquals("extra-makeup", makeup.id.variant)
        assertEquals("补课教室", makeup.location)
        assertEquals(CourseOccurrenceTimeStatus.CONFIGURED, makeup.timeStatus)
        assertTrue(resolve(semester, listOf(course), monday, later, zone, times,
            policy.copy(occurrenceOverrides = emptyList())).isEmpty())
    }

    @Test
    fun invalidEndLeavesVisibleClassWithoutAnyAlarm() {
        val occurrences = resolve(semester, listOf(course), monday, monday, zone, listOf(SectionTime("08:00", "缺失")))
        assertEquals(CourseOccurrenceTimeStatus.NEEDS_CONFIGURATION, occurrences.single().timeStatus)
        val triggers = GenerateDailyDesiredTriggersUseCase()(
            7, monday.atStartOfDay(zone).toInstant(), occurrences,
            AppSettings(enableClassReminder = true, enableAutoMute = true),
        )
        assertTrue(triggers.isEmpty())
    }

    @Test
    fun legacyWeekCanMoveToDatedMidnightScheduleInTheDeviceZone() {
        val deviceZone = ZoneId.of("America/Los_Angeles")
        val shortSemester = semester.copy(weekCount = 3, startDate = monday.atStartOfDay(deviceZone).toInstant().toEpochMilli())
        val historical = course.copy(startWeek = 5, endWeek = 5)
        val teachingDay = monday.plusWeeks(4)
        val destination = teachingDay.plusDays(2)
        val policy = CourseCalendarPolicy(
            teachingDayOverrides = listOf(TeachingDayOverride(destination, teachingDate = teachingDay, moveOriginal = true)),
            datedSectionTimes = listOf(DatedSectionTimes(destination, destination, listOf(SectionTime("23:00", "24:00")))),
        )
        assertEquals(5, shortSemester.effectiveTeachingWeekCount(listOf(historical)))
        assertTrue(shortSemester.hasTeachingOccurrence(historical, teachingDay, deviceZone))
        val occurrence = resolve(shortSemester, listOf(historical), teachingDay, destination, deviceZone, emptyList(), policy).single()
        val start = Instant.parse("2026-10-08T06:00:00Z")
        val end = Instant.parse("2026-10-08T07:00:00Z")
        assertEquals(5, occurrence.teachingWeek)
        assertEquals(start, occurrence.startAt)
        assertEquals(end, occurrence.endAt)
        val triggers = GenerateTriggerHorizonUseCase(GenerateDailyDesiredTriggersUseCase())(
            shortSemester.profileId, destination, 1, destination.atStartOfDay(deviceZone).toInstant(), deviceZone,
            shortSemester, listOf(historical), AppSettings(enableClassReminder = true, reminderMinutes = 0, enableAutoMute = true), policy,
        )
        assertEquals(start, triggers.single { it.key.kind == TriggerKind.REMINDER }.triggerAt)
        assertEquals(end, triggers.single { it.key.kind == TriggerKind.UNMUTE }.triggerAt)

        val ics = GenerateIcsUseCase()(listOf(historical), shortSemester, emptyList(), policy, deviceZone)
        assertTrue(ics.contains("DTSTART:20261008T060000Z"))
        assertTrue(ics.contains("DTEND:20261008T070000Z"))
        assertTrue(GenerateIcsUseCase()(listOf(historical), shortSemester, times).contains("BEGIN:VEVENT"))
    }

    @Test
    fun midnightBoundaryIsAcceptedOnlyAsAnExactEndTime() {
        for (invalid in listOf(SectionTime("24:00", "01:00"), SectionTime("23:00", "24:01"))) {
            val occurrence = resolve(semester, listOf(course), monday, monday, zone, listOf(invalid)).single()
            assertEquals(CourseOccurrenceTimeStatus.NEEDS_CONFIGURATION, occurrence.timeStatus)
        }
    }

    @Test
    fun mixedSchedulesAndPartialOverridesResolveMidnightByEndpointAcrossTheSemester() {
        val secondMonday = monday.plusWeeks(1)
        val afterSemester = monday.plusWeeks(5)
        val weekly = course.copy(weekType = Course.WEEK_TYPE_ALL)
        val even = course.copy(id = 20, name = "概率论", weekType = Course.WEEK_TYPE_EVEN)
        val policy = CourseCalendarPolicy(
            defaultSectionTimes = listOf(SectionTime("8:00", "24:00")),
            datedSectionTimes = listOf(
                DatedSectionTimes(secondMonday, secondMonday, listOf(SectionTime("24:00", "24:00"))),
            ),
            occurrenceOverrides = listOf(
                CourseOccurrenceOverride("even-start", even.id, secondMonday, startTime = LocalTime.of(8, 0)),
                CourseOccurrenceOverride(
                    "makeup", weekly.id, monday, afterSemester,
                    additional = true, endTime = LocalTime.of(9, 30),
                ),
            ),
        )

        val result = resolve(semester, listOf(even, weekly), monday, afterSemester, zone, times, policy)
        assertEquals(listOf(
            CourseOccurrenceId(weekly.id, monday),
            CourseOccurrenceId(weekly.id, secondMonday),
            CourseOccurrenceId(even.id, secondMonday),
            CourseOccurrenceId(weekly.id, monday.plusWeeks(2)),
            CourseOccurrenceId(weekly.id, monday.plusWeeks(3)),
            CourseOccurrenceId(even.id, monday.plusWeeks(3)),
            CourseOccurrenceId(weekly.id, monday.plusWeeks(4)),
            CourseOccurrenceId(weekly.id, monday, "extra-makeup"),
        ), result.map { it.id })
        assertEquals(listOf(1, 2, 2, 3, 4, 4, 5, 1), result.map { it.teachingWeek })

        val (first, unconfigured, overridden) = result
        assertEquals(monday.atTime(8, 0).atZone(zone).toInstant(), first.startAt)
        assertEquals(monday.plusDays(1).atStartOfDay(zone).toInstant(), first.endAt)
        assertEquals(CourseOccurrenceTimeStatus.NEEDS_CONFIGURATION, unconfigured.timeStatus)
        assertEquals(null, unconfigured.startAt)
        assertEquals(null, unconfigured.endAt)
        assertEquals(secondMonday.atTime(8, 0).atZone(zone).toInstant(), overridden.startAt)
        assertEquals(secondMonday.plusDays(1).atStartOfDay(zone).toInstant(), overridden.endAt)
        assertEquals(afterSemester, result.last().actualDate)
        assertEquals(afterSemester.atTime(8, 0).atZone(zone).toInstant(), result.last().startAt)
        assertEquals(afterSemester.atTime(9, 30).atZone(zone).toInstant(), result.last().endAt)
    }

    @Test
    fun iCalStartsOnActualOddWeekAndRepeatedExportKeepsUid() {
        val oddCourse = course.copy(startWeek = 2)
        val useCase = GenerateIcsUseCase()
        val output = useCase(listOf(oddCourse), semester, times)
        val again = useCase(listOf(oddCourse.copy(note = "备注")), semester, times)
        assertTrue(output.contains("DTSTART:20260921T000000Z"))
        assertTrue(output.contains("RRULE:FREQ=WEEKLY;INTERVAL=2;COUNT=2"))
        assertEquals(output.lineSequence().first { it.startsWith("UID:") }, again.lineSequence().first { it.startsWith("UID:") })
        val evenWeekOnly = course.copy(id = 20, startWeek = 2, endWeek = 2, weekType = Course.WEEK_TYPE_ALL)
        assertTrue(DetectConflictUseCase()(oddCourse, listOf(evenWeekOnly)).isEmpty())
    }
}
