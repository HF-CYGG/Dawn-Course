package com.dawncourse.core.ui.feedback

import android.content.Context
import android.os.Build
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/**
 * 在每个 Activity 的主题内部安装一次，使用 Activity 持有的同一 [controller]。
 * 启动主题与正式主题切换时可复用控制器，主题决定各反馈的颜色和文案。
 */
@Composable
fun DawnFeedbackHost(controller: DawnFeedbackController, content: @Composable () -> Unit) {
    val owner = LocalLifecycleOwner.current
    val context = LocalContext.current.applicationContext
    DisposableEffect(controller, owner, context) {
        val accessibility = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        controller.updateTimeoutPolicy { duration ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && accessibility != null) {
                // 每条提示都有明确的关闭按钮。
                val flags = AccessibilityManager.FLAG_CONTENT_ICONS or AccessibilityManager.FLAG_CONTENT_TEXT or
                    AccessibilityManager.FLAG_CONTENT_CONTROLS
                accessibility.getRecommendedTimeoutMillis(duration, flags).toLong()
            } else {
                duration.toLong()
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> controller.start()
                Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_DESTROY -> controller.stop()
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            controller.modal.value?.let { controller.finishModal(it) }
        }
    }

    CompositionLocalProvider(LocalDawnFeedback provides controller) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Box { content() }
            val windows by controller.windows.collectAsState()
            if (windows.isEmpty()) {
                Box(Modifier.matchParentSize(), contentAlignment = Alignment.TopCenter) { DawnToastHost(controller) }
            }
        }
        val modal by controller.modal.collectAsState()
        val request = modal
        if (request != null) key(request) {
            val dismiss: () -> Unit = { controller.finishModal(request) }
            when (request) {
                is ModalRequest.Confirm -> DawnConfirmDialog(
                    onDismissRequest = dismiss,
                    title = request.title,
                    message = request.message,
                    onConfirm = { controller.finishModal(request, accepted = true) },
                    confirmText = request.confirmText,
                    cancelText = request.cancelText,
                    destructive = request.destructive,
                )
                is ModalRequest.Hold -> DawnHoldConfirmSheet(
                    onDismissRequest = dismiss,
                    title = request.title,
                    message = request.message,
                    onConfirm = { controller.finishModal(request, accepted = true) },
                    holdLabel = request.holdLabel,
                    targetKey = request,
                )
                is ModalRequest.Error -> DawnErrorDetailSheet(
                    onDismissRequest = dismiss,
                    title = request.title,
                    summary = request.summary,
                    diagnosticLog = request.diagnosticLog,
                    onCopy = request.onCopy?.let { copy ->
                        { if (controller.modal.value === request) copy() }
                    },
                    onRetry = request.onRetry?.let { retry ->
                        { if (controller.finishModal(request)) retry() }
                    },
                    extraActions = request.extraActions.map { action ->
                        DawnFeedbackAction(action.label) {
                            if (controller.modal.value === request) action.onClick()
                        }
                    },
                )
            }
        }
    }
}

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
