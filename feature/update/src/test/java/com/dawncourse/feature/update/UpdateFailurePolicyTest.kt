package com.dawncourse.feature.update

import com.dawncourse.core.domain.repository.StaticAndroidUpdateSource
import com.dawncourse.core.domain.repository.StaticAndroidUpdateUnavailableException
import com.dawncourse.core.domain.repository.StaticUpdateAttemptDiagnostic
import com.dawncourse.core.domain.repository.StaticUpdateFailureReason
import com.dawncourse.core.domain.repository.StaticUpdateFailureStage
import com.dawncourse.core.domain.repository.StaticUpdateMirrorId
import dagger.Lazy
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 文件说明：锁定更新检查失败时手动与自动入口的可见状态边界。
 */
class UpdateFailurePolicyTest {

    /** 手动检查失败应显示不包含底层异常内容的通用错误。 */
    @Test
    fun `手动检查失败显示安全错误状态`() {
        val state = updateFailureState(isManual = true)

        assertTrue(state is UpdateUiState.Error)
        assertEquals("检查更新失败，请检查网络或稍后重试", (state as UpdateUiState.Error).message)
    }

    /** 自动检查失败不能阻塞首页，也不应冒泡底层网络错误。 */
    @Test
    fun `自动检查失败回到空闲状态`() {
        assertEquals(UpdateUiState.Idle, updateFailureState(isManual = false))
    }

    @Test
    fun `手动无更新进入内联结果并且已装说明只采用同版本日志`() {
        val installed = UpdateInfo(
            versionCode = 140,
            versionName = "远程版本名",
            title = "发布标题",
            content = "已安装版本日志",
            downloadUrl = "https://example.com/app.apk",
            releaseDate = "2026-12-23",
        )
        val older = installed.copy(versionCode = 139, content = "历史日志")
        val newer = installed.copy(versionCode = 141, content = "新版本日志")

        assertEquals(UpdateUiState.NoUpdate("本机版本"), checkedUpdateState(older, 140, "本机版本", true, null))
        assertEquals(UpdateUiState.NoUpdate("本机版本"), checkedUpdateState(installed, 140, "本机版本", true, null))
        assertEquals(UpdateUiState.Idle, checkedUpdateState(newer, 140, "本机版本", false, 141))
        assertEquals(UpdateUiState.Available(newer), checkedUpdateState(newer, 140, "本机版本", true, 141))
        val forced = newer.copy(minSupportedVersionCode = 141)
        assertEquals(
            UpdateUiState.Available(forced.copy(isForce = true)),
            checkedUpdateState(forced, 140, "本机版本", false, 141),
        )

        val current = installedVersionInfo("本机版本", 140, installed)
        assertEquals("本机版本", current.versionName)
        assertEquals(installed.content, current.content)
        assertEquals("", current.downloadUrl)
        assertNull(installedVersionInfo("本机版本", 140, older).content)
        assertNull(installedVersionInfo("本机版本", 140, newer).content)
        assertEquals("本机记录", installedVersionInfo("本机版本", 140, newer, "本机记录").content)
        assertEquals(installed.content, installedVersionInfo("本机版本", 140, installed, "本机记录").content)
    }

    @Test
    fun `检查中及后台业务允许本机说明，前台强更与诊断保持优先`() {
        val info = UpdateInfo(141, "版本", title = null, content = null, downloadUrl = "", releaseDate = null)
        val pkg = DownloadedUpdatePackage("/cache/app.apk", "app.apk", "a".repeat(64), 141L)
        assertTrue(UpdateUiState.Checking.canShowInstalledVersion())
        assertTrue(UpdateUiState.Downloading(info, 40, isBackgrounded = true).canShowInstalledVersion())
        assertTrue(UpdateUiState.Verifying(info, isBackgrounded = true).canShowInstalledVersion())
        assertTrue(UpdateUiState.ReadyToInstall(info, pkg, isBackgrounded = true).canShowInstalledVersion())
        assertFalse(UpdateUiState.Available(info.copy(isForce = true)).canShowInstalledVersion())
        assertFalse(UpdateUiState.Error("连接错误").canShowInstalledVersion())
        assertFalse(UpdateUiState.ReadyToInstall(info, pkg).canShowInstalledVersion())
    }

