package com.dawncourse.core.ui.feedback

import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.foundation.focusable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner

/** 可限制标题的视觉行数，读屏与标题语义仍使用完整文本。 */
@Composable
internal fun DawnFeedbackTitle(
    title: String,
    modifier: Modifier = Modifier,
    ready: Boolean = true,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    val focus = remember { FocusRequester() }
    RequestDawnFeedbackInitialFocus(focus, ready)
    Text(
        title,
        modifier.focusRequester(focus).focusable(enabled = ready).semantics { heading() },
        style = MaterialTheme.typography.titleLarge,
        maxLines = maxLines,
        overflow = overflow,
    )
}

/** 等待原生窗口激活和焦点节点挂载，单次入场后保留用户选中的控件。 */
@Composable
internal fun RequestDawnFeedbackInitialFocus(focus: FocusRequester, ready: Boolean = true) {
    val window = LocalWindowInfo.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    val focused = window.isWindowFocused
    var delivered by remember(focus) { mutableStateOf(false) }
    LaunchedEffect(focus, ready, focused, lifecycleState) {
        if (delivered || !ready || !focused || !lifecycleState.isAtLeast(Lifecycle.State.RESUMED)) {
            return@LaunchedEffect
        }
        withFrameNanos { }
        if (window.isWindowFocused && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            delivered = focus.requestFocus(FocusDirection.Enter)
        }
    }
}

/** 在用户主动退场时登记返焦，宿主导航或失活时交给系统窗口处理。 */
@Composable
fun rememberDawnFeedbackFocusReturn(anchor: FocusRequester?): () -> Unit {
    if (anchor == null) return {}
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val focusReturn = remember(view, lifecycle, anchor) { FeedbackFocusReturn(view, lifecycle, anchor) }
    DisposableEffect(focusReturn) {
        onDispose { focusReturn.awaitParentWindow() }
    }
    return focusReturn::arm
}

private class FeedbackFocusReturn(
    private val view: View,
    private val lifecycle: Lifecycle,
    private val anchor: FocusRequester,
) : ViewTreeObserver.OnWindowFocusChangeListener, Runnable {
    private var armed = false
    private var observer: ViewTreeObserver? = null
    private val expire = Runnable { detach() }

    fun arm() { armed = true }

    fun awaitParentWindow() {
        if (!armed || !canRestore()) return
        val tree = view.viewTreeObserver.takeIf { it.isAlive } ?: return
        observer = tree
        tree.addOnWindowFocusChangeListener(this)
        // Compose 先移除内容，Android 随后恢复父窗口焦点。只在本次窗口切换内等待。
        view.postDelayed(expire, 1000L)
        if (view.hasWindowFocus()) view.postOnAnimation(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        if (hasFocus) view.postOnAnimation(this)
    }

    override fun run() {
        if (observer == null) return
        if (!canRestore()) {
            detach()
        } else if (view.hasWindowFocus()) {
            detach()
            // 触发控件可以随业务状态消失。此时沿用原生窗口的焦点恢复。
            runCatching { anchor.requestFocus(FocusDirection.Enter) }
        }
    }

    private fun canRestore() = view.isAttachedToWindow &&
        lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

    private fun detach() {
        observer?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(this)
        observer = null
        view.removeCallbacks(this)
        view.removeCallbacks(expire)
    }
}
