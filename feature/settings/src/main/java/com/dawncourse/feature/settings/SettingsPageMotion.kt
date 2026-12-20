package com.dawncourse.feature.settings

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.unit.LayoutDirection
import com.dawncourse.core.ui.theme.DawnMotionTokens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** 一对页面共用同一进度。栈只在普通返回或系统提交时改变。 */
@Stable
internal class SettingsPageMotion(private val scope: CoroutineScope) {
    class Layers(val parent: SettingsPage, val child: SettingsPage)

    var layers by mutableStateOf<Layers?>(null)
        private set
    var progress by mutableFloatStateOf(1f)
        private set
    private var reducedMotion by mutableStateOf(false)
    private var velocity = 0f
    private var settle: Job? = null
    private var gesture: Layers? = null
    private var gestureStart = 1f

    fun updateMotionPreference(reduced: Boolean) {
        if (reducedMotion == reduced) return
        reducedMotion = reduced
        if (reduced && gesture == null) {
            settle?.cancel()
            layers = null
        }
    }

    fun push(parent: SettingsPage, child: SettingsPage) {
        settle?.cancel()
        progress = 0f
        velocity = 0f
        val pair = Layers(parent, child)
        layers = pair
        settleTo(pair, 1f)
    }

    fun canPop(child: SettingsPage): Boolean =
        gesture == null && (layers == null || layers?.child == child)

    fun pop(parent: SettingsPage, child: SettingsPage) {
        settleTo(backLayers(parent, child), 0f)
    }

    fun beginBack(parent: SettingsPage, child: SettingsPage): Layers {
        val pair = backLayers(parent, child)
        gesture = pair
        gestureStart = progress
        velocity = 0f
        return pair
    }

    fun followBack(pair: Layers, systemProgress: Float) {
        if (gesture === pair) progress = gestureStart * (1f - systemProgress.coerceIn(0f, 1f))
    }

    fun finishBack(pair: Layers, committed: Boolean) {
        if (gesture !== pair) return
        gesture = null
        settleTo(pair, if (committed) 0f else 1f)
    }

    private fun backLayers(parent: SettingsPage, child: SettingsPage): Layers {
        settle?.cancel()
        return layers?.takeIf { it.parent == parent && it.child == child } ?: Layers(parent, child).also {
            progress = 1f
            velocity = 0f
            layers = it
        }
    }

    private fun settleTo(pair: Layers, target: Float) {
        settle?.cancel()
        if (progress == target) {
            layers = null
            return
        }
        val spec: FiniteAnimationSpec<Float> = if (reducedMotion) {
            tween(DawnMotionTokens.DURATION_REDUCED_MS)
        } else {
            DawnMotionTokens.snappySpring()
        }
        settle = scope.launch {
            animate(progress, target, initialVelocity = velocity, animationSpec = spec) { value, speed ->
                progress = value
                velocity = speed
            }
            if (layers === pair) layers = null
        }
    }

    /** 动画帧只更新图层和绘制，页面滚动和表单无需逐帧重组。 */
    fun movePage(front: Boolean, direction: LayoutDirection): Modifier = Modifier.graphicsLayer {
        val fraction = progress.coerceIn(0f, 1f)
        val sign = if (direction == LayoutDirection.Ltr) 1f else -1f
        translationX = if (reducedMotion) 0f else size.width * sign *
            (if (front) 1f - fraction else -0.30f * fraction)
        alpha = if (reducedMotion && front) fraction else 1f
    }.drawWithContent {
        drawContent()
        if (!front && !reducedMotion) {
            drawRect(Color.Black.copy(alpha = 0.10f * progress.coerceIn(0f, 1f)))
        }
    }

    /** 标题和正文共用转场进度，标题保留自身宽度与顶栏内边距。 */
    fun moveTitle(front: Boolean, direction: LayoutDirection): Modifier = Modifier.graphicsLayer {
        val fraction = progress.coerceIn(0f, 1f)
        val sign = if (direction == LayoutDirection.Ltr) 1f else -1f
        translationX = if (reducedMotion) 0f else size.width * sign *
            (if (front) 0.18f * (1f - fraction) else -0.18f * fraction)
        // 父标题淡出后子标题才出现，长标题在中点也不会重叠。
        alpha = (if (front) 2f * fraction - 1f else 1f - 2f * fraction).coerceIn(0f, 1f)
    }
}

/** 绘制层可以移动，命中区固定；两层未稳定时均不能触控、获焦或被读屏读取。 */
@Composable
internal fun SettingsPageLayer(
    active: Boolean,
    visualModifier: Modifier,
    content: @Composable () -> Unit,
) {
    SettingsInteractionBoundary(active = active, modifier = Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().then(visualModifier)) { content() }
    }
}

/** 保持原有布局尺寸，同时拦截失效内容的触控、焦点和读屏访问。 */
@Composable
internal fun SettingsInteractionBoundary(
    active: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val ownsPage by rememberUpdatedState(active)
    val hasFocus = remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    var restoreFocus by remember { mutableStateOf(false) }
    SideEffect {
        if (!active && hasFocus.value) {
            restoreFocus = focus.saveFocusedChild()
            focusManager.clearFocus(force = true)
        } else if (active && restoreFocus) {
            restoreFocus = false
            focus.restoreFocusedChild()
        }
    }
    val semantics = if (active) Modifier else Modifier.clearAndSetSemantics { hideFromAccessibility() }
    Box(
        modifier
            .then(semantics)
            .focusRequester(focus)
            .onFocusChanged { hasFocus.value = it.hasFocus }
            .focusProperties { onEnter = { if (!ownsPage) cancelFocusChange() } }
            .focusGroup()
            .onPreviewKeyEvent { !ownsPage && it.key != Key.Back }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (!ownsPage) event.changes.forEach { it.consume() }
                    }
                }
            },
        content = { content() },
    )
}
