package com.dawncourse.feature.settings

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.LayoutDirection
import com.dawncourse.core.ui.components.DawnPageInteractionBoundary
import com.dawncourse.core.ui.theme.DawnMotionTokens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** 一对页面共用同一进度。栈只在普通返回或系统提交时改变。 */
@Stable
internal class SettingsPageMotion(private val scope: CoroutineScope) {
    class Layers(val parent: SettingsPage, val child: SettingsPage) {
        /** 同步抽屉曲线只服务同步主页与 WebDAV 的相邻页面。 */
        val usesSyncDrawer = parent == SettingsPage.DataSync && child == SettingsPage.WebDavSync
    }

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
        val spec: FiniteAnimationSpec<Float> = when {
            reducedMotion -> tween(DawnMotionTokens.DURATION_REDUCED_MS)
            pair.usesSyncDrawer -> tween(
                DawnMotionTokens.DURATION_SYNC_DRAWER_MS,
                easing = DawnMotionTokens.EaseSyncDrawer,
            )
            // 收紧收敛阈值，消除动画结束置空 layers 时的末帧微跳。
            else -> spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMedium,
                visibilityThreshold = 0.001f,
            )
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
    fun movePage(front: Boolean, direction: LayoutDirection, pair: Layers): Modifier =
        Modifier.graphicsLayer {
            val fraction = progress.coerceIn(0f, 1f)
            val sign = if (direction == LayoutDirection.Ltr) 1f else -1f
            translationX = if (reducedMotion) 0f else size.width * sign *
                (if (front) 1f - fraction else -DawnMotionTokens.PAGE_BG_PARALLAX_FRACTION * fraction)
            val scale = if (front || reducedMotion || pair.usesSyncDrawer) 1f else
                1f - (1f - DawnMotionTokens.PAGE_BG_SCALE) * fraction
            scaleX = scale
            scaleY = scale
            alpha = when {
                reducedMotion && front -> fraction
                pair.usesSyncDrawer && !front && !reducedMotion -> 1f - (1f - 0.48f) * fraction
                else -> 1f
            }
        }.drawWithContent {
            drawContent()
            if (!front && !reducedMotion && !pair.usesSyncDrawer) {
                drawRect(Color.Black.copy(alpha = DawnMotionTokens.PAGE_BG_SCRIM_ALPHA * progress.coerceIn(0f, 1f)))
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

/** 设置的页面与折叠内容共用根导航的交互边界。 */
@Composable
internal fun SettingsInteractionBoundary(
    active: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) = DawnPageInteractionBoundary(active, modifier, content)
