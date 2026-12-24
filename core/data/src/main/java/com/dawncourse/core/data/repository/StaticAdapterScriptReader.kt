package com.dawncourse.core.data.repository

import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.SchoolCatalogParserRef
import com.dawncourse.core.domain.model.SchoolCatalogRefreshIssue
import com.dawncourse.core.domain.model.SchoolCatalogSnapshot
import com.dawncourse.core.domain.model.SchoolCatalogStaticParser
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import java.io.File
import java.io.IOException
import java.time.Clock
import java.time.Instant

/**
 * 串行提交签名高水位与目录。观察到更高有效清单后，旧目录即使仍未到期也不再授权脚本。
 * 已验证目录可离线恢复，包缓存仅凭当前目录对象摘要复验，没有独立授权效力。
 */
internal class StaticAdapterScriptReader(
    private val codec: StaticAdapterManifestCodec,
    private val proofStore: StaticAndroidReleaseStore,
    private val directoryStore: StaticAndroidReleaseStore,
    private val refreshGuard: StaticAdapterRefreshGuard,
    private val parserCache: File,
    private val fetch: suspend (HttpUrl, Int) -> ByteArray,
    private val clock: Clock = Clock.systemUTC(),
    private val writeProof: (ByteArray) -> Unit = { proofStore.write(it, emptyList()) },
    private val roots: List<HttpUrl> = listOf(staticAdaptersRoot),
) {
    private val lock = Mutex()
    private var loaded = false
    private var proofUnreadable = false
    private var observed: StaticAdapterManifest? = null
    private var pendingProof: SignedEnvelope? = null
    private var snapshot: StaticAdapterRelease? = null
    private var blockedThrough: Long? = null
    private var guardUnavailable = false

    suspend fun read(refresh: Boolean = false): StaticAdapterRead = lock.withLock {
        if (!codec.enabled) return StaticAdapterRead(null, null)
        if (!loaded) restore()
        if (proofUnreadable) return StaticAdapterRead(null, SchoolCatalogRefreshIssue.CACHE_UNAVAILABLE)
        val issue = if (refresh) refresh() else null
        StaticAdapterRead(currentRelease(), issue ?: SchoolCatalogRefreshIssue.CACHE_UNAVAILABLE.takeIf { guardUnavailable })
    }

    suspend fun readParser(
        adapter: SchoolCatalogAdapter,
        bundled: SchoolCatalogSnapshot,
        reference: SchoolCatalogParserRef,
    ): SchoolCatalogStaticParser? {
        val kind = reference.captureKind
        val entry = read().release?.authorizedEntry(adapter, bundled, kind)?.takeIf { it.reference == reference } ?: return null
        val file = parserCache.resolve("${entry.adapter.id}.js")
        val cached = staticAttempt {
            file.inputStream().use { entry.decodeParser(it.readCatalogBytes(entry.descriptor.integrity.size)) }
        }.getOrNull()
        if (cached != null) return cached.takeIf { read().release?.authorizedEntry(adapter, bundled, kind) == entry }
        val bytes = staticAttempt { fetchObject(entry.descriptor) }.getOrNull() ?: return null
        val parser = staticAttempt { entry.decodeParser(bytes) }.getOrNull() ?: return null
        return lock.withLock {
            if (currentRelease()?.authorizedEntry(adapter, bundled, kind) != entry) return@withLock null
            staticAttempt {
                parserCache.mkdirs()
                writeStaticCacheFile(file) { it.write(bytes) }
            }
            parser
        }
    }

    private fun currentRelease(): StaticAdapterRelease? = snapshot?.takeIf { release ->
        !guardUnavailable && pendingProof == null && release.manifest.window.revision > (blockedThrough ?: 0L) &&
            observed?.identifies(release.manifest) == true && release.manifest.window.isCurrent(clock.instant())
    }

    private fun restore() {
        val proof = staticAttempt { proofStore.read(codec::decodeStored, { emptyList() }) { manifest, _ -> manifest } }
        val saved = staticAttempt {
            directoryStore.read(codec::decodeStored, { listOf(it.directory.integrity) }) { manifest, objects ->
                val bytes = objects.single()
                val release = if (manifest.isLegacy) {
                    manifest.directory.integrity.verify(bytes)
                    null
                } else {
                    decodeStaticAdapterRelease(manifest, bytes)
                }
                manifest to release
            }
        }
        observed = proof.getOrNull()
        val restored = saved.getOrNull()
        // 若已存在目录却没有高水位，无法判断是否在更高修订提交后丢失了凭据。
        proofUnreadable = proof.isFailure || (observed == null && (restored != null || saved.isFailure)) ||
            (restored != null && restored.first.window.revision > (observed?.window?.revision ?: 0))
        snapshot = restored?.second?.takeIf { observed?.identifies(it.manifest) == true }
        val interrupted = staticAttempt(refreshGuard::read)
        proofUnreadable = proofUnreadable || interrupted.isFailure
        interrupted.getOrNull()?.let { attempt ->
            blockedThrough = attempt.blockedThrough
            val candidates = attempt.envelopes.mapNotNull { envelope ->
                staticAttempt { decodeIssued(envelope, attempt.receivedAt, attempt.legacy) }.getOrNull()
            }
            val peers = highestPeers(candidates)
            val highest = peers.firstOrNull()
            if (highest != null && highest.revision >= (observed?.window?.revision ?: 0L)) {
                if (hasConflict(highest, peers)) {
                    blockedThrough = maxOf(attempt.blockedThrough, highest.revision)
                } else if (highest.revision > attempt.blockedThrough) {
                    observe(highest)
                }
            }
        }
        loaded = true
    }

    private suspend fun refresh(): SchoolCatalogRefreshIssue? {
        if (!commitPendingProof()) return SchoolCatalogRefreshIssue.CACHE_UNAVAILABLE
        val inheritedBlock = blockedThrough
        val guardFloor = maxOf(inheritedBlock ?: 0L, observed?.window?.revision ?: 0L)
        val start = StaticAdapterRefreshGuard.Attempt(guardFloor, clock.instant())
        // 无法持久化刷新中标记时，不发起任何清单请求。
        if (!writeGuard(start)) return SchoolCatalogRefreshIssue.CACHE_UNAVAILABLE
        blockedThrough = guardFloor
        val responses = coroutineScope {
            roots.map { root ->
                async {
                    root to staticAttempt {
                        val url = staticAdapterRequestUrl(root, STATIC_ADAPTERS_MANIFEST)
                        fetch(url, STATIC_MANIFEST_LIMIT).also { require(it.size in 1..STATIC_MANIFEST_LIMIT) }
                    }
                }
            }.awaitAll()
        }
        val successful = responses.mapNotNull { (root, result) -> result.getOrNull()?.let { root to it } }
        val received = start.copy(receivedAt = clock.instant(), envelopes = successful.map { it.second })
        // 验签前保留原信封。即使提交 proof 或记录分歧时磁盘失效，冷启也能重建已观察的证据。
        if (received.envelopes.isNotEmpty() && !writeGuard(received)) return SchoolCatalogRefreshIssue.CACHE_UNAVAILABLE
        val decodedPairs = successful.map { (root, bytes) ->
            root to staticAttempt { decodeIssued(bytes, received.receivedAt) }
        }
        val validPairs = decodedPairs.mapNotNull { (root, result) -> result.getOrNull()?.let { root to it } }
        val highestRevision = validPairs.maxOfOrNull { it.second.revision }
        val winningPairs = if (highestRevision != null) validPairs.filter { it.second.revision == highestRevision } else emptyList()
        val peers = winningPairs.map { it.second }
        val next = peers.firstOrNull()
        if (next == null || next.revision < (observed?.window?.revision ?: 0L)) {
            val hasHigherProof = (observed?.window?.revision ?: 0L) > (inheritedBlock ?: 0L)
            if ((inheritedBlock == null || hasHigherProof) && !clearGuard()) return SchoolCatalogRefreshIssue.CACHE_UNAVAILABLE
            val allErrors = responses.mapNotNull { it.second.exceptionOrNull() } +
                decodedPairs.mapNotNull { it.second.exceptionOrNull() }
            return when {
                allErrors.any { it is InvalidCatalogSignature } -> SchoolCatalogRefreshIssue.INVALID_SIGNATURE
                allErrors.isNotEmpty() && allErrors.all { it is IOException } -> SchoolCatalogRefreshIssue.NETWORK
                else -> SchoolCatalogRefreshIssue.INVALID_UPDATE
            }
        }
        if (hasConflict(next, peers)) {
            // 保留冲突原信封。下一次请求前会把该修订写入刷新标记的拒绝下限。
            blockedThrough = maxOf(guardFloor, next.revision)
            return SchoolCatalogRefreshIssue.INVALID_UPDATE
        }
        if (inheritedBlock != null && next.revision <= inheritedBlock) return SchoolCatalogRefreshIssue.INVALID_UPDATE

        observe(next)
        // 脚本凭据写入包含父目录同步。成功之前保留已落盘的刷新标记和原信封。
        if (!commitPendingProof() || !clearGuard()) return SchoolCatalogRefreshIssue.CACHE_UNAVAILABLE
        val manifest = next.manifest
        if (!manifest.window.isCurrent(clock.instant())) return SchoolCatalogRefreshIssue.INVALID_UPDATE
        if (snapshot != null) return null

        val orderedObjectRoots = (winningPairs.map { it.first } + roots).distinct()
        val loaded = staticAttempt {
            val bytes = fetchObject(manifest.directory, orderedObjectRoots)
            bytes to decodeStaticAdapterRelease(manifest, bytes)
        }
        val (bytes, release) = loaded.getOrNull() ?: return if (loaded.exceptionOrNull() is IOException) {
            SchoolCatalogRefreshIssue.NETWORK
        } else SchoolCatalogRefreshIssue.INVALID_UPDATE
        if (!manifest.window.isCurrent(clock.instant())) return SchoolCatalogRefreshIssue.INVALID_UPDATE
        if (staticAttempt { directoryStore.write(next.envelope, listOf(bytes)) }.isFailure) {
            return SchoolCatalogRefreshIssue.CACHE_UNAVAILABLE
        }
        snapshot = release
        return null
    }

    /** Raw 分支可能在两次请求之间变化，按镜像顺序回退并立即核验字节摘要。 */
    private suspend fun fetchObject(
        descriptor: StaticAdapterObject,
        preferredRoots: List<HttpUrl> = roots,
    ): ByteArray {
        var lastFailure: Exception? = null
        for (root in preferredRoots) {
            val attempt = staticAttempt {
                val url = staticAdapterRequestUrl(root, descriptor.path)
                fetch(url, descriptor.integrity.size).also(descriptor.integrity::verify)
            }
            attempt.getOrNull()?.let { return it }
            lastFailure = attempt.exceptionOrNull() as? Exception
        }
        throw lastFailure ?: IOException("静态脚本对象不可用")
    }

    private fun decodeIssued(envelope: ByteArray, receivedAt: Instant, legacy: Boolean = false): SignedEnvelope {
        val manifest = if (legacy) {
            codec.decodeStored(envelope).also { require(it.isLegacy) }
        } else {
            codec.decode(envelope)
        }
        require(isStaticIssued(manifest.window.issuedAt, receivedAt))
        return SignedEnvelope(envelope, manifest)
    }

    private fun highestPeers(candidates: List<SignedEnvelope>): List<SignedEnvelope> {
        val highest = candidates.maxOfOrNull { it.revision } ?: return emptyList()
        return candidates.filter { it.revision == highest }
    }

    private fun hasConflict(next: SignedEnvelope, peers: List<SignedEnvelope> = emptyList()): Boolean =
        peers.any { !next.manifest.identifies(it.manifest) } || observed?.let { previous ->
            previous.window.revision == next.revision && !next.manifest.identifies(previous)
        } == true

    private fun observe(next: SignedEnvelope) {
        if (next.revision <= (observed?.window?.revision ?: 0L)) return
        observed = next.manifest
        pendingProof = next
        snapshot = null
    }

    private fun commitPendingProof(): Boolean {
        val pending = pendingProof ?: return true
        if (staticAttempt { writeProof(pending.envelope) }.isFailure) return false
        pendingProof = null
        return true
    }

    private fun writeGuard(attempt: StaticAdapterRefreshGuard.Attempt?): Boolean {
        guardUnavailable = staticAttempt { refreshGuard.write(attempt) }.isFailure
        return !guardUnavailable
    }

    private fun clearGuard(): Boolean {
        if (!writeGuard(null)) return false
        blockedThrough = null
        return true
    }

    private data class SignedEnvelope(val envelope: ByteArray, val manifest: StaticAdapterManifest) {
        val revision: Long get() = manifest.window.revision
    }
}

internal data class StaticAdapterRead(val release: StaticAdapterRelease?, val issue: SchoolCatalogRefreshIssue?)
