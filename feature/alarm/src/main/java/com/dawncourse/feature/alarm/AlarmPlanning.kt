package com.dawncourse.feature.alarm

import com.dawncourse.core.domain.model.ScheduleScope
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** 首版每份课表使用一条稳定规则。重复绑定、重新计划和贪睡不会变更规则身份。 */
internal const val DEFAULT_ALARM_RULE_ID = "default"
internal const val ALARM_PLAN_DAYS = 7
internal val DELIVERY_WINDOW: Duration = Duration.ofMinutes(2)
internal val RING_WINDOW: Duration = Duration.ofMinutes(2)
internal val SNOOZE_DURATION: Duration = Duration.ofMinutes(5)

enum class SmartAlarmCourseMode { EARLY_CLASS, FIRST_CLASS }
enum class SmartAlarmTimeMode { FIXED_TIME, BEFORE_CLASS }

/** 规则默认关闭。暂停的截止日包含当天，并以学期生效时区解释。 */
data class SmartAlarmRule(
    val enabled: Boolean = false,
    val courseMode: SmartAlarmCourseMode = SmartAlarmCourseMode.EARLY_CLASS,
    val timeMode: SmartAlarmTimeMode = SmartAlarmTimeMode.BEFORE_CLASS,
    val earlyBefore: LocalTime = LocalTime.of(9, 0),
    val fixedTime: LocalTime = LocalTime.of(7, 0),
    val minutesBefore: Int = 45,
    val pausedThrough: LocalDate? = null,
) {
    init {
        require(minutesBefore in 0..180)
    }
}

internal enum class AlarmPhase {
    DISABLED, SKIPPED, PAUSED, NO_CLASS, CANCELED, NEEDS_TIMES, OUTSIDE_RULE, PAST,
    READY, SNOOZED, RINGING, FINISHED, MISSED, DELIVERY_FAILED, UNVERIFIED,
}

internal data class AlarmTarget(
    val generation: String,
    val occurrence: String,
    val title: String,
    val plannedAt: Instant,
    val classStartsAt: Instant? = null,
) {
    /** 展示字段更新无需换掉已注册的系统触发器。 */
    fun sameOccurrence(other: AlarmTarget): Boolean =
        generation == other.generation && occurrence == other.occurrence &&
            plannedAt == other.plannedAt && classStartsAt == other.classStartsAt
}

internal data class AlarmDay(
    val date: LocalDate,
    val phase: AlarmPhase,
    val target: AlarmTarget? = null,
    val dueAt: Instant? = null,
    val token: String? = null,
) {
    fun triggerRef(scope: ScheduleScope): AlarmRef? {
        val generation = target?.generation ?: return null
        val currentToken = token ?: return null
        return AlarmRef(scope.profileUuid, DEFAULT_ALARM_RULE_ID, date, generation, currentToken)
    }

    fun canDeliver(now: Instant): Boolean {
        val time = dueAt ?: return false
        return phase.isScheduled && !now.isBefore(time) && now.isBefore(time.plus(DELIVERY_WINDOW))
    }
}

internal val AlarmPhase.isScheduled: Boolean
    get() = this == AlarmPhase.READY || this == AlarmPhase.SNOOZED

/** Intent 身份包含规则日期与独立触发代际。贪睡即使同一天也使用新 token。 */
internal data class AlarmRef(
    val profileUuid: String,
    val ruleId: String,
    val date: LocalDate,
    val generation: String,
    val token: String,
)

internal data class AlarmLesson(
    val actualDate: LocalDate,
    val occurrence: String,
    val title: String,
    val startAt: Instant?,
)

internal data class AlarmProfile(
    val scope: ScheduleScope,
    val rule: SmartAlarmRule = SmartAlarmRule(),
    val skipped: Set<LocalDate> = emptySet(),
    val days: List<AlarmDay> = emptyList(),
    val zone: ZoneId? = null,
) {
    fun matching(ref: AlarmRef): AlarmDay? =
        days.find { it.date == ref.date && it.triggerRef(scope) == ref }
}

