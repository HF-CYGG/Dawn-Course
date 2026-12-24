package com.dawncourse.feature.timetable.notification

import com.dawncourse.core.domain.model.TriggerKey
import java.io.IOException
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MuteRecoveryAsyncSchedulingTest {
    private val key = muteTestKey(1)

    @Test
    fun `启动对账失败保留同一代 ACTIVE 供已有恢复入口及下次对账处理`() = runBlocking {
        val record = MuteSessionRecord(key, MuteSessionStatus.ACTIVE, 0, muteTestEnd,
            MuteSystemOwnership.vibration(), UUID.randomUUID())
        val store = TestMuteStore(record)
        val scheduler = FakeScheduler { false }
        val attention = FakeAttention()
        val controller = MuteRecoveryUserActionController(store, MuteSessionCoordinator(store), scheduler, attention)

        assertTrue(runCatching { controller.reconcilePersistedState() }.isFailure)
        assertEquals(listOf(key to record.generation), scheduler.addresses)
        assertEquals(record, store.record(key))
        assertEquals(1, attention.refreshes)
    }

    @Test
    fun `Receiver 的重试提交失败不会把持久责任提前耗尽`() = runBlocking {
        val record = MuteSessionRecord(key, MuteSessionStatus.RECOVERY_PENDING, 1)
        val store = TestMuteStore(record)
        val dispatcher = MuteRecoveryOutcomeDispatcher(FakeScheduler { false }, FakeAttention())

        assertTrue(runCatching { dispatcher.dispatch(key, MuteRecoveryOutcome.RetryRequired(1)) }.isFailure)
        assertEquals(record, store.record(key))
    }

    @Test
    fun `用户重试入队失败只回滚自己写入的状态`() = runBlocking {
        val exhausted = MuteSessionRecord(key, MuteSessionStatus.EXHAUSTED_USER_ACTION_REQUIRED, 3)
        val store = TestMuteStore(exhausted)
        val coordinator = MuteSessionCoordinator(store)
        val attention = FakeAttention()
        val failed = MuteRecoveryUserActionController(store, coordinator, FakeScheduler { false }, attention)
        assertFalse(failed.retry(key))
        val previous = requireNotNull(store.record(key))
        assertEquals(MuteSessionStatus.EXHAUSTED_USER_ACTION_REQUIRED, previous.status)
        assertEquals(1, attention.refreshes)

        val later = MuteRecoveryUserActionController(store, coordinator, FakeScheduler {
            val pending = requireNotNull(store.record(key))
            assertNotEquals(previous.generation, pending.generation)
            assertEquals(MuteSessionStatus.RECOVERY_PENDING, pending.status)
            coordinator.recordWorkerFailure(key, pending.generation, Instant.now())
            false
        }, attention)
        assertFalse(later.retry(key))
        assertEquals(1, store.record(key)?.recoveryAttempt)
        assertEquals(MuteSessionStatus.RECOVERY_PENDING, store.record(key)?.status)
        assertEquals(2, attention.refreshes)
    }

    @Test
    fun `异步 enqueue adapter 等待并传播 Operation 失败`() = runBlocking {
        val registered = CompletableDeferred<(Boolean) -> Unit>()
        val waiting = async { awaitEnqueueCompletion { registered.complete(it) } }
        val complete = registered.await()
        assertFalse(waiting.isCompleted)
        complete(false)
        assertFalse(waiting.await())
    }

    @Test
    fun `启动对账按持久截止和代际确认 Work 并保留 ACTIVE`() = runBlocking {
        val future = Instant.now().plusSeconds(240)
        val generation = UUID.randomUUID()
        val active = MuteSessionRecord(key, MuteSessionStatus.ACTIVE, 0, future,
            MuteSystemOwnership.vibration(), generation, generation)
        val store = TestMuteStore(active)
        val scheduler = FakeScheduler { true }
        val attention = FakeAttention()
        val controller = MuteRecoveryUserActionController(store, MuteSessionCoordinator(store), scheduler, attention)

        controller.reconcilePersistedState()

        assertEquals(listOf(key to generation), scheduler.addresses)
        assertEquals(listOf(future), scheduler.deadlines)
        assertEquals(active, store.record(key))
        assertEquals(1, attention.refreshes)
    }

    @Test
    fun `课次从十二点缩到十一点后中断重排启动对账仍建立十一点 Work`() = runBlocking {
        val before = Instant.parse("2099-09-02T10:00:00Z")
        val revisedEnd = Instant.parse("2099-09-02T11:00:00Z")
        val oldEnd = Instant.parse("2099-09-02T12:00:00Z")
        val nextEnd = Instant.parse("2099-09-02T13:00:00Z")
        val generation = UUID.randomUUID()
        val original = MuteSessionRecord(key, MuteSessionStatus.ACTIVE, 0, oldEnd,
            MuteSystemOwnership.vibration(), generation, generation)
        val originalStore = TestMuteStore(original)
        val scheduler = FakeScheduler { true }
        val phone = TestRinger(RingerState.VIBRATE)
        val oldWork = original.recoveryWorkPlan(before)
        scheduler.enqueueFor(oldWork)

        // 只完成 Store 更新，模拟旧进程在提交新 Alarm/Work 前退出。
        MuteSessionCoordinator(originalStore).reconcileRunningCourses(mapOf(key to revisedEnd), phone, before)
        val persisted = requireNotNull(originalStore.record(key))
        val reopened = TestMuteStore(requireNotNull(MuteSessionRecordCodec.decode(
            MuteSessionRecordCodec.preferenceKey(key), MuteSessionRecordCodec.encodeValue(persisted),
        )))
        val rebuilt = MuteSessionCoordinator(reopened)
        val bootstrap = MuteRecoveryUserActionController(reopened, rebuilt, scheduler, FakeAttention())
        bootstrap.reconcilePersistedState()
        bootstrap.reconcilePersistedState()

        val currentWork = scheduler.kept.values.single { it.deadline == revisedEnd }
        assertEquals(2, scheduler.kept.size)
        assertNotEquals(oldWork.uniqueWorkName, currentWork.uniqueWorkName)
        assertEquals(revisedEnd, currentWork.runAt)
        assertEquals(generation, currentWork.generation)
        assertEquals(MuteRecoveryOutcome.Recovered,
            rebuilt.unmuteWhenDue(key, currentWork.runAt, phone, currentWork.generation))

        assertTrue(rebuilt.startTestMute(key, phone, end = nextEnd, now = { revisedEnd }))
        val next = reopened.record(key)
        assertEquals(MuteRecoveryOutcome.NoAction,
            rebuilt.unmuteWhenDue(key, oldWork.runAt, phone, oldWork.generation))
        assertEquals(MuteRecoveryOutcome.NotDue(nextEnd),
            rebuilt.unmuteWhenDue(key, oldWork.runAt, phone, null, sharedAlarm = true))
        assertEquals(next, reopened.record(key))
        assertEquals(RingerState.VIBRATE, phone.state)
        assertEquals(1, phone.normalWrites)
    }

    @Test
    fun `Worker 基础设施失败次数跨实例保留并在第三次耗尽`() {
        val generation = UUID.randomUUID()
        val pending = MuteSessionRecord(key, MuteSessionStatus.RECOVERY_PENDING, 1, muteTestEnd,
            MuteSystemOwnership.vibration(), generation, generation)
        val store = TestMuteStore(pending)
        assertEquals(MuteRecoveryOutcome.RetryRequired(2),
            MuteSessionCoordinator(store).recordWorkerFailure(key, generation, muteTestEnd))
        val retryAt = muteTestEnd.plusSeconds(120)
        val reopened = TestMuteStore(requireNotNull(store.record(key)))
        assertEquals(MuteRecoveryOutcome.NotDue(retryAt),
            MuteSessionCoordinator(reopened).recordWorkerFailure(key, generation, muteTestEnd))
        assertEquals(MuteRecoveryOutcome.Exhausted,
            MuteSessionCoordinator(reopened).recordWorkerFailure(key, generation, retryAt))
        assertEquals(MuteSessionStatus.EXHAUSTED_USER_ACTION_REQUIRED, reopened.record(key)?.status)
        assertEquals(3, reopened.record(key)?.recoveryAttempt)
    }

    @Test
    fun `Worker 不能持久记录基础设施故障时传播错误且保留原责任`() {
        val pending = MuteSessionRecord(key, MuteSessionStatus.RECOVERY_PENDING, 2, muteTestEnd)
        val store = TestMuteStore(pending).apply { beforeSave = { throw IOException("写入失败") } }
        val result = runCatching { MuteSessionCoordinator(store).recordWorkerFailure(key, null, muteTestEnd) }

        assertTrue(result.exceptionOrNull() is IOException)
        assertEquals(pending, store.record(key))
    }

    @Test
    fun `Worker 基础设施失败前责任已被其他入口消费时无操作`() {
        val store = TestMuteStore(MuteSessionRecord(key, MuteSessionStatus.ACTIVE, 0, muteTestEnd))
        val coordinator = MuteSessionCoordinator(store)
        assertEquals(MuteRecoveryOutcome.Recovered,
            coordinator.unmuteWhenDue(key, muteTestEnd, TestRinger(RingerState.VIBRATE), null))
        assertEquals(MuteRecoveryOutcome.NoAction, coordinator.recordWorkerFailure(key, null, muteTestEnd))
        assertNull(store.record(key))
    }

    @Test
    fun `用户重试入队等待被取消仍保留 PENDING 供启动对账`() = runBlocking {
        val store = TestMuteStore(MuteSessionRecord(key, MuteSessionStatus.EXHAUSTED_USER_ACTION_REQUIRED, 3))
        val enqueuing = CompletableDeferred<Unit>()
        val scheduler = FakeScheduler {
            enqueuing.complete(Unit)
            CompletableDeferred<Boolean>().await()
        }
        val attention = FakeAttention()
        val controller = MuteRecoveryUserActionController(store, MuteSessionCoordinator(store), scheduler, attention)
        val retry = async { controller.retry(key) }

        enqueuing.await()
        retry.cancelAndJoin()
        val pending = requireNotNull(store.record(key))
        assertTrue(retry.isCancelled)
        assertEquals(MuteSessionStatus.RECOVERY_PENDING, pending.status)
        assertEquals(0, pending.recoveryAttempt)
        val bootstrap = MuteRecoveryBootstrapPolicy.plan(store.records(), Instant.now())
        assertEquals(pending.generation, bootstrap.works.single().generation)
        assertEquals(0, attention.refreshes)
    }

    private class FakeScheduler(private val confirm: suspend () -> Boolean) : MuteRecoveryWorkScheduler {
        val addresses = mutableListOf<Pair<TriggerKey, UUID?>>()
        val deadlines = mutableListOf<Instant>()
        val kept = linkedMapOf<String, MuteRecoveryWorkPlan>()
        override suspend fun enqueueAt(key: TriggerKey, runAt: Instant): Boolean = confirm()
        override suspend fun enqueueFor(plan: MuteRecoveryWorkPlan): Boolean {
            addresses += plan.key to plan.generation
            deadlines += plan.runAt
            if (!confirm()) return false
            kept.putIfAbsent(plan.uniqueWorkName, plan)
            return true
        }
    }

    private class FakeAttention : MuteRecoveryAttention {
        var refreshes = 0
        override fun showExhausted() = Unit
        override fun cancel() = Unit
        override fun refreshForCurrentState() { refreshes += 1 }
    }
}
