package com.dawncourse.feature.timetable.notification

import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.CourseOccurrenceId
import java.time.Instant
import java.time.LocalDate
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
        assertEquals(FollowedCourseStage.RUNNING, real.stage(now))
        assertEquals(FollowedCourseStage.RUNNING, real.stage(real.ending.minusMillis(1)))
        assertEquals(FollowedCourseStage.ENDING, real.stage(real.ending))
        assertEquals(FollowedCourseStage.ENDING, real.stage(real.end.minusMillis(1)))
        assertNull(real.stage(real.end))
        assertEquals(FollowedCourseStage.ENDING, real.copy(posted = real.ending.plusSeconds(1)).stage(real.ending.plusSeconds(1)))
    }

    @Test
    fun `真实日期 时间窗 profile 与 original variant 一起匹配且允许地点更新`() {
        assertEquals(original, real.match("profile-a", listOf(original)))
        val changedPlace = original.copy(location = "新区")
        assertEquals(changedPlace, real.match("profile-a", listOf(changedPlace)))
        assertNull(real.match("profile-b", listOf(original)))
        assertNull(real.match("profile-a", emptyList()))
        val stale = listOf(
            original.copy(course = course.copy(semesterId = 5)),
            original.copy(id = CourseOccurrenceId(course.id, date.minusDays(7))),
            original.copy(id = CourseOccurrenceId(course.id, date, "makeup")),
            original.copy(actualDate = date.plusDays(1)),
            original.copy(startAt = now),
            original.copy(endAt = now.plusSeconds(601)),
        )
        assertNull(real.match("profile-a", stale))
    }

    @Test
    fun `合成会话到期 真实关注优先 且旧测试取消与阶段任务无法命中新会话`() {
        assertFalse(real.allowsTest(now))
        assertTrue(real.allowsTest(real.end))
        assertTrue(test.allowsTest(now))
        assertNull(test.match("profile-a", listOf(original)))
        assertEquals(FollowedCourseStage.RUNNING, test.stage(now.plusSeconds(29)))
        assertEquals(FollowedCourseStage.ENDING, test.stage(now.plusSeconds(30)))
        assertNull(test.stage(now.plusSeconds(90)))
        assertFalse(real.belongsTo(test.token))
        assertFalse(real.belongsTo(real.token, testOnly = true))
        assertFalse(test.copy(token = "replacement").belongsTo(test.token, testOnly = true))
        assertTrue(test.belongsTo(test.token, testOnly = true))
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
        assertFalse(coldExit.matches(real, real.end))
        refresh.recordSubmission(real.token)
        val ticket = refresh.request()
        assertTrue(ticket.matches(real, now))
        assertFalse(ticket.matches(real, real.end))
        assertFalse(ticket.matches(test, now))
        assertNull(real.match("profile-b", listOf(original)))
        assertFalse(refresh.tryCommit(coldExit))
    }

    @Test
    fun `发送边缘拒绝已结束 已请求停止或不再占槽的刷新`() {
        assertTrue(real.canRefresh(real, real.end.minusMillis(1), stopRequested = false))
        assertFalse(real.canRefresh(real, real.end, stopRequested = false))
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
