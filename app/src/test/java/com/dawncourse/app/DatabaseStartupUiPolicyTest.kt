package com.dawncourse.app

import com.dawncourse.core.data.local.startup.DatabaseRecoveryReason
import com.dawncourse.core.data.local.startup.DatabaseRuntimeState
import com.dawncourse.core.data.repository.StartupSnapshotRuntimeState
import com.dawncourse.core.domain.model.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 启动 Splash 与恢复页选择不依赖 Compose 的纯 JVM 契约。 */
class DatabaseStartupUiPolicyTest {
    @Test
    fun startupDecisionIsSealedToPreventInvalidBooleanCombinations() {
        assertTrue(DatabaseStartupUiDecision::class.java.isSealed)
    }

    @Test
    fun startingWithSnapshotReleasesSplashWithoutCreatingDatabaseViewModels() {
        assertEquals(
            DatabaseStartupUiDecision.Snapshot(snapshot(), createDatabaseViewModels = false),
            DatabaseStartupUiPolicy.decide(
                DatabaseRuntimeState.Starting,
                StartupSnapshotRuntimeState.Available(snapshot()),
            ),
        )
    }

    @Test
    fun startingWithoutSnapshotKeepsSplashWhileSnapshotIsLoadingOrMissing() {
        listOf(StartupSnapshotRuntimeState.Loading, StartupSnapshotRuntimeState.Missing).forEach { snapshotState ->
            assertEquals(
                DatabaseStartupUiDecision.Splash(createDatabaseViewModels = false),
                DatabaseStartupUiPolicy.decide(DatabaseRuntimeState.Starting, snapshotState),
            )
        }
    }

    @Test
    fun recoveryCarriesStateWithoutCreatingDatabaseViewModels() {
        val recoveryState = DatabaseRuntimeState.RecoveryRequired(DatabaseRecoveryReason.KeyMissingOrInvalid)
        assertEquals(
            DatabaseStartupUiDecision.Recovery(recoveryState),
            DatabaseStartupUiPolicy.decide(recoveryState, StartupSnapshotRuntimeState.Available(snapshot())),
        )
    }

    @Test
    fun readyCreatesNormalGraphOnlyAfterVerification() {
        assertEquals(
            DatabaseStartupUiDecision.LiveRoot,
            DatabaseStartupUiPolicy.decide(
                DatabaseRuntimeState.Ready,
                StartupSnapshotRuntimeState.Available(snapshot()),
                liveRootReady = true,
            ),
        )
    }

    @Test
    fun blockedStartupDoesNotExposeRecoveryActionsWithoutPersistentTransaction() {
        assertEquals(
            DatabaseStartupUiDecision.Blocked,
            DatabaseStartupUiPolicy.decide(DatabaseRuntimeState.StartupBlocked, StartupSnapshotRuntimeState.Available(snapshot())),
        )
    }

    @Test
    fun readyKeepsSnapshotOrSplashUntilTheLiveRootActuallySucceeds() {
        assertEquals(
            DatabaseStartupUiDecision.Snapshot(snapshot(), createDatabaseViewModels = true),
            DatabaseStartupUiPolicy.decide(DatabaseRuntimeState.Ready, StartupSnapshotRuntimeState.Available(snapshot())),
        )
        assertEquals(
            DatabaseStartupUiDecision.Splash(createDatabaseViewModels = true),
            DatabaseStartupUiPolicy.decide(DatabaseRuntimeState.Ready, StartupSnapshotRuntimeState.Missing),
        )
    }

    @Test
    fun readyWithRootFlowFailureUsesDedicatedSafeErrorSurface() {
        assertEquals(
            "RootError",
            DatabaseStartupUiPolicy.decide(
                databaseState = DatabaseRuntimeState.Ready,
                snapshotState = StartupSnapshotRuntimeState.Available(snapshot()),
                liveRootFailed = true,
            )::class.simpleName,
        )
    }

    @Test
    fun startingSnapshotReadyLoadingAndReadySuccessNeverExposeABlankOrPrematureLiveRoot() {
        val snapshotState = StartupSnapshotRuntimeState.Available(snapshot())
        val starting = DatabaseStartupUiPolicy.decide(DatabaseRuntimeState.Starting, snapshotState)
        val readyLoading = DatabaseStartupUiPolicy.decide(DatabaseRuntimeState.Ready, snapshotState)
        val readySuccess = DatabaseStartupUiPolicy.decide(
            DatabaseRuntimeState.Ready,
            snapshotState,
            liveRootReady = true,
        )

        assertEquals(DatabaseStartupUiDecision.Snapshot(snapshot(), false), starting)
        assertEquals(DatabaseStartupUiDecision.Snapshot(snapshot(), true), readyLoading)
        assertEquals(DatabaseStartupUiDecision.LiveRoot, readySuccess)
    }

    @Test
    fun `主课表首次显示前等待壁纸完成，纯色终态也可放行`() {
        val snapshot = snapshot()
        val cachedRoot = DatabaseStartupUiDecision.Snapshot(snapshot, false)
        val liveRoot = DatabaseStartupUiDecision.LiveRoot

        assertEquals(
            StartupWallpaperDisplay(DatabaseStartupUiDecision.Splash(false), true),
            selectStartupWallpaperDisplay(cachedRoot, true, null, snapshot, false),
        )
        assertEquals(
            StartupWallpaperDisplay(DatabaseStartupUiDecision.Splash(true), true),
            selectStartupWallpaperDisplay(liveRoot, true, null, null, false),
        )
        assertEquals(cachedRoot, selectStartupWallpaperDisplay(cachedRoot, false, null, snapshot, false).root)
        assertEquals(liveRoot, selectStartupWallpaperDisplay(liveRoot, false, null, null, false).root)
    }

