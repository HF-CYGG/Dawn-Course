package com.dawncourse.feature.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.ui.components.BatchGenerateTimeContent
import com.dawncourse.core.ui.components.DawnActionDialog
import com.dawncourse.core.ui.components.DawnFormSheet
import com.dawncourse.core.ui.components.DawnInlineTimePicker
import com.dawncourse.core.ui.components.DawnSheetBackHandler
import com.dawncourse.core.ui.components.OptimizedTimePickerDialog
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.DawnSegmentedControl
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.tabularNumbers
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.delay

/** 单节和批量两类编辑均在列表上打开一个表单。 */
internal sealed interface SectionTimesStep {
    data object Batch : SectionTimesStep
    data class Single(val index: Int) : SectionTimesStep
}

/** 固定打开时看到的列表；回执前后持久值更新都不能把旧草稿写进新的列表。 */
private data class GlobalSectionEdit(
    val step: SectionTimesStep,
    val persisted: List<SectionTime>,
    val count: Int,
    val displayed: List<SectionTime>,
)

/** 全量替换提交后，等待设置流刷新以免下一次编辑基于旧列表。 */
private data class GlobalSectionSave(val previous: List<SectionTime>, val count: Int)

/** 三级节次页在自身滚动区展示每节，提交只来自编辑器的明确确认。 */
@Composable
internal fun SectionTimesSettingsPage(
    settings: AppSettings,
    onSaveTimes: (List<SectionTime>) -> Unit,
) {
    val ownsPage = LocalSettingsPageInteraction.current
    var edit by remember { mutableStateOf<GlobalSectionEdit?>(null) }
    var waiting by remember { mutableStateOf<GlobalSectionSave?>(null) }
    LaunchedEffect(waiting, settings.sectionTimes, settings.maxDailySections) {
        val submission = waiting ?: return@LaunchedEffect
        if (submission.previous == settings.sectionTimes && submission.count == settings.maxDailySections) {
            // 现有回调由 ViewModel 异步落盘并报告失败，超时后允许再次按实际值编辑。
            delay(5_000L)
        }
        if (waiting === submission) waiting = null
    }
    val times = remember(settings.sectionTimes, settings.maxDailySections) {
        displayedSectionTimes(settings.sectionTimes, settings.maxDailySections)
    }
    ScheduleSettingsList {
        if (waiting != null) {
            Text(stringResource(R.string.profile_v2_saving), style = MaterialTheme.typography.bodyMedium)
        }
        SectionTimeRows(times, enabled = waiting == null && ownsPage()) { step ->
            if (ownsPage() && waiting == null) {
                edit = GlobalSectionEdit(step, settings.sectionTimes, settings.maxDailySections, times)
            }
        }
    }
    val draft = edit ?: return
    val stillCurrent = draft.persisted == settings.sectionTimes && draft.count == settings.maxDailySections
    val dismiss = { edit = null }
    DawnFormSheet(
        title = sectionTimesStepTitle(draft.step),
        onDismissRequest = dismiss,
        scrollContent = draft.step != SectionTimesStep.Batch || !stillCurrent,
        error = if (!stillCurrent) stringResource(R.string.settings_schedule_times_changed) else null,
    ) {
        if (!stillCurrent) {
            TextButton(onClick = dismiss) { Text(stringResource(R.string.profile_management_cancel)) }
        } else {
            SectionTimesStepContent(
                step = draft.step,
                times = draft.displayed,
                onCancel = dismiss,
                onApply = { updated ->
                    if (ownsPage() && edit === draft && stillCurrent) {
                        if (updated != draft.persisted) {
                            waiting = GlobalSectionSave(draft.persisted, draft.count)
                            onSaveTimes(updated)
                        }
                        dismiss()
                    }
                },
            )
        }
    }
}

