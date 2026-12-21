package com.dawncourse.core.data.repository

import android.content.Context
import android.system.Os
import android.system.OsConstants
import com.dawncourse.core.data.BuildConfig
import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.SchoolCatalogCaptureKind
import com.dawncourse.core.domain.model.SchoolCatalogParserRef
import com.dawncourse.core.domain.model.SchoolCatalogRecipeKind
import com.dawncourse.core.domain.model.SchoolCatalogRefreshIssue
import com.dawncourse.core.domain.model.SchoolCatalogSnapshot
import com.dawncourse.core.domain.model.SchoolCatalogStaticParser
import com.dawncourse.core.domain.repository.SchoolCatalogRepository
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.HttpUrl
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Clock
import java.time.Duration
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

private const val LEGACY_FEED = "directory.json"
private const val UPSTREAM_FEED = "upstream-v1.json"
private val MAX_RECIPE_VALIDITY = Duration.ofDays(7)

/** 目录优先使用 APK 入口，独立签名的脚本目录可额外授权经核验的新入口。 */
@Singleton
class SchoolCatalogRepositoryImpl @Inject constructor(
    private val releases: StaticAndroidReleaseRepository,
    @param:ApplicationContext private val context: Context,
) : SchoolCatalogRepository {
    private val scriptReader by lazy {
        val scriptKey = BuildConfig.STATIC_ADAPTERS_PUBLIC_KEY.trim()
            .takeUnless { it == BuildConfig.STATIC_ANDROID_MANIFEST_PUBLIC_KEY.trim() }.orEmpty()
        val roots = staticMirrorRoots(BuildConfig.STATIC_ANDROID_MIRROR_ROOTS)
        StaticAdapterScriptReader(
            codec = StaticAdapterManifestCodec(scriptKey),
            roots = roots,
            proofStore = StaticAndroidReleaseStore(context.noBackupFilesDir.resolve("static-adapters-v1.proof"), ::syncAdapterDirectory),
            directoryStore = StaticAndroidReleaseStore(context.noBackupFilesDir.resolve("static-adapters-v1.bundle"), ::syncAdapterDirectory),
            refreshGuard = StaticAdapterRefreshGuard(
                context.noBackupFilesDir.resolve("static-adapters-v1.refresh"), roots.size, ::syncAdapterDirectory,
            ),
            parserCache = context.cacheDir.resolve("static-adapter-parsers-v1"),
            fetch = StaticAndroidTransport()::get,
        )
    }

    override suspend fun getCatalog(refresh: Boolean): Result<SchoolCatalogSnapshot> = withContext(Dispatchers.IO) {
        try {
            coroutineScope {
                val scripts = async {
                    staticAttempt { scriptReader.read(refresh) }
                        .getOrElse { StaticAdapterRead(null, SchoolCatalogRefreshIssue.CACHE_UNAVAILABLE) }
                }
                val state = releases.read(refresh)
                val bundled = releases.bundledDirectory
                val base = projectStaticDirectory(bundled, state.release?.directory, releases.previewDirectory)
                val adapters = scripts.await()
                val visible = projectStaticAdapterDirectory(base, bundled, adapters.release)
                Result.success(visible.copy(refreshIssue = adapters.issue ?: state.issue))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Result.failure(IllegalStateException("学校目录不可用"))
        }
    }

    override suspend fun readStaticParser(
        adapter: SchoolCatalogAdapter,
        reference: SchoolCatalogParserRef,
    ): SchoolCatalogStaticParser? = withContext(Dispatchers.IO) {
        staticAttempt { scriptReader.readParser(adapter, releases.bundledDirectory, reference) }.getOrNull()
    }

    override suspend fun staticParserReference(
        adapter: SchoolCatalogAdapter,
        kind: SchoolCatalogCaptureKind,
    ): SchoolCatalogParserRef? = withContext(Dispatchers.IO) {
        staticAttempt {
            scriptReader.read().release?.authorizedEntry(adapter, releases.bundledDirectory, kind)?.reference
        }.getOrNull()
    }
}

/** 脚本授权变更需要持久化原子替换后的目录项，打开的描述符仅用于目录同步。 */
private fun syncAdapterDirectory(directory: File) {
    val flags = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
        OsConstants.O_RDONLY or OsConstants.O_CLOEXEC
    } else {
        OsConstants.O_RDONLY
    }
    val descriptor = Os.open(directory.absolutePath, flags, 0)
    try {
        if (!OsConstants.S_ISDIR(Os.fstat(descriptor).st_mode)) throw IOException("脚本授权缓存的父路径不是目录")
        Os.fsync(descriptor)
    } finally {
        Os.close(descriptor)
    }
}

