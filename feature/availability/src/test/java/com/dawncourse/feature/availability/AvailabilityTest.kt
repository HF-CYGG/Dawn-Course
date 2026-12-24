package com.dawncourse.feature.availability

import com.dawncourse.core.domain.availability.Availability
import com.dawncourse.core.domain.availability.AvailabilityInterval
import com.dawncourse.core.domain.availability.AvailabilityProfile
import com.dawncourse.core.domain.availability.AvailabilityState
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.model.ScheduleSnapshot
import com.dawncourse.core.domain.model.ScopeRevision
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.usecase.ResolveCourseOccurrencesUseCase
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AvailabilityTest {
    private val base = Instant.parse("2026-12-14T08:00:00Z")
    private val now = base.minusSeconds(30)

    @Test fun exactIntervalsDistinguishTouchingBusyUnknownAndExpired() {
        val own = AvailabilityProfile(span(0, 180), listOf(span(20, 45)), listOf(span(110, 120)), base.plusSeconds(9000))
        val peer = AvailabilityProfile(span(10, 180), listOf(span(45, 60)), emptyList(), base.plusSeconds(8000), listOf(span(90, 100)))
        assertEquals(AvailabilityState.FREE, own.state(span(45, 60), now))
        assertEquals(AvailabilityState.BUSY, peer.state(span(45, 60), now))
        assertEquals(AvailabilityState.UNKNOWN, peer.state(span(0, 10), now))
        assertEquals(AvailabilityState.UNKNOWN, own.state(span(110, 115), now))
        assertEquals(listOf(span(60, 90), span(120, 180)), Availability.commonFree(listOf(own, peer), span(0, 180),
            now, Duration.ofMinutes(30)))
        assertTrue(Availability.commonFree(listOf(own, peer), span(0, 180), peer.expiresAt).isEmpty())
    }

    @Test fun oneHundredMembersKeepUnknownOutOfFreeTotals() {
        val slot = span(0, 30)
        val profiles = List(100) { index ->
            AvailabilityProfile(span(0, 150), if (index in 0..24) listOf(slot) else emptyList(),
                if (index in 25..49) listOf(slot) else emptyList(), base.plusSeconds(8000))
        }
        val cell = Availability.heatmap(profiles, listOf(slot), now).single()
        assertEquals(listOf(50, 25, 25), listOf(cell.free, cell.busy, cell.unknown))
    }

    @Test fun quarterHourHeatmapKeepsShorterExactCommonFreeTimes() {
        val window = span(0, 32)
        val own = AvailabilityProfile(window, listOf(span(0, 3), span(11, 32)), emptyList(), base.plusSeconds(9000))
        val peer = AvailabilityProfile(window, listOf(span(0, 5), span(10, 32)), emptyList(), base.plusSeconds(9000))
        val slots = Availability.heatmapSlots(window)
        assertEquals(listOf(span(0, 15), span(15, 30), span(30, 32)), slots)
        assertEquals(0, Availability.heatmap(listOf(own, peer), slots, now).first().free)
        assertEquals(listOf(span(5, 10)), Availability.commonFree(listOf(own, peer), window, now))
    }

    @Test fun expiryRearmsWhenFirstWakeIsLessThanOneMillisecondEarly() = runBlocking {
        val deadline = base.plusNanos(1_200_000)
        var clock = base
        val waits = mutableListOf<Long>()
        awaitAvailabilityExpiry(deadline, now = { clock }, pause = { millis ->
            waits += millis
            clock = if (waits.size == 1) deadline.minusNanos(600_000) else deadline
        })
        assertEquals(listOf(2L, 1L), waits)
        assertEquals(deadline, clock)
    }

    @Test fun snapshotUsesRealCrossMidnightAndUnconfiguredOccurrences() {
        val monday = LocalDate.of(2026, 12, 14)
        val tuesday = monday.plusDays(1)
        val wednesday = monday.plusDays(2)
        val zone = ZoneId.of("Asia/Shanghai")
        val semester = Semester(id = 23, profileId = 2, name = "Fall", startDate = monday.atStartOfDay(zone).toInstant().toEpochMilli())
        val courses = listOf(
            Course(id = 1, semesterId = 23, name = "Night", dayOfWeek = 1, startSection = 1, duration = 1, startWeek = 1, endWeek = 2),
            Course(id = 2, semesterId = 23, name = "Missing", dayOfWeek = 2, startSection = 3, duration = 1, startWeek = 1, endWeek = 2),
        )
        val times = listOf(SectionTime("23:40", "00:20"))
        val policy = CourseCalendarPolicy(timeZoneId = "Asia/Shanghai")
        val occurs = ResolveCourseOccurrencesUseCase()(semester, courses, monday, wednesday, zone, times, policy)
        val snapshot = ScheduleSnapshot(ScheduleScope("source", 23), ScopeRevision("epoch", 2), semester, courses, policy, zone,
            times, monday, wednesday, occurs)
        val profile = Availability.fromSnapshot(snapshot, tuesday, wednesday, start(wednesday, zone).plusSeconds(90000))
        val crossing = AvailabilityInterval(start(tuesday, zone), start(tuesday, zone).plusSeconds(1200))
        assertEquals(listOf(crossing), profile.busy)
        assertEquals(AvailabilityState.BUSY, profile.state(crossing, now))
        assertEquals(AvailabilityState.UNKNOWN, profile.state(AvailabilityInterval(crossing.end, start(wednesday, zone)), now))
    }

    private fun start(date: LocalDate, zone: ZoneId): Instant = date.atStartOfDay(zone).toInstant()
    private fun span(first: Long, last: Long): AvailabilityInterval =
        AvailabilityInterval(base.plusSeconds(first * 60), base.plusSeconds(last * 60))
}
