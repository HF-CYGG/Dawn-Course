package com.dawncourse.feature.timetable.notification

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MuteSessionV3CoordinatorTest {
    private val old = muteTestKey(1)
    private val next = muteTestKey(2)

    @Test
    fun `v3 隐式 DND 交接后只释放一次并保留手动 DND`() = runBlocking {
        val record = legacyDnd()
        val store = TestMuteStore(record)
        val phone = TestRinger(supportsAppOwnedDnd = true).apply { legacyDnd = true }
        val coordinator = MuteSessionCoordinator(store)
        val nextEnd = muteTestEnd.plusSeconds(60)

        assertTrue(coordinator.startTestMute(next, phone, end = nextEnd, handoffOnly = true))
        val changes = coordinator.reconcileRunningCourses(mapOf(next to nextEnd), phone, muteTestStart)
        assertEquals(listOf(old to MuteRecoveryOutcome.ResponsibilityReleased), changes.released)
        assertEquals(0, phone.dndWrites)
        assertEquals(0, phone.vibrateWrites)
        val generation = store.record(next)?.generation
        assertEquals(MuteRecoveryOutcome.NoAction, coordinator.unmuteWhenDue(old, muteTestEnd, phone, null))
        assertEquals(MuteRecoveryOutcome.NotDue(nextEnd),
            coordinator.unmuteWhenDue(next, muteTestEnd, phone, generation))
        phone.manualDnd = true
        assertEquals(MuteRecoveryOutcome.Recovered,
            coordinator.unmuteWhenDue(next, nextEnd, phone, generation))
        assertFalse(phone.legacyDnd)
        assertTrue(phone.manualDnd)
        assertEquals(1, phone.dndWrites)
        assertEquals(0, phone.normalWrites)
    }

    @Test
    fun `撤权保留 DND 责任且第三次失败提示用户权限恢复后可重试`() {
        val store = TestMuteStore(legacyDnd())
        val phone = TestRinger(supportsAppOwnedDnd = true).apply { legacyDnd = true; hasPolicyAccess = false }
        val coordinator = MuteSessionCoordinator(store)
        assertEquals(MuteRecoveryOutcome.RetryRequired(1), coordinator.unmuteWhenDue(old, muteTestEnd, phone, null))
        val secondAttempt = muteTestEnd.plusSeconds(60)
        // 两个 Alarm 与 Worker 可能都在同一时刻到达，只有首次推进持久计数。
        assertEquals(MuteRecoveryOutcome.NotDue(secondAttempt),
            coordinator.unmuteWhenDue(old, muteTestEnd, phone, null, sharedAlarm = true))
        assertEquals(MuteRecoveryOutcome.NotDue(secondAttempt),
            coordinator.recordWorkerFailure(old, null, muteTestEnd))
        assertEquals(1, store.record(old)?.recoveryAttempt)
        assertEquals(MuteRecoveryOutcome.RetryRequired(2), coordinator.unmuteWhenDue(old, secondAttempt, phone, null))
        val thirdAttempt = secondAttempt.plusSeconds(120)
        assertEquals(MuteRecoveryOutcome.Exhausted, coordinator.unmuteWhenDue(old, thirdAttempt, phone, null))
        assertEquals(MuteSessionStatus.EXHAUSTED_USER_ACTION_REQUIRED, store.record(old)?.status)
        assertEquals(0, phone.dndWrites)
        phone.hasPolicyAccess = true
        val retry = requireNotNull(coordinator.prepareUserRetry(old))
        assertEquals(MuteRecoveryOutcome.NoAction, coordinator.unmuteWhenDue(old, thirdAttempt, phone, null))
        assertEquals(MuteRecoveryOutcome.Recovered, coordinator.unmuteWhenDue(old, thirdAttempt, phone, retry.generation))
        assertTrue(store.records().isEmpty())
    }

    @Test
    fun `用户关闭了 v3 DND 时释放责任且不重建旧隐式规则`() {
        val store = TestMuteStore(legacyDnd())
        val phone = TestRinger(supportsAppOwnedDnd = true)
        val coordinator = MuteSessionCoordinator(store)
        assertEquals(MuteRecoveryOutcome.Recovered, coordinator.unmuteWhenDue(old, muteTestEnd, phone, null))
        assertEquals(0, phone.dndWrites)
        assertNull(store.record(old))
    }

    @Test
    fun `复合责任释放 DND 后铃声失败仅保留震动责任`() {
        val store = TestMuteStore(legacyDnd(compound = true))
        val phone = TestRinger(RingerState.VIBRATE, supportsAppOwnedDnd = true).apply { legacyDnd = true; normal = {} }
        val coordinator = MuteSessionCoordinator(store)
        assertEquals(MuteRecoveryOutcome.RetryRequired(1), coordinator.unmuteWhenDue(old, muteTestEnd, phone, null))
        assertEquals(MuteApplicationMode.RINGER_VIBRATE_FALLBACK, store.record(old)?.ownership?.mode)

        phone.manualDnd = true
        assertEquals(MuteRecoveryOutcome.RetryRequired(2),
            coordinator.unmuteWhenDue(old, muteTestEnd.plusSeconds(60), phone, null))
        assertEquals(1, phone.dndWrites)
        assertEquals(1, phone.normalWrites)
        assertTrue(phone.manualDnd)
    }

    @Test
    fun `震动写入已生效但回包异常且不可读时重建后仍能恢复`() = runBlocking {
        val store = TestMuteStore()
        val phone = TestRinger().apply {
            vibrate = {
                state = RingerState.VIBRATE
                failStateReads = true
                error("Binder 回包丢失")
            }
        }
        assertTrue(MuteSessionCoordinator(store).startTestMute(old, phone))
        val record = requireNotNull(store.record(old))
        val durable = requireNotNull(MuteSessionRecordCodec.decode(
            MuteSessionRecordCodec.preferenceKey(old), MuteSessionRecordCodec.encodeValue(record),
        ))
        phone.failStateReads = false
        val reopened = TestMuteStore(durable)
        val outcome = MuteSessionCoordinator(reopened).unmuteWhenDue(old, muteTestEnd, phone, durable.generation)
        assertEquals(MuteRecoveryOutcome.Recovered, outcome)
        assertEquals(RingerState.NORMAL, phone.state)
        assertTrue(reopened.records().isEmpty())
    }

    @Test
    fun `Binder 异常后即使仍读到响铃也为迟到的系统写入保留责任`() = runBlocking {
        val store = TestMuteStore()
        val phone = TestRinger().apply { vibrate = { error("写入结果未知") } }
        val coordinator = MuteSessionCoordinator(store)
        assertTrue(coordinator.startTestMute(old, phone))
        assertEquals(RingerState.NORMAL, phone.state)
        val generation = requireNotNull(store.record(old)).generation

        phone.state = RingerState.VIBRATE
        assertEquals(MuteRecoveryOutcome.Recovered, coordinator.unmuteWhenDue(old, muteTestEnd, phone, generation))
        assertEquals(RingerState.NORMAL, phone.state)
    }

    @Test
    fun `用户把铃声切到静音后只释放 v2 责任`() {
        val store = TestMuteStore(MuteSessionRecord(old, MuteSessionStatus.ACTIVE, 0, muteTestEnd))
        val phone = TestRinger(RingerState.SILENT)
        assertEquals(MuteRecoveryOutcome.ResponsibilityReleased,
            MuteSessionCoordinator(store).unmuteWhenDue(old, muteTestEnd, phone, null))
        assertEquals(RingerState.SILENT, phone.state)
        assertEquals(0, phone.normalWrites)
        assertTrue(store.records().isEmpty())
    }

    @Test
    fun `耗尽的旧震动记录不能把相同用户状态认成新课租约`() = runBlocking {
        val store = TestMuteStore(MuteSessionRecord(old, MuteSessionStatus.EXHAUSTED_USER_ACTION_REQUIRED, 3, muteTestEnd))
        val phone = TestRinger(RingerState.VIBRATE)
        val coordinator = MuteSessionCoordinator(store)
        assertFalse(coordinator.startTestMute(next, phone))
        assertNotNull(store.record(old))
        assertNull(store.record(next))
        assertEquals(0, phone.vibrateWrites)
    }

    @Test
    fun `停掉唯一课程时立即释放隐式 DND 且保留手动勿扰`() {
        val store = TestMuteStore(legacyDnd())
        val phone = TestRinger(supportsAppOwnedDnd = true).apply { legacyDnd = true; manualDnd = true }
        val changes = MuteSessionCoordinator(store).reconcileRunningCourses(emptyMap(), phone, muteTestStart)

        assertEquals(listOf(old to MuteRecoveryOutcome.Recovered), changes.released)
        assertTrue(changes.reschedule.isEmpty())
        assertFalse(phone.legacyDnd)
        assertTrue(phone.manualDnd)
        assertEquals(1, phone.dndWrites)
        assertEquals(0, phone.normalWrites)
        assertTrue(store.records().isEmpty())
    }

    @Test
    fun `缺少 DND 权限仍可从响铃切震动并在到期恢复`() = runBlocking {
        val store = TestMuteStore()
        val phone = TestRinger().apply { hasPolicyAccess = false }
        val coordinator = MuteSessionCoordinator(store)

        assertTrue(coordinator.startTestMute(old, phone))
        val active = requireNotNull(store.record(old))
        assertEquals(MuteApplicationMode.RINGER_VIBRATE_FALLBACK, active.ownership.mode)
        assertEquals(RingerState.VIBRATE, phone.state)
        assertEquals(MuteRecoveryOutcome.Recovered,
            coordinator.unmuteWhenDue(old, muteTestEnd, phone, active.generation))
        assertEquals(RingerState.NORMAL, phone.state)
        assertEquals(0, phone.dndWrites)
    }

    @Test
    fun `震动写入被系统静默拒绝时撤销责任`() = runBlocking {
        val store = TestMuteStore()
        val phone = TestRinger().apply { vibrate = {} }

        assertFalse(MuteSessionCoordinator(store).startTestMute(old, phone))
        assertEquals(1, phone.vibrateWrites)
        assertEquals(RingerState.NORMAL, phone.state)
        assertTrue(store.records().isEmpty())
    }

    @Test
    fun `震动写入抛异常且实际从未变化时到期只清理责任`() = runBlocking {
        val store = TestMuteStore()
        val phone = TestRinger().apply { vibrate = { error("请求结果未知") } }
        val coordinator = MuteSessionCoordinator(store)
        assertTrue(coordinator.startTestMute(old, phone))
        val active = requireNotNull(store.record(old))

        assertEquals(MuteRecoveryOutcome.ResponsibilityReleased,
            coordinator.unmuteWhenDue(old, muteTestEnd, phone, active.generation))
        assertEquals(RingerState.NORMAL, phone.state)
        assertEquals(0, phone.normalWrites)
        assertTrue(store.records().isEmpty())
    }

    @Test
    fun `恢复响铃已经生效但回包抛异常时仍消费责任`() = runBlocking {
        val store = TestMuteStore()
        val phone = TestRinger().apply { normal = { state = RingerState.NORMAL; error("Binder 回包丢失") } }
        val coordinator = MuteSessionCoordinator(store)
        assertTrue(coordinator.startTestMute(old, phone))

        assertEquals(MuteRecoveryOutcome.Recovered,
            coordinator.unmuteWhenDue(old, muteTestEnd, phone, store.record(old)?.generation))
        assertEquals(RingerState.NORMAL, phone.state)
        assertEquals(1, phone.normalWrites)
        assertTrue(store.records().isEmpty())
    }

    @Test
    fun `系统静默拒绝恢复响铃时保留退避责任直到后续重试成功`() = runBlocking {
        val store = TestMuteStore()
        val phone = TestRinger().apply { normal = {} }
        val coordinator = MuteSessionCoordinator(store)
        assertTrue(coordinator.startTestMute(old, phone))
        val generation = store.record(old)?.generation

        assertEquals(MuteRecoveryOutcome.RetryRequired(1),
            coordinator.unmuteWhenDue(old, muteTestEnd, phone, generation))
        assertEquals(RingerState.VIBRATE, phone.state)
        assertEquals(1, store.record(old)?.recoveryAttempt)
        phone.normal = { phone.state = RingerState.NORMAL }
        assertEquals(MuteRecoveryOutcome.Recovered,
            coordinator.unmuteWhenDue(old, muteTestEnd.plusSeconds(60), phone, generation))
        assertTrue(store.records().isEmpty())
    }

    @Test
    fun `v3 复合责任的 DND 撤销回包异常后仍可完成两项恢复`() {
        val saved = legacyDnd(compound = true)
        val store = TestMuteStore(saved)
        val phone = TestRinger(RingerState.VIBRATE, supportsAppOwnedDnd = true).apply { legacyDnd = true; dndReplyLost = true }
        val coordinator = MuteSessionCoordinator(store)

        assertEquals(MuteRecoveryOutcome.RetryRequired(1), coordinator.unmuteWhenDue(old, muteTestEnd, phone, null))
        assertFalse(phone.legacyDnd)
        assertEquals(saved.ownership, store.record(old)?.ownership)
        assertEquals(RingerState.VIBRATE, phone.state)
        assertEquals(MuteRecoveryOutcome.Recovered,
            coordinator.unmuteWhenDue(old, muteTestEnd.plusSeconds(60), phone, null))
        assertEquals(1, phone.dndWrites)
        assertEquals(1, phone.normalWrites)
        assertTrue(store.records().isEmpty())
    }

    @Test
    fun `v4 用户课中改成静音后后续重叠仍不重新写铃声`() = runBlocking {
        val store = TestMuteStore()
        val phone = TestRinger()
        val coordinator = MuteSessionCoordinator(store)
        assertTrue(coordinator.startTestMute(old, phone))
        phone.state = RingerState.SILENT
        val nextEnd = muteTestEnd.plusSeconds(60)
        assertTrue(coordinator.startTestMute(next, phone, end = nextEnd))

        assertEquals(MuteRecoveryOutcome.ResponsibilityReleased,
            coordinator.unmuteWhenDue(old, muteTestEnd, phone, store.record(old)?.generation))
        assertEquals(MuteRecoveryOutcome.ResponsibilityReleased,
            coordinator.unmuteWhenDue(next, nextEnd, phone, store.record(next)?.generation))
        assertEquals(1, phone.vibrateWrites)
        assertEquals(0, phone.normalWrites)
        assertEquals(RingerState.SILENT, phone.state)
    }

    @Test
    fun `v3 复合责任释放 DND 后铃声状态不可读时保留震动恢复`() {
        val store = TestMuteStore(legacyDnd(compound = true))
        val phone = TestRinger(RingerState.VIBRATE, supportsAppOwnedDnd = true).apply { legacyDnd = true; failStateReads = true }
        val coordinator = MuteSessionCoordinator(store)

        assertEquals(MuteRecoveryOutcome.RetryRequired(1), coordinator.unmuteWhenDue(old, muteTestEnd, phone, null))
        assertEquals(MuteApplicationMode.RINGER_VIBRATE_FALLBACK, store.record(old)?.ownership?.mode)
        assertEquals(0, phone.normalWrites)
        phone.failStateReads = false
        assertEquals(MuteRecoveryOutcome.Recovered,
            coordinator.unmuteWhenDue(old, muteTestEnd.plusSeconds(60), phone, null))
        assertEquals(1, phone.dndWrites)
        assertEquals(1, phone.normalWrites)
    }

    private fun legacyDnd(compound: Boolean = false) = MuteSessionRecord(
        old, MuteSessionStatus.ACTIVE, 0, muteTestEnd,
        MuteSystemOwnership(
            MuteApplicationMode.APP_OWNED_DND, RingerState.NORMAL,
            RingerState.VIBRATE.takeIf { compound }, appDndActivationOwned = true,
        ),
    )
}
