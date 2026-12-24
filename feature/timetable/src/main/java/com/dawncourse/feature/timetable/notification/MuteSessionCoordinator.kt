package com.dawncourse.feature.timetable.notification

import com.dawncourse.core.domain.model.TriggerKey
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class MuteSessionStatus {
    /** 已持久化，但恢复入口尚未确认，禁止恢复系统状态。 */
    PREPARING,
    ACTIVE,
    RECOVERY_PENDING,
    EXHAUSTED_USER_ACTION_REQUIRED,
}

data class MuteSessionRecord(
    val key: TriggerKey,
    val status: MuteSessionStatus,
    val recoveryAttempt: Int,
    /** ACTIVE 的课次结束时刻，PENDING 的最早重试时刻。 */
    val recoveryAt: Instant? = null,
    val ownership: MuteSystemOwnership = MuteSystemOwnership.legacyV2(),
    /** 同一课次 Key 可再次进入窗口，系统恢复入口只属于这次会话。 */
    val generation: UUID? = null,
    /** 重叠责任共享同一系统状态租约，v2/v3 的旧租约没有 ID。 */
    val leaseId: UUID? = null,
) {
    internal val ownsRecovery: Boolean
        get() = status == MuteSessionStatus.ACTIVE || status == MuteSessionStatus.RECOVERY_PENDING

    internal fun sharesLeaseWith(other: MuteSessionRecord): Boolean =
        leaseId == other.leaseId && ownership == other.ownership
}

enum class MuteApplicationMode {
    /** Android 15+ 的应用隐式 AutomaticZenRule，兼容 v3 既有所有权。 */
    APP_OWNED_DND,
    RINGER_VIBRATE_FALLBACK,
    LEGACY_V2_VIBRATE,
    UNKNOWN_QUARANTINED,
}

data class MuteSystemOwnership(
    val mode: MuteApplicationMode,
    val originalRingerState: RingerState,
    val ownedRingerState: RingerState?,
    val appDndActivationOwned: Boolean,
) {
    companion object {
        fun legacyV2(): MuteSystemOwnership = vibration(MuteApplicationMode.LEGACY_V2_VIBRATE)

        internal fun vibration(
            mode: MuteApplicationMode = MuteApplicationMode.RINGER_VIBRATE_FALLBACK,
        ): MuteSystemOwnership = MuteSystemOwnership(mode, RingerState.NORMAL, RingerState.VIBRATE, false)

        fun quarantined(): MuteSystemOwnership = MuteSystemOwnership(
            MuteApplicationMode.UNKNOWN_QUARANTINED, RingerState.NORMAL, null, false,
        )
    }
}

interface MuteSessionPersistence {
    fun records(): Set<MuteSessionRecord>

    fun observeRecords(): Flow<Set<MuteSessionRecord>> = emptyFlow()

    fun activeKeys(): Set<TriggerKey> = records()
        .filter { it.ownsRecovery }
        .mapTo(mutableSetOf()) { it.key }

    /** Reconciler 不得取消的完整责任，包含准备中和需要用户处理的记录。 */
    fun protectedKeys(): Set<TriggerKey> = records().mapTo(mutableSetOf()) { it.key }

    fun record(key: TriggerKey): MuteSessionRecord? = records().firstOrNull { it.key == key }

    /** 同步持久化，失败必须抛出，调用方不得继续写系统状态。 */
    fun save(record: MuteSessionRecord)

    fun remove(key: TriggerKey): Boolean
}

enum class RingerState { NORMAL, VIBRATE, SILENT }

interface RingerController {
    val state: RingerState
    val hasPolicyAccess: Boolean
    val supportsAppOwnedDnd: Boolean get() = false
    val hasActiveDnd: Boolean get() = false

    /** 激活本应用的隐式规则贡献。返回 false 表示没有调用系统写入。 */
    fun activateAppOwnedDnd(): Boolean = false

    /** 只撤销本应用此前创建的隐式规则贡献。 */
    fun deactivateAppOwnedDnd(): Boolean = false
    fun setVibrate()
    fun setNormal()
}

sealed interface MuteRecoveryOutcome {
    data object Recovered : MuteRecoveryOutcome
    data object ResponsibilityReleased : MuteRecoveryOutcome
    data object NoAction : MuteRecoveryOutcome
    data class NotDue(val recoveryAt: Instant) : MuteRecoveryOutcome
    data class RetryRequired(val attempt: Int) : MuteRecoveryOutcome
    data object Exhausted : MuteRecoveryOutcome
}

