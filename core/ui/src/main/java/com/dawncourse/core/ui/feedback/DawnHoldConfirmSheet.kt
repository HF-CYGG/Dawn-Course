package com.dawncourse.core.ui.feedback

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.dawncourse.core.ui.R
import com.dawncourse.core.ui.components.DawnSyncNeutralButton
import com.dawncourse.core.ui.components.DawnSyncSheet
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.rememberDawnSyncBackupPalette
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 在同一抽屉内显示高危操作的后果、可选预览与长按确认。
 *
 * [targetKey] 必须随业务操作目标变化。更换目标、离开前台、取消或窗口失焦均清除当前确认。
 * 预览尚未就绪时将 [confirmEnabled] 置为 `false`。提交后由调用方移除抽屉或映射 [isBusy]。
 * [returnFocusRequester] 可绑定原窗口中的触发控件，仅在用户取消后恢复输入焦点。
 */
@Composable
fun DawnHoldConfirmSheet(
    onDismissRequest: () -> Unit,
    title: String,
    message: String,
    onConfirm: () -> Unit,
    holdLabel: String? = null,
    targetKey: Any = Unit,
    isBusy: Boolean = false,
    confirmEnabled: Boolean = true,
    securePolicy: SecureFlagPolicy = SecureFlagPolicy.Inherit,
    returnFocusRequester: FocusRequester? = null,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    val returnFocus = rememberDawnFeedbackFocusReturn(returnFocusRequester)
    DawnSnapSheet(
        onDismissRequest = {
            returnFocus()
            onDismissRequest()
        },
        title = title,
        isBusy = isBusy,
        securePolicy = securePolicy,
        footer = {
            HoldConfirmButton(
                label = holdLabel ?: stringResource(R.string.dawn_feedback_hold),
                enabled = confirmEnabled && !isBusy && LocalSnapSheetInteractive.current,
                targetKey = targetKey,
                onConfirm = onConfirm,
            )
        },
    ) {
        Text(message, style = MaterialTheme.typography.bodyMedium)
        content()
    }
}

