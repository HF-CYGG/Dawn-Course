package com.dawncourse.feature.timetable.notification

import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.CourseOccurrenceId
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrenceOverride
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 使用可追踪的原课次和复制变体覆盖跟踪、失效与测试槽位。 */
class FollowedCourseSessionTest {
    private val now = Instant.parse("2026-12-14T02:00:00Z")
    private val date = LocalDate.parse("2026-12-14")
    private val course = Course(
        id = 3, semesterId = 4, name = "示例课", dayOfWeek = 1, startSection = 1, duration = 1,
        startWeek = 1, endWeek = 16,
    )
    private val original = CourseOccurrence(
        CourseOccurrenceId(course.id, date), course, date, date, 1, "", now.minusSeconds(60), now.plusSeconds(600),
    )
    private val target = FollowedOccurrence("profile-a", course.semesterId, date, original.id.stableKey, now.minusSeconds(60))
    private val real = FollowedCourseSession("real", now, now.plusSeconds(600), target)
    private val test = FollowedCourseSession("test", now, now.plusSeconds(90), null)

    @Test
    fun `课中到末五分钟半开边界及到期撤下`() {
        assertNull(real.stage(now.minusMillis(1)))
        assertEquals(FollowedCourseStage.ONGOING, real.stage(now))
        assertEquals(FollowedCourseStage.ONGOING, real.stage(real.ending.minusMillis(1)))
        assertEquals(FollowedCourseStage.ENDING, real.stage(real.ending))
        assertEquals(FollowedCourseStage.ENDING, real.stage(real.end.minusMillis(1)))
        assertEquals(FollowedCourseStage.ENDED, real.stage(real.end))
        assertEquals(FollowedCourseStage.ENDED, real.stage(real.expires.minusMillis(1)))
        assertNull(real.stage(real.expires))
        assertEquals(FollowedCourseStage.ENDING, real.copy(posted = real.ending.plusSeconds(1)).stage(real.ending.plusSeconds(1)))
    }

    @Test
    fun `原课次身份允许日期时刻和地点变化 且拒绝其它课表 学期或副本`() {
        assertEquals(original, real.match("profile-a", listOf(original)))
        val changedPlace = original.copy(location = "新区")
        assertEquals(changedPlace, real.match("profile-a", listOf(changedPlace)))
        assertNull(real.match("profile-b", listOf(original)))
        assertNull(real.match("profile-a", emptyList()))
        val moved = original.copy(actualDate = date.plusDays(1), startAt = now, endAt = now.plusSeconds(601))
        assertEquals(moved, real.match("profile-a", listOf(moved)))
        assertEquals(FollowedCourseStage.CHANGED_LATER, real.changeStage(moved, now))
        assertNull(real.changeStage(changedPlace, now))
        val stale = listOf(
            original.copy(course = course.copy(semesterId = 5)),
            original.copy(id = CourseOccurrenceId(course.id + 1, date), course = course.copy(id = course.id + 1)),
            original.copy(id = CourseOccurrenceId(course.id, date.minusDays(7))),
            original.copy(id = CourseOccurrenceId(course.id, date, "makeup")),
        )
        assertNull(real.match("profile-a", stale))
        assertNull(real.match("profile-a", listOf(original, moved)))
    }

    @Test
    fun `合成会话到期 真实关注优先 且旧测试取消与阶段任务无法命中新会话`() {
        assertFalse(real.allowsTest(now))
        assertTrue(real.allowsTest(real.end))
        assertTrue(test.allowsTest(now))
        assertNull(test.match("profile-a", listOf(original)))
        assertEquals(FollowedCourseStage.ONGOING, test.stage(now.plusSeconds(29)))
        assertEquals(FollowedCourseStage.ENDING, test.stage(now.plusSeconds(30)))
        assertNull(test.stage(now.plusSeconds(90)))
        assertFalse(real.belongsTo(test.token))
        assertFalse(real.belongsTo(real.token, testOnly = true))
        assertFalse(test.copy(token = "replacement").belongsTo(test.token, testOnly = true))
        assertTrue(test.belongsTo(test.token, testOnly = true))
    }

    @Test
    fun `T减15分钟才开放入口 并在真实开课时切换阶段`() {
        val start = requireNotNull(original.startAt)
        val first = start.minusSeconds(900)
        val upcoming = real.copy(posted = first)
        assertFalse(original.canStartFollowing(first.minusMillis(1)))
        assertTrue(original.canStartFollowing(first))
        assertFalse(original.canStartFollowing(real.end))
        assertFalse(original.copy(startAt = null).canStartFollowing(first))
        assertEquals(FollowedCourseStage.UPCOMING, upcoming.stage(first))
        assertEquals(FollowedCourseStage.UPCOMING, upcoming.stage(start.minusMillis(1)))
        assertEquals(FollowedCourseStage.ONGOING, upcoming.stage(start))
        assertEquals(listOf(start, upcoming.ending, upcoming.end, upcoming.expires), upcoming.boundaries(first))
    }

