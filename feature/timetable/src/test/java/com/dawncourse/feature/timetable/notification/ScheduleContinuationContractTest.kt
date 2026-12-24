package com.dawncourse.feature.timetable.notification

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduleContinuationContractTest {
    @Test
    fun `ReminderReceiver 在同一计时窗口内只交接当前提醒`() {
        val source = File(
            "src/main/java/com/dawncourse/feature/timetable/notification/ReminderReceiver.kt",
        ).readText()

        assertFalse(source.contains("ReminderScheduler."))
        assertFalse(source.contains("NonCancellable"))
        assertTrue(source.contains("SystemClock.elapsedRealtime()"))
        assertTrue(source.contains("remainingBudget(startedAt, DIRECT_DELIVERY_CUTOFF_MS)"))
        val remainingHandoff = source.indexOf("remainingBudget(startedAt, RECEIVER_CUTOFF_MS)")
        assertTrue(remainingHandoff >= 0)
        assertTrue(source.indexOf("enqueue(key, precision)") > remainingHandoff)
        assertTrue(source.indexOf("finish = pendingResult::finish") > remainingHandoff)
    }

    @Test
    fun `每日 Worker 使用七天窗口并执行冷启动补静音策略`() {
        val source = File(
            "src/main/java/com/dawncourse/feature/timetable/notification/DailySchedulerWorker.kt",
        ).readText()

        assertTrue(source.contains("ScheduleHorizonPolicy.DAY_COUNT"))
        assertTrue(source.contains("MissedMuteCatchUpPolicy.find"))
        assertTrue(source.contains("deliverMissedMute"))
    }
}
