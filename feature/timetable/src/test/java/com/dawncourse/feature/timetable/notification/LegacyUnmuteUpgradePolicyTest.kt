package com.dawncourse.feature.timetable.notification

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyUnmuteUpgradePolicyTest {
    @Test
    fun `识别无课次身份的旧 UNMUTE 并在 Receiver 入口丢弃`() {
        assertTrue(LegacyUnmuteUpgradePolicy.isUnownedBroadcast(SilenceReceiver.ACTION_UNMUTE, null))
        assertFalse(LegacyUnmuteUpgradePolicy.isUnownedBroadcast(SilenceReceiver.ACTION_MUTE, null))
        assertFalse(LegacyUnmuteUpgradePolicy.isUnownedBroadcast(
            SilenceReceiver.ACTION_UNMUTE, "dawn://alarm/1/1/2026-08-24/unmute",
        ))
        val source = File("src/main/java/com/dawncourse/feature/timetable/notification/SilenceReceiver.kt").readText()
        assertTrue(source.contains("if (LegacyUnmuteUpgradePolicy.isUnownedBroadcast(intent.action, intent.dataString)) return"))
    }

    @Test
    fun `静音 Receiver 保持不对外导出`() {
        val receiver = File("src/main/AndroidManifest.xml").readText()
            .substringAfter(".notification.SilenceReceiver").substringBefore("</receiver>")
        assertTrue(receiver.contains("android:exported=\"false\""))
    }
}
