package com.dawncourse.core.ui.feedback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DawnFeedbackGestureTest {
    @Test
    fun swipeDismissesOnlyAfterAnUpwardDisplacementAndResetsForNextGesture() {
        val swipe = ToastSwipe()
        swipe.drag(40f)
        assertFalse(swipe.shouldDismiss(24f))
        swipe.drag(-23f)
        assertFalse(swipe.shouldDismiss(24f))
        swipe.drag(-1f)
        assertTrue(swipe.shouldDismiss(24f))
        swipe.reset()
        assertFalse(swipe.shouldDismiss(24f))
    }

    @Test
    fun bottomSwipeDismissesOnlyAfterADownwardDisplacementAndResetsForNextGesture() {
        val swipe = ToastSwipe(DawnToastPlacement.Bottom)
        swipe.drag(-40f)
        assertFalse(swipe.shouldDismiss(24f))
        swipe.drag(23f)
        assertFalse(swipe.shouldDismiss(24f))
        swipe.drag(1f)
        assertTrue(swipe.shouldDismiss(24f))
        swipe.reset()
        assertFalse(swipe.shouldDismiss(24f))
    }
}
