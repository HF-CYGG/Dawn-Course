package com.dawncourse.feature.timetable.notification

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    @Test
    fun `授权新课双入口确认前不调用 PRIORITY 且到期只解绑本应用规则`() = runBlocking {
        val platform = FakeDndPlatform()
        val phone = RuleRinger(platform)
        val store = TestMuteStore()
        val coordinator = MuteSessionCoordinator(store)
        val key = muteTestKey(1)
        val enqueuing = CompletableDeferred<Unit>()
        val workConfirmed = CompletableDeferred<Boolean>()
        platform.beforeFilter = { filter ->
            if (filter == AppDndFilter.PRIORITY) {
                val persisted = requireNotNull(store.record(key))
                assertEquals(MuteSessionStatus.ACTIVE, persisted.status)
                assertEquals(MuteApplicationMode.APP_OWNED_DND, persisted.ownership.mode)
                assertTrue(persisted.ownership.appDndActivationOwned)
                assertNull(persisted.ownership.ownedRingerState)
            }
        }

        val activation = async {
            coordinator.startTestMute(key, phone, alarm = { staged ->
                assertEquals(MuteSessionStatus.PREPARING, store.record(key)?.status)
                assertEquals(MuteApplicationMode.APP_OWNED_DND, staged.ownership.mode)
                assertTrue(platform.calls.isEmpty())
                true
            }, work = {
                enqueuing.complete(Unit)
                workConfirmed.await()
            })
        }
        enqueuing.await()
        assertTrue(platform.calls.isEmpty())
        assertFalse(platform.appRuleActive)
        workConfirmed.complete(true)
        assertTrue(activation.await())
        assertEquals(listOf(AppDndFilter.PRIORITY), platform.calls)
        assertTrue(platform.appRuleActive)

        platform.manualDnd = true
        platform.otherRuleActive = true
        val generation = store.record(key)?.generation
        assertEquals(MuteRecoveryOutcome.Recovered,
            coordinator.unmuteWhenDue(key, muteTestEnd, phone, generation))
        assertEquals(MuteRecoveryOutcome.NoAction,
            coordinator.unmuteWhenDue(key, muteTestEnd, phone, null, sharedAlarm = true))
        assertEquals(listOf(AppDndFilter.PRIORITY, AppDndFilter.ALL), platform.calls)
        assertFalse(platform.appRuleActive)
        assertTrue(platform.manualDnd)
        assertTrue(platform.otherRuleActive)
        assertEquals(0, phone.ringerWrites)
        assertTrue(store.records().isEmpty())
    }

    @Test
    fun `独立入口失败或授权等待期间用户开启 DND 都跳过本次静音`() = runBlocking {
        val platform = FakeDndPlatform()
        val phone = RuleRinger(platform)
        val store = TestMuteStore()
        val coordinator = MuteSessionCoordinator(store)
        val key = muteTestKey(1)

        assertFalse(coordinator.startTestMute(key, phone, alarm = { false }))
        assertFalse(coordinator.startTestMute(key, phone, work = { false }))
        assertFalse(coordinator.startTestMute(key, phone, work = {
            platform.manualDnd = true
            true
        }))
        assertTrue(platform.manualDnd)
        assertTrue(platform.calls.isEmpty())
        assertEquals(0, phone.ringerWrites)
        assertTrue(store.records().isEmpty())
    }

    @Test
    fun `等待恢复 Worker 期间关闭自动静音时不打开应用 DND`() = runBlocking {
        val platform = FakeDndPlatform()
        val phone = RuleRinger(platform)
        val store = TestMuteStore()
        val coordinator = MuteSessionCoordinator(store)
        val key = muteTestKey(1)
        val settings = MutableStateFlow(true)
        val enqueuing = CompletableDeferred<Unit>()
        val confirmed = CompletableDeferred<Boolean>()
        val activation = async {
            coordinator.startTestMute(key, phone, work = {
                enqueuing.complete(Unit)
                confirmed.await()
            }, canApplyMute = { settings.first() })
        }

        enqueuing.await()
        assertEquals(MuteSessionStatus.PREPARING, store.record(key)?.status)
        settings.value = false
        confirmed.complete(true)

        assertFalse(activation.await())
        assertTrue(platform.calls.isEmpty())
        assertEquals(0, phone.ringerWrites)
        assertNull(store.record(key))
    }

    @Test
    fun `权限在等待期间撤销则终止本次授权静音`() = runBlocking {
        val platform = FakeDndPlatform()
        val phone = RuleRinger(platform)
        val store = TestMuteStore()
        val coordinator = MuteSessionCoordinator(store)
        val key = muteTestKey(1)
        assertFalse(coordinator.startTestMute(key, phone, work = {
            platform.hasPolicyAccess = false
            true
        }))
        assertTrue(platform.calls.isEmpty())
        assertEquals(0, phone.ringerWrites)
        assertNull(store.record(key))
    }

    @Test
    fun `应用规则已激活但回包异常时保留 DND 恢复责任`() = runBlocking {
        val platform = FakeDndPlatform().apply { losePriorityReply = true }
        val phone = RuleRinger(platform)
        val store = TestMuteStore()
        val coordinator = MuteSessionCoordinator(store)
        val key = muteTestKey(1)

        assertTrue(coordinator.startTestMute(key, phone))
        assertTrue(platform.appRuleActive)
        val record = requireNotNull(store.record(key))
        assertEquals(MuteApplicationMode.APP_OWNED_DND, record.ownership.mode)
        assertEquals(MuteRecoveryOutcome.Recovered,
            coordinator.unmuteWhenDue(key, muteTestEnd, phone, record.generation))
        assertEquals(listOf(AppDndFilter.PRIORITY, AppDndFilter.ALL), platform.calls)
        assertFalse(platform.appRuleActive)
        assertEquals(0, phone.ringerWrites)
    }

    @Test
    fun `旧系统或没有授权的课程走响铃到震动的降级路径`() = runBlocking {
        val fallbackPlatforms = listOf(FakeDndPlatform(sdkInt = 34), FakeDndPlatform(hasPolicyAccess = false))
        fallbackPlatforms.forEach { platform ->
            val phone = RuleRinger(platform)
            val store = TestMuteStore()
            val coordinator = MuteSessionCoordinator(store)
            val key = muteTestKey(1)
            assertTrue(coordinator.startTestMute(key, phone))
            val record = requireNotNull(store.record(key))
            assertEquals(MuteApplicationMode.RINGER_VIBRATE_FALLBACK, record.ownership.mode)
            assertEquals(RingerState.VIBRATE, phone.state)
            assertEquals(MuteRecoveryOutcome.Recovered,
                coordinator.unmuteWhenDue(key, muteTestEnd, phone, record.generation))
            assertEquals(RingerState.NORMAL, phone.state)
            assertTrue(platform.calls.isEmpty())
        }
    }

    @Test
    fun `已有 v3 APP_OWNED_DND 可在升级后只用 ALL 释放`() {
        val platform = FakeDndPlatform().apply {
            appRuleActive = true
            manualDnd = true
            otherRuleActive = true
        }
        val phone = RuleRinger(platform)
        val key = muteTestKey(1)
        val raw = "v3|ACTIVE|0|${muteTestEnd.toEpochMilli()}|APP_OWNED_DND|NORMAL||true"
        val record = requireNotNull(MuteSessionRecordCodec.decode(MuteSessionRecordCodec.preferenceKey(key), raw))
        val store = TestMuteStore(record)
        val outcome = MuteSessionCoordinator(store).unmuteWhenDue(key, muteTestEnd, phone, null)

        assertEquals(MuteRecoveryOutcome.Recovered, outcome)
        assertEquals(listOf(AppDndFilter.ALL), platform.calls)
        assertFalse(platform.appRuleActive)
        assertTrue(platform.manualDnd)
        assertTrue(platform.otherRuleActive)
        assertEquals(0, phone.ringerWrites)
        assertNull(store.record(key))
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

    private class RuleRinger(private val platform: FakeDndPlatform) : RingerController {
        private val controller = AppOwnedDndController(platform)
        override var state = RingerState.NORMAL
            private set
        var ringerWrites = 0
            private set
        override val hasPolicyAccess: Boolean get() = platform.hasPolicyAccess
        override val supportsAppOwnedDnd: Boolean get() = controller.isSupported
        override val hasActiveDnd: Boolean
            get() = platform.appRuleActive || platform.manualDnd || platform.otherRuleActive

        override fun activateAppOwnedDnd(): Boolean = controller.activate()
        override fun deactivateAppOwnedDnd(): Boolean = controller.deactivate()

        override fun setVibrate() {
            ringerWrites += 1
            state = RingerState.VIBRATE
        }

        override fun setNormal() {
            ringerWrites += 1
            state = RingerState.NORMAL
        }
    }
}
