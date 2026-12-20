package com.dawncourse.feature.timetable.notification

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.dawncourse.feature.timetable.R

/**
 * 通知帮助类
 *
 * 负责创建通知渠道和显示通知。
 */
object NotificationHelper {
    const val CHANNEL_ID = "course_reminder_channel"
    const val COURSE_STATUS_CHANNEL_ID = "course_status_channel_v1"
    const val COURSE_STATUS_NOTIFICATION_ID = 999
    const val NOTIFICATION_ID_BASE = 2000
    private const val LEGACY_PERSISTENT_NOTIFICATION_ID = 1999
    private const val NOTIFICATION_ID_RANGE: Long =
        Int.MAX_VALUE.toLong() - NOTIFICATION_ID_BASE.toLong() + 1L

    /**
     * 判断当前是否“允许向用户展示通知”
     *
     * 需要同时满足两类条件：
     * 1) Android 13+：必须拥有 POST_NOTIFICATIONS 运行时权限
     * 2) 系统层面：应用通知总开关需开启（用户可能在系统设置里关闭了本应用通知）
     *
     * 设计目标：
     * - 不因为权限缺失/系统开关关闭而崩溃
     * - 业务侧统一通过该方法做“安全降级”（无法通知则静默返回）
     */
    fun canPostNotifications(context: Context): Boolean {
        // 1) 系统层面通知总开关检查（适用于所有版本）
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            return false
        }

        // 2) Android 13+ 运行时通知权限检查
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    /**
     * 创建通知渠道 (Android 8.0+)
     */
    fun createNotificationChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val name = context.getString(R.string.course_reminder_channel_name)
            val descriptionText = context.getString(R.string.course_reminder_channel_description)
            val importance = NotificationManager.IMPORTANCE_HIGH
            val channel = NotificationChannel(CHANNEL_ID, name, importance).apply {
                description = descriptionText
            }
            try {
                val notificationManager: NotificationManager =
                    context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                notificationManager.createNotificationChannel(channel)
            } catch (_: Throwable) {
                // 创建渠道属于“尽力而为”，失败不应影响主流程
            }
        }
    }

    /** 通道尚未创建时使用将要创建的默认通道语义。 */
    internal fun isReminderChannelAllowed(context: Context): Boolean =
        context.getSystemService(NotificationManager::class.java)
            ?.getNotificationChannel(CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE

    /** 用户手动验证提醒通道时使用独立的通知标识，避免覆盖任何真实课次。 */
    internal fun sendTestReminder(context: Context): TestReminderResult {
        if (!canPostNotifications(context)) return TestReminderResult.PERMISSION_DENIED
        createNotificationChannel(context)
        if (!isReminderChannelAllowed(context)) return TestReminderResult.CHANNEL_DISABLED
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("课程提醒测试")
            .setContentText("这是一条手动发送的测试通知")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        return try {
            NotificationManagerCompat.from(context).notify("reminder-diagnostics", 1, notification)
            TestReminderResult.SUBMITTED
        } catch (_: SecurityException) {
            TestReminderResult.PERMISSION_DENIED
        } catch (_: RuntimeException) {
            TestReminderResult.FAILED
        }
    }

    /**
     * 创建低打扰的课程状态通知渠道。
     */
    fun createCourseStatusChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            COURSE_STATUS_CHANNEL_ID,
            context.getString(R.string.course_status_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = context.getString(R.string.course_status_channel_description)
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        }
        runCatching {
            val notificationManager =
                context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.createNotificationChannel(channel)
        }
    }

    /**
     * 显示或覆盖唯一的课程状态通知。
     */
    fun showCourseStatus(context: Context, title: String, content: String): Boolean {
        if (!canPostNotifications(context)) return false
        createCourseStatusChannel(context)
        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }
        val contentIntent = launchIntent?.let { intent ->
            PendingIntent.getActivity(
                context,
                COURSE_STATUS_NOTIFICATION_ID,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
        val notification = NotificationCompat.Builder(context, COURSE_STATUS_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(content)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentIntent(contentIntent)
            .build()
        return try {
            NotificationManagerCompat.from(context).notify(COURSE_STATUS_NOTIFICATION_ID, notification)
            true
        } catch (_: SecurityException) {
            // 通知权限可能在 canPostNotifications 检查后、提交前被撤销。
            false
        } catch (_: RuntimeException) {
            false
        }
    }

    /**
     * 取消当前状态通知及旧前台服务的通知，两个 ID 都提交成功后才确认完成。
     */
    fun cancelCourseStatus(context: Context): Boolean {
        val manager = try {
            NotificationManagerCompat.from(context)
        } catch (_: RuntimeException) {
            return false
        }
        return cancelCourseStatusIds(manager::cancel)
    }

    /** 一个 ID 的异常不跳过另一个 ID，未确认的取消可以整体幂等重试。 */
    internal fun cancelCourseStatusIds(cancel: (Int) -> Unit): Boolean {
        var allCancelled = true
        for (id in listOf(COURSE_STATUS_NOTIFICATION_ID, LEGACY_PERSISTENT_NOTIFICATION_ID)) {
            try {
                cancel(id)
            } catch (_: RuntimeException) {
                allCancelled = false
            }
        }
        return allCancelled
    }

    /**
     * 显示上课提醒通知
     *
     * @param occurrenceTag 带 Profile 和真实课次身份的稳定系统通知 tag。
     */
    fun showCourseReminder(
        context: Context,
        courseName: String,
        location: String,
        occurrenceTag: String
    ): TestReminderResult {
        if (!canPostNotifications(context)) return TestReminderResult.PERMISSION_DENIED
        createNotificationChannel(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = context.getSystemService(NotificationManager::class.java)
                ?.getNotificationChannel(CHANNEL_ID) ?: return TestReminderResult.FAILED
            if (channel.importance == NotificationManager.IMPORTANCE_NONE) return TestReminderResult.CHANNEL_DISABLED
        }

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info) // TODO: 使用应用图标
            .setContentTitle(context.getString(R.string.course_reminder_title, courseName))
            .setContentText(context.getString(R.string.course_reminder_content, location))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)

        return try {
            val notificationId = generateStableNotificationId(occurrenceTag.hashCode().toLong())
            NotificationManagerCompat.from(context).notify(occurrenceTag, notificationId, builder.build())
            TestReminderResult.SUBMITTED
        } catch (_: SecurityException) {
            if (canPostNotifications(context)) TestReminderResult.FAILED else TestReminderResult.PERMISSION_DENIED
        } catch (_: RuntimeException) {
            TestReminderResult.FAILED
        }
    }

    /**
     * 生成稳定且非负的通知 ID
     *
     * @param seed 用于生成 ID 的种子（通常使用毫秒时间戳）
     */
    internal fun generateStableNotificationId(seed: Long): Int {
        // floorMod 同时覆盖 Long.MIN_VALUE，保证偏移量始终处于非负区间。
        val offset = Math.floorMod(seed, NOTIFICATION_ID_RANGE)
        return (NOTIFICATION_ID_BASE.toLong() + offset).toInt()
    }
}