    @Test
    fun `通过原课次的调整规则查找超出普通重排范围的变更日期`() {
        val far = date.plusDays(45)
        val policy = CourseCalendarPolicy(occurrenceOverrides = listOf(
            CourseOccurrenceOverride("change-fixture", original.id.courseId, date, far),
            CourseOccurrenceOverride("other-fixture", original.id.courseId + 1, date, date.plusDays(60)),
        ))
        assertEquals(setOf(date, far), target.candidateDates(policy))
    }

    @Test
    fun `异步提交窗口内开课补试一次 并拒绝旧版本和用户停止`() = runBlocking {
        val owner = real.copy(revision = "first").boundaryOwner
        var elapsed = 10L
        var waits = 0
        var checked = 0
        var published: FollowedCourseStage? = null
        suspend fun reconcile(current: FollowedCourseSession, stopped: Boolean): FollowedReconcileResult {
            checked++
            if (!current.acceptsBoundary(owner, recoverPending = false) || stopped) return FollowedReconcileResult.DONE
            if (awaitingFollowedSubmission(real.token, owner.token, elapsed, stopped)) {
                return FollowedReconcileResult.AWAITING_SUBMISSION
            }
            published = current.stage(now)
            return FollowedReconcileResult.DONE
        }
        retryFollowedSubmissionOnce(waitForSubmission = { waits++; elapsed = FOLLOWED_SUBMISSION_WINDOW_MS }) {
            reconcile(real.copy(revision = "first"), stopped = false)
        }
        assertEquals(1, waits)
        assertEquals(2, checked)
        assertEquals(FollowedCourseStage.ONGOING, published)

        published = null
        elapsed = 10L
        var current = real.copy(revision = "first")
        retryFollowedSubmissionOnce(waitForSubmission = { current = real.copy(revision = "updated", boundariesPending = true) }) {
            reconcile(current, stopped = false)
        }
        assertNull(published)
        assertFalse(awaitingFollowedSubmission(real.token, owner.token, 10L, stopRequested = true))
        assertFalse(awaitingFollowedSubmission(test.token, owner.token, 10L, stopRequested = false))
        var unresolvedAttempts = 0
        retryFollowedSubmissionOnce(waitForSubmission = {}) {
            unresolvedAttempts++
            FollowedReconcileResult.AWAITING_SUBMISSION
        }
        assertEquals(2, unresolvedAttempts)
    }

    @Test
    fun `边界入队失败时保留可恢复责任 旧版或停止后的确认不清掉待办`() {
        val old = real.copy(revision = "original")
        val current = real.copy(revision = "changed", boundariesPending = true)
        assertTrue(current.acceptsBoundary(old.boundaryOwner, recoverPending = true))
        assertFalse(current.acceptsBoundary(old.boundaryOwner, recoverPending = false))
        assertFalse(current.acceptsBoundary(test.boundaryOwner, recoverPending = true))
        assertNull(current.acknowledgeBoundaries(old.boundaryOwner, stopRequested = false))
        assertNull(current.acknowledgeBoundaries(current.boundaryOwner, stopRequested = true))
        val confirmed = requireNotNull(current.acknowledgeBoundaries(current.boundaryOwner, stopRequested = false))
        assertEquals(current.copy(boundariesPending = false), confirmed)
        assertFalse(confirmed.acceptsBoundary(old.boundaryOwner, recoverPending = true))
        assertFalse(confirmed.boundaries(now).isEmpty())
    }

    @Test
    fun `边界入队失败立即补一次 成功 停止或版本替换均限制实际入队次数`() = runBlocking {
        val expected = real.copy(revision = "new", boundariesPending = true)
        val owner = expected.boundaryOwner
        var current = expected
        var stopped = false
        var attempts = 0

        suspend fun enqueue(first: () -> Boolean): Boolean = enqueueFollowedBoundaryWithRetry attempt@{
            if (!current.hasPendingBoundaries(owner, stopped)) return@attempt null
            attempts++
            if (attempts == 1) first() else true
        }

        assertTrue(enqueue { false })
        assertEquals(2, attempts)
        attempts = 0
        assertTrue(enqueue { true })
        assertEquals(1, attempts)
        attempts = 0
        assertFalse(enqueue { stopped = true; false })
        assertEquals(1, attempts)
        stopped = false
        attempts = 0
        assertFalse(enqueue { current = expected.copy(revision = "replacement"); false })
        assertEquals(1, attempts)

        var failures = 0
        assertFalse(enqueueFollowedBoundaryWithRetry { failures++; false })
        assertEquals(2, failures)
    }

