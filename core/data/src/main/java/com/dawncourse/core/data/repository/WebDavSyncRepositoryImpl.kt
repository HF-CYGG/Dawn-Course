package com.dawncourse.core.data.repository

import android.net.ConnectivityManager
import android.net.Network
import com.dawncourse.core.data.local.startup.DatabaseRecoveryWebDavPathPolicy
import com.dawncourse.core.domain.model.BackupRestoreMode
import com.dawncourse.core.domain.model.LastSyncInfo
import com.dawncourse.core.domain.model.LocalBackupPreview
import com.dawncourse.core.domain.model.SyncErrorCode
import com.dawncourse.core.domain.model.SyncProviderType
import com.dawncourse.core.domain.model.WebDavBackup
import com.dawncourse.core.domain.model.WebDavBackupCatalog
import com.dawncourse.core.domain.model.WebDavBackupEntry
import com.dawncourse.core.domain.model.WebDavBackupSource
import com.dawncourse.core.domain.model.WebDavCredentials
import com.dawncourse.core.domain.model.WebDavRestoreRevision
import com.dawncourse.core.domain.model.WebDavSyncResult
import com.dawncourse.core.domain.model.WebDavUploadRequest
import com.dawncourse.core.domain.model.WebDavUploadRevision
import com.dawncourse.core.domain.repository.SyncStateRepository
import com.dawncourse.core.domain.repository.WebDavCredentialsRepository
import com.dawncourse.core.domain.repository.WebDavSyncRepository
import com.dawncourse.core.domain.util.runSuspendCatching
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.Credentials
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** WebDAV 当前版本、只读旧版本与不可变历史的同步入口。 */
@Singleton
class WebDavSyncRepositoryImpl internal constructor(
    private val buildSnapshot: suspend () -> BackupSnapshot,
    private val restoreSnapshot: suspend (ValidatedBackupRestore, BackupRestoreMode) -> Result<Unit>,
    private val webDavCredentialsRepository: WebDavCredentialsRepository,
    private val syncStateRepository: SyncStateRepository,
    private val client: OkHttpClient,
) : WebDavSyncRepository {
    @Inject
    internal constructor(
        snapshotBuilder: BackupSnapshotBuilder,
        restoreCoordinator: BackupRestoreCoordinator,
        credentialsRepository: WebDavCredentialsRepository,
        stateRepository: SyncStateRepository,
    ) : this(
        snapshotBuilder::build,
        restoreCoordinator::restore,
        credentialsRepository,
        stateRepository,
        OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).build(),
    )

    private val operations = Mutex()
    private var pendingUpload: UploadConfirmation? = null

    override suspend fun checkConnection(): Boolean = configuredOperation(false, false) { credentials, base, directory ->
        for (target in listOf(directory, base)) {
            val listing = propfind(credentials, target, depth = 0)
            if (listing.code == 401 || listing.code == -1) return@configuredOperation false
            val accessible = listing.body?.let { xml ->
                runCatching { WebDavDirectoryListing.hasCollection(xml, target) }.getOrDefault(false)
            } == true
            if (accessible) return@configuredOperation true
        }
        for (version in DatabaseRecoveryWebDavPathPolicy.VERSIONS) {
            // 受限 DAV 服务可能允许读取已知文件，却关闭目录查询。
            when (client.send(credentials, backupUrl(directory, WebDavBackupSource.Version(version)), "HEAD").code) {
                200 -> return@configuredOperation true
                401, -1 -> return@configuredOperation false
            }
        }
        false
    }

    override suspend fun loadBackupCatalog(): WebDavBackupCatalog = configuredOperation(
        WebDavBackupCatalog(false, emptyList(), "未配置 WebDAV 账号"),
        WebDavBackupCatalog(false, emptyList(), "无法读取云端备份列表"),
    ) { credentials, _, directory ->
        val listing = propfind(credentials, directory, depth = 1)
        val entries = listing.body?.let { xml ->
            runCatching { WebDavDirectoryListing.entries(xml, directory) }.getOrNull()
        }
        if (entries != null) return@configuredOperation WebDavBackupCatalog(true, entries)
        if (listing.code == 401 || listing.code == -1) {
            return@configuredOperation WebDavBackupCatalog(false, emptyList(), failure(listing.code).message)
        }

        // 列表权限、方法或 XML 不可用时，逐个探测固定版本；绝不推测历史 ID。
        val known = DatabaseRecoveryWebDavPathPolicy.VERSIONS.map { version ->
            val source = WebDavBackupSource.Version(version)
            val url = backupUrl(directory, source)
            val response = client.send(credentials, url, "HEAD")
            if (response.code == 401 || response.code == -1) {
                return@configuredOperation WebDavBackupCatalog(false, emptyList(), failure(response.code).message)
            }
            val entry = WebDavBackupEntry(source, url.pathSegments.last(), response.lastModifiedMillis)
            response.code to entry
        }
        WebDavBackupCatalog(
            success = known.all { (code, _) -> code == 200 || code == 404 } || known.any { (code, _) -> code == 200 },
            entries = known.mapNotNull { (code, entry) -> entry.takeIf { code == 200 } },
            message = "云端目录不可读，可尝试预览已知版本或输入历史备份 ID",
        )
    }

    override suspend fun fetchRemoteInfo(source: WebDavBackupSource): WebDavSyncResult = operation { credentials, directory ->
        val remote = findBackup(credentials, directory, source)
        if (source == WebDavBackupSource.Latest && remote.response.code == 404) {
            return@operation WebDavSyncResult(true, "云端未找到备份")
        }
        describe(credentials, remote)
    }

    private fun describe(credentials: WebDavCredentials, remote: RemoteObject): WebDavSyncResult {
        if (remote.response.code != 200) return failure(remote.response.code)
        if (!remote.matchesHistory()) return alteredHistory()
        val backup = parse(remote.response.body) ?: return invalidBackup()
        val validated = runCatching { BackupPayloadValidator.validate(backup.toRestorePayload()) }
            .getOrElse { return invalidBackup() }
        return WebDavSyncResult(
            true,
            if (backup.version == WebDavBackup.CURRENT_VERSION) "云端备份已预览" else "找到旧版备份，可预览恢复",
            remoteLastModified = backup.lastModified,
            preview = LocalBackupPreview(
                backup.version, backup.lastModified, "", validated.semesters.map { it.name },
                validated.semesters.size, validated.courses.size, validated.profiles.size,
                validated.calendarPolicies.size,
                validated.calendarPolicies.sumOf { it.policy.teachingDayOverrides.size + it.policy.occurrenceOverrides.size },
                validated.droppedOccurrenceOverrideCount,
                remote.url.pathSegments.last(),
            ),
            restoreRevision = restoreRevision(credentials, remote),
        )
    }

    override suspend fun uploadBackup(
        request: WebDavUploadRequest,
        canStart: suspend () -> Boolean,
    ): WebDavSyncResult = client.upload(request, canStart)

    /**
     * 使用 Worker 开始时选定的 Wi-Fi 完成一次自动上传。
     * 丢网由本次任务重试，WorkManager 取消仍向调用者传播。
     */
    suspend fun uploadAutomaticBackupOnWifi(
        connectivity: ConnectivityManager,
        network: Network,
        canStart: suspend () -> Boolean,
    ): WebDavSyncResult = uploadAutomaticBackupOnWifi(
        socketFactory = network.socketFactory,
        dns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = network.getAllByName(hostname).toList()
        },
        watchLoss = { onLost -> connectivity.watchWebDavWifiLoss(network, onLost) },
        // 回调注册后再检查，覆盖选中网络至注册之间已断开的情况。
        canStart = { canStart() && connectivity.isWebDavWifi(network) },
    )

    /** 在整个仓库上传流程中持有同一客户端和丢网监听。 */
    internal suspend fun uploadAutomaticBackupOnWifi(
        socketFactory: SocketFactory,
        dns: Dns,
        watchLoss: (onLost: () -> Unit) -> (() -> Unit),
        canStart: suspend () -> Boolean,
    ): WebDavSyncResult {
        // 本次连接不能与默认网络共用。取消时仍在退出的 Call 也不保留空闲连接。
        val pool = ConnectionPool(0, 1, TimeUnit.SECONDS)
        val wifiClient = client.newBuilder()
            .connectionPool(pool)
            .socketFactory(socketFactory)
            .dns(dns)
            // SOCKS 会自行建 socket，无法保证经由本次指定的网络。
            .proxy(Proxy.NO_PROXY)
            .build()
        return try {
            coroutineScope {
                val uploadJob = coroutineContext.job
                val stopWatching = watchLoss { uploadJob.cancel(WebDavWifiLost()) }
                try {
                    wifiClient.upload(WebDavUploadRequest.Automatic, canStart)
                } finally {
                    stopWatching()
                }
            }
        } catch (_: WebDavWifiLost) {
            currentCoroutineContext().ensureActive()
            failure(-1)
        } finally {
            pool.evictAll()
        }
    }

    private suspend fun OkHttpClient.upload(
        request: WebDavUploadRequest,
        canStart: suspend () -> Boolean,
    ): WebDavSyncResult = operation { credentials, directory ->
        if (request == WebDavUploadRequest.Automatic && !canStart()) {
            return@operation WebDavSyncResult(false, "自动备份条件已变化，等待重试", SyncErrorCode.NETWORK_ERROR)
        }
        // 只有提交同一个手动确认值时才消费它。后台与普通预览不会改变它。
        val approval = if (request is WebDavUploadRequest.Confirm) {
            val confirmation = pendingUpload?.takeIf { it.token == request.revision }
                ?: return@operation changedBackup()
            pendingUpload = null
            confirmation
        } else null
        val existing = at(credentials, directory, currentSource)
        val header: Pair<String, String>
        var historyId: String? = null
        when (existing.response.code) {
            404 -> {
                if (approval != null) return@operation changedBackup()
                val collection = send(credentials, directory, "MKCOL").code
                if (collection !in 200..299 && collection != 405) return@operation failure(collection)
                header = "If-None-Match" to "*"
            }
            200 -> {
                val exact = restoreRevision(credentials, existing).digest
                if (approval != null && approval.revision != exact) return@operation changedBackup()
                val backup = parse(existing.response.body) ?: return@operation invalidBackup()
                if (backup.version != WebDavBackup.CURRENT_VERSION ||
                    runCatching { BackupPayloadValidator.validate(backup.toRestorePayload()) }.isFailure
                ) return@operation invalidBackup()
                val etag = strongEtag(existing.response.etag)
                    ?: return@operation WebDavSyncResult(false, "服务端没有提供强 ETag，云端备份已保留", SyncErrorCode.SERVER_ERROR)
                if (approval == null && syncStateRepository.lastSyncInfo.first().knownWebDavRevision != exact) {
                    val token = if (request == WebDavUploadRequest.Manual) {
                        WebDavUploadRevision(UUID.randomUUID().toString()).also {
                            pendingUpload = UploadConfirmation(it, exact)
                        }
                    } else null
                    return@operation WebDavSyncResult(
                        false, "云端备份已有不同内容，请手动核对后再上传", SyncErrorCode.SERVER_ERROR,
                        remoteLastModified = backup.lastModified, uploadRevision = token,
                    )
                }

                val oldBody = calendarGson.toJson(backup.copy(settings = backup.settings.copy(lastImportUrl = null)))
                val archiveId = fingerprint(oldBody)
                val archiveSource = WebDavBackupSource.History(archiveId)
                val archive = backupUrl(directory, archiveSource)
                val saved = send(credentials, archive, "PUT", oldBody.jsonBody(), "If-None-Match" to "*")
                if (saved.code !in 200..299 && saved.code != 412) return@operation failure(saved.code)
                val archived = at(credentials, directory, archiveSource)
                if (archived.response.code != 200 || !archived.matchesHistory()) {
                    return@operation WebDavSyncResult(false, "无法确认历史备份，云端备份已保留", SyncErrorCode.SERVER_ERROR)
                }
                historyId = archiveId
                header = "If-Match" to etag
            }
            else -> return@operation failure(existing.response.code)
        }

        val snapshot = buildSnapshot()
        val backup = WebDavBackup(
            lastModified = System.currentTimeMillis(),
            settings = snapshot.settings,
            semesters = snapshot.semesters,
            courses = snapshot.courses,
            profiles = snapshot.profiles,
            sourceBindings = snapshot.sourceBindings,
            activeProfileId = snapshot.activeProfileId,
            calendarPolicies = snapshot.calendarPolicies,
        )
        val json = calendarGson.toJson(backup)
        val uploaded = send(credentials, existing.url, "PUT", json.jsonBody(), header)
        if (uploaded.code == 412) {
            return@operation changedBackup().copy(historyId = historyId)
        }
        if (uploaded.code !in 200..299) return@operation failure(uploaded.code).copy(historyId = historyId)
        val bodyDigest = fingerprint(json)
        val confirmedRevision = strongEtag(uploaded.etag)?.let {
            remoteDigest(credentials, existing.url, bodyDigest, it)
        } ?: at(credentials, directory, currentSource).let { current ->
            // 部分服务端的 PUT 不返回 ETag，只有读回刚写入的正文才能确认版本。
            current.takeIf {
                it.response.code == 200 && it.response.bodyDigest == bodyDigest && strongEtag(it.response.etag) != null
            }?.let { restoreRevision(credentials, it).digest }
        }
        val recorded = recordSync(
            backup.lastModified, "已上传 ${backup.courses.size} 门课程",
            confirmedRevision,
        )
        WebDavSyncResult(
            true, if (recorded) "上传成功" else "上传成功，同步记录未保存",
            remoteLastModified = backup.lastModified, localLastModified = backup.lastModified,
            historyId = historyId,
        )
    }

    override suspend fun downloadBackup(
        revision: WebDavRestoreRevision?,
        mode: BackupRestoreMode,
    ): WebDavSyncResult {
        if (revision == null || revision.source == WebDavBackupSource.Latest) {
            return WebDavSyncResult(false, "请先检查并预览云端备份", SyncErrorCode.SERVER_ERROR)
        }
        return operation { credentials, directory ->
            val remote = client.at(credentials, directory, revision.source)
            if (remote.response.code != 200) return@operation failure(remote.response.code)
            if (!remote.matchesHistory()) return@operation alteredHistory()
            if (restoreRevision(credentials, remote) != revision) return@operation changedBackup()
            val backup = parse(remote.response.body) ?: return@operation invalidBackup()
            if (webDavCredentialsRepository.getCredentials() != credentials) return@operation changedBackup()
            BackupRestoreGate.validateThenCommit(backup.toRestorePayload()) { snapshot ->
                restoreSnapshot(snapshot, mode).getOrThrow()
            }.getOrElse { error ->
                if (error is BackupRecoveryRequiredException) {
                    return@operation WebDavSyncResult(false, "数据补偿恢复失败，需要进入恢复流程", SyncErrorCode.RECOVERY_REQUIRED)
                }
                return@operation WebDavSyncResult(false, "云端备份恢复失败", SyncErrorCode.PARSE_ERROR)
            }
            val recorded = recordSync(
                backup.lastModified, "已恢复 ${backup.courses.size} 门课程",
                revision.digest.takeIf { remote.source == currentSource && strongEtag(remote.response.etag) != null },
            )
            WebDavSyncResult(
                true, if (recorded) "恢复成功" else "恢复成功，同步记录未保存",
                remoteLastModified = backup.lastModified, localLastModified = backup.lastModified,
            )
        }
    }

    private suspend fun recordSync(timestamp: Long, message: String, revision: String?): Boolean =
        runSuspendCatching {
            syncStateRepository.setLastSyncInfo(LastSyncInfo(timestamp, true, message, SyncProviderType.WEBDAV, revision))
        }.isSuccess

    private suspend fun operation(block: suspend (WebDavCredentials, HttpUrl) -> WebDavSyncResult): WebDavSyncResult =
        configuredOperation(
            WebDavSyncResult(false, "未配置 WebDAV 账号", SyncErrorCode.NO_CREDENTIALS),
            WebDavSyncResult(false, "WebDAV 操作失败，请重新检查云端备份", SyncErrorCode.SERVER_ERROR),
        ) { credentials, _, directory -> block(credentials, directory) }

    private suspend fun <T> configuredOperation(
        unconfigured: T,
        failure: T,
        block: suspend (WebDavCredentials, HttpUrl, HttpUrl) -> T,
    ): T =
        operations.withLock {
            // 备份编解码和校验不占用 Main，HTTP 和流读取由 OkHttp 调度。
            withContext(Dispatchers.Default) {
                runSuspendCatching {
                    val credentials = webDavCredentialsRepository.getCredentials()
                        ?: return@runSuspendCatching unconfigured
                    val base = requireWebDavBaseUrl(credentials.serverUrl)
                    val directory = DatabaseRecoveryWebDavPathPolicy.directory(base)
                    block(credentials, base, directory)
                }.getOrElse { failure }
            }
        }

    private suspend fun findBackup(
        credentials: WebDavCredentials, directory: HttpUrl, source: WebDavBackupSource,
    ): RemoteObject {
        if (source != WebDavBackupSource.Latest) return client.at(credentials, directory, source)
        var remote = client.at(credentials, directory, currentSource)
        for (version in DatabaseRecoveryWebDavPathPolicy.VERSIONS.drop(1)) {
            if (remote.response.code != 404) break
            remote = client.at(credentials, directory, WebDavBackupSource.Version(version))
        }
        return remote
    }

    private suspend fun OkHttpClient.at(
        credentials: WebDavCredentials, directory: HttpUrl, source: WebDavBackupSource,
    ): RemoteObject {
        val url = backupUrl(directory, source)
        return RemoteObject(source, url, send(credentials, url, "GET"))
    }

    private fun backupUrl(directory: HttpUrl, source: WebDavBackupSource): HttpUrl {
        val file = when (source) {
            is WebDavBackupSource.Version -> DatabaseRecoveryWebDavPathPolicy.fileName(source.version)
            is WebDavBackupSource.History -> {
                require(source.id.matches(WebDavDirectoryListing.historyId)) { "历史备份 ID 无效" }
                "history_${source.id}.json"
            }
            WebDavBackupSource.Latest -> error("须先解析备份对象")
        }
        return directory.newBuilder().addPathSegment(file).build()
    }

    private suspend fun propfind(credentials: WebDavCredentials, url: HttpUrl, depth: Int): RemoteResponse =
        client.send(credentials, url, "PROPFIND", catalogProperties, "Depth" to depth.toString())

    private suspend fun OkHttpClient.send(
        credentials: WebDavCredentials, url: HttpUrl, method: String,
        body: RequestBody? = null, condition: Pair<String, String>? = null,
    ): RemoteResponse =
        runSuspendCatching {
            val request = Request.Builder().url(url)
                .header("Authorization", Credentials.basic(credentials.username, credentials.password))
                .method(method, body)
                .apply { condition?.let { header(it.first, it.second) } }
                .build()
            currentCoroutineContext().ensureActive()
            newCall(request).readResponse(method)
        }.getOrElse { RemoteResponse(-1, null, null, null) }

    private suspend fun Call.readResponse(method: String): RemoteResponse =
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { cancel() }
            if (!continuation.isActive) return@suspendCancellableCoroutine
            enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    // 在 OkHttp 回调中消费并关闭响应。读取正文期间仍由协程取消关闭 Call。
                    val result = runCatching {
                        response.use {
                            if (!continuation.isActive) return
                            parseResponse(it, method)
                        }
                    }
                    continuation.resumeWith(result)
                }
            })
        }

    private fun parseResponse(response: Response, method: String): RemoteResponse {
        val digest = MessageDigest.getInstance("SHA-256")
        val contents = when {
            method == "GET" && response.code == 200 -> response.body?.byteStream()?.let {
                BoundedBackupInput.readUtf8(DigestInputStream(it, digest))
            }
            method == "PROPFIND" && response.code == 207 -> response.body?.byteStream()?.let {
                // 目录正文不可读时仍保留 207，允许调用方尝试固定文件。
                try {
                    BoundedBackupInput.readUtf8(it, WebDavDirectoryListing.MAX_XML_BYTES)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Exception) {
                    null
                }
            }
            else -> null
        }
        return RemoteResponse(
            response.code,
            contents,
            response.header("ETag"),
            if (method == "GET" && contents != null) digest.digest().hex() else null,
            if (method == "HEAD") WebDavDirectoryListing.lastModified(response.header("Last-Modified")) else null,
        )
    }

    private fun RemoteObject.matchesHistory(): Boolean =
        (source as? WebDavBackupSource.History)?.let { it.id == response.bodyDigest } ?: true

    private fun restoreRevision(credentials: WebDavCredentials, remote: RemoteObject) =
        WebDavRestoreRevision(
            remote.source,
            remoteDigest(credentials, remote.url, requireNotNull(remote.response.bodyDigest), remote.response.etag.orEmpty()),
        )

    /** 把地址和账号绑定到正文与 ETag，持久化时不保留明文。 */
    private fun remoteDigest(credentials: WebDavCredentials, url: HttpUrl, contentDigest: String, etag: String): String =
        fingerprint(listOf(url.toString(), credentials.username, contentDigest, etag)
            .joinToString("") { "${it.length}:$it" })

    private fun parse(body: String?): WebDavBackup? =
        runCatching { calendarGson.fromJson(body, WebDavBackup::class.java) }.getOrNull()

    private fun invalidBackup() =
        WebDavSyncResult(false, "云端备份版本未知或内容无效，已保留原数据", SyncErrorCode.PARSE_ERROR)

    private fun changedBackup() =
        WebDavSyncResult(false, "云端备份或确认版本已变化，请重新预览", SyncErrorCode.SERVER_ERROR)

    private fun alteredHistory() =
        WebDavSyncResult(false, "历史备份内容与 ID 不一致，无法恢复", SyncErrorCode.PARSE_ERROR)

    private fun failure(code: Int) = when (code) {
        -1 -> WebDavSyncResult(false, "连接失败", SyncErrorCode.NETWORK_ERROR)
        401, 403 -> WebDavSyncResult(false, "账号或密码错误", SyncErrorCode.AUTH_FAILED)
        404 -> WebDavSyncResult(false, "云端未找到备份", SyncErrorCode.SERVER_ERROR)
        else -> WebDavSyncResult(false, "云端访问失败", SyncErrorCode.SERVER_ERROR)
    }

    private fun String.jsonBody(): RequestBody = toRequestBody("application/json".toMediaType())

    private data class RemoteObject(val source: WebDavBackupSource, val url: HttpUrl, val response: RemoteResponse)
    private data class RemoteResponse(
        val code: Int,
        val body: String?,
        val etag: String?,
        val bodyDigest: String?,
        val lastModifiedMillis: Long? = null,
    )
    private data class UploadConfirmation(val token: WebDavUploadRevision, val revision: String)

    private companion object {
        val currentSource = WebDavBackupSource.Version(WebDavBackup.CURRENT_VERSION)
        val catalogProperties = """
            <propfind xmlns="DAV:"><prop><resourcetype/><getlastmodified/></prop></propfind>
        """.trimIndent().toRequestBody("application/xml; charset=utf-8".toMediaType())
    }
}

/** 只接受带引号的强实体标签，禁止通配符、列表和弱标签。 */
internal fun strongEtag(value: String?): String? = value?.takeIf { tag ->
    tag.length >= 2 && tag.first() == '"' && tag.last() == '"' &&
        tag.substring(1, tag.lastIndex).all { it.code == 0x21 || it.code in 0x23..0x7E || it.code in 0x80..0xFF }
}

private fun fingerprint(body: String): String = MessageDigest.getInstance("SHA-256")
    .digest(body.toByteArray(Charsets.UTF_8)).hex()

private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }
