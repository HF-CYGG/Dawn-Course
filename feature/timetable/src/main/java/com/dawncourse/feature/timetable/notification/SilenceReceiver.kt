package com.dawncourse.feature.timetable.notification

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import com.dawncourse.core.domain.model.TriggerKey
import com.dawncourse.core.domain.model.TriggerKind
import com.dawncourse.core.domain.repository.CourseRepository
import com.dawncourse.core.domain.repository.ActiveTimetableActionGate
import com.dawncourse.core.domain.repository.SettingsRepository
import com.dawncourse.core.domain.repository.OperationalDataGate
import com.dawncourse.core.domain.repository.OperationalDataReadiness
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** 仅处理有效新 TriggerKey URI 的应用静音会话广播。 */
class SilenceReceiver : BroadcastReceiver() {
    companion object {
        /** 课程开始静音 action。 */
        const val ACTION_MUTE = "com.dawncourse.action.MUTE"
        /** 课程结束安全恢复 action。 */
        const val ACTION_UNMUTE = "com.dawncourse.action.UNMUTE"
        private const val TAG = "SilenceReceiver"

        /** goAsync 窗口内可等待数据库就绪的上限；避免进程刚被拉起时因 STARTING 直接丢弃自动静音。 */
        private const val DATABASE_READY_AWAIT_TIMEOUT_MS = 750L
    }

    /** MUTE 二次校验所需领域依赖。 */
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface ReceiverEntryPoint {
        /** MUTE 在解析数据库 Repository 前检查；UNMUTE 补偿路径不依赖此状态。 */
        fun operationalDataGate(): OperationalDataGate
        /** MUTE 在启动窗口内没等到数据库就绪时，改由持久任务补投的调度器。 */
        fun triggerReadinessRetryScheduler(): TriggerReadinessRetryScheduler
        /** 设置仓库。 */
        fun settingsRepository(): SettingsRepository
        /** 课程仓库。 */
        fun courseRepository(): CourseRepository
        /** 与 Profile 切换共用的最终动作线性化门。 */
        fun activeTimetableActionGate(): ActiveTimetableActionGate
        /** 周次计算用例。 */
        fun actualTriggerOccurrenceResolver(): ActualTriggerOccurrenceResolver
        /** 进程内唯一静音协调入口，内部持有同一 Singleton Store。 */
        fun silenceHelper(): SilenceHelper
        /** 按持久恢复结果补齐专用 Worker 并刷新用户警示。 */
        fun muteRecoveryOutcomeDispatcher(): MuteRecoveryOutcomeDispatcher
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (LegacyUnmuteUpgradePolicy.isUnownedBroadcast(intent.action, intent.dataString)) return
        val independentAlarm = MuteRecoveryAlarmIdentity.decode(intent.action, intent.dataString)
        val key = independentAlarm?.key ?: TriggerIntentPolicy.parse(intent.action, intent.dataString) ?: return
        if (key.profileId == TriggerKey.LEGACY_PROFILE_ID || key.kind == TriggerKind.REMINDER) return

        val deadline = SystemClock.elapsedRealtime() + MUTE_RECOVERY_BUDGET_MS
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val remaining = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
                val finished = withTimeoutOrNull(remaining) {
                    val entryPoint = EntryPointAccessors.fromApplication(
                        context.applicationContext,
                        ReceiverEntryPoint::class.java,
                    )
                    if (key.kind == TriggerKind.MUTE) {
                        val readiness = entryPoint.operationalDataGate().awaitReadiness(DATABASE_READY_AWAIT_TIMEOUT_MS)
                        if (readiness == OperationalDataReadiness.READY) {
                            muteIfStillValid(context, key, entryPoint, deadline)
                        } else if (!entryPoint.triggerReadinessRetryScheduler().enqueue(key, precision = null)) {
                            // scheduler 先持久化 journal，后续对账可重放。
                            Log.w(TAG, "自动静音补投入队未确认")
                        }
                    } else {
                        // UNMUTE 只读持久会话与系统状态，不解析课表、设置或启动 DB。
                        val outcome = entryPoint.silenceHelper().unmuteOwnedSession(
                            context, key, independentAlarm?.generation, sharedAlarm = independentAlarm == null,
                        )
                        if (independentAlarm != null && outcome is MuteRecoveryOutcome.NotDue &&
                            SystemClock.elapsedRealtime() < deadline
                        ) {
                            // 课次延长或另一个租约仍在上课时，补回已消费的专用 Alarm。
                            try {
                                MuteRecoveryAlarm.arm(context, independentAlarm, outcome.recoveryAt)
                            } catch (_: Exception) {
                                Log.w(TAG, "静音恢复闹钟重排未确认")
                            }
                        }
                        entryPoint.muteRecoveryOutcomeDispatcher().dispatch(key, outcome)
                    }
                    true
                }
                if (finished != true) Log.w(TAG, "静音广播已达到处理预算")
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Throwable) {
                Log.e(TAG, "静音广播处理失败: ${failure.javaClass.simpleName}")
            } finally {
                pendingResult.finish()
            }
        }
    }

    /** MUTE 必须重新校验开关、当前课程与实际进行时间窗口。 */
    private suspend fun muteIfStillValid(
        context: Context,
        key: TriggerKey,
        entryPoint: ReceiverEntryPoint,
        deadline: Long,
    ) {
        val candidate = entryPoint.courseRepository().getCourseById(key.courseId) ?: return
        entryPoint.activeTimetableActionGate().executeIfActive(
            profileId = key.profileId,
            semesterId = candidate.semesterId,
        ) { activeContext ->
            val semester = activeContext.semester ?: return@executeIfActive Unit
            val settingsFlow = entryPoint.settingsRepository().settings
            val settings = settingsFlow.first()
            if (!settings.enableAutoMute) return@executeIfActive Unit
            val zoneId = ZoneId.systemDefault()
            val occurrence = entryPoint.actualTriggerOccurrenceResolver().find(key, semester.id, zoneId, settings)
                ?: return@executeIfActive Unit
            val now = Instant.now()
            val recoveryAt = occurrence.endAt ?: return@executeIfActive Unit
            if (!TriggerOccurrencePolicy.isInCourseWindow(occurrence, now)) return@executeIfActive Unit
            entryPoint.silenceHelper().muteForSession(
                context = context,
                unmuteKey = key.copy(kind = TriggerKind.UNMUTE),
                recoveryAt = recoveryAt,
                deadline = deadline,
                canApplyMute = { settingsFlow.first().enableAutoMute },
            )
            Unit
        }
    }
}
