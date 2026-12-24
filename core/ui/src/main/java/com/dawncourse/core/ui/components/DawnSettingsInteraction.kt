package com.dawncourse.core.ui.components

import android.view.ViewConfiguration
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.rememberDawnSettingsSurfacePalette
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 设置行的点击、状态层和轻触感。尾部开关或按钮各自提供点击与交互源。 */
@Composable
fun Modifier.dawnSettingsClickable(
    onClick: () -> Unit,
    enabled: Boolean = true,
    inScrollableContainer: Boolean = true,
    interactionSource: MutableInteractionSource? = null,
    onPressedChange: ((Boolean) -> Unit)? = null,
    role: Role? = null,
): Modifier {
    val feedback = LocalHapticFeedback.current
    return clickable(
        enabled = enabled,
        interactionSource = interactionSource,
        indication = rememberDawnPressIndication(inScrollableContainer, onPressedChange),
        role = role,
    ) {
        // 滚动或子控件取消了当前点击时，不触发触感。
        feedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        onClick()
    }
}

/** 供自行管理点击的设置控件使用，状态层只消费绑定的交互源。 */
@Composable
fun rememberDawnPressIndication(
    inScrollableContainer: Boolean = true,
    onPressedChange: ((Boolean) -> Unit)? = null,
): IndicationNodeFactory {
    return rememberDawnPressIndication(inScrollableContainer, tint = false, onPressedChange = onPressedChange)
}

/** 普通按钮用同一套按压、释放和取消处理，按下时只改变颜色。 */
@Composable
fun rememberDawnTintPressIndication(
    inScrollableContainer: Boolean = true,
): IndicationNodeFactory = rememberDawnPressIndication(inScrollableContainer, tint = true, onPressedChange = null)

@Composable
private fun rememberDawnPressIndication(
    inScrollableContainer: Boolean,
    tint: Boolean,
    onPressedChange: ((Boolean) -> Unit)?,
): IndicationNodeFactory {
    val palette = rememberDawnSettingsSurfacePalette()
    val dark = palette.page.luminance() < 0.5f
    // 浅色状态层用所在表面的底色混合。深色状态层用白色维持文字对比。
    val pressColor = if (!tint) palette.onSurface else if (dark) Color.White else palette.page
    val pressAlpha = if (!tint) 0.10f else if (dark) 0.20f else 0.25f
    val reducedMotion = LocalReducedMotion.current
    val callback = rememberUpdatedState(onPressedChange)
    // Compose 点击在滚动容器中已等待 tap timeout，补足剩余时间即可。
    val delayMillis = if (inScrollableContainer) {
        (150L - ViewConfiguration.getTapTimeout()).coerceAtLeast(0L)
    } else {
        0L
    }
    return remember(palette.onSurface, pressColor, pressAlpha, delayMillis, reducedMotion, tint, callback) {
        DawnPressIndication(
            palette.onSurface, pressColor, pressAlpha, delayMillis, reducedMotion, tint,
        ) { callback.value?.invoke(it) }
    }
}

/** 参数变化时让 Compose 重新绑定对应绘制节点。 */
private data class DawnPressIndication(
    val color: Color,
    val pressColor: Color,
    val pressAlpha: Float,
    val delayMillis: Long,
    val reducedMotion: Boolean,
    val tint: Boolean,
    val onPressedChange: (Boolean) -> Unit,
) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode =
        DawnPressNode(interactionSource, this)
}

