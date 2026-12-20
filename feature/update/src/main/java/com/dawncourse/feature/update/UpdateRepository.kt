package com.dawncourse.feature.update

import com.dawncourse.core.domain.repository.StaticAndroidUpdateSource
import com.dawncourse.core.domain.util.runSuspendCatching
import com.google.gson.Gson
import dagger.Lazy
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val UPDATE_AUTHORIZATION_CHANGED_MESSAGE = "更新清单已变更或到期，请重新检查更新"

/** 使用静态签名源检查版本，并在应用私有目录下载、验证更新包。 */
@Singleton
class UpdateRepository @Inject constructor(
    private val source: Lazy<StaticAndroidUpdateSource>,
    private val packageDownloader: Lazy<UpdatePackageDownloader>,
) {
    /** 对外保留可恢复的固定文案和结构化诊断契约。 */
    class UpdateCheckException(
        val userMessage: String,
        val debugDetails: List<UpdateEndpointRequestException> = emptyList(),
        cause: Throwable? = null
    ) : Exception(userMessage, cause)

    private val gson by lazy { Gson() }

    /**
     * 检查候选静态清单。不携带本机版本、ABI 或通道参数发起请求。
     *
     * @param currentVersionCode 本机版本，只保留既有调用接口，版本比较由上层处理。
     * @param channel 兼容既有入口，受信清单的候选通道由 APK 固定。
     */
    @Suppress("UNUSED_PARAMETER")
    suspend fun checkUpdate(
        currentVersionCode: Long = 0L,
        channel: String = "stable",
    ): Result<UpdateInfo> = withContext(Dispatchers.IO) {
        try {
            Result.success(readTrustedUpdate(refresh = true) ?: noApkUpdate)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Result.failure(UpdateCheckException("检查更新失败，请稍后重试", cause = failure))
        }
    }

    private suspend fun readTrustedUpdate(refresh: Boolean): UpdateInfo? =
        source.get().readUpdate(refresh).getOrThrow()?.let { json -> gson.fromJson(json, UpdateInfo::class.java) }

    /** 只读取当前签名缓存。通用包和 ABI 包均需同时匹配版本号与摘要。 */
    internal suspend fun isInstallAuthorized(updatePackage: DownloadedUpdatePackage): Boolean {
        val update = runSuspendCatching { readTrustedUpdate(refresh = false) }.getOrNull() ?: return false
        if (update.versionCode.toLong() != updatePackage.expectedVersionCode) return false
        val expectedSha256 = updatePackage.expectedSha256
        return update.sha256.equals(expectedSha256, ignoreCase = true) ||
            update.abiPackages.orEmpty().values.any { it.sha256.equals(expectedSha256, ignoreCase = true) }
    }

    /**
     * 在应用私有目录下载并验证更新 APK。
     *
     * 下载取消必须继续向上传播，避免用户关闭弹窗后仍在后台写文件。
     */
    suspend fun downloadUpdate(
        updateInfo: UpdateInfo,
        onProgress: (Int?) -> Unit
    ): Result<DownloadedUpdatePackage> = downloadUpdateWithStatus(updateInfo, {}, onProgress)

    /** 在实际进入校验或切换下载路线时发布状态，仍沿用原下载安全边界。 */
    internal suspend fun downloadUpdateWithStatus(
        updateInfo: UpdateInfo,
        onStatus: (UpdateDownloadStatus) -> Unit,
        onProgress: (Int?) -> Unit = {},
    ): Result<DownloadedUpdatePackage> {
        return try {
            val current = readTrustedUpdate(refresh = false)
            if (current != updateInfo) {
                throw UpdatePackageException(UPDATE_AUTHORIZATION_CHANGED_MESSAGE)
            }
            Result.success(packageDownloader.get().downloadWithStatus(updateInfo, onStatus, onProgress))
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            Result.failure(failure)
        }
    }
    private companion object {
        // 保留既有 UI 对「没有更高版本」的结果路径，也避免把无 APK 误报为网络故障。
        val noApkUpdate = UpdateInfo(0, "", title = null, content = null, downloadUrl = "", releaseDate = null)
    }
}
