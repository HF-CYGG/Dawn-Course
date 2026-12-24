package com.dawncourse.feature.settings

import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.TeachingDayOverride
import com.dawncourse.core.domain.usecase.resolveTeachingWeekSourceDate
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** 对应整日规则支持的三种输入形状。 */
internal enum class TeachingDayRuleKind {
    /** 当天全天停课。 */
    SINGLE_CANCEL,
    /** 连续日期全天停课。 */
    RANGE_CANCEL,
    /** 套用指定源教学日的课表。 */
    APPLY,
}

/** 编辑时只把当前模式的字段转换为领域规则。 */
internal data class TeachingDayRuleEdit(
    val kind: TeachingDayRuleKind,
    val firstDate: LocalDate,
    val lastDate: LocalDate = firstDate,
    val teachingDate: LocalDate? = null,
    val moveOriginal: Boolean = false,
    val note: String = "",
    val weekday: DayOfWeek? = null,
) {
    fun changeFirstDate(date: LocalDate): TeachingDayRuleEdit = copy(firstDate = date, lastDate = maxOf(date, lastDate))

    fun toRule(): TeachingDayOverride? = when (kind) {
        TeachingDayRuleKind.SINGLE_CANCEL -> TeachingDayOverride(firstDate, note = note.takeUnless(String::isBlank))
        TeachingDayRuleKind.RANGE_CANCEL -> TeachingDayOverride(firstDate, lastDate, note = note.takeUnless(String::isBlank))
        TeachingDayRuleKind.APPLY -> teachingDate?.let {
            TeachingDayOverride(firstDate, teachingDate = it, moveOriginal = moveOriginal, note = note.takeUnless(String::isBlank))
        }
    }

    /** 固定草稿使用的有效时区。快捷星期取生效日期所在教学周。 */
    fun resolve(target: SettingsCalendarTarget, deviceZone: ZoneId): Pair<TeachingDayOverride?, ZoneId> {
        val zone = target.policy.resolveZone(deviceZone)
        val selected = weekday?.takeIf { kind == TeachingDayRuleKind.APPLY } ?: return toRule() to zone
        val start = Instant.ofEpochMilli(target.semester.startDate).atZone(zone).toLocalDate()
        val elapsed = ChronoUnit.DAYS.between(start, firstDate)
        if (elapsed < 0 || elapsed / 7 >= target.semester.weekCount) return null to zone
        val source = target.semester.resolveTeachingWeekSourceDate((elapsed / 7).toInt() + 1, selected, deviceZone, target.policy)
        return copy(teachingDate = source).toRule() to zone
    }
}

internal fun TeachingDayOverride.editorFields() = TeachingDayRuleEdit(
    kind = when {
        teachingDate != null -> TeachingDayRuleKind.APPLY
        firstDate == lastDate -> TeachingDayRuleKind.SINGLE_CANCEL
        else -> TeachingDayRuleKind.RANGE_CANCEL
    },
    firstDate = firstDate,
    lastDate = lastDate,
    teachingDate = teachingDate,
    moveOriginal = moveOriginal,
    note = note.orEmpty(),
)

/** 预先显示编辑项的字段错误，仓库仍验证最终完整规则。 */
internal fun teachingDayRuleError(
    rule: TeachingDayOverride?,
    others: List<TeachingDayOverride>,
    acceptsExistingSameDate: Boolean = false,
): String? = when {
    rule == null -> "请选择要套用的原教学日"
    rule.lastDate < rule.firstDate -> "结束日期须在开始日期当天或之后"
    rule.teachingDate != null && rule.firstDate != rule.lastDate -> "套用教学日只支持单日"
    rule.moveOriginal && rule.teachingDate == null -> "移动时须指定原教学日"
    rule.teachingDate == rule.firstDate && (!acceptsExistingSameDate || rule.moveOriginal) -> "原教学日须与生效日期不同"
    others.any { rule.firstDate <= it.lastDate && rule.lastDate >= it.firstDate } -> "生效日期与已有安排重叠"
    rule.moveOriginal && others.any { it.moveOriginal && it.teachingDate == rule.teachingDate } ->
        "该原教学日已移到其他日期"
    else -> null
}

/** 可重新打开设置并基于最新整日安排编辑。 */
internal class TeachingDayRulesChanged : IllegalStateException("整日教学安排已变化")

/** 在仓库事务内比较整日规则，保留最新作息及单次调整。 */
internal fun CourseCalendarPolicy.changeTeachingDayRule(
    original: TeachingDayOverride?,
    replacement: TeachingDayOverride?,
    restoring: Boolean = false,
): CourseCalendarPolicy {
    val remaining = teachingDayOverrides.toMutableList()
    if (original != null && !remaining.remove(original)) throw TeachingDayRulesChanged()
    if (replacement != null) {
        // 已落盘的同日套用是有效旧规则，撤销必须原样恢复。
        val existingSameDate = restoring || (original != null &&
            original.firstDate == replacement.firstDate && original.teachingDate == replacement.teachingDate)
        teachingDayRuleError(replacement, remaining, existingSameDate)?.let { throw TeachingDayRuleConflict(it) }
        remaining.add(replacement)
    }
    return copy(teachingDayOverrides = remaining.sortedBy { it.firstDate })
}

/** 事务内重新验证命中的冲突，供表单保留草稿并显示本地化提示。 */
internal class TeachingDayRuleConflict(message: String) : IllegalArgumentException(message)

/** 跨配置变更保留原规则、活动作用域及正在填写的字段。 */
internal data class TeachingDayEditorState(
    val visit: Long,
    val target: SettingsCalendarTarget,
    val original: TeachingDayOverride?,
    val fields: TeachingDayRuleEdit,
    val deviceZone: ZoneId,
    val error: Throwable? = null,
    val session: Any = Any(),
)

/** 回报列表发起的失败或已完成的撤销。 */
internal data class TeachingDayChangeReceipt(
    val visit: Long,
    val target: SettingsCalendarTarget,
    val error: Throwable? = null,
)

internal const val TEACHING_DAY_UNDO_DURATION_MS = 3_000L

/** 一次已提交删除的撤销凭据。窗口重建沿用原凭据和绝对截止时间。 */
internal data class TeachingDayUndo(
    val visit: Long,
    val target: SettingsCalendarTarget,
    val removed: TeachingDayOverride,
    val expectedZone: ZoneId,
    val deadlineMillis: Long,
    /** 标识原删除。重试展示可以更换，但动作和失效始终对应同一次删除。 */
    val token: Any = Any(),
    /** 撤销失败时触发重新展示，截止时间保持不变。 */
    val presentation: Int = 0,
) {
    fun remainingMillis(nowMillis: Long): Long = (deadlineMillis - nowMillis).coerceAtLeast(0L)

    /** 返回当前访问中仍有效的时长，同时核对学期元数据及解释日期所用的时区。 */
    fun remainingForVisit(
        visit: Long,
        activeTarget: SettingsCalendarTarget,
        deviceZone: ZoneId,
        nowMillis: Long,
    ): Long = if (this.visit == visit && target.sameScope(activeTarget) && target.semester == activeTarget.semester &&
        activeTarget.policy.resolveZone(deviceZone) == expectedZone
    ) remainingMillis(nowMillis) else 0L
}
