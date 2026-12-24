package com.dawncourse.feature.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 关于页新版本首次进入判定的纯 JVM 单元测试。 */
class SettingsAboutArrivalTrackerTest {

    @Test
    fun freshInstallDoesNotCelebrate() {
        val baseTime = 1_700_000_000_000L
        val decision = evaluateAboutArrival(
            currentVersionCode = 200L,
            currentVersionName = "2.0.0",
            storedVersionCode = null,
            storedVersionName = null,
            firstInstallTimeMillis = baseTime,
            lastUpdateTimeMillis = baseTime + 15_000L,
        )

        assertFalse(decision.shouldCelebrateUpgrade)
        assertNull(decision.previousVersionName)
    }

    @Test
    fun firstUpgradeWithoutStoredRecordUsesInstallTimeFallback() {
        val baseTime = 1_700_000_000_000L
        val decision = evaluateAboutArrival(
            currentVersionCode = 210L,
            currentVersionName = "2.1.0",
            storedVersionCode = null,
            storedVersionName = null,
            firstInstallTimeMillis = baseTime,
            lastUpdateTimeMillis = baseTime + ABOUT_UPGRADE_INSTALL_TIME_TOLERANCE_MS + 1L,
        )

        assertTrue(decision.shouldCelebrateUpgrade)
        assertNull(decision.previousVersionName)
    }

    @Test
    fun firstUpgradeExactlyAtToleranceBoundaryDoesNotCelebrate() {
        val baseTime = 1_700_000_000_000L
        val decision = evaluateAboutArrival(
            currentVersionCode = 210L,
            currentVersionName = "2.1.0",
            storedVersionCode = null,
            storedVersionName = null,
            firstInstallTimeMillis = baseTime,
            lastUpdateTimeMillis = baseTime + ABOUT_UPGRADE_INSTALL_TIME_TOLERANCE_MS,
        )

        assertFalse(decision.shouldCelebrateUpgrade)
        assertNull(decision.previousVersionName)
    }

    @Test
    fun upgradeFromStoredVersionCelebratesAndCarriesPreviousVersionName() {
        val decision = evaluateAboutArrival(
            currentVersionCode = 220L,
            currentVersionName = "2.2.0",
            storedVersionCode = 210L,
            storedVersionName = "2.1.0",
            firstInstallTimeMillis = 1_700_000_000_000L,
            lastUpdateTimeMillis = 1_700_000_000_000L,
        )

        assertTrue(decision.shouldCelebrateUpgrade)
        assertEquals("2.1.0", decision.previousVersionName)
    }

    @Test
    fun upgradeWithSameOrBlankPreviousVersionNameOmitsPreviousName() {
        val sameName = evaluateAboutArrival(
            currentVersionCode = 221L,
            currentVersionName = "2.2.0",
            storedVersionCode = 220L,
            storedVersionName = "2.2.0",
            firstInstallTimeMillis = 0L,
            lastUpdateTimeMillis = 0L,
        )
        val blankName = evaluateAboutArrival(
            currentVersionCode = 221L,
            currentVersionName = "2.2.0",
            storedVersionCode = 220L,
            storedVersionName = "   ",
            firstInstallTimeMillis = 0L,
            lastUpdateTimeMillis = 0L,
        )

        assertTrue(sameName.shouldCelebrateUpgrade)
        assertNull(sameName.previousVersionName)
        assertTrue(blankName.shouldCelebrateUpgrade)
        assertNull(blankName.previousVersionName)
    }

    @Test
    fun secondEntryOnSameVersionDoesNotCelebrateAgain() {
        val decision = evaluateAboutArrival(
            currentVersionCode = 220L,
            currentVersionName = "2.2.0",
            storedVersionCode = 220L,
            storedVersionName = "2.2.0",
            firstInstallTimeMillis = 1_700_000_000_000L,
            lastUpdateTimeMillis = 1_700_000_500_000L,
        )

        assertFalse(decision.shouldCelebrateUpgrade)
        assertNull(decision.previousVersionName)
    }

    @Test
    fun downgradeAndInvalidVersionCodesDoNotCelebrate() {
        val downgrade = evaluateAboutArrival(
            currentVersionCode = 200L,
            currentVersionName = "2.0.0",
            storedVersionCode = 220L,
            storedVersionName = "2.2.0",
            firstInstallTimeMillis = 1_700_000_000_000L,
            lastUpdateTimeMillis = 1_700_000_500_000L,
        )
        val invalidCurrent = evaluateAboutArrival(
            currentVersionCode = 0L,
            currentVersionName = "0.0.0",
            storedVersionCode = null,
            storedVersionName = null,
            firstInstallTimeMillis = 1_700_000_000_000L,
            lastUpdateTimeMillis = 1_700_000_500_000L,
        )
        val negativeCurrent = evaluateAboutArrival(
            currentVersionCode = -5L,
            currentVersionName = "bad",
            storedVersionCode = 1L,
            storedVersionName = "1.0.0",
            firstInstallTimeMillis = 1_700_000_000_000L,
            lastUpdateTimeMillis = 1_700_000_500_000L,
        )
        val invalidStored = evaluateAboutArrival(
            currentVersionCode = 220L,
            currentVersionName = "2.2.0",
            storedVersionCode = 0L,
            storedVersionName = "0.0.0",
            firstInstallTimeMillis = 1_700_000_000_000L,
            lastUpdateTimeMillis = 1_700_000_500_000L,
        )

        assertFalse(downgrade.shouldCelebrateUpgrade)
        assertFalse(invalidCurrent.shouldCelebrateUpgrade)
        assertFalse(negativeCurrent.shouldCelebrateUpgrade)
        assertFalse(invalidStored.shouldCelebrateUpgrade)
    }
}
