package com.dawncourse.core.ui.feedback

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DawnFeedbackControllerTest {
    @Test
    fun ordinaryMessagesDeduplicateWithinWindowAndCapacityEvictsWithoutQueueing() = runBlocking {
        val clock = TestScheduler()
        val controller = DawnFeedbackController(clock)
        val first = controller.showToast("A")
        val firstWaiter = launch(Dispatchers.Unconfined) { first.awaitDismissed() }
        clock.advanceTo(1499)
        assertSame(first, controller.showToast("A", kind = FeedbackKind.WARNING))

        clock.advanceTo(1500)
        assertNotSame(first, controller.showToast("A"))
        controller.showToast("B")
        assertTrue(firstWaiter.isCompleted)
        assertEquals(listOf("A", "B"), controller.toasts.value.map { it.message })

        clock.advanceTo(3900)
        assertTrue(controller.toasts.value.isEmpty())
    }

    @Test
    fun placementsDeduplicateByEdgeAndShareTheTwoToastCapacity() {
        val controller = DawnFeedbackController(TestScheduler())
        val top = controller.showToast("Saved")
        val bottom = controller.showToast("Saved", FeedbackKind.SUCCESS, placement = DawnToastPlacement.Bottom)
        assertNotSame(top, bottom)
        assertSame(bottom, controller.showToast("Saved", placement = DawnToastPlacement.Bottom))

        val newest = controller.showToast("Updated")
        assertEquals(listOf(bottom, newest), controller.toasts.value.map { it.handle })
        assertEquals(
            listOf(DawnToastPlacement.Bottom, DawnToastPlacement.Top),
            controller.toasts.value.map { it.placement },
        )
    }

    @Test
    fun actionKeysKeepDifferentTargetsAndConsumeOnlyOnce() = runBlocking {
        val clock = TestScheduler()
        val controller = DawnFeedbackController(clock)
        val executed = mutableListOf<Int>()
        val first = controller.showToast("Removed", actionLabel = "Undo", actionKey = 1, onAction = { executed += 1 })
        assertSame(
            first,
            controller.showToast("Removed", actionLabel = "Undo", actionKey = 1, onAction = { executed += 9 }),
        )
        val second = controller.showToast("Removed", actionLabel = "Undo", actionKey = 2, onAction = { executed += 2 })
        assertNotSame(first, second)
        val (firstEntry, secondEntry) = controller.toasts.value
        controller.finishToast(firstEntry.id, runAction = true)
        controller.finishToast(firstEntry.id, runAction = true)
        controller.finishToast(secondEntry.id, runAction = true)
        controller.finishToast(secondEntry.id, runAction = true)
        assertEquals(listOf(1, 2), executed)
        assertTrue(controller.toasts.value.isEmpty())
    }

    @Test
    fun oldTimeoutAndHandleCannotDismissAReplacementWithTheSameActionKey() {
        val clock = TestScheduler()
        val controller = DawnFeedbackController(clock)
        val expired = controller.showToast("Removed", actionLabel = "Undo", actionKey = 1, onAction = {})
        clock.advanceTo(1500)
        expired.dismiss()
        val replacement = controller.showToast("Removed", actionLabel = "Undo", actionKey = 1, onAction = {})
        assertNotSame(expired, replacement)

        expired.dismiss()
        clock.advanceTo(4500, deliverCancelledTimers = true)
        assertSame(replacement, controller.toasts.value.single().handle)
        clock.advanceTo(6000)
        assertTrue(controller.toasts.value.isEmpty())
    }

    @Test
    fun customDurationAndAccessibilityRecommendationGovernExpiryAndLastMomentActions() {
        val clock = TestScheduler()
        val controller = DawnFeedbackController(clock)
        var executed = false
        controller.updateTimeoutPolicy { duration -> duration + 600L }
        controller.showToast("Removed", actionLabel = "Undo", durationMs = 3000, onAction = { executed = true })
        val entry = controller.toasts.value.single()
        clock.advanceTo(3599)
        assertEquals(listOf(entry), controller.toasts.value)
        clock.advanceTo(3600, deliverTimers = false)
        controller.finishToast(entry.id, runAction = true)
        assertFalse(executed)
        assertTrue(controller.toasts.value.isEmpty())
    }

    @Test
    fun menuPausesActionTimeAndRetainsOriginalActionWhileOrdinaryMessagesExpire() {
        val clock = TestScheduler()
        val controller = DawnFeedbackController(clock)
        val menu = FeedbackWindow(suppressToasts = true)
        val executed = mutableListOf<Int>()
        val action = controller.showToast(
            "Removed", actionLabel = "Undo", actionKey = 1, durationMs = 600, onAction = { executed += 1 },
        )
        val entry = controller.toasts.value.single()
        controller.showToast("Info", durationMs = 350)

        clock.advanceTo(200)
        controller.addWindow(menu)
        clock.advanceTo(1000, deliverCancelledTimers = true)
        assertEquals(listOf(entry), controller.toasts.value)
        controller.finishToast(entry.id, runAction = true)
        assertTrue(executed.isEmpty())
        assertSame(
            action,
            controller.showToast("Removed", actionLabel = "Undo", actionKey = 1, onAction = { executed += 9 }),
        )

        controller.removeWindow(menu)
        clock.advanceTo(1399)
        assertSame(action, controller.toasts.value.single().handle)
        controller.finishToast(entry.id, runAction = true)
        assertEquals(listOf(1), executed)
    }

    @Test
    fun actionAddedInMenuUsesOnlyTheTimeWhenAWindowCanPresentIt() {
        val clock = TestScheduler()
        val controller = DawnFeedbackController(clock)
        val menu = FeedbackWindow(suppressToasts = true)
        controller.addWindow(menu)
        val action = controller.showToast("Removed", actionLabel = "Undo", durationMs = 100, onAction = {})
        clock.advanceTo(500)
        controller.addWindow(FeedbackWindow(suppressToasts = false))
        clock.advanceTo(530)
        controller.promoteWindow(menu)
        clock.advanceTo(700, deliverCancelledTimers = true)
        assertSame(action, controller.toasts.value.single().handle)

        controller.removeWindow(menu)
        clock.advanceTo(769)
        assertSame(action, controller.toasts.value.single().handle)
        clock.advanceTo(770)
        assertTrue(controller.toasts.value.isEmpty())
    }

    @Test
    fun cancellingDecisionOrStoppingHostDoesNotReplayAndStaleResultCannotCompleteNewDecision() = runBlocking {
        val controller = DawnFeedbackController(TestScheduler())
        val confirm = async(start = CoroutineStart.UNDISPATCHED) { controller.confirm("A", "Consequence") }
        val old = requireNotNull(controller.modal.value)
        assertFalse(controller.confirmHold("Blocked", "Consequence"))
        confirm.cancelAndJoin()
        assertNull(controller.modal.value)

        val hold = async(start = CoroutineStart.UNDISPATCHED) { controller.confirmHold("B", "Consequence") }
        controller.finishModal(old, accepted = true)
        assertFalse(hold.isCompleted)
        controller.stop()
        assertFalse(hold.await())
        assertFalse(controller.confirm("Stopped", "Consequence"))
        controller.start()
        assertNull(controller.modal.value)
    }

    @Test
    fun interactionPauseHoldsAutoDismissAndResumesRemainingDuration() {
        val clock = TestScheduler()
        val controller = DawnFeedbackController(clock)
        var actionCalls = 0
        controller.showToast("Saved", actionLabel = "Undo", durationMs = 1000, onAction = { actionCalls++ })
        val entry = controller.toasts.value.single()

        clock.advanceTo(400)
        controller.pauseToastInteraction(entry.id)
        clock.advanceTo(2000, deliverCancelledTimers = true)
        assertEquals(listOf(entry), controller.toasts.value)

        controller.resumeToastInteraction(entry.id)
        clock.advanceTo(2599)
        assertEquals(listOf(entry), controller.toasts.value)
        clock.advanceTo(2600)
        assertTrue(controller.toasts.value.isEmpty())

        // 验证交互暂停本身不阻断未受前窗抑制的动作点击。
        controller.showToast("Removed", actionLabel = "Undo", durationMs = 1000, onAction = { actionCalls++ })
        val second = controller.toasts.value.single()
        controller.pauseToastInteraction(second.id)
        controller.finishToast(second.id, runAction = true)
        assertEquals(1, actionCalls)
    }
}

private class TestScheduler : FeedbackScheduler {
    private val timers = mutableListOf<Timer>()
    private var time = 0L

    override fun now() = time

    override fun schedule(delayMs: Long, action: () -> Unit): () -> Unit {
        val timer = Timer(time + delayMs, action)
        timers.add(timer)
        return { timer.cancelled = true }
    }

    fun advanceTo(now: Long, deliverTimers: Boolean = true, deliverCancelledTimers: Boolean = false) {
        time = now
        if (deliverTimers) {
            val elapsed = timers.filter { it.deadline <= time }.sortedBy { it.deadline }
            for (timer in elapsed) {
                if (timers.remove(timer) && (!timer.cancelled || deliverCancelledTimers)) timer.action()
            }
        }
    }

    private class Timer(val deadline: Long, val action: () -> Unit) {
        var cancelled = false
    }
}
