package com.dawncourse.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateHostContractTest {
    private val source = File("src/main/java/com/dawncourse/app/MainActivity.kt").readText()

    @Test
    fun `同一发布窗口承接下载和校验且仅安装按钮可以启动安装准备`() {
        assertEquals(1, Regex("""\bUpdateDialog\(""").findAll(source).count())
        assertEquals(2, Regex("""\binstallReadyUpdate\(""").findAll(source).count())
        val sheet = source.substringAfter("UpdateDialog(").substringBefore("if (updateError")
        assertTrue(sheet.contains("isDownloading = download != null"))
        assertTrue(sheet.contains("isVerifying = verifying"))
        assertTrue(sheet.contains("isReadyToInstall = ready != null"))
        assertTrue(sheet.contains("onInstallNow = ready?.let { { installReadyUpdate(it) } }"))
        val prepare = source.substringAfter("fun installReadyUpdate(").substringBefore("// Navigation Host")
        assertTrue(prepare.contains("UpdateInstaller.prepare("))
        assertTrue(prepare.contains("preparingInstall ||"))
        assertTrue(prepare.contains("updateViewModel.uiState.value !== state"))
        assertTrue(prepare.contains("canLaunchPendingInstall("))
        val beforeLaunch = prepare.substringAfter("lifecycle.currentStateFlow.first").substringBefore("when (installAction)")
        val afterAuthorization = beforeLaunch.substringAfter("hasCurrentInstallAuthorization(state.updatePackage)", "")
        assertTrue(afterAuthorization.contains("if (updateViewModel.uiState.value !== state) return@launch"))
        assertTrue(afterAuthorization.contains("requireInstallRecheck(state)"))
        assertFalse(source.contains("LaunchedEffect(state.updatePackage"))
    }

    @Test
    fun `内联新版本入口可恢复状态，胶囊只在正常实时根挂载`() {
        assertEquals(1, Regex("""\bUpdateLivePill\(""").findAll(source).count())
        val live = source.substringAfter("DatabaseStartupUiDecision.LiveRoot -> {")
        assertTrue(live.contains("is UpdateUiState.NoUpdate -> return SettingsAboutUpdateState.UpToDate"))
        assertTrue(live.contains("openUpdateOrCheck(BuildConfig.VERSION_NAME, currentVersionCode)"))
        assertTrue(live.contains("restoreForegroundDownload("))
        assertTrue(live.contains("val pillInfo = if (canShowUpdates)"))
        val startup = source.substringBefore("DatabaseStartupUiDecision.LiveRoot -> {")
        assertFalse(startup.contains("UpdateLivePill("))
    }

    @Test
    fun `权限返回与权限提示重试均检查实时交接资格`() {
        val permission = source.substringAfter("val unknownSourcePermissionLauncher")
            .substringBefore("// 读取上一次启动")
        assertTrue(permission.contains("if (!isCurrentInstallAttempt(installAttemptId, phase)) return@launch"))
        assertTrue(permission.contains("if (!canHandOffUpdate())"))
        assertTrue(permission.contains("canLaunchPendingInstall("))
        assertTrue(permission.contains("canHandOffUpdate() && installPermissionHint?.first === target"))
        val beforeLaunch = permission.substringAfter("lifecycle.currentStateFlow.first").substringBefore("when (installAction)")
        val afterAuthorization = beforeLaunch.substringAfter("hasCurrentInstallAuthorization(updatePackage)", "")
        assertTrue(afterAuthorization.contains("!isCurrentInstallAttempt(installAttemptId, phase)"))
        assertTrue(afterAuthorization.contains("updateViewModel.uiState.value !== expectedHandoff"))
        assertTrue(afterAuthorization.contains("requireInstallRecheck(expectedHandoff)"))
        val eligibility = source.substringAfter("fun canHandOffUpdate()").substringBefore("fun canLaunchPendingInstall(")
        assertTrue(eligibility.contains("Lifecycle.State.RESUMED"))
        assertTrue(eligibility.contains("viewModel.exhaustedMuteRecoveries.value.isEmpty()"))
        assertTrue(eligibility.contains("!updateSheetClosing"))
    }

    @Test
    fun `旋转通过各会话的可保存入口查找当前组合的返焦对象`() {
        assertTrue(source.contains("var updateFocusEntry by rememberSaveable"))
        assertTrue(source.contains("var versionFocusEntry by rememberSaveable"))
        val mapping = source.substringAfter("fun focusRequesterFor(").substringBefore("var updateSheetClosing")
        assertTrue(mapping.contains("UpdateFocusEntry.AboutCheck -> updateCheckFocusRequester"))
        assertTrue(mapping.contains("UpdateFocusEntry.AboutVersion -> updateVersionFocusRequester"))
        assertTrue(mapping.contains("UpdateFocusEntry.LivePill -> updatePillFocusRequester"))
        val check = source.substringAfter("onCheckUpdate = {").substringBefore("aboutUpdateState =")
        val version = source.substringAfter("onShowCurrentVersion = {").substringBefore("updateCheckFocusRequester =")
        val pill = source.substringAfter("UpdateLivePill(").substringBefore("if (releaseInfo != null)")
        assertTrue(check.contains("updateFocusEntry = UpdateFocusEntry.AboutCheck"))
        assertTrue(version.contains("if (opened) versionFocusEntry = UpdateFocusEntry.AboutVersion"))
        assertFalse(version.contains("updateFocusEntry ="))
        assertTrue(pill.contains("updateFocusEntry = UpdateFocusEntry.LivePill"))
        assertTrue(source.contains("focusRequesterFor(updateFocusEntry)"))
        assertTrue(source.contains("focusRequesterFor(versionFocusEntry).takeIf { pendingReleaseInfo == null }"))
        val startup = source.substringAfter("// 首次实时绘制后再从前台检查更新").substringBefore("// 仅在设置加载成功")
        assertTrue(startup.contains("isManual = false"))
        assertTrue(startup.contains("updateFocusEntry = null"))
        assertFalse(startup.contains("versionFocusEntry ="))
    }
}
