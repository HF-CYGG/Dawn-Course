/**
 * 文件说明：在应用私有目录下载、验证并原子保存更新 APK。
 * 能力：
 * 1. 自动匹配设备 CPU 架构（优先 arm64-v8a 瘦身专包，无匹配回退 universal）；
 * 2. 支持多镜像线路自动容灾切换（CNB 国内高速 → GitCode 国内备用 → GitHub Releases）；
 * 3. 支持 HTTP Range 断点续传，弱网中断后无需从零重下；
 * 4. 强制 ZIP 文件头、SHA-256、包名、版本号与签名证书历史兼容性校验。
 */
package com.dawncourse.feature.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** 下载并验证完成、可以交给系统安装器的 APK。 */
data class DownloadedUpdatePackage(
    val filePath: String,
    val fileName: String,
    val expectedSha256: String,
    val expectedVersionCode: Long
)

/** 更新包下载或验证失败（可选携带安全的浏览器下载落地页地址作为兜底）。 */
class UpdatePackageException(
    val userMessage: String,
    cause: Throwable? = null,
    val fallbackDownloadPageUrl: String? = null
) : Exception(userMessage, cause)

/**
 * 更新包下载器。
 *
 * 下载结果只写入应用私有缓存，服务端提供的文件名和 MIME 均不参与本地命名。
 */
@Singleton
class UpdatePackageDownloader @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    /** APK 下载允许更长读取时间，连接策略仍严格限定为 TLS。 */
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .connectionSpecs(buildUpdateConnectionSpecs())
        .build()

    /**
     * 下载并验证更新包（自动匹配 ABI、按序多源容灾、支持 HTTP Range 断点续传）。
     *
     * @param updateInfo 已通过版本检查的远端元数据
     * @param onProgress 下载百分比；响应未提供长度时为 null
     */
    suspend fun download(
        updateInfo: UpdateInfo,
        onProgress: (Int?) -> Unit
    ): DownloadedUpdatePackage = withContext(Dispatchers.IO) {
        val supportedAbis = Build.SUPPORTED_ABIS.orEmpty().toList()
        val downloadRequest = updateInfo.toApkDownloadRequest(supportedAbis = supportedAbis)
            ?: throw UpdatePackageException(
                userMessage = "更新信息缺少有效的 HTTPS 地址或 SHA-256，已停止下载",
                fallbackDownloadPageUrl = updateInfo.downloadPageUrl?.takeIf(::isValidUpdateDownloadUrl)
            )
        val updateDirectory = File(context.cacheDir, UPDATE_PACKAGE_DIRECTORY).apply {
            if (!exists() && !mkdirs()) {
                throw UpdatePackageException("无法创建更新缓存目录，请检查设备存储空间")
            }
        }
        downloadUpdateWithFailover(
            httpClient = client,
            downloadRequest = downloadRequest,
            updateDirectory = updateDirectory,
            verifyIdentity = { apkFile, expectedVersionCode ->
                verifyDownloadedApkIdentity(context, apkFile, expectedVersionCode)
            },
            onProgress = onProgress
        )
    }
}

/**
 * 核心多镜像容灾 + HTTP Range 断点续传下载引擎（独立于 Android Context，便于纯 JVM MockWebServer 回归验证）。
 */