internal data class MuteScheduleChanges(
    val reschedule: List<MuteRecoveryWorkPlan>,
    val released: List<Pair<TriggerKey, MuteRecoveryOutcome>>,
)

/** 只在同步临界区写系统状态。安排恢复入口时释放监视器，旧责任仍可按时恢复。 */
@Singleton
class MuteSessionCoordinator @Inject constructor(
    private val persistence: MuteSessionPersistence,
) {
    private val activations = Mutex()

    internal suspend fun mute(
        unmuteKey: TriggerKey,
        ringer: RingerController,
        recoveryAt: Instant,
        now: () -> Instant,
        withinBudget: () -> Boolean,
        handoffOnly: Boolean = false,
        armAlarm: (MuteSessionRecord) -> Boolean,
        enqueueWork: suspend (MuteSessionRecord) -> Boolean,
        canApplyMute: suspend () -> Boolean,
    ): Boolean = activations.withLock {
        if (!withinBudget() || now() >= recoveryAt) return@withLock false
        val staged = stage(unmuteKey, recoveryAt, ringer, handoffOnly) ?: return@withLock false
        try {
            if (!armAlarm(staged) || !withinBudget() || !enqueueWork(staged)) return@withLock false
            if (!withinBudget() || !canApplyMute()) return@withLock false
            currentCoroutineContext().ensureActive()
            activate(staged, ringer, now, withinBudget)
        } finally {
            discardPreparation(staged)
        }
    }

    @Synchronized
    private fun stage(
        key: TriggerKey,
        end: Instant,
        ringer: RingerController,
        handoffOnly: Boolean,
    ): MuteSessionRecord? {
        val records = persistence.records()
        val existing = records.firstOrNull { it.key == key }
        if (existing != null && existing.status != MuteSessionStatus.PREPARING) return null

        val source = records.firstOrNull { it.ownsRecovery }
        if (handoffOnly && source == null) return null
        val ownership = source?.ownership ?: selectNewOwnership(ringer) ?: return null
        val generation = UUID.randomUUID()
        return MuteSessionRecord(
            key = key,
            status = MuteSessionStatus.PREPARING,
            recoveryAttempt = 0,
            recoveryAt = Instant.ofEpochMilli(end.toEpochMilli()),
            ownership = ownership,
            generation = generation,
            leaseId = if (source == null) generation else source.leaseId,
        ).also(persistence::save)
    }

    @Synchronized
    private fun activate(
        staged: MuteSessionRecord,
        ringer: RingerController,
        now: () -> Instant,
        withinBudget: () -> Boolean,
    ): Boolean {
        val end = staged.recoveryAt ?: return false
        if (persistence.record(staged.key) != staged || !withinBudget() || now() >= end) return false

        val startingNewLease = staged.generation == staged.leaseId
        if (!startingNewLease) {
            val source = persistence.records().firstOrNull { it.ownsRecovery && it.sharesLeaseWith(staged) }
                ?: return false
            // 已有租约只承接责任，用户在课中改变系统状态时不重新开启静音。
            persistence.save(staged.copy(status = MuteSessionStatus.ACTIVE, ownership = source.ownership))
            return true
        }
        if (selectNewOwnership(ringer) != staged.ownership) return false
        // 从此以后任意进程死亡、Binder 异常或状态不可读，均由已确认的恢复入口接手。
        persistence.save(staged.copy(status = MuteSessionStatus.ACTIVE))
        if (selectNewOwnership(ringer) != staged.ownership || !withinBudget() || now() >= end) {
            persistence.remove(staged.key)
            return false
        }
        if (staged.ownership.mode == MuteApplicationMode.APP_OWNED_DND) {
            val requested = try {
                ringer.activateAppOwnedDnd()
            } catch (_: Exception) {
                // Binder 异常可能发生在系统已激活之后。保留隐式规则的释放责任。
                return true
            }
            if (!requested) persistence.remove(staged.key)
            return requested
        }
        try {
            ringer.setVibrate()
        } catch (_: Exception) {
            // Binder 异常不能确认系统拒绝了请求，即使当前读值还没变化也要保留责任。
            return true
        }
        val current = readRingerState(ringer)
        if (current == null || current == RingerState.VIBRATE) return true
        persistence.remove(staged.key)
        return false
    }

    @Synchronized
    private fun discardPreparation(staged: MuteSessionRecord) {
        if (persistence.record(staged.key) == staged) persistence.remove(staged.key)
    }

    /** 现有课次可更新结束时间。新增承接责任已由 [mute] 确认双恢复入口。 */
    @Synchronized
    internal fun reconcileRunningCourses(
        running: Map<TriggerKey, Instant>,
        ringer: RingerController,
        now: Instant,
    ): MuteScheduleChanges {
        val active = persistence.records().filter { it.status == MuteSessionStatus.ACTIVE }
        val reschedule = active.mapNotNull { record ->
            val end = running[record.key]?.let { Instant.ofEpochMilli(it.toEpochMilli()) }
                ?: return@mapNotNull null
            if (record.recoveryAt == end) return@mapNotNull null
            val revised = record.copy(recoveryAt = end)
            persistence.save(revised)
            revised.recoveryWorkPlan(end)
        }
        val released = active.filter { it.key !in running }.map { record ->
            val ending = if (record.recoveryAt?.let { it > now } == true) {
                record.copy(recoveryAt = now).also(persistence::save)
            } else record
            record.key to recover(ending, ringer, now)
        }
        return MuteScheduleChanges(reschedule, released)
    }

    /** 旧共享 Alarm 只在持久截止后生效。专用 Alarm 和 Worker 还必须匹配本代。 */
    @Synchronized
    internal fun unmuteWhenDue(
        key: TriggerKey,
        now: Instant,
        ringer: RingerController,
        generation: UUID?,
        sharedAlarm: Boolean = false,
    ): MuteRecoveryOutcome {
        val record = persistence.record(key) ?: return MuteRecoveryOutcome.NoAction
        if (!sharedAlarm && record.generation != generation) return MuteRecoveryOutcome.NoAction
        record.recoveryAt?.takeIf { it > now }?.let { return MuteRecoveryOutcome.NotDue(it) }
        if (record.status == MuteSessionStatus.PREPARING) {
            // 重启后可能只剩准备记录。它从未写过系统状态。
            persistence.remove(key)
            return MuteRecoveryOutcome.NoAction
        }
        return recover(record, ringer, now)
    }

    private fun recover(record: MuteSessionRecord, ringer: RingerController, now: Instant): MuteRecoveryOutcome {
        if (!record.ownsRecovery) return MuteRecoveryOutcome.Exhausted
        val others = persistence.records().filter { it.key != record.key && it.ownsRecovery }
        if (others.any { it.sharesLeaseWith(record) }) {
            return finish(record, MuteRecoveryOutcome.ResponsibilityReleased)
        }
        // 混合旧协议的责任在新租约到期前不能改动系统，也不能在全部到期后互相阻塞。
        val futureEnd = others.filter { it.status == MuteSessionStatus.ACTIVE }
            .mapNotNull { it.recoveryAt }.filter { it > now }.minOrNull()
        if (futureEnd != null) return MuteRecoveryOutcome.NotDue(futureEnd)
        return when (record.ownership.mode) {
            MuteApplicationMode.APP_OWNED_DND -> restoreOwnedDnd(record, ringer, now)
            MuteApplicationMode.RINGER_VIBRATE_FALLBACK,
            MuteApplicationMode.LEGACY_V2_VIBRATE -> restoreRinger(record, ringer, now)
            MuteApplicationMode.UNKNOWN_QUARANTINED -> MuteRecoveryOutcome.Exhausted
        }
    }

    private fun restoreOwnedDnd(
        record: MuteSessionRecord,
        ringer: RingerController,
        now: Instant,
    ): MuteRecoveryOutcome {
        // 全局为 ALL 时当前没有生效的 DND 贡献，避免通过隐式入口创建规则。
        val cleared = runCatching {
            !ringer.hasActiveDnd || (
                ringer.supportsAppOwnedDnd && ringer.hasPolicyAccess && ringer.deactivateAppOwnedDnd()
            )
        }.getOrDefault(false)
        if (!cleared) return recordFailure(record, now)

        if (record.ownership.ownedRingerState == null) return finish(record, MuteRecoveryOutcome.Recovered)
        // 震动恢复可能失败，单独持久化 DND 已结束，后续重试只处理铃声。
        val remaining = record.copy(ownership = MuteSystemOwnership.vibration())
        persistence.save(remaining)
        return restoreRinger(remaining, ringer, now)
    }

    private fun restoreRinger(
        record: MuteSessionRecord,
        ringer: RingerController,
        now: Instant,
    ): MuteRecoveryOutcome {
        val state = readRingerState(ringer) ?: return recordFailure(record, now)
        if (state != record.ownership.ownedRingerState) {
            return finish(record, MuteRecoveryOutcome.ResponsibilityReleased)
        }
        // 用户 DND 存在或暂不可读时，不覆盖铃声。保留责任等待有限重试。
        if (runCatching { ringer.hasActiveDnd }.getOrDefault(true)) return recordFailure(record, now)
        try {
            ringer.setNormal()
        } catch (_: Exception) {
            // Binder 回包异常时仍以实际铃声为准。
        }
        return if (readRingerState(ringer) == RingerState.NORMAL) {
            finish(record, MuteRecoveryOutcome.Recovered)
        } else {
            recordFailure(record, now)
        }
    }

    private fun finish(record: MuteSessionRecord, outcome: MuteRecoveryOutcome): MuteRecoveryOutcome {
        persistence.remove(record.key)
        return outcome
    }

    @Synchronized
    internal fun prepareUserRetry(key: TriggerKey): MuteSessionRecord? {
        val record = persistence.record(key)?.takeIf {
            it.status == MuteSessionStatus.EXHAUSTED_USER_ACTION_REQUIRED &&
                it.ownership.mode != MuteApplicationMode.UNKNOWN_QUARANTINED
        } ?: return null
        val generation = UUID.randomUUID()
        // 用户明确处理已耗尽的责任。其原期限仍保留，避免早到的旧任务改动系统。
        return record.copy(
            status = MuteSessionStatus.RECOVERY_PENDING,
            recoveryAttempt = 0,
            generation = generation,
        ).also(persistence::save)
    }

    @Synchronized
    fun releaseByUser(key: TriggerKey): Boolean {
        val record = persistence.record(key) ?: return false
        return record.status == MuteSessionStatus.EXHAUSTED_USER_ACTION_REQUIRED && persistence.remove(key)
    }

    @Synchronized
    internal fun restoreExhaustedAfterFailedRetry(expected: MuteSessionRecord) {
        if (persistence.record(expected.key) == expected) {
            persistence.save(expected.copy(
                status = MuteSessionStatus.EXHAUSTED_USER_ACTION_REQUIRED,
                recoveryAttempt = MAX_RECOVERY_ATTEMPTS,
            ))
        }
    }

    /** Worker 底层异常也只推进同一代且已到期的责任。 */
    @Synchronized
    internal fun recordWorkerFailure(key: TriggerKey, generation: UUID?, now: Instant): MuteRecoveryOutcome {
        val record = persistence.record(key) ?: return MuteRecoveryOutcome.NoAction
        if (record.generation != generation) return MuteRecoveryOutcome.NoAction
        record.recoveryAt?.takeIf { it > now }?.let { return MuteRecoveryOutcome.NotDue(it) }
        if (record.status == MuteSessionStatus.PREPARING) return MuteRecoveryOutcome.NotDue(now)
        if (!record.ownsRecovery) return MuteRecoveryOutcome.Exhausted
        return recordFailure(record, now)
    }

    private fun recordFailure(record: MuteSessionRecord, now: Instant): MuteRecoveryOutcome {
        val attempt = (record.recoveryAttempt + 1).coerceAtMost(MAX_RECOVERY_ATTEMPTS)
        val pending = attempt < MAX_RECOVERY_ATTEMPTS
        persistence.save(record.copy(
            status = if (pending) MuteSessionStatus.RECOVERY_PENDING else MuteSessionStatus.EXHAUSTED_USER_ACTION_REQUIRED,
            recoveryAttempt = attempt,
            // Alarm 和 Worker 常在同一边界到达。一条持久退避防止它们同时耗尽有限次数。
            recoveryAt = if (pending) now.plusSeconds(recoveryDelaySeconds(attempt)) else record.recoveryAt,
        ))
        return if (pending) MuteRecoveryOutcome.RetryRequired(attempt) else MuteRecoveryOutcome.Exhausted
    }

    companion object {
        const val MAX_RECOVERY_ATTEMPTS = 3

        internal fun recoveryDelaySeconds(attempt: Int): Long = attempt * 60L
    }

    private fun selectNewOwnership(ringer: RingerController): MuteSystemOwnership? = runCatching {
        val original = ringer.state
        when {
            ringer.hasActiveDnd -> null
            ringer.supportsAppOwnedDnd && ringer.hasPolicyAccess -> MuteSystemOwnership(
                mode = MuteApplicationMode.APP_OWNED_DND,
                originalRingerState = original,
                ownedRingerState = null,
                appDndActivationOwned = true,
            )
            original == RingerState.NORMAL -> MuteSystemOwnership.vibration()
            else -> null
        }
    }.getOrNull()

    private fun readRingerState(ringer: RingerController): RingerState? =
        runCatching { ringer.state }.getOrNull()
}
