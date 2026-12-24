package com.dawncourse.core.ui.components

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility

/** 过渡中的页面保持原布局，停用触控、键盘和读屏入口，系统返回沿用导航分发。 */
@Composable
fun DawnPageInteractionBoundary(
    active: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val ownsPage by rememberUpdatedState(active)
    val hasFocus = remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    var restoreFocus by remember { mutableStateOf(false) }
    SideEffect {
        // 焦点可能已转到新活动层，只清理由当前边界持有的焦点。
        if (!active && hasFocus.value) {
            restoreFocus = focus.saveFocusedChild()
            focusManager.clearFocus(force = true)
        } else if (active && restoreFocus) {
            restoreFocus = false
            if (!hasFocus.value) focus.restoreFocusedChild()
        }
    }
    val semantics = if (active) Modifier else Modifier.clearAndSetSemantics { hideFromAccessibility() }
    Box(
        modifier
            .then(semantics)
            .focusRequester(focus)
            .onFocusChanged { hasFocus.value = it.hasFocus }
            .focusProperties { onEnter = { if (!ownsPage) cancelFocusChange() } }
            .focusGroup()
            .onPreviewKeyEvent { !ownsPage && it.key != Key.Back }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (!ownsPage) event.changes.forEach { it.consume() }
                    }
                }
            },
        content = { content() },
    )
}