internal suspend fun downloadUpdateWithFailover(
    httpClient: OkHttpClient,
    downloadRequest: ApkDownloadRequest,
    updateDirectory: File,
    verifyIdentity: (File, Long) -> Boolean,
    onProgress: (Int?) -> Unit
): DownloadedUpdatePackage {
    val finalFile = File(updateDirectory, downloadRequest.fileName)
    cleanupStaleUpdateFiles(updateDirectory, finalFile)
    val verificationContext = currentCoroutineContext()

    // 1. 同版本已验证文件直接复用，避免重复消耗流量。
    if (finalFile.isFile &&
        verifyDownloadedApkPayload(
            finalFile,
            downloadRequest.expectedSha256,
            verificationContext::ensureActive
        ) &&
        verifyIdentity(finalFile, downloadRequest.expectedVersionCode)
    ) {
        verificationContext.ensureActive()
        onProgress(100)
        return finalFile.asDownloadedPackage(downloadRequest)
    }
    finalFile.delete()

    val resumableSnapshotFile = resolveResumablePartFile(updateDirectory, downloadRequest.fileName)
    val candidateUrls = downloadRequest.urls.ifEmpty { listOf(downloadRequest.url) }
    var lastFailure: Throwable? = null

    for ((index, targetUrl) in candidateUrls.withIndex()) {
        currentCoroutineContext().ensureActive()
        // 切换至备用镜像线路时清空断点快照，避免跨源续传拼接产生损坏文件。
        if (index > 0 && resumableSnapshotFile.exists()) {
            resumableSnapshotFile.delete()
        }
        // 每次下载均使用独立临时文件隔离写入，防止并发任务相互覆写污染。
        val workFile = File.createTempFile(
            "${downloadRequest.fileName}.",
            ".part",
            updateDirectory
        )
        try {
            val snapshotBytes = if (resumableSnapshotFile.isFile) resumableSnapshotFile.length() else 0L
            if (snapshotBytes in 1L until MAX_UPDATE_PACKAGE_BYTES) {
                Files.copy(
                    resumableSnapshotFile.toPath(),
                    workFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
            downloadSingleUrlWithResume(
                httpClient = httpClient,
                targetUrl = targetUrl,
                downloadRequest = downloadRequest,
                partFile = workFile,
                expectedFinalFileName = finalFile.name,
                onProgress = onProgress
            )
            currentCoroutineContext().ensureActive()

            if (!verifyDownloadedApkPayload(
                    workFile,
                    downloadRequest.expectedSha256,
                    verificationContext::ensureActive
                )
            ) {
                workFile.delete()
                resumableSnapshotFile.delete()
                throw UpdatePackageException("安装包完整性校验失败，已切换备用线路")
            }
            if (!verifyIdentity(workFile, downloadRequest.expectedVersionCode)) {
                workFile.delete()
                resumableSnapshotFile.delete()
                throw UpdatePackageException("安装包的包名、版本或签名不匹配，已停止安装")
            }
            verificationContext.ensureActive()

            moveAtomicallyOrReplace(workFile, finalFile)
            resumableSnapshotFile.delete()
            onProgress(100)
            return finalFile.asDownloadedPackage(downloadRequest)
        } catch (failure: CancellationException) {
            // 用户取消时若已推进了有效下载进度，保存断点快照供下次 Range 续传，否则清理临时文件。
            preserveOrDiscardPartialProgress(workFile, resumableSnapshotFile)
            throw failure
        } catch (failure: Throwable) {
            lastFailure = failure
            if (index == candidateUrls.lastIndex && failure !is UpdatePackageException) {
                preserveOrDiscardPartialProgress(workFile, resumableSnapshotFile)
            } else {
                workFile.delete()
                if (failure is UpdatePackageException) {
                    resumableSnapshotFile.delete()
                }
            }
        }
    }

    val fallbackMessage = if (candidateUrls.size > 1) {
        "全部 ${candidateUrls.size} 条下载线路均暂不可用，请检查网络重试或前往下载页手动下载"
    } else {
        (lastFailure as? UpdatePackageException)?.userMessage
            ?: "安装包下载失败，请检查网络和存储空间后重试"
    }
    throw UpdatePackageException(
        userMessage = fallbackMessage,
        cause = lastFailure,
        fallbackDownloadPageUrl = downloadRequest.downloadPageUrl
    )
}

/**
 * 执行单条镜像线路下载，自动尝试 HTTP Range 断点续传并在服务端不支持 Range 或返回 416 时平滑降级为全量下载。
 */
private suspend fun downloadSingleUrlWithResume(
    httpClient: OkHttpClient,
    targetUrl: String,
    downloadRequest: ApkDownloadRequest,
    partFile: File,
    expectedFinalFileName: String,
    onProgress: (Int?) -> Unit
) {
    val existingBytes = if (partFile.isFile) partFile.length() else 0L
    val resumeOffset = if (existingBytes in 1L until MAX_UPDATE_PACKAGE_BYTES) existingBytes else 0L
    if (resumeOffset == 0L && partFile.exists()) {
        partFile.delete()
    }

    val result = executeDownloadRequest(
        httpClient = httpClient,
        targetUrl = targetUrl,
        downloadRequest = downloadRequest,
        partFile = partFile,
        expectedFinalFileName = expectedFinalFileName,
        resumeOffset = resumeOffset,
        onProgress = onProgress
    )
    if (result == SingleAttemptOutcome.RETRY_FROM_ZERO) {
        partFile.delete()
        val retryResult = executeDownloadRequest(
            httpClient = httpClient,
            targetUrl = targetUrl,
            downloadRequest = downloadRequest,
            partFile = partFile,
            expectedFinalFileName = expectedFinalFileName,
            resumeOffset = 0L,
            onProgress = onProgress
        )
        if (retryResult != SingleAttemptOutcome.COMPLETED) {
            throw UpdatePackageException("安装包全量重试失败，请稍后重试")
        }
    }
}

private enum class SingleAttemptOutcome {
    COMPLETED,
    RETRY_FROM_ZERO
}

/**
 * 发起一次 OkHttp 异步流式下载；协程取消时立即 cancel 网络连接。
 */
private suspend fun executeDownloadRequest(
    httpClient: OkHttpClient,
    targetUrl: String,
    downloadRequest: ApkDownloadRequest,
    partFile: File,
    expectedFinalFileName: String,
    resumeOffset: Long,
    onProgress: (Int?) -> Unit
): SingleAttemptOutcome = suspendCancellableCoroutine { continuation ->
    val progressReporter = DownloadProgressDeduplicator(onProgress)
    val requestBuilder = Request.Builder()
        .url(targetUrl)
        .get()
    if (resumeOffset > 0L) {
        requestBuilder.header("Range", "bytes=$resumeOffset-")
    }
    val call = httpClient.newCall(requestBuilder.build())
    continuation.invokeOnCancellation {
        call.cancel()
    }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (continuation.isActive) {
                continuation.resumeWithException(e)
            }
        }

        override fun onResponse(call: Call, response: Response) {
            try {
                response.use { res ->
                    // 416 表示本地 .part 偏移已超出远端长度（可能远端已换包），回退到 0 字节重下。
                    if (res.code == 416 && resumeOffset > 0L) {
                        if (continuation.isActive) {
                            continuation.resume(SingleAttemptOutcome.RETRY_FROM_ZERO)
                        }
                        return
                    }
                    if (!res.isSuccessful) {
                        throw UpdatePackageException("安装包下载失败：HTTP ${res.code}")
                    }
                    if (!isValidUpdateDownloadUrl(res.request.url.toString())) {
                        throw UpdatePackageException("安装包重定向到了不安全的地址，已停止下载")
                    }
                    val localFileName = resolveLocalUpdatePackageFileName(
                        request = downloadRequest,
                        responseContentType = res.header("Content-Type"),
                        responseContentDisposition = res.header("Content-Disposition")
                    )
                    if (localFileName != expectedFinalFileName) {
                        throw UpdatePackageException("安装包文件名校验失败，已停止下载")
                    }
                    val body = res.body
                        ?: throw UpdatePackageException("安装包下载响应为空，请稍后重试")

                    val isPartialContent = res.code == 206 && resumeOffset > 0L
                    val validatedRangeTotal = if (isPartialContent) {
                        parseValidatedContentRangeTotal(res.header("Content-Range"), resumeOffset)
                    } else {
                        null
                    }
                    if (isPartialContent && validatedRangeTotal == null) {
                        // 服务端返回的 Content-Range 偏移不一致，安全回退为从零全量下载。
                        if (continuation.isActive) {
                            continuation.resume(SingleAttemptOutcome.RETRY_FROM_ZERO)
                        }
                        return
                    }

                    val appendMode = isPartialContent && validatedRangeTotal != null
                    val startBytes = if (appendMode) resumeOffset else 0L
                    val totalLength = when {
                        validatedRangeTotal != null -> validatedRangeTotal
                        body.contentLength() > 0L -> body.contentLength()
                        downloadRequest.expectedFileSize > 0L -> downloadRequest.expectedFileSize
                        else -> -1L
                    }
                    if (totalLength > MAX_UPDATE_PACKAGE_BYTES) {
                        throw UpdatePackageException("安装包超过安全大小限制，已停止下载")
                    }

                    val initialPercent = if (totalLength > 0L) {
                        ((startBytes * 100L) / totalLength).coerceIn(0L, 99L).toInt()
                    } else {
                        null
                    }
                    progressReporter.report(initialPercent)

                    body.byteStream().use { input ->
                        FileOutputStream(partFile, appendMode).buffered().use { output ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            var downloadedBytes = startBytes
                            while (true) {
                                if (call.isCanceled()) throw IOException("download_cancelled")
                                val read = input.read(buffer)
                                if (read < 0) break
                                downloadedBytes += read
                                if (downloadedBytes > MAX_UPDATE_PACKAGE_BYTES) {
                                    throw UpdatePackageException("安装包超过安全大小限制，已停止下载")
                                }
                                output.write(buffer, 0, read)
                                progressReporter.report(
                                    if (totalLength > 0L) {
                                        ((downloadedBytes * 100L) / totalLength)
                                            .coerceIn(0L, 99L)
                                            .toInt()
                                    } else {
                                        null
                                    }
                                )
                            }
                        }
                    }
                }
                if (continuation.isActive) {
                    continuation.resume(SingleAttemptOutcome.COMPLETED)
                }
            } catch (failure: Throwable) {
                if (continuation.isActive) {
                    continuation.resumeWithException(failure)
                }
            }
        }
    })
}

