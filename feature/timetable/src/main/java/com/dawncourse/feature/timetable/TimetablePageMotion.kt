package com.dawncourse.feature.timetable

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
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.util.lerp
import androidx.compose.ui.zIndex
import com.dawncourse.core.ui.theme.DawnMotionTokens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sqrt

/** 保存本次窄屏位移与反馈，课表主体只观察退场页的挂载状态。 */
@Stable
internal class TimetablePageMotion(
    private val scope: CoroutineScope,
    private val slideDistance: Float,
    private val reducedMotion: Boolean,
) {
    private data class Frame(val offset: Float, val alpha: Float)

    private data class Slide(
        val outgoingToday: Boolean,
        val leaving: Frame,
        val entering: Frame,
        val exitOffset: Float,
    )

    private var dragOffset by mutableFloatStateOf(0f)
    private var slide by mutableStateOf<Slide?>(null)
    private var progress by mutableFloatStateOf(0f)
    private var animation: Job? = null

    /** 反馈绘制与页面移动读取同一份露出高度。 */
    val weekPullReveal: Float get() = dragOffset.coerceAtLeast(0f)
    var weekPullProgress by mutableFloatStateOf(0f)
        private set
    var weekPullReady by mutableStateOf(false)
        private set

    val outgoingToday: Boolean? get() = slide?.outgoingToday

    fun canStartDrag(): Boolean = animation?.isActive != true

    /** 周课表在阈值处露出约 52dp，并平滑趋近退场距离。 */
    fun dragTo(drag: TimetableEdgeDrag) {
        if (reducedMotion) return
        val offset = drag.offset
        if (offset > 0f) {
            val fraction = drag.pullFraction
            dragOffset = slideDistance * 0.9f * (fraction / sqrt(1.8f + fraction * fraction))
            weekPullReady = drag.canSwitch
            weekPullProgress = fraction.coerceAtMost(1f)
        } else {
            val limit = slideDistance * 0.75f
            dragOffset = offset / (1f + abs(offset) / limit)
            weekPullReady = false
            weekPullProgress = 0f
        }
    }

    /** 松手未切页时从已绘制的位置回到原位。 */
    fun cancelDrag() {
        weekPullReady = false
        val start = dragOffset
        if (start == 0f || slide != null) return
        val pullProgress = weekPullProgress
        animation?.cancel()
        animation = scope.launch {
            animate(
                initialValue = start,
                targetValue = 0f,
                animationSpec = tween(DawnMotionTokens.DURATION_QUICK_MS, easing = DawnMotionTokens.EaseOutStrong),
            ) { value, _ ->
                dragOffset = value
                weekPullProgress = pullProgress * (value / start)
            }
        }
    }

    /** 复用抬手时的画面。途中按返回时，两页从各自已绘制的位置反向衔接。 */
    fun switchFrom(today: Boolean) {
        if (reducedMotion) return
        val exitOffset = if (today) -slideDistance else slideDistance
        val previousSlide = slide
        val leaving = previousSlide?.frame(today) ?: Frame(dragOffset, 1f)
        val entering = previousSlide?.frame(!today) ?: Frame(-exitOffset, 0f)
        animation?.cancel()
        dragOffset = 0f
        weekPullReady = false
        weekPullProgress = 0f
        progress = 0f
        slide = Slide(today, leaving, entering, exitOffset)
        animation = scope.launch {
            animate(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = tween(DawnMotionTokens.DURATION_PAGE_MS, easing = DawnMotionTokens.EaseDrawer),
            ) { value, _ -> progress = value }
            slide = null
        }
    }

    /** 范围、布局或系统动效策略变化时丢弃旧动画。 */
    fun dispose() {
        animation?.cancel()
        dragOffset = 0f
        weekPullReady = false
        weekPullProgress = 0f
        slide = null
    }

    /** 逐帧数据在图层更新时读取，Pager 和列表组合只响应页面归属变化。 */
    fun Modifier.movePage(today: Boolean): Modifier = graphicsLayer {
        val frame = slide?.frame(today)
        translationY = frame?.offset ?: dragOffset
        alpha = frame?.alpha ?: 1f
    }

    /** 仅在 Draw 阶段读取当前页的竖向位移，用于驱动前景磨砂玻璃同步采样背后壁纸。 */
    fun visualOffsetY(today: Boolean): Float = slide?.frame(today)?.offset ?: dragOffset

    private fun Slide.frame(today: Boolean): Frame = if (today == outgoingToday) {
        Frame(lerp(leaving.offset, exitOffset, progress), lerp(leaving.alpha, 0f, progress))
    } else {
        Frame(lerp(entering.offset, 0f, progress), lerp(entering.alpha, 1f, progress))
    }
}

/** 固定尺寸的命中层覆盖整个内容区，视觉位移只施加在它内部。 */
@Composable
internal fun TimetableMotionPage(
    today: Boolean,
    active: Boolean,
    motion: TimetablePageMotion?,
    content: @Composable () -> Unit,
) {
    val ownsPage by rememberUpdatedState(active)
    val focusManager = LocalFocusManager.current
    val pageHasFocus = remember { mutableStateOf(false) }
    SideEffect {
        // 只释放仍归退场页所有的焦点，顶栏和新页已有的焦点继续保留。
        if (!active && pageHasFocus.value) focusManager.clearFocus(force = true)
    }
    val semantics = if (active) Modifier else Modifier.clearAndSetSemantics { hideFromAccessibility() }
    val hitLayer = if (motion == null) Modifier else {
        Modifier.zIndex(if (active) 1f else 0f)
            .then(semantics)
            .onFocusChanged { pageHasFocus.value = it.hasFocus }
            .focusProperties { onEnter = { if (!ownsPage) cancelFocusChange() } }
            .focusGroup()
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        // 覆盖移动后露出的区域，并取消曾经命中退场页的触摸。
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (!ownsPage) event.changes.forEach { it.consume() }
                    }
                }
            }
    }
    val movingLayer = if (motion == null) Modifier else with(motion) { Modifier.movePage(today) }
    Box(Modifier.fillMaxSize().then(hitLayer)) {
        Box(Modifier.fillMaxSize().then(movingLayer)) {
            content()
        }
    }
}
