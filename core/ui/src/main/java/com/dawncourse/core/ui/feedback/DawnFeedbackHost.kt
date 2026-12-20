package com.dawncourse.core.ui.feedback

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/**
 * 在原生 `ModalBottomSheet` 或独立 `Dialog` 内容的根层安装一次。
 * 仅在用户按 F6 时把键盘焦点交给随内容量测的提示浮层。共享全窗口 Dawn 窗壳在同窗绘制提示。
 * 锚定菜单可设 [suppressToasts] 为 `true`。菜单处于前窗时暂停绘制提示，仅带动作的提示暂停计时。
 */
@Composable
fun DawnFeedbackWindowSlot(suppressToasts: Boolean = false) {
    val controller = LocalDawnFeedback.current ?: return
    if (rememberFrontWindow(controller, suppressToasts) && !suppressToasts) {
        val entries by controller.toasts.collectAsState()
        if (entries.isNotEmpty()) {
            DawnToastPopup(entries, controller)
        }
    }
}

/** 复用原生全窗口模态承载，系统栏、安全策略和返回仍由各调用方的属性决定。 */
@Composable
internal fun DawnModalWindow(
    onDismissRequest: () -> Unit,
    properties: DialogProperties,
    content: @Composable () -> Unit,
) {
    Dialog(onDismissRequest = onDismissRequest, properties = properties) {
        val controller = LocalDawnFeedback.current
        Box(contentAlignment = Alignment.TopCenter) {
            Box { content() }
            if (controller != null && rememberFrontWindow(controller)) {
                Box(Modifier.matchParentSize(), contentAlignment = Alignment.TopCenter) { DawnToastHost(controller) }
            }
        }
    }
}

@Composable
private fun rememberFrontWindow(controller: DawnFeedbackController, suppressToasts: Boolean = false): Boolean {
    val view = LocalView.current
    val token = remember(controller, view, suppressToasts) { FeedbackWindow(suppressToasts) }
    DisposableEffect(controller, token, view) {
        controller.addWindow(token)
        val listener = android.view.ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            if (focused) controller.promoteWindow(token)
        }
        view.viewTreeObserver.addOnWindowFocusChangeListener(listener)
        if (view.hasWindowFocus()) controller.promoteWindow(token)
        onDispose {
            view.viewTreeObserver.removeOnWindowFocusChangeListener(listener)
            controller.removeWindow(token)
        }
    }
    val windows by controller.windows.collectAsState()
    return windows.lastOrNull() === token
}
