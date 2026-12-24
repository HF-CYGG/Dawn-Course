package com.dawncourse.feature.timetable.notification

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.dawncourse.core.domain.model.TriggerKey
import com.dawncourse.core.domain.model.TriggerKind
import com.dawncourse.core.domain.model.TriggerUriCodec
import java.time.Instant
import java.util.UUID

internal const val MUTE_RECOVERY_BUDGET_MS = 3_000L

internal fun decodeMuteGeneration(raw: String): UUID? =
    runCatching { UUID.fromString(raw) }.getOrNull()?.takeIf { it.toString() == raw }

/** 专用退场 Alarm 的身份包含会话代际，不受七天计划的共享 PendingIntent 对账影响。 */
internal data class MuteRecoveryAlarmIdentity(val key: TriggerKey, val generation: UUID) {
    fun encode(): String = TriggerUriCodec.encode(key) + GENERATION_QUERY + generation

    companion object {
        private const val GENERATION_QUERY = "?generation="

        fun decode(action: String?, raw: String?): MuteRecoveryAlarmIdentity? {
            if (action != SilenceReceiver.ACTION_UNMUTE || raw == null) return null
            val uri = raw.substringBefore(GENERATION_QUERY)
            val key = TriggerUriCodec.decode(uri)?.takeIf {
                it.kind == TriggerKind.UNMUTE && TriggerUriCodec.encode(it) == uri
            } ?: return null
            val generation = decodeMuteGeneration(raw.substringAfter(GENERATION_QUERY, "")) ?: return null
            return MuteRecoveryAlarmIdentity(key, generation)
        }
    }
}

internal object MuteRecoveryAlarm {
    fun arm(context: Context, identity: MuteRecoveryAlarmIdentity, runAt: Instant): Boolean {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return false
        val intent = Intent(context, SilenceReceiver::class.java).apply {
            action = SilenceReceiver.ACTION_UNMUTE
            data = Uri.parse(identity.encode())
        }
        val pending = PendingIntent.getBroadcast(
            context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT,
        ) ?: return false
        // 非精确退场入口不依赖可被撤销的精确闹钟权限。共享精确 UNMUTE 仍可能更早送达。
        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, runAt.toEpochMilli(), pending)
        return true
    }
}
