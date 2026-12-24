package com.dawncourse.feature.alarm

import android.content.Context
import android.util.Log
import com.dawncourse.core.domain.model.PendingScheduleChange
import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.model.ScheduleSnapshot
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.repository.ScheduleOutboxRepository
import com.dawncourse.core.domain.repository.ScheduleSnapshotRepository
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 宿主通过显式的课表作用域和快照输入接入。在 DB 提交与恢复门禁之后调用。 */
class SmartAlarmController(
    context: Context,
    private val snapshots: ScheduleSnapshotRepository,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val appContext = context.applicationContext
    internal val runtime: AlarmRuntime get() = AlarmRuntime.get(appContext)

    /** 依据最新快照重建。权限不足保留计划供授权后恢复，真实存储或平台异常供宿主重试。 */
    suspend fun reconcile(scope: ScheduleScope, deviceZoneId: ZoneId, fallbackSectionTimes: List<SectionTime>): Result<Unit> =
        serialized { refresh(scope, deviceZoneId, fallbackSectionTimes) { it } }

    /** 显式规则编辑绑定本学期，作用域变更时清除旧计划并保留已确认的人工日期覆盖。 */
    suspend fun updateRule(
        scope: ScheduleScope,
        deviceZoneId: ZoneId,
        fallbackSectionTimes: List<SectionTime>,
        rule: SmartAlarmRule,
    ): Result<Unit> = serialized {
        refresh(scope, deviceZoneId, fallbackSectionTimes, create = true) { profile -> profile.copy(rule = rule) }
    }

    /** 跳过的日期以学期有效时区下的课程日期识别。 */
    suspend fun setSkipped(
        scope: ScheduleScope,
        deviceZoneId: ZoneId,
        fallbackSectionTimes: List<SectionTime>,
        date: LocalDate,
        skipped: Boolean,
    ): Result<Unit> = serialized {
        refresh(scope, deviceZoneId, fallbackSectionTimes) { profile ->
            profile.copy(skipped = if (skipped) profile.skipped + date else profile.skipped - date)
        }
    }

    /**
     * 撤销仍对应已提交删除修订的闹钟绑定。
     * 过期事件留给 Outbox 确认步骤处理，清理错误交给调用方重试。
     */
    suspend fun removeDeletedScope(
        change: PendingScheduleChange,
        outbox: ScheduleOutboxRepository,
    ): Result<Unit> = serialized {
        val scope = change.scope
        // 与规则保存一致，先取得闹钟锁再进业务门禁。门禁防止复用同一作用域 ID 的恢复插入清理窗口。
        outbox.claimDeletion(change) {
            runtime.update(scope.profileUuid, register = false) { profile -> profile?.takeIf { it.scope != scope } }
        }.getOrThrow()
    }

    /** 窗口自然滚动也要补充第七天，已有最新计划的作用域无需再读课表。 */
    suspend fun renewHorizon(deviceZoneId: ZoneId, fallbackSectionTimes: List<SectionTime>): Result<Unit> = serialized {
        val now = clock.instant()
        val due = runtime.state.value.profiles.values.filter { profile ->
            profile.rule.enabled &&
                profile.days.firstOrNull()?.date != now.atZone(profile.zone ?: deviceZoneId).toLocalDate()
        }
        due.forEach { refresh(it.scope, deviceZoneId, fallbackSectionTimes) { profile -> profile } }
    }


    private suspend fun refresh(
        scope: ScheduleScope,
        zone: ZoneId,
        fallback: List<SectionTime>,
        create: Boolean = false,
        edit: (AlarmProfile) -> AlarmProfile,
    ) {
        val bound = runtime.readProfile(scope.profileUuid)
        if (!create && bound?.scope != scope) {
            // 已提交但系统取消失败时，重复删除/旧作用域事件也能完成持久化撤销。
            runtime.flushRetired()
            return
        }
        val now = clock.instant()
        val inputDate = now.atZone(zone).toLocalDate()
        val previous = bound?.let {
            if (it.scope == scope) it else it.copy(scope = scope, days = emptyList(), zone = null)
        } ?: AlarmProfile(scope)
        val edited = edit(previous)
        // 先持久化人工操作，让并发到达的旧广播看到禁用、暂停或跳过。
        if (edited != previous || bound?.scope != scope) {
            runtime.update(scope.profileUuid, register = false) { live ->
                applyEdit(live, edited)
            }
        }
        val snapshot = try {
            // 数据层是闭区间。设备与学期时区可能相差两个自然日，再由计划器裁出 7 天。
            snapshots.readSnapshot(scope, inputDate.minusDays(2), inputDate.plusDays(8), zone, fallback)
                .getOrThrow()
                .also { check(it.scope == scope) }
        } catch (failure: Exception) {
            if (failure is CancellationException) throw failure
            runtime.update(scope.profileUuid) { it?.takeIf { profile -> profile.scope == scope }?.copy(days = emptyList()) }
            throw failure
        }
        val lessons = snapshot.occurrences.map { course ->
            AlarmLesson(course.actualDate, course.id.stableKey, course.course.name, course.startAt)
        }
        runtime.update(scope.profileUuid) { live ->
            val current = live?.takeIf { it.scope == scope } ?: edited
            val currentTime = clock.instant()
            val today = currentTime.atZone(snapshot.effectiveZoneId).toLocalDate()
            val profile = current.copy(
                zone = snapshot.effectiveZoneId,
                skipped = current.skipped.filterTo(mutableSetOf()) { it >= today.minusDays(30) },
            )
            profile.copy(days = planAlarmDays(
                profile, snapshot.revision.generation, lessons, currentTime, snapshot.effectiveZoneId,
                newToken = { UUID.randomUUID().toString() },
            ))
        }
    }

    private fun applyEdit(live: AlarmProfile?, edited: AlarmProfile): AlarmProfile {
        if (live?.scope != edited.scope) return edited.copy(days = emptyList())
        return edited.copy(days = live.days.map { day ->
            when {
                !edited.rule.enabled -> AlarmDay(day.date, AlarmPhase.DISABLED)
                day.date in edited.skipped -> AlarmDay(day.date, AlarmPhase.SKIPPED)
                edited.rule.pausedThrough?.let { day.date <= it } == true -> AlarmDay(day.date, AlarmPhase.PAUSED)
                edited.rule.copy(pausedThrough = null) != live.rule.copy(pausedThrough = null) && day.phase.isScheduled ->
                    AlarmDay(day.date, AlarmPhase.NO_CLASS)
                else -> day
            }
        })
    }

    private suspend fun serialized(operation: suspend () -> Unit): Result<Unit> = withContext(Dispatchers.IO) {
        runtime.reconciliation.withLock {
            try {
                operation()
                Result.success(Unit)
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                Result.failure(failure)
            }
        }
    }
}

