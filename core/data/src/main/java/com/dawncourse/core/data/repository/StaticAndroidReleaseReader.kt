package com.dawncourse.core.data.repository

import com.dawncourse.core.domain.model.SchoolCatalogRefreshIssue
import com.dawncourse.core.domain.repository.StaticUpdateAttemptDiagnostic
import com.dawncourse.core.domain.repository.StaticUpdateFailureReason
import com.dawncourse.core.domain.repository.StaticUpdateFailureStage
import com.dawncourse.core.domain.repository.StaticUpdateMirrorId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Clock
import javax.net.ssl.SSLException
import kotlin.time.TimeSource

/** 单进程内串行刷新和提交，读取者可以复用已提交的有效快照。 */
internal class StaticAndroidReleaseReader(
    private val codec: StaticAndroidManifestCodec,
    private val roots: List<HttpUrl>,
    private val store: StaticAndroidReleaseStore,
    private val fetch: suspend (HttpUrl, Int) -> ByteArray,
    private val verifyRelease: (StaticAndroidRelease) -> Unit = {},
    private val clock: Clock = Clock.systemUTC(),
) {
    private val lock = Mutex()
    private var loaded = false
    private var cacheUnreadable = false
    private var head: StaticAndroidRelease? = null
    private var lastRefresh: TimeSource.Monotonic.ValueTimeMark? = null
    private var refreshIssue: SchoolCatalogRefreshIssue? = null
    private var lastDiagnostics: List<StaticUpdateAttemptDiagnostic> = emptyList()
    val enabled: Boolean get() = codec.enabled && roots.isNotEmpty()

    suspend fun read(
        refresh: Boolean = false,
        automatic: Boolean = false,
        prioritizeUpdateMirrors: Boolean = false,
    ): StaticAndroidRead = lock.withLock {
        if (!enabled) return StaticAndroidRead(null, null)
        if (!loaded) {
            head = try {
                store.read(codec)
            } catch (_: Exception) {
                // 缓存损坏时无法判断已经观察到的最高修订，本地继续使用 APK 资产。
                cacheUnreadable = true
                null
            }
            loaded = true
        }
        if (cacheUnreadable) {
            return StaticAndroidRead(
                release = null,
                issue = SchoolCatalogRefreshIssue.CACHE_UNAVAILABLE,
                diagnostics = listOf(
                    StaticUpdateAttemptDiagnostic(
                        mirror = StaticUpdateMirrorId.OTHER,
                        stage = StaticUpdateFailureStage.CACHE_UNAVAILABLE,
                        reason = StaticUpdateFailureReason.CACHE_UNAVAILABLE,
                    ),
                ),
            )
        }
        val refreshDelayMinutes = if (refreshIssue == null) 15L else 1L
        if (refresh || (automatic && lastRefresh?.elapsedNow()?.inWholeMinutes?.let { it >= refreshDelayMinutes } != false)) {
            refreshIssue = refreshRelease(prioritizeUpdateMirrors && refresh)
            lastRefresh = TimeSource.Monotonic.markNow()
        }
        val usable = head?.takeIf { release ->
            release.isCurrent(clock.instant()) && staticAttempt { verifyRelease(release) }.isSuccess
        }
        val activeIssue = refreshIssue.takeIf { refresh || automatic }
        val activeDiagnostics = if (usable == null || activeIssue != null) lastDiagnostics else emptyList()
        StaticAndroidRead(usable, activeIssue, activeDiagnostics)
    }

    private suspend fun refreshRelease(prioritizeUpdateMirrors: Boolean): SchoolCatalogRefreshIssue? {
        val orderedRoots = if (prioritizeUpdateMirrors) roots.sortedBy(::updateMirrorPriority) else roots
        val diagnostics = mutableListOf<StaticUpdateAttemptDiagnostic>()
        suspend fun fetchCandidate(root: HttpUrl): Pair<HttpUrl, Result<Candidate>> = root to staticAttempt {
            val envelope = fetch(staticAndroidRequestUrl(root, STATIC_MANIFEST_NAME), STATIC_MANIFEST_LIMIT)
            Candidate(root, envelope, codec.decode(envelope))
        }
        // 更新检查必须询问全部镜像，避免优先站点滞后时遗漏更高修订。
        val fetched = if (prioritizeUpdateMirrors) {
            orderedRoots.map { fetchCandidate(it) }
        } else {
            coroutineScope { orderedRoots.map { root -> async { fetchCandidate(root) } }.awaitAll() }
        }
        for ((root, result) in fetched) {
            val error = result.exceptionOrNull() ?: continue
            val stage = if (error is IOException) {
                StaticUpdateFailureStage.MANIFEST_FETCH
            } else {
                StaticUpdateFailureStage.MANIFEST_VERIFY
            }
            diagnostics += classifyFetchFailure(mirrorIdFor(root), stage, error)
        }
        var issue = if (fetched.all { it.second.exceptionOrNull() is IOException }) {
            SchoolCatalogRefreshIssue.NETWORK
        } else SchoolCatalogRefreshIssue.INVALID_UPDATE
        val candidates = fetched.mapNotNull { it.second.getOrNull() }
            .groupBy { it.manifest.revision }.toSortedMap(reverseOrder())
        for ((revision, mirrors) in candidates) {
            val candidate = mirrors.first()
            val manifest = candidate.manifest
            val previous = head
            val primaryMirror = mirrorIdFor(candidate.root)
            if (!manifest.isCurrent(clock.instant())) {
                diagnostics += StaticUpdateAttemptDiagnostic(
                    mirror = primaryMirror,
                    stage = StaticUpdateFailureStage.MANIFEST_EXPIRED,
                    reason = StaticUpdateFailureReason.EXPIRED,
                )
                continue
            }
            if (mirrors.any { !it.manifest.payload.contentEquals(manifest.payload) } ||
                (previous != null && revision < previous.manifest.revision)
            ) {
                diagnostics += StaticUpdateAttemptDiagnostic(
                    mirror = primaryMirror,
                    stage = StaticUpdateFailureStage.MANIFEST_VERIFY,
                    reason = StaticUpdateFailureReason.ROLLBACK_OR_INCONSISTENT,
                )
                continue
            }
            if (revision == previous?.manifest?.revision) {
                if (manifest.payload.contentEquals(previous.manifest.payload) &&
                    previous.isCurrent(clock.instant()) && staticAttempt { verifyRelease(previous) }.isSuccess
                ) {
                    lastDiagnostics = emptyList()
                    return null
                }
                diagnostics += StaticUpdateAttemptDiagnostic(
                    mirror = primaryMirror,
                    stage = StaticUpdateFailureStage.MANIFEST_VERIFY,
                    reason = StaticUpdateFailureReason.ROLLBACK_OR_INCONSISTENT,
                )
                continue
            }
            var stage = StaticUpdateFailureStage.RELEASE_VERIFY
            var failedMirror = primaryMirror
            val attempt = staticAttempt {
                if (previous != null) requireForwardApkFloor(previous.manifest, manifest)
                val objectRoots = (mirrors.map { it.root } + orderedRoots).distinct()
                stage = StaticUpdateFailureStage.OBJECT_FETCH
                val objects = manifest.resources.map { descriptor ->
                    fetchStaticObject(descriptor, objectRoots, fetch) { root ->
                        failedMirror = mirrorIdFor(root)
                    }
                }
                stage = StaticUpdateFailureStage.RELEASE_VERIFY
                failedMirror = primaryMirror
                val decoded = decodeStaticResources(manifest, objects)
                require(decoded.isCurrent(clock.instant()))
                verifyRelease(decoded)
                if (previous != null) requireForwardResources(previous, decoded)
                currentCoroutineContext().ensureActive()
                try {
                    store.write(candidate.envelope, objects)
                } catch (_: IOException) {
                    lastDiagnostics = diagnostics + StaticUpdateAttemptDiagnostic(
                        mirror = StaticUpdateMirrorId.OTHER,
                        stage = StaticUpdateFailureStage.CACHE_UNAVAILABLE,
                        reason = StaticUpdateFailureReason.CACHE_UNAVAILABLE,
                    )
                    return SchoolCatalogRefreshIssue.CACHE_UNAVAILABLE
                }
                head = decoded
            }
            if (attempt.isSuccess) {
                lastDiagnostics = emptyList()
                return null
            }
            attempt.exceptionOrNull()?.let { error ->
                diagnostics += classifyFetchFailure(failedMirror, stage, error)
                if (error is IOException) issue = SchoolCatalogRefreshIssue.NETWORK
            }
        }
        lastDiagnostics = diagnostics
        return issue
    }

    private data class Candidate(val root: HttpUrl, val envelope: ByteArray, val manifest: StaticAndroidManifest)
}