/** 兼容已有对话框入口，子步骤仍停留在同一个 Sheet 窗口。 */
@Composable
fun SectionTimeSettingsDialog(
    settings: AppSettings,
    onSaveTimes: (List<SectionTime>) -> Unit,
    onDismissRequest: () -> Unit,
) {
    var edit by remember { mutableStateOf<SectionTimesStep?>(null) }
    val cancelEdit = { edit = null }
    val times = remember(settings.sectionTimes, settings.maxDailySections) {
        displayedSectionTimes(settings.sectionTimes, settings.maxDailySections)
    }
    val step = edit
    DawnFormSheet(
        title = step?.let { sectionTimesStepTitle(it) } ?: stringResource(R.string.profile_v2_section_title),
        onDismissRequest = onDismissRequest,
        scrollContent = step != SectionTimesStep.Batch,
    ) {
        DawnSheetBackHandler {
            if (edit == null) false else {
                cancelEdit()
                true
            }
        }
        val reducedMotion = LocalReducedMotion.current
        AnimatedContent(
            targetState = step,
            transitionSpec = {
                DawnMotionTokens.cardStepTransform(
                    forward = targetState != null,
                    reducedMotion = reducedMotion,
                )
            },
            label = "SectionTimeSettingsStep",
        ) { currentStep ->
            if (currentStep == null) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SectionTimeRows(times) { edit = it }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SectionTimesStepContent(currentStep, times, onCancel = cancelEdit) {
                        onSaveTimes(it)
                        edit = null
                    }
                }
            }
        }
    }
}

/** 缺失节次沿用原来的逐小时显示规则，保留既有的 24:00 午夜表示。 */
internal fun displayedSectionTimes(times: List<SectionTime>, count: Int): List<SectionTime> =
    (0 until count).map { index ->
        times.getOrNull(index) ?: SectionTime(
            String.format(Locale.ROOT, "%02d:00", 8 + index),
            String.format(Locale.ROOT, "%02d:00", 9 + index),
        )
    }

/** 复用设置列表行的间距、按压反馈、分割线和交互隔离。 */
@Composable
internal fun SectionTimeRows(
    times: List<SectionTime>,
    enabled: Boolean = true,
    onEdit: (SectionTimesStep) -> Unit,
) {
    FilledTonalButton(
        onClick = { onEdit(SectionTimesStep.Batch) },
        enabled = enabled && times.isNotEmpty(),
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) {
        Icon(Icons.Default.Bolt, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.profile_v2_section_batch))
    }
    PreferenceCategory(title = stringResource(R.string.profile_v2_section_title)) {
        times.forEachIndexed { index, time ->
            SettingRow(
                title = stringResource(R.string.profile_v2_section_number, index + 1),
                description = stringResource(R.string.profile_v2_time_range, time.startTime, time.endTime),
                onClick = if (enabled) { { onEdit(SectionTimesStep.Single(index)) } } else null,
                showArrow = true,
                showDivider = index < times.lastIndex,
            )
        }
    }
}

@Composable
internal fun sectionTimesStepTitle(step: SectionTimesStep): String = when (step) {
    SectionTimesStep.Batch -> stringResource(R.string.profile_v2_section_batch)
    is SectionTimesStep.Single -> stringResource(R.string.profile_v2_section_edit, step.index + 1)
}

/** 批量输入沿用共享校验；单节的两个端点都确认后才替换外层草稿。 */
@Composable
internal fun SectionTimesStepContent(
    step: SectionTimesStep,
    times: List<SectionTime>,
    onCancel: () -> Unit,
    onApply: (List<SectionTime>) -> Unit,
) {
    when (step) {
        SectionTimesStep.Batch -> BatchGenerateTimeContent(
            maxDailySections = times.size,
            onDismissRequest = onCancel,
            timePicker = { initial, cancel, confirm -> DawnInlineTimePicker(initial, cancel, onConfirm = confirm) },
            onConfirm = onApply,
        )
        is SectionTimesStep.Single -> times.getOrNull(step.index)?.let { initial ->
            key(step.index, initial) {
                SectionTimeRangeForm(initial, onCancel) { updated ->
                    onApply(times.toMutableList().apply { this[step.index] = updated })
                }
            }
        }
    }
}

