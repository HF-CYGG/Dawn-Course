package com.dawncourse.feature.availability

import com.dawncourse.core.domain.availability.Availability
import com.dawncourse.core.domain.availability.AvailabilityInterval
import com.dawncourse.core.domain.availability.AvailabilityProfile
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AvailabilityHeatmapTest {
    private val base = Instant.parse("2026-12-17T08:00:00Z")

    /** 四段各有一人空闲，只有覆盖每一段的同一人才能计入整小时。 */
    @Test fun changingMembershipDoesNotCountAsFreeThroughout() {
        val window = span(0, 60)
        val hour = availabilityHours(Availability.heatmapSlots(window), ZoneOffset.UTC).single()
        val leftBusy = profile(window, busy = listOf(span(0, 30)))
        val rightBusy = profile(window, busy = listOf(span(30, 60)))
        assertEquals(AvailabilityHourSummary(0, hasUnknown = false, hasBusy = true),
            hour.summarize(listOf(leftBusy, rightBusy), base))
        assertEquals(1, hour.summarize(listOf(leftBusy, rightBusy, profile(window)), base).free)
    }

    /** 过期和快照覆盖不足始终使受影响成员失去整小时空闲资格。 */
    @Test fun expiredAndOutOfCoverageMembersRemainUnknown() {
        val window = span(0, 60)
        val hour = availabilityHours(Availability.heatmapSlots(window), ZoneOffset.UTC).single()
        val expired = profile(window, expires = base)
        val short = profile(span(15, 60))
        assertEquals(AvailabilityHourSummary(1, hasUnknown = true, hasBusy = false),
            hour.summarize(listOf(profile(window), expired, short), base))
        assertEquals(AvailabilityHourSummary(0, hasUnknown = true, hasBusy = false),
            hour.summarize(listOf(profile(window, unknown = listOf(span(30, 35)))), base))
    }

    /** 混合屏蔽补齐未屏蔽切片，重复同一目标没有额外操作。 */
    @Test fun wholeHourOnlyTogglesOriginalSlotsThatNeedTheRequestedState() {
        val window = span(0, 60)
        val slots = Availability.heatmapSlots(window)
        val hour = availabilityHours(slots, ZoneOffset.UTC).single()
        val mixed = setOf(slots[0], slots[2])
        assertEquals(listOf(slots[1], slots[3]), hour.blockChanges(window, mixed, block = true))
        assertEquals(emptyList<AvailabilityInterval>(), hour.blockChanges(window, slots.toSet(), block = true))
        assertEquals(slots, hour.blockChanges(window, slots.toSet(), block = false))
        assertEquals(emptyList<AvailabilityInterval>(), hour.blockChanges(span(0, 45), mixed, block = true))
    }

    /** 回拨的两个小时可分别改写，向前跳过的小时没有切片。 */
    @Test fun daylightSavingOverlapAndGapKeepDistinctActualSlots() {
        val zone = ZoneId.of("America/New_York")
        val autumn = hoursOn(LocalDate.of(2026, 11, 1), zone)
        val firstAndSecond = autumn.filter { it.hour == 1 }
        assertEquals(25, autumn.size)
        assertEquals(listOf(Instant.parse("2026-11-01T05:00:00Z"), Instant.parse("2026-11-01T06:00:00Z")),
            firstAndSecond.map { it.interval.start })
        val coverage = AvailabilityInterval(autumn.first().interval.start, autumn.last().interval.end)
        assertEquals(List(2) { 4 }, firstAndSecond.map { it.blockChanges(coverage, emptySet(), block = true).size })
        assertTrue(firstAndSecond[0].slices.map { it.slot }.intersect(firstAndSecond[1].slices.map { it.slot }.toSet()).isEmpty())

        val spring = hoursOn(LocalDate.of(2026, 3, 8), zone)
        assertEquals(23, spring.size)
        assertFalse(spring.any { it.hour == 2 })
    }

    /** 半小时跳转与覆盖首尾都只展示实际范围，跨整点的切片仍保留原始区间。 */
    @Test fun partialHoursKeepExactSlicesAndDisableWholeHourChanges() {
        val lordHowe = hoursOn(LocalDate.of(2026, 10, 4), ZoneId.of("Australia/Lord_Howe"))
        val shortened = lordHowe.single { it.hour == 2 }
        assertFalse(shortened.complete)
        assertEquals(2, shortened.slices.size)

        val window = span(7, 75)
        val slots = Availability.heatmapSlots(window)
        val hours = availabilityHours(slots, ZoneOffset.UTC)
        assertEquals(listOf(span(7, 60), span(60, 75)), hours.map { it.interval })
        assertEquals(slots[3], hours[0].slices.last().slot)
        assertEquals(slots[3], hours[1].slices.first().slot)
        assertEquals(span(60, 67), hours[1].slices.first().visible)
        assertTrue(hours.all { !it.canToggleWhole(window) && it.summarize(listOf(profile(window)), base).hasUnknown })
    }

    /** 推荐保留不足一分钟的端点，小数秒不舍入，普通分钟范围保持简洁。 */
    @Test fun recommendationTimePreservesEndpointPrecision() {
        val format = AvailabilityFormat(ZoneOffset.UTC, Locale.US, "EEE MMM d")
        assertEquals("Thu Dec 17 · 08:00:10–08:00:50",
            format.span(AvailabilityInterval(base.plusSeconds(10), base.plusSeconds(50)), includeDate = true))
        assertEquals("Thu Dec 17 · 08:00:00–08:00:00.000000001",
            format.span(AvailabilityInterval(base, base.plusNanos(1)), includeDate = true))
        assertEquals("Thu Dec 17 · 08:00–08:15", format.span(span(0, 15), includeDate = true))
    }

    /** 回拨前后同名的时间必须有偏移，跨午夜保留两端的日期。 */
    @Test fun recommendationTimeKeepsOffsetAndDateAtExactBoundaries() {
        val zone = ZoneId.of("America/New_York")
        val format = AvailabilityFormat(zone, Locale.US, "EEE MMM d")
        val first = Instant.parse("2026-11-01T05:30:10Z")
        val second = first.plusSeconds(3600)
        assertEquals("Sun Nov 1 · 01:30:10 -04:00–01:30:10 -05:00",
            format.span(AvailabilityInterval(first, second), includeDate = true))
        assertEquals("Sun Nov 1 · 01:30:10 -05:00–01:30:50 -05:00",
            format.span(AvailabilityInterval(second, second.plusSeconds(40)), includeDate = true))
        val midnight = Instant.parse("2026-11-02T05:00:00Z")
        assertEquals("Sun Nov 1 · 23:59:50–Mon Nov 2 · 00:00:10",
            format.span(AvailabilityInterval(midnight.minusSeconds(10), midnight.plusSeconds(10)), includeDate = true))
    }

    private fun hoursOn(day: LocalDate, zone: ZoneId): List<AvailabilityHour> {
        val window = AvailabilityInterval(day.atStartOfDay(zone).toInstant(), day.plusDays(1).atStartOfDay(zone).toInstant())
        return availabilityHours(Availability.heatmapSlots(window), zone)
    }

    private fun profile(
        window: AvailabilityInterval,
        busy: List<AvailabilityInterval> = emptyList(),
        unknown: List<AvailabilityInterval> = emptyList(),
        expires: Instant = base.plusSeconds(86400),
    ) = AvailabilityProfile(window, busy, unknown, expires)

    private fun span(first: Long, last: Long) =
        AvailabilityInterval(base.plusSeconds(first * 60), base.plusSeconds(last * 60))
}
