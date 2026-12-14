package com.dawncourse.feature.settings

import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.TeachingDayOverride
import java.time.LocalDate

/** 对应整日规则支持的三种输入形状。 */
internal enum class TeachingDayRuleKind(val label: String) {
    SINGLE_CANCEL("单日停课"),
    RANGE_CANCEL("区间停课"),
    APPLY("套用教学日"),
}

/** 编辑时只把当前模式的字段转换为领域规则。 */
internal data class TeachingDayRuleEdit(
    val kind: TeachingDayRuleKind,
    val firstDate: LocalDate,
    val lastDate: LocalDate = firstDate,
    val teachingDate: LocalDate? = null,
    val moveOriginal: Boolean = false,
) {
    fun toRule(): TeachingDayOverride? = when (kind) {
        TeachingDayRuleKind.SINGLE_CANCEL -> TeachingDayOverride(firstDate)
        TeachingDayRuleKind.RANGE_CANCEL -> TeachingDayOverride(firstDate, lastDate)
        TeachingDayRuleKind.APPLY -> teachingDate?.let {
            TeachingDayOverride(firstDate, teachingDate = it, moveOriginal = moveOriginal)
        }
    }
}

/** 预先显示编辑项的字段错误，仓库仍验证最终完整规则。 */
internal fun teachingDayRuleError(rule: TeachingDayOverride?, others: List<TeachingDayOverride>): String? = when {
    rule == null -> "请选择要套用的原教学日"
    rule.lastDate < rule.firstDate -> "结束日期须在开始日期当天或之后"
    rule.teachingDate != null && rule.firstDate != rule.lastDate -> "套用教学日只支持单日"
    rule.moveOriginal && rule.teachingDate == null -> "移动时须指定原教学日"
    rule.teachingDate == rule.firstDate -> "原教学日须与生效日期不同"
    others.any { rule.firstDate <= it.lastDate && rule.lastDate >= it.firstDate } -> "生效日期与已有安排重叠"
    rule.moveOriginal && others.any { it.moveOriginal && it.teachingDate == rule.teachingDate } ->
        "该原教学日已移到其他日期"
    else -> null
}

/** 可重新打开设置并基于最新整日安排编辑。 */
internal class TeachingDayRulesChanged : IllegalStateException("整日教学安排已变化")

/** 在仓库事务内比较整日规则，保留最新作息及单次调整。 */
internal fun CourseCalendarPolicy.replaceTeachingDayRules(
    expected: List<TeachingDayOverride>,
    replacement: List<TeachingDayOverride>,
): CourseCalendarPolicy {
    if (teachingDayOverrides != expected) throw TeachingDayRulesChanged()
    return copy(teachingDayOverrides = replacement.sortedBy { it.firstDate })
}
