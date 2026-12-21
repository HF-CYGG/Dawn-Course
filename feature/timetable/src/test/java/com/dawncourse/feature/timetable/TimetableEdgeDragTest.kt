package com.dawncourse.feature.timetable

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 以真实手势判断器验证边界位移、方向和取消条件。 */
class TimetableEdgeDragTest {
    @Test
    fun downwardSwipeStartingInMiddleCannotSwitchAfterReachingTop() {
        val drag = TimetableEdgeDrag(TimetableSwipeDirection.Down, 8f, 96f, startedAtEdge = false)
        drag.move(deltaX = 0f, deltaY = 180f, atEdge = false)
        drag.move(deltaX = 0f, deltaY = 160f, atEdge = true)
        assertEquals(0f, drag.offset, 0f)
        assertEquals(0f, drag.pullFraction, 0f)
        assertFalse(drag.canSwitch)

        val nextTouch = TimetableEdgeDrag(TimetableSwipeDirection.Down, 8f, 96f, startedAtEdge = true)
        nextTouch.move(deltaX = 0f, deltaY = 95f, atEdge = true)
        assertFalse(nextTouch.canSwitch)
        nextTouch.move(deltaX = 0f, deltaY = 1f, atEdge = true)
        assertEquals(1f, nextTouch.pullFraction, 0f)
        assertTrue(nextTouch.canSwitch)
    }

    @Test
    fun switchDistanceUsesDirectionAndTouchSlopMinimum() {
        assertEquals(96f, timetableSwitchDistance(TimetableSwipeDirection.Down, 96f, 64f, 8f), 0f)
        assertEquals(120f, timetableSwitchDistance(TimetableSwipeDirection.Down, 96f, 64f, 60f), 0f)
        assertEquals(64f, timetableSwitchDistance(TimetableSwipeDirection.Up, 96f, 64f, 8f), 0f)
    }

    @Test
    fun downwardSwipeReachesThresholdAtTop() {
        val drag = edgeDrag(TimetableSwipeDirection.Down)
        drag.move(deltaX = 0f, deltaY = 63f, atEdge = true)
        assertEquals(55f, drag.offset, 0f)
        assertFalse(drag.canSwitch)
        drag.move(deltaX = 0f, deltaY = 1f, atEdge = true)
        assertEquals(1f, drag.pullFraction, 0f)
        assertTrue(drag.canSwitch)
    }

    /** 小幅反向只减进度，超过触摸容差才取消本轮。 */
    @Test
    fun downwardPullProgressTracksSlopThresholdAndReversal() {
        val drag = edgeDrag(TimetableSwipeDirection.Down)
        drag.move(deltaX = 0f, deltaY = 8f, atEdge = true)
        assertEquals(0f, drag.pullFraction, 0f)
        drag.move(deltaX = 0f, deltaY = 28f, atEdge = true)
        assertEquals(0.5f, drag.pullFraction, 0f)

        drag.move(deltaX = 0f, deltaY = 29f, atEdge = true)
        assertTrue(drag.pullFraction > 1f)
        assertTrue(drag.canSwitch)
        drag.move(deltaX = 0f, deltaY = -2f, atEdge = true)
        assertEquals(55f / 56f, drag.pullFraction, 0f)
        assertFalse(drag.canSwitch)
        assertFalse(drag.isCancelled)

        drag.move(deltaX = 0f, deltaY = -6f, atEdge = true)
        assertEquals(0f, drag.pullFraction, 0f)
        assertFalse(drag.canSwitch)
        assertTrue(drag.isCancelled)
    }

    @Test
    fun upwardSwipeCanCloseShortContentAndWaitsForLongContentToReachItsEnd() {
        val short = edgeDrag(TimetableSwipeDirection.Up)
        short.move(deltaX = 5f, deltaY = -64f, atEdge = true)
        assertTrue(short.canSwitch)

        val long = edgeDrag(TimetableSwipeDirection.Up)
        long.move(deltaX = 0f, deltaY = -160f, atEdge = false)
        assertEquals(0f, long.offset, 0f)
        assertFalse(long.canSwitch)
        long.move(deltaX = 0f, deltaY = -64f, atEdge = true)
        assertEquals(-56f, long.offset, 0f)
        assertTrue(long.canSwitch)
    }

    @Test
    fun horizontalStartCannotTurnIntoAViewSwitch() {
        val drag = edgeDrag(TimetableSwipeDirection.Down)
        drag.move(deltaX = 16f, deltaY = 5f, atEdge = true)
        drag.move(deltaX = 0f, deltaY = 100f, atEdge = true)
        assertEquals(0f, drag.offset, 0f)
        assertFalse(drag.canSwitch)
    }

    @Test
    fun reversingAfterPassingTheThresholdCancelsTheSwitch() {
        val drag = edgeDrag(TimetableSwipeDirection.Up)
        drag.move(deltaX = 0f, deltaY = -100f, atEdge = true)
        assertTrue(drag.canSwitch)

        drag.move(deltaX = 0f, deltaY = 9f, atEdge = true)
        assertEquals(0f, drag.offset, 0f)
        assertFalse(drag.canSwitch)
    }

    private fun edgeDrag(direction: TimetableSwipeDirection) =
        TimetableEdgeDrag(direction, touchSlop = 8f, switchDistance = 64f)
}
