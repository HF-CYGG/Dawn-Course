package com.dawncourse.core.ui.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import kotlin.math.abs

private val ModalDismissDistance = 96.dp

/** 用同一方向条件锁定手势和判断释放，回拖会减小有效位移。 */
internal fun isDawnModalDownwardPull(displacement: Offset, minimumDistance: Float): Boolean =
    displacement.y > minimumDistance && displacement.y > abs(displacement.x)

/**
 * 在模态顶栏的标题或空白区识别下拉。按钮和可滚动的正文应放在识别区之外。
 * 有效下拉超过阈值后松手才调用 [onDismiss]，由调用方继续处理既有返回和确认逻辑。
 */
@Composable
fun Modifier.dawnModalDismissGesture(enabled: Boolean, onDismiss: () -> Unit): Modifier =
    dawnModalDismissGesture(enabled = enabled, onDismiss = onDismiss, onDragOffsetChanged = null)

/**
 * 在模态顶栏的标题或空白区识别下拉，并通过 [onDragOffsetChanged] 向绘制层实时回报非负下拉像素位移。
 * 只要已进入下拉态，松手时无论是否越过关闭阈值均消费释放事件，防止抬手泄漏给子节点触发点击。
 */
@Composable
fun Modifier.dawnModalDismissGesture(
    enabled: Boolean,
    onDismiss: () -> Unit,
    onDragOffsetChanged: ((Float) -> Unit)? = null,
): Modifier {
    if (!enabled) return this
    val dismiss by rememberUpdatedState(onDismiss)
    val offsetChanged by rememberUpdatedState(onDragOffsetChanged)
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    return onGloballyPositioned { coordinates = it }.pointerInput(Unit) {
        val threshold = ModalDismissDistance.toPx()
        val touchSlop = viewConfiguration.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown()
            // 使用窗口坐标系计算位移，避免祖先 graphicsLayer.translationY 反向改变局部坐标引起负反馈震荡。
            val downWindow = coordinates?.takeIf { it.isAttached }?.localToWindow(down.position)
            var draggingDown = false
            try {
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.singleOrNull()
                        ?.takeIf { it.id == down.id && !it.isConsumed } ?: break
                    val currentCoords = coordinates?.takeIf { it.isAttached }
                    val delta = if (downWindow != null && currentCoords != null) {
                        currentCoords.localToWindow(change.position) - downWindow
                    } else {
                        change.position - down.position
                    }

                    if (!change.pressed) {
                        if (draggingDown) {
                            // 只要已开始下拉手势，无论是否越过阈值均消费释放事件，防止 up 泄漏给子节点。
                            change.consume()
                            if (isDawnModalDownwardPull(delta, threshold)) {
                                dismiss()
                            }
                        }
                        break
                    }
                    if (!draggingDown && maxOf(abs(delta.x), abs(delta.y)) > touchSlop) {
                        if (!isDawnModalDownwardPull(delta, touchSlop)) break
                        draggingDown = true
                    }
                    if (draggingDown) {
                        change.consume()
                        offsetChanged?.invoke(delta.y.coerceAtLeast(0f))
                    }
                }
            } finally {
                if (draggingDown) offsetChanged?.invoke(0f)
            }
        }
    }
}
