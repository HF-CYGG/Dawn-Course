package com.dawncourse.feature.alarm

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** 触发、贪睡和关闭使用本模块显式且不可变的 PendingIntent。 */
class SmartAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val ref = intent.alarmRef() ?: return
        val app = context.applicationContext
        withAlarmWork(app) {
            val runtime = AlarmRuntime.get(app)
            val now = Instant.now()
            when (intent.action) {
                ALARM_TRIGGER -> {
                    if (runtime.mayDeliver(ref, now)) {
                        try {
                            app.startForegroundService(
                                Intent(app, AlarmRingingService::class.java).setAction(ALARM_TRIGGER).setData(alarmUri(ref)),
                            )
                        } catch (failure: RuntimeException) {
                            AlarmRuntime.logFailure("startForegroundService", failure)
                            if (runtime.failDelivery(ref, Instant.now())) showAlarmDeliveryFailure(app, ref)
                        }
                    } else if (!readAlarmPermissions(app).canArm && runtime.failDelivery(ref, now)) {
                        showAlarmDeliveryFailure(app, ref)
                    }
                }
                ALARM_DISMISS, ALARM_SNOOZE -> runtime.stop(ref, intent.action == ALARM_SNOOZE, now)
            }
        }
    }
}

/** 系统开机广播在凭据存储可读后处理。权限返回和更新后只恢复未来计划。 */
class SmartAlarmRecoveryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            action != AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
        ) return
        val app = context.applicationContext
        withAlarmWork(app) {
            AlarmRuntime.get(app).restore(action == Intent.ACTION_BOOT_COMPLETED, Instant.now())
        }
    }
}

private fun BroadcastReceiver.withAlarmWork(context: Context, operation: () -> Unit) {
    if (!readAlarmPermissions(context).unlocked) return
    val pending = goAsync()
    CoroutineScope(Dispatchers.IO).launch {
        try {
            operation()
        } catch (failure: Exception) {
            AlarmRuntime.logFailure("receiver", failure)
        } finally {
            pending.finish()
        }
    }
}