/** 恢复态只能操作私有闹钟记录。该入口不解析 Room 或课表 Repository。 */
suspend fun invalidateStoredSmartAlarmPlans(context: Context) = withContext(Dispatchers.IO) {
    val runtime = AlarmRuntime.get(context)
    runtime.reconciliation.withLock { runtime.invalidateAll() }
}

/** Activity、Receiver 和 Service 同一进程，仅该对象读写原子文件。 */
internal class AlarmRuntime private constructor(private val context: Context) {
    private val store = AlarmStore(File(context.noBackupFilesDir, "smart-course-alarm-v1.json"))
    private val platform = AlarmClockGateway(context)
    private val mutableState = MutableStateFlow(restoreProcessState())
    val state: StateFlow<AlarmLedger> = mutableState
    val reconciliation = Mutex()
    private val lock = Any()

    /** 上一进程的发声已经停止，已领取的闹钟不能重新发声。 */
    private fun restoreProcessState(): AlarmLedger {
        val stored = store.read()
        val profiles = stored.profiles.mapValues { (_, profile) ->
            profile.copy(days = profile.days.map { day ->
                if (day.phase == AlarmPhase.RINGING) day.copy(phase = AlarmPhase.DELIVERY_FAILED) else day
            })
        }
        val recovered = stored.copy(profiles = profiles)
        if (recovered != stored) store.write(recovered)
        return recovered
    }

