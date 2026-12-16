package com.dawncourse.feature.timetable.notification

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppOwnedDndControllerTest {
    @Test
    fun `Android 15 且目标 SDK 支持时只切换应用隐式规则`() {
        val platform = FakeDndPlatform()
        val controller = AppOwnedDndController(platform)
        assertTrue(controller.activate())
        assertTrue(controller.deactivate())
        assertEquals(listOf(AppDndFilter.PRIORITY, AppDndFilter.ALL), platform.calls)
    }

    @Test
    fun `旧系统旧 target 或已撤权都不调用全局勿扰入口`() {
        val unsupported = listOf(
            FakeDndPlatform(sdkInt = 34),
            FakeDndPlatform(targetSdkInt = 34),
            FakeDndPlatform(hasPolicyAccess = false),
        )
        unsupported.forEach {
            val controller = AppOwnedDndController(it)
            assertFalse(controller.activate())
            assertFalse(controller.deactivate())
            assertTrue(it.calls.isEmpty())
        }
    }

    private class FakeDndPlatform(
        override val sdkInt: Int = 35,
        override val targetSdkInt: Int = 36,
        override var hasPolicyAccess: Boolean = true,
    ) : AppDndPlatform {
        val calls = mutableListOf<AppDndFilter>()
        var manualDnd = false
        var otherRuleActive = false
        var appRuleActive = false
        var losePriorityReply = false
        var beforeFilter: (AppDndFilter) -> Unit = {}

        override fun setInterruptionFilter(filter: AppDndFilter) {
            beforeFilter(filter)
            calls += filter
            appRuleActive = filter == AppDndFilter.PRIORITY
            if (appRuleActive && losePriorityReply) error("Binder 回包丢失")
        }
    }

}
