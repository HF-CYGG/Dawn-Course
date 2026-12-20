package com.dawncourse.feature.widget.worker

import androidx.work.ExistingWorkPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Widget 系统事件恢复策略测试。
 */
class WidgetRestorePolicyTest {

    @Test
    fun `存在至少一个 DawnWidget 实例时提交即时刷新`() {
        val plan = WidgetRestorePolicy.planFor(hasWidget = true)
        assertEquals(WidgetRestorePlan.REFRESH, plan)
    }

    @Test
    fun `确认没有实例时清理职责且未知时等待复核`() {
        val plan = WidgetRestorePolicy.planFor(hasWidget = false)
        assertEquals(WidgetRestorePlan.CLEANUP, plan)
        assertEquals(WidgetRestorePlan.RETRY_QUERY, WidgetRestorePolicy.planFor(hasWidget = null))
    }

    @Test
    fun `系统恢复刷新使用固定唯一任务和 replace 策略`() {
        assertEquals("DawnWidgetSystemRestore", WidgetSyncManager.IMMEDIATE_RESTORE_WORK_NAME)
        assertEquals(ExistingWorkPolicy.REPLACE, WidgetSyncManager.IMMEDIATE_RESTORE_WORK_POLICY)
    }

    @Test
    fun `启动未完成时只保留一个两秒延迟重试`() {
        assertEquals("DawnWidgetStartupRetryWork", WidgetSyncManager.STARTUP_RETRY_WORK_NAME)
        assertEquals(2_000L, WidgetSyncManager.STARTUP_RETRY_DELAY_MILLIS)
        assertEquals(ExistingWorkPolicy.KEEP, WidgetSyncManager.STARTUP_RETRY_WORK_POLICY)
    }

    @Test
    fun `个别绑定消失或更新失败时仍交付其余实例且报告需要重试`() = runBlocking {
        val updates = mutableListOf<Int>()
        val failure = IllegalStateException()
        val failures = mutableListOf<Exception>()
        val complete = requestEachWidgetUpdate(
            targets = listOf(11, null, 22, 33),
            update = { id ->
                if (id == 11) throw failure
                updates += id
            },
            onFailure = { failures += it },
        )

        assertFalse(complete)
        assertEquals(listOf(22, 33), updates)
        assertEquals(listOf(failure), failures)
        assertTrue(requestEachWidgetUpdate(listOf(11, 22, 33), update = { updates += it }, onFailure = { throw it }))
    }

    @Test
    fun `投递取消继续传播且不再请求后续实例`() = runBlocking {
        val cancellation = CancellationException()
        val requested = mutableListOf<Int>()
        val thrown = try {
            requestEachWidgetUpdate(
                targets = listOf(11, 22),
                update = { id ->
                    requested += id
                    throw cancellation
                },
                onFailure = { throw AssertionError(it) },
            )
            null
        } catch (failure: CancellationException) {
            failure
        }

        assertSame(cancellation, thrown)
        assertEquals(listOf(11), requested)
    }
}