    @Test
    fun `实时壁纸准备期间只保留同一有效快照并在终态后替换`() {
        val snapshot = snapshot()
        val previousDisplay = DatabaseStartupUiDecision.Snapshot(snapshot, false)
        val liveRoot = DatabaseStartupUiDecision.LiveRoot

        val snapshotSettings = AppSettings(wallpaperUri = "content://fixtures/wallpaper", showWeekend = true)
        val liveSettings = snapshotSettings.copy(showWeekend = false)
        assertSame(liveSettings, startupWallpaperRequestSettings(liveRoot, snapshotSettings, liveSettings, snapshotSettings))
        assertEquals(
            StartupWallpaperDisplay(previousDisplay, keepSplash = false, usePreviousFrame = true),
            selectStartupWallpaperDisplay(liveRoot, true, previousDisplay, snapshot, true),
        )
        assertEquals(
            StartupWallpaperDisplay(liveRoot, keepSplash = false),
            selectStartupWallpaperDisplay(liveRoot, false, previousDisplay, snapshot, true),
        )
        assertEquals(
            StartupWallpaperDisplay(DatabaseStartupUiDecision.Splash(true), false, true),
            selectStartupWallpaperDisplay(liveRoot, true, previousDisplay, snapshot.copy(), true),
        )
    }

    @Test
    fun `活动学期修复让快照消失时只保留背景和同一壁纸请求`() {
        val snapshot = snapshot()
        val available = StartupSnapshotRuntimeState.Available(snapshot)
        val missing = StartupSnapshotRuntimeState.Missing
        val previous = DatabaseStartupUiPolicy.decide(DatabaseRuntimeState.Starting, available)
            as DatabaseStartupUiDecision.Snapshot
        val duringRepair = DatabaseStartupUiPolicy.decide(DatabaseRuntimeState.Ready, missing)
        val live = DatabaseStartupUiPolicy.decide(DatabaseRuntimeState.Ready, missing, liveRootReady = true)
        val settings = AppSettings(wallpaperUri = "content://fixtures/wallpaper")

        assertSame(settings, startupWallpaperRequestSettings(duringRepair, null, null, settings))
        assertEquals(
            StartupWallpaperDisplay(DatabaseStartupUiDecision.Splash(true), false, true),
            selectStartupWallpaperDisplay(duringRepair, false, previous, null, true),
        )
        assertEquals(
            StartupWallpaperDisplay(DatabaseStartupUiDecision.Splash(true), false),
            selectStartupWallpaperDisplay(duringRepair, false, previous, null, false),
        )
        assertEquals(
            StartupWallpaperDisplay(live, keepSplash = false),
            selectStartupWallpaperDisplay(live, false, previous, null, true),
        )
    }

    @Test
    fun `恢复与错误页优先于壁纸加载及旧快照`() {
        val snapshot = snapshot()
        val previousDisplay = DatabaseStartupUiDecision.Snapshot(snapshot, false)
        listOf(
            DatabaseStartupUiDecision.Blocked,
            DatabaseStartupUiDecision.RootError,
            DatabaseStartupUiDecision.Recovery(
                DatabaseRuntimeState.RecoveryRequired(DatabaseRecoveryReason.KeyMissingOrInvalid),
            ),
        ).forEach { decision ->
            assertEquals(
                StartupWallpaperDisplay(decision, keepSplash = false),
                selectStartupWallpaperDisplay(decision, true, previousDisplay, snapshot, true),
            )
        }
    }

    private fun snapshot() = com.dawncourse.core.domain.model.StartupSnapshot(
        protocolVersion = 1,
        profile = com.dawncourse.core.domain.model.StartupSnapshotProfile(1L, "profile"),
        semester = null,
        courses = emptyList(),
        visualSettings = com.dawncourse.core.domain.model.StartupSnapshotVisualSettings(
            dynamicColor = false,
            wallpaperUri = null,
            transparency = 0f,
            fontStyle = com.dawncourse.core.domain.model.StartupSnapshotFontStyle.SYSTEM,
            dividerType = com.dawncourse.core.domain.model.StartupSnapshotDividerType.SOLID,
            dividerWidthDp = 1f,
            dividerColor = "#ffffff",
            dividerAlpha = 1f,
            courseItemHeightDp = 64,
            maxDailySections = 12,
            sectionTimes = emptyList(),
            cardCornerRadius = 16,
            cardAlpha = 1f,
            showCourseIcons = true,
            wallpaperMode = com.dawncourse.core.domain.model.StartupSnapshotWallpaperMode.CROP,
            themeMode = com.dawncourse.core.domain.model.StartupSnapshotThemeMode.SYSTEM,
            showWeekend = true,
            showSidebarTime = true,
            showSidebarIndex = true,
            hideNonThisWeek = false,
            showDateInHeader = false,
            backgroundBlur = 0f,
            backgroundBrightness = 1f,
        ),
        createdAtEpochMillis = 1L,
        expiresAtEpochMillis = 2L,
        zoneId = "UTC",
        revision = com.dawncourse.core.domain.model.StartupSnapshotRevision("revision"),
    )
}