    fun readProfile(uuid: String): AlarmProfile? = state.value.profiles[uuid]

    fun update(uuid: String, register: Boolean = true, change: (AlarmProfile?) -> AlarmProfile?) {
        synchronized(lock) {
            val current = state.value
            val updated = change(current.profiles[uuid])
            commit(current.replace(uuid, updated))
            cancelRetired()
            if (register && updated != null) applySchedule(updated, Instant.now())
        }
    }

    fun flushRetired() = synchronized(lock) { cancelRetired() }

    fun invalidateAll() = synchronized(lock) {
        val invalidated = state.value.profiles.values.fold(state.value) { frame, profile ->
            frame.replace(profile.scope.profileUuid, profile.copy(days = emptyList()))
        }
        commit(invalidated)
        cancelRetired()
    }

    private fun commit(ledger: AlarmLedger) {
        if (ledger == state.value) return
        store.write(ledger)
        mutableState.value = ledger
    }

    private fun cancelRetired() {
        val current = state.value
        current.retired.forEach(platform::cancel)
        if (current.retired.isNotEmpty()) commit(current.copy(retired = emptySet()))
    }

    private fun applySchedule(profile: AlarmProfile, now: Instant) {
        val allowed = readAlarmPermissions(context).canArm
        profile.days.filter { it.phase.isScheduled }.forEach { day ->
            val ref = requireNotNull(day.triggerRef(profile.scope))
            val due = requireNotNull(day.dueAt)
            if (allowed && due > now) {
                platform.schedule(ref, due)
            } else if (!allowed) {
                platform.cancel(ref)
            }
        }
    }

    /** 在用户已经解锁时恢复尚未到时的系统触发器。已经响过的计划不补响。 */
    fun restore(boot: Boolean, now: Instant) = synchronized(lock) {
        val restored = state.value.profiles.values.toList()
        restored.forEach { profile ->
            val days = profile.days.map { day ->
                when {
                    day.phase.isScheduled && day.dueAt?.let { it <= now } == true ->
                        day.copy(phase = AlarmPhase.MISSED, token = null)
                    day.phase == AlarmPhase.RINGING && (boot || day.dueAt?.plus(RING_WINDOW)?.let { it <= now } != false) -> day.copy(phase = AlarmPhase.FINISHED, token = null)
                    else -> day
                }
            }
            commit(state.value.replace(profile.scope.profileUuid, profile.copy(days = days)))
        }
        cancelRetired()
        state.value.profiles.values.forEach { applySchedule(it, now) }
    }

    fun mayDeliver(ref: AlarmRef, now: Instant): Boolean =
        readAlarmPermissions(context).canArm && state.value.profiles[ref.profileUuid]?.matching(ref)?.canDeliver(now) == true

    fun candidateScope(ref: AlarmRef, now: Instant): ScheduleScope? =
        state.value.profiles[ref.profileUuid]?.takeIf { it.matching(ref)?.canDeliver(now) == true }?.scope

    fun ringingScope(ref: AlarmRef, now: Instant): ScheduleScope? =
        state.value.profiles[ref.profileUuid]?.takeIf { profile ->
            val day = profile.matching(ref)
            day?.phase == AlarmPhase.RINGING && day.dueAt?.plus(RING_WINDOW)?.let { now < it } == true
        }?.scope

    fun startWhileRinging(ref: AlarmRef, now: Instant, start: () -> Boolean): Boolean = synchronized(lock) {
        ringingScope(ref, now) != null && readAlarmPermissions(context).canArm && start()
    }

