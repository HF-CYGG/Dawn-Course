package com.dawncourse.feature.timetable.notification

import android.content.Context
import android.content.SharedPreferences
import com.dawncourse.core.domain.model.TriggerKey
import com.dawncourse.core.domain.model.TriggerKind
import com.dawncourse.core.domain.model.TriggerUriCodec
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn

/** SharedPreferences 中的 v4 会话代际，兼容 v2 和 v3。 */
object MuteSessionRecordCodec {
    private const val KEY_PREFIX = "session:"
    private const val VALUE_VERSION_V2 = "v2"
    private const val VALUE_VERSION_V3 = "v3"
    private const val VALUE_VERSION_V4 = "v4"
    private const val SEPARATOR = '|'

    /** 生成包含完整 UNMUTE URI 的偏好键。 */
    fun preferenceKey(key: TriggerKey): String = KEY_PREFIX + TriggerUriCodec.encode(key)

    /** 编码显式状态、恢复边界与系统状态租约。 */
    fun encodeValue(record: MuteSessionRecord): String = listOf(
        if (record.generation == null) VALUE_VERSION_V3 else VALUE_VERSION_V4,
        record.status.name,
        record.recoveryAttempt.toString(),
        record.recoveryAt?.toEpochMilli()?.toString().orEmpty(),
        record.ownership.mode.name,
        record.ownership.originalRingerState.name,
        record.ownership.ownedRingerState?.name.orEmpty(),
        record.ownership.appDndActivationOwned.toString(),
    ).let { fields ->
        if (record.generation == null) fields else fields + listOf(
            record.generation.toString(), record.leaseId?.toString().orEmpty(),
        )
    }.joinToString(SEPARATOR.toString())

    /** 严格解码 v3，并将 v2 映射为只恢复震动的兼容责任。 */
    fun decode(entryName: String, rawValue: Any?): MuteSessionRecord? {
        if (!entryName.startsWith(KEY_PREFIX)) return null
        val key = TriggerUriCodec.decode(entryName.removePrefix(KEY_PREFIX))
            ?.takeIf { value -> value.kind == TriggerKind.UNMUTE }
            ?: return null
        val parts = (rawValue as? String)?.split(SEPARATOR)
            ?: return quarantined(key)
        return when (parts.firstOrNull()) {
            VALUE_VERSION_V2 -> decodeV2(key, parts)
            VALUE_VERSION_V3 -> decodeOwned(key, parts, versioned = false)
            VALUE_VERSION_V4 -> decodeOwned(key, parts, versioned = true)
            else -> quarantined(key)
        }
    }

    private fun decodeV2(key: TriggerKey, parts: List<String>): MuteSessionRecord {
        if (parts.size !in 3..4) return quarantined(key)
        return decodeCommon(key, parts, MuteSystemOwnership.legacyV2())
    }

    private fun decodeOwned(key: TriggerKey, parts: List<String>, versioned: Boolean): MuteSessionRecord {
        val expectedFields = if (versioned) 10 else 8
        if (parts.size != expectedFields) return quarantined(key)
        val mode = enumValueOrNull<MuteApplicationMode>(parts[4]) ?: return quarantined(key)
        val original = enumValueOrNull<RingerState>(parts[5]) ?: return quarantined(key)
        val owned = if (parts[6].isBlank()) null else {
            enumValueOrNull<RingerState>(parts[6]) ?: return quarantined(key)
        }
        val dndOwned = parts[7].toBooleanStrictOrNull() ?: return quarantined(key)
        val ownership = MuteSystemOwnership(mode, original, owned, dndOwned)
        if (!isValidOwnership(ownership)) return quarantined(key)
        val generation = if (versioned) decodeMuteGeneration(parts[8]) ?: return quarantined(key) else null
        val leaseId = if (versioned && parts[9].isNotEmpty()) {
            decodeMuteGeneration(parts[9]) ?: return quarantined(key)
        } else null
        return decodeCommon(key, parts, ownership, generation, leaseId)
    }

