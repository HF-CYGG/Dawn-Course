package com.dawncourse.core.ui.feedback

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import com.dawncourse.core.ui.R
import com.dawncourse.core.ui.components.DawnGlyphTone
import com.dawncourse.core.ui.components.dawnGlyphColors
import com.dawncourse.core.ui.theme.DawnFeedbackTokens
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.rememberDawnSettingsSurfacePalette
import com.dawncourse.core.ui.theme.rememberDawnSyncBackupPalette
import com.dawncourse.core.ui.theme.LocalReducedMotion
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** 主题可提供 `true`，以跟随应用的减少透明度设置。 */
val LocalDawnFeedbackSolidSurface = staticCompositionLocalOf { false }

/**
 * 在同一窗口的最前层渲染轻提示。根宿主和共享窗壳已内置本组件。
 * 只有提示自身的滑动和按钮区域参与触控处理，空白区域继续由下层内容处理。
 */
@Composable
fun DawnToastHost(
    controller: DawnFeedbackController,
    modifier: Modifier = Modifier,
) {
    val entries by controller.toasts.collectAsState()
    if (entries.isNotEmpty()) {
        Box(modifier.fillMaxSize()) {
            for (placement in DawnToastPlacement.entries) {
                val group = entries.filter { it.placement == placement }
                if (group.isEmpty()) continue
                val top = placement == DawnToastPlacement.Top
                val edge = if (top) WindowInsetsSides.Top else WindowInsetsSides.Bottom
                DawnToastStack(
                    group, controller,
                    Modifier.align(if (top) Alignment.TopCenter else Alignment.BottomCenter)
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(edge + WindowInsetsSides.Horizontal))
                        .padding(
                            top = if (top) DawnFeedbackTokens.ToastTopGap else 0.dp,
                            bottom = if (top) 0.dp else 18.dp,
                        ),
                )
            }
        }
    }
}