/** 两条签名链单独落盘。V3 可信后，离线及更新失败继续使用其最近一次可信版本。 */
internal class SchoolCatalogFeeds(
    codec: SchoolCatalogCodec,
    root: HttpUrl,
    client: OkHttpClient,
    private val bundled: SchoolCatalogSnapshot,
    legacyStore: CatalogEnvelopeStore,
    upstreamStore: CatalogEnvelopeStore,
    upstreamRevisionStore: CatalogEnvelopeStore,
    private val clock: Clock = Clock.systemUTC(),
    loadPreview: () -> SchoolCatalogSnapshot? = { null },
) : SchoolCatalogRepository {
    private val legacy = CatalogFeed(2, codec, root, LEGACY_FEED, client, legacyStore, bundled, clock)
    private val upstream = CatalogFeed(
        3, codec, root, UPSTREAM_FEED, client, upstreamStore,
        bundled.copy(version = 3, revision = 0, schools = emptyList(), adapters = emptyList()),
        clock, upstreamRevisionStore,
    )
    private val refreshLock = Mutex()
    private val preview by lazy(loadPreview)

    override suspend fun getCatalog(refresh: Boolean): Result<SchoolCatalogSnapshot> {
        val state = if (refresh) refreshLock.withLock { refreshFeeds() } else {
            upstream.loadCurrent().takeIf(CatalogCache::hasStoredChain) ?: legacy.loadCurrent()
        }
        val snapshot = state.snapshot
        val stale = !snapshot.hasUsableExpiry(clock.instant())
        val visible = when {
            snapshot.version != 3 -> catalogWithUpstreamPreview(catalogWithBundledFiles(snapshot, bundled), preview)
            state.minimumFullRevision != null -> upstreamRecoveryView(snapshot, bundled, preview)
            stale -> snapshot.withInactiveWeb()
            state.cugFixtureOrigin == null -> snapshot.withInactiveCugFixtures()
            else -> snapshot
        }
        return Result.success(visible.copy(isStale = stale))
    }

    /** 静态包与确认过该夹具目录的实际回环 TLS 来源必须一致。 */
    internal fun authorizesCugFixture(adapter: SchoolCatalogAdapter, backend: HttpUrl): Boolean {
        val state = upstream.loadCurrent()
        return state.cugFixtureOrigin == backend.catalogOrigin() && state.minimumFullRevision == null &&
            state.snapshot.hasUsableExpiry(clock.instant()) && adapter.captureRecipe?.kind == SchoolCatalogRecipeKind.CUG_UNDERGRAD &&
            state.snapshot.adapters.firstOrNull { it.id == adapter.id } == adapter
    }

    private suspend fun refreshFeeds(): CatalogCache {
        val candidate = upstream.refreshCatalog(upstream.loadCurrent())
        if (candidate.hasStoredChain()) return candidate
        val fallback = legacy.refreshCatalog(legacy.loadCurrent())
        return when (val issue = candidate.snapshot.refreshIssue) {
            SchoolCatalogRefreshIssue.INVALID_SIGNATURE, SchoolCatalogRefreshIssue.INVALID_UPDATE,
            SchoolCatalogRefreshIssue.CACHE_UNAVAILABLE -> fallback.withIssue(issue)
            else -> fallback
        }
    }
}

/** 已有签名链或缓存损坏后的恢复状态都归该 feed，避免重新启用旧 feed 的 Web 条目。 */
private fun CatalogCache.hasStoredChain() = envelopes.isNotEmpty() || minimumFullRevision != null

