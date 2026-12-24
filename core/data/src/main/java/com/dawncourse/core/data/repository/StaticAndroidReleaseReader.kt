package com.dawncourse.core.data.repository

import com.dawncourse.core.domain.model.SchoolCatalogRefreshIssue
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
import java.time.Clock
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
        if (cacheUnreadable) return StaticAndroidRead(null, SchoolCatalogRefreshIssue.CACHE_UNAVAILABLE)
        val refreshDelayMinutes = if (refreshIssue == null) 15L else 1L
        if (refresh || (automatic && lastRefresh?.elapsedNow()?.inWholeMinutes?.let { it >= refreshDelayMinutes } != false)) {
            refreshIssue = refreshRelease(prioritizeUpdateMirrors && refresh)
            lastRefresh = TimeSource.Monotonic.markNow()
        }
        val usable = head?.takeIf { release ->
            release.isCurrent(clock.instant()) && staticAttempt { verifyRelease(release) }.isSuccess
        }
        StaticAndroidRead(usable, refreshIssue.takeIf { refresh || automatic })
    }

    private suspend fun refreshRelease(prioritizeUpdateMirrors: Boolean): SchoolCatalogRefreshIssue? {
        val orderedRoots = if (prioritizeUpdateMirrors) roots.sortedBy(::updateMirrorPriority) else roots
        suspend fun fetchCandidate(root: HttpUrl): Result<Candidate> = staticAttempt {
            val envelope = fetch(staticAndroidRequestUrl(root, STATIC_MANIFEST_NAME), STATIC_MANIFEST_LIMIT)
            Candidate(root, envelope, codec.decode(envelope))
        }
        // 更新检查必须询问全部镜像，避免优先站点滞后时遗漏更高修订。
        val fetched = if (prioritizeUpdateMirrors) {
            orderedRoots.map { fetchCandidate(it) }
        } else {
            coroutineScope { orderedRoots.map { root -> async { fetchCandidate(root) } }.awaitAll() }
        }
        var issue = if (fetched.all { it.exceptionOrNull() is IOException }) {
            SchoolCatalogRefreshIssue.NETWORK
        } else SchoolCatalogRefreshIssue.INVALID_UPDATE
        val candidates = fetched.mapNotNull(Result<Candidate>::getOrNull)
            .groupBy { it.manifest.revision }.toSortedMap(reverseOrder())
        for ((revision, mirrors) in candidates) {
            val candidate = mirrors.first()
            val manifest = candidate.manifest
            val previous = head
            if (!manifest.isCurrent(clock.instant()) ||
                mirrors.any { !it.manifest.payload.contentEquals(manifest.payload) } ||
                (previous != null && revision < previous.manifest.revision)
            ) continue
            if (revision == previous?.manifest?.revision) {
                if (manifest.payload.contentEquals(previous.manifest.payload) &&
                    previous.isCurrent(clock.instant()) && staticAttempt { verifyRelease(previous) }.isSuccess
                ) return null
                continue
            }
            val attempt = staticAttempt {
                if (previous != null) requireForwardApkFloor(previous.manifest, manifest)
                val objectRoots = (mirrors.map { it.root } + orderedRoots).distinct()
                val objects = manifest.resources.map { descriptor -> fetchStaticObject(descriptor, objectRoots, fetch) }
                val decoded = decodeStaticResources(manifest, objects)
                require(decoded.isCurrent(clock.instant()))
                verifyRelease(decoded)
                if (previous != null) requireForwardResources(previous, decoded)
                currentCoroutineContext().ensureActive()
                try {
                    store.write(candidate.envelope, objects)
                } catch (_: IOException) {
                    return SchoolCatalogRefreshIssue.CACHE_UNAVAILABLE
                }
                head = decoded
            }
            if (attempt.isSuccess) return null
            if (attempt.exceptionOrNull() is IOException) issue = SchoolCatalogRefreshIssue.NETWORK
        }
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

internal data class StaticAndroidRead(val release: StaticAndroidRelease?, val issue: SchoolCatalogRefreshIssue?)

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
): ByteArray {
    var lastFailure: Exception? = null
    for (root in roots) {
        val attempt = staticAttempt {
            val url = staticAndroidRequestUrl(root, descriptor.path)
            fetch(url, descriptor.size).also(descriptor::verify)
        }
        attempt.getOrNull()?.let { return it }
        lastFailure = attempt.exceptionOrNull() as? Exception
    }
    throw lastFailure ?: IOException("静态对象不可用")
}
