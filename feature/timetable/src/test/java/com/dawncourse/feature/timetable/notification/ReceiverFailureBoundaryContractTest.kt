package com.dawncourse.feature.timetable.notification

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Receiver 根协程必须封口非取消异常并始终 finish。 */
class ReceiverFailureBoundaryContractTest {
    private fun source(fileName: String): String =
        File("src/main/java/com/dawncourse/feature/timetable/notification/$fileName").readText()

    @Test
    fun `Reminder 根协程把任务类型日志和 PendingResult 交给 Runner`() {
        val header = source("ReminderReceiver.kt")
            .substringAfter("override fun onReceive(", "")
            .substringBefore("private fun remainingBudget")
        val delegation = Regex(
            """val pendingResult = goAsync\(\)\s+CoroutineScope\(Dispatchers\.IO\)\.launch \{\s+""" +
                """ReceiverTaskRunner\.run\(\s+task = \{""",
        )
        assertTrue("goAsync 后的根协程必须将任务交给 Runner", delegation.containsMatchIn(header))
        assertTrue(header.contains("onFailureType = { Log.w(TAG, \"课程提醒处理失败: \$it\") }"))
        assertTrue(header.contains("finish = pendingResult::finish,"))
        assertEquals(1, Regex("""pendingResult\s*(?:::|\.)\s*finish\b""").findAll(header).count())

        val runner = source("ReceiverTaskRunner.kt")
        assertTrue(Regex("""catch \(cancellation: CancellationException\) \{\s*throw cancellation\s*\}""")
            .containsMatchIn(runner))
        assertTrue(Regex("""catch \(failure: Throwable\) \{\s*onFailureType\(failure\.javaClass\.simpleName\)\s*\}""")
            .containsMatchIn(runner))
        assertTrue(Regex("""finally \{\s*finish\(\)\s*\}""").containsMatchIn(runner))
    }

    @Test
    fun `Silence 保留取消语义和脱敏异常日志`() {
        val source = source("SilenceReceiver.kt")
        assertTrue(source.contains("catch (cancellation: CancellationException)"))
        assertTrue(source.contains("throw cancellation"))
        assertTrue(source.contains("catch (failure: Throwable)"))
        assertTrue(source.contains("failure.javaClass.simpleName"))
        assertTrue(source.contains("pendingResult.finish()"))
    }
}
