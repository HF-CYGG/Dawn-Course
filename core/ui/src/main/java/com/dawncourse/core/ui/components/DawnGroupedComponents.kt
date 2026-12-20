package com.dawncourse.core.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForwardIos
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dawncourse.core.ui.R
import com.dawncourse.core.ui.feedback.FeedbackIcon
import com.dawncourse.core.ui.feedback.FeedbackKind
import com.dawncourse.core.ui.feedback.feedbackAccent
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.DawnFeedbackTokens
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.rememberDawnSettingsSurfacePalette
import com.dawncourse.core.ui.theme.tabularNumbers

/** 图标底板和业务状态使用的色调。 */
enum class DawnGlyphTone { Primary, Secondary, Tertiary, Amber, Teal, Danger, Neutral }

/** 配对的容器色与前景色，可直接用于状态胶囊和自定义 Surface。 */
@Immutable
data class DawnToneColors(val containerColor: Color, val contentColor: Color)

/** 共享的深浅主题语义色。中性状态使用块级表面，图标底板使用内嵌表面。 */
@Composable
fun dawnGlyphColors(tone: DawnGlyphTone): DawnToneColors {
    val scheme = MaterialTheme.colorScheme
    if (LocalDawnToolsAppearance.current) {
        val dark = scheme.background.luminance() < 0.5f
        val surfaces = rememberDawnSettingsSurfacePalette()
        return when (tone) {
            DawnGlyphTone.Primary -> if (dark) DawnToneColors(Color(0xFF1F3B57), Color(0xFF9ACBFF))
            else DawnToneColors(scheme.primaryContainer, scheme.onPrimaryContainer)
            DawnGlyphTone.Teal -> if (dark) DawnToneColors(Color(0xFF153C33), Color(0xFF8BE0C6))
            else DawnToneColors(Color(0xFFD3F2E7), Color(0xFF135247))
            DawnGlyphTone.Amber -> if (dark) DawnToneColors(Color(0xFF473505), Color(0xFFFFDA7E))
            else DawnToneColors(Color(0xFFFFE7AD), Color(0xFF543A00))
            DawnGlyphTone.Tertiary -> if (dark) DawnToneColors(Color(0xFF2B2D4E), Color(0xFFC4C9FF))
            else DawnToneColors(Color(0xFFE4E6FF), Color(0xFF2F356E))
            DawnGlyphTone.Secondary -> if (dark) DawnToneColors(Color(0xFF263544), Color(0xFFB7D0E8))
            else DawnToneColors(Color(0xFFDCE8F4), Color(0xFF23394D))
            DawnGlyphTone.Danger -> if (dark) DawnToneColors(Color(0xFF4A2024), Color(0xFFFFB4AB))
            else DawnToneColors(Color(0xFFFFDAD6), Color(0xFF8C1D18))
            DawnGlyphTone.Neutral ->
                DawnToneColors(if (dark) surfaces.inset else surfaces.block, scheme.onSurfaceVariant)
        }
    }
    return when (tone) {
        DawnGlyphTone.Primary -> DawnToneColors(scheme.primaryContainer, scheme.onPrimaryContainer)
        DawnGlyphTone.Secondary, DawnGlyphTone.Teal ->
            DawnToneColors(scheme.secondaryContainer, scheme.onSecondaryContainer)
        DawnGlyphTone.Tertiary -> DawnToneColors(scheme.tertiaryContainer, scheme.onTertiaryContainer)
        DawnGlyphTone.Amber -> if (scheme.background.luminance() < 0.5f) {
            DawnToneColors(Color(0xFF4C3608), Color(0xFFFFDEA0))
        } else {
            DawnToneColors(Color(0xFFFFE5AA), Color(0xFF523800))
        }
        DawnGlyphTone.Danger -> DawnToneColors(scheme.errorContainer, scheme.onErrorContainer)
        DawnGlyphTone.Neutral ->
            DawnToneColors(rememberDawnSettingsSurfacePalette().block, scheme.onSurfaceVariant)
    }
}

