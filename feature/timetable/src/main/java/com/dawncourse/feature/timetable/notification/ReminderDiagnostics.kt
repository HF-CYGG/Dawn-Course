package com.dawncourse.feature.timetable.notification

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import com.dawncourse.core.domain.model.ScheduledTrigger
import com.dawncourse.core.domain.model.TriggerKind
import com.dawncourse.core.domain.repository.OperationalDataGate
import com.dawncourse.core.domain.repository.OperationalDataReadiness
import com.dawncourse.core.domain.repository.TimetableProfileRepository
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import javax.inject.Inject

/** 设置页根据实际权限与已登记的提醒显示运行状态。 */
data class ReminderDiagnosticsSnapshot(
    val notificationsAllowed: Boolean,
    val reminderChannelAllowed: Boolean,
    val exactAlarmsAllowed: Boolean,
    val interruptionPolicyAllowed: Boolean,
    val dataReadiness: OperationalDataReadiness,
    val nextScheduledReminder: ScheduledTrigger?,
    val followedNotification: FollowedNotificationDiagnostics,
)

/** 测试通知反映系统提交结果，独立于课表提醒与静音注册表。 */
enum class TestReminderResult { SUBMITTED, PERMISSION_DENIED, CHANNEL_DISABLED, FAILED }

/** 宿主按需读取诊断、发送测试通知及发起完整对账。 */
class ReminderDiagnostics @Inject constructor(
    @ApplicationContext private val context: Context,
    private val gate: OperationalDataGate,
    private val profiles: Lazy<TimetableProfileRepository>,
    private val registry: ScheduledTriggerRegistry,
    private val followed: FollowedCourseNotification,
) {
    suspend fun read(): ReminderDiagnosticsSnapshot {
        val readiness = gate.readiness()
        val profileId = if (readiness == OperationalDataReadiness.READY) {
            profiles.get().getActiveContext()?.profile?.id
        } else {
            null
        }
        val now = Instant.now()
        val next = profileId?.let { id ->
            registry.read().records.asSequence()
                .filter { it.key.profileId == id && it.key.kind == TriggerKind.REMINDER && it.triggerAt >= now }
                .minByOrNull { it.triggerAt }
                .takeIf { profiles.get().getActiveContext()?.profile?.id == id }
        }
        return ReminderDiagnosticsSnapshot(
            notificationsAllowed = NotificationHelper.canPostNotifications(context),
            reminderChannelAllowed = NotificationHelper.isReminderChannelAllowed(context),
            exactAlarmsAllowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true,
            interruptionPolicyAllowed = context.getSystemService(NotificationManager::class.java)
                ?.isNotificationPolicyAccessGranted == true,
            dataReadiness = readiness,
            nextScheduledReminder = next,
            followedNotification = followed.diagnostics(),
        )
    }

    fun sendTestNotification(): TestReminderResult = NotificationHelper.sendTestReminder(context)

    suspend fun startFollowedTest(mode: FollowedTestMode = FollowedTestMode.AUTOMATIC): FollowedTestResult =
        followed.startTest(mode)

    suspend fun endFollowedTest(token: String): Boolean = followed.endTest(token)

    /** 返回是否已确认重排工作持久入队，实际新触发器可由下一次读取检查。 */
    suspend fun reconcile(): Boolean = ReminderScheduler.triggerImmediateWorkAndAwait(context, forceReplay = true)
}
