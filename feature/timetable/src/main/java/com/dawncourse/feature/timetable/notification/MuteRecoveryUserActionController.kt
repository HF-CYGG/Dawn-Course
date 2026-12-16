package com.dawncourse.feature.timetable.notification

import com.dawncourse.core.domain.model.TriggerKey
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** 应用前台对耗尽责任的可观察查询与显式用户操作入口。 */
@Singleton
class MuteRecoveryUserActionController @Inject constructor(
    private val store: MuteSessionPersistence,
    private val coordinator: MuteSessionCoordinator,
    private val scheduler: MuteRecoveryWorkScheduler,
    private val notificationHelper: MuteRecoveryAttention
) {
    /** 只向 UI 暴露需要用户处理的责任，并保持稳定顺序。 */
    fun observeExhaustedRecords(): Flow<List<MuteSessionRecord>> = store.observeRecords().map { records ->
        records.filter { record ->
            record.status == MuteSessionStatus.EXHAUSTED_USER_ACTION_REQUIRED
        }.sortedBy { record -> record.key.toString() }
    }

    /**
     * 应用/系统事件启动时按持久状态补齐专用 Work；不依赖 ScheduledTriggerRegistry。
     */
    suspend fun reconcilePersistedState() = withContext(Dispatchers.IO) {
        val plan = MuteRecoveryBootstrapPolicy.plan(store.records(), Instant.now())
        var allConfirmed = true
        plan.works.forEach { work ->
            val enqueued = try {
                scheduler.enqueueFor(work)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                false
            }
            if (!enqueued) allConfirmed = false
        }
        notificationHelper.refreshForCurrentState()
        check(allConfirmed) { "静音恢复任务对账未完全确认" }
    }

    /** 用户确认 DND 权限可用后立即安排一次受控重试。 */
    suspend fun retry(key: TriggerKey): Boolean = withContext(Dispatchers.IO) {
        val pending = coordinator.prepareUserRetry(key) ?: return@withContext false
        val enqueued = try {
            scheduler.enqueueFor(pending.recoveryWorkPlan(Instant.now()))
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            false
        }
        if (!enqueued) {
            coordinator.restoreExhaustedAfterFailedRetry(pending)
        }
        notificationHelper.refreshForCurrentState()
        enqueued
    }

    /** 用户确认后清理责任，已经下发的恢复入口因代际检查而失效。 */
    suspend fun release(key: TriggerKey): Boolean = withContext(Dispatchers.IO) {
        if (!coordinator.releaseByUser(key)) return@withContext false
        notificationHelper.refreshForCurrentState()
        true
    }
}