/** 健康检查、行内消息和对应状态胶囊共用同一配对色。 */
@Composable
fun dawnHealthColors(tone: DawnHealthTone): DawnToneColors = dawnGlyphColors(tone.glyphTone)

/** 健康状态复用相同的语义色调。 */
internal val DawnHealthTone.glyphTone: DawnGlyphTone
    get() = when (this) {
        DawnHealthTone.READY -> DawnGlyphTone.Teal
        DawnHealthTone.ATTENTION -> DawnGlyphTone.Amber
        DawnHealthTone.BLOCKED -> DawnGlyphTone.Danger
    }

/** 装饰图标随底板尺寸缩放，可用于列表行或独立空状态。 */
@Composable
fun DawnGlyphPlate(
    icon: ImageVector,
    tone: DawnGlyphTone = DawnGlyphTone.Neutral,
    size: Dp = 32.dp,
    modifier: Modifier = Modifier,
) {
    val colors = dawnGlyphColors(tone)
    val tools = LocalDawnToolsAppearance.current
    val reduced = LocalReducedMotion.current
    val plateColor = if (!tools && tone == DawnGlyphTone.Neutral) {
        rememberDawnSettingsSurfacePalette().inset
    } else {
        colors.containerColor
    }
    val radius = (size * 0.29f).coerceIn(9.dp, 16.dp)
    val iconSize = (size * 0.5f + 2.dp).coerceAtMost(28.dp).coerceAtMost(size)
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val rim = if (tools) BorderStroke(
        0.5.dp,
        if (dark) Color.White.copy(alpha = 0.08f) else Color.Black.copy(alpha = 0.04f),
    ) else null
    // 移除动效时直接使用目标色，即使当前过渡尚未结束。
    val background = if (!reduced) animateColorAsState(
        plateColor, DawnMotionTokens.quickColorTween(false), label = "glyphPlateContainer",
    ).value else plateColor
    val foreground = if (!reduced) animateColorAsState(
        colors.contentColor, DawnMotionTokens.quickColorTween(false), label = "glyphPlateContent",
    ).value else colors.contentColor
    Surface(
        modifier = modifier.size(size),
        shape = RoundedCornerShape(radius),
        color = background,
        contentColor = foreground,
        border = rim,
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (!reduced) {
                AnimatedContent(
                    targetState = icon,
                    transitionSpec = { DawnMotionTokens.cardMicroFadeTransform(false) },
                    label = "glyphPlateIcon",
                ) { current ->
                    Icon(current, contentDescription = null, modifier = Modifier.size(iconSize))
                }
            } else {
                Icon(icon, contentDescription = null, modifier = Modifier.size(iconSize))
            }
        }
    }
}

/** 外标题与无描边卡片共享一个宽度，正文可按列表或表单设置内边距。 */
@Composable
fun DawnGroupCard(
    title: String? = null,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val surfaces = rememberDawnSettingsSurfacePalette()
    val supporting = MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (title != null || subtitle != null || trailing != null) {
            BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                val trailingWidth = maxWidth * 0.4f
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (title != null) {
                            Text(
                                title, modifier = Modifier.semantics { heading() }, color = supporting,
                                style = MaterialTheme.typography.labelLarge.tabularNumbers().copy(
                                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                                ),
                            )
                        }
                        if (subtitle != null) {
                            Text(subtitle, color = supporting, style = MaterialTheme.typography.labelMedium.tabularNumbers())
                        }
                    }
                    if (trailing != null) Box(Modifier.widthIn(max = trailingWidth)) { trailing() }
                }
            }
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(DawnDesignTokens.RadiusListGroup),
            color = surfaces.card,
            contentColor = surfaces.onSurface,
        ) {
            DawnGroupContent(contentPadding, content)
        }
    }
}