    @Test
    fun `回拨后重算系统超时 并按实际窗口恢复原来被提交时刻过滤的阶段`() {
        val samePhaseEarlier = now.minusSeconds(30)
        assertNull(real.stage(samePhaseEarlier))
        val rebased = requireNotNull(real.correctClock(samePhaseEarlier))
        assertEquals(real.token, rebased.token)
        assertEquals(FollowedCourseStage.ONGOING, rebased.stage(samePhaseEarlier))
        assertEquals(real.timeoutMillis(now) + 30_000L, rebased.timeoutMillis(samePhaseEarlier))
        val beforeStart = real.start.minusSeconds(60)
        val upcoming = requireNotNull(real.correctClock(beforeStart))
        assertEquals(FollowedCourseStage.UPCOMING, upcoming.stage(beforeStart))
        assertEquals(real.start, upcoming.boundaries(beforeStart).first())
        assertNull(real.correctClock(real.start.minusSeconds(901)))
    }

    @Test
    fun `前台撤销与发送按原子顺序竞争 同一票据只能发送一次`() {
        val refresh = FollowedBackgroundRefresh()
        refresh.recordSubmission(real.token)
        val firstExit = refresh.request()
        assertTrue(refresh.isPending(firstExit))
        assertTrue(refresh.cancelPending())
        assertFalse(refresh.isPending(firstExit))
        assertFalse(refresh.tryCommit(firstExit))
        val secondExit = refresh.request()
        assertTrue(refresh.isPending(secondExit))
        assertFalse(refresh.tryCommit(firstExit))
        assertTrue(refresh.tryCommit(secondExit))
        assertFalse(refresh.cancelPending())
        assertFalse(refresh.tryCommit(secondExit))
    }

    @Test
    fun `同槽位实际提交及取消使早先后台票据失效`() {
        val refresh = FollowedBackgroundRefresh()
        refresh.recordSubmission(real.token)
        val beforeStageChange = refresh.request()
        // 即使阶段刷新沿用令牌，后来提交也已更新系统通知。
        refresh.recordSubmission(real.token)
        assertFalse(refresh.tryCommit(beforeStageChange))
        val beforeStop = refresh.request()
        refresh.recordSubmission(null)
        assertFalse(refresh.tryCommit(beforeStop))
    }

    @Test
    fun `后台刷新只接受仍在窗口内的原会话且须重新匹配活动档案`() {
        val refresh = FollowedBackgroundRefresh()
        val coldExit = refresh.request()
        assertTrue(coldExit.matches(real, now))
        assertFalse(coldExit.matches(real, real.expires))
        refresh.recordSubmission(real.token)
        val ticket = refresh.request()
        assertTrue(ticket.matches(real, now))
        assertFalse(ticket.matches(real, real.expires))
        assertFalse(ticket.matches(test, now))
        assertNull(real.match("profile-b", listOf(original)))
        assertFalse(refresh.tryCommit(coldExit))
    }

    @Test
    fun `发送边缘允许结束提示且拒绝已到期 已请求停止或不再占槽的刷新`() {
        assertTrue(real.canRefresh(real, real.end.minusMillis(1), stopRequested = false))
        assertTrue(real.canRefresh(real, real.end, stopRequested = false))
        assertFalse(real.canRefresh(real, real.expires, stopRequested = false))
        assertFalse(real.canRefresh(real, now, stopRequested = true))
        assertFalse(real.canRefresh(test, now, stopRequested = false))
        assertFalse(real.canRefresh(null, now, stopRequested = false))
    }

    @Test
    fun `替换持久化后发布前进程死亡时旧卡片已撤下`() {
        class ProcessDeath : Error()
        val next = real.copy(token = "next")
        var visibleToken: String? = real.token
        var stored: FollowedCourseSession? = real

        assertThrows(ProcessDeath::class.java) {
            replaceFollowedCourseNotification(
                withdrawCurrent = {
                    visibleToken = null
                    stored = null
                },
                persistReplacement = {
                    stored = next
                    // 在持久化刚完成时终止，覆盖发布调用开始前的整个临界窗口。
                    throw ProcessDeath()
                },
                publishReplacement = { error("进程死亡后不应调用发布") },
                discardReplacement = { error("进程死亡时无法运行应用清理") },
            )
        }

        assertNull(visibleToken)
        assertEquals(next, stored)
        assertFalse(next.belongsTo(real.token))
    }

    @Test
    fun `新令牌持久化失败时清掉进程内写入且跳过发布`() {
        val next = real.copy(token = "next")
        var visibleToken: String? = real.token
        var stored: FollowedCourseSession? = real

        val published = replaceFollowedCourseNotification(
            withdrawCurrent = {
                visibleToken = null
                stored = null
            },
            persistReplacement = {
                // SharedPreferences.commit 可能先更新进程内状态，再报告落盘失败。
                stored = next
                false
            },
            publishReplacement = { error("持久化失败后提前发布") },
            discardReplacement = { stored = null },
        )

        assertFalse(published)
        assertNull(visibleToken)
        assertNull(stored)
    }
}
