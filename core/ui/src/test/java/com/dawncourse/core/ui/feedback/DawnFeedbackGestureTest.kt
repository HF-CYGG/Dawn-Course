package com.dawncourse.core.ui.feedback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DawnFeedbackGestureTest {
    @Test
    fun holdUsesElapsedTimeAndCannotReuseAnInterruptedAttempt() {
        val decision = HoldDecision()
        decision.begin("pointer", 0)
        val pointer = requireNotNull(decision.current.attempt)
        assertFalse(decision.finish(pointer, 1199))
        decision.cancel("pointer")
        assertFalse(decision.finish(pointer, 1200))

        decision.begin("keyboard", 1300)
        val keyboard = requireNotNull(decision.current.attempt)
        decision.cancel("pointer")
        assertTrue(decision.finish(keyboard, 2500))
        assertFalse(decision.finish(keyboard, 2501))
        decision.begin("keyboard", 2600)
        assertNull(decision.current.attempt)
    }

    @Test
    fun accessibilityRequiresThePresentedReviewAndCanBeCancelledBeforeConfirmation() {
        val decision = HoldDecision()
        assertFalse(decision.activateAccessibility(reviewPresented = false))
        assertTrue(decision.current.accessibilityArmed)
        assertFalse(decision.activateAccessibility(reviewPresented = false))
        decision.cancelAll()
        assertFalse(decision.activateAccessibility(reviewPresented = true))

        assertFalse(decision.activateAccessibility(reviewPresented = false))
        assertTrue(decision.activateAccessibility(reviewPresented = true))
        assertFalse(decision.activateAccessibility(reviewPresented = true))
    }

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