/** 分组内文字、图标和值可混排，点击行共用设置页的静默按压反馈。 */
@Composable
fun DawnListRow(
    title: String,
    subtitle: String? = null,
    icon: ImageVector? = null,
    iconTone: DawnGlyphTone = DawnGlyphTone.Neutral,
    trailingValue: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    showArrow: Boolean = false,
    showDivider: Boolean = false,
    destructive: Boolean = false,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    glyphSize: Dp = 32.dp,
) {
    val pressSource = rememberDawnGroupPressSource(enabled && onClick != null)
    val click = if (onClick != null) {
        Modifier.dawnSettingsClickable(onClick, enabled, interactionSource = pressSource)
    } else Modifier
    DawnRowLayout(
        title, subtitle, icon, iconTone, showDivider, destructive, enabled, modifier, click,
        glyphSize = glyphSize, pressSource = pressSource,
    ) {
        if (trailingValue != null || trailing != null || showArrow) {
            val color = MaterialTheme.colorScheme.onSurfaceVariant
            Column(
                Modifier.padding(start = 8.dp),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (trailingValue != null) {
                        Text(
                            trailingValue, modifier = Modifier.weight(1f, fill = false),
                            style = MaterialTheme.typography.labelMedium.tabularNumbers(),
                            color = if (enabled) color else color.copy(alpha = 0.38f),
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (trailingValue == null && trailing != null) {
                        Box(Modifier.weight(1f, fill = false)) { trailing() }
                    }
                    if (showArrow) {
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowForwardIos, contentDescription = null,
                            modifier = Modifier.size(12.dp), tint = if (enabled) color else color.copy(alpha = 0.38f),
                        )
                    }
                }
                if (trailingValue != null) trailing?.invoke()
            }
        }
    }
}

/** 原生 Material 开关，按工具作用域切换配色；空回调时由外层行承载语义。 */
@Composable
fun DawnSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (!LocalDawnToolsAppearance.current) {
        Switch(checked = checked, onCheckedChange = onCheckedChange, modifier = modifier, enabled = enabled)
        return
    }
    val scheme = MaterialTheme.colorScheme
    val surfaces = rememberDawnSettingsSurfacePalette()
    val dark = scheme.background.luminance() < 0.5f
    val offTrack = if (dark) surfaces.inset else Color(0xFFDCE0E6)
    val offThumb = if (dark) Color(0xFFD6DAE2) else Color.White
    val colors = SwitchDefaults.colors(
        checkedTrackColor = scheme.primary,
        checkedThumbColor = scheme.onPrimary,
        checkedBorderColor = Color.Transparent,
        uncheckedTrackColor = offTrack,
        uncheckedThumbColor = offThumb,
        uncheckedBorderColor = Color.Transparent,
        disabledCheckedBorderColor = Color.Transparent,
        disabledUncheckedBorderColor = Color.Transparent,
    )
    // 被动开关随整行更新，减动时重置原生图形，行本身的焦点与语义继续保留。
    val snapVisual = LocalReducedMotion.current && onCheckedChange == null
    key(if (snapVisual) checked else Unit) {
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = modifier,
            enabled = enabled,
            colors = colors,
        )
    }
}

/** 整行提供唯一的开关语义和触觉反馈，尾部开关仅显示状态。 */
@Composable
fun DawnSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null,
    icon: ImageVector? = null,
    iconTone: DawnGlyphTone = DawnGlyphTone.Neutral,
    showDivider: Boolean = false,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val feedback = LocalHapticFeedback.current
    val pressSource = rememberDawnGroupPressSource(enabled)
    val toggle = Modifier.toggleable(
        value = checked, enabled = enabled, role = Role.Switch,
        interactionSource = pressSource, indication = rememberDawnPressIndication(),
        onValueChange = {
            feedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onCheckedChange(it)
        },
    )
    DawnRowLayout(
        title, subtitle, icon, iconTone, showDivider, false, enabled, modifier, toggle,
        pressSource = pressSource,
    ) {
        Box(Modifier.padding(start = 8.dp)) {
            DawnSwitch(checked = checked, onCheckedChange = null, enabled = enabled)
        }
    }
}

