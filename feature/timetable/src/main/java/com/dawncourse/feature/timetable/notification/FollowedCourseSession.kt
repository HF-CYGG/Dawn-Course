package com.dawncourse.feature.timetable.notification

import androidx.annotation.StringRes
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.feature.timetable.R
import com.dawncourse.feature.timetable.sectionTimesOn
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicReference

private const val UPCOMING_SECONDS = 15 * 60L
private const val ENDING_SECONDS = 5 * 60L
private const val ENDED_SECONDS = 30L

/** 只有已配置、处于临上课或进行窗口的课次可由用户开启关注。 */
internal fun CourseOccurrence.canStartFollowing(now: Instant): Boolean {
    val start = startAt ?: return false
    val end = endAt ?: return false
    return start < end && now >= start.minusSeconds(UPCOMING_SECONDS) && now < end
}

/** 课次身份独立于实际窗口。旧版地点缺失时，首次对账只建立基线。 */
internal data class FollowedOccurrence(
    val profileUuid: String,
    val semesterId: Long,
    val date: LocalDate,
    val key: String,
    val start: Instant,
    val location: String? = null,
) {
    fun matches(activeUuid: String?, occurrence: CourseOccurrence): Boolean =
        profileUuid == activeUuid && semesterId == occurrence.course.semesterId && key == occurrence.id.stableKey

    /** 包括移远的原课次、补课或整日移动。读取时仍由日历重新确认有无有效课次。 */
    fun candidateDates(policy: CourseCalendarPolicy): Set<LocalDate> {
        val parts = key.split('/', limit = 3)
        val courseId = parts.firstOrNull()?.toLongOrNull()
        val original = parts.getOrNull(1)?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return setOf(date)
        val variant = parts.getOrNull(2)?.ifEmpty { null }
        val adjustment = policy.occurrenceOverrides.firstOrNull {
            it.courseId == courseId && it.originalDate == original &&
                variant == (if (it.additional) "extra-${it.id}" else it.sourceVariant)
        }
        val appliedDate = adjustment?.actualDate ?: policy.teachingDayOverrides.firstOrNull {
            it.moveOriginal && it.teachingDate == original && variant == null
        }?.firstDate
        val copiedDate = variant?.takeIf { it.startsWith("day-") }?.let {
            runCatching { LocalDate.parse(it.removePrefix("day-")) }.getOrNull()
        }
        return setOf(date, appliedDate ?: copiedDate ?: original)
    }
}

internal enum class FollowedCourseStage(@StringRes val label: Int, val showsProgress: Boolean) {
    UPCOMING(R.string.followed_course_upcoming, false),
    ONGOING(R.string.followed_course_running, true),
    ENDING(R.string.followed_course_ending, true),
    ENDED(R.string.followed_course_ended, false),
    CHANGED_SOON(R.string.followed_course_changed, true),
    CHANGED_LATER(R.string.followed_course_rescheduled, false),
    MULTI_BLOCK(R.string.followed_course_running, true),
    ALL_DAY(R.string.followed_course_running, true),
}

/** 分段只取证实存在的真实间隔，课程仍是同一个课次。 */
internal data class FollowedCourseBreak(val start: Instant, val end: Instant) {
    operator fun contains(now: Instant): Boolean = now >= start && now < end
}

