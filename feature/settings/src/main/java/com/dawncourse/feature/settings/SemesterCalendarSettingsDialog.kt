package com.dawncourse.feature.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material3.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.DatedSectionTimes
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.util.runSuspendCatching
import com.dawncourse.core.ui.components.DawnDatePickerContent
import com.dawncourse.core.ui.components.DawnDatePickerDialog
import com.dawncourse.core.ui.components.DawnFormSheet
import com.dawncourse.core.ui.components.DawnSheetBackHandler
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.tabularNumbers
import kotlinx.coroutines.launch
import java.time.LocalDate

/** 从同一活动上下文固定编辑目标与原规则。 */
internal data class SettingsCalendarTarget(
    val profileId: Long,
    val profileUuid: String,
    val semester: Semester,
    val policy: CourseCalendarPolicy,
)

/** 作息区间编辑草稿保留起止日期和列表位置，以便编辑已有范围。 */
private data class DatedTimesDraft(
    val index: Int?,
    val first: String,
    val last: String,
    val times: List<SectionTime>,
)

/** 学期默认与日期区间在一次用户确认后保存。缺省时沿用全局作息。 */
@Composable
internal fun SemesterCalendarSettingsDialog(
    target: SettingsCalendarTarget,
    settings: AppSettings,
    onDismiss: () -> Unit,
    onSave: suspend (List<SectionTime>?, List<DatedSectionTimes>) -> Result<Unit>,
) {
    val scope = rememberCoroutineScope()
    var defaults by remember(target) { mutableStateOf(target.policy.defaultSectionTimes) }
    var ranges by remember(target) { mutableStateOf(target.policy.datedSectionTimes) }
    var defaultEditor by remember { mutableStateOf(false) }
    var rangeEditor by remember { mutableStateOf<DatedTimesDraft?>(null) }
    var rangeTimesEditor by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    val today = LocalDate.now().toString()
    val activeRange = rangeEditor
    val inherited = defaults ?: settings.sectionTimes

    if (defaultEditor || (rangeTimesEditor && activeRange != null)) {
        val times = if (defaultEditor) inherited else activeRange?.times.orEmpty()
        SectionTimeSettingsDialog(
            settings = settings.copy(
                sectionTimes = times,
                maxDailySections = if (times.isEmpty()) settings.maxDailySections else times.size,
            ),
            onSaveTimes = { newTimes ->
                if (defaultEditor) defaults = newTimes
                else if (activeRange != null) rangeEditor = activeRange.copy(times = newTimes)
            },
            onDismissRequest = {
                defaultEditor = false
                rangeTimesEditor = false
            },
        )
    } else if (activeRange != null) {
        val first = parseRuleDate(activeRange.first)
        val last = parseRuleDate(activeRange.last)
        val overlaps = first != null && last != null && ranges.withIndex().any { (index, interval) ->
            index != activeRange.index && first <= interval.lastDate && last >= interval.firstDate
        }
        AlertDialog(
            onDismissRequest = { rangeEditor = null },
            title = { Text("按日期设置作息") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = activeRange.first,
                        onValueChange = { rangeEditor = activeRange.copy(first = it.take(10)) },
                        label = { Text("起始日期 yyyy-MM-dd") },
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = activeRange.last,
                        onValueChange = { rangeEditor = activeRange.copy(last = it.take(10)) },
                        label = { Text("结束日期 yyyy-MM-dd") },
                        singleLine = true,
                    )
                    TextButton(onClick = { rangeTimesEditor = true }) {
                        Text(if (activeRange.times.isEmpty()) "配置此区间的节次时间" else "编辑 ${activeRange.times.size} 节作息")
                    }
                    if (overlaps) Text("日期区间重叠", color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                TextButton(
                    enabled = first != null && last != null && first <= last && !overlaps && activeRange.times.isNotEmpty(),
                    onClick = {
                        if (first != null && last != null) {
                            val entry = DatedSectionTimes(first, last, activeRange.times)
                            ranges = ranges.filterIndexed { index, _ -> index != activeRange.index } + entry
                            rangeEditor = null
                        }
                    },
                ) { Text("确认区间") }
            },
            dismissButton = { TextButton(onClick = { rangeEditor = null }) { Text("取消") } },
        )
    } else {
        AlertDialog(
            onDismissRequest = { if (!saving) onDismiss() },
            title = { Text("当前学期作息") },
            text = {
                Column(
                    Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(target.semester.name, style = MaterialTheme.typography.titleSmall)
                    Text(
                        defaults?.let { if (it.isEmpty()) "学期作息待配置" else "独立作息 · ${it.size} 节" }
                            ?: "沿用全局节次时间",
                    )
                    TextButton(enabled = !saving, onClick = { defaultEditor = true }) { Text("编辑学期默认作息") }
                    if (defaults != null) TextButton(enabled = !saving, onClick = { defaults = null }) {
                        Text("沿用全局作息")
                    }
                    Text("日期区间优先使用区间作息，含起止日。", style = MaterialTheme.typography.bodySmall)
                    ranges.forEachIndexed { index, interval ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(
                                enabled = !saving,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    rangeEditor = DatedTimesDraft(
                                        index, interval.firstDate.toString(), interval.lastDate.toString(), interval.sectionTimes,
                                    )
                                },
                            ) { Text("${interval.firstDate} 至 ${interval.lastDate}") }
                            TextButton(enabled = !saving, onClick = {
                                ranges = ranges.filterIndexed { oldIndex, _ -> oldIndex != index }
                            }) { Text("移除") }
                        }
                    }
                    TextButton(enabled = !saving, onClick = {
                        rangeEditor = DatedTimesDraft(null, today, today, inherited)
                    }) { Text("添加日期区间") }
                    if (problem.isNotBlank()) Text(problem, color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                TextButton(enabled = !saving, onClick = {
                    saving = true
                    scope.launch {
                        val result = onSave(defaults, ranges.sortedBy { it.firstDate })
                        saving = false
                        if (result.isSuccess) onDismiss()
                        else problem = "无法保存作息，请检查区间或重新打开学期设置"
                    }
                }) { Text(if (saving) "正在保存…" else "保存作息") }
            },
            dismissButton = { TextButton(enabled = !saving, onClick = onDismiss) { Text("取消") } },
        )
    }
}

