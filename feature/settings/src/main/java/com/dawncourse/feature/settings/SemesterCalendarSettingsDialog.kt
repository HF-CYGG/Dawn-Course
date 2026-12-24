package com.dawncourse.feature.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.tabularNumbers
import java.time.LocalDate
import kotlinx.coroutines.launch

/** 从同一活动上下文固定编辑目标与原规则。 */
internal data class SettingsCalendarTarget(
    val profileId: Long,
    val profileUuid: String,
    val semester: Semester,
    val policy: CourseCalendarPolicy,
    /** 规则快照所属的学期世代，同一 ID 下的恢复或重建会更换该值。 */
    val generation: String,
)

/** 区间起止日使用原有 ISO 输入，编辑位置只在当前页面草稿内生效。 */
private data class DatedTimesDraft(
    val index: Int?,
    val first: String,
    val last: String,
)

private data class CalendarTimesDraft(val times: List<SectionTime>, val range: DatedTimesDraft? = null)

private data class CalendarSchedule(val defaults: List<SectionTime>?, val ranges: List<DatedSectionTimes>)

private enum class CalendarDateField { First, Last }

private sealed interface CalendarEditorStep {
    data object Range : CalendarEditorStep
    data object Scheme : CalendarEditorStep
    data class Time(val step: SectionTimesStep) : CalendarEditorStep
    data class Date(val field: CalendarDateField) : CalendarEditorStep
}

private fun CalendarEditorStep.depth(): Int = when (this) {
    CalendarEditorStep.Range -> 0
    CalendarEditorStep.Scheme -> 1
    is CalendarEditorStep.Time -> 2
    is CalendarEditorStep.Date -> 3
}