/** 仅对已配置的公开主机排序，同组和其他站点保留配置顺序。 */
private fun updateMirrorPriority(root: HttpUrl): Int = when (root.host) {
    "cnb.cool" -> 0
    "gitcode.com", "raw.gitcode.com", "api.gitcode.com",
    "atomgit.com", "raw.atomgit.com", "api.atomgit.com" -> 1
    "raw.githubusercontent.com", "github.com", "api.github.com" -> 2
    else -> 3
}

/** 将镜像主机映射为受控平台标识，不向诊断文本泄露原始 URL。 */
private fun mirrorIdFor(root: HttpUrl): StaticUpdateMirrorId = when (root.host) {
    "cnb.cool" -> StaticUpdateMirrorId.CNB
    "gitcode.com", "raw.gitcode.com", "api.gitcode.com",
    "atomgit.com", "raw.atomgit.com", "api.atomgit.com" -> StaticUpdateMirrorId.GITCODE
    "raw.githubusercontent.com", "github.com", "api.github.com" -> StaticUpdateMirrorId.GITHUB
    else -> StaticUpdateMirrorId.OTHER
}

/** 将底层异常收敛为受控枚举与 HTTP 状态码。 */
private fun classifyFetchFailure(
    mirror: StaticUpdateMirrorId,
    stage: StaticUpdateFailureStage,
    error: Throwable,
): StaticUpdateAttemptDiagnostic = when (error) {
    is StaticHttpStatusException -> StaticUpdateAttemptDiagnostic(
        mirror = mirror,
        stage = stage,
        reason = StaticUpdateFailureReason.HTTP_ERROR,
        httpStatus = error.statusCode.takeIf { it in 100..599 },
    )
    is StaticResponseEmptyException -> StaticUpdateAttemptDiagnostic(
        mirror = mirror,
        stage = stage,
        reason = StaticUpdateFailureReason.RESPONSE_EMPTY,
    )
    is StaticResponseTooLargeException -> StaticUpdateAttemptDiagnostic(
        mirror = mirror,
        stage = stage,
        reason = StaticUpdateFailureReason.RESPONSE_TOO_LARGE,
    )
    is SocketTimeoutException -> StaticUpdateAttemptDiagnostic(
        mirror = mirror,
        stage = stage,
        reason = StaticUpdateFailureReason.TIMEOUT,
    )
    is UnknownHostException -> StaticUpdateAttemptDiagnostic(
        mirror = mirror,
        stage = stage,
        reason = StaticUpdateFailureReason.DNS_ERROR,
    )
    is SSLException -> StaticUpdateAttemptDiagnostic(
        mirror = mirror,
        stage = stage,
        reason = StaticUpdateFailureReason.TLS_ERROR,
    )
    is IOException -> StaticUpdateAttemptDiagnostic(
        mirror = mirror,
        stage = stage,
        reason = StaticUpdateFailureReason.NETWORK_IO,
    )
    else -> StaticUpdateAttemptDiagnostic(
        mirror = mirror,
        stage = stage,
        reason = StaticUpdateFailureReason.SIGNATURE_OR_FORMAT,
    )
}

