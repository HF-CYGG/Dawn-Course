package com.dawncourse.feature.alarm

import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.model.ScheduleSnapshot
import java.time.LocalDate

/** 宿主提供恢复门禁后的已提交事实，模块不自行打开或持有 Room。 */
interface SmartAlarmHost {
    suspend fun readCommittedAlarmDay(scope: ScheduleScope, date: LocalDate): ScheduleSnapshot?
    /** 只在 scope 的已提交修订仍有效时运行短回调，且与课表提交和恢复共用顺序。 */
    suspend fun withCurrentAlarmSnapshot(snapshot: ScheduleSnapshot, start: () -> Unit): Boolean
    suspend fun requestAlarmReconciliation(scope: ScheduleScope)
}

internal suspend fun verifyThenStartAlarm(
    host: SmartAlarmHost,
    scope: ScheduleScope,
    date: LocalDate,
    hasEvidence: (ScheduleSnapshot) -> Boolean,
    start: () -> Unit,
): ScheduleSnapshot? {
    // 修订过期时重新计算。课程仍有效的无关编辑可在第二次取得当前证据。
    repeat(2) {
        val snapshot = host.readCommittedAlarmDay(scope, date) ?: return null
        if (!hasEvidence(snapshot)) return null
        if (host.withCurrentAlarmSnapshot(snapshot, start)) return snapshot
    }
    return null
}

/** 核对课程代际和当天首次符合规则的真实课次。无关修订或展示字段更新可以继续唤醒。 */
internal fun hasCurrentAlarmEvidence(
    profile: AlarmProfile,
    day: AlarmDay,
    snapshot: ScheduleSnapshot?,
): Boolean {
    val known = day.target ?: return false
    if (snapshot == null || snapshot.scope != profile.scope || snapshot.revision.generation != known.generation ||
        day.date < snapshot.firstDate || day.date > snapshot.lastDate || known.classStartsAt == null
    ) return false
    val lessons = snapshot.occurrences.map {
        AlarmLesson(it.actualDate, it.id.stableKey, it.course.name, it.startAt)
    }
    val current = planAlarmDays(
        profile.copy(days = emptyList()),
        snapshot.revision.generation,
        lessons,
        day.date.atStartOfDay(snapshot.effectiveZoneId).toInstant(),
        snapshot.effectiveZoneId,
        newToken = { "probe" },
    ).first().target
    return current != null && known.sameOccurrence(current)
}
