package com.dawncourse.feature.timetable.notification

import com.dawncourse.core.domain.model.TriggerKey
import com.dawncourse.core.domain.model.TriggerKind
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MuteSessionCoordinatorTest {
    @Test
    fun `准备状态先持久化且双入口确认前铃声保持响铃`() = runBlocking {
        val store = TestMuteStore()
        val phone = TestRinger()
        val coordinator = MuteSessionCoordinator(store)
        val key = muteTestKey(1)
        val enqueuing = CompletableDeferred<Unit>()
        val confirmed = CompletableDeferred<Boolean>()
        val activation = async {
            coordinator.startTestMute(key, phone,
                alarm = {
                    assertEquals(it, store.record(key))
                    assertEquals(MuteSessionStatus.PREPARING, it.status)
                    assertEquals(setOf(key), store.protectedKeys())
                    true
                },
                work = {
                    enqueuing.complete(Unit)
                    confirmed.await()
                },
            )
        }
        enqueuing.await()
        assertEquals(RingerState.NORMAL, phone.state)
        assertEquals(0, phone.vibrateWrites)
        confirmed.complete(true)
        assertTrue(activation.await())
        assertEquals(MuteSessionStatus.ACTIVE, store.record(key)?.status)
        assertEquals(RingerState.VIBRATE, phone.state)
    }

    @Test
    fun `独立闹钟或 Work 未确认时撤销准备并跳过静音`() = runBlocking {
        val store = TestMuteStore()
        val phone = TestRinger()
        val coordinator = MuteSessionCoordinator(store)
        val key = muteTestKey(1)

        assertFalse(coordinator.startTestMute(key, phone, alarm = { false }, work = { error("Alarm 未确认") }))
        assertFalse(coordinator.startTestMute(key, phone, work = { false }))
        assertTrue(store.records().isEmpty())
        assertEquals(RingerState.NORMAL, phone.state)
        assertEquals(0, phone.vibrateWrites)
    }

    @Test
    fun `ACTIVE 持久化失败时已确认的入口也不会允许静音`() = runBlocking {
        val store = TestMuteStore()
        val phone = TestRinger()
        val coordinator = MuteSessionCoordinator(store)
        val key = muteTestKey(1)
        store.beforeSave = { if (it.status == MuteSessionStatus.ACTIVE) throw IOException("写入失败") }

        assertTrue(runCatching { coordinator.startTestMute(key, phone) }.exceptionOrNull() is IOException)
        assertTrue(store.records().isEmpty())
        assertEquals(0, phone.vibrateWrites)
    }

    @Test
    fun `入队等待取消后已提交的旧入口不能接管同 Key 的新会话`() = runBlocking {
        val store = TestMuteStore()
        val phone = TestRinger()
        val coordinator = MuteSessionCoordinator(store)
        val key = muteTestKey(1)
        val work = CompletableDeferred<MuteSessionRecord>()
        val waiter = async {
            coordinator.startTestMute(key, phone, work = {
                work.complete(it)
                CompletableDeferred<Boolean>().await()
            })
        }
        val old = work.await()
        waiter.cancelAndJoin()
        assertNull(store.record(key))
        assertTrue(coordinator.startTestMute(key, phone))
        val current = requireNotNull(store.record(key))

        assertNotEquals(old.generation, current.generation)
        assertEquals(MuteRecoveryOutcome.NoAction, coordinator.unmuteWhenDue(key, muteTestEnd, phone, old.generation))
        assertEquals(MuteRecoveryOutcome.NoAction, coordinator.unmuteWhenDue(key, muteTestEnd, phone, null))
        assertEquals(MuteRecoveryOutcome.NoAction, coordinator.recordWorkerFailure(key, old.generation, muteTestEnd))
        assertEquals(current, store.record(key))
        assertEquals(0, phone.normalWrites)
    }

    @Test
    fun `准备入队期间手动修改系统状态时跳过本次激活`() = runBlocking {
        val store = TestMuteStore()
        val phone = TestRinger()
        val coordinator = MuteSessionCoordinator(store)
        assertFalse(coordinator.startTestMute(muteTestKey(1), phone, work = {
            phone.state = RingerState.SILENT
            true
        }))
        assertEquals(RingerState.SILENT, phone.state)
        assertTrue(store.records().isEmpty())
    }

    @Test
    fun `进程重建仅发现过期准备状态时不恢复用户的震动模式`() {
        val key = muteTestKey(1)
        val generation = UUID.randomUUID()
        val store = TestMuteStore(MuteSessionRecord(key, MuteSessionStatus.PREPARING, 0, muteTestEnd,
            MuteSystemOwnership.vibration(), generation, generation))
        val phone = TestRinger(RingerState.VIBRATE)

        val outcome = MuteSessionCoordinator(store).unmuteWhenDue(key, muteTestEnd, phone, generation)

        assertEquals(MuteRecoveryOutcome.NoAction, outcome)
        assertTrue(store.records().isEmpty())
        assertEquals(0, phone.normalWrites)
    }

    @Test
    fun `双课并发入队后共享租约且只在最后课次触发恢复`() = runBlocking {
        val store = TestMuteStore()
        val phone = TestRinger()
        val coordinator = MuteSessionCoordinator(store)
        val first = muteTestKey(1)
        val second = muteTestKey(2)
        val enqueuing = CompletableDeferred<Unit>()
        val confirmed = CompletableDeferred<Boolean>()
        val firstActivation = async {
            coordinator.startTestMute(first, phone, work = { enqueuing.complete(Unit); confirmed.await() })
        }
        enqueuing.await()
        val secondActivation = async { coordinator.startTestMute(second, phone, end = muteTestEnd.plusSeconds(60)) }
        confirmed.complete(true)

        assertTrue(firstActivation.await())
        assertTrue(secondActivation.await())
        val records = store.records().associateBy { it.key }
        assertEquals(records[first]?.leaseId, records[second]?.leaseId)
        assertEquals(1, phone.vibrateWrites)
        assertEquals(MuteRecoveryOutcome.ResponsibilityReleased,
            coordinator.unmuteWhenDue(first, muteTestEnd, phone, records[first]?.generation))
        assertEquals(RingerState.VIBRATE, phone.state)
        assertEquals(MuteRecoveryOutcome.Recovered,
            coordinator.unmuteWhenDue(second, muteTestEnd.plusSeconds(60), phone, records[second]?.generation))
        assertEquals(1, phone.normalWrites)
    }

    @Test
    fun `共享精确闹钟独立闹钟和 Worker 同时到期也只释放一次`() = runBlocking {
        val store = TestMuteStore()
        val phone = TestRinger()
        val key = muteTestKey(1)
        val coordinator = MuteSessionCoordinator(store)
        assertTrue(coordinator.startTestMute(key, phone))
        val generation = store.record(key)?.generation
        val release = CompletableDeferred<Unit>()
        val exact = async(Dispatchers.Default) {
            release.await()
            coordinator.unmuteWhenDue(key, muteTestEnd, phone, null, sharedAlarm = true)
        }
        val independent = List(2) {
            async(Dispatchers.Default) {
                release.await()
                coordinator.unmuteWhenDue(key, muteTestEnd, phone, generation)
            }
        }
        release.complete(Unit)
        val outcomes = (independent + exact).awaitAll()

        assertEquals(1, outcomes.count { it == MuteRecoveryOutcome.Recovered })
        assertEquals(2, outcomes.count { it == MuteRecoveryOutcome.NoAction })
        assertEquals(1, phone.normalWrites)
        assertTrue(store.records().isEmpty())
    }

    @Test
    fun `延长课程后早到的共享旧闹钟和 Worker 异常均不推进恢复`() = runBlocking {
        val store = TestMuteStore()
        val phone = TestRinger()
        val key = muteTestKey(1)
        val coordinator = MuteSessionCoordinator(store)
        val lateEnd = muteTestEnd.plusSeconds(60)

        assertTrue(coordinator.startTestMute(key, phone))
        val generation = store.record(key)?.generation
        coordinator.reconcileRunningCourses(mapOf(key to lateEnd), phone, muteTestStart)
        assertEquals(MuteRecoveryOutcome.NotDue(lateEnd),
            coordinator.unmuteWhenDue(key, muteTestEnd, phone, null, sharedAlarm = true))
        assertEquals(MuteRecoveryOutcome.NotDue(lateEnd),
            coordinator.unmuteWhenDue(key, muteTestEnd, phone, generation))
        assertEquals(MuteRecoveryOutcome.NotDue(lateEnd),
            coordinator.recordWorkerFailure(key, generation, muteTestEnd))
        assertEquals(0, store.record(key)?.recoveryAttempt)
        assertEquals(MuteRecoveryOutcome.Recovered, coordinator.unmuteWhenDue(key, lateEnd, phone, generation))
    }

    @Test
    fun `下一课恢复入口未确认期间旧课仍可释放且准备记录不会重开`() = runBlocking {
        val store = TestMuteStore()
        val phone = TestRinger()
        val coordinator = MuteSessionCoordinator(store)
        val old = muteTestKey(1)
        val next = muteTestKey(2)
        assertTrue(coordinator.startTestMute(old, phone))
        val oldGeneration = store.record(old)?.generation
        val nextActivated = coordinator.startTestMute(next, phone, end = muteTestEnd.plusSeconds(60), work = {
            assertEquals(MuteRecoveryOutcome.Recovered, coordinator.unmuteWhenDue(old, muteTestEnd, phone, oldGeneration))
            assertEquals(RingerState.NORMAL, phone.state)
            true
        })

        assertFalse(nextActivated)
        assertEquals(1, phone.vibrateWrites)
        assertTrue(store.records().isEmpty())
    }

    @Test
    fun `单调预算或课次结束截止前未确认时跳过激活`() = runBlocking {
        val store = TestMuteStore()
        val phone = TestRinger()
        val coordinator = MuteSessionCoordinator(store)
        val key = muteTestKey(1)
        var withinBudget = true
        assertFalse(coordinator.startTestMute(key, phone, budget = { withinBudget }, work = {
            withinBudget = false
            true
        }))
        var now = muteTestStart
        assertFalse(coordinator.startTestMute(key, phone, now = { now }, work = {
            now = muteTestEnd
            true
        }))
        assertTrue(store.records().isEmpty())
        assertEquals(0, phone.vibrateWrites)
    }
    @Test
    fun `两个重叠 legacy 课次同刻恢复只切一次响铃且无需 DND 权限`() = runBlocking {
        val first = muteTestKey(1)
        val second = muteTestKey(2)
        val store = TestMuteStore(
            MuteSessionRecord(first, MuteSessionStatus.ACTIVE, 0, muteTestEnd),
            MuteSessionRecord(second, MuteSessionStatus.ACTIVE, 0, muteTestEnd),
        )
        val phone = TestRinger(RingerState.VIBRATE).apply { hasPolicyAccess = false }
        val coordinator = MuteSessionCoordinator(store)
        val simultaneous = CompletableDeferred<Unit>()
        val outcomes = listOf(first, second).map { key ->
            async(Dispatchers.Default) {
                simultaneous.await()
                coordinator.unmuteWhenDue(key, muteTestEnd, phone, null)
            }
        }
        simultaneous.complete(Unit)

        assertEquals(setOf(MuteRecoveryOutcome.ResponsibilityReleased, MuteRecoveryOutcome.Recovered),
            outcomes.awaitAll().toSet())
        assertEquals(1, phone.normalWrites)
        assertEquals(0, phone.dndWrites)
        assertTrue(store.records().isEmpty())
    }

    @Test
    fun `保留旧耗尽记录也可让新租约正常开启和恢复`() = runBlocking {
        val exhausted = MuteSessionRecord(muteTestKey(1), MuteSessionStatus.EXHAUSTED_USER_ACTION_REQUIRED, 3)
        val fresh = muteTestKey(2)
        val store = TestMuteStore(exhausted)
        val phone = TestRinger()
        val coordinator = MuteSessionCoordinator(store)

        assertTrue(coordinator.startTestMute(fresh, phone))
        assertEquals(MuteRecoveryOutcome.Recovered,
            coordinator.unmuteWhenDue(fresh, muteTestEnd, phone, store.record(fresh)?.generation))
        assertEquals(setOf(exhausted), store.records())
        assertEquals(RingerState.NORMAL, phone.state)
    }

    @Test
    fun `用户手动解决后只清理耗尽责任且旧入口成为空操作`() {
        val generation = UUID.randomUUID()
        val old = muteTestKey(1)
        val active = muteTestKey(2)
        val store = TestMuteStore(
            MuteSessionRecord(old, MuteSessionStatus.EXHAUSTED_USER_ACTION_REQUIRED, 3, muteTestEnd,
                MuteSystemOwnership.vibration(), generation, generation),
            MuteSessionRecord(active, MuteSessionStatus.ACTIVE, 0),
        )
        val coordinator = MuteSessionCoordinator(store)
        val phone = TestRinger()

        assertFalse(coordinator.releaseByUser(active))
        assertTrue(coordinator.releaseByUser(old))
        assertFalse(coordinator.releaseByUser(old))
        assertEquals(MuteRecoveryOutcome.NoAction, coordinator.unmuteWhenDue(old, muteTestEnd, phone, generation))
        assertEquals(setOf(active), store.protectedKeys())
        assertEquals(0, phone.normalWrites)
    }

    @Test
    fun `待确认的新课关闭开关时不丢已有震动退出责任`() = runBlocking {
        val store = TestMuteStore()
        val phone = TestRinger()
        val coordinator = MuteSessionCoordinator(store)
        val current = muteTestKey(1)
        val next = muteTestKey(2)
        assertTrue(coordinator.startTestMute(current, phone))
        val original = requireNotNull(store.record(current))
        var enabled = true

        assertFalse(coordinator.startTestMute(next, phone, work = {
            enabled = false
            true
        }, canApplyMute = { enabled }))

        assertNull(store.record(next))
        assertEquals(original, store.record(current))
        assertEquals(RingerState.VIBRATE, phone.state)
        assertEquals(MuteRecoveryOutcome.Recovered,
            coordinator.unmuteWhenDue(current, muteTestEnd, phone, original.generation))
        assertEquals(1, phone.normalWrites)
    }

    @Test
    fun `键控 v2 恢复对手动 DND 保持只读并保留恢复责任`() {
        val key = muteTestKey(1)
        val store = TestMuteStore(MuteSessionRecord(key, MuteSessionStatus.ACTIVE, 0, muteTestEnd))
        val phone = TestRinger(RingerState.VIBRATE).apply { manualDnd = true; hasPolicyAccess = false }

        assertEquals(MuteRecoveryOutcome.RetryRequired(1),
            MuteSessionCoordinator(store).unmuteWhenDue(key, muteTestEnd, phone, null))
        assertEquals(MuteSessionStatus.RECOVERY_PENDING, store.record(key)?.status)
        assertEquals(RingerState.VIBRATE, phone.state)
        assertTrue(phone.manualDnd)
        assertEquals(0, phone.dndWrites)
        assertEquals(0, phone.normalWrites)
    }

}