    private fun decodeCommon(
        key: TriggerKey,
        parts: List<String>,
        ownership: MuteSystemOwnership,
        generation: UUID? = null,
        leaseId: UUID? = null,
    ): MuteSessionRecord {
        val status = MuteSessionStatus.entries.firstOrNull { value -> value.name == parts[1] }
            ?: return quarantined(key)
        val attempt = parts[2].toIntOrNull() ?: return quarantined(key)
        val recoveryAt = if (parts.size == 3 || parts[3].isBlank()) {
            null
        } else {
            parts[3].toLongOrNull()
                ?.let { epochMillis -> runCatching { Instant.ofEpochMilli(epochMillis) }.getOrNull() }
                ?: return quarantined(key)
        }
        val valid = when (status) {
            MuteSessionStatus.PREPARING -> attempt == 0 && generation != null && recoveryAt != null
            MuteSessionStatus.ACTIVE -> attempt == 0
            MuteSessionStatus.RECOVERY_PENDING ->
                attempt in 0 until MuteSessionCoordinator.MAX_RECOVERY_ATTEMPTS
            MuteSessionStatus.EXHAUSTED_USER_ACTION_REQUIRED ->
                attempt == MuteSessionCoordinator.MAX_RECOVERY_ATTEMPTS
        }
        val quarantinedOwnershipValid = ownership.mode != MuteApplicationMode.UNKNOWN_QUARANTINED ||
            status == MuteSessionStatus.EXHAUSTED_USER_ACTION_REQUIRED
        return if (valid && quarantinedOwnershipValid) {
            MuteSessionRecord(key, status, attempt, recoveryAt, ownership, generation, leaseId)
        } else {
            quarantined(key)
        }
    }

    private inline fun <reified T : Enum<T>> enumValueOrNull(raw: String): T? =
        enumValues<T>().firstOrNull { value -> value.name == raw }

    private fun isValidOwnership(value: MuteSystemOwnership): Boolean = when (value.mode) {
        MuteApplicationMode.APP_OWNED_DND ->
            value.appDndActivationOwned && (
                value.ownedRingerState == null ||
                    value.originalRingerState == RingerState.NORMAL &&
                    value.ownedRingerState == RingerState.VIBRATE
                )
        MuteApplicationMode.RINGER_VIBRATE_FALLBACK,
        MuteApplicationMode.LEGACY_V2_VIBRATE ->
            value.originalRingerState == RingerState.NORMAL &&
                value.ownedRingerState == RingerState.VIBRATE &&
                !value.appDndActivationOwned
        MuteApplicationMode.UNKNOWN_QUARANTINED ->
            value.ownedRingerState == null && !value.appDndActivationOwned
    }

    /** value 损坏时保留由偏好键证明的责任，并强制进入用户处理隔离态。 */
    private fun quarantined(key: TriggerKey): MuteSessionRecord = MuteSessionRecord(
        key = key,
        status = MuteSessionStatus.EXHAUSTED_USER_ACTION_REQUIRED,
        recoveryAttempt = MuteSessionCoordinator.MAX_RECOVERY_ATTEMPTS,
        ownership = MuteSystemOwnership.quarantined(),
    )

    /** 将旧 active_unmute_keys + recovery_attempt 转换为显式 v2 记录。 */
    fun fromLegacy(uri: String, recoveryAttempt: Int): MuteSessionRecord? {
        val key = TriggerUriCodec.decode(uri)
            ?.takeIf { value -> value.kind == TriggerKind.UNMUTE }
            ?: return null
        val attempt = recoveryAttempt.coerceIn(0, MuteSessionCoordinator.MAX_RECOVERY_ATTEMPTS)
        val status = when {
            attempt >= MuteSessionCoordinator.MAX_RECOVERY_ATTEMPTS ->
                MuteSessionStatus.EXHAUSTED_USER_ACTION_REQUIRED
            attempt > 0 -> MuteSessionStatus.RECOVERY_PENDING
            else -> MuteSessionStatus.ACTIVE
        }
        return MuteSessionRecord(key, status, attempt)
    }

    /** 判断是否属于版本化会话记录。 */
    fun isRecordEntry(entryName: String): Boolean = entryName.startsWith(KEY_PREFIX)
}

/** SharedPreferences 协议元数据只从无类型快照安全读取，损坏值不得导致启动崩溃。 */
object MuteSessionMigrationValueReader {
    fun isV3Complete(values: Map<String, *>): Boolean =
        values["mute_session_v3_migrated"] as? Boolean ?: false

    fun legacyUris(values: Map<String, *>): Set<String> =
        (values["active_unmute_keys"] as? Set<*>)
            ?.filterIsInstance<String>()
            ?.toSet()
            .orEmpty()
}

