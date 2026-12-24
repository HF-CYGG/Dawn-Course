package com.dawncourse.feature.alarm

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.UserManager
import java.time.LocalDate

internal const val ALARM_TRIGGER = "com.dawncourse.feature.alarm.TRIGGER"
internal const val ALARM_DISMISS = "com.dawncourse.feature.alarm.DISMISS"
internal const val ALARM_SNOOZE = "com.dawncourse.feature.alarm.SNOOZE"
internal const val ALARM_SHOW = "com.dawncourse.feature.alarm.SHOW"
internal const val CHANNEL_ID = "dawn_course_smart_alarm"

internal data class AlarmPermissions(
    val unlocked: Boolean,
    val exact: Boolean,
    val notifications: Boolean,
    val fullScreen: Boolean,
) {
    val canArm: Boolean get() = unlocked && exact && notifications
}

internal fun readAlarmPermissions(context: Context): AlarmPermissions {
    val alarms = context.getSystemService(AlarmManager::class.java)
    val notifications = context.getSystemService(NotificationManager::class.java)
    val runtimeGranted = Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    val channel = notifications.getNotificationChannel(CHANNEL_ID)
    return AlarmPermissions(
        unlocked = context.getSystemService(UserManager::class.java).isUserUnlocked,
        exact = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms(),
        notifications = runtimeGranted && notifications.areNotificationsEnabled() &&
            channel?.importance != NotificationManager.IMPORTANCE_NONE,
        fullScreen = if (Build.VERSION.SDK_INT < 29) {
            true
        } else if (Build.VERSION.SDK_INT >= 34) {
            notifications.canUseFullScreenIntent()
        } else {
            context.checkSelfPermission(Manifest.permission.USE_FULL_SCREEN_INTENT) == PackageManager.PERMISSION_GRANTED
        },
    )
}

internal fun ensureAlarmChannel(context: Context) {
    val manager = context.getSystemService(NotificationManager::class.java)
    manager.createNotificationChannel(
        NotificationChannel(CHANNEL_ID, context.getString(R.string.smart_alarm_channel), NotificationManager.IMPORTANCE_HIGH)
            .apply {
                // 声音由可停止的前台 Service 独占播放。
                setSound(null, null)
                enableVibration(false)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
            },
    )
}

/** 交付失败仅提供普通可见提醒，保持全屏和播放留给成功认领的响铃会话。 */
@android.annotation.SuppressLint("MissingPermission")
internal fun showAlarmDeliveryFailure(context: Context, ref: AlarmRef) {
    if (!readAlarmPermissions(context).notifications) return
    ensureAlarmChannel(context)
    val show = PendingIntent.getActivity(context, 0, alarmShowIntent(context, ref), PendingIntent.FLAG_IMMUTABLE)
    val message = Notification.Builder(context, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_smart_alarm)
        .setContentTitle(context.getString(R.string.smart_alarm_title))
        .setContentText(context.getString(R.string.smart_alarm_delivery_failed))
        .setContentIntent(show)
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .setAutoCancel(true)
        .build()
    context.getSystemService(NotificationManager::class.java).notify("dawn-smart-alarm-failed", 0x44410000, message)
}

/** URI 参与 PendingIntent 身份比较，避免仅从系统不会比较的 extras 恢复身份。 */
internal fun alarmUri(ref: AlarmRef): Uri = Uri.Builder()
    .scheme("dawn-smart-alarm")
    .authority("clock")
    .appendPath(ref.profileUuid)
    .appendPath(ref.ruleId)
    .appendPath(ref.date.toString())
    .appendPath(ref.generation)
    .appendPath(ref.token)
    .build()

internal fun Intent.alarmRef(): AlarmRef? {
    val uri = data ?: return null
    val parts = uri.pathSegments
    if (uri.scheme != "dawn-smart-alarm" || uri.authority != "clock" ||
        parts.size != 5 || parts.any(String::isBlank) || parts[1] != DEFAULT_ALARM_RULE_ID
    ) return null
    val date = runCatching { LocalDate.parse(parts[2]) }.getOrNull() ?: return null
    return AlarmRef(parts[0], parts[1], date, parts[3], parts[4])
}

internal fun alarmActionIntent(context: Context, ref: AlarmRef, action: String): Intent =
    Intent(context, SmartAlarmReceiver::class.java).setAction(action).setData(alarmUri(ref))

internal fun alarmShowIntent(context: Context, ref: AlarmRef): Intent =
    Intent(context, AlarmRingingActivity::class.java).setAction(ALARM_SHOW).setData(alarmUri(ref))

/** 只操作本模块带命名空间的精确 AlarmClock PendingIntent。 */
internal class AlarmClockGateway(private val context: Context) {
    private val manager = context.getSystemService(AlarmManager::class.java)

    fun schedule(ref: AlarmRef, at: java.time.Instant) {
        if (!readAlarmPermissions(context).canArm) return
        val show = PendingIntent.getActivity(context, 0, alarmShowIntent(context, ref), PendingIntent.FLAG_IMMUTABLE)
        val operation = PendingIntent.getBroadcast(
            context, 0, alarmActionIntent(context, ref, ALARM_TRIGGER), PendingIntent.FLAG_IMMUTABLE,
        )
        manager.setAlarmClock(AlarmManager.AlarmClockInfo(at.toEpochMilli(), show), operation)
    }

    fun cancel(ref: AlarmRef) {
        val operation = PendingIntent.getBroadcast(
            context, 0, alarmActionIntent(context, ref, ALARM_TRIGGER),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE,
        ) ?: return
        manager.cancel(operation)
        operation.cancel()
    }
}