/** 端点选择器仅暂存选中值，字段失焦和退出表单均不会提交。 */
@Composable
private fun SectionTimeRangeForm(initial: SectionTime, onCancel: () -> Unit, onApply: (SectionTime) -> Unit) {
    var start by remember { mutableStateOf(parseSectionTime(initial.startTime)) }
    var end by remember { mutableStateOf(parseSectionTime(initial.endTime)) }
    var preserveNextMidnight by remember { mutableStateOf(initial.endTime == "24:00") }
    var editingStart by remember { mutableStateOf<Boolean?>(null) }
    val cancelEndpoint = { editingStart = null }
    DawnSheetBackHandler {
        if (editingStart == null) false else {
            cancelEndpoint()
            true
        }
    }
    val formatter = remember { DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT) }
    val startLabel = stringResource(R.string.profile_v2_time_start)
    val endLabel = stringResource(R.string.profile_v2_time_end)
    val startText = start.format(formatter)
    val endText = if (preserveNextMidnight) "24:00" else end.format(formatter)
    val reducedMotion = LocalReducedMotion.current
    val activeEndpoint = editingStart
    AnimatedContent(
        targetState = activeEndpoint,
        transitionSpec = {
            DawnMotionTokens.cardStepTransform(
                forward = targetState != null,
                reducedMotion = reducedMotion,
            )
        },
        label = "SectionTimeRangeEndpoint",
    ) { endpoint ->
        if (endpoint != null) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(if (endpoint) startLabel else endLabel, style = MaterialTheme.typography.titleSmall)
                DawnInlineTimePicker(
                    initialTime = if (endpoint) start else end,
                    onDismiss = cancelEndpoint,
                    onConfirm = { time ->
                        if (endpoint) {
                            start = time
                        } else {
                            if (end != time) preserveNextMidnight = false
                            end = time
                        }
                        editingStart = null
                    },
                )
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { editingStart = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.profile_v2_time_edit_value, startLabel, startText))
                }
                OutlinedButton(onClick = { editingStart = false }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.profile_v2_time_edit_value, endLabel, endText))
                }
                val notice = when {
                    preserveNextMidnight || end < start -> R.string.profile_v2_time_overnight
                    end == start -> R.string.profile_v2_time_unconfigured
                    else -> null
                }
                if (notice != null) {
                    Text(stringResource(notice), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                ScheduleFormActions(
                    onCancel = onCancel,
                    confirmLabel = stringResource(R.string.profile_v2_confirm),
                    onConfirm = { onApply(SectionTime(startText, endText)) },
                )
            }
        }
    }
}

