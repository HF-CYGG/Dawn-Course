package com.dawncourse.core.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.ui.R
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.dawnCardBorder
import com.dawncourse.core.ui.theme.rememberDawnSurfacePalette
import com.dawncourse.core.ui.theme.tabularNumbers
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.DecimalStyle
import java.util.Locale

/**
 * 整数草稿与允许的闭区间。空值、无法解析或越界时 [value] 为 null，可直接驱动表单错误与提交状态。
 * 调用方保留原始 [text]，因此编辑中可以清空或继续修正，也可用于时段总数等其他数字输入。
 */
data class DawnIntegerInputState(val text: String, val allowedRange: IntRange) {
    /** 只有可解析且在边界内的整数才可提交。 */
    val value: Int? = text.toIntOrNull()?.takeIf { it in allowedRange }

    /** 用于输入框错误状态及提交按钮的启用条件。 */
    val isValid: Boolean get() = value != null
}

/** 批量生成全天作息的独立对话框。 */
@Composable
fun BatchGenerateTimeDialog(
    maxDailySections: Int,
    initialDuration: Int = 45,
    initialBreakDuration: Int = 10,
    initialAmStart: LocalTime = LocalTime.of(8, 0),
    initialPmStartSec: Int = 5,
    initialPmStart: LocalTime = LocalTime.of(14, 0),
    initialEveStartSec: Int = 9,
    initialEveStart: LocalTime = LocalTime.of(19, 0),
    onDismissRequest: () -> Unit,
    onConfirm: (List<SectionTime>) -> Unit,
) {
    BatchGenerateTimeForm(
        maxDailySections, initialDuration, initialBreakDuration, initialAmStart, initialPmStartSec,
        initialPmStart, initialEveStartSec, initialEveStart, onDismissRequest, onConfirm, inDialog = true,
    )
}

/** 供已有节次设置弹窗内嵌的同一表单，沿用原有输入与回调。父级需提供有限高度。 */
@Composable
fun BatchGenerateTimeContent(
    maxDailySections: Int,
    initialDuration: Int = 45,
    initialBreakDuration: Int = 10,
    initialAmStart: LocalTime = LocalTime.of(8, 0),
    initialPmStartSec: Int = 5,
    initialPmStart: LocalTime = LocalTime.of(14, 0),
    initialEveStartSec: Int = 9,
    initialEveStart: LocalTime = LocalTime.of(19, 0),
    onDismissRequest: () -> Unit,
    onConfirm: (List<SectionTime>) -> Unit,
) {
    BatchGenerateTimeForm(
        maxDailySections, initialDuration, initialBreakDuration, initialAmStart, initialPmStartSec,
        initialPmStart, initialEveStartSec, initialEveStart, onDismissRequest, onConfirm, inDialog = false,
    )
}

/** 已有 Sheet 内以同一内容区编辑开始时间，原有批量表单草稿继续由本组件持有。 */
@Composable
fun BatchGenerateTimeContent(
    maxDailySections: Int,
    initialDuration: Int = 45,
    initialBreakDuration: Int = 10,
    initialAmStart: LocalTime = LocalTime.of(8, 0),
    initialPmStartSec: Int = 5,
    initialPmStart: LocalTime = LocalTime.of(14, 0),
    initialEveStartSec: Int = 9,
    initialEveStart: LocalTime = LocalTime.of(19, 0),
    onDismissRequest: () -> Unit,
    timePicker: @Composable (initialTime: LocalTime, onDismiss: () -> Unit, onConfirm: (LocalTime) -> Unit) -> Unit,
    onConfirm: (List<SectionTime>) -> Unit,
) {
    BatchGenerateTimeForm(
        maxDailySections, initialDuration, initialBreakDuration, initialAmStart, initialPmStartSec,
        initialPmStart, initialEveStartSec, initialEveStart, onDismissRequest, onConfirm,
        inDialog = false, timePicker = timePicker,
    )
}

/** 子对话框一次只编辑一个时间节点。 */
private enum class TimeNode { Morning, Afternoon, Evening }

