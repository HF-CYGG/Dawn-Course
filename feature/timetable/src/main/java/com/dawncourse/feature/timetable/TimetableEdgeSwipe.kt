package com.dawncourse.feature.timetable

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/** 屏幕坐标向下为正，统一计算拖动方向。 */
internal enum class TimetableSwipeDirection(val sign: Float) { Down(1f), Up(-1f) }

/** 在主屏的共同命中范围内记录本轮唯一可切页的触点。 */
internal class TimetableTouchSequence {
    private var eligiblePointer: PointerId? = null
    var onInvalidated: (() -> Unit)? = null

    fun allows(pointer: PointerId): Boolean = eligiblePointer == pointer

    fun observe(changes: List<PointerInputChange>) {
        val change = changes.singleOrNull()
        if (change == null || change.type != PointerType.Touch) {
            eligiblePointer = null
            // 第二指在其他区域落下时，内容区可能收不到该事件。
            onInvalidated?.invoke()
        } else if (change.pressed && !change.previousPressed) {
            // 只有下一轮独立按下能取得资格，剩余手指的移动和抬起都不会恢复资格。
            eligiblePointer = change.id
        }
    }
}

/** 顶栏和内容区的事件先经过此处，原控件仍自行处理点按与滚动。 */
internal fun Modifier.observeTimetableTouches(sequence: TimetableTouchSequence): Modifier =
    pointerInput(sequence) {
        awaitPointerEventScope {
            while (true) {
                sequence.observe(awaitPointerEvent(PointerEventPass.Initial).changes)
            }
        }
    }

/** 只累计滚动边界外的位移，并在横拖或明显反向时取消本轮触摸。 */
internal class TimetableEdgeDrag(
    private val direction: TimetableSwipeDirection,
    private val touchSlop: Float,
    private val switchDistance: Float,
    private val startedAtEdge: Boolean = true,
) {
    private var horizontalTravel = 0f
    private var directedTravel = 0f
    private var peakDirectedTravel = 0f
    private var edgeTravel = 0f

    var isCancelled = false
        private set

    val canSwitch: Boolean get() = !isCancelled && edgeTravel >= switchDistance

    /** 仅反馈越过触摸容差后的边界位移，保留原始切页阈值。 */
    val offset: Float get() = if (isCancelled) 0f else (edgeTravel - touchSlop).coerceAtLeast(0f) * direction.sign

    /** 以实际切页距离为 1，超出部分仍供页面阻尼计算使用。 */
    val pullFraction: Float get() = abs(offset) / (switchDistance - touchSlop)

    fun move(deltaX: Float, deltaY: Float, atEdge: Boolean) {
        if (isCancelled) return
        // 周视图中途抵顶的整次触摸归滚动，必须抬手后重新开始。
        if (direction == TimetableSwipeDirection.Down && !startedAtEdge) return
        val directedDelta = deltaY * direction.sign
        horizontalTravel += deltaX
        directedTravel += directedDelta
        peakDirectedTravel = maxOf(peakDirectedTravel, directedTravel)
        val sideways = abs(horizontalTravel)
        isCancelled = peakDirectedTravel - directedTravel >= touchSlop ||
            (sideways >= touchSlop && directedTravel <= sideways * 1.25f)
        edgeTravel = if (atEdge) (edgeTravel + directedDelta).coerceAtLeast(0f) else 0f
    }
}

internal fun timetableSwitchDistance(direction: TimetableSwipeDirection, minimumDownDistance: Float, minimumUpDistance: Float, touchSlop: Float): Float =
    maxOf(if (direction == TimetableSwipeDirection.Down) minimumDownDistance else minimumUpDistance, touchSlop * 2)

/** 在子滚动之前读取边界，只接管已确认的边界拖动，在合格的抬手事件上切换。 */
@Composable
internal fun Modifier.timetableEdgeSwipe(
    direction: TimetableSwipeDirection,
    touchSequence: TimetableTouchSequence,
    canSwipe: () -> Boolean = { true },
    atEdge: () -> Boolean = { true },
    ignoresScrollEdgeFrom: (Float) -> Boolean = { false },
    motion: TimetablePageMotion?,
    onSwipe: (() -> Unit)?,
): Modifier {
    if (onSwipe == null || motion == null) return this
    val currentCanSwipe = rememberUpdatedState(canSwipe)
    val currentAtEdge = rememberUpdatedState(atEdge)
    val currentIgnoresScrollEdgeFrom = rememberUpdatedState(ignoresScrollEdgeFrom)
    val currentOnSwipe = rememberUpdatedState(onSwipe)
    // 策略或布局更换动效实例时终止本轮。指针抬起前的累计位移只属于旧实例。
    return pointerInput(direction, touchSequence, motion) {
        val touchSlop = viewConfiguration.touchSlop
        val switchDistance = timetableSwitchDistance(direction, 96.dp.toPx(), 64.dp.toPx(), touchSlop)
        awaitEachGesture {
            val down = awaitFirstDown(pass = PointerEventPass.Initial)
            if (!touchSequence.allows(down.id) || !currentCanSwipe.value() ||
                !motion.canStartDrag()
            ) return@awaitEachGesture

            // 固定区域按首次落点判定，拖入相邻区域时沿用同一次手势的边界规则。
            val ignoresScrollEdge = currentIgnoresScrollEdgeFrom.value(down.position.y)
            val startedAtEdge = ignoresScrollEdge || currentAtEdge.value()
            val drag = TimetableEdgeDrag(direction, touchSlop, switchDistance, startedAtEdge)
            var finished = false
            fun finish(switch: Boolean) {
                if (finished) return
                finished = true
                if (switch) currentOnSwipe.value() else motion.cancelDrag()
            }
            val invalidate = { finish(switch = false) }
            touchSequence.onInvalidated = invalidate
            try {
                while (!finished) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull()
                    if (finished || change == null || change.id != down.id || change.isConsumed ||
                        !touchSequence.allows(down.id) || !currentCanSwipe.value()
                    ) break

                    // 到达边界的那一段仍留给子滚动器，后续边界位移才跟手。
                    val delta = change.position - change.previousPosition
                    drag.move(delta.x, delta.y, ignoresScrollEdge || currentAtEdge.value())
                    if (drag.isCancelled) break
                    motion.dragTo(drag)
                    if (drag.offset != 0f) change.consume()
                    if (!change.pressed) {
                        finish(switch = drag.canSwitch)
                        break
                    }
                }
            } finally {
                if (touchSequence.onInvalidated === invalidate) touchSequence.onInvalidated = null
                finish(switch = false)
            }
        }
    }
}