/** 所选项同时用语义、高亮和实心勾标记，可放入 selectableGroup 容器。 */
@Composable
fun DawnRadioRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    subtitle: String? = null,
    icon: ImageVector? = null,
    iconTone: DawnGlyphTone = DawnGlyphTone.Neutral,
    showDivider: Boolean = false,
    destructive: Boolean = false,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val feedback = LocalHapticFeedback.current
    val accent = if (destructive) scheme.error else scheme.primary
    val tools = LocalDawnToolsAppearance.current
    val reduced = LocalReducedMotion.current
    val pressSource = rememberDawnGroupPressSource(enabled)
    val targetHighlight = accent.copy(alpha = if (!selected) 0f else if (tools) 0.09f else 0.08f)
    val highlight = if (reduced) Modifier.background(targetHighlight) else {
        val color = animateColorAsState(
            targetHighlight, DawnMotionTokens.quickColorTween(false), label = "radioRowHighlight",
        )
        Modifier.drawBehind { drawRect(color.value) }
    }
    val select = highlight.selectable(
        selected = selected, enabled = enabled, role = Role.RadioButton,
        interactionSource = pressSource, indication = rememberDawnPressIndication(),
        onClick = {
            feedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClick()
        },
    )
    DawnRowLayout(
        title, subtitle, icon, iconTone, showDivider, destructive, enabled, modifier, select,
        pressSource = pressSource,
    ) {
        if (!reduced) {
            AnimatedContent(
                targetState = selected,
                modifier = Modifier.padding(start = 8.dp),
                transitionSpec = { DawnMotionTokens.radioBounceTransform(false) },
                label = "radioRowIcon",
            ) { checked ->
                DawnRadioMark(checked, enabled, accent, scheme.outline)
            }
        } else {
            DawnRadioMark(selected, enabled, accent, scheme.outline, Modifier.padding(start = 8.dp))
        }
    }
}

/** 装饰图标的读屏状态由外层 selectable 统一提供。 */
@Composable
private fun DawnRadioMark(
    selected: Boolean,
    enabled: Boolean,
    accent: Color,
    outline: Color,
    modifier: Modifier = Modifier,
) {
    val tint = if (selected) accent else outline
    Icon(
        if (selected) Icons.Rounded.CheckCircle else Icons.Outlined.Circle,
        contentDescription = null, modifier = modifier.size(22.dp),
        tint = if (enabled) tint else tint.copy(alpha = 0.38f),
    )
}

/** 三种行共享热区、留白与文字对齐；辅助内容最多占行宽的 42%。 */
@Composable
internal fun DawnRowLayout(
    title: String,
    subtitle: String?,
    icon: ImageVector?,
    iconTone: DawnGlyphTone,
    showDivider: Boolean,
    destructive: Boolean,
    enabled: Boolean,
    modifier: Modifier,
    interaction: Modifier,
    glyphSize: Dp = 32.dp,
    pressSource: MutableInteractionSource? = null,
    titleWeight: FontWeight? = null,
    supportingContent: (@Composable () -> Unit)? = null,
    trailing: @Composable () -> Unit,
) {
    val surfaces = rememberDawnSettingsSurfacePalette()
    val scheme = MaterialTheme.colorScheme
    val titleColor = if (destructive) scheme.error else surfaces.onSurface
    val detailColor = scheme.onSurfaceVariant
    val rowPadding = 16.dp
    val glyphGap = 12.dp
    DawnGroupRowFrame(
        modifier, showDivider,
        dividerInset = if (icon == null) rowPadding else rowPadding + glyphSize + glyphGap,
        dividerColor = surfaces.divider, pressSource = pressSource,
    ) {
        BoxWithConstraints(
            Modifier.fillMaxWidth().then(interaction)
                .heightIn(min = if (subtitle == null) 54.dp else 64.dp)
                .padding(horizontal = rowPadding, vertical = 8.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            val trailingWidth = maxWidth * 0.42f
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (icon != null) {
                    Box(Modifier.padding(end = glyphGap)) { DawnGlyphPlate(icon, iconTone, glyphSize) }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        title, style = MaterialTheme.typography.bodyLarge.tabularNumbers(),
                        fontWeight = titleWeight,
                        color = if (enabled) titleColor else titleColor.copy(alpha = 0.38f),
                    )
                    if (subtitle != null) {
                        Text(
                            subtitle, style = MaterialTheme.typography.bodySmall.tabularNumbers(),
                            color = if (enabled) detailColor else detailColor.copy(alpha = 0.38f),
                        )
                    }
                    supportingContent?.invoke()
                }
                Box(Modifier.widthIn(max = trailingWidth), contentAlignment = Alignment.CenterEnd) { trailing() }
            }
        }
    }
}

