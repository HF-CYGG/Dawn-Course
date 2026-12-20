package com.dawncourse.core.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Dp
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import kotlin.math.roundToInt

/** 分割线按卡片内相对位置匹配相邻行，可穿过条件内容和展开容器。 */
private class DawnGroupPlacement {
    var coordinates: LayoutCoordinates? = null
    var height by mutableIntStateOf(0)
    val pressedRows = mutableStateMapOf<DawnGroupRowPosition, Unit>()
}

/** 记录整行的垂直范围，末端包含该行自己声明的分割线。 */
private class DawnGroupRowPosition {
    var bounds by mutableStateOf<IntRange?>(null)
}

private val LocalDawnGroupPlacement = staticCompositionLocalOf<DawnGroupPlacement?> { null }

/** 每张工具卡片有独立的邻接范围，嵌套卡片各自处理按压。 */
@Composable
internal fun DawnGroupContent(
    padding: PaddingValues,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!LocalDawnToolsAppearance.current) {
        Column(Modifier.padding(padding), content = content)
        return
    }
    val group = remember { DawnGroupPlacement() }
    CompositionLocalProvider(LocalDawnGroupPlacement provides group) {
        Box(Modifier.padding(padding), propagateMinConstraints = true) {
            Column(
                Modifier.onGloballyPositioned {
                    group.coordinates = it
                    group.height = it.size.height
                },
                content = content,
            )
        }
    }
}

/** 仅工具分组需要按压交互源，独立行继续沿用默认指示层。 */
@Composable
internal fun rememberDawnGroupPressSource(enabled: Boolean): MutableInteractionSource? {
    val group = LocalDawnGroupPlacement.current
    return if (group != null && enabled) remember(group) { MutableInteractionSource() } else null
}

/** 共享行保留既有 divider 请求，按住任一相邻行时立即隐藏、松开后淡入。 */
@Composable
internal fun DawnGroupRowFrame(
    modifier: Modifier,
    showDivider: Boolean,
    dividerInset: Dp,
    dividerColor: Color,
    pressSource: MutableInteractionSource?,
    content: @Composable () -> Unit,
) {
    val group = LocalDawnGroupPlacement.current
    if (group == null) {
        Column(modifier.fillMaxWidth()) {
            content()
            if (showDivider) {
                HorizontalDivider(
                    Modifier.padding(start = dividerInset),
                    thickness = DawnDesignTokens.ListHairline,
                    color = dividerColor,
                )
            }
        }
        return
    }

    val row = remember(group) { DawnGroupRowPosition() }
    if (pressSource != null) {
        LaunchedEffect(group, row, pressSource) {
            val presses = mutableSetOf<PressInteraction.Press>()
            try {
                pressSource.interactions.collect { event ->
                    when (event) {
                        is PressInteraction.Press -> presses.add(event)
                        is PressInteraction.Release -> presses.remove(event.press)
                        is PressInteraction.Cancel -> presses.remove(event.press)
                        else -> Unit
                    }
                    if (presses.isEmpty()) group.pressedRows.remove(row) else group.pressedRows[row] = Unit
                }
            } finally {
                // 禁用、退出组合与手势取消都解除压住的两条边。
                group.pressedRows.remove(row)
            }
        }
    }
    Column(
        modifier.fillMaxWidth().onGloballyPositioned { coordinates ->
            val parent = group.coordinates
            if (parent != null && parent.isAttached && coordinates.isAttached) {
                val top = parent.localPositionOf(coordinates, Offset.Zero).y.roundToInt()
                row.bounds = top..(top + coordinates.size.height)
            }
        },
    ) {
        content()
        if (showDivider) {
            val bounds = row.bounds
            val end = bounds?.last
            val hasNextContent = end != null && end < group.height
            val pressed = row in group.pressedRows ||
                (end != null && group.pressedRows.keys.any { it.bounds?.first == end })
            val reduced = LocalReducedMotion.current
            val opacity = animateFloatAsState(
                if (pressed) 0f else 1f,
                animationSpec = DawnMotionTokens.quickFloatTween(pressed || reduced),
                label = "groupDivider",
            )
            // 保留分割线占位，使按下、退场和松手都不会挪动触控区。
            Box(
                Modifier.fillMaxWidth().padding(start = dividerInset)
                    .height(DawnDesignTokens.ListHairline)
                    .drawBehind {
                        val alpha = when {
                            pressed || !hasNextContent -> 0f
                            reduced -> 1f
                            else -> opacity.value
                        }
                        if (alpha > 0f) drawRect(dividerColor.copy(alpha = dividerColor.alpha * alpha))
                    },
            )
        }
    }
}