/** 独立弹窗和内嵌页共享草稿、实时校验、摘要及提交数据。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BatchGenerateTimeForm(
    maxDailySections: Int,
    initialDuration: Int,
    initialBreakDuration: Int,
    initialAmStart: LocalTime,
    initialPmStartSec: Int,
    initialPmStart: LocalTime,
    initialEveStartSec: Int,
    initialEveStart: LocalTime,
    onDismissRequest: () -> Unit,
    onConfirm: (List<SectionTime>) -> Unit,
    inDialog: Boolean,
    timePicker: (@Composable (LocalTime, () -> Unit, (LocalTime) -> Unit) -> Unit)? = null,
) {
    // 保持初值用一次的草稿契约。父级重组和切换子选择器均保留当前编辑。
    var durationText by rememberSaveable { mutableStateOf(initialDuration.toString()) }
    var breakText by rememberSaveable { mutableStateOf(initialBreakDuration.toString()) }
    var afternoonText by rememberSaveable { mutableStateOf(initialPmStartSec.toString()) }
    var eveningText by rememberSaveable { mutableStateOf(initialEveStartSec.toString()) }
    var morningStart by rememberSaveable { mutableStateOf(initialAmStart) }
    var afternoonStart by rememberSaveable { mutableStateOf(initialPmStart) }
    var eveningStart by rememberSaveable { mutableStateOf(initialEveStart) }
    var editingNode by rememberSaveable { mutableStateOf<TimeNode?>(null) }

    val duration = DawnIntegerInputState(durationText, 1..Int.MAX_VALUE).value
    val breakTime = DawnIntegerInputState(breakText, 0..Int.MAX_VALUE).value
    val afternoon = resolveBatchStartSection(afternoonText, initialPmStartSec, maxDailySections)
    val evening = resolveBatchStartSection(eveningText, initialEveStartSec, maxDailySections)
    val schedule = remember(maxDailySections, duration, breakTime, morningStart, afternoon, afternoonStart, evening, eveningStart) {
        if (maxDailySections > 0 && duration != null && breakTime != null && afternoon != null && evening != null) {
            generateBatchSectionTimes(
                maxDailySections, duration, breakTime, morningStart, afternoon, afternoonStart, evening, eveningStart,
            )
        } else {
            emptyList()
        }
    }
    val locale = LocalConfiguration.current.locales[0]
    val displayTime = remember(locale) {
        DateTimeFormatter.ofPattern("HH:mm", locale).withDecimalStyle(DecimalStyle.of(locale))
    }
    val title = stringResource(R.string.dawn_batch_title)
    val subtitle = stringResource(R.string.dawn_batch_subtitle)
    val sectionRangeError = stringResource(R.string.dawn_batch_section_range, maxDailySections)
    val invalidMessage = when {
        maxDailySections < 1 -> stringResource(R.string.dawn_batch_count_error)
        duration == null -> stringResource(R.string.dawn_batch_duration_error)
        breakTime == null -> stringResource(R.string.dawn_batch_break_error)
        afternoon == null || evening == null -> sectionRangeError
        else -> null
    }
    val body: @Composable ColumnScope.() -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
            BatchSettingsGroup(stringResource(R.string.dawn_batch_basic)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BatchNumericInput(
                        value = durationText,
                        onValueChange = { durationText = it },
                        label = stringResource(R.string.dawn_batch_duration),
                        isError = duration == null,
                        modifier = Modifier.weight(1f),
                    )
                    BatchNumericInput(
                        value = breakText,
                        onValueChange = { breakText = it },
                        label = stringResource(R.string.dawn_batch_break),
                        isError = breakTime == null,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            BatchSettingsGroup(stringResource(R.string.dawn_batch_nodes)) {
                BatchTimeNode(
                    stringResource(R.string.dawn_batch_morning), morningStart.format(displayTime),
                ) { editingNode = TimeNode.Morning }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    BatchNumericInput(
                        value = afternoonText,
                        onValueChange = { afternoonText = it },
                        label = stringResource(R.string.dawn_batch_afternoon_section),
                        isError = afternoon == null,
                        modifier = Modifier.width(104.dp),
                    )
                    BatchTimeNode(
                        stringResource(R.string.dawn_batch_afternoon), afternoonStart.format(displayTime),
                        enabled = afternoon != null && afternoon in 1..maxDailySections,
                    ) { editingNode = TimeNode.Afternoon }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    BatchNumericInput(
                        value = eveningText,
                        onValueChange = { eveningText = it },
                        label = stringResource(R.string.dawn_batch_evening_section),
                        isError = evening == null,
                        modifier = Modifier.width(104.dp),
                    )
                    BatchTimeNode(
                        stringResource(R.string.dawn_batch_evening), eveningStart.format(displayTime),
                        enabled = evening != null && evening in 1..maxDailySections,
                    ) { editingNode = TimeNode.Evening }
                }
            }
        }
    }
    val footer: @Composable ColumnScope.(Boolean) -> Unit = { enabled ->
        val message = invalidMessage ?: schedule.firstOrNull()?.let { first ->
            stringResource(
                R.string.dawn_batch_summary,
                schedule.size,
                LocalTime.parse(first.startTime).format(displayTime),
                LocalTime.parse(schedule.last().endTime).format(displayTime),
            )
        }
        if (message != null) {
            val scheme = MaterialTheme.colorScheme
            val neutralBackground = rememberDawnSurfacePalette().cardMutedBackground
            val hasError = invalidMessage != null
            val summaryBackground = if (hasError) {
                scheme.errorContainer.copy(alpha = 0.45f).compositeOver(neutralBackground)
            } else {
                neutralBackground
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
                color = summaryBackground,
                contentColor = if (hasError) scheme.onErrorContainer else scheme.onSurface,
                border = if (hasError) dawnCardBorder(scheme.error.copy(alpha = 0.35f)) else null,
            ) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
                    modifier = Modifier.padding(12.dp).semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
        DawnDialogActions(
            actions = listOf(
                DawnDialogAction(stringResource(R.string.dawn_cancel), onDismissRequest, DawnDialogActionKind.Cancel),
                DawnDialogAction(
                    label = stringResource(R.string.dawn_batch_generate),
                    onClick = { if (schedule.isNotEmpty()) onConfirm(schedule) },
                    enabled = schedule.isNotEmpty(),
                ),
            ),
            actionsEnabled = enabled,
        )
    }
    val activeNode = editingNode
    val reduced = LocalReducedMotion.current
    if (inDialog) {
        DawnActionDialog(onDismissRequest, title, subtitle, footer = footer, content = body)
        activeNode?.let { node ->
            val start = when (node) {
                TimeNode.Morning -> morningStart
                TimeNode.Afternoon -> afternoonStart
                TimeNode.Evening -> eveningStart
            }
            val cancel: () -> Unit = { editingNode = null }
            val confirm: (LocalTime) -> Unit = { selected ->
                when (node) {
                    TimeNode.Morning -> morningStart = selected
                    TimeNode.Afternoon -> afternoonStart = selected
                    TimeNode.Evening -> eveningStart = selected
                }
                editingNode = null
            }
            OptimizedTimePickerDialog(initialTime = start, onDismiss = cancel, onConfirm = confirm)
        }
    } else if (timePicker == null) {
        DawnDialogLayout(
            header = { DawnSheetHeader(title, subtitle) },
            footer = footer,
            actions = null,
            modifier = Modifier.imePadding(),
            horizontalInset = 24.dp,
            content = body,
        )
        activeNode?.let { node ->
            val start = when (node) {
                TimeNode.Morning -> morningStart
                TimeNode.Afternoon -> afternoonStart
                TimeNode.Evening -> eveningStart
            }
            val cancel: () -> Unit = { editingNode = null }
            val confirm: (LocalTime) -> Unit = { selected ->
                when (node) {
                    TimeNode.Morning -> morningStart = selected
                    TimeNode.Afternoon -> afternoonStart = selected
                    TimeNode.Evening -> eveningStart = selected
                }
                editingNode = null
            }
            OptimizedTimePickerDialog(initialTime = start, onDismiss = cancel, onConfirm = confirm)
        }
    } else {
        val sheetBack = LocalDawnSheetBackAction.current
        if (activeNode != null) {
            val cancel: () -> Unit = { editingNode = null }
            DisposableEffect(sheetBack, activeNode) {
                sheetBack?.onBack = cancel
                onDispose {
                    if (sheetBack != null && sheetBack.onBack === cancel) sheetBack.onBack = null
                }
            }
        }
        // 内嵌 Sheet 时用统一原位淡入淡出切换表单与时间选择器，退场内容对无障碍不可见。
        AnimatedContent(
            targetState = activeNode,
            transitionSpec = { DawnMotionTokens.cardTabTransform(reduced) },
            label = "batchGenerateTimeContent",
        ) { shownNode ->
            val isCurrent = shownNode == activeNode
            val a11yModifier = if (isCurrent) Modifier else Modifier.semantics { hideFromAccessibility() }
            if (shownNode == null) {
                DawnDialogLayout(
                    header = null,
                    footer = footer,
                    actions = null,
                    modifier = a11yModifier,
                    horizontalInset = 0.dp,
                    content = body,
                )
            } else {
                val start = when (shownNode) {
                    TimeNode.Morning -> morningStart
                    TimeNode.Afternoon -> afternoonStart
                    TimeNode.Evening -> eveningStart
                }
                val cancel: () -> Unit = { if (editingNode == shownNode) editingNode = null }
                val confirm: (LocalTime) -> Unit = { selected ->
                    if (editingNode == shownNode) {
                        when (shownNode) {
                            TimeNode.Morning -> morningStart = selected
                            TimeNode.Afternoon -> afternoonStart = selected
                            TimeNode.Evening -> eveningStart = selected
                        }
                        editingNode = null
                    }
                }
                androidx.compose.foundation.layout.Box(modifier = a11yModifier) {
                    timePicker(start, cancel, confirm)
                }
            }
        }
    }
}

/** 柔和底色作为输入分组，避免在弹窗中再嵌套卡片外框。 */
@Composable
private fun BatchSettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Column(
            modifier = Modifier.fillMaxWidth()
                .background(rememberDawnSurfacePalette().cardMutedBackground, RoundedCornerShape(DawnDesignTokens.RadiusMedium))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }
}