private fun parseRuleDate(input: String): LocalDate? = runCatching { LocalDate.parse(input) }.getOrNull()


/** 旧资料页仍可手输 ISO 日期或打开原来的独立日期选择器。 */
@Composable
internal fun SettingsDateTextField(
    value: String,
    label: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean = true,
) {
    var showPicker by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    ScheduleDateInput(value, label, onValueChange, enabled) {
        focus.clearFocus()
        showPicker = true
    }
    if (showPicker && enabled) {
        SettingsDatePicker(label, parseRuleDate(value.trim()), onDismiss = { showPicker = false }) {
            onValueChange(it.toString())
            showPicker = false
        }
    }
}

/** 日期按钮置入完整字段名和日期，使窄屏换行时仍能识别编辑对象。 */
@Composable
internal fun SettingsDateButton(label: String, date: LocalDate?, onClick: () -> Unit) {
    SettingsDateButton(label, date, enabled = true, onClick = onClick)
}

/** 保存时禁用当前表单的日期入口。 */
@Composable
internal fun SettingsDateButton(label: String, date: LocalDate?, enabled: Boolean, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Default.CalendarToday, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(
                stringResource(
                    R.string.profile_v2_date_button,
                    label,
                    date?.toString() ?: stringResource(R.string.profile_v2_date_unselected),
                ),
                style = MaterialTheme.typography.labelLarge.tabularNumbers(),
            )
        }
    }
}

/** Material3 日历用 UTC 表达选中的自然日，往返转换都保持该约定。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsDatePicker(
    label: String,
    date: LocalDate?,
    onDismiss: () -> Unit,
    onSelect: (LocalDate) -> Unit,
) {
    val state = rememberScheduleDatePickerState(date)
    DawnDatePickerDialog(
        state = state,
        title = label,
        onDismissRequest = onDismiss,
        onConfirm = {
            state.selectedDateMillis?.toScheduleDate()?.let(onSelect)
        },
    )
}
