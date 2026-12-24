/**
 * 文件说明：验证系统授权页与安装器之间的单次交接状态机。
 */
package com.dawncourse.feature.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateInstallStateMachineTest {

    private val updateInfo = UpdateInfo(
        versionCode = 140,
        versionName = "1.0.6.1",
        title = "测试更新",
        content = "测试",
        downloadUrl = "https://downloads.example.com/update.apk",
        releaseDate = "2026-09-02",
        sha256 = "a".repeat(64)
    )
    private val updatePackage = DownloadedUpdatePackage(
        filePath = "/cache/update_packages/update.apk",
        fileName = "update.apk",
        expectedSha256 = "a".repeat(64),
        expectedVersionCode = 140L
    )

    @Test
    fun `同一 Ready 状态只能开始一个交接 attempt`() {
        val ready = UpdateUiState.ReadyToInstall(updateInfo, updatePackage)

        val handoff = beginInstallHandoff(
            ready,
            updatePackage,
            attemptId = 7L,
            phase = InstallHandoffPhase.AWAITING_PERMISSION
        )

        requireNotNull(handoff)
        assertEquals(7L, handoff.attemptId)
        assertNull(
            beginInstallHandoff(
                handoff,
                updatePackage,
                attemptId = 8L,
                phase = InstallHandoffPhase.AWAITING_PERMISSION
            )
        )
    }

    @Test
    fun `只有当前 attempt 能推进安装器或恢复`() {
        val handoff = UpdateUiState.InstallHandoff(
            updateInfo = updateInfo,
            updatePackage = updatePackage,
            attemptId = 7L,
            phase = InstallHandoffPhase.AWAITING_PERMISSION
        )

        assertNull(markInstallerPromptLaunched(handoff, attemptId = 6L))
        assertNull(restoreAvailableUpdate(handoff, expectedAttemptId = 6L))

        val installerState = markInstallerPromptLaunched(handoff, attemptId = 7L)
        requireNotNull(installerState)
        assertEquals(InstallHandoffPhase.INSTALLER_PROMPT_LAUNCHED, installerState.phase)
        assertTrue(restoreAvailableUpdate(installerState, expectedAttemptId = 7L) is UpdateUiState.Available)
    }

    @Test
    fun `清单失效只能清退同一前台安装或待授权交接并要求重查`() {
        val ready = UpdateUiState.ReadyToInstall(updateInfo, updatePackage, sessionId = 8L)
        assertEquals(UpdateErrorRetry.Check, installAuthorizationLost(ready, ready)?.retry)
        assertNull(installAuthorizationLost(ready.copy(), ready))

        val awaiting = requireNotNull(beginInstallHandoff(ready, updatePackage, 7L, InstallHandoffPhase.AWAITING_PERMISSION))
        val error = requireNotNull(installAuthorizationLost(awaiting, awaiting))
        assertEquals(UpdateErrorRetry.Check, error.retry)
        assertNull(error.fallbackDownloadPageUrl)
        assertNull(installAuthorizationLost(awaiting.copy(attemptId = 8L), awaiting))
        val launched = requireNotNull(markInstallerPromptLaunched(awaiting, 7L))
        assertNull(installAuthorizationLost(launched, awaiting))
        assertNull(installAuthorizationLost(launched, launched))
    }

    @Test
    fun `后台下载经过校验和镜像切换后继续留在后台且旧下载回调无效`() {
        val downloading = UpdateUiState.Downloading(updateInfo, 40)
        val background = updateDownloadVisibility(downloading, updateInfo, backgrounded = true)
        val verifying = requireNotNull(
            applyDownloadStatus(requireNotNull(background), updateInfo, UpdateDownloadStatus.Verifying)
        )
        assertEquals(UpdateUiState.Verifying(updateInfo, isBackgrounded = true), verifying)
        val nextTransfer = UpdateDownloadStatus.Transfer(percent = null)
        assertEquals(
            UpdateUiState.Downloading(updateInfo, null, isBackgrounded = true),
            applyDownloadStatus(verifying, updateInfo, nextTransfer),
        )
        val restored = updateDownloadVisibility(verifying, updateInfo, backgrounded = false)
        assertEquals(UpdateUiState.Verifying(updateInfo), restored)
        assertNull(applyDownloadStatus(verifying, updateInfo.copy(), nextTransfer))
        assertNull(applyDownloadStatus(UpdateUiState.Available(updateInfo), updateInfo, nextTransfer))
        assertNull(applyDownloadStatus(UpdateUiState.ReadyToInstall(updateInfo, updatePackage), updateInfo, nextTransfer))
    }

    @Test
    fun `后台就绪必须先恢复抽屉且强制更新不能收起`() {
        val ready = UpdateUiState.ReadyToInstall(updateInfo, updatePackage)
        val background = requireNotNull(updateDownloadVisibility(ready, updateInfo, backgrounded = true))
        assertNull(beginInstallHandoff(background, updatePackage, 7L, InstallHandoffPhase.AWAITING_PERMISSION))
        assertEquals(ready, updateDownloadVisibility(background, updateInfo, backgrounded = false))
        val forced = updateInfo.copy(isForce = true)
        assertNull(updateDownloadVisibility(UpdateUiState.Verifying(forced), forced, backgrounded = true))
    }

    @Test
    fun `退场可以跨本次下载阶段但不能消费同版重试或替换后的抽屉`() {
        val original = UpdateUiState.Downloading(updateInfo, 40, sessionId = 8L)
        val verifying = UpdateUiState.Verifying(updateInfo, sessionId = 8L)
        val ready = UpdateUiState.ReadyToInstall(updateInfo, updatePackage, sessionId = 8L)
        assertEquals(verifying.copy(isBackgrounded = true), backgroundUpdateAfterClose(verifying, original))
        assertEquals(ready.copy(isBackgrounded = true), dismissUpdateAfterClose(ready, original))
        assertNull(backgroundUpdateAfterClose(verifying.copy(sessionId = 9L), original))
        assertNull(backgroundUpdateAfterClose(ready.copy(isBackgrounded = true), original))

        val available = UpdateUiState.Available(updateInfo)
        assertEquals(available.copy(isSheetVisible = false), dismissUpdateAfterClose(available, available))
        assertNull(dismissUpdateAfterClose(original, available))
        assertNull(dismissUpdateAfterClose(available.copy(), available))

        val error = UpdateUiState.Error("网络失败", retry = UpdateErrorRetry.Check, presentationId = 1L)
        val nextError = error.copy(presentationId = 2L)
        assertEquals(UpdateErrorRetry.Check, currentErrorRetry(error, error))
        assertNull(currentErrorRetry(nextError, error))
        assertNull(dismissUpdateAfterClose(nextError, error))
    }

    @Test
    fun `授权结果被抢占时只复位同一已验证包并使旧 attempt 失效`() {
        val initial = UpdateUiState.ReadyToInstall(updateInfo, updatePackage, sessionId = 8L)
        val permission = requireNotNull(
            beginInstallHandoff(initial, updatePackage, 7L, InstallHandoffPhase.AWAITING_PERMISSION)
        )
        assertNull(restoreReadyAfterPermission(permission, 6L, updatePackage))
        assertNull(restoreReadyAfterPermission(permission, 7L, updatePackage.copy(fileName = "old.apk")))
        val ready = requireNotNull(restoreReadyAfterPermission(permission, 7L, updatePackage))
        assertEquals(initial.copy(isBackgrounded = true), ready)
        assertNull(markInstallerPromptLaunched(ready, 7L))
        assertNull(beginInstallHandoff(ready, updatePackage, 8L, InstallHandoffPhase.INSTALLER_PROMPT_LAUNCHED))
        val reopened = requireNotNull(updateDownloadVisibility(ready, updateInfo, backgrounded = false))
        val next = requireNotNull(beginInstallHandoff(reopened, updatePackage, 8L, InstallHandoffPhase.AWAITING_PERMISSION))
        assertNull(restoreReadyAfterPermission(next, 7L, updatePackage))
        assertEquals(8L, next.attemptId)
    }

    @Test
    fun `速率按真实时间与新增字节计算而且未知长度仍可采样`() {
        var nanos = 0L
        val statuses = mutableListOf<UpdateDownloadStatus.Transfer>()
        val resumed = DownloadTransferSampler(1_000L, 2_000L, { statuses += it }, nanoTime = { nanos })
        nanos += 100_000_000L
        resumed.sample(1_100L)
        assertEquals(listOf(UpdateDownloadStatus.Transfer(50)), statuses)
        nanos += 150_000_000L
        resumed.sample(1_250L)
        assertEquals(UpdateDownloadStatus.Transfer(62, 1_000L), statuses.last())

        val newMirror = DownloadTransferSampler(0L, -1L, { statuses += it }, nanoTime = { nanos })
        assertEquals(UpdateDownloadStatus.Transfer(null), statuses.last())
        nanos += 250_000_000L
        newMirror.sample(500L)
        assertEquals(UpdateDownloadStatus.Transfer(null, 2_000L), statuses.last())
    }
}
