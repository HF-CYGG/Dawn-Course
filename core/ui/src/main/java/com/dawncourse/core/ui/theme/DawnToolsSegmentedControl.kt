package com.dawncourse.core.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.dawncourse.core.ui.components.LocalDawnToolsAppearance
import com.dawncourse.core.ui.components.rememberDawnPressIndication

/** 课表核心抽屉使用紧凑轨道，手势、标签语义与动画沿用共用分段控件。 */
@Composable
fun <T> DawnCourseSheetSegmentedControl(
    options: List<T>,
    selectedIndex: Int,
    labelOf: (T) -> String,
    onSelect: (Int, T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (options.isEmpty()) return
    DawnSegmentedTrack(
        options, selectedIndex.coerceIn(0, options.lastIndex), labelOf, onSelect, modifier, enabled,
        coursePalette = rememberDawnCourseSheetPalette(),
    )
}

/** 指示器的左右边缘各自运动，布局与交互目标始终固定在等宽选项上。 */
@Composable
internal fun <T> DawnSegmentedTrack(
    options: List<T>,
    selected: Int,
    labelOf: (T) -> String,
    onSelect: (Int, T) -> Unit,
    modifier: Modifier,
    enabled: Boolean,
    coursePalette: DawnCourseSheetPalette? = null,
) {
    val reducedMotion = LocalReducedMotion.current
    val haptic = LocalHapticFeedback.current
    val scheme = MaterialTheme.colorScheme
    val surfaces = rememberDawnSettingsSurfacePalette()
    val basePalette = rememberDawnSurfacePalette()
    val tools = LocalDawnToolsAppearance.current
    val dark = scheme.background.luminance() < 0.5f
    val inSheet = LocalDawnSettingsSheetSurface.current
    // 仅材质保留各作用域的调色。选中几何、触感和 reduced 路径对所有调用方一致。
    val track = coursePalette?.card ?: when {
        !tools -> basePalette.trackBackground
        !dark -> surfaces.block
        inSheet -> Color(0xFF1A1B1E)
        else -> DawnDarkPage
    }
    val thumb = coursePalette?.control ?: when {
        !tools -> basePalette.cardBackground
        dark -> surfaces.inset
        else -> Color.White
    }
    val outerRadius = if (coursePalette != null) DawnCourseSheetTokens.SegmentRadius else DawnDesignTokens.RadiusMedium
    val trackPadding = 3.dp
    val innerRadius = DawnDesignTokens.concentricRadius(outerRadius, trackPadding)
    val leadingSpec = spring<Float>(dampingRatio = 0.86f, stiffness = 520f)
    val followingSpec = spring<Float>(dampingRatio = 0.88f, stiffness = 300f)
    // 快慢弹簧按新目标重新分工，Transition 从各边当前的位置与速度继续。
    val edges = if (reducedMotion) null else key(options.size) {
        val transition = updateTransition(selected, label = "DawnSegmentedTrack")
        val start = transition.animateFloat(
            transitionSpec = {
                if (targetState < initialState) leadingSpec else followingSpec
            },
            label = "leadingEdge",
        ) { it.toFloat() }
        val end = transition.animateFloat(
            transitionSpec = {
                if (targetState > initialState) leadingSpec else followingSpec
            },
            label = "trailingEdge",
        ) { it.toFloat() }
        start to end
    }
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Row(
            Modifier.fillMaxWidth().height(IntrinsicSize.Min)
                .drawWithCache {
                    val padding = trackPadding.toPx()
                    // 文案在窄屏或大字下换行时随内容增长，外层最小高度不改变轨道高度。
                    val trackHeight = if (coursePalette == null) {
                        maxOf(42.dp.toPx(), size.height - padding * 2)
                    } else {
                        maxOf(40.dp.toPx(), size.height - 8.dp.toPx())
                    }
                    val height = trackHeight.coerceIn(0f, size.height)
                    val top = (size.height - height) / 2
                    val border = 0.5.dp.toPx()
                    val inset = border / 2
                    val trackRadius = CornerRadius(outerRadius.toPx())
                    val thumbRadius = CornerRadius(innerRadius.toPx())
                    val shadowOffset = 1.5.dp.toPx()
                    val rim = when {
                        coursePalette != null -> null
                        !tools -> basePalette.cardBorder
                        dark -> Color.White.copy(alpha = 0.05f)
                        else -> Color.Black.copy(alpha = 0.04f)
                    }
                    val thumbRim = when {
                        rim == null -> null
                        !tools -> SolidColor(rim)
                        dark -> Brush.verticalGradient(
                            listOf(Color.White.copy(alpha = 0.16f), Color.White.copy(alpha = 0.03f)),
                            startY = top + padding,
                            endY = top + height - padding,
                        )
                        else -> null
                    }
                    val rtl = layoutDirection == LayoutDirection.Rtl
                    onDrawBehind {
                        if (size.width <= 2 * padding || height <= 2 * padding) return@onDrawBehind
                        drawRoundRect(track, Offset(0f, top), Size(size.width, height), trackRadius)
                        if (rim != null) {
                            drawRoundRect(
                                rim,
                                Offset(inset, top + inset), Size(size.width - border, height - border),
                                CornerRadius(trackRadius.x - inset), style = Stroke(border),
                            )
                        }
                        // 动画值仅在绘制阶段读取，连按、反向与窗口缩放都沿用段坐标。
                        val bounds = dawnSegmentThumbBounds(
                            edges?.first?.value ?: selected.toFloat(),
                            edges?.second?.value ?: selected.toFloat(),
                            options.size, rtl,
                        )
                        val segmentWidth = (size.width - padding * 2) / options.size
                        val thumbWidth = (bounds.end - bounds.start) * segmentWidth
                        val fullThumbHeight = height - padding * 2
                        val thumbHeight = fullThumbHeight * bounds.heightScale
                        val origin = Offset(padding + bounds.start * segmentWidth, (size.height - thumbHeight) / 2)
                        val thumbSize = Size(thumbWidth, thumbHeight)
                        if (coursePalette == null && tools && !dark) {
                            drawRoundRect(
                                Color.Black.copy(alpha = 0.04f),
                                origin + Offset(0f, shadowOffset), thumbSize, thumbRadius,
                            )
                            drawRoundRect(
                                Color.Black.copy(alpha = 0.04f),
                                origin + Offset(0f, shadowOffset / 2), thumbSize, thumbRadius,
                            )
                        }
                        drawRoundRect(thumb, origin, thumbSize, thumbRadius)
                        if (thumbRim != null && thumbWidth > border && thumbHeight > border) {
                            drawRoundRect(
                                thumbRim,
                                origin + Offset(inset, inset),
                                Size(thumbWidth - border, thumbHeight - border),
                                CornerRadius(thumbRadius.x - inset), style = Stroke(border),
                            )
                        }
                    }
                }
                .padding(horizontal = trackPadding)
                .selectableGroup(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            options.forEachIndexed { index, item ->
                val checked = index == selected
                val source = remember { MutableInteractionSource() }
                val targetColor = when {
                    coursePalette != null -> if (checked) coursePalette.primaryText else coursePalette.secondaryText
                    checked && tools -> surfaces.onSurface
                    checked -> scheme.onSurface
                    else -> scheme.onSurfaceVariant
                }
                // 课表标签只在选中项变更时更新，双弹簧的逐帧读取留在轨道绘制内。
                val labelColor = if (coursePalette != null || reducedMotion) targetColor else animateColorAsState(
                    targetColor, DawnMotionTokens.quickColorTween(reducedMotion), label = "segmentLabelColor",
                ).value
                val shape = RoundedCornerShape(innerRadius)
                Box(
                    Modifier.weight(1f).heightIn(min = 48.dp).fillMaxHeight()
                        .clip(shape)
                        .selectable(
                            selected = checked,
                            enabled = enabled,
                            interactionSource = source,
                            indication = rememberDawnPressIndication(inScrollableContainer = false),
                            role = Role.Tab,
                        ) {
                            if (!checked) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelect(index, item)
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        labelOf(item),
                        modifier = Modifier.padding(
                            horizontal = 6.dp,
                            vertical = if (coursePalette != null) 10.dp else 6.dp,
                        ),
                        style = MaterialTheme.typography.labelLarge,
                        // 选中态通过颜色、底色与边框区分，保持稳定字重避免窄屏临界折行跳动。
                        fontWeight = FontWeight.Medium,
                        color = labelColor,
                        textAlign = TextAlign.Center,
                    )
                    if (coursePalette != null && source.collectIsFocusedAsState().value) {
                        Box(Modifier.matchParentSize().padding(vertical = 7.dp).border(2.dp, coursePalette.accent, shape))
                    }
                }
            }
        }
    }
}

/** 绘制用段坐标，起止边始终在轨道内，RTL 只镜像最终几何。 */
internal data class DawnSegmentThumbBounds(val start: Float, val end: Float, val heightScale: Float)

/** 按重定向后实际到达的两边排序，避免交叉时产生反向宽度。 */
internal fun dawnSegmentThumbBounds(
    leading: Float,
    trailing: Float,
    count: Int,
    rtl: Boolean,
): DawnSegmentThumbBounds {
    val last = (count - 1).toFloat()
    val start = minOf(leading, trailing).coerceIn(0f, last)
    val end = maxOf(leading, trailing).coerceIn(0f, last) + 1f
    val scale = 1f - (end - start - 1f).coerceIn(0f, 0.4f) * 0.25f
    return if (rtl) {
        DawnSegmentThumbBounds(count - end, count - start, scale)
    } else {
        DawnSegmentThumbBounds(start, end, scale)
    }
}
