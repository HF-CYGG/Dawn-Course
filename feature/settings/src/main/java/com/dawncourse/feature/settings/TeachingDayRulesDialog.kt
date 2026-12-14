package com.dawncourse.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.dawncourse.core.domain.model.TeachingDayOverride
import com.dawncourse.core.ui.components.DawnDatePickerDialog
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.launch

/** 管理所选学期的整日安排。保存前的编辑和移除均为草稿。 */
@Composable
internal fun TeachingDayRulesDialog(
    target: SettingsCalendarTarget,
    onDismiss: () -> Unit,
    onSave: suspend (List<TeachingDayOverride>) -> Result<Unit>,
) {
    val scope = rememberCoroutineScope()
    var rules by remember(target) { mutableStateOf(target.policy.teachingDayOverrides.sortedBy { it.firstDate }) }
    var edit by remember(target) { mutableStateOf<TeachingDayRuleEdit?>(null) }
    var editingRule by remember(target) { mutableStateOf<TeachingDayOverride?>(null) }
    var removedRule by remember(target) { mutableStateOf<TeachingDayOverride?>(null) }
    var saving by remember(target) { mutableStateOf(false) }
    var saveError by remember(target) { mutableStateOf<String?>(null) }

    val currentEdit = edit
    if (currentEdit != null) {
        val others = rules.filterNot { it == editingRule }
        TeachingDayRuleEditor(
            edit = currentEdit,
            others = others,
            onEdit = { edit = it },
            onDismiss = { edit = null },
            onConfirm = { rule ->
                rules = (others + rule).sortedBy { it.firstDate }
                edit = null
                removedRule = null
            },
        )
        return
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text("整日教学安排") },
        text = {
            Column(
                Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(target.semester.name, style = MaterialTheme.typography.titleSmall)
                if (rules.isEmpty()) Text("暂无停课或教学日调整")
                rules.forEach { rule ->
                    Column {
                        val teachingDate = rule.teachingDate
                        Text(
                            when {
                                teachingDate != null -> "${rule.firstDate} 套用 $teachingDate"
                                rule.firstDate == rule.lastDate -> "${rule.firstDate} 停课"
                                else -> "${rule.firstDate} 至 ${rule.lastDate} 停课"
                            },
                        )
                        if (teachingDate != null) {
                            Text(
                                if (rule.moveOriginal) "原教学日不再按常规排课" else "原教学日保留课程",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(enabled = !saving, onClick = {
                                editingRule = rule
                                edit = TeachingDayRuleEdit(
                                    kind = when {
                                        rule.teachingDate != null -> TeachingDayRuleKind.APPLY
                                        rule.firstDate == rule.lastDate -> TeachingDayRuleKind.SINGLE_CANCEL
                                        else -> TeachingDayRuleKind.RANGE_CANCEL
                                    },
                                    firstDate = rule.firstDate,
                                    lastDate = rule.lastDate,
                                    teachingDate = rule.teachingDate,
                                    moveOriginal = rule.moveOriginal,
                                )
                            }) { Text("编辑") }
                            TextButton(enabled = !saving, onClick = {
                                rules = rules.filterNot { it == rule }
                                removedRule = rule
                            }) { Text("移除") }
                        }
                        HorizontalDivider()
                    }
                }
                removedRule?.let { removed ->
                    TextButton(enabled = !saving, onClick = {
                        rules = (rules + removed).sortedBy { it.firstDate }
                        removedRule = null
                    }) { Text("撤销上次移除") }
                }
                OutlinedButton(enabled = !saving, onClick = {
                    editingRule = null
                    edit = TeachingDayRuleEdit(TeachingDayRuleKind.SINGLE_CANCEL, LocalDate.now())
                }) { Text("添加日期安排") }
                saveError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !saving && rules != target.policy.teachingDayOverrides.sortedBy { it.firstDate },
                onClick = {
                    saving = true
                    saveError = null
                    scope.launch {
                        val result = onSave(rules)
                        saving = false
                        if (result.isSuccess) onDismiss()
                        else saveError = when (result.exceptionOrNull()) {
                            is TeachingDayRulesChanged -> "整日教学安排已变化，请关闭并重新打开后编辑。"
                            else -> "无法保存，请核对当前学期和日期安排后重试。"
                        }
                    }
                },
            ) { Text(if (saving) "正在保存…" else "保存安排") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !saving) { Text("取消") } },
    )
}

/** 选择停课范围或套用模式，并在生成草稿前给出具体字段提示。 */
@Composable
private fun TeachingDayRuleEditor(
    edit: TeachingDayRuleEdit,
    others: List<TeachingDayOverride>,
    onEdit: (TeachingDayRuleEdit) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: (TeachingDayOverride) -> Unit,
) {
    val rule = edit.toRule()
    val error = teachingDayRuleError(rule, others)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("日期安排") },
        text = {
            Column(
                Modifier.heightIn(max = 410.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Column(Modifier.selectableGroup()) {
                    TeachingDayRuleKind.entries.forEach { kind ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                                selected = edit.kind == kind,
                                role = Role.RadioButton,
                                onClick = { onEdit(edit.copy(kind = kind)) },
                            ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            RadioButton(selected = edit.kind == kind, onClick = null)
                            Text(kind.label)
                        }
                    }
                }
                val isRange = edit.kind == TeachingDayRuleKind.RANGE_CANCEL
                TeachingDayDateButton(if (isRange) "开始日期" else "生效日期", edit.firstDate) {
                    onEdit(edit.copy(firstDate = it))
                }
                if (isRange) TeachingDayDateButton("结束日期", edit.lastDate) {
                    onEdit(edit.copy(lastDate = it))
                }
                if (edit.kind == TeachingDayRuleKind.APPLY) {
                    TeachingDayDateButton("原教学日", edit.teachingDate) {
                        onEdit(edit.copy(teachingDate = it))
                    }
                    SwitchSetting(
                        title = "移动原教学日",
                        description = if (edit.moveOriginal) "原教学日将停止常规排课" else "原教学日仍保留课程",
                        checked = edit.moveOriginal,
                        onCheckedChange = { onEdit(edit.copy(moveOriginal = it)) },
                    )
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = error == null && rule != null, onClick = { rule?.let(onConfirm) }) {
                Text("确认")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/** 日历选择值以 UTC 表示日期，转换时沿用这一约定。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TeachingDayDateButton(label: String, date: LocalDate?, onSelect: (LocalDate) -> Unit) {
    var showPicker by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { showPicker = true }, modifier = Modifier.fillMaxWidth()) {
        Text("$label · ${date ?: "请选择"}")
    }
    if (showPicker) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = date?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli(),
        )
        DawnDatePickerDialog(
            state = state,
            title = label,
            onDismissRequest = { showPicker = false },
            onConfirm = {
                state.selectedDateMillis?.let {
                    onSelect(Instant.ofEpochMilli(it).atOffset(ZoneOffset.UTC).toLocalDate())
                    showPicker = false
                }
            },
        )
    }
}