internal val muteTestStart: Instant = Instant.parse("2026-09-02T09:00:00Z")
internal val muteTestEnd: Instant = muteTestStart.plusSeconds(1800)
internal fun muteTestKey(id: Long) = TriggerKey(1, id, LocalDate.of(2026, 9, 2), TriggerKind.UNMUTE)

internal suspend fun MuteSessionCoordinator.startTestMute(
    key: TriggerKey,
    phone: RingerController,
    end: Instant = muteTestEnd,
    now: () -> Instant = { muteTestStart },
    budget: () -> Boolean = { true },
    handoffOnly: Boolean = false,
    alarm: (MuteSessionRecord) -> Boolean = { true },
    work: suspend (MuteSessionRecord) -> Boolean = { true },
    canApplyMute: suspend () -> Boolean = { true },
): Boolean = mute(key, phone, end, now, budget, handoffOnly, alarm, work, canApplyMute)

internal class TestMuteStore(vararg initial: MuteSessionRecord) : MuteSessionPersistence {
    private val values = initial.associateByTo(linkedMapOf()) { it.key }
    var beforeSave: (MuteSessionRecord) -> Unit = {}
    override fun records(): Set<MuteSessionRecord> = values.values.toSet()
    override fun save(record: MuteSessionRecord) {
        beforeSave(record)
        values[record.key] = record
    }
    override fun remove(key: TriggerKey): Boolean = values.remove(key) != null
}

internal class TestRinger(
    state: RingerState = RingerState.NORMAL,
    override var supportsAppOwnedDnd: Boolean = false,
) : RingerController {
    private var actualState = state
    var failStateReads = false
    override var state: RingerState
        get() {
            check(!failStateReads)
            return actualState
        }
        set(value) { actualState = value }
    override var hasPolicyAccess = true
    var manualDnd = false
    var legacyDnd = false
    var vibrateWrites = 0
    var normalWrites = 0
    var dndWrites = 0
    var dndReplyLost = false
    var vibrate: () -> Unit = { this.state = RingerState.VIBRATE }
    var normal: () -> Unit = { this.state = RingerState.NORMAL }

    override val hasActiveDnd: Boolean get() = manualDnd || legacyDnd
    override fun deactivateAppOwnedDnd(): Boolean {
        dndWrites += 1
        legacyDnd = false
        if (dndReplyLost) error("DND Binder 回包丢失")
        return true
    }
    override fun setVibrate() {
        vibrateWrites += 1
        vibrate()
    }
    override fun setNormal() {
        normalWrites += 1
        normal()
    }
}