/** 步进器更新值由调用方决定，禁用按钮始终保留触控尺寸与读屏标签。 */
@Composable
fun DawnStepperControl(
    valueText: String,
    canDecrement: Boolean,
    canIncrement: Boolean,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val surfaces = rememberDawnSettingsSurfacePalette()
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
        color = surfaces.block,
        contentColor = surfaces.onSurface,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            DawnStepButton(Icons.Rounded.Remove, stringResource(R.string.dawn_step_decrease), enabled && canDecrement, onDecrement)
            Text(
                valueText, modifier = Modifier.weight(1f, fill = false).padding(horizontal = 4.dp),
                style = MaterialTheme.typography.bodyMedium.tabularNumbers().copy(fontWeight = FontWeight.SemiBold),
            )
            DawnStepButton(Icons.Rounded.Add, stringResource(R.string.dawn_step_increase), enabled && canIncrement, onIncrement)
        }
    }
}

/** 按钮达到 48dp，内部图标保留紧凑尺寸。 */
@Composable
private fun DawnStepButton(icon: ImageVector, label: String, enabled: Boolean, onStep: () -> Unit) {
    val feedback = LocalHapticFeedback.current
    Box(
        modifier = Modifier.size(48.dp).clip(RoundedCornerShape(DawnDesignTokens.RadiusMedium)).clickable(
            enabled = enabled,
            interactionSource = null,
            indication = rememberDawnTintPressIndication(),
            role = Role.Button,
        ) {
            feedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onStep()
        },
        contentAlignment = Alignment.Center,
    ) {
        val color = MaterialTheme.colorScheme.onSurface
        Icon(
            icon,
            contentDescription = label,
            modifier = Modifier.size(20.dp),
            tint = if (enabled) color else color.copy(alpha = 0.38f),
        )
    }
}

/** 保留健康检查调用方的语义入口，布局与应用内页内提示统一。 */
@Composable
fun DawnInlineBanner(
    tone: DawnHealthTone,
    title: String,
    detail: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val kind = when (tone) {
        DawnHealthTone.READY -> FeedbackKind.SUCCESS
        DawnHealthTone.ATTENTION -> FeedbackKind.WARNING
        DawnHealthTone.BLOCKED -> FeedbackKind.ERROR
    }
    DawnInlineBanner(kind, title, detail, actionLabel, onAction, modifier = modifier)
}

/** 在当前页面显示持续提醒。调用方控制是否显示、关闭结果与操作状态。 */
@Composable
fun DawnInlineBanner(
    kind: FeedbackKind,
    title: String,
    detail: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val palette = rememberDawnSettingsSurfacePalette()
    val tint = when (kind) {
        FeedbackKind.WARNING, FeedbackKind.ERROR -> feedbackAccent(kind).copy(alpha = 0.10f).compositeOver(palette.card)
        else -> palette.card
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(DawnFeedbackTokens.InlineRadius),
        color = tint,
        contentColor = palette.onSurface,
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                FeedbackIcon(kind, Modifier.size(20.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(title, style = MaterialTheme.typography.titleSmall.tabularNumbers())
                    if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall.tabularNumbers())
                }
                if (onDismiss != null) {
                    IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.dawn_close))
                    }
                }
            }
            if (actionLabel != null && onAction != null) {
                TextButton(onClick = onAction, modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp)) {
                    Text(actionLabel)
                }
            }
        }
    }
}
