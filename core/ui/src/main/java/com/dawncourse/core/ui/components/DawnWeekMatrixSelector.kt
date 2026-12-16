package com.dawncourse.core.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dawncourse.core.ui.R
import com.dawncourse.core.ui.theme.pressScale
import com.dawncourse.core.ui.theme.rememberDawnSurfacePalette
import com.dawncourse.core.ui.theme.tabularNumbers
import java.text.NumberFormat

/**
 * 受控周次多选矩阵，周次从 1 开始。可嵌入调用方滚动容器。
 *
 * [visibleWeeks] 为 null 时展示整个学期。[selectableWeeks] 为 null 时全部可见周均可编辑。
 * [highlightedWeeks] 仅作提示。快捷操作替换可编辑周次的选择，保留不可编辑周次。
 * [showQuickFilters] 可用于调用方已经提供周次操作的布局。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DawnWeekMatrixSelector(
    totalWeeks: Int,
    selectedWeeks: Set<Int>,
    onSelectionChange: (Set<Int>) -> Unit,
    modifier: Modifier = Modifier,
    selectableWeeks: Set<Int>? = null,
    highlightedWeeks: Set<Int> = emptySet(),
    showQuickFilters: Boolean = true,
    visibleWeeks: Set<Int>? = null,
) {
    val termWeeks = 1..totalWeeks
    val shown = visibleWeeks?.filter { it in termWeeks }?.sorted() ?: termWeeks.toList()
    val editable = shown.filterTo(mutableSetOf()) { selectableWeeks == null || it in selectableWeeks }
    val columns = if (totalWeeks > 20) 6 else 5
    val feedback = LocalHapticFeedback.current
    val locale = LocalConfiguration.current.locales[0]
    val numberFormat = remember(locale) { NumberFormat.getIntegerInstance(locale) }

    // 外部状态仍是唯一数据源，快捷选择与单格操作共用同一个提交入口。
    val submit: (Set<Int>) -> Unit = { weeks ->
        if (weeks != selectedWeeks) {
            feedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onSelectionChange(weeks)
        }
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (showQuickFilters && shown.isNotEmpty()) {
            val odd = editable.filterTo(mutableSetOf()) { it % 2 == 1 }
            val even = editable - odd
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WeekFilterChip(
                    R.string.dawn_week_all, editable, selectedWeeks, editable, submit, isAllFilter = true,
                )
                WeekFilterChip(R.string.dawn_week_odd, editable, selectedWeeks, odd, submit)
                WeekFilterChip(R.string.dawn_week_even, editable, selectedWeeks, even, submit)
            }
        }
        // 尾行占位保持每一列宽度一致，稳定周次键保留格子自己的交互状态。
        shown.chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { week ->
                    key(week) {
                        val selected = week in selectedWeeks
                        DawnWeekCell(
                            label = numberFormat.format(week),
                            selected = selected,
                            enabled = week in editable,
                            highlighted = week in highlightedWeeks,
                            modifier = Modifier.weight(1f),
                            onSelectedChange = { checked ->
                                submit(if (checked) selectedWeeks + week else selectedWeeks - week)
                            },
                        )
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** 再次点击已选的快捷项可清空可编辑周次。 */
@Composable
private fun WeekFilterChip(
    label: Int,
    editable: Set<Int>,
    selection: Set<Int>,
    target: Set<Int>,
    onSelectionChange: (Set<Int>) -> Unit,
    isAllFilter: Boolean = false,
) {
    val filter = resolveWeekFilter(editable, selection, target, isAllFilter)
    FilterChip(
        selected = filter.isSelected,
        onClick = { onSelectionChange(filter.selectionOnClick) },
        enabled = filter.isEnabled,
        label = { Text(stringResource(label)) },
    )
}

/** 快捷项的可用状态、高亮状态及点击后提交的完整周次。 */
internal data class WeekFilterSelection(
    val isEnabled: Boolean,
    val isSelected: Boolean,
    val selectionOnClick: Set<Int>,
)

/** 以可编辑集合判断精确匹配，保留所有未展示、越界或锁定的已选周次。 */
internal fun resolveWeekFilter(
    editable: Set<Int>,
    selection: Set<Int>,
    target: Set<Int>,
    isAllFilter: Boolean = false,
): WeekFilterSelection {
    // 只有一组奇偶周时，由「全选」承担相同操作，禁用重复入口。
    if (target.isEmpty() || (!isAllFilter && target == editable)) {
        return WeekFilterSelection(isEnabled = false, isSelected = false, selectionOnClick = selection)
    }

    val isSelected = selection.intersect(editable) == target
    val lockedSelection = selection - editable
    return WeekFilterSelection(
        isEnabled = true,
        isSelected = isSelected,
        selectionOnClick = if (isSelected) lockedSelection else lockedSelection + target,
    )
}

/** 周次格用复选语义汇报状态，独立显示提示边框和角点。 */
@Composable
private fun DawnWeekCell(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    highlighted: Boolean,
    modifier: Modifier,
    onSelectedChange: (Boolean) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val background = when {
        !enabled -> scheme.surfaceContainerLow.copy(alpha = 0.45f)
        selected -> scheme.primary
        else -> scheme.surfaceContainerHigh
    }
    val foreground = when {
        !enabled -> scheme.onSurface.copy(alpha = 0.38f)
        selected -> scheme.onPrimary
        else -> scheme.onSurface
    }
    val outline = rememberDawnSurfacePalette().cardBorder
    val description = stringResource(
        if (highlighted) R.string.dawn_week_highlighted else R.string.dawn_week_number,
        label,
    )
    Box(
        modifier = modifier.heightIn(min = 48.dp)
            .pressScale(interactionSource, enabled = enabled, pressedScale = 0.94f)
            .clip(shape)
            .background(background)
            .border(
                width = if (highlighted) 1.5.dp else 0.75.dp,
                color = if (highlighted) scheme.primary else outline,
                shape = shape,
            )
            .semantics { contentDescription = description }
            .toggleable(
                value = selected,
                enabled = enabled,
                role = Role.Checkbox,
                interactionSource = interactionSource,
                indication = ripple(),
                onValueChange = onSelectedChange,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge.tabularNumbers(),
            color = foreground,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            modifier = Modifier.padding(vertical = 8.dp),
        )
        if (highlighted) {
            Box(
                Modifier.align(Alignment.TopStart).padding(5.dp).size(5.dp)
                    .background(if (selected && enabled) scheme.onPrimary else scheme.primary, CircleShape),
            )
        }
    }
}