internal data class FollowedCourseTimeline(
    val zone: ZoneId = ZoneId.systemDefault(),
    val gaps: List<FollowedCourseBreak> = emptyList(),
    val lunch: FollowedCourseBreak? = null,
) {
    companion object {
        fun resolve(
            occurrence: CourseOccurrence,
            policy: CourseCalendarPolicy,
            deviceZone: ZoneId,
            fallback: List<SectionTime>,
        ): FollowedCourseTimeline {
            val zone = policy.resolveZone(deviceZone)
            val actualStart = occurrence.startAt ?: return FollowedCourseTimeline(zone)
            val actualEnd = occurrence.endAt ?: return FollowedCourseTimeline(zone)
            val date = occurrence.actualDate
            val times = policy.sectionTimesOn(date, fallback)
            val first = occurrence.course.startSection
            val last = first.toLong() + occurrence.course.duration - 1L
            if (first < 1 || last !in first.toLong()..times.size.toLong()) return FollowedCourseTimeline(zone)
            val sections = times.subList(first - 1, last.toInt()).map { section ->
                val start = parseTime(section.startTime) ?: return FollowedCourseTimeline(zone)
                val end = if (section.endTime == "24:00") LocalTime.MIDNIGHT
                    else parseTime(section.endTime) ?: return FollowedCourseTimeline(zone)
                // 跨午夜或自定义作息无法安全映射大节时，使用实际整体窗口。
                if (end <= start) return FollowedCourseTimeline(zone)
                FollowedCourseBreak(date.atTime(start).atZone(zone).toInstant(), date.atTime(end).atZone(zone).toInstant())
            }
            if (sections.first().start != actualStart || sections.last().end != actualEnd ||
                sections.zipWithNext().any { (left, right) -> left.end > right.start }
            ) return FollowedCourseTimeline(zone)

            val noon = date.atTime(12, 0).atZone(zone).toInstant()
            val gaps = mutableListOf<FollowedCourseBreak>()
            for ((index, pair) in sections.zipWithNext().withIndex()) {
                val (left, right) = pair
                if (left.end >= right.start) continue
                val gap = FollowedCourseBreak(left.end, right.start)
                // 至少一小时且跨过本地正午的真实停课间隔可将全天连堂拆成两场。
                if (left.end <= noon && right.start > noon && Duration.between(left.end, right.start).toMinutes() >= 60) {
                    return FollowedCourseTimeline(zone, lunch = gap)
                }
                // 两个相邻小节组成一个大节，奇数节后的间隙属于大节内部。
                if ((first + index) % 2 == 0) gaps += gap
            }
            return FollowedCourseTimeline(zone, gaps)
        }

        /** 保留日历可接受的单数字小时格式。 */
        private fun parseTime(value: String): LocalTime? {
            val parts = value.split(':')
            if (parts.size != 2) return null
            val hour = parts[0].toIntOrNull()?.takeIf { it in 0..23 } ?: return null
            val minute = parts[1].toIntOrNull()?.takeIf { it in 0..59 } ?: return null
            return LocalTime.of(hour, minute)
        }
    }
}

/** 进度使用同一秒单位，点的位置和灰段共同派生自真实窗口。 */
internal data class FollowedProgress(val segments: List<Segment>, val elapsed: Int, val points: List<Int>) {
    data class Segment(val seconds: Int, val neutral: Boolean)
}

/** 非空时是临近调整的缓冲，地点未改变时不生成教室短码。 */
internal data class FollowedCourseChange(val observedAt: Instant, val previousLocation: String?)

/** 持久任务和对账快照都绑定这一版边界，替换会话时令牌也更换。 */
internal data class FollowedBoundaryOwner(val token: String, val revision: String?)

internal enum class FollowedReconcileResult {
    DONE,
    AWAITING_SUBMISSION,
}