/** 只使当前节点的绘制失效。滚动取消时同步清除尚未显示的状态层。 */
private class DawnPressNode(
    private val interactionSource: InteractionSource,
    private val style: DawnPressIndication,
) : Modifier.Node(), DrawModifierNode {
    private val ink = Animatable(0f)
    private val focused = mutableStateOf(false)
    private val hovered = mutableStateOf(false)
    private val activePresses = mutableSetOf<PressInteraction.Press>()
    private var trackedPress: Job? = null
    private var inkAnimation: Job? = null
    private var shown = false

    override fun onAttach() {
        coroutineScope.launch {
            ink.snapTo(0f)
            interactionSource.interactions.collect { event ->
                when (event) {
                    is PressInteraction.Press -> {
                        activePresses.add(event)
                        if (activePresses.size == 1) {
                            trackedPress = launch {
                                if (style.delayMillis > 0) delay(style.delayMillis)
                                showInk(true)
                            }
                        }
                    }
                    is PressInteraction.Release -> finishPress(event.press)
                    is PressInteraction.Cancel -> finishPress(event.press)
                    is FocusInteraction.Focus -> focused.value = true
                    is FocusInteraction.Unfocus -> focused.value = false
                    is HoverInteraction.Enter -> hovered.value = true
                    is HoverInteraction.Exit -> hovered.value = false
                    else -> Unit
                }
            }
        }
    }

    private fun finishPress(press: PressInteraction.Press) {
        if (activePresses.remove(press) && activePresses.isEmpty()) {
            trackedPress?.cancel()
            showInk(false)
        }
    }

    private fun showInk(visible: Boolean) {
        if (visible == shown) return
        shown = visible
        style.onPressedChange(visible)
        inkAnimation?.cancel()
        inkAnimation = coroutineScope.launch {
            val spec: FiniteAnimationSpec<Float> = when {
                !style.tint -> DawnMotionTokens.quickFloatTween(style.reducedMotion)
                visible || style.reducedMotion -> snap()
                else -> tween(250, easing = DawnMotionTokens.EaseOutStrong)
            }
            ink.animateTo(if (visible) style.pressAlpha else 0f, spec)
        }
    }

    override fun onDetach() {
        if (shown) style.onPressedChange(false)
        shown = false
        activePresses.clear()
        focused.value = false
        hovered.value = false
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        val restAlpha = if (focused.value) 0.12f else if (hovered.value) 0.04f else 0f
        val inkAlpha = ink.value
        if (inkAlpha >= restAlpha && inkAlpha > 0f) {
            drawRect(style.pressColor.copy(alpha = inkAlpha))
        } else if (restAlpha > 0f) {
            drawRect(style.color.copy(alpha = restAlpha))
        }
    }
}

/** 用父行下缘裁切等尺寸内容，通过平移先露出底部，反向时延续当前位置和速度。 */
@Composable
fun DawnUnfold(
    expanded: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val reducedMotion = LocalReducedMotion.current
    val transition = updateTransition(expanded, label = "DawnUnfold")
    val progress = transition.animateFloat(
        transitionSpec = {
            if (reducedMotion) tween(DawnMotionTokens.DURATION_REDUCED_MS) else DawnMotionTokens.unfoldSpring()
        },
        label = "DawnUnfoldProgress",
        targetValueByState = { if (it) 1f else 0f },
    )
    val present = expanded || transition.currentState || transition.isRunning
    Layout(
        modifier = modifier.clipToBounds(),
        content = {
            if (present) {
                val opacity = if (reducedMotion) Modifier.graphicsLayer { alpha = progress.value } else Modifier
                Box(opacity.semantics { if (!expanded) hideFromAccessibility() }) { content() }
            }
        },
    ) { measurables, constraints ->
        val child = measurables.singleOrNull()?.measure(constraints.copy(minHeight = 0))
        val fullHeight = child?.height ?: 0
        // 减少动效时内容保持完整尺寸淡出，避免文字随折叠边缘滑动。
        val fraction = if (reducedMotion) 1f else progress.value
        val shownHeight = (fullHeight * fraction.coerceIn(0f, 1f)).roundToInt()
        val layoutHeight = shownHeight.coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(child?.width ?: constraints.minWidth, layoutHeight) {
            child?.placeRelative(0, shownHeight - fullHeight)
        }
    }
}