/** V3 的有效期上界与是否已到期是两个校验，只有后者影响展示出的采集权限。 */
private fun SchoolCatalogSnapshot.hasValidExpiryWindow(now: Instant): Boolean =
    version != 3 || expiresAt?.isAfter(now.plus(MAX_RECIPE_VALIDITY)) != true

private fun SchoolCatalogSnapshot.hasUsableExpiry(now: Instant): Boolean {
    return hasValidExpiryWindow(now) && expiresAt?.isAfter(now) != false
}

/** 一条 feed 的网络、版本与缓存转换。 */
private class CatalogFeed(
    private val version: Int,
    private val codec: SchoolCatalogCodec,
    root: HttpUrl,
    filename: String,
    client: OkHttpClient,
    private val store: CatalogEnvelopeStore,
    private val seed: SchoolCatalogSnapshot,
    private val clock: Clock,
    private val revisionStore: CatalogEnvelopeStore? = null,
) {
    private val directoryUrl = root.newBuilder().addPathSegment(filename).build().also { require(it.isHttps) }
    private val cugFixtureOrigin = directoryUrl.takeIf { version == 3 && it.isCatalogLoopbackHttps() }?.catalogOrigin()
    private val client = if (cugFixtureOrigin == null) client else client.forCatalogLoopback()
    private val stateLock = Any()
    private var current: CatalogCache? = null

    fun loadCurrent(): CatalogCache = synchronized(stateLock) {
        current ?: readCache().also { current = it }
    }

    private fun readCache(): CatalogCache {
        val protectedStore = revisionStore
        if (protectedStore != null) return readProtectedCache(protectedStore)
        return try {
            store.read()?.let { restoreCatalogCache(seed, it, codec, version) } ?: CatalogCache(seed)
        } catch (_: Exception) {
            recoverCatalogCache(seed)
        }
    }

    private fun readProtectedCache(protectedStore: CatalogEnvelopeStore): CatalogCache {
        val chainFiles = store.recoveryFiles()
        val proofFiles = protectedStore.recoveryFiles()
        if (chainFiles.candidates.isEmpty() && proofFiles.candidates.isEmpty()) return CatalogCache(seed)

        val now = clock.instant()
        val chains = chainFiles.candidates.mapNotNull { bytes ->
            bytes?.let { restoreCatalogCache(seed, it, codec, version) { snapshot -> require(snapshot.hasValidExpiryWindow(now)) } }
        }
        val proofs = proofFiles.candidates.mapNotNull { bytes ->
            bytes?.let { runCatching { codec.decodeSigned(it, version).snapshot }.getOrNull() }
                ?.takeIf { it.hasValidExpiryWindow(now) }?.let { snapshot -> CatalogRevisionProof(requireNotNull(bytes), snapshot.revision) }
        }
        val verified = chains.maxByOrNull { it.snapshot.revision }?.snapshot ?: seed
        val floor = maxOf(verified.revision, proofs.maxOfOrNull { it.revision } ?: 0)
        val bestProof = proofs.firstOrNull { it.revision == floor }?.envelope
        val bestChains = chains.filter { it.snapshot.revision == floor }
        val evidence = proofs.filter { it.revision == floor }.map { it.envelope } +
            bestChains.mapNotNull { it.envelopes.lastOrNull() ?: it.recoveryEnvelope }
        val conflicting = bestProof != null && evidence.any { !it.contentEquals(bestProof) }
        val damaged = chains.size != chainFiles.candidates.size || proofs.size != proofFiles.candidates.size ||
            chains.any { it.minimumFullRevision != null }
        if (!damaged && !conflicting && bestProof != null) {
            bestChains.firstOrNull { it.envelopes.lastOrNull()?.contentEquals(bestProof) == true }?.let { return it }
        }

        // 半写入可能属于更高修订。旧修订的原信封在这种状态下也不能恢复采集。
        val ambiguousWrite = damaged && (chainFiles.hasAlternates || proofFiles.hasAlternates)
        return recoverCatalogCache(seed, verified, floor.takeIf { it > 0 } ?: UNKNOWN_CATALOG_RECOVERY_FLOOR).copy(
            recoveryEnvelope = bestProof.takeUnless { ambiguousWrite || conflicting },
        )
    }

    fun refreshCatalog(previous: CatalogCache): CatalogCache {
        val updated = try {
            val allowDelta = previous.minimumFullRevision == null &&
                previous.envelopes.size in 1 until MAX_CATALOG_CHAIN_LENGTH
            val requestBase = previous.snapshot.revision.takeIf { allowDelta }
            val first = fetchUpdate(requestBase)
            val selected = if (first.second.baseRevision != null && first.second.baseRevision != requestBase &&
                requestBase != null
            ) fetchUpdate(null) else first
            val accepted = accept(previous, selected.first, selected.second)
            if (accepted.minimumFullRevision == null && accepted.envelopes.lastOrNull()?.contentEquals(selected.first) == true) {
                accepted.copy(cugFixtureOrigin = cugFixtureOrigin)
            } else {
                accepted
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: InvalidCatalogSignature) {
            previous.withIssue(SchoolCatalogRefreshIssue.INVALID_SIGNATURE)
        } catch (_: IOException) {
            previous.withIssue(SchoolCatalogRefreshIssue.NETWORK)
        } catch (_: Exception) {
            previous.withIssue(SchoolCatalogRefreshIssue.INVALID_UPDATE)
        }
        // 落盘完成后同步发布内存状态，不在这里挂起，避免取消导致进程继续持有旧授权。
        return synchronized(stateLock) {
            current = updated
            updated
        }
    }

    private fun fetchUpdate(revision: Long?): Pair<ByteArray, SchoolCatalogUpdate> {
        val url = if (revision == null) directoryUrl else directoryUrl.newBuilder()
            .addQueryParameter("baseRevision", revision.toString()).build()
        val request = Request.Builder().url(url).header("Accept", "application/json").build()
        val bytes = client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("目录请求失败")
            if (cugFixtureOrigin != null && !response.isCatalogLoopbackResponse(url)) {
                throw IOException("夹具目录未从指定的回环 TLS 来源读取")
            }
            val body = response.body ?: throw IOException("目录响应无正文")
            require(body.contentLength() <= SCHOOL_CATALOG_MAX_BYTES)
            body.byteStream().readCatalogBytes()
        }
        return bytes to codec.decodeSigned(bytes, version)
    }

    private fun accept(previous: CatalogCache, envelope: ByteArray, update: SchoolCatalogUpdate): CatalogCache {
        val head = previous.snapshot
        if (update.snapshot.revision == head.revision && previous.minimumFullRevision == null) {
            // 静态 CDNs 可用同一份 envelope 回应多次，请求成功时复用既有状态。
            val repeatsCache = previous.envelopes.lastOrNull()?.contentEquals(envelope) == true
            val repeatsBundled = previous.envelopes.isEmpty() && update.baseRevision == null &&
                update.snapshot.copy(source = head.source) == head.copy(refreshIssue = null)
            if (repeatsCache) return previous.copy(snapshot = head.copy(refreshIssue = null))
            require(repeatsBundled)
            // 签名全量与包内恰好相同时仍保存，之后的增量可独立于旧 APK 重放。
            require(canRecord(update.snapshot))
            return persist(CatalogCache(update.snapshot, listOf(envelope)), previous)
        }
        val recoveryFloor = previous.minimumFullRevision
        recoveryFloor?.let { floor ->
            val repeatsProof = update.snapshot.revision == floor && previous.recoveryEnvelope?.contentEquals(envelope) == true
            require(update.baseRevision == null && (update.snapshot.revision > floor || repeatsProof))
        }
        if (update.baseRevision != null) require(previous.envelopes.size in 1 until MAX_CATALOG_CHAIN_LENGTH)
        val snapshot = if (recoveryFloor == null) applyCatalogUpdate(head, update) else update.snapshot
        require(canRecord(snapshot))
        val envelopes = if (update.baseRevision == null) listOf(envelope) else previous.envelopes + listOf(envelope)
        return persist(CatalogCache(snapshot, envelopes), previous)
    }

    /** 已过期的 V3 仍能推进撤回和防回退证据，旧 V2 保持过期更新失败。 */
    private fun canRecord(snapshot: SchoolCatalogSnapshot): Boolean =
        if (version == 3) snapshot.hasValidExpiryWindow(clock.instant()) else snapshot.hasUsableExpiry(clock.instant())

    private fun persist(committed: CatalogCache, previous: CatalogCache): CatalogCache {
        val bytes = encodeCache(committed)
        val protectedStore = revisionStore
        if (protectedStore == null) return try {
            store.write(bytes)
            committed
        } catch (_: IOException) {
            previous.withIssue(SchoolCatalogRefreshIssue.CACHE_UNAVAILABLE)
        }

        val proof = committed.envelopes.last()
        return try {
            // 先持久化独立的签名高水位。链覆盖失败或进程中断时，旧链在冷启不会再授权。
            protectedStore.writeAndConfirm(proof)
            store.writeAndConfirm(bytes)
            committed
        } catch (_: Exception) {
            recoverCatalogCache(seed, previous.snapshot, committed.snapshot.revision).copy(recoveryEnvelope = proof)
        }
    }

    private fun encodeCache(state: CatalogCache): ByteArray {
        val records = JsonArray().apply { state.envelopes.forEach { add(it.toString(Charsets.UTF_8)) } }
        val json = JsonObject().apply {
            addProperty("revision", state.snapshot.revision)
            add("updates", records)
        }
        val bytes = json.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size <= CATALOG_CACHE_BYTES)
        return bytes
    }
}