internal data class StaticAndroidRead(
    val release: StaticAndroidRelease?,
    val issue: SchoolCatalogRefreshIssue?,
    val diagnostics: List<StaticUpdateAttemptDiagnostic> = emptyList(),
)

/** 读取旧原信封即可恢复下限，过期只影响使用权限。 */
private fun requireForwardApkFloor(previous: StaticAndroidManifest, next: StaticAndroidManifest) {
    // 客户端可能错过此前的 APK 发布，随后从签名撤下清单确认更高的版本下限。
    val floor = previous.apkFloor ?: return
    val candidate = requireNotNull(next.apkFloor)
    require(candidate.versionCode > floor.versionCode || candidate == floor)
}

private fun requireForwardResources(previous: StaticAndroidRelease, next: StaticAndroidRelease) {
    val previousVersions = listOf(previous.directory.revision, previous.fingerprints.revision.toLong())
    val nextVersions = listOf(next.directory.revision, next.fingerprints.revision.toLong())
    for (index in previousVersions.indices) {
        require(nextVersions[index] > previousVersions[index] ||
            (nextVersions[index] == previousVersions[index] &&
                next.manifest.resources[index] == previous.manifest.resources[index]))
    }
}

/** 失败的镜像可以跳过，协程取消总会传递到调用者。 */
internal inline fun <T> staticAttempt(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: Exception) {
    Result.failure(failure)
}

/** 只按签名给出的内容地址请求对象，损坏的镜像可由其他镜像补齐。 */
internal suspend fun fetchStaticObject(
    descriptor: StaticAndroidObject,
    roots: List<HttpUrl>,
    fetch: suspend (HttpUrl, Int) -> ByteArray,
    onAttemptFailure: (HttpUrl) -> Unit = {},
): ByteArray {
    var lastFailure: Exception? = null
    for (root in roots) {
        val attempt = staticAttempt {
            val url = staticAndroidRequestUrl(root, descriptor.path)
            fetch(url, descriptor.size).also(descriptor::verify)
        }
        attempt.getOrNull()?.let { return it }
        onAttemptFailure(root)
        lastFailure = attempt.exceptionOrNull() as? Exception
    }
    throw lastFailure ?: IOException("静态对象不可用")
}