/** 同步页的双按钮高危抽屉，共用原有长按、按键和无障碍提交闸门。 */
@Composable
fun DawnSyncHoldConfirmSheet(
    title: String,
    message: String,
    holdLabel: String,
    targetKey: Any,
    isBusy: Boolean,
    onDismissRequest: () -> Unit,
    onConfirm: () -> Unit,
    returnFocusRequester: FocusRequester? = null,
) {
    val palette = rememberDawnSyncBackupPalette()
    DawnSyncSheet(
        title, onDismissRequest, isBusy, closeAtEnd = true, returnFocusRequester = returnFocusRequester,
    ) { enabled, dismiss ->
        Text(
            message, Modifier.padding(horizontal = 4.dp),
            color = palette.textSecondary, fontSize = 13.5.sp, lineHeight = 21.sp,
        )
        Row(
            Modifier.fillMaxWidth().padding(top = 6.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DawnSyncNeutralButton(
                stringResource(R.string.dawn_cancel), dismiss, Modifier.weight(1f), enabled, actionRow = true,
            )
            HoldConfirmButton(holdLabel, enabled, targetKey, onConfirm, Modifier.weight(1f), syncStyle = true)
        }
    }
}

private const val HOLD_DURATION_MS = 1200L

internal class HoldAttempt(val input: Any, val startedAt: Long)

internal data class HoldState(
    val attempt: HoldAttempt? = null,
    val accessibilityArmed: Boolean = false,
    val committed: Boolean = false,
)

/** 手势和无障碍路径共用提交闸门，取消后旧计时任务不能提交。 */
internal class HoldDecision {
    private val mutableState = MutableStateFlow(HoldState())
    val state = mutableState.asStateFlow()
    val current: HoldState get() = state.value

    fun begin(input: Any, now: Long) {
        if (current.committed || current.attempt != null) return
        mutableState.value = HoldState(attempt = HoldAttempt(input, now))
    }

    fun cancel(input: Any) {
        if (current.attempt?.input == input) cancelAll()
    }

    fun cancelAll() {
        mutableState.value = HoldState(committed = current.committed)
    }

    fun finish(expected: HoldAttempt, now: Long): Boolean {
        if (current.committed || current.attempt !== expected || now - expected.startedAt < HOLD_DURATION_MS) return false
        mutableState.value = HoldState(committed = true)
        return true
    }

    fun activateAccessibility(reviewPresented: Boolean): Boolean {
        if (current.committed || current.attempt != null || current.accessibilityArmed != reviewPresented) return false
        if (!reviewPresented) {
            mutableState.value = HoldState(accessibilityArmed = true)
            return false
        }
        mutableState.value = HoldState(committed = true)
        return true
    }
}

@Composable
private fun HoldConfirmButton(
    label: String,
    enabled: Boolean,
    targetKey: Any,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    syncStyle: Boolean = false,
) {
    val decision = remember(targetKey) { HoldDecision() }
    val holdState by decision.state.collectAsState()
    val currentDecision by rememberUpdatedState(decision)
    val isEnabled by rememberUpdatedState(enabled)
    val confirm by rememberUpdatedState(onConfirm)
    val windowInfo = LocalWindowInfo.current
    val view = LocalView.current
    val owner = LocalLifecycleOwner.current
    val haptic = LocalHapticFeedback.current
    val canProceed = {
        isEnabled && currentDecision === decision && windowInfo.isWindowFocused &&
            owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    }
    val submit = {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        confirm()
    }
    DisposableEffect(owner, view, decision) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) decision.cancelAll()
        }
        owner.lifecycle.addObserver(observer)
        val focusListener = android.view.ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            if (!focused) decision.cancelAll()
        }
        view.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            view.viewTreeObserver.removeOnWindowFocusChangeListener(focusListener)
            decision.cancelAll()
        }
    }
    LaunchedEffect(enabled, windowInfo.isWindowFocused, decision) {
        if (!enabled || !windowInfo.isWindowFocused) decision.cancelAll()
    }
    val attempt = holdState.attempt
    LaunchedEffect(attempt) {
        if (attempt != null) {
            val remaining = (HOLD_DURATION_MS - (SystemClock.uptimeMillis() - attempt.startedAt)).coerceAtLeast(0L)
            delay(remaining)
            if (canProceed() && decision.finish(attempt, SystemClock.uptimeMillis())) submit()
        }
    }
    val reduced = LocalReducedMotion.current
    val pressFraction = remember(decision) { Animatable(0f) }
    LaunchedEffect(attempt, reduced) {
        if (attempt == null) {
            if (reduced || pressFraction.value <= 0f) {
                pressFraction.snapTo(0f)
            } else {
                // 提前松手时平滑回退归零，避免进度条瞬断消失。
                pressFraction.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(DawnMotionTokens.DURATION_QUICK_MS, easing = DawnMotionTokens.EaseOutStrong),
                )
            }
        } else if (reduced) {
            pressFraction.snapTo(0f)
        } else {
            val elapsed = (SystemClock.uptimeMillis() - attempt.startedAt).coerceAtLeast(0L)
            val initial = (elapsed / HOLD_DURATION_MS.toFloat()).coerceIn(0f, 1f)
            val remaining = (HOLD_DURATION_MS - elapsed).coerceAtLeast(0L).toInt()
            pressFraction.snapTo(initial)
            if (remaining > 0) {
                pressFraction.animateTo(1f, tween(remaining, easing = LinearEasing))
            }
        }
    }

    val armed = holdState.accessibilityArmed
    val state = when {
        armed -> stringResource(R.string.dawn_feedback_hold_accessibility_warning)
        attempt != null -> stringResource(R.string.dawn_feedback_holding)
        else -> null
    }
    val buttonText = if (armed) stringResource(R.string.dawn_feedback_hold_accessibility_commit) else label
    val accessibilityAction = if (armed) buttonText else stringResource(R.string.dawn_feedback_hold_accessibility_first)
    val interactive = enabled && !holdState.committed
    var wasFocused by remember(decision) { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    val palette = if (syncStyle) rememberDawnSyncBackupPalette() else null
    val shape = if (syncStyle) RoundedCornerShape(12.dp) else CircleShape
    val actionColor = palette?.danger ?: scheme.error
    val actionBackground = if (interactive) palette?.dangerSoft ?: scheme.errorContainer
        else palette?.surfaceL2 ?: scheme.surfaceContainerHighest
    val focusColor = palette?.accent ?: scheme.primary
    Column(modifier) {
        if (armed && state != null) {
            Text(
                state,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(bottom = 8.dp).semantics { liveRegion = LiveRegionMode.Assertive },
            )
        }
        Box(
            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .clip(shape)
                .then(if (syncStyle) Modifier else Modifier.background(actionBackground))
                .then(if (wasFocused) Modifier.border(2.dp, focusColor, shape) else Modifier)
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    if (!interactive) disabled()
                    if (interactive) onClick(label = accessibilityAction) {
                        val current = decision.current
                        if (!canProceed() || current.committed || current.attempt != null ||
                            current.accessibilityArmed != armed
                        ) {
                            false
                        } else {
                            if (decision.activateAccessibility(reviewPresented = armed)) submit()
                            true
                        }
                    }
                }
                .onFocusChanged {
                    if (wasFocused && !it.isFocused) decision.cancelAll()
                    wasFocused = it.isFocused
                }
                .onKeyEvent { event ->
                    val key = event.key
                    if (key !in holdKeys || !interactive) return@onKeyEvent false
                    when (event.type) {
                        KeyEventType.KeyDown -> if (event.nativeKeyEvent.repeatCount == 0 && canProceed()) {
                            decision.begin(key, SystemClock.uptimeMillis())
                            if (decision.current.attempt?.input == key) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                        }
                        KeyEventType.KeyUp -> decision.cancel(key)
                    }
                    true
                }
                .focusable(enabled = interactive)
                .pointerInput(decision, interactive) {
                    if (!interactive) return@pointerInput
                    val slop = viewConfiguration.touchSlop
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        if (!canProceed()) return@awaitEachGesture
                        val input = down.id
                        decision.begin(input, SystemClock.uptimeMillis())
                        if (decision.current.attempt?.input == input) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        try {
                            while (decision.current.attempt?.input == input) {
                                val event = awaitPointerEvent(PointerEventPass.Final)
                                val change = event.changes.firstOrNull { it.id == input } ?: break
                                val (x, y) = change.position
                                // 为边缘微颤预留 touchSlop 容差，避免手指轻压误判越界取消。
                                if (!change.pressed || change.isConsumed || event.changes.count { it.pressed } > 1 ||
                                    x < -slop || y < -slop || x >= size.width + slop || y >= size.height + slop
                                ) break
                            }
                        } finally {
                            decision.cancel(input)
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                if (syncStyle) Modifier.fillMaxWidth().heightIn(min = 42.dp).clip(shape).background(actionBackground)
                else Modifier.fillMaxWidth().heightIn(min = 48.dp),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.matchParentSize()) {
                    val width = size.width * pressFraction.value
                    val x = if (layoutDirection == LayoutDirection.Rtl) size.width - width else 0f
                    drawRect(actionColor.copy(alpha = 0.24f), topLeft = Offset(x, 0f), size = Size(width, size.height))
                }
                Text(
                    if (attempt != null && reduced && state != null) state else buttonText,
                    Modifier.padding(horizontal = if (syncStyle) 12.dp else 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.labelLarge,
                    textAlign = TextAlign.Center,
                    color = if (interactive) palette?.danger ?: scheme.onErrorContainer
                        else palette?.textSecondary ?: scheme.onSurfaceVariant,
                )
            }
        }
    }
}

private val holdKeys = setOf(Key.Enter, Key.NumPadEnter, Key.Spacebar, Key.DirectionCenter)
