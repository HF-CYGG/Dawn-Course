package com.dawncourse.core.ui.feedback

import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.KeyboardShortcutInfo
import android.view.Menu
import android.view.Window
import android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
import android.view.WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.dawncourse.core.ui.R
import com.dawncourse.core.ui.theme.DawnFeedbackTokens

/** 原生窄窗内的提示浮层仅按用户的键盘指令临时获得窗口焦点。 */
@Composable
internal fun DawnToastPopup(entries: List<ToastEntry>, controller: DawnFeedbackController) {
    val view = LocalView.current
    val window = remember(view) {
        generateSequence(view.parent) { it.parent }.filterIsInstance<DialogWindowProvider>().firstOrNull()?.window
    }
    var requestedEntryId by remember(window) { mutableStateOf<Long?>(null) }
    val leaveKeyboardMode = { requestedEntryId = null }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { leaveKeyboardMode() }
    if (window != null) {
        RegisterToastFocusShortcut(window) { requestedEntryId = controller.toasts.value.lastOrNull()?.id }
    }
    for (placement in DawnToastPlacement.entries) key(placement) {
        val group = entries.filter { it.placement == placement }
        if (group.isNotEmpty()) {
            DawnPlacedToastPopup(
                group, controller, placement,
                requestedEntryId?.takeIf { id -> group.any { it.id == id } }, leaveKeyboardMode,
            )
        }
    }
}

@Composable
private fun DawnPlacedToastPopup(
    entries: List<ToastEntry>,
    controller: DawnFeedbackController,
    placement: DawnToastPlacement,
    keyboardEntryId: Long?,
    leaveKeyboardMode: () -> Unit,
) {
    val density = LocalDensity.current
    val top = placement == DawnToastPlacement.Top
    val safe = WindowInsets.safeDrawing
    val inset = if (top) safe.getTop(density) else safe.getBottom(density)
    val gap = with(density) { (if (top) DawnFeedbackTokens.ToastTopGap else 18.dp).roundToPx() }
    val position = remember(top, inset, gap) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset = IntOffset(
                (windowSize.width - popupContentSize.width) / 2,
                if (top) inset + gap else windowSize.height - popupContentSize.height - inset - gap,
            )
        }
    }
    val keyboardMode = keyboardEntryId != null
    // Android 13 起在 Popup 挂载时登记手势返回。键盘模式重新挂载窗口，提示条目仍由同一控制器持有。
    key(keyboardMode) {
        Popup(
            popupPositionProvider = position,
            onDismissRequest = leaveKeyboardMode,
            properties = if (keyboardMode) {
                PopupProperties(
                    // 即使临时接受键盘焦点，胶囊外的点击也要交给原生前窗。
                    flags = FLAG_NOT_TOUCH_MODAL or FLAG_WATCH_OUTSIDE_TOUCH,
                    inheritSecurePolicy = true,
                    dismissOnBackPress = true,
                    dismissOnClickOutside = true,
                    excludeFromSystemGesture = false,
                )
            } else {
                PopupProperties(
                    focusable = false,
                    dismissOnBackPress = false,
                    dismissOnClickOutside = false,
                    securePolicy = SecureFlagPolicy.Inherit,
                    excludeFromSystemGesture = false,
                )
            },
        ) {
            val focus = remember { FocusRequester() }
            if (keyboardMode) {
                val inputMode = LocalInputModeManager.current
                val focused = LocalWindowInfo.current.isWindowFocused
                LaunchedEffect(inputMode, focused) {
                    // F6 本身未必让 Android 退出触控模式，按钮需要键盘模式才能接焦点。
                    if (focused) inputMode.requestInputMode(InputMode.Keyboard)
                }
                RequestDawnFeedbackInitialFocus(focus, ready = inputMode.inputMode == InputMode.Keyboard)
            }
            DawnToastStack(
                entries = entries,
                controller = controller,
                modifier = if (keyboardMode) Modifier.onPreviewKeyEvent { keyEvent ->
                    if (keyEvent.key != Key.F6 || !keyEvent.nativeKeyEvent.hasNoModifiers()) {
                        false
                    } else {
                        if (keyEvent.type == KeyEventType.KeyUp && !keyEvent.nativeKeyEvent.isCanceled) {
                            leaveKeyboardMode()
                        }
                        true
                    }
                } else Modifier,
                keyboardEntryId = keyboardEntryId,
                keyboardFocus = focus,
                onInteraction = leaveKeyboardMode,
            )
        }
    }
}

@Composable
private fun RegisterToastFocusShortcut(window: Window, requestToastFocus: () -> Unit) {
    val onFocus by rememberUpdatedState(requestToastFocus)
    val groupLabel = stringResource(R.string.dawn_feedback_info)
    val actionLabel = stringResource(R.string.dawn_feedback_focus_shortcut)
    DisposableEffect(window, groupLabel, actionLabel) {
        val previous = window.callback
        if (previous == null) {
            onDispose {}
        } else {
            val callback = object : Window.Callback by previous {
                override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                    if (event.keyCode != KeyEvent.KEYCODE_F6 || !event.hasNoModifiers() ||
                        !window.decorView.hasWindowFocus()
                    ) {
                        return previous.dispatchKeyEvent(event)
                    }
                    if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) onFocus()
                    return true
                }

                override fun onProvideKeyboardShortcuts(
                    data: MutableList<KeyboardShortcutGroup>?,
                    menu: Menu?,
                    deviceId: Int,
                ) {
                    previous.onProvideKeyboardShortcuts(data, menu, deviceId)
                    val shortcut = KeyboardShortcutInfo(actionLabel, KeyEvent.KEYCODE_F6, 0)
                    data?.add(KeyboardShortcutGroup(groupLabel, listOf(shortcut)))
                }
            }
            window.callback = callback
            onDispose {
                if (window.callback === callback) window.callback = previous
            }
        }
    }
}
