package com.dawncourse.feature.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.dawncourse.core.domain.model.TeachingDayOverride
import com.dawncourse.core.domain.util.runSuspendCatching
import com.dawncourse.core.ui.components.DawnDatePickerContent
import com.dawncourse.core.ui.components.DawnFormSheet
import com.dawncourse.core.ui.components.DawnSheetBackHandler
import com.dawncourse.core.ui.theme.DawnStatusPill
import com.dawncourse.core.ui.theme.tabularNumbers
import java.time.LocalDate
import kotlinx.coroutines.launch

/** 正在编辑某条规则及原始值，用于在当前页面草稿里排除自身。 */
private data class TeachingRuleDraft(val original: TeachingDayOverride?, val fields: TeachingDayRuleEdit)

private enum class TeachingDateField { First, Last, Original }

/** 保存前编辑和删除都只影响草稿，最终提交沿用事务中的规则快照比对。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TeachingDayRulesSettingsPage(
    target: SettingsCalendarTarget,
    onDismiss: () -> Unit,
    onSave: suspend (List<TeachingDayOverride>) -> Result<Unit>,
) {
    val ownsPage = LocalSettingsPageInteraction.current
    val scope = rememberCoroutineScope()
    val original = remember(target) { target.policy.teachingDayOverrides.sortedBy { it.firstDate } }
    var rules by remember(target) { mutableStateOf(original) }
    var edit by remember(target) { mutableStateOf<TeachingRuleDraft?>(null) }
    var removedRule by remember(target) { mutableStateOf<TeachingDayOverride?>(null) }
    var saving by remember(target) { mutableStateOf(false) }
    var saveError by remember(target) { mutableStateOf<Int?>(null) }
    val canInteract = ownsPage() && !saving

    ScheduleSettingsList {
        if (rules.isEmpty()) {
            SettingsDialogSection(title = target.semester.name) {
                Text(stringResource(R.string.profile_v2_rules_empty))
            }
        } else {
            Text(
                target.semester.name,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            rules.forEach { rule ->
                val kind = when {
                    rule.teachingDate != null -> TeachingDayRuleKind.APPLY
                    rule.firstDate == rule.lastDate -> TeachingDayRuleKind.SINGLE_CANCEL
                    else -> TeachingDayRuleKind.RANGE_CANCEL
                }
                SettingsDialogSection {
                    TeachingDayKindPill(kind)
                    val teachingDate = rule.teachingDate
                    Text(
                        when {
                            teachingDate != null -> stringResource(
                                R.string.profile_v2_rules_apply_summary,
                                rule.firstDate.toString(), teachingDate.toString(),
                            )
                            rule.firstDate == rule.lastDate -> rule.firstDate.toString()
                            else -> stringResource(
                                R.string.profile_v2_date_range,
                                rule.firstDate.toString(), rule.lastDate.toString(),
                            )
                        },
                        style = MaterialTheme.typography.titleSmall.tabularNumbers(),
                    )
                    if (teachingDate != null) {
                        Text(
                            stringResource(
                                if (rule.moveOriginal) R.string.profile_v2_rules_move_on else R.string.profile_v2_rules_move_off,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(enabled = canInteract, onClick = {
                            if (ownsPage() && !saving) {
                                edit = TeachingRuleDraft(
                                    rule,
                                    TeachingDayRuleEdit(kind, rule.firstDate, rule.lastDate, rule.teachingDate, rule.moveOriginal),
                                )
                            }
                        }) { Text(stringResource(R.string.profile_v2_edit)) }
                        TextButton(enabled = canInteract, onClick = {
                            if (ownsPage() && !saving) {
                                rules = rules.filterNot { it == rule }
                                removedRule = rule
                            }
                        }) { Text(stringResource(R.string.profile_v2_remove)) }
                    }
                }
            }
        }
        if (removedRule != null) {
            TextButton(enabled = canInteract, onClick = {
                if (ownsPage() && !saving) {
                    removedRule?.let { rules = (rules + it).sortedBy { rule -> rule.firstDate } }
                    removedRule = null
                }
            }) { Text(stringResource(R.string.profile_v2_rules_undo)) }
        }
        OutlinedButton(enabled = canInteract, onClick = {
            if (ownsPage() && !saving) {
                edit = TeachingRuleDraft(null, TeachingDayRuleEdit(TeachingDayRuleKind.SINGLE_CANCEL, LocalDate.now()))
            }
        }) { Text(stringResource(R.string.profile_v2_rules_add)) }
        saveError?.let { ScheduleSaveError(stringResource(it)) }
        ScheduleFormActions(
            onCancel = { if (ownsPage() && !saving) onDismiss() },
            confirmLabel = stringResource(if (saving) R.string.profile_v2_saving else R.string.profile_v2_rules_save),
            canConfirm = rules != original,
            enabled = canInteract,
            onConfirm = {
                if (ownsPage() && !saving && rules != original) {
                    val snapshot = rules
                    saving = true
                    saveError = null
                    scope.launch {
                        val result = try {
                            runSuspendCatching { onSave(snapshot).getOrThrow() }
                        } finally {
                            saving = false
                        }
                        if (result.isSuccess) onDismiss()
                        else saveError = when (result.exceptionOrNull()) {
                            is TeachingDayRulesChanged -> R.string.profile_v2_rules_changed
                            else -> R.string.profile_v2_rules_save_error
                        }
                    }
                }
            },
        )
    }
    val active = edit ?: return
    val others = remember(rules, active.original) { rules.filterNot { it == active.original } }
    TeachingDayRuleEditor(active.fields, others, onDismiss = { edit = null }) { rule ->
        if (ownsPage() && edit === active) {
            rules = (others + rule).sortedBy { it.firstDate }
            removedRule = null
            edit = null
        }
    }
}

/** 同一窗口内选择模式和日期。只有确认有效规则时才更新列表草稿。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TeachingDayRuleEditor(
    initial: TeachingDayRuleEdit,
    others: List<TeachingDayOverride>,
    onDismiss: () -> Unit,
    onConfirm: (TeachingDayOverride) -> Unit,
) {
    var edit by remember(initial) { mutableStateOf(initial) }
    var dateField by remember(initial) { mutableStateOf<TeachingDateField?>(null) }
    val cancelDate = { dateField = null }
    val activeDate = dateField
    val rule = edit.toRule()
    val error = teachingDayRuleError(rule, others)
    val isRange = edit.kind == TeachingDayRuleKind.RANGE_CANCEL
    val firstLabel = stringResource(if (isRange) R.string.profile_v2_date_start else R.string.profile_v2_rules_effective_date)
    val lastLabel = stringResource(R.string.profile_v2_date_end)
    val originalLabel = stringResource(R.string.profile_v2_rules_original_date)
    val picker = when (activeDate) {
        TeachingDateField.First -> rememberScheduleDatePickerState(edit.firstDate)
        TeachingDateField.Last -> rememberScheduleDatePickerState(edit.lastDate)
        TeachingDateField.Original -> rememberScheduleDatePickerState(edit.teachingDate)
        null -> null
    }
    DawnFormSheet(
        onDismissRequest = onDismiss,
        title = when (activeDate) {
            TeachingDateField.First -> firstLabel
            TeachingDateField.Last -> lastLabel
            TeachingDateField.Original -> originalLabel
            null -> stringResource(R.string.profile_v2_rules_editor)
        },
        error = if (activeDate == null && error != null) teachingDayErrorText(error) else null,
        actions = { enabled ->
            ScheduleFormActions(
                onCancel = if (activeDate == null) onDismiss else cancelDate,
                confirmLabel = stringResource(R.string.profile_v2_confirm),
                canConfirm = if (activeDate == null) error == null && rule != null else picker?.selectedDateMillis != null,
                enabled = enabled,
                onConfirm = {
                    if (activeDate == null) {
                        if (error == null && rule != null) onConfirm(rule)
                    } else {
                        picker?.selectedDateMillis?.toScheduleDate()?.let { date ->
                            edit = when (activeDate) {
                                TeachingDateField.First -> edit.copy(firstDate = date)
                                TeachingDateField.Last -> edit.copy(lastDate = date)
                                TeachingDateField.Original -> edit.copy(teachingDate = date)
                            }
                        }
                        dateField = null
                    }
                },
            )
        },
    ) {
        DawnSheetBackHandler {
            if (dateField == null) false else {
                cancelDate()
                true
            }
        }
        if (picker != null) {
            DawnDatePickerContent(picker)
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.selectableGroup()) {
                    TeachingDayRuleKind.entries.forEach { kind ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                                selected = edit.kind == kind,
                                role = Role.RadioButton,
                                onClick = { edit = edit.copy(kind = kind) },
                            ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                                RadioButton(selected = edit.kind == kind, onClick = null)
                            }
                            Text(stringResource(kind.labelResource()))
                        }
                    }
                }
                SettingsDateButton(firstLabel, edit.firstDate) { dateField = TeachingDateField.First }
                if (isRange) {
                    SettingsDateButton(lastLabel, edit.lastDate) { dateField = TeachingDateField.Last }
                }
                if (edit.kind == TeachingDayRuleKind.APPLY) {
                    SettingsDateButton(originalLabel, edit.teachingDate) { dateField = TeachingDateField.Original }
                    // 整行只有一个开关语义，关掉时保留表单中的原教学日草稿。
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                            value = edit.moveOriginal,
                            role = Role.Switch,
                            onValueChange = { edit = edit.copy(moveOriginal = it) },
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.profile_v2_rules_move))
                            Text(
                                stringResource(
                                    if (edit.moveOriginal) R.string.profile_v2_rules_move_on else R.string.profile_v2_rules_move_off,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = edit.moveOriginal, onCheckedChange = null)
                    }
                }
            }
        }
    }
}

/** 徽章配色对应三种规则类型，区间停课使用深浅主题的琥珀色对。 */
@Composable
private fun TeachingDayKindPill(kind: TeachingDayRuleKind) {
    val colors = MaterialTheme.colorScheme
    val (background, foreground) = when (kind) {
        TeachingDayRuleKind.SINGLE_CANCEL -> colors.errorContainer to colors.onErrorContainer
        TeachingDayRuleKind.RANGE_CANCEL -> if (colors.surface.luminance() < 0.5f) {
            Color(0xFF493517) to Color(0xFFFFDEA3)
        } else {
            Color(0xFFFFEDCD) to Color(0xFF543800)
        }
        TeachingDayRuleKind.APPLY -> colors.primaryContainer to colors.onPrimaryContainer
    }
    DawnStatusPill(stringResource(kind.labelResource()), background, foreground)
}

private fun TeachingDayRuleKind.labelResource() = when (this) {
    TeachingDayRuleKind.SINGLE_CANCEL -> R.string.profile_v2_rules_single
    TeachingDayRuleKind.RANGE_CANCEL -> R.string.profile_v2_rules_range
    TeachingDayRuleKind.APPLY -> R.string.profile_v2_rules_apply
}

/** 沿用现有规则验证结果，在界面边界补上中英显示。 */
@Composable
private fun teachingDayErrorText(error: String): String {
    val resource = when (error) {
        "请选择要套用的原教学日" -> R.string.profile_v2_rules_missing_original
        "结束日期须在开始日期当天或之后" -> R.string.profile_v2_date_order_error
        "套用教学日只支持单日" -> R.string.profile_v2_rules_apply_single_only
        "移动时须指定原教学日" -> R.string.profile_v2_rules_move_requires_original
        "原教学日须与生效日期不同" -> R.string.profile_v2_rules_same_date
        "生效日期与已有安排重叠" -> R.string.profile_v2_rules_overlap
        "该原教学日已移到其他日期" -> R.string.profile_v2_rules_already_moved
        else -> null
    }
    return if (resource != null) stringResource(resource) else error
}