/** 仅在本次独立临时文件推进了合法进度时保存为断点快照，避免遗留空文件或超限文件。 */
private fun preserveOrDiscardPartialProgress(workFile: File, snapshotFile: File) {
    val workBytes = if (workFile.isFile) workFile.length() else 0L
    val snapshotBytes = if (snapshotFile.isFile) snapshotFile.length() else 0L
    if (workBytes in 1L until MAX_UPDATE_PACKAGE_BYTES && workBytes > snapshotBytes) {
        runCatching { moveAtomicallyOrReplace(workFile, snapshotFile) }
            .onFailure { workFile.delete() }
    } else {
        workFile.delete()
    }
}

/** 优先原子移动；若目标文件系统不支持 ATOMIC_MOVE 则平滑退回 REPLACE_EXISTING。 */
private fun moveAtomicallyOrReplace(source: File, target: File) {
    try {
        Files.move(
            source.toPath(),
            target.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING
        )
    } catch (_: IOException) {
        Files.move(
            source.toPath(),
            target.toPath(),
            StandardCopyOption.REPLACE_EXISTING
        )
    }
}

/** 构造只暴露路径和值语义的下载结果。 */
private fun File.asDownloadedPackage(request: ApkDownloadRequest): DownloadedUpdatePackage {
    return DownloadedUpdatePackage(
        filePath = absolutePath,
        fileName = name,
        expectedSha256 = request.expectedSha256,
        expectedVersionCode = request.expectedVersionCode
    )
}