/** 数字输入保留空草稿以支持退格，异常统一由当前字段及固定摘要反馈。 */
@Composable
private fun BatchNumericInput(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    isError: Boolean,
    modifier: Modifier,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { if (it.all(Char::isDigit)) onValueChange(it) },
        label = {
            Text(label, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
        isError = isError,
        modifier = modifier,
        textStyle = MaterialTheme.typography.bodyMedium.tabularNumbers(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        singleLine = true,
        shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
    )
}

/** 时间按钮带上节点名称，换行时仍能理解操作对象。 */
@Composable
private fun BatchTimeNode(label: String, time: String, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(
            stringResource(R.string.dawn_batch_time_node, label, time),
            style = MaterialTheme.typography.labelLarge.tabularNumbers(),
        )
    }
}

/** 小节数课表可继续使用未触及的旧节点初值，生成器会自然跳过该节点。 */
internal fun resolveBatchStartSection(text: String, initial: Int, maxSections: Int): Int? {
    if (initial > maxSections && text == initial.toString()) return initial
    return DawnIntegerInputState(text, 1..maxSections).value
}

/** 按旧优先级计算作息，保留手动节点、LocalTime 跨日和 ASCII HH:mm 存储格式。 */
internal fun generateBatchSectionTimes(
    maxSections: Int,
    duration: Int,
    breakTime: Int,
    morningStart: LocalTime,
    afternoonSection: Int,
    afternoonStart: LocalTime,
    eveningSection: Int,
    eveningStart: LocalTime,
): List<SectionTime> {
    val formatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
    var previousEnd = morningStart
    return (1..maxSections).map { section ->
        val start = when (section) {
            1 -> morningStart
            afternoonSection -> afternoonStart
            eveningSection -> eveningStart
            else -> previousEnd.plusMinutes(breakTime.toLong())
        }
        val end = start.plusMinutes(duration.toLong())
        previousEnd = end
        SectionTime(start.format(formatter), end.format(formatter))
    }
}
