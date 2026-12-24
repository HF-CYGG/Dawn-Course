package com.dawncourse.feature.update

import com.dawncourse.core.domain.repository.StaticAndroidUpdateSource
import com.dawncourse.core.domain.repository.StaticAndroidUpdateUnavailableException
import com.dawncourse.core.domain.repository.StaticUpdateFailureReason
import com.dawncourse.core.domain.repository.StaticUpdateFailureStage
import com.dawncourse.core.domain.repository.StaticUpdateMirrorId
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
            val details = if (failure is StaticAndroidUpdateUnavailableException) {
                failure.toEndpointDiagnostics()
            } else {
                emptyList()
            }
            Result.failure(UpdateCheckException("检查更新失败，请稍后重试", debugDetails = details, cause = failure))
        }
    }

    /** 将静态更新源的受控尝试记录转换为格式化器可消费的节点诊断，不携带任何地址或原文。 */
    private fun StaticAndroidUpdateUnavailableException.toEndpointDiagnostics(): List<UpdateEndpointRequestException> =
        attempts.map { attempt ->
            val label = when (attempt.mirror) {
                StaticUpdateMirrorId.CNB -> "CNB 镜像"
                StaticUpdateMirrorId.GITCODE -> "GitCode 镜像"
                StaticUpdateMirrorId.GITHUB -> "GitHub 镜像"
                StaticUpdateMirrorId.OTHER -> "静态镜像"
            }
            val stage = when (attempt.stage) {
                StaticUpdateFailureStage.MANIFEST_FETCH ->
                    if (attempt.reason == StaticUpdateFailureReason.HTTP_ERROR) "static_manifest_http" else "static_manifest_fetch"
                StaticUpdateFailureStage.MANIFEST_VERIFY -> "static_manifest_verify"
                StaticUpdateFailureStage.MANIFEST_EXPIRED -> "static_manifest_expired"
                StaticUpdateFailureStage.OBJECT_FETCH ->
                    if (attempt.reason == StaticUpdateFailureReason.HTTP_ERROR) "static_object_http" else "static_object_fetch"
                StaticUpdateFailureStage.RELEASE_VERIFY -> "static_release_verify"
                StaticUpdateFailureStage.CACHE_UNAVAILABLE -> "static_cache"
            }
            val reasonText = when (attempt.reason) {
                StaticUpdateFailureReason.HTTP_ERROR ->
                    attempt.httpStatus?.takeIf { it in 100..599 }?.let { "HTTP $it" } ?: "HTTP 响应"
                StaticUpdateFailureReason.TIMEOUT -> "连接或读取超时"
                StaticUpdateFailureReason.DNS_ERROR -> "域名解析"
                StaticUpdateFailureReason.TLS_ERROR -> "TLS 连接"
                StaticUpdateFailureReason.NETWORK_IO -> "网络读写"
                StaticUpdateFailureReason.RESPONSE_EMPTY -> "响应为空"
                StaticUpdateFailureReason.RESPONSE_TOO_LARGE -> "响应超限"
                StaticUpdateFailureReason.SIGNATURE_OR_FORMAT -> "签名或格式校验"
                StaticUpdateFailureReason.EXPIRED -> "清单已过期"
                StaticUpdateFailureReason.ROLLBACK_OR_INCONSISTENT -> "版本不一致或回退"
                StaticUpdateFailureReason.CACHE_UNAVAILABLE -> "本地缓存不可用"
                StaticUpdateFailureReason.UNKNOWN -> "未知异常"
            }
            UpdateEndpointRequestException(
                endpointLabel = label,
                endpointUrl = "",
                stage = stage,
                detail = reasonText,
                httpStatus = attempt.httpStatus,
            )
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
