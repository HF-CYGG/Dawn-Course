package com.dawncourse.feature.timetable.notification

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.util.Log
import com.dawncourse.core.domain.model.TriggerKey
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** Android 铃声 Adapter；恢复责任与并发策略由 [MuteSessionCoordinator] 统一处理。 */
@Singleton
class SilenceHelper @Inject constructor(
    private val coordinator: MuteSessionCoordinator,
    private val scheduler: MuteRecoveryWorkScheduler,
) {
    internal suspend fun muteForSession(
        context: Context,
        unmuteKey: TriggerKey,
        recoveryAt: Instant,
        deadline: Long,
        canApplyMute: suspend () -> Boolean,
    ): Boolean = muteWithRecovery(context, unmuteKey, recoveryAt, deadline, handoffOnly = false, canApplyMute = canApplyMute)

    private suspend fun muteWithRecovery(
        context: Context,
        key: TriggerKey,
        end: Instant,
        deadline: Long,
        handoffOnly: Boolean,
        canApplyMute: suspend () -> Boolean,
    ): Boolean = coordinator.mute(
        unmuteKey = key,
        ringer = AndroidRingerController(context.applicationContext),
        recoveryAt = end,
        now = Instant::now,
        withinBudget = { SystemClock.elapsedRealtime() < deadline },
        handoffOnly = handoffOnly,
        armAlarm = { record ->
            val identity = MuteRecoveryAlarmIdentity(key, requireNotNull(record.generation))
            runCatching { MuteRecoveryAlarm.arm(context, identity, end) }.getOrDefault(false)
        },
        enqueueWork = { record ->
            try {
                scheduler.enqueueFor(record.recoveryWorkPlan(end))
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                false
            }
        },
        canApplyMute = canApplyMute,
    )

    internal fun unmuteOwnedSession(
        context: Context,
        unmuteKey: TriggerKey,
        generation: UUID?,
        sharedAlarm: Boolean = false,
    ): MuteRecoveryOutcome = coordinator.unmuteWhenDue(
        unmuteKey, Instant.now(), AndroidRingerController(context.applicationContext), generation, sharedAlarm,
    )

    /** 确认接手课次的独立入口后，再收敛已经离开实际课表窗口的旧责任。 */
    internal suspend fun reconcileRunningCourses(
        context: Context,
        running: Map<TriggerKey, Instant>,
        allowHandoff: Boolean,
    ): MuteScheduleChanges {
        if (allowHandoff && running.isNotEmpty()) {
            val deadline = SystemClock.elapsedRealtime() + MUTE_RECOVERY_BUDGET_MS
            withTimeoutOrNull(MUTE_RECOVERY_BUDGET_MS) {
                running.forEach { (key, end) ->
                    // 对账只承接既有责任，handoffOnly 禁止新写系统状态。
                    muteWithRecovery(context, key, end, deadline, handoffOnly = true) { true }
                }
            }
        }
        val changes = coordinator.reconcileRunningCourses(running, AndroidRingerController(context), Instant.now())
        changes.reschedule.forEach { work ->
            work.generation?.let { generation ->
                try {
                    MuteRecoveryAlarm.arm(context, MuteRecoveryAlarmIdentity(work.key, generation), work.runAt)
                } catch (_: Exception) {
                    Log.w(TAG, "静音恢复闹钟改期未确认")
                }
            }
        }
        return changes
    }

    private companion object {
        const val TAG = "SilenceHelper"
    }

    private class AndroidRingerController(context: Context) : RingerController {
        private val notificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        private val appOwnedDndController = AppOwnedDndController(
            AndroidAppDndPlatform(notificationManager, context.applicationInfo.targetSdkVersion),
        )

        override val hasPolicyAccess: Boolean
            get() = notificationManager.isNotificationPolicyAccessGranted

        override val state: RingerState
            get() = when (audioManager.ringerMode) {
                AudioManager.RINGER_MODE_NORMAL -> RingerState.NORMAL
                AudioManager.RINGER_MODE_VIBRATE -> RingerState.VIBRATE
                else -> RingerState.SILENT
            }

        override val supportsAppOwnedDnd: Boolean
            get() = appOwnedDndController.isSupported

        override val hasActiveDnd: Boolean
            get() = when (notificationManager.currentInterruptionFilter) {
                NotificationManager.INTERRUPTION_FILTER_ALL -> false
                NotificationManager.INTERRUPTION_FILTER_UNKNOWN -> error("无法读取当前勿扰状态")
                else -> true
            }

        override fun activateAppOwnedDnd(): Boolean = appOwnedDndController.activate()

        override fun deactivateAppOwnedDnd(): Boolean = appOwnedDndController.deactivate()

        override fun setVibrate() {
            audioManager.ringerMode = AudioManager.RINGER_MODE_VIBRATE
        }

        override fun setNormal() {
            audioManager.ringerMode = AudioManager.RINGER_MODE_NORMAL
        }
    }
}