@Composable
internal fun DawnToastStack(
    entries: List<ToastEntry>,
    controller: DawnFeedbackController,
    modifier: Modifier = Modifier,
    keyboardEntryId: Long? = null,
    keyboardFocus: FocusRequester? = null,
    onInteraction: () -> Unit = {},
) {
    Column(
        modifier.padding(horizontal = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val ordered = if (entries.firstOrNull()?.placement == DawnToastPlacement.Bottom) entries
            else entries.asReversed()
        for (entry in ordered) key(entry.id) {
            DawnToast(
                entry,
                keyboardFocus = keyboardFocus.takeIf { entry.id == keyboardEntryId },
                onInteractionPause = { controller.pauseToastInteraction(entry.id) },
                onInteractionResume = { controller.resumeToastInteraction(entry.id) },
                onDismiss = {
                    onInteraction()
                    controller.finishToast(entry.id)
                },
            ) {
                onInteraction()
                controller.finishToast(entry.id, runAction = true)
            }
        }
    }
}

@Composable
private fun DawnToast(
    entry: ToastEntry,
    keyboardFocus: FocusRequester?,
    onInteractionPause: () -> Unit,
    onInteractionResume: () -> Unit,
    onDismiss: () -> Unit,
    onAction: () -> Unit,
) {
    val colors = rememberDawnSettingsSurfacePalette()
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val solid = LocalDawnFeedbackSolidSurface.current || Build.VERSION.SDK_INT <= Build.VERSION_CODES.S
    val reduced = LocalReducedMotion.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val color = if (dark) colors.block else colors.card
    val compact = entry.placement == DawnToastPlacement.Bottom &&
        entry.kind == FeedbackKind.SUCCESS && entry.actionLabel == null
    val sync = if (compact) rememberDawnSyncBackupPalette() else null
    val firstPresentation = remember(entry) { !entry.presented }
    val alpha = remember(entry) { Animatable(if (firstPresentation) 0f else 1f) }
    val translation = remember(entry.id) { Animatable(0f) }
    val dismissDrag = remember(entry.id, entry.placement) { ToastSwipe(entry.placement) }
    val firstControl = if (keyboardFocus == null) Modifier else Modifier.focusRequester(keyboardFocus)
    var dismissing by remember(entry.id) { mutableStateOf(false) }
    val requestDismiss: () -> Unit = {
        if (!dismissing) dismissing = true
    }
    DisposableEffect(entry.id) {
        onDispose { onInteractionResume() }
    }
    LaunchedEffect(reduced, dismissing) {
        if (dismissing) {
            // 退场动画期间锁定自动关闭倒计时，避免剩余时间短于退场动画时中途卸载截断动效。
            onInteractionPause()
            val exitDistance = with(density) { 18.dp.toPx() }
            val exitDirection = if (entry.placement == DawnToastPlacement.Bottom) 1f else -1f
            val exitTarget = if (entry.placement == DawnToastPlacement.Bottom) {
                maxOf(translation.value, 0f) + exitDistance * exitDirection
            } else {
                minOf(translation.value, 0f) + exitDistance * exitDirection
            }
            val duration = if (reduced) DawnMotionTokens.DURATION_REDUCED_MS else DawnMotionTokens.DURATION_MENU_EXIT_MS
            coroutineScope {
                launch {
                    alpha.animateTo(0f, tween(duration, easing = DawnMotionTokens.EaseOutStrong))
                }
                if (!reduced) {
                    launch {
                        translation.animateTo(exitTarget, tween(duration, easing = DawnMotionTokens.EaseOutStrong))
                    }
                }
            }
            onDismiss()
            return@LaunchedEffect
        }
        // 同一条提示切到前窗时保持原截止时间，并跳过再次播报和入场。
        if (entry.presented) {
            alpha.snapTo(1f)
            return@LaunchedEffect
        }
        entry.presented = true
        alpha.animateTo(
            1f,
            if (reduced) tween(DawnMotionTokens.DURATION_REDUCED_MS) else DawnMotionTokens.dialogEnterSpring(),
        )
    }
    Surface(
        modifier = Modifier.widthIn(max = 480.dp).graphicsLayer {
            this.alpha = alpha.value
            translationY = if (reduced) 0f else translation.value
        }.pointerInput(entry.id) {
            // 统一由 Initial 阶段管理交互暂停与恢复，避免多手势节点竞争恢复倒计时。
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.changes.any { it.pressed }) {
                        onInteractionPause()
                        try {
                            while (true) {
                                val next = awaitPointerEvent(PointerEventPass.Initial)
                                if (next.changes.none { it.pressed }) break
                            }
                        } finally {
                            if (!dismissing) onInteractionResume()
                        }
                    }
                }
            }
        }.pointerInput(entry.id, entry.placement, reduced) {
            val threshold = 24.dp.toPx()
            val rebound: () -> Unit = {
                scope.launch {
                    if (reduced) translation.snapTo(0f)
                    else translation.animateTo(0f, DawnMotionTokens.snappySpring())
                }
            }
            detectVerticalDragGestures(
                onDragStart = {
                    dismissDrag.reset()
                },
                onDragEnd = {
                    if (dismissDrag.shouldDismiss(threshold)) {
                        requestDismiss()
                    } else {
                        rebound()
                    }
                },
                onDragCancel = {
                    rebound()
                },
            ) { change, delta ->
                if (!dismissing) {
                    change.consume()
                    val target = dismissDrag.drag(delta)
                    scope.launch { translation.snapTo(target) }
                }
            }
        },
        color = if (compact) Color.Transparent else color.copy(alpha = if (solid) 1f else if (dark) 0.88f else 0.92f),
        contentColor = sync?.textPrimary ?: colors.onSurface,
        shape = if (compact) CircleShape else RoundedCornerShape(DawnFeedbackTokens.InlineRadius),
        border = if (compact) null else BorderStroke(0.5.dp, colors.divider),
    ) {
        if (sync != null) {
            Box(
                firstControl.heightIn(min = 48.dp).clickable(
                    enabled = !dismissing,
                    onClickLabel = stringResource(R.string.dawn_feedback_dismiss_toast),
                    role = Role.Button,
                    onClick = requestDismiss,
                ),
                contentAlignment = Alignment.BottomCenter,
            ) {
                Text(
                    entry.message,
                    Modifier.background(sync.surfaceL3, CircleShape).padding(horizontal = 16.dp, vertical = 9.dp)
                        .then(if (firstPresentation) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier),
                    fontSize = 12.5.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium,
                )
            }
            return@Surface
        }
        Row(
            Modifier.heightIn(min = 48.dp).padding(start = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FeedbackIcon(entry.kind, Modifier.size(16.dp))
            Text(
                entry.message,
                Modifier.weight(1f, fill = false).padding(vertical = 8.dp).then(
                    if (firstPresentation) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (entry.actionLabel != null) {
                TextButton(
                    onClick = onAction,
                    enabled = !dismissing,
                    modifier = firstControl.widthIn(max = 104.dp).heightIn(min = 48.dp),
                ) {
                    Text(entry.actionLabel)
                }
            }
            val closeModifier = if (entry.actionLabel == null) firstControl else Modifier
            IconButton(onClick = requestDismiss, enabled = !dismissing, modifier = closeModifier.size(48.dp)) {
                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.dawn_feedback_dismiss_toast))
            }
        }
    }
}

internal class ToastSwipe(private val placement: DawnToastPlacement = DawnToastPlacement.Top) {
    private var offset = 0f

    fun reset() { offset = 0f }

    fun drag(delta: Float): Float {
        offset = if (placement == DawnToastPlacement.Bottom) {
            (offset + delta).coerceAtLeast(0f)
        } else {
            (offset + delta).coerceAtMost(0f)
        }
        return offset
    }

    fun shouldDismiss(threshold: Float): Boolean =
        if (placement == DawnToastPlacement.Bottom) offset >= threshold else offset <= -threshold
}

@Composable
internal fun feedbackAccent(kind: FeedbackKind) = when (kind) {
    FeedbackKind.INFO -> MaterialTheme.colorScheme.primary
    FeedbackKind.SUCCESS -> dawnGlyphColors(DawnGlyphTone.Teal).contentColor
    FeedbackKind.WARNING -> dawnGlyphColors(DawnGlyphTone.Amber).contentColor
    FeedbackKind.ERROR -> MaterialTheme.colorScheme.error
}

@Composable
internal fun FeedbackIcon(kind: FeedbackKind, modifier: Modifier = Modifier) {
    val (image, description) = when (kind) {
        FeedbackKind.INFO -> Icons.Rounded.Info to R.string.dawn_feedback_info
        FeedbackKind.SUCCESS -> Icons.Rounded.CheckCircle to R.string.dawn_feedback_success
        FeedbackKind.WARNING -> Icons.Rounded.WarningAmber to R.string.dawn_feedback_warning
        FeedbackKind.ERROR -> Icons.Rounded.ErrorOutline to R.string.dawn_feedback_error
    }
    Icon(image, contentDescription = stringResource(description), modifier = modifier, tint = feedbackAccent(kind))
}