/** 默认与指定区间在一次确认后提交，由壳固定学期与事务期间的返回保护。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SemesterCalendarSettingsPage(
    target: SettingsCalendarTarget,
    settings: AppSettings,
    onDismiss: () -> Unit,
    onSave: suspend (List<SectionTime>?, List<DatedSectionTimes>) -> Result<Unit>,
) {
    val ownsPage = LocalSettingsPageInteraction.current
    val scope = rememberCoroutineScope()
    val original = remember(target) {
        CalendarSchedule(target.policy.defaultSectionTimes, target.policy.datedSectionTimes.sortedBy { it.firstDate })
    }
    var schedule by remember(target) { mutableStateOf(original) }
    var undo by remember(target) { mutableStateOf<CalendarSchedule?>(null) }
    var edit by remember(target) { mutableStateOf<CalendarTimesDraft?>(null) }
    var saving by remember(target) { mutableStateOf(false) }
    var failed by remember(target) { mutableStateOf(false) }
    val inherited = schedule.defaults ?: settings.sectionTimes
    val canInteract = ownsPage() && !saving
    ScheduleSettingsList {
        PreferenceCategory(title = stringResource(R.string.profile_v2_calendar_default)) {
            val summary = schedule.defaults?.let {
                if (it.isEmpty()) stringResource(R.string.profile_v2_calendar_missing)
                else stringResource(R.string.profile_v2_calendar_independent, it.size)
            } ?: stringResource(R.string.profile_v2_calendar_inherited)
            SettingRow(
                title = target.semester.name,
                description = summary,
                onClick = if (canInteract) {
                    { if (ownsPage() && !saving) edit = CalendarTimesDraft(inherited) }
                } else null,
                showArrow = true,
                showDivider = schedule.defaults != null,
            )
            if (schedule.defaults != null) {
                SettingRow(
                    title = stringResource(R.string.profile_v2_calendar_revert_default),
                    onClick = if (canInteract) {
                        {
                            if (ownsPage() && !saving) {
                                undo = schedule
                                schedule = schedule.copy(defaults = null)
                            }
                        }
                    } else null,
                )
            }
        }
        PreferenceCategory(title = stringResource(R.string.settings_schedule_date_ranges)) {
            schedule.ranges.forEachIndexed { index, interval ->
                SettingRow(
                    title = stringResource(R.string.profile_v2_date_range, interval.firstDate, interval.lastDate),
                    description = stringResource(R.string.profile_v2_calendar_section_count, interval.sectionTimes.size),
                    onClick = if (canInteract) {
                        {
                            if (ownsPage() && !saving) {
                                edit = CalendarTimesDraft(
                                    interval.sectionTimes,
                                    DatedTimesDraft(index, interval.firstDate.toString(), interval.lastDate.toString()),
                                )
                            }
                        }
                    } else null,
                    action = {
                        TextButton(enabled = canInteract, onClick = {
                            if (ownsPage() && !saving) {
                                undo = schedule
                                schedule = schedule.copy(ranges = schedule.ranges.filterIndexed { oldIndex, _ -> oldIndex != index })
                            }
                        }) { Text(stringResource(R.string.profile_v2_remove)) }
                    },
                    showDivider = true,
                )
            }
            SettingRow(
                title = stringResource(R.string.profile_v2_calendar_add_range),
                onClick = if (canInteract) {
                    {
                        if (ownsPage() && !saving) {
                            val today = LocalDate.now().toString()
                            edit = CalendarTimesDraft(inherited, DatedTimesDraft(null, today, today))
                        }
                    }
                } else null,
                showArrow = true,
            )
        }
        Text(
            stringResource(R.string.profile_v2_calendar_range_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        if (undo != null) {
            TextButton(enabled = canInteract, onClick = {
                if (ownsPage() && !saving) {
                    undo?.let { schedule = it }
                    undo = null
                }
            }) { Text(stringResource(R.string.settings_schedule_undo)) }
        }
        if (failed) ScheduleSaveError(stringResource(R.string.profile_v2_calendar_save_error))
        ScheduleFormActions(
            onCancel = { if (ownsPage() && !saving) onDismiss() },
            confirmLabel = stringResource(if (saving) R.string.profile_v2_saving else R.string.profile_v2_calendar_save),
            canConfirm = schedule != original,
            enabled = canInteract,
            onConfirm = {
                if (ownsPage() && !saving && schedule != original) {
                    val snapshot = schedule
                    saving = true
                    failed = false
                    scope.launch {
                        val result = try {
                            runSuspendCatching { onSave(snapshot.defaults, snapshot.ranges).getOrThrow() }
                        } finally {
                            saving = false
                        }
                        if (result.isSuccess) onDismiss() else failed = true
                    }
                }
            },
        )
    }
    val active = edit ?: return
    CalendarTimesEditor(
        initial = active,
        fallbackCount = settings.maxDailySections,
        intervals = schedule.ranges,
        onDismiss = { edit = null },
        onApply = { times, interval ->
            if (ownsPage() && edit === active) {
                schedule = if (interval == null) {
                    schedule.copy(defaults = times)
                } else {
                    val others = schedule.ranges.filterIndexed { index, _ -> index != active.range?.index }
                    schedule.copy(ranges = (others + interval).sortedBy { it.firstDate })
                }
                undo = null
                edit = null
            }
        },
    )
}

/** 作息表单从区间、日历、方案及单节之间切换，同一个窗口内逐层确认草稿。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CalendarTimesEditor(
    initial: CalendarTimesDraft,
    fallbackCount: Int,
    intervals: List<DatedSectionTimes>,
    onDismiss: () -> Unit,
    onApply: (List<SectionTime>, DatedSectionTimes?) -> Unit,
) {
    val focus = LocalFocusManager.current
    var range by remember { mutableStateOf(initial.range) }
    var times by remember { mutableStateOf(initial.times) }
    var schemeTimes by remember { mutableStateOf(initial.times) }
    var showsScheme by remember { mutableStateOf(initial.range == null) }
    var timeStep by remember { mutableStateOf<SectionTimesStep?>(null) }
    var dateField by remember { mutableStateOf<CalendarDateField?>(null) }
    val cancelDate = { dateField = null }
    val cancelTime = { timeStep = null }
    val cancelScheme = { showsScheme = false }
    val activeDate = dateField
    val activeTime = timeStep
    val dates = range
    val first = dates?.first?.let(::parseRuleDate)
    val last = dates?.last?.let(::parseRuleDate)
    val overlaps = first != null && last != null && intervals.withIndex().any { (index, interval) ->
        index != dates?.index && first <= interval.lastDate && last >= interval.firstDate
    }
    val rangeError = when {
        first == null || last == null -> R.string.profile_v2_date_format_error
        first > last -> R.string.profile_v2_date_order_error
        overlaps -> R.string.profile_v2_calendar_overlap
        else -> null
    }
    val startLabel = stringResource(R.string.profile_management_start_date)
    val endLabel = stringResource(R.string.profile_v2_date_end_input)
    val picker = when (activeDate) {
        CalendarDateField.First -> rememberScheduleDatePickerState(first)
        CalendarDateField.Last -> rememberScheduleDatePickerState(last)
        null -> null
    }
    var lastPicker by remember { mutableStateOf<DatePickerState?>(null) }
    // 退场动画期间保留上一帧日历状态，避免步骤返回时日历区闪空。
    SideEffect { if (picker != null) lastPicker = picker }
    val editorStep = when {
        activeDate != null -> CalendarEditorStep.Date(activeDate)
        activeTime != null -> CalendarEditorStep.Time(activeTime)
        showsScheme -> CalendarEditorStep.Scheme
        else -> CalendarEditorStep.Range
    }
    val displayTimes = remember(schemeTimes, fallbackCount) {
        displayedSectionTimes(schemeTimes, schemeTimes.size.takeIf { it > 0 } ?: fallbackCount)
    }
    DawnFormSheet(
        title = when {
            activeDate == CalendarDateField.First -> startLabel
            activeDate == CalendarDateField.Last -> endLabel
            activeTime != null -> sectionTimesStepTitle(activeTime)
            showsScheme -> stringResource(if (dates == null) R.string.profile_v2_calendar_default else R.string.profile_v2_section_title)
            else -> stringResource(R.string.profile_v2_calendar_range_title)
        },
        onDismissRequest = onDismiss,
        scrollContent = activeTime != SectionTimesStep.Batch,
        error = if (!showsScheme && picker == null) rangeError?.let { stringResource(it) } else null,
        actions = { enabled ->
            when {
                activeDate != null -> ScheduleFormActions(
                    onCancel = cancelDate,
                    confirmLabel = stringResource(R.string.profile_v2_confirm),
                    canConfirm = picker?.selectedDateMillis != null,
                    enabled = enabled,
                    onConfirm = {
                        val selected = picker?.selectedDateMillis?.toScheduleDate()?.toString()
                        if (dates != null && selected != null) {
                            range = when (activeDate) {
                                CalendarDateField.First -> dates.copy(first = selected)
                                CalendarDateField.Last -> dates.copy(last = selected)
                            }
                        }
                        dateField = null
                    },
                )
                activeTime != null -> Unit
                showsScheme -> ScheduleFormActions(
                    onCancel = if (dates == null) onDismiss else cancelScheme,
                    confirmLabel = stringResource(R.string.settings_schedule_use_times),
                    canConfirm = displayTimes.isNotEmpty(),
                    enabled = enabled,
                    onConfirm = {
                        if (dates == null) onApply(displayTimes, null)
                        else {
                            times = displayTimes
                            showsScheme = false
                        }
                    },
                )
                else -> ScheduleFormActions(
                    onCancel = onDismiss,
                    confirmLabel = stringResource(R.string.profile_v2_calendar_confirm_range),
                    canConfirm = rangeError == null && times.isNotEmpty(),
                    enabled = enabled,
                    onConfirm = {
                        if (rangeError == null && first != null && last != null && times.isNotEmpty()) {
                            onApply(times, DatedSectionTimes(first, last, times))
                        }
                    },
                )
            }
        },
    ) {
        DawnSheetBackHandler {
            val cancelStep = when {
                dateField != null -> cancelDate
                timeStep != null -> cancelTime
                showsScheme && range != null -> cancelScheme
                else -> null
            }
            if (cancelStep == null) false else {
                cancelStep()
                true
            }
        }
        val reducedMotion = LocalReducedMotion.current
        AnimatedContent(
            targetState = editorStep,
            transitionSpec = {
                DawnMotionTokens.cardStepTransform(
                    forward = targetState.depth() >= initialState.depth(),
                    reducedMotion = reducedMotion,
                )
            },
            label = "CalendarEditorStep",
        ) { currentStep ->
            when (currentStep) {
                is CalendarEditorStep.Date -> (picker ?: lastPicker)?.let { DawnDatePickerContent(it) }
                is CalendarEditorStep.Time -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SectionTimesStepContent(currentStep.step, displayTimes, onCancel = cancelTime) {
                        schemeTimes = it
                        timeStep = null
                    }
                }
                CalendarEditorStep.Scheme -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SectionTimeRows(displayTimes) { timeStep = it }
                }
                CalendarEditorStep.Range -> if (dates != null) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ScheduleDateInput(dates.first, startLabel, { range = dates.copy(first = it.take(10)) }) {
                        focus.clearFocus()
                        dateField = CalendarDateField.First
                    }
                    ScheduleDateInput(dates.last, endLabel, { range = dates.copy(last = it.take(10)) }) {
                        focus.clearFocus()
                        dateField = CalendarDateField.Last
                    }
                    FilledTonalButton(onClick = {
                        focus.clearFocus()
                        schemeTimes = times
                        showsScheme = true
                    }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(
                            if (times.isEmpty()) stringResource(R.string.profile_v2_calendar_configure_times)
                            else stringResource(R.string.profile_v2_calendar_edit_times, times.size),
                        )
                    }
                }
            }
        }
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

/** 可复用的手输日期行由调用者决定在哪个载体展示日历。 */
@Composable
private fun ScheduleDateInput(
    value: String,
    label: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean = true,
    onOpenPicker: () -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        modifier = Modifier.fillMaxWidth(),
        enabled = enabled,
        shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
        textStyle = MaterialTheme.typography.bodyLarge.tabularNumbers(),
        singleLine = true,
        trailingIcon = {
            IconButton(enabled = enabled, onClick = onOpenPicker) {
                Icon(Icons.Default.CalendarToday, stringResource(R.string.profile_v2_open_calendar, label))
            }
        },
    )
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
