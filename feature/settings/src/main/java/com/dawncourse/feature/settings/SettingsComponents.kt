package com.dawncourse.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForwardIos
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dawncourse.core.ui.components.DawnUnfold
import com.dawncourse.core.ui.components.dawnSettingsClickable
import com.dawncourse.core.ui.components.rememberDawnPressIndication
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.DawnStatusPill
import com.dawncourse.core.ui.theme.rememberDawnSettingsSurfacePalette
import com.dawncourse.core.ui.theme.tabularNumbers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.roundToInt

/** 设置壳提供当前访问的交互资格。独立弹窗和其他调用方沿用原有交互。 */
internal val LocalSettingsPageInteraction = staticCompositionLocalOf<() -> Boolean> { { true } }

/** 弹窗内的柔色分组保留标题和正文间距，避免重复外描边。 */
@Composable
internal fun SettingsDialogSection(
    title: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
        color = rememberDawnSettingsSurfacePalette().block,
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (title != null) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium.tabularNumbers(),
                    modifier = Modifier.semantics { heading() },
                )
            }
            content()
        }
    }
}

/** 将同组设置置于一张标准表面卡片内。 */
@Composable
fun PreferenceCategory(
    title: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    val surfaces = rememberDawnSettingsSurfacePalette()
    val group = remember { PreferenceGroupPlacement() }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp).semantics { heading() },
        )
        Surface(
            shape = RoundedCornerShape(DawnDesignTokens.RadiusListGroup),
            color = surfaces.card,
            contentColor = surfaces.onSurface,
        ) {
            CompositionLocalProvider(LocalPreferenceGroup provides group) {
                Column(
                    modifier = Modifier.fillMaxWidth().onGloballyPositioned {
                        group.end = it.positionInRoot().y.roundToInt() + it.size.height
                    },
                    content = content,
                )
            }
        }
    }
}

