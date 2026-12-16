package com.dawncourse.feature.timetable.notification

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import com.dawncourse.core.domain.model.TriggerKey
import com.dawncourse.core.domain.model.TriggerPrecision
import com.dawncourse.core.domain.repository.CourseRepository
import com.dawncourse.core.domain.repository.ActiveTimetableActionGate
import com.dawncourse.core.domain.repository.SettingsRepository
import com.dawncourse.core.domain.repository.OperationalDataGate
import com.dawncourse.core.domain.repository.OperationalDataReadiness
import com.dawncourse.core.domain.model.TriggerUriCodec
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

/** 对新 TriggerKey URI 进行二次领域校验的课程提醒广播。 */
class ReminderReceiver : BroadcastReceiver() {
    companion object {
        /** 新提醒 PendingIntent 的唯一 action。 */
        const val ACTION_REMINDER = "com.dawncourse.action.REMINDER"
        /** 兼容升级前留存的补投广播；新 Worker 直接传入持久精度。 */
        const val EXTRA_TRIGGER_PRECISION = "com.dawncourse.extra.TRIGGER_PRECISION"
        private const val TAG = "ReminderReceiver"
        /** 单调截止时间，从进入 onReceive 开始，同时计入调度延迟与数据库工作。 */
        private const val RECEIVER_CUTOFF_MS = 8_500L
        private const val DIRECT_DELIVERY_CUTOFF_MS = 6_000L
        private const val DIRECT_DATABASE_WAIT_MS = 5_000L

    }

    /** Receiver 在应用单例组件中需要的领域依赖。 */
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface ReceiverEntryPoint {
        /** 在解析数据库 Repository 前检查启动状态。 */
        fun operationalDataGate(): OperationalDataGate
        /** 启动窗口内没等到数据库就绪时，改由持久任务补投的调度器。 */
        fun triggerReadinessRetryScheduler(): TriggerReadinessRetryScheduler
        /** 读取本 occurrence 下发时记录的实际精度，用于决定迟到宽限。 */
        fun scheduledTriggerRegistry(): ScheduledTriggerRegistry
        /** 课程仓库。 */
        fun courseRepository(): CourseRepository
        /** 与 Profile 切换共用的最终动作线性化门。 */
        fun activeTimetableActionGate(): ActiveTimetableActionGate
        /** 重新解析当前课表中的真实课次。 */
        fun actualTriggerOccurrenceResolver(): ActualTriggerOccurrenceResolver
        /** 设置仓库。 */
        fun settingsRepository(): SettingsRepository
    }

    /** 旧版无 URI 广播会在启动异步工作前直接拒绝。 */
    override fun onReceive(context: Context, intent: Intent) {
        val startedAt = SystemClock.elapsedRealtime()
        val key = TriggerIntentPolicy.parse(intent.action, intent.dataString) ?: return
        if (key.profileId == TriggerKey.LEGACY_PROFILE_ID) return
        val precisionHint = intent.getStringExtra(EXTRA_TRIGGER_PRECISION)?.let { name ->
            TriggerPrecision.entries.firstOrNull { it.name == name }
        }
        val appContext = context.applicationContext
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            ReceiverTaskRunner.run(
                task = {
                    val entryPoint = entryPoint(appContext)
                    val precision = precisionHint ?: try {
                        entryPoint.scheduledTriggerRegistry().read().records
                            .firstOrNull { it.key == key }?.precision
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (failure: Exception) {
                        Log.w(TAG, "课程提醒精度读取失败: ${failure.javaClass.simpleName}")
                        null
                    }
                    val delivered = try {
                        withTimeoutOrNull(remainingBudget(startedAt, DIRECT_DELIVERY_CUTOFF_MS)) {
                            CourseReminderDelivery.deliverIfStillValid(appContext, key, precision, DIRECT_DATABASE_WAIT_MS)
                        } == true
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (failure: Exception) {
                        Log.w(TAG, "课程提醒即时投递失败: ${failure.javaClass.simpleName}")
                        false
                    }
                    if (!delivered) {
                        val handedOff = withTimeoutOrNull(remainingBudget(startedAt, RECEIVER_CUTOFF_MS)) {
                            entryPoint.triggerReadinessRetryScheduler().enqueue(key, precision)
                        }
                        if (handedOff != true) Log.w(TAG, "课程提醒补投入队未确认")
                    }
                },
                onFailureType = { Log.w(TAG, "课程提醒处理失败: $it") },
                finish = pendingResult::finish,
            )
        }
    }

    private fun remainingBudget(startedAt: Long, cutoff: Long): Long =
        (cutoff - (SystemClock.elapsedRealtime() - startedAt)).coerceAtLeast(0L)
}

/** 即时广播与补投 Worker 共用的提醒交付入口。 */
internal object CourseReminderDelivery {
    /** 非精确闹钟可能在 Doze 批处理后晚到，使用已有的上课后宽限。 */
    private const val INEXACT_REMINDER_LATENESS_GRACE_MINUTES = 15