/**
 * 时间段编辑弹窗
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimeRangeEditDialog(
    title: String,
    initialStartTime: String,
    initialEndTime: String,
    onDismissRequest: () -> Unit,
    onConfirm: (String, String) -> Unit,
) {
    // 解析 "HH:mm"，兼容旧数据中可读但未补零的时分。
    val formatter = remember { DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT) }
    val (startState, endState) = key(initialStartTime, initialEndTime) {
        val start = parseSectionTime(initialStartTime)
        val end = parseSectionTime(initialEndTime)
        rememberTimePickerState(start.hour, start.minute, is24Hour = true) to
            rememberTimePickerState(end.hour, end.minute, is24Hour = true)
    }
    val start = LocalTime.of(startState.hour, startState.minute)
    val end = LocalTime.of(endState.hour, endState.minute)
    var selectedTab by remember(initialStartTime, initialEndTime) { mutableIntStateOf(0) }
    var editingTab by remember(initialStartTime, initialEndTime) { mutableStateOf<Int?>(null) }
    // 表盘以 00:00 表示午夜，历史结束值 24:00 在结束端未改动时仍表示次日午夜。
    var preserveNextMidnight by remember(initialStartTime, initialEndTime) {
        mutableStateOf(initialEndTime == "24:00")
    }
    val endsAtNextMidnight = preserveNextMidnight && end == LocalTime.MIDNIGHT
    if (preserveNextMidnight && !endsAtNextMidnight) {
        SideEffect { preserveNextMidnight = false }
    }
    val startText = start.format(formatter)
    val endText = if (endsAtNextMidnight) initialEndTime else end.format(formatter)
    val notice = when {
        endsAtNextMidnight || end < start -> R.string.profile_v2_time_overnight
        end == start -> R.string.profile_v2_time_unconfigured
        else -> null
    }
    val labels = listOf(stringResource(R.string.profile_v2_time_start), stringResource(R.string.profile_v2_time_end))
    val reducedMotion = LocalReducedMotion.current

    DawnActionDialog(
        onDismissRequest = onDismissRequest,
        title = title,
        actions = {
            TextButton(onClick = onDismissRequest) { Text(stringResource(R.string.profile_management_cancel)) }
            Button(onClick = { onConfirm(startText, endText) }) {
                Text(stringResource(R.string.profile_v2_confirm))
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // 时间段选择 Tab 按钮
            // 共享胶囊负责减弱动画时的无位移选中态。
            DawnSegmentedControl(
                options = labels,
                selectedIndex = selectedTab,
                labelOf = { it },
                onSelect = { index, _ -> selectedTab = index },
            )
            Text(
                text = stringResource(R.string.profile_v2_time_range, startText, endText),
                style = MaterialTheme.typography.titleMedium.tabularNumbers(),
            )
            AnimatedContent(
                targetState = notice,
                transitionSpec = {
                    DawnMotionTokens.cardMicroFadeTransform(reducedMotion).using(
                        SizeTransform { _, _ -> DawnMotionTokens.cardSizeSpec(reducedMotion) },
                    )
                },
                label = "SectionTimeNotice",
            ) { noticeResource ->
                if (noticeResource != null) {
                    Text(stringResource(noticeResource), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                if (maxWidth >= 280.dp) {
                    // 标准宽度直接显示表盘，正文由 DawnActionDialog 滚动。
                    val type = MaterialTheme.typography
                    val style = type.copy(
                        bodyLarge = type.bodyLarge.tabularNumbers(),
                        displayLarge = type.displayLarge.tabularNumbers(),
                    )
                    MaterialTheme(typography = style) {
                        AnimatedContent(
                            targetState = selectedTab,
                            transitionSpec = { DawnMotionTokens.cardTabTransform(reducedMotion) },
                            label = "TimeRangeEditPicker",
                        ) { tab ->
                            TimePicker(
                                state = if (tab == 0) startState else endState,
                                layoutType = TimePickerLayoutType.Vertical,
                            )
                        }
                    }
                } else {
                    // 正文过窄时使用共享选择器，提供表盘滚动及键盘输入。
                    OutlinedButton(
                        onClick = { editingTab = selectedTab },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) {
                        Text(
                            stringResource(
                                R.string.profile_v2_time_edit_value,
                                labels[selectedTab],
                                if (selectedTab == 0) startText else endText,
                            ),
                            style = MaterialTheme.typography.labelLarge.tabularNumbers(),
                        )
                    }
                }
            }
        }
    }

    // 共享选择器在自己的滚动正文内显示表盘或键盘，确认只更新当前端点的草稿。
    editingTab?.let { index ->
        OptimizedTimePickerDialog(
            initialTime = if (index == 0) start else end,
            onDismiss = { editingTab = null },
        ) { time ->
            val state = if (index == 0) startState else endState
            state.hour = time.hour
            state.minute = time.minute
            editingTab = null
        }
    }
}

private fun parseSectionTime(value: String): LocalTime {
    val hour = value.substringBefore(':').toIntOrNull()?.takeIf { it in 0..23 } ?: 0
    val minute = value.substringAfter(':', "").toIntOrNull()?.takeIf { it in 0..59 } ?: 0
    return LocalTime.of(hour, minute)
}
