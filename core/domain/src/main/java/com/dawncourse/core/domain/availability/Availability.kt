package com.dawncourse.core.domain.availability

import com.dawncourse.core.domain.model.ScheduleSnapshot
import com.dawncourse.core.domain.usecase.effectiveTeachingWeekCount
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** 使用半开区间。相邻课次在端点没有重叠。 */
data class AvailabilityInterval(val start: Instant, val end: Instant) {
    init { require(start < end) }

    fun intersection(other: AvailabilityInterval): AvailabilityInterval? =
        between(maxOf(start, other.start), minOf(end, other.end))

    companion object {
        fun between(start: Instant, end: Instant): AvailabilityInterval? =
            if (start < end) AvailabilityInterval(start, end) else null
    }
}

enum class AvailabilityState { FREE, BUSY, UNKNOWN }

/** 可移植忙闲数据只包含时间。个人不可用是本地覆盖，不随导入包授予身份。 */
class AvailabilityProfile(
    val coverage: AvailabilityInterval,
    busy: List<AvailabilityInterval>,
    unknown: List<AvailabilityInterval>,
    val expiresAt: Instant,
    personalUnavailable: List<AvailabilityInterval> = emptyList(),
) {
    val busy = merged(busy.mapNotNull(coverage::intersection))
    val unknown = merged(unknown.mapNotNull(coverage::intersection))
    val personalUnavailable = merged(personalUnavailable)

    fun state(interval: AvailabilityInterval, now: Instant): AvailabilityState {
        if (personalUnavailable.overlaps(interval)) return AvailabilityState.BUSY
        if (now >= expiresAt) return AvailabilityState.UNKNOWN
        if (busy.overlaps(interval)) return AvailabilityState.BUSY
        val fullyCovered = interval.start >= coverage.start && interval.end <= coverage.end
        return if (fullyCovered && !unknown.overlaps(interval)) AvailabilityState.FREE else AvailabilityState.UNKNOWN
    }

    fun withPersonalUnavailable(intervals: List<AvailabilityInterval>): AvailabilityProfile =
        AvailabilityProfile(coverage, busy, unknown, expiresAt, intervals)
}

data class AvailabilityCell(
    val interval: AvailabilityInterval,
    val free: Int,
    val busy: Int,
    val unknown: Int,
)

object Availability {
    const val MAX_MEMBERS = 100
    private val heatmapStep = Duration.ofMinutes(15)

    /** 调用快照仓库时向前包含一天，从而保留上一实际日期的跨午夜课次。 */
    fun fromSnapshot(
        snapshot: ScheduleSnapshot,
        firstDate: LocalDate,
        lastDate: LocalDate,
        expiresAt: Instant,
        personalUnavailable: List<AvailabilityInterval> = emptyList(),
    ): AvailabilityProfile {
        require(firstDate <= lastDate && firstDate > snapshot.firstDate && lastDate <= snapshot.lastDate)
        val zone = snapshot.effectiveZoneId
        val coverage = requireNotNull(AvailabilityInterval.between(firstDate.boundary(zone), lastDate.plusDays(1).boundary(zone)))
        val semesterStart = Instant.ofEpochMilli(snapshot.semester.startDate).atZone(zone).toLocalDate()
        val semesterEnd = semesterStart.plusWeeks(snapshot.semester.effectiveTeachingWeekCount(snapshot.courses).toLong())
        val unknown = buildList {
            AvailabilityInterval.between(coverage.start, minOf(coverage.end, semesterStart.boundary(zone)))?.let(::add)
            AvailabilityInterval.between(maxOf(coverage.start, semesterEnd.boundary(zone)), coverage.end)?.let(::add)
            snapshot.occurrences.forEach { occurrence ->
                if (occurrence.startAt == null || occurrence.endAt == null || occurrence.startAt >= occurrence.endAt) {
                    // 缺失的起止时间可能跨午夜，因此不能把次日错误标成确定空闲。
                    val date = occurrence.actualDate
                    AvailabilityInterval.between(date.boundary(zone), date.plusDays(2).boundary(zone))?.let(::add)
                }
            }
        }
        val busy = snapshot.occurrences.mapNotNull { occurrence ->
            val start = occurrence.startAt ?: return@mapNotNull null
            val end = occurrence.endAt ?: return@mapNotNull null
            AvailabilityInterval.between(start, end)
        }
        return AvailabilityProfile(coverage, busy, unknown, expiresAt, personalUnavailable)
    }

    fun commonFree(
        profiles: List<AvailabilityProfile>,
        window: AvailabilityInterval,
        now: Instant,
        minimumLength: Duration = Duration.ZERO,
    ): List<AvailabilityInterval> {
        require(profiles.size in 2..MAX_MEMBERS && !minimumLength.isNegative)
        if (profiles.any { now >= it.expiresAt }) return emptyList()
        val coverage = profiles.fold(window) { span, profile ->
            span.intersection(profile.coverage) ?: return emptyList()
        }
        val obstacles = merged(profiles.flatMap { it.busy + it.unknown + it.personalUnavailable }
            .mapNotNull(coverage::intersection))
        return buildList {
            var start = coverage.start
            obstacles.forEach { obstacle ->
                AvailabilityInterval.between(start, obstacle.start)
                    ?.takeIf { Duration.between(it.start, it.end) >= minimumLength }
                    ?.let(::add)
                start = obstacle.end
            }
            AvailabilityInterval.between(start, coverage.end)
                ?.takeIf { Duration.between(it.start, it.end) >= minimumLength }
                ?.let(::add)
        }
    }

    fun heatmap(
        profiles: List<AvailabilityProfile>,
        slots: List<AvailabilityInterval>,
        now: Instant,
    ): List<AvailabilityCell> {
        require(profiles.size in 2..MAX_MEMBERS)
        return slots.map { slot ->
            val counts = IntArray(AvailabilityState.entries.size)
            profiles.forEach { counts[it.state(slot, now).ordinal]++ }
            AvailabilityCell(slot, counts[AvailabilityState.FREE.ordinal], counts[AvailabilityState.BUSY.ordinal],
                counts[AvailabilityState.UNKNOWN.ordinal])
        }
    }

    /** 热力图只负责 15 分钟分桶，精确共同空闲仍以实际区间为准。 */
    fun heatmapSlots(window: AvailabilityInterval): List<AvailabilityInterval> = buildList {
        var start = window.start
        while (start < window.end) {
            val end = minOf(start.plus(heatmapStep), window.end)
            add(AvailabilityInterval(start, end))
            start = end
        }
    }

    private fun LocalDate.boundary(zone: ZoneId): Instant = atStartOfDay(zone).toInstant()
}

private fun merged(intervals: List<AvailabilityInterval>): List<AvailabilityInterval> = buildList {
    intervals.sortedBy(AvailabilityInterval::start).forEach { interval ->
        val last = lastOrNull()
        if (last != null && interval.start <= last.end) {
            this[lastIndex] = AvailabilityInterval(last.start, maxOf(last.end, interval.end))
        } else {
            add(interval)
        }
    }
}

private fun List<AvailabilityInterval>.overlaps(interval: AvailabilityInterval): Boolean {
    var low = 0
    var high = size
    while (low < high) {
        val middle = (low + high) ushr 1
        if (this[middle].end <= interval.start) low = middle + 1 else high = middle
    }
    return low < size && this[low].start < interval.end
}