/** 记录应用实际承担恢复责任的 UNMUTE Key。 */
@Singleton
class AppMuteSessionStore @Inject constructor(
    @ApplicationContext private val context: Context
) : MuteSessionPersistence {
    /** 会话专用偏好文件。 */
    private val preferences by lazy {
        context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
    }

    /** 防止同一进程重复执行旧协议迁移。 */
    @Volatile
    private var migrationChecked = false

    /** 返回全部可解码的应用静音责任。 */
    @Synchronized
    override fun records(): Set<MuteSessionRecord> {
        ensureLegacyMigrated()
        return preferences.all.mapNotNullTo(mutableSetOf()) { (name, value) ->
            MuteSessionRecordCodec.decode(name, value)
        }
    }

    /** SharedPreferences listener 驱动的可观察责任快照，退出收集时正确注销。 */
    override fun observeRecords(): Flow<Set<MuteSessionRecord>> = callbackFlow {
        trySend(records())
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            trySend(records())
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        awaitClose {
            preferences.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }.distinctUntilChanged().flowOn(Dispatchers.IO)

    @Synchronized
    override fun save(record: MuteSessionRecord) {
        require(record.key.kind == TriggerKind.UNMUTE) { "静音会话必须使用 UNMUTE Key" }
        ensureLegacyMigrated()
        commitRecord(MuteSessionRecordCodec.preferenceKey(record.key), MuteSessionRecordCodec.encodeValue(record))
    }

    @Synchronized
    override fun remove(key: TriggerKey): Boolean {
        ensureLegacyMigrated()
        val name = MuteSessionRecordCodec.preferenceKey(key)
        if (!preferences.contains(name)) return false
        commitRecord(name, value = null)
        return true
    }

    private fun commitRecord(name: String, value: String?) {
        val previous = preferences.all[name]?.let { value ->
            value as? String ?: MuteSessionRecordCodec.decode(name, value)?.let(MuteSessionRecordCodec::encodeValue)
        }
        val editor = preferences.edit()
        if (value == null) editor.remove(name) else editor.putString(name, value)
        if (editor.commit()) return
        // commit 失败时 SharedPreferences 仍可能暴露新内存值。还原它，
        // 避免承接或自动恢复把未确认的状态当成持久责任。
        val rollback = preferences.edit()
        if (previous == null) rollback.remove(name) else rollback.putString(name, previous)
        rollback.commit()
        throw IOException("应用静音会话持久化失败")
    }

    /** 原子迁移旧集合与 v2 value；已有版本化记录优先，避免覆盖已处理状态。 */
    @Synchronized
    private fun ensureLegacyMigrated() {
        if (migrationChecked) return
        val currentValues = preferences.all
        if (MuteSessionMigrationValueReader.isV3Complete(currentValues)) {
            migrationChecked = true
            return
        }
        val legacyUris = MuteSessionMigrationValueReader.legacyUris(currentValues)
        val recordsByKey = currentValues.mapNotNull { (name, value) ->
            MuteSessionRecordCodec.decode(name, value)
        }.associateByTo(linkedMapOf()) { record -> MuteSessionRecordCodec.preferenceKey(record.key) }
        legacyUris.forEach { uri ->
            val attempt = runCatching {
                preferences.getInt(LEGACY_RECOVERY_ATTEMPT_PREFIX + uri, 0)
            }.getOrDefault(0)
            val record = MuteSessionRecordCodec.fromLegacy(uri, attempt) ?: return@forEach
            recordsByKey.putIfAbsent(MuteSessionRecordCodec.preferenceKey(record.key), record)
        }
        val editor = preferences.edit()
        recordsByKey.forEach { (name, record) ->
            editor.putString(name, MuteSessionRecordCodec.encodeValue(record))
        }
        preferences.all.keys
            .filter { name -> name.startsWith(LEGACY_RECOVERY_ATTEMPT_PREFIX) }
            .forEach(editor::remove)
        editor.remove(LEGACY_ACTIVE_KEYS)
        editor.putBoolean(MIGRATION_V2_COMPLETE, true)
        editor.putBoolean(MIGRATION_V3_COMPLETE, true)
        if (!editor.commit()) throw IOException("静音会话协议迁移失败")
        migrationChecked = true
    }

    private companion object {
        const val PREFERENCES_NAME = "app_owned_mute_sessions"
        const val LEGACY_ACTIVE_KEYS = "active_unmute_keys"
        const val LEGACY_RECOVERY_ATTEMPT_PREFIX = "recovery_attempt:"
        const val MIGRATION_V2_COMPLETE = "mute_session_v2_migrated"
        const val MIGRATION_V3_COMPLETE = "mute_session_v3_migrated"
    }
}