    @Test
    fun `诊断仅显示受控节点和真实 HTTP 状态并保留独立安全摘要`() {
        val hidden = "secret=private"
        val failure = UpdateRepository.UpdateCheckException(
            userMessage = hidden,
            debugDetails = listOf(
                UpdateEndpointRequestException("Dawn Server", hidden, "http", hidden, httpStatus = 503),
                UpdateEndpointRequestException(hidden, hidden, hidden, hidden, SocketTimeoutException(hidden)),
            ),
        )
        val diagnostic = safeUpdateCheckDiagnostic(failure)
        assertEquals("Dawn Server · HTTP 503\n更新节点 · 连接或读取超时", diagnostic)
        val manual = updateFailureState(isManual = true, diagnosticLog = diagnostic) as UpdateUiState.Error
        assertFalse(manual.message.contains(hidden))
        assertFalse(manual.message.contains("HTTP 503"))
        assertEquals(diagnostic, manual.diagnosticLog)
        assertEquals(UpdateUiState.Idle, updateFailureState(isManual = false, diagnosticLog = diagnostic))
    }

    @Test
    fun `静态源全返回 404 时输出逐站明细和结论且主文案保持安全摘要`() = runBlocking {
        val unavailable = StaticAndroidUpdateUnavailableException(
            attempts = listOf(
                StaticUpdateAttemptDiagnostic(
                    StaticUpdateMirrorId.CNB,
                    StaticUpdateFailureStage.MANIFEST_FETCH,
                    StaticUpdateFailureReason.HTTP_ERROR,
                    httpStatus = 404,
                ),
                StaticUpdateAttemptDiagnostic(
                    StaticUpdateMirrorId.GITCODE,
                    StaticUpdateFailureStage.MANIFEST_FETCH,
                    StaticUpdateFailureReason.HTTP_ERROR,
                    httpStatus = 404,
                ),
                StaticUpdateAttemptDiagnostic(
                    StaticUpdateMirrorId.GITHUB,
                    StaticUpdateFailureStage.MANIFEST_FETCH,
                    StaticUpdateFailureReason.HTTP_ERROR,
                    httpStatus = 404,
                ),
            ),
        )
        val source = object : StaticAndroidUpdateSource {
            override suspend fun readUpdate(refresh: Boolean): Result<String?> = Result.failure(unavailable)
        }
        val repository = UpdateRepository(Lazy { source }, Lazy { error("不应访问下载器") })
        val failure = repository.checkUpdate(143).exceptionOrNull()!!
        val diagnostic = safeUpdateCheckDiagnostic(failure)
        assertEquals(
            "CNB 镜像 · 清单请求 HTTP 404\n" +
                "GitCode 镜像 · 清单请求 HTTP 404\n" +
                "GitHub 镜像 · 清单请求 HTTP 404\n" +
                "结论：更新源尚未发布可用清单（HTTP 404）",
            diagnostic,
        )
        val manual = updateFailureState(isManual = true, diagnosticLog = diagnostic) as UpdateUiState.Error
        assertEquals("检查更新失败，请检查网络或稍后重试", manual.message)
        assertFalse(manual.message.contains("404"))
    }

    @Test
    fun `无明细时按底层异常类型输出分类而非模糊更新请求`() {
        val wrapped = UpdateRepository.UpdateCheckException(
            userMessage = "检查更新失败，请稍后重试",
            cause = IOException("network down"),
        )
        assertEquals("检查更新 · 网络或文件读写", safeUpdateCheckDiagnostic(wrapped))
    }
}
