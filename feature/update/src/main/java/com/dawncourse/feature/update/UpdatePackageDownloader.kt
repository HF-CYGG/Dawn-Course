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
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** 无法从更新信息得到可执行下载请求时使用的安全提示。 */
private const val INVALID_UPDATE_DOWNLOAD_MESSAGE = "更新信息缺少有效的 HTTPS 地址或 SHA-256，已停止下载"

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
    val fallbackDownloadPageUrl: String? = null,
    internal val diagnosticLog: String? = null,
) : Exception(userMessage, cause)

/** 下载器在真实传输与校验边界发布的状态。 */
internal sealed interface UpdateDownloadStatus {
    /** 本次传输的百分比与采样速率；未知总长度仍可测量速率。 */
    data class Transfer(val percent: Int?, val bytesPerSecond: Long? = null) : UpdateDownloadStatus

    /** 已开始校验本地缓存或刚传完的 APK。 */
    data object Verifying : UpdateDownloadStatus
}

/**
 * 更新包下载器。
 *
 * 下载结果只写入应用私有缓存，服务端提供的文件名和 MIME 均不参与本地命名。
 */
@Singleton
class UpdatePackageDownloader @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    /** APK 从签名直链出发，跳转只允许构建时批准的来源。 */
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .connectionSpecs(buildUpdateConnectionSpecs())
        .build()
        .withApkRedirectPolicy(parseApprovedApkRedirectOrigins(BuildConfig.STATIC_ANDROID_APK_REDIRECT_ORIGINS))

    // 旧 Activity 的 ViewModel 取消后，新的请求仍须等待同一缓存目录的写入结束。
    private val downloadMutex = Mutex()

    /** 下载并验证更新包，保留百分比回调入口。 */
    suspend fun download(
        updateInfo: UpdateInfo,
        onProgress: (Int?) -> Unit
    ): DownloadedUpdatePackage = downloadWithStatus(updateInfo, onProgress = onProgress)

    /**
     * 下载并验证更新包（自动匹配 ABI、按序多源容灾、支持 HTTP Range 断点续传）。
     *
     * @param updateInfo 已通过版本检查的远端元数据
     * @param onProgress 下载百分比；响应未提供长度时为 null
     */
    internal suspend fun downloadWithStatus(
        updateInfo: UpdateInfo,
        onStatus: (UpdateDownloadStatus) -> Unit = {},
        onProgress: (Int?) -> Unit = {},
    ): DownloadedUpdatePackage = withContext(Dispatchers.IO) {
        downloadMutex.withLock { downloadLocked(updateInfo, onStatus, onProgress) }
    }

    private suspend fun downloadLocked(
        updateInfo: UpdateInfo,
        onStatus: (UpdateDownloadStatus) -> Unit,
        onProgress: (Int?) -> Unit,
    ): DownloadedUpdatePackage {
        val supportedAbis = Build.SUPPORTED_ABIS.orEmpty().toList()
        val downloadRequest = updateInfo.toApkDownloadRequest(supportedAbis = supportedAbis)
            ?: throw UpdatePackageException(
                userMessage = INVALID_UPDATE_DOWNLOAD_MESSAGE,
                fallbackDownloadPageUrl = updateInfo.downloadPageUrl?.takeIf(::isValidUpdateDownloadUrl)
            )
        val updateDirectory = File(context.cacheDir, UPDATE_PACKAGE_DIRECTORY).apply {
            if (!exists() && !mkdirs()) {
                throw UpdatePackageException("无法创建更新缓存目录，请检查设备存储空间")
            }
        }
        return downloadUpdateWithFailover(
            httpClient = client,
            downloadRequest = downloadRequest,
            updateDirectory = updateDirectory,
            verifyIdentity = { apkFile, expectedVersionCode ->
                verifyDownloadedApkIdentity(context, apkFile, expectedVersionCode)
            },
            onStatus = onStatus,
            onProgress = onProgress,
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
    onStatus: (UpdateDownloadStatus) -> Unit = {},
    onProgress: (Int?) -> Unit = {},
): DownloadedUpdatePackage {
    // 在候选边界收敛为 OkHttp 已解析的地址，复用到实际请求、断点命名与成功清理。
    val candidateUrls = downloadRequest.urls.ifEmpty { listOf(downloadRequest.url) }
        .mapNotNull { it.toHttpUrlOrNull() }
    if (candidateUrls.isEmpty()) {
        throw UpdatePackageException(
            userMessage = INVALID_UPDATE_DOWNLOAD_MESSAGE,
            fallbackDownloadPageUrl = downloadRequest.downloadPageUrl,
        )
    }
    val finalFile = File(updateDirectory, downloadRequest.fileName)
    cleanupStaleUpdateFiles(updateDirectory, finalFile)
    val verificationContext = currentCoroutineContext()

    // 1. 同版本已验证文件直接复用，避免重复消耗流量。
    if (finalFile.isFile) {
        onStatus(UpdateDownloadStatus.Verifying)
        if (downloadRequest.matchesExpectedSize(finalFile) && verifyDownloadedApkPayload(
                finalFile,
                downloadRequest.expectedSha256,
                verificationContext::ensureActive
            ) && verifyIdentity(finalFile, downloadRequest.expectedVersionCode)
        ) {
            verificationContext.ensureActive()
            onProgress(100)
            return finalFile.asDownloadedPackage(downloadRequest)
        }
    }
    finalFile.delete()

    var lastFailure: Throwable? = null
    val diagnostics = mutableListOf<String>()

    for ((index, targetUrl) in candidateUrls.withIndex()) {
        verificationContext.ensureActive()
        onStatus(UpdateDownloadStatus.Transfer(percent = null))
        val resumeFiles = UpdateResumeFiles(updateDirectory, downloadRequest, targetUrl)
        val savedSnapshot = resumeFiles.find()
        var resumableSnapshotFile = savedSnapshot
        // 每次下载均使用独立临时文件隔离写入，防止并发任务相互覆写污染。
        val workFile = File.createTempFile(
            "${downloadRequest.fileName}.",
            ".part",
            updateDirectory
        )
        try {
            if (savedSnapshot != null) {
                Files.copy(
                    savedSnapshot.toPath(),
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
                resumeSource = savedSnapshot?.let(resumeFiles::sourceOf),
                onTransferSource = { source, append ->
                    val target = resumeFiles.fileFor(source)
                    if (!append || resumableSnapshotFile != target) resumableSnapshotFile?.delete()
                    resumableSnapshotFile = target
                },
                onResumeRejected = {
                    resumableSnapshotFile?.delete()
                    resumableSnapshotFile = null
                },
                onStatus = onStatus,
                onProgress = onProgress,
            )
            verificationContext.ensureActive()
            onStatus(UpdateDownloadStatus.Verifying)

            if (!downloadRequest.matchesExpectedSize(workFile) || !verifyDownloadedApkPayload(
                    workFile,
                    downloadRequest.expectedSha256,
                    verificationContext::ensureActive
                )
            ) {
                workFile.delete()
                resumableSnapshotFile?.delete()
                throw UpdatePackageException(
                    "安装包完整性校验失败，已切换备用线路", diagnosticLog = "长度 / SHA-256 / APK 文件头"
                )
            }
            if (!verifyIdentity(workFile, downloadRequest.expectedVersionCode)) {
                workFile.delete()
                resumableSnapshotFile?.delete()
                throw UpdatePackageException(
                    "安装包的包名、版本或签名不匹配，已停止安装", diagnosticLog = "APK 身份校验"
                )
            }
            verificationContext.ensureActive()

            moveAtomicallyOrReplace(workFile, finalFile)
            candidateUrls.forEach { url ->
                UpdateResumeFiles(updateDirectory, downloadRequest, url).find()?.delete()
            }
            onProgress(100)
            return finalFile.asDownloadedPackage(downloadRequest)
        } catch (failure: CancellationException) {
            // 用户取消时若已推进了有效下载进度，保存断点快照供下次 Range 续传，否则清理临时文件。
            preserveOrDiscardPartialProgress(workFile, resumableSnapshotFile)
            throw failure
        } catch (failure: Throwable) {
            lastFailure = failure
            diagnostics += "下载线路 ${index + 1} · ${safeUpdateFailureCategory(failure)}"
            if (index == candidateUrls.lastIndex && failure !is UpdatePackageException) {
                preserveOrDiscardPartialProgress(workFile, resumableSnapshotFile)
            } else {
                workFile.delete()
                if (failure is UpdatePackageException) {
                    resumableSnapshotFile?.delete()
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
        fallbackDownloadPageUrl = downloadRequest.downloadPageUrl,
        diagnosticLog = diagnostics.joinToString("\n"),
    )
}

/**
 * 执行单条镜像线路下载，自动尝试 HTTP Range 断点续传并在服务端不支持 Range 或返回 416 时平滑降级为全量下载。
 */
private suspend fun downloadSingleUrlWithResume(
    httpClient: OkHttpClient,
    targetUrl: HttpUrl,
    downloadRequest: ApkDownloadRequest,
    partFile: File,
    expectedFinalFileName: String,
    resumeSource: String?,
    onTransferSource: (String, Boolean) -> Unit,
    onResumeRejected: () -> Unit,
    onStatus: (UpdateDownloadStatus) -> Unit,
    onProgress: (Int?) -> Unit,
) {
    val existingBytes = if (partFile.isFile) partFile.length() else 0L
    val resumeOffset = if (resumeSource != null && existingBytes in 1L until MAX_UPDATE_PACKAGE_BYTES) {
        existingBytes
    } else 0L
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
        resumeSource = resumeSource,
        onTransferSource = onTransferSource,
        onStatus = onStatus,
        onProgress = onProgress
    )
    if (result == SingleAttemptOutcome.RETRY_FROM_ZERO) {
        onResumeRejected()
        partFile.delete()
        val retryResult = executeDownloadRequest(
            httpClient = httpClient,
            targetUrl = targetUrl,
            downloadRequest = downloadRequest,
            partFile = partFile,
            expectedFinalFileName = expectedFinalFileName,
            resumeOffset = 0L,
            resumeSource = null,
            onTransferSource = onTransferSource,
            onStatus = onStatus,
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
    targetUrl: HttpUrl,
    downloadRequest: ApkDownloadRequest,
    partFile: File,
    expectedFinalFileName: String,
    resumeOffset: Long,
    resumeSource: String?,
    onTransferSource: (String, Boolean) -> Unit,
    onStatus: (UpdateDownloadStatus) -> Unit,
    onProgress: (Int?) -> Unit,
): SingleAttemptOutcome {
    val responseClosed = CompletableDeferred<Unit>()
    try {
        return suspendCancellableCoroutine { continuation ->
            try {
                enqueueDownloadRequest(
                    httpClient, targetUrl, downloadRequest, partFile, expectedFinalFileName,
                    resumeOffset, resumeSource, onTransferSource, onStatus, onProgress, responseClosed, continuation,
                )
            } catch (failure: Throwable) {
                responseClosed.complete(Unit)
                throw failure
            }
        }
    } finally {
        // cancel 唤醒协程时 OkHttp 仍可能在关闭输出流。等待回调退出后才能移动断点。
        withContext(NonCancellable) { responseClosed.await() }
    }
}

private fun enqueueDownloadRequest(
    httpClient: OkHttpClient,
    targetUrl: HttpUrl,
    downloadRequest: ApkDownloadRequest,
    partFile: File,
    expectedFinalFileName: String,
    resumeOffset: Long,
    resumeSource: String?,
    onTransferSource: (String, Boolean) -> Unit,
    onStatus: (UpdateDownloadStatus) -> Unit,
    onProgress: (Int?) -> Unit,
    responseClosed: CompletableDeferred<Unit>,
    continuation: CancellableContinuation<SingleAttemptOutcome>,
) {
    val progressReporter = DownloadProgressDeduplicator(onProgress)
    val requestBuilder = Request.Builder()
        .url(targetUrl)
        .get()
    if (resumeOffset > 0L) {
        requestBuilder.header("Range", "bytes=$resumeOffset-")
    }
    // 每一跳都独立核对完整 URL 的摘要，只向创建断点的实际地址发送 Range。
    val client = if (resumeOffset > 0L) {
        httpClient.newBuilder().addNetworkInterceptor { chain ->
            val request = chain.request()
            chain.proceed(
                if (request.header("Range") != null && updateResumeSource(request.url) != resumeSource) {
                    request.newBuilder().removeHeader("Range").build()
                } else request,
            )
        }.build()
    } else httpClient
    val call = client.newCall(requestBuilder.build())
    continuation.invokeOnCancellation {
        call.cancel()
    }
    call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            try {
                if (continuation.isActive) continuation.resumeWithException(e)
            } finally {
                responseClosed.complete(Unit)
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
                        throw UpdatePackageException(
                            "安装包下载失败：HTTP ${res.code}", diagnosticLog = "HTTP ${res.code}"
                        )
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

                    val responseSource = updateResumeSource(res.request.url)
                    val isPartialContent = res.code == 206 && resumeOffset > 0L
                    val validatedRangeTotal = if (isPartialContent && responseSource == resumeSource) {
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
                    val signedSize = downloadRequest.expectedFileSize
                    if (signedSize > 0L && totalLength != signedSize) {
                        throw UpdatePackageException("安装包响应与签名长度不一致，已停止下载")
                    }

                    // 输出开始接管临时文件后，快照归属才切换至本响应。
                    if (call.isCanceled()) throw IOException("download_cancelled")
                    val sampler = DownloadTransferSampler(startBytes, totalLength, onStatus)
                    progressReporter.report(sampler.percent(startBytes))

                    body.byteStream().use { input ->
                        FileOutputStream(partFile, appendMode).buffered().use { output ->
                            onTransferSource(responseSource, appendMode)
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            var downloadedBytes = startBytes
                            while (true) {
                                if (call.isCanceled()) throw IOException("download_cancelled")
                                val read = input.read(buffer)
                                if (read < 0) break
                                downloadedBytes += read
                                if (downloadedBytes > MAX_UPDATE_PACKAGE_BYTES ||
                                    signedSize > 0L && downloadedBytes > signedSize
                                ) {
                                    throw UpdatePackageException("安装包超过安全大小限制，已停止下载")
                                }
                                output.write(buffer, 0, read)
                                progressReporter.report(sampler.percent(downloadedBytes))
                                sampler.sample(downloadedBytes)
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
            } finally {
                responseClosed.complete(Unit)
            }
        }
    })
}

/** 使用当前请求写出的字节差，断点已有字节只进入百分比。 */
internal class DownloadTransferSampler(
    startBytes: Long,
    private val totalLength: Long,
    private val emit: (UpdateDownloadStatus.Transfer) -> Unit,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    private var lastBytes = startBytes
    private var lastNanos = nanoTime()

    init {
        emit(UpdateDownloadStatus.Transfer(percent(startBytes)))
    }

    fun percent(bytes: Long): Int? = if (totalLength > 0L) {
        ((bytes * 100L) / totalLength).coerceIn(0L, 99L).toInt()
    } else null

    fun sample(bytes: Long) {
        val now = nanoTime()
        val elapsed = now - lastNanos
        if (elapsed < 250_000_000L) return
        val bytesPerSecond = ((bytes - lastBytes) * 1_000_000_000.0 / elapsed).toLong()
        lastNanos = now
        lastBytes = bytes
        emit(UpdateDownloadStatus.Transfer(percent(bytes), bytesPerSecond))
    }
}

/** 仅在本次独立临时文件推进了合法进度时保存为断点快照，避免遗留空文件或超限文件。 */
private fun preserveOrDiscardPartialProgress(workFile: File, snapshotFile: File?) {
    if (snapshotFile == null) {
        workFile.delete()
        return
    }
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
