package com.dawncourse.feature.timetable.notification

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Profile 切换后，旧提醒和旧 MUTE 必须在 Receiver 最终校验阶段被忽略。 */
class ProfileScopedReceiverContractTest {

    @Test
    fun `提醒与静音的最终副作用通过活动课表动作门线性化`() {
        listOf("ReminderReceiver.kt", "SilenceReceiver.kt").forEach { fileName ->
            val source = source(fileName)
            assertTrue(source.contains("activeTimetableActionGate"))
            assertTrue(source.contains("executeIfActive("))
            assertTrue(source.contains("activeContext.semester"))
        }
        assertTrue(source("ReminderReceiver.kt").contains("NotificationHelper.showCourseReminder"))
        assertTrue(source("SilenceReceiver.kt").contains("muteForSession"))
    }

    @Test
    fun `共享与独立 UNMUTE 只走持久责任而不依赖活动 Profile 或 DB`() {
        val receiver = source("SilenceReceiver.kt")
            .replace("\r\n", "\n")
            .substringAfter("override fun onReceive(", missingDelimiterValue = "")
            .substringBefore("private suspend fun muteIfStillValid(")
        val muteBranch = "if (key.kind == TriggerKind.MUTE) {"
        assertTrue(receiver.contains(muteBranch))
        val beforeDispatch = receiver.substringBefore(muteBranch)
        assertTrue(beforeDispatch.contains("MuteRecoveryAlarmIdentity.decode(intent.action, intent.dataString)"))
        assertTrue(beforeDispatch.contains("independentAlarm?.key ?: TriggerIntentPolicy.parse"))
        assertTrue(beforeDispatch.contains("key.profileId == TriggerKey.LEGACY_PROFILE_ID"))

        val recovery = receiver.substringAfter(muteBranch)
            .substringAfter("\n                    } else {", missingDelimiterValue = "")
        assertTrue(recovery.contains("entryPoint.silenceHelper().unmuteOwnedSession("))
        assertTrue(recovery.contains("independentAlarm?.generation, sharedAlarm = independentAlarm == null"))
        assertTrue(recovery.contains("muteRecoveryOutcomeDispatcher().dispatch(key, outcome)"))
        val recoveryPath = beforeDispatch + recovery
        listOf(
            "activeTimetableActionGate", "executeIfActive", "operationalDataGate", "awaitReadiness",
            "courseRepository", "settingsRepository", "triggerReadinessRetryScheduler", "muteIfStillValid",
        ).forEach { dependency ->
            assertFalse("UNMUTE 不应调用 $dependency", recoveryPath.contains("$dependency("))
        }

        val helper = source("SilenceHelper.kt")
            .substringAfter("internal fun unmuteOwnedSession(", missingDelimiterValue = "")
            .substringBefore("internal suspend fun reconcileRunningCourses(")
        assertTrue(helper.contains("coordinator.unmuteWhenDue("))
        val coordinator = source("MuteSessionCoordinator.kt")
            .substringAfter("internal fun unmuteWhenDue(", missingDelimiterValue = "")
            .substringBefore("private fun recover(")
        assertTrue(coordinator.contains("persistence.record(key) ?: return MuteRecoveryOutcome.NoAction"))
        assertTrue(coordinator.contains("!sharedAlarm && record.generation != generation"))
    }

    private fun source(fileName: String): String = File(
        "src/main/java/com/dawncourse/feature/timetable/notification/$fileName"
    ).readText()
}