private data class CatalogRevisionProof(val envelope: ByteArray, val revision: Long)

/** null 项代表存在但不可读取的文件。V3 读取时保留所有原子写成员供验签。 */
internal data class CatalogRecoveryFiles(val candidates: List<ByteArray?>, val hasAlternates: Boolean = false)

/** 测试与 APK 共享缓存重放格式，APK 适配 Android 原子文件。 */
internal interface CatalogEnvelopeStore {
    fun read(): ByteArray?
    fun write(bytes: ByteArray)
    fun readForRecovery(): CatalogRecoveryFiles = CatalogRecoveryFiles(listOfNotNull(read()))
}

private fun CatalogEnvelopeStore.recoveryFiles(): CatalogRecoveryFiles = try {
    readForRecovery()
} catch (_: Exception) {
    CatalogRecoveryFiles(listOf(null), hasAlternates = true)
}

/** AtomicFile.finishWrite 的底层重命名错误可能只记日志，V3 用读取比较确认提交。 */
private fun CatalogEnvelopeStore.writeAndConfirm(bytes: ByteArray) {
    write(bytes)
    if (read()?.contentEquals(bytes) != true) throw IOException("目录缓存未持久化")
}

/** V3 私有缓存同时读取旧 Android 的 .bak 和较新版本的 .new，不调用会先整理文件的 openRead。 */
internal class UpstreamCatalogStore(private val base: File, private val limit: Int) : CatalogEnvelopeStore {
    private val directory = requireNotNull(base.parentFile)
    private val pendingPrefix = "${base.name}.pending-"

    override fun read(): ByteArray? = if (base.exists()) readBytes(base) else null

    override fun readForRecovery(): CatalogRecoveryFiles {
        val alternates = alternates()
        val entries = listOf(base).filter(File::exists) + alternates
        return CatalogRecoveryFiles(entries.map { runCatching { readBytes(it) }.getOrNull() }, alternates.isNotEmpty())
    }

    override fun write(bytes: ByteArray) {
        require(bytes.size <= limit)
        // 用新文件原子替换，成功之前保留已有 .new/.bak 及上次完整或半写入的证明。
        val pending = File.createTempFile(pendingPrefix, ".tmp", directory)
        FileOutputStream(pending).use { output ->
            output.write(bytes)
            output.fd.sync()
        }
        Files.move(pending.toPath(), base.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        for (old in alternates()) Files.deleteIfExists(old.toPath())
    }

    private fun readBytes(file: File): ByteArray = file.inputStream().use { it.readCatalogBytes(limit) }

    private fun alternates(): List<File> = directory.listFiles { _, name ->
        name == "${base.name}.bak" || name == "${base.name}.new" || name.startsWith(pendingPrefix) && name.endsWith(".tmp")
    }?.toList() ?: throw IOException("目录缓存文件不可列出")
}
