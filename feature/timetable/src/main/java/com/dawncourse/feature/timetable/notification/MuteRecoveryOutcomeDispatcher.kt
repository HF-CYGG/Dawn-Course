package com.dawncourse.feature.timetable.notification

import com.dawncourse.core.domain.model.TriggerKey
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/** Receiver 与课表对账只补齐持久恢复，不取消或降级其他入口正在处理的责任。 */
@Singleton
class MuteRecoveryOutcomeDispatcher @Inject constructor(
    private val scheduler: MuteRecoveryWorkScheduler,
    private val notificationHelper: MuteRecoveryAttention,
) {
    suspend fun dispatch(key: TriggerKey, outcome: MuteRecoveryOutcome) {
        when (outcome) {
            is MuteRecoveryOutcome.NotDue ->
                check(scheduler.enqueueAt(key, outcome.recoveryAt)) { "静音恢复任务重排未确认" }
            is MuteRecoveryOutcome.RetryRequired -> {
                val delay = WorkManagerMuteRecoveryScheduler.recoveryDelayMinutes(outcome.attempt)
                val runAt = Instant.now().plusSeconds(delay * 60)
                check(scheduler.enqueueAt(key, runAt)) { "静音恢复重试入队未确认" }
                notificationHelper.refreshForCurrentState()
            }
            MuteRecoveryOutcome.Recovered,
            MuteRecoveryOutcome.ResponsibilityReleased,
            MuteRecoveryOutcome.Exhausted -> notificationHelper.refreshForCurrentState()
            MuteRecoveryOutcome.NoAction -> Unit
        }
    }
}
