package com.dawncourse.feature.availability

import com.dawncourse.core.domain.availability.AvailabilityInterval
import com.dawncourse.core.domain.availability.AvailabilityProfile
import com.dawncourse.core.domain.availability.AvailabilityState
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/** 局部显示范围用于判断忙闲，写回始终使用 VM 生成的原切片。 */
internal data class AvailabilityHourSlice(
    val visible: AvailabilityInterval,
    val slot: AvailabilityInterval,
)

/** 夏令时回拨时，同一天同一钟面小时可对应不同的实际时间区间。 */
internal data class AvailabilityHour(
    val date: LocalDate,
    val hour: Int,
    val slices: List<AvailabilityHourSlice>,
    val complete: Boolean,
) {
    val interval = AvailabilityInterval(slices.first().visible.start, slices.last().visible.end)

    /** 整小时快捷操作仅适用于四个完整且可写回的原切片。 */
    fun canToggleWhole(coverage: AvailabilityInterval): Boolean =
        complete && slices.size == 4 && slices.all { (visible, slot) ->
            visible == slot && Duration.between(slot.start, slot.end) == Duration.ofMinutes(15) &&
                slot.intersection(coverage) == slot
        }

    /** 根据点击时的状态补齐目标状态，已满足的切片保持原样。 */
    fun blockChanges(
        coverage: AvailabilityInterval,
        ownBlocked: Set<AvailabilityInterval>,
        block: Boolean,
    ): List<AvailabilityInterval> = if (canToggleWhole(coverage)) {
        slices.map(AvailabilityHourSlice::slot).filter { (it in ownBlocked) != block }
    } else {
        emptyList()
    }
}

private data class WallHour(val date: LocalDate, val hour: Int, val offset: ZoneOffset)

/** 真实时间轴按钟面整点和时区转换边界切开，跳过的钟面小时不生成可点格。 */
internal fun availabilityHours(slots: List<AvailabilityInterval>, zone: ZoneId): List<AvailabilityHour> {
    val groups = mutableMapOf<WallHour, MutableList<AvailabilityHourSlice>>()
    slots.forEach { slot ->
        var start = slot.start
        while (start < slot.end) {
            val local = start.atZone(zone)
            val nextHour = local.toLocalDateTime().truncatedTo(ChronoUnit.HOURS)
                .plusHours(1).toInstant(local.offset)
            val nextTransition = zone.rules.nextTransition(start)?.instant ?: slot.end
            val end = minOf(slot.end, nextHour, nextTransition)
            val key = WallHour(local.toLocalDate(), local.hour, local.offset)
            groups.getOrPut(key, ::mutableListOf).add(AvailabilityHourSlice(AvailabilityInterval(start, end), slot))
            start = end
        }
    }
    return groups.map { (key, slices) ->
        val start = slices.first().visible.start
        val end = slices.last().visible.end
        val complete = start.atOffset(key.offset).toLocalTime().let { it == it.truncatedTo(ChronoUnit.HOURS) } &&
            Duration.between(start, end) == Duration.ofHours(1) &&
            slices.zipWithNext().all { (first, second) -> first.visible.end == second.visible.start }
        AvailabilityHour(key.date, key.hour, slices, complete)
    }
}

internal data class AvailabilityHourSummary(val free: Int, val hasUnknown: Boolean, val hasBusy: Boolean)

/** 逐成员求四段都为 FREE 的交集，保留任一切片的未知状态。 */
internal fun AvailabilityHour.summarize(
    profiles: List<AvailabilityProfile>,
    evaluatedAt: Instant,
): AvailabilityHourSummary {
    var free = 0
    var hasUnknown = !complete
    var hasBusy = false
    profiles.forEach { profile ->
        var alwaysFree = complete
        slices.forEach { slice ->
            when (profile.state(slice.visible, evaluatedAt)) {
                AvailabilityState.FREE -> Unit
                AvailabilityState.BUSY -> { hasBusy = true; alwaysFree = false }
                AvailabilityState.UNKNOWN -> { hasUnknown = true; alwaysFree = false }
            }
        }
        if (alwaysFree) free++
    }
    return AvailabilityHourSummary(free, hasUnknown, hasBusy)
}
