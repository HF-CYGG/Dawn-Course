package com.dawncourse.core.ui.feedback

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.dawncourse.core.ui.R
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.DawnFeedbackTokens
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.rememberDawnCourseSheetPalette
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * 课表详情与调课专用贴底窗口。正文自行决定高度，极矮视口内允许整区滚动。
 * [isBusy] 阻挡关闭和下拉。[onBackRequest] 处理系统返回，返回 true 表示已处理。
 * [onCloseIntentChanged] 在接受关闭时为 true，若关闭被忙碌状态撤销则为 false。
 * [scrollKey] 仅重置正文滚动位置，窗口和顶栏保持挂载。
 */
@Composable
fun DawnCourseSheet(
    onDismissRequest: () -> Unit,
    title: String,
    isBusy: Boolean = false,
    onBackRequest: (() -> Boolean)? = null,
    onCloseIntentChanged: ((Boolean) -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    subtitle: (@Composable () -> Unit)? = null,
    header: (@Composable ColumnScope.() -> Unit)? = null,
    scrollKey: Any? = Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val reduced = LocalReducedMotion.current
    val busy by rememberUpdatedState(isBusy)
    val onBack by rememberUpdatedState(onBackRequest)
    val onCloseIntent by rememberUpdatedState(onCloseIntentChanged)
    val onDismiss by rememberUpdatedState(onDismissRequest)
    var closing by remember { mutableStateOf(false) }
    var delivered by remember { mutableStateOf(false) }
    val reveal = remember { Animatable(0f) }
    var dragExitVelocity by remember { mutableStateOf<Float?>(null) }
    fun requestClose(velocity: Float? = null) {
        if (!busy && !closing && !delivered) {
            dragExitVelocity = velocity
            closing = true
            onCloseIntent?.invoke(true)
        }
    }
    val dismiss = { requestClose() }
    val interactive = !isBusy && !closing && !delivered

    LaunchedEffect(closing, isBusy, reduced) {
        if (delivered) return@LaunchedEffect
        if (closing && busy) {
            closing = false
            dragExitVelocity = null
            onCloseIntent?.invoke(false)
            return@LaunchedEffect
        }
        val exitVelocity = dragExitVelocity
        if (!reduced && closing && exitVelocity != null) {
            // 限制过激初速度，并在抵达 0f 时提前收束，避免负向过冲拖延 onDismiss 交付。
            val clampedVelocity = exitVelocity.coerceIn(-12f, 0f)
            coroutineScope {
                val animJob = launch {
                    reveal.animateTo(
                        targetValue = 0f,
                        animationSpec = DawnMotionTokens.courseSheetReboundSpec(),
                        initialVelocity = clampedVelocity,
                    ) {
                        if (value <= 0.001f) this@launch.cancel()
                    }
                }
                animJob.join()
            }
            if (!busy) reveal.snapTo(0f)
        } else {
            val duration = when {
                reduced -> DawnMotionTokens.DURATION_REDUCED_MS
                closing -> DawnMotionTokens.DURATION_MENU_EXIT_MS
                else -> DawnMotionTokens.DURATION_MENU_MS
            }
            reveal.animateTo(if (closing) 0f else 1f, tween(duration, easing = DawnMotionTokens.EaseOutStrong))
        }
        if (closing && !busy) {
            delivered = true
            onDismiss()
        }
    }

    DawnModalWindow(
        onDismissRequest = {
            // 原生窗口先让输入法处理返回，再交给内页或抽屉。
            if (!busy && !closing && !delivered && onBack?.invoke() != true) dismiss()
        },
        properties = DialogProperties(
            dismissOnBackPress = interactive,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { window?.setDimAmount(0f) }
        val focus = LocalFocusManager.current
        LaunchedEffect(closing, scrollKey) {
            // 使用窗口内的焦点管理器，离开表单或关闭时先释放输入焦点。
            focus.clearFocus(force = true)
        }
        val palette = rememberDawnCourseSheetPalette()
        val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
        val scrimAlpha = if (dark) DawnFeedbackTokens.DarkScrimAlpha else DawnFeedbackTokens.LightScrimAlpha
        val onScrimTap by rememberUpdatedState(dismiss)
        val scrimInput = if (interactive) Modifier.pointerInput(Unit) {
            detectTapGestures { onScrimTap() }
        } else Modifier

        val drag = remember { CourseSheetDrag() }
        val dragScope = rememberCoroutineScope()
        val density = LocalDensity.current
        val threshold = with(density) { 96.dp.toPx() }
        val flingVelocityThreshold = with(density) { 1200.dp.toPx() }
        val canDrag by rememberUpdatedState(interactive)
        val settleDrag by rememberUpdatedState<(Boolean, Float) -> Unit> { released, velocity ->
            if (drag.offset > 0f) {
                if (released && canDrag && (drag.offset >= threshold || velocity >= flingVelocityThreshold)) {
                    // 将像素速度换算为合成层显隐进度速度并限幅，接续松手方向且避免剧烈过冲。
                    val travel = (drag.height - drag.offset).coerceAtLeast(1f)
                    val normalizedVelocity = (-velocity.coerceAtLeast(0f) / travel).coerceIn(-12f, 0f)
                    requestClose(velocity = normalizedVelocity)
                } else {
                    drag.rebound?.cancel()
                    if (reduced) {
                        drag.offset = 0f
                    } else {
                        drag.rebound = dragScope.launch {
                            AnimationState(drag.offset, if (released) velocity else 0f)
                                .animateTo(0f, DawnMotionTokens.courseSheetReboundSpec()) {
                                    drag.offset = value.coerceAtLeast(0f)
                                }
                        }
                    }
                }
            }
        }
        LaunchedEffect(isBusy) { if (isBusy) settleDrag(false, 0f) }

        val draggable = rememberDraggableState { delta ->
            if (canDrag) drag.consume(delta)
        }
        val nestedScroll = remember {
            object : NestedScrollConnection {
                // 长内容先滚动，抵达顶部后的剩余下拉才移动抽屉。
                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
                    if (canDrag && source == NestedScrollSource.UserInput && available.y > 0f) {
                        Offset(0f, drag.consume(available.y))
                    } else Offset.Zero

                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
                    if (canDrag && source == NestedScrollSource.UserInput && drag.offset > 0f && available.y < 0f) {
                        Offset(0f, drag.consume(available.y))
                    } else Offset.Zero

                override suspend fun onPreFling(available: Velocity): Velocity {
                    if (drag.offset <= 0f) return Velocity.Zero
                    settleDrag(drag.released, available.y)
                    return Velocity(0f, available.y)
                }
            }
        }
        val bodyScroll = key(scrollKey) { rememberScrollState() }
        val wholeSheetScroll = rememberScrollState()
        val exitGuard = if (closing || delivered) {
            Modifier.semantics { hideFromAccessibility() }
                .onPreviewKeyEvent { true }
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                    }
                }
        } else Modifier

        // 减弱动效时由外层统一淡变；常规模式下抽屉底壳保持不透明，仅遮罩层耦合下拉进度淡变。
        Box(Modifier.fillMaxSize().graphicsLayer { if (reduced) alpha = reveal.value.coerceIn(0f, 1f) }) {
            Box(
                Modifier.matchParentSize()
                    .graphicsLayer {
                        val dragFactor = (1f - drag.offset / (drag.height.coerceAtLeast(1) * 0.85f))
                            .coerceIn(0f, 1f)
                        alpha = if (reduced) dragFactor else reveal.value.coerceIn(0f, 1f) * dragFactor
                    }
                    .background(Color.Black.copy(alpha = scrimAlpha))
                    .then(scrimInput),
            )
            BoxWithConstraints(
                Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)),
                contentAlignment = Alignment.BottomCenter,
            ) {
                val fontScale = density.fontScale.coerceAtLeast(1f)
                // 基于不含 imePadding 的外层可用高度判定滚动模式，避免键盘弹出时中途切换 ScrollState。
                val scrollWholeSheet = maxHeight < 144.dp + 84.dp * fontScale
                Surface(
                    modifier = Modifier.fillMaxWidth()
                        .onSizeChanged { drag.height = it.height }
                        .graphicsLayer {
                            val shown = reveal.value.coerceIn(0f, 1f)
                            translationY = if (reduced) drag.offset else
                                drag.offset * shown + size.height * (1f - shown)
                        }
                        .then(exitGuard)
                        .semantics { paneTitle = title }
                        .pointerInput(Unit) {
                            // draggable 的停止回调也会收到取消，只有真实抬手才接受关闭。
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                drag.released = false
                                try {
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        if (event.changes.none { it.pressed }) {
                                            drag.released = event.changes.any { it.changedToUp() }
                                            break
                                        }
                                    }
                                } finally {
                                    if (!drag.released) settleDrag(false, 0f)
                                }
                            }
                        }
                        .draggable(
                            state = draggable,
                            orientation = Orientation.Vertical,
                            enabled = interactive,
                            onDragStopped = { settleDrag(drag.released, it) },
                        )
                        .nestedScroll(nestedScroll),
                    shape = RoundedCornerShape(
                        topStart = DawnDesignTokens.RadiusSheet,
                        topEnd = DawnDesignTokens.RadiusSheet,
                        bottomStart = 0.dp,
                        bottomEnd = 0.dp,
                    ),
                    color = palette.sheet,
                    contentColor = palette.primaryText,
                ) {
                    Box(
                        Modifier.fillMaxWidth().imePadding().navigationBarsPadding()
                            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                            .padding(horizontal = 16.dp),
                    ) {
                        val sheetScrollModifier = if (scrollWholeSheet) Modifier.verticalScroll(wholeSheetScroll) else Modifier
                        val bodyScrollModifier = if (scrollWholeSheet) Modifier else Modifier.verticalScroll(bodyScroll)
                        Column(Modifier.fillMaxWidth().then(sheetScrollModifier)) {
                            Box(Modifier.fillMaxWidth().height(20.dp), contentAlignment = Alignment.Center) {
                                Box(Modifier.size(width = 36.dp, height = 4.dp)
                                    .background(palette.secondaryText.copy(alpha = 0.36f), CircleShape))
                            }
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                leading?.invoke()
                                Column(Modifier.weight(1f)) {
                                    DawnFeedbackTitle(
                                        title, ready = !closing && !delivered,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    )
                                    subtitle?.invoke()
                                }
                                IconButton(onClick = dismiss, enabled = interactive, modifier = Modifier.size(48.dp)) {
                                    Icon(
                                        Icons.Rounded.Close,
                                        contentDescription = stringResource(R.string.dawn_close),
                                        tint = palette.secondaryText,
                                    )
                                }
                            }
                            CompositionLocalProvider(LocalSnapSheetInteractive provides (!closing && !delivered)) {
                                header?.invoke(this)
                                // 正常视口中只有正文使用剩余高度，紧凑模式由外层统一滚动。
                                Column(
                                    Modifier.fillMaxWidth().then(bodyScrollModifier).padding(bottom = 14.dp),
                                    content = content,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 手势与回弹只通过合成层读取位移，路由高度量测不依赖拖动帧。 */
private class CourseSheetDrag {
    var offset by mutableFloatStateOf(0f)
    var height = 0
    var released = false
    var rebound: Job? = null

    fun consume(delta: Float): Float {
        rebound?.cancel()
        val previous = offset
        offset = (previous + delta).coerceAtLeast(0f)
        return offset - previous
    }
}