/** 只使用教学日期半开区间内的真实课次。未配置课程可能是首课，整天待配置。 */
internal fun planAlarmDays(
    profile: AlarmProfile,
    generation: String,
    lessons: List<AlarmLesson>,
    now: Instant,
    zone: ZoneId,
    newToken: () -> String,
): List<AlarmDay> {
    val today = now.atZone(zone).toLocalDate()
    val byDate = lessons.groupBy(AlarmLesson::actualDate)
    val previous = profile.days.associateBy(AlarmDay::date)
    return List(ALARM_PLAN_DAYS) { offset ->
        val date = today.plusDays(offset.toLong())
        val courses = byDate[date].orEmpty()
        val old = previous[date]
        val rule = profile.rule
        when {
            !rule.enabled -> AlarmDay(date, AlarmPhase.DISABLED)
            date in profile.skipped -> AlarmDay(date, AlarmPhase.SKIPPED)
            rule.pausedThrough?.let { date <= it } == true -> AlarmDay(date, AlarmPhase.PAUSED)
            courses.isEmpty() -> AlarmDay(
                date,
                if (old?.target != null || old?.phase == AlarmPhase.CANCELED) AlarmPhase.CANCELED
                else AlarmPhase.NO_CLASS,
            )
            courses.any { it.startAt == null } -> AlarmDay(date, AlarmPhase.NEEDS_TIMES)
            else -> {
                val first = courses.minWith(compareBy(AlarmLesson::startAt, AlarmLesson::occurrence))
                val start = requireNotNull(first.startAt)
                val localStart = start.atZone(zone).toLocalTime()
                if (rule.courseMode == SmartAlarmCourseMode.EARLY_CLASS && localStart >= rule.earlyBefore) {
                    AlarmDay(date, AlarmPhase.OUTSIDE_RULE)
                } else {
                    val at = when (rule.timeMode) {
                        SmartAlarmTimeMode.FIXED_TIME -> date.atTime(rule.fixedTime).atZone(zone).toInstant()
                        SmartAlarmTimeMode.BEFORE_CLASS -> start.minus(Duration.ofMinutes(rule.minutesBefore.toLong()))
                    }
                    val target = AlarmTarget(generation, first.occurrence, first.title, at, start)
                    when {
                        // 固定闹钟必须落在首课之前，避免用户误以为它能提前叫醒。
                        at > start -> AlarmDay(date, AlarmPhase.OUTSIDE_RULE)
                        old?.target?.sameOccurrence(target) == true && old.phase == AlarmPhase.SNOOZED ->
                            if (old.dueAt?.plus(DELIVERY_WINDOW)?.let { it <= now } != false)
                                AlarmDay(date, AlarmPhase.MISSED, target, old.dueAt)
                            else old.copy(target = target)
                        old?.target?.sameOccurrence(target) == true && old.phase == AlarmPhase.RINGING ->
                            if (old.dueAt?.plus(RING_WINDOW)?.let { it <= now } != false)
                                AlarmDay(date, AlarmPhase.FINISHED, target, old.dueAt)
                            else old.copy(target = target)
                        old?.target?.sameOccurrence(target) == true &&
                            (old.phase == AlarmPhase.FINISHED || old.phase == AlarmPhase.MISSED ||
                                old.phase == AlarmPhase.DELIVERY_FAILED || old.phase == AlarmPhase.UNVERIFIED) ->
                            old.copy(target = target)
                        old?.target?.sameOccurrence(target) == true && old.phase == AlarmPhase.READY ->
                            if (old.canDeliver(now) || now < at) old.copy(target = target)
                            else AlarmDay(date, AlarmPhase.MISSED, target, at)
                        at <= now -> AlarmDay(date, AlarmPhase.PAST, target, at)
                        else -> AlarmDay(date, AlarmPhase.READY, target, at, newToken())
                    }
                }
            }
        }
    }
}
