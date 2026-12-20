package com.dawncourse.core.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.SecureFlagPolicy
import com.dawncourse.core.ui.R
import com.dawncourse.core.ui.feedback.DawnModalWindow
import com.dawncourse.core.ui.feedback.RequestDawnFeedbackInitialFocus
import com.dawncourse.core.ui.feedback.rememberDawnFeedbackFocusReturn
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.rememberDawnSyncBackupPalette
import kotlinx.coroutines.launch

/** 同步与备份的全宽原生抽屉。敏感表单通过 [securePolicy] 在窗口层禁用捕获。 */
@Composable
fun DawnSyncSheet(
    title: String,
    onDismissRequest: () -> Unit,
    isBusy: Boolean = false,
    securePolicy: SecureFlagPolicy = SecureFlagPolicy.Inherit,
    closeAtEnd: Boolean = false,
    returnFocusRequester: FocusRequester? = null,
    headerAction: (@Composable (enabled: Boolean) -> Unit)? = null,
    content: @Composable ColumnScope.(enabled: Boolean, dismiss: () -> Unit) -> Unit,
) {
    val palette = rememberDawnSyncBackupPalette()
    val reduced = LocalReducedMotion.current
    val latestBusy by rememberUpdatedState(isBusy)
    val latestDismiss by rememberUpdatedState(onDismissRequest)
    val returnFocus = rememberDawnFeedbackFocusReturn(returnFocusRequester)
    val reveal = remember { Animatable(0f) }
    var closing by remember { mutableStateOf(false) }
    val dragOffset = remember { Animatable(0f) }
    val dragScope = rememberCoroutineScope()
    val enabled = !isBusy && !closing
    val dismiss: () -> Unit = { if (!latestBusy && !closing) closing = true }
    val titleFocus = remember { FocusRequester() }

    LaunchedEffect(closing, isBusy, reduced) {
        if (closing && latestBusy) {
            closing = false
            dragOffset.snapTo(0f)
        }
        reveal.animateTo(
            targetValue = if (closing) 0f else 1f,
            animationSpec = tween(
                if (reduced) DawnMotionTokens.DURATION_REDUCED_MS else DawnMotionTokens.DURATION_SYNC_DRAWER_MS,
                easing = DawnMotionTokens.EaseSyncDrawer,
            ),
        )
        if (closing && !latestBusy) {
            returnFocus()
            latestDismiss()
        }
    }

    DawnModalWindow(
        onDismissRequest = dismiss,
        properties = DialogProperties(
            dismissOnBackPress = enabled,
            dismissOnClickOutside = false,
            securePolicy = securePolicy,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { window?.setDimAmount(0f) }
        val fullyRevealed by remember { derivedStateOf { reveal.value >= 1f } }
        RequestDawnFeedbackInitialFocus(titleFocus, ready = enabled && fullyRevealed)
        val latestScrimDismiss by rememberUpdatedState(dismiss)
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier.matchParentSize().graphicsLayer { alpha = reveal.value }
                    .background(palette.scrim)
                    .pointerInput(Unit) { detectTapGestures { latestScrimDismiss() } },
            )
            BoxWithConstraints(
                Modifier.fillMaxSize().windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                ),
                contentAlignment = Alignment.BottomCenter,
            ) {
                val maxSheetHeight = if (maxHeight < 480.dp || LocalDensity.current.fontScale >= 1.4f) {
                    maxHeight
                } else {
                    maxHeight * 0.82f
                }
                Surface(
                    modifier = Modifier.fillMaxWidth().heightIn(max = maxSheetHeight)
                        .graphicsLayer {
                            if (reduced) alpha = reveal.value
                            else translationY = size.height * (1f - reveal.value) + dragOffset.value
                        }
                        .semantics {
                            if (closing) hideFromAccessibility() else paneTitle = title
                        }
                        .pointerInput(Unit) {
                            // 空白区域挡住背板点击，事件消费仍交给表单、滚动和长按控件。
                            awaitPointerEventScope {
                                while (true) awaitPointerEvent(PointerEventPass.Final)
                            }
                        },
                    shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                    color = palette.surfaceL0,
                    contentColor = palette.textPrimary,
                ) {
                    Column(
                        Modifier.navigationBarsPadding().imePadding().verticalScroll(rememberScrollState())
                            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 22.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        val handleDragOffset: (Float) -> Unit = { next ->
                            // 触发关闭后保留松手位移避免退场首帧跳变；未达阈值松手归零时使用临界阻尼弹簧平滑回弹。
                            if (!reduced && !closing) {
                                dragScope.launch {
                                    if (next == 0f && dragOffset.value > 0f) {
                                        dragOffset.animateTo(0f, DawnMotionTokens.courseSheetReboundSpec())
                                    } else {
                                        dragOffset.snapTo(next)
                                    }
                                }
                            }
                        }
                        Box(
                            Modifier.fillMaxWidth().height(20.dp).dawnModalDismissGesture(
                                enabled = enabled,
                                onDismiss = dismiss,
                                onDragOffsetChanged = handleDragOffset,
                            ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                Modifier.size(width = 34.dp, height = 4.dp)
                                    .background(palette.surfaceL3, CircleShape),
                            )
                        }
                        Row(
                            Modifier.fillMaxWidth().padding(bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (!closeAtEnd) SyncCloseButton(enabled, dismiss)
                            Text(
                                title,
                                Modifier.weight(1f)
                                    .dawnModalDismissGesture(
                                        enabled = enabled,
                                        onDismiss = dismiss,
                                        onDragOffsetChanged = handleDragOffset,
                                    )
                                    .focusRequester(titleFocus).focusable(enabled = enabled)
                                    .semantics { heading() },
                                color = palette.textPrimary, fontSize = 16.sp, lineHeight = 21.sp,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = if (closeAtEnd) TextAlign.Start else TextAlign.Center,
                            )
                            if (closeAtEnd) SyncCloseButton(enabled, dismiss)
                            else if (headerAction != null) headerAction(enabled)
                            else Spacer(Modifier.size(48.dp))
                        }
                        content(enabled, dismiss)
                    }
                }
            }
        }
    }
}

@Composable
private fun SyncCloseButton(enabled: Boolean, dismiss: () -> Unit) {
    IconButton(dismiss, Modifier.size(48.dp), enabled = enabled) {
        Icon(
            Icons.Default.Close, stringResource(R.string.dawn_close), Modifier.size(18.dp),
            tint = rememberDawnSyncBackupPalette().textPrimary,
        )
    }
}