    /**
     * 触发时重新校验开关、当前学期、课程与 occurrence 日期。
     *
     * 返回 true 表示投递已确认，或本次通知应终止。未就绪及提交失败由持久 Worker 接管。
     * 精度来自下发或持久输入，启动对账可能已从注册表移除本次触发。
     */
    internal suspend fun deliverIfStillValid(
        context: Context,
        key: TriggerKey,
        precision: TriggerPrecision?,
        databaseWaitMillis: Long,
    ): Boolean {
        if (key.profileId == TriggerKey.LEGACY_PROFILE_ID) return true
        // 即使长期无法开库，也无需无限保留早已错过的提醒。真实窗口仍由课次校验。
        if (Instant.now().atZone(ZoneId.systemDefault()).toLocalDate() > key.occurrenceDate.plusDays(2)) return true
        val entryPoint = entryPoint(context)
        if (entryPoint.operationalDataGate().awaitReadiness(databaseWaitMillis) !=
            OperationalDataReadiness.READY
        ) return false
        val candidate = entryPoint.courseRepository().getCourseById(key.courseId) ?: return true
        return entryPoint.activeTimetableActionGate().executeIfActive(
            profileId = key.profileId,
            semesterId = candidate.semesterId,
        ) { activeContext ->
            val semester = activeContext.semester ?: return@executeIfActive true
            val settings = entryPoint.settingsRepository().settings.first()
            if (!settings.enableClassReminder) return@executeIfActive true
            val zoneId = ZoneId.systemDefault()
            val occurrence = entryPoint.actualTriggerOccurrenceResolver().find(key, semester.id, zoneId, settings)
                ?: return@executeIfActive true
            val now = Instant.now()
            if (ZoneId.systemDefault() != zoneId ||
                entryPoint.operationalDataGate().readiness() != OperationalDataReadiness.READY
            ) return@executeIfActive false
            val latenessGraceMinutes = if (precision == TriggerPrecision.INEXACT) {
                INEXACT_REMINDER_LATENESS_GRACE_MINUTES
            } else {
                0
            }
            if (!TriggerOccurrencePolicy.isInReminderWindow(
                    occurrence, now, settings.reminderMinutes, latenessGraceMinutes,
                )
            ) return@executeIfActive true
            val dedupeKey = if (key.occurrenceVariant == null) {
                "${key.profileId}_${key.courseId}_${key.occurrenceDate}_${key.kind.name}"
            } else TriggerUriCodec.encode(key)
            val preferences = context.getSharedPreferences("dc_reminder_dedupe", Context.MODE_PRIVATE)
            settleReminderDelivery(
                justSubmitted = now.toEpochMilli() - preferences.getLong(dedupeKey, 0L) in 0 until 120_000L,
                submit = {
                    NotificationHelper.showCourseReminder(
                        context = context,
                        courseName = occurrence.course.name,
                        location = occurrence.location,
                        occurrenceTag = TriggerUriCodec.encode(key),
                    )
                },
                confirm = { preferences.edit().putLong(dedupeKey, now.toEpochMilli()).apply() },
            )
        } ?: true
    }

}

private fun entryPoint(context: Context) =
    EntryPointAccessors.fromApplication(context, ReminderReceiver.ReceiverEntryPoint::class.java)

/** 只确认平台已接收的提交；权限关闭是终态，系统提交异常交给持久任务重试。 */
internal fun settleReminderDelivery(
    justSubmitted: Boolean,
    submit: () -> TestReminderResult,
    confirm: () -> Unit,
): Boolean {
    if (justSubmitted) return true
    return when (submit()) {
        TestReminderResult.SUBMITTED -> {
            confirm()
            true
        }
        TestReminderResult.PERMISSION_DENIED, TestReminderResult.CHANNEL_DISABLED -> true
        TestReminderResult.FAILED -> false
    }
}