/** 校验 APK 包名、目标版本以及与当前安装版本兼容的签名历史。 */
internal fun verifyDownloadedApkIdentity(
    context: Context,
    file: File,
    expectedVersionCode: Long
): Boolean {
    val packageManager = context.packageManager
    val archiveInfo = packageInfoForArchive(packageManager, file) ?: return false
    val installedInfo = packageInfoForInstalledApp(context, packageManager) ?: return false
    if (archiveInfo.packageName != context.packageName) return false
    if (PackageInfoCompat.getLongVersionCode(archiveInfo) != expectedVersionCode) return false
    if (expectedVersionCode <= PackageInfoCompat.getLongVersionCode(installedInfo)) return false
    return signaturesAreCompatible(installedInfo, archiveInfo)
}

/** 读取 APK 归档信息；Android 13 起使用类型安全 flags。 */
private fun packageInfoForArchive(packageManager: PackageManager, file: File): PackageInfo? {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        packageManager.getPackageArchiveInfo(
            file.absolutePath,
            PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
        )
    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        @Suppress("DEPRECATION")
        packageManager.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
    } else {
        @Suppress("DEPRECATION")
        packageManager.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNATURES)
    }
}

/** 读取当前应用信息，用于版本与签名兼容性校验。 */
private fun packageInfoForInstalledApp(
    context: Context,
    packageManager: PackageManager
): PackageInfo? {
    return runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageInfo(
                context.packageName,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
        }
    }.getOrNull()
}

/**
 * 校验签名兼容性。
 *
 * 单签名应用允许候选 APK 的受验证签名历史包含当前签名，从而兼容 Android 的签名轮换；
 * 多签名应用必须保持当前签名集合完全一致。
 */
@Suppress("DEPRECATION")
private fun signaturesAreCompatible(installed: PackageInfo, archive: PackageInfo): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
        return signatureDigests(installed.signatures.orEmpty()) ==
            signatureDigests(archive.signatures.orEmpty())
    }
    val installedSigningInfo = installed.signingInfo ?: return false
    val archiveSigningInfo = archive.signingInfo ?: return false
    if (installedSigningInfo.hasMultipleSigners() || archiveSigningInfo.hasMultipleSigners()) {
        return signatureDigests(installedSigningInfo.apkContentsSigners.orEmpty()) ==
            signatureDigests(archiveSigningInfo.apkContentsSigners.orEmpty())
    }
    val installedCurrent = signatureDigests(installedSigningInfo.apkContentsSigners.orEmpty())
    val archiveHistory = signatureDigests(archiveSigningInfo.signingCertificateHistory.orEmpty())
    return installedCurrent.isNotEmpty() && archiveHistory.containsAll(installedCurrent)
}

/** 将签名证书转换为稳定 SHA-256 集合。 */
private fun signatureDigests(signatures: Array<out android.content.pm.Signature>): Set<String> {
    return signatures.mapTo(linkedSetOf()) { signature ->
        MessageDigest.getInstance("SHA-256")
            .digest(signature.toByteArray())
            .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xFF) }
    }
}
