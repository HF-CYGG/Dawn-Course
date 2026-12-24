package com.dawncourse.core.ui.feedback

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.DawnUpdateTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.rememberDawnUpdatePalette

/**
 * 发布和诊断共用的贴底窗口。关闭动作返回 true 时业务应移除窗口，返回 false 时从退场位置恢复。
 * [onClosingChanged] 在接收关闭意图时同步通知底页；窗口移除或关闭撤销时复位。
 * [body] 应为可访问标题应用收到的焦点修饰符。[returnFocusRequester] 对应父窗口中的触发控件。
 */
@Composable
fun DawnUpdateSheet(
    title: String,
    ambient: Color,
    canDismiss: Boolean,
    onDismiss: () -> Boolean,
    onClosingChanged: ((Boolean) -> Unit)?,
    returnFocusRequester: FocusRequester?,
    body: @Composable (
        enabled: Boolean,
        wholeSheetScrolls: Boolean,
        close: (() -> Boolean) -> Unit,
        titleFocus: Modifier,
    ) -> Unit,
    footer: @Composable (enabled: Boolean, close: (() -> Boolean) -> Unit) -> Unit,
) {
    val reducedMotion = LocalReducedMotion.current
    val palette = rememberDawnUpdatePalette()
    val latestDismiss by rememberUpdatedState(onDismiss)
    val latestCanDismiss by rememberUpdatedState(canDismiss)
    val closingChanged by rememberUpdatedState(onClosingChanged)
    val returnFocus = rememberDawnFeedbackFocusReturn(returnFocusRequester)
    var pendingClose by remember { mutableStateOf<(() -> Boolean)?>(null) }
    var delivered by remember { mutableStateOf(false) }
    val reveal = remember { Animatable(0f) }
    val fullyRevealed by remember { derivedStateOf { reveal.value >= 1f } }

    val close: (() -> Boolean) -> Unit = { action ->
        if (latestCanDismiss && pendingClose == null && !delivered) {
            pendingClose = action
            closingChanged?.invoke(true)
        }
    }
    val closing = pendingClose != null
    val enabled = !closing && !delivered
    // 原生返回和遮罩在实际点击时取当前回调，退场期间保持这一业务对象。
    val dismiss = { close(latestDismiss) }

    fun restoreAfterRejectedClose() {
        pendingClose = null
        closingChanged?.invoke(false)
    }

    DisposableEffect(Unit) {
        onDispose { if (pendingClose != null) closingChanged?.invoke(false) }
    }
    LaunchedEffect(closing, canDismiss, reducedMotion) {
        if (delivered) return@LaunchedEffect
        if (closing && !canDismiss) {
            restoreAfterRejectedClose()
            return@LaunchedEffect
        }
        reveal.animateTo(
            targetValue = if (closing) 0f else 1f,
            animationSpec = tween(
                durationMillis = if (reducedMotion) DawnMotionTokens.DURATION_REDUCED_MS
                else DawnMotionTokens.DURATION_UPDATE_SHEET_MS,
                easing = DawnMotionTokens.EaseDrawer,
            ),
        )
        val action = pendingClose
        if (closing && action != null) {
            if (latestCanDismiss && action()) {
                delivered = true
                returnFocus()
            } else {
                restoreAfterRejectedClose()
            }
        }
    }

    DawnModalWindow(
        onDismissRequest = dismiss,
        properties = DialogProperties(
            dismissOnBackPress = canDismiss && enabled,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { window?.setDimAmount(0f) }
        val titleFocusRequester = remember { FocusRequester() }
        RequestDawnFeedbackInitialFocus(titleFocusRequester, ready = enabled && fullyRevealed)
        val titleFocus = Modifier.focusRequester(titleFocusRequester).focusable(enabled = enabled)
        val scrimInput = if (canDismiss && enabled) Modifier.pointerInput(Unit) {
            detectTapGestures { dismiss() }
        } else Modifier

        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier.matchParentSize()
                    .graphicsLayer { alpha = reveal.value.coerceIn(0f, 1f) }
                    .background(palette.scrim)
                    .then(scrimInput),
            )
            BoxWithConstraints(
                modifier = Modifier.fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)),
                contentAlignment = Alignment.BottomCenter,
            ) {
                val wholeSheetScrolls = maxHeight < 480.dp || LocalDensity.current.fontScale >= 1.4f
                val scroll = rememberScrollState()
                val shape = RoundedCornerShape(
                    topStart = DawnUpdateTokens.SheetTop,
                    topEnd = DawnUpdateTokens.SheetTop,
                )
                Surface(
                    modifier = Modifier.fillMaxWidth()
                        .graphicsLayer {
                            val shown = reveal.value.coerceIn(0f, 1f)
                            if (reducedMotion) alpha = shown else translationY = size.height * (1f - shown)
                        }
                        .semantics {
                            if (enabled) paneTitle = title else hideFromAccessibility()
                        },
                    shape = shape,
                    color = palette.surfaceL1,
                    contentColor = palette.textPrimary,
                    shadowElevation = 18.dp,
                ) {
                    val sheetScroll = if (wholeSheetScrolls) Modifier.verticalScroll(scroll, enabled) else Modifier
                    Column(
                        Modifier.drawBehind {
                            val center = Offset(size.width / 2f, 5.dp.toPx())
                            scale(scaleX = 130f / 75f, scaleY = 1f, pivot = center) {
                                drawCircle(
                                    brush = Brush.radialGradient(
                                        colors = listOf(ambient, Color.Transparent),
                                        center = center,
                                        radius = 54.dp.toPx(),
                                    ),
                                    radius = 54.dp.toPx(),
                                    center = center,
                                )
                            }
                            drawLine(
                                color = palette.hairlineStrong,
                                start = Offset(0f, 0.5.dp.toPx()),
                                end = Offset(size.width, 0.5.dp.toPx()),
                                strokeWidth = 1.dp.toPx(),
                            )
                        }
                            .windowInsetsPadding(WindowInsets.safeDrawing.only(
                                WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal,
                            ))
                            .then(sheetScroll)
                            .padding(start = 22.dp, top = 10.dp, end = 22.dp, bottom = 8.dp),
                    ) {
                        if (wholeSheetScrolls) {
                            body(enabled, true, close, titleFocus)
                        } else {
                            Box(Modifier.weight(1f, fill = false).verticalScroll(scroll, enabled)) {
                                body(enabled, false, close, titleFocus)
                            }
                        }
                        footer(enabled, close)
                    }
                }
            }
        }
    }
}
