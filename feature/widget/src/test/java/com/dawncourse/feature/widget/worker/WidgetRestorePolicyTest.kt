package com.dawncourse.feature.widget.worker

import androidx.work.ExistingWorkPolicy
import org.junit.Assert.assertEquals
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
}