    fun hasEvidence(ref: AlarmRef, snapshot: ScheduleSnapshot): Boolean {
        val profile = state.value.profiles[ref.profileUuid] ?: return false
        val day = profile.matching(ref) ?: return false
        return hasCurrentAlarmEvidence(profile, day, snapshot)
    }

    /** 课表修订已经由宿主保护，原子领取再检查本地规则和计划身份。 */
    fun claim(ref: AlarmRef, now: Instant): AlarmDay? = synchronized(lock) {
        if (!mayDeliver(ref, now)) return@synchronized null
        val profile = state.value.profiles[ref.profileUuid] ?: return@synchronized null
        val current = profile.matching(ref) ?: return@synchronized null
        val recorded = current.copy(phase = AlarmPhase.RINGING, dueAt = now)
        replaceDelivery(ref, profile, recorded)
        recorded
    }

    fun rejectUnverified(ref: AlarmRef, now: Instant, claimed: Boolean): Boolean = synchronized(lock) {
        val profile = state.value.profiles[ref.profileUuid] ?: return@synchronized false
        val current = profile.matching(ref)?.takeIf { it.canDeliver(now) || (claimed && it.phase == AlarmPhase.RINGING) }
            ?: return@synchronized false
        replaceDelivery(ref, profile, current.copy(phase = AlarmPhase.UNVERIFIED, token = null))
        cancelRetired()
        true
    }

    private fun replaceDelivery(ref: AlarmRef, profile: AlarmProfile, day: AlarmDay) {
        val next = profile.copy(days = profile.days.map { if (it.date == ref.date) day else it })
        commit(state.value.replace(ref.profileUuid, next))
    }

    /** 记录真实的前台交付失败，迟到广播不能覆盖当前计划。 */
    fun failDelivery(ref: AlarmRef, now: Instant): Boolean = synchronized(lock) {
        val profile = state.value.profiles[ref.profileUuid] ?: return@synchronized false
        val day = profile.matching(ref) ?: return@synchronized false
        if (day.phase != AlarmPhase.RINGING && !day.canDeliver(now)) return@synchronized false
        val next = profile.copy(days = profile.days.map {
            if (it.date == ref.date) day.copy(phase = AlarmPhase.DELIVERY_FAILED) else it
        })
        commit(state.value.replace(ref.profileUuid, next))
        cancelRetired()
        true
    }

    /** 关闭和贪睡仅操作当前响铃 token。无精确权限时贪睡不会被伪报为已注册。 */
    fun stop(ref: AlarmRef, snooze: Boolean, now: Instant) = synchronized(lock) {
        val profile = state.value.profiles[ref.profileUuid] ?: return@synchronized
        val day = profile.matching(ref)?.takeIf { it.phase == AlarmPhase.RINGING } ?: return@synchronized
        val snoozed = snooze && readAlarmPermissions(context).canArm
        val changed = if (snoozed) {
            day.copy(phase = AlarmPhase.SNOOZED, dueAt = now.plus(SNOOZE_DURATION), token = UUID.randomUUID().toString())
        } else {
            day.copy(phase = AlarmPhase.FINISHED, token = null)
        }
        val next = profile.copy(days = profile.days.map { if (it.date == ref.date) changed else it })
        commit(state.value.replace(ref.profileUuid, next))
        // 当前声音的停播由已持久化的状态通知 Service，即使注册下一次失败也会停。
        if (snoozed) applySchedule(next, now)
    }

    companion object {
        @Volatile private var instance: AlarmRuntime? = null

        fun get(context: Context): AlarmRuntime = instance ?: synchronized(this) {
            instance ?: AlarmRuntime(context.applicationContext).also { instance = it }
        }

        fun logFailure(operation: String, failure: Exception) {
            // 不记录课程内容、文件内容或课表身份。
            Log.w("DawnSmartAlarm", "$operation failed: ${failure.javaClass.simpleName}")
        }
    }
}
