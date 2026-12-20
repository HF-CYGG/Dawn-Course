package com.dawncourse.feature.timetable.notification

import androidx.annotation.StringRes
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.feature.timetable.R
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicReference

/** 调整保留原课次标识，实际日期或起止时间变化时结束原关注。 */
internal data class FollowedOccurrence(
    val profileUuid: String,
    val semesterId: Long,
    val date: LocalDate,
    val key: String,
    val start: Instant,
) {
    fun matches(activeUuid: String?, occurrence: CourseOccurrence, end: Instant): Boolean =
        profileUuid == activeUuid && semesterId == occurrence.course.semesterId && date == occurrence.actualDate &&
            key == occurrence.id.stableKey && start == occurrence.startAt && end == occurrence.endAt
}

internal enum class FollowedCourseStage(@StringRes val label: Int) {
    /** 课次仍在进行，未到结束提醒窗口。 */
    RUNNING(R.string.followed_course_running),
    /** 课次已进入结束提醒窗口，仍允许刷新。 */
    ENDING(R.string.followed_course_ending),
}

/** 单槽跟踪的状态。合成测试不存任何课表身份，长短会话共享发布及停止流程。 */
internal data class FollowedCourseSession(
    val token: String,
    val posted: Instant,
    val end: Instant,
    val target: FollowedOccurrence?,
    val testMode: FollowedTestMode = FollowedTestMode.AUTOMATIC,
) {
    val isTest: Boolean get() = target == null
    val ending: Instant get() = end.minusSeconds(if (isTest) 60L else 300L)

    fun stage(now: Instant): FollowedCourseStage? = when {
        now < posted || now >= end -> null
        now >= ending -> FollowedCourseStage.ENDING
        else -> FollowedCourseStage.RUNNING
    }

    fun allowsTest(now: Instant): Boolean = isTest || now >= end

    fun belongsTo(expectedToken: String, testOnly: Boolean = false): Boolean =
        token == expectedToken && (!testOnly || isTest)

    fun canRefresh(current: FollowedCourseSession?, now: Instant, stopRequested: Boolean): Boolean =
        current == this && stage(now) != null && !stopRequested

    fun match(activeUuid: String?, occurrences: List<CourseOccurrence>): CourseOccurrence? =
        target?.let { scope -> occurrences.firstOrNull { scope.matches(activeUuid, it, end) } }
}

/** 前后台事件与实际提交对票据进行原子排序。状态只包含内存数据，主线程不等待通知锁。 */
internal class FollowedBackgroundRefresh {
    class Ticket(private val submittedToken: String?) {
        /** 重启后的持久会话由调用方另行核验系统活跃记录。 */
        fun matches(session: FollowedCourseSession, now: Instant): Boolean =
            (submittedToken == null || session.belongsTo(submittedToken)) && session.stage(now) != null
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

    /** 调用者先完成 I/O 准备，再竞争这次发送。前台撤销先发生时，旧票据无法获得提交权。 */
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