internal data class FollowedCourseSession(
    val token: String,
    val posted: Instant,
    val end: Instant,
    val target: FollowedOccurrence?,
    val testMode: FollowedTestMode = FollowedTestMode.AUTOMATIC,
    val timeline: FollowedCourseTimeline = FollowedCourseTimeline(),
    val change: FollowedCourseChange? = null,
    val revision: String? = null,
    val pausedForLunch: Boolean = false,
    val boundariesPending: Boolean = false,
) {
    val boundaryOwner: FollowedBoundaryOwner get() = FollowedBoundaryOwner(token, revision)
    val isTest: Boolean get() = target == null
    val start: Instant get() = target?.start ?: posted
    val ending: Instant get() = end.minusSeconds(if (isTest) 60L else ENDING_SECONDS)
    val expires: Instant get() = if (isTest) end else end.plusSeconds(ENDED_SECONDS)

    fun stage(now: Instant): FollowedCourseStage? = when {
        now < posted || now >= expires || timeline.lunch?.contains(now) == true -> null
        now >= end -> FollowedCourseStage.ENDED
        now < start -> if (change == null) FollowedCourseStage.UPCOMING else FollowedCourseStage.CHANGED_SOON
        now >= ending && (timeline.lunch == null || now >= timeline.lunch.end) -> FollowedCourseStage.ENDING
        timeline.lunch != null -> FollowedCourseStage.ALL_DAY
        timeline.gaps.isNotEmpty() -> FollowedCourseStage.MULTI_BLOCK
        else -> FollowedCourseStage.ONGOING
    }

    fun anchor(now: Instant): Instant = timeline.lunch?.start?.takeIf { now < it } ?: end

    /** 系统超时不负责午休切换，否则可能先发删除动作并清除下午续接资格。 */
    fun timeoutMillis(now: Instant): Long = Duration.between(now, expires).toMillis().coerceAtLeast(1L)

    /** 小米摘要可独立隐藏，底层通知仍由应用确认后撤下。 */
    fun islandTimeoutMillis(now: Instant): Long =
        Duration.between(now, timeline.lunch?.start?.takeIf { now < it } ?: expires).toMillis().coerceAtLeast(1L)

    /** 已确认仍活跃的会话按真实时钟重建。退到关注窗口前时交由调用者撤下。 */
    fun correctClock(now: Instant): FollowedCourseSession? {
        if (now < start.minusSeconds(UPCOMING_SECONDS)) return null
        val corrected = Instant.ofEpochMilli(now.toEpochMilli())
        return copy(
            posted = minOf(posted, corrected),
            change = change?.copy(observedAt = minOf(change.observedAt, corrected)),
        )
    }

    /** 入队尝试和确认复用相同的令牌、版本及停止门。 */
    fun hasPendingBoundaries(owner: FollowedBoundaryOwner, stopRequested: Boolean): Boolean =
        boundariesPending && boundaryOwner == owner && !stopRequested

    /** 确认入队仅清除同一待办，不允许迟到回调复活已经结束或被替换的会话。 */
    fun acknowledgeBoundaries(owner: FollowedBoundaryOwner, stopRequested: Boolean): FollowedCourseSession? =
        takeIf { hasPendingBoundaries(owner, stopRequested) }?.copy(boundariesPending = false)

    /** 旧版本只可在同一令牌还有未确认入队责任时唤起恢复。 */
    fun acceptsBoundary(owner: FollowedBoundaryOwner, recoverPending: Boolean): Boolean =
        boundaryOwner == owner || (token == owner.token && boundariesPending && recoverPending)

    fun boundaries(after: Instant): List<Instant> = buildList {
        if (!isTest) {
            add(start)
            timeline.lunch?.let { add(it.start); add(it.end) }
            timeline.gaps.forEach { add(it.start); add(it.end) }
        }
        add(ending.coerceAtLeast(timeline.lunch?.end ?: start))
        add(end)
        add(expires)
    }.distinct().sorted().filter { it > after }

    fun progress(stage: FollowedCourseStage, now: Instant): FollowedProgress? {
        if (!stage.showsProgress) return null
        val buffers = if (stage == FollowedCourseStage.CHANGED_SOON) emptyList() else timeline.lunch?.let(::listOf) ?: timeline.gaps
        val from = if (stage == FollowedCourseStage.CHANGED_SOON) requireNotNull(change).observedAt else start
        val until = if (stage == FollowedCourseStage.CHANGED_SOON) start else end
        val edges = listOf(from) + buffers.flatMap { listOf(it.start, it.end) } + until
        val elapsed = Duration.between(from, now).seconds.coerceAtLeast(0)
        val segments = edges.zipWithNext().mapIndexed { index, (a, b) ->
            FollowedProgress.Segment(Duration.between(a, b).seconds.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt(), index % 2 == 1)
        }
        return FollowedProgress(segments, elapsed.coerceAtMost(segments.sumOf { it.seconds }.toLong()).toInt(),
            buffers.flatMap { listOf(it.start, it.end) }.map { Duration.between(from, it).seconds.toInt() })
    }

    /** 地点缺失的历史记录可升级，绝对时间或实际日期变动仍使用同一稳定课次验证。 */
    fun changeStage(occurrence: CourseOccurrence, now: Instant): FollowedCourseStage? {
        val scope = target ?: return null
        val startAt = occurrence.startAt ?: return null
        val endAt = occurrence.endAt ?: return null
        if (scope.date == occurrence.actualDate && scope.start == startAt && end == endAt &&
            (scope.location == null || scope.location == occurrence.location.trim())
        ) return null
        return if (scope.date == occurrence.actualDate && now < startAt && now >= startAt.minusSeconds(UPCOMING_SECONDS)) {
            FollowedCourseStage.CHANGED_SOON
        } else {
            FollowedCourseStage.CHANGED_LATER
        }
    }

    fun allowsTest(now: Instant): Boolean = isTest || now >= end
    fun belongsTo(expectedToken: String, testOnly: Boolean = false): Boolean =
        token == expectedToken && (!testOnly || isTest)

    /** 只有应用先完成午休撤下，下午无现有通知时才允许恢复。 */
    fun canResumeAfterLunch(next: FollowedCourseSession, now: Instant): Boolean =
        pausedForLunch && next.timeline.lunch?.let { now >= it.end } == true && now < next.end

    fun canRefresh(current: FollowedCourseSession?, now: Instant, stopRequested: Boolean): Boolean =
        current == this && now >= posted && now < expires && !stopRequested

    fun match(activeUuid: String?, occurrences: List<CourseOccurrence>): CourseOccurrence? =
        target?.let { scope -> occurrences.singleOrNull { scope.matches(activeUuid, it) } }
}