/** 通用设置行，保留既有操作插槽和尾随内容。 */
@Composable
fun SettingRow(
    title: String,
    description: String? = null,
    icon: @Composable (() -> Unit)? = null,
    action: @Composable (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    showArrow: Boolean = false,
    showDivider: Boolean = false,
    content: @Composable ColumnScope.() -> Unit = {},
) = SettingRow(
    title = title,
    description = description,
    icon = icon,
    action = action,
    onClick = onClick,
    showArrow = showArrow,
    showDivider = showDivider,
    enabled = true,
    content = content,
)

/** 提供禁用状态，同时保留既有参数顺序和正文插槽的重载。 */
@Composable
fun SettingRow(
    title: String,
    description: String? = null,
    icon: @Composable (() -> Unit)? = null,
    action: @Composable (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    showArrow: Boolean = false,
    showDivider: Boolean = false,
    enabled: Boolean,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    PreferenceRow(
        title = title,
        description = description,
        icon = icon,
        action = action,
        onClick = onClick,
        showArrow = showArrow,
        showDivider = showDivider,
        enabled = enabled,
        content = content,
    )
}

internal enum class SettingsIconTone { Timetable, Appearance, Notification, Data, About }

/** 设置首页的尾值或状态与分类名称共用一行。 */
@Composable
internal fun SettingsCategoryEntryRow(
    title: String,
    value: String? = null,
    icon: @Composable () -> Unit,
    tone: SettingsIconTone,
    onClick: () -> Unit,
    showDivider: Boolean = false,
    status: (@Composable () -> Unit)? = null,
) {
    PreferenceRow(
        title = title,
        icon = icon,
        iconTone = tone,
        action = status,
        trailingValue = value,
        onClick = onClick,
        showArrow = true,
        showDivider = showDivider,
    )
}

/** 危险操作只提供进入确认弹窗的入口。 */
@Composable
internal fun SettingsDangerRow(
    title: String,
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
) {
    PreferenceRow(
        title = title,
        icon = icon,
        onClick = onClick,
        showArrow = true,
        destructive = true,
    )
}

private val rowInset = 16.dp
private val glyphPlateSize = 30.dp
private val glyphGap = 12.dp

private class PreferenceRowPlacement {
    var top by mutableIntStateOf(Int.MIN_VALUE)
    var end by mutableIntStateOf(Int.MIN_VALUE)
    var pressed by mutableStateOf(false)
}

private class PreferenceGroupPlacement {
    var end by mutableIntStateOf(Int.MIN_VALUE)
    val pressedRows = mutableStateListOf<PreferenceRowPlacement>()
}

private val LocalPreferenceGroup = staticCompositionLocalOf<PreferenceGroupPlacement?> { null }

/** 相邻关系以实际布局边缘为准，支持可折叠内容、无图标行及混合分组。 */
private fun Modifier.preferenceDivider(
    row: PreferenceRowPlacement,
    group: PreferenceGroupPlacement?,
    startInset: Dp,
    color: Color,
): Modifier = onGloballyPositioned {
    row.top = it.positionInRoot().y.roundToInt()
    row.end = row.top + it.size.height
}.drawWithContent {
    drawContent()
    val adjacentPressed = group?.pressedRows?.any { it !== row && abs(it.top - row.end) <= 1 } == true
    val lastInGroup = group != null && abs(group.end - row.end) <= 1
    if (row.pressed || adjacentPressed || lastInGroup) return@drawWithContent

    val stroke = DawnDesignTokens.ListHairline.roundToPx().coerceAtLeast(1).toFloat()
    val start = startInset.roundToPx().toFloat()
    val end = rowInset.roundToPx().toFloat()
    if (size.width <= start + end) return@drawWithContent
    val left = if (layoutDirection == LayoutDirection.Ltr) start else end
    val right = size.width - if (layoutDirection == LayoutDirection.Ltr) end else start
    val y = size.height - stroke / 2f
    drawLine(color, Offset(left, y), Offset(right, y), strokeWidth = stroke)
}

@Composable
private fun PreferenceRow(
    title: String,
    description: String? = null,
    icon: @Composable (() -> Unit)? = null,
    action: @Composable (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    showArrow: Boolean = false,
    showDivider: Boolean = false,
    destructive: Boolean = false,
    enabled: Boolean = true,
    trailingValue: String? = null,
    checked: Boolean? = null,
    iconTone: SettingsIconTone? = null,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    val surfaces = rememberDawnSettingsSurfacePalette()
    val group = LocalPreferenceGroup.current
    val canInteract = LocalSettingsPageInteraction.current
    val row = remember { PreferenceRowPlacement() }
    val onPressed: (Boolean) -> Unit = { pressed ->
        row.pressed = pressed
        if (pressed) group?.pressedRows?.add(row) else group?.pressedRows?.remove(row)
    }
    DisposableEffect(group, row) {
        onDispose { group?.pressedRows?.remove(row) }
    }
    val divider = if (showDivider) {
        val indent = if (icon == null) rowInset else rowInset + glyphPlateSize + glyphGap
        Modifier.preferenceDivider(row, group, indent, surfaces.divider)
    } else if (group != null && onClick != null) {
        Modifier.onGloballyPositioned { row.top = it.positionInRoot().y.roundToInt() }
    } else {
        Modifier
    }
    val input = when {
        onClick == null -> Modifier
        checked != null -> {
            val haptic = LocalHapticFeedback.current
            Modifier.toggleable(
                value = checked,
                enabled = enabled && canInteract(),
                role = Role.Switch,
                interactionSource = null,
                indication = rememberDawnPressIndication(onPressedChange = onPressed),
                onValueChange = {
                    if (enabled && canInteract()) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onClick()
                    }
                },
            )
        }
        else -> Modifier.dawnSettingsClickable(
            enabled = enabled && canInteract(),
            onPressedChange = onPressed,
            onClick = { if (enabled && canInteract()) onClick() },
        )
    }

    Column(Modifier.fillMaxWidth().then(divider)) {
        Row(
            modifier = Modifier.fillMaxWidth().then(input)
                .heightIn(min = if (description.isNullOrBlank()) 53.dp else 62.dp)
                .padding(horizontal = rowInset, vertical = if (description.isNullOrBlank()) 10.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(glyphGap),
        ) {
            if (icon != null) {
                SettingsGlyphPlate(tone = iconTone, destructive = destructive, icon = icon)
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = if (destructive) scheme.error else surfaces.onSurface,
                )
                if (!description.isNullOrBlank()) {
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
            if (!trailingValue.isNullOrBlank()) {
                Column(
                    modifier = Modifier.widthIn(max = 112.dp),
                    horizontalAlignment = Alignment.End,
                ) {
                    Text(
                        text = trailingValue,
                        style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    action?.invoke()
                }
            } else {
                action?.invoke()
            }
            if (showArrow) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowForwardIos,
                    contentDescription = null,
                    modifier = Modifier.size(12.dp),
                    tint = if (destructive) scheme.error else scheme.onSurfaceVariant,
                )
            }
        }
        content()
    }
}

@Composable
private fun SettingsGlyphPlate(tone: SettingsIconTone?, destructive: Boolean, icon: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.surface.luminance() < 0.5f
    val (background, foreground) = when {
        destructive -> scheme.errorContainer to scheme.onErrorContainer
        tone == SettingsIconTone.Timetable -> scheme.primaryContainer to scheme.onPrimaryContainer
        tone == SettingsIconTone.Appearance -> scheme.tertiaryContainer to scheme.onTertiaryContainer
        tone == SettingsIconTone.Notification && dark -> Color(0xFF473505) to Color(0xFFFFDA7E)
        tone == SettingsIconTone.Notification -> Color(0xFFFFE7AD) to Color(0xFF543A00)
        tone == SettingsIconTone.Data && dark -> Color(0xFF153C33) to Color(0xFF9CE0CC)
        tone == SettingsIconTone.Data -> Color(0xFFD3F2E7) to Color(0xFF135247)
        tone == SettingsIconTone.About -> scheme.secondaryContainer to scheme.onSecondaryContainer
        else -> rememberDawnSettingsSurfacePalette().inset to scheme.onSurfaceVariant
    }
    Surface(
        modifier = Modifier.size(glyphPlateSize),
        shape = RoundedCornerShape(8.dp),
        color = background,
        contentColor = foreground,
    ) {
        Box(contentAlignment = Alignment.Center) { Box(Modifier.size(20.dp)) { icon() } }
    }
}

/** 用文字和颜色共同表达健康状态。 */
@Composable
internal fun SettingsHealthPill(available: Boolean, checkLabel: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.5f
    val warningContainer = if (dark) Color(0xFF4C3608) else Color(0xFFFFE5AA)
    val warningContent = if (dark) Color(0xFFFFDEA0) else Color(0xFF523800)
    DawnStatusPill(
        text = stringResource(
            when {
                available -> R.string.settings_status_available
                checkLabel -> R.string.settings_status_check
                else -> R.string.settings_status_limited
            },
        ),
        containerColor = if (available) scheme.secondaryContainer else warningContainer,
        contentColor = if (available) scheme.onSecondaryContainer else warningContent,
    )
}

/** 条件内容整块展开，退出时保持自然高度并裁切。 */
@Composable
internal fun SettingsExpandable(visible: Boolean, content: @Composable () -> Unit) {
    val parentCanInteract = LocalSettingsPageInteraction.current
    val expanded by rememberUpdatedState(visible)
    val canInteract = remember(parentCanInteract) { { expanded && parentCanInteract() } }
    DawnUnfold(expanded = visible) {
        SettingsInteractionBoundary(active = canInteract()) {
            CompositionLocalProvider(LocalSettingsPageInteraction provides canInteract, content = content)
        }
    }
}

/** 全行与开关共用一个可访问的切换目标。 */
@Composable
fun SwitchSetting(
    title: String,
    description: String? = null,
    icon: @Composable (() -> Unit)? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    showDivider: Boolean = false,
) {
    PreferenceRow(
        title = title,
        description = description,
        icon = icon,
        action = { Switch(checked = checked, onCheckedChange = null) },
        onClick = { onCheckedChange(!checked) },
        checked = checked,
        showDivider = showDivider,
    )
}

/** 基础滑杆保留现有的实时更新契约。 */
@Composable
fun SliderSetting(
    title: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int = 0,
    valueText: String,
    description: String? = null,
    showDivider: Boolean = false,
) {
    SettingsSlider(title, value, onValueChange, valueRange, steps, valueText, description, showDivider)
}

/** 滑杆、标签和预览共用手势草稿及等待回读的提交值。 */
@Stable
internal class SettingsSliderDraft(private val wholeNumbers: Boolean) {
    private class Submission(val value: Float) {
        var saved by mutableStateOf(false)
    }

    private var gestureValue by mutableStateOf<Float?>(null)
    private var submission by mutableStateOf<Submission?>(null)

    fun displayedValue(persisted: Float): Float = gestureValue ?: submission?.value ?: persisted

    fun preview(value: Float) {
        gestureValue = if (wholeNumbers) value.roundToInt().toFloat() else value
    }

    fun cancelGesture() {
        gestureValue = null
    }

    fun submit(save: (Float, (Boolean) -> Unit) -> Unit) {
        val next = Submission(gestureValue ?: return)
        submission = next
        gestureValue = null
        save(next.value) { saved ->
            if (submission === next) {
                if (saved) next.saved = true else submission = null
            }
        }
    }

    @Composable
    fun ObservePersistedValue(readValue: () -> Float) {
        val latestReadValue by rememberUpdatedState(readValue)
        val confirmed = submission?.takeIf { it.saved }
        LaunchedEffect(confirmed) {
            if (confirmed != null) {
                // 同值立即结束。外部重置可能覆盖本次值并使 Settings 流跳过它，此时回到真实值。
                withTimeoutOrNull(5_000L) {
                    snapshotFlow { latestReadValue() }.first { it == confirmed.value }
                }
                if (submission === confirmed) submission = null
            }
        }
    }
}

/** 拖动同步预览，完成手势后提交一次设置值。 */
@Composable
internal fun SmoothSliderSetting(
    title: String,
    value: Float,
    draft: SettingsSliderDraft,
    onSave: (Float, (Boolean) -> Unit) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    valueText: (Float) -> String,
    description: String? = null,
    showDivider: Boolean = false,
    steps: Int = 0,
) {
    val sliderValue = draft.displayedValue(value)
    val interactionSource = remember(draft) {
        val source = MutableInteractionSource()
        // Compose Slider 取消拖动后仍执行结束回调，在同步转发取消时先清除手势草稿。
        object : MutableInteractionSource by source {
            override suspend fun emit(interaction: Interaction) {
                if (interaction is DragInteraction.Cancel) draft.cancelGesture()
                source.emit(interaction)
            }

            override fun tryEmit(interaction: Interaction): Boolean {
                if (interaction is DragInteraction.Cancel) draft.cancelGesture()
                return source.tryEmit(interaction)
            }
        }
    }
    DisposableEffect(draft) { onDispose { draft.cancelGesture() } }
    SettingsSlider(
        title = title,
        value = sliderValue,
        onValueChange = draft::preview,
        valueRange = valueRange,
        steps = steps,
        valueText = valueText(sliderValue),
        description = description,
        showDivider = showDivider,
        onValueChangeFinished = { draft.submit(onSave) },
        interactionSource = interactionSource,
        valueTextBounds = listOf(valueText(valueRange.start), valueText(valueRange.endInclusive)).distinct(),
    )
}

@Composable
private fun SettingsSlider(
    title: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    valueText: String,
    description: String?,
    showDivider: Boolean,
    onValueChangeFinished: (() -> Unit)? = null,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    valueTextBounds: List<String> = emptyList(),
) {
    val canInteract = LocalSettingsPageInteraction.current
    val haptic = LocalHapticFeedback.current
    val group = LocalPreferenceGroup.current
    val row = remember { PreferenceRowPlacement() }
    val divider = if (showDivider) {
        Modifier.preferenceDivider(row, group, rowInset, rememberDawnSettingsSurfacePalette().divider)
    } else {
        Modifier
    }
    Column(modifier = Modifier.fillMaxWidth().then(divider).padding(horizontal = rowInset, vertical = 8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            val valueStyle = MaterialTheme.typography.bodyMedium.tabularNumbers()
            Box(contentAlignment = Alignment.CenterEnd) {
                valueTextBounds.forEach { boundary ->
                    Text(
                        text = boundary,
                        style = valueStyle,
                        modifier = Modifier.alpha(0f).clearAndSetSemantics { hideFromAccessibility() },
                    )
                }
                Text(valueText, style = valueStyle, color = MaterialTheme.colorScheme.primary)
            }
        }
        if (description != null) {
            Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Slider(
            value = value,
            enabled = canInteract(),
            onValueChange = { next ->
                if (canInteract()) {
                    if (steps > 0 && next != value) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onValueChange(next)
                }
            },
            onValueChangeFinished = onValueChangeFinished?.let { finish ->
                { if (canInteract()) finish() }
            },
            valueRange = valueRange,
            steps = steps,
            interactionSource = interactionSource,
            modifier = Modifier.semantics { contentDescription = title },
        )
    }
}

/** 检查更新入口及当前版本。 */
@Composable
fun UpdateSettingItem(
    currentVersion: String,
    onCheckUpdate: () -> Unit,
) {
    SettingRow(
        title = stringResource(R.string.settings_check_update),
        description = stringResource(R.string.settings_current_version, currentVersion),
        icon = { Icon(Icons.Outlined.SystemUpdate, contentDescription = null) },
        onClick = onCheckUpdate,
        showArrow = true,
    )
}


/**
 * 平滑滑杆设置项（滑动结束后回调）
 */
@Composable
fun SmoothSliderSetting(
    title: String,
    value: Float,
    onValueChangeFinished: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    valueText: (Float) -> String,
    description: String? = null,
    showDivider: Boolean = false
) {
    var sliderValue by remember(value) { mutableFloatStateOf(value) }
    
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge
            )
            Text(
                text = valueText(sliderValue),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }
        if (description != null) {
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Slider(
            value = sliderValue,
            onValueChange = { sliderValue = it },
            onValueChangeFinished = { onValueChangeFinished(sliderValue) },
            valueRange = valueRange
        )
        if (showDivider) {
            HorizontalDivider()
        }
    }
}