/** 用单调时钟识别本进程提交后短暂不可见的系统卡片。 */
internal fun awaitingFollowedSubmission(
    owner: String?, token: String, elapsedSinceSubmissionMs: Long, stopRequested: Boolean,
): Boolean = owner == token && elapsedSinceSubmissionMs in 0L until FOLLOWED_SUBMISSION_WINDOW_MS && !stopRequested

internal const val FOLLOWED_SUBMISSION_WINDOW_MS = 2_000L

/** 解锁事件与通知提交通过票据排序，广播线程不等待通知锁。 */
internal class FollowedBackgroundRefresh {
    class Ticket(private val submittedToken: String?) {
        /** 重启后的持久会话由调用方另行核验系统活跃记录。 */
        fun matches(session: FollowedCourseSession, now: Instant): Boolean =
            (submittedToken == null || session.belongsTo(submittedToken)) && now >= session.posted && now < session.expires
    }

    private data class State(val submittedToken: String? = null, val pending: Ticket? = null)
    private val state = AtomicReference(State())

    /** 用于区分首次提交后的 SystemUI 异步记录与进程重启前的持久会话。 */
    val submittedToken: String? get() = state.get().submittedToken

    fun request(): Ticket {
        val requested = state.updateAndGet { it.copy(pending = Ticket(it.submittedToken)) }
        return requireNotNull(requested.pending)
    }

    /** 即便阶段刷新仍使用同一令牌，实际提交也会使更早的后台票据作废。 */
    fun recordSubmission(token: String?) {
        state.set(State(submittedToken = token))
    }

    fun isPending(ticket: Ticket): Boolean = state.get().pending === ticket

    fun cancelPending(): Boolean = state.getAndUpdate { it.copy(pending = null) }.pending != null

    /** 调用者先准备课次，再竞争发送。更新一轮后，旧票据无法获得提交权。 */
    fun tryCommit(ticket: Ticket): Boolean {
        val current = state.get()
        return current.pending === ticket && state.compareAndSet(current, current.copy(pending = null))
    }
}

/** 撤下旧卡片后才交接持久令牌。新会话写入或发布失败时清理新会话。 */
internal inline fun replaceFollowedCourseNotification(
    withdrawCurrent: () -> Unit,
    persistReplacement: () -> Boolean,
    publishReplacement: () -> Boolean,
    discardReplacement: () -> Unit,
): Boolean {
    withdrawCurrent()
    val published = try {
        persistReplacement() && publishReplacement()
    } catch (failure: Exception) {
        discardReplacement()
        throw failure
    }
    if (!published) discardReplacement()
    return published
}
