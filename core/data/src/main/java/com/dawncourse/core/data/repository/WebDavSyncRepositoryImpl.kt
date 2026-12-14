package com.dawncourse.core.data.repository

import com.dawncourse.core.data.local.startup.DatabaseRecoveryWebDavPathPolicy
import com.dawncourse.core.domain.model.LastSyncInfo
import com.dawncourse.core.domain.model.LocalBackupPreview
import com.dawncourse.core.domain.model.SyncErrorCode
import com.dawncourse.core.domain.model.SyncProviderType
import com.dawncourse.core.domain.model.WebDavBackup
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
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody

/** WebDAV 当前版本、只读旧版本与不可变历史的同步入口。 */
@Singleton
class WebDavSyncRepositoryImpl internal constructor(
    private val buildSnapshot: suspend () -> BackupSnapshot,
    private val restoreSnapshot: suspend (ValidatedBackupRestore) -> Result<Unit>,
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
            ),
            restoreRevision = restoreRevision(credentials, remote),
        )
    }

    override suspend fun uploadBackup(request: WebDavUploadRequest): WebDavSyncResult = operation { credentials, directory ->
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

    override suspend fun downloadBackup(revision: WebDavRestoreRevision?): WebDavSyncResult {
        if (revision == null || revision.source == WebDavBackupSource.Latest) {
            return WebDavSyncResult(false, "请先检查并预览云端备份", SyncErrorCode.SERVER_ERROR)
        }
        return operation { credentials, directory ->
            val remote = at(credentials, directory, revision.source)
            if (remote.response.code != 200) return@operation failure(remote.response.code)
            if (!remote.matchesHistory()) return@operation alteredHistory()
            if (restoreRevision(credentials, remote) != revision) return@operation changedBackup()
            val backup = parse(remote.response.body) ?: return@operation invalidBackup()
            BackupRestoreGate.validateThenCommit(backup.toRestorePayload()) { snapshot ->
                restoreSnapshot(snapshot).getOrThrow()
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
        operations.withLock {
            runSuspendCatching {
                val credentials = webDavCredentialsRepository.getCredentials()
                    ?: return@runSuspendCatching WebDavSyncResult(false, "未配置 WebDAV 账号", SyncErrorCode.NO_CREDENTIALS)
                val base = requireNotNull(credentials.serverUrl.toHttpUrlOrNull()) { "WebDAV 地址无效" }
                require(base.username.isEmpty() && base.password.isEmpty() && base.query == null &&
                    base.fragment == null
                ) { "WebDAV 地址须使用独立的凭据配置" }
                val directory = DatabaseRecoveryWebDavPathPolicy.directory(base)
                block(credentials, directory)
            }.getOrElse { WebDavSyncResult(false, "WebDAV 操作失败，请重新检查云端备份", SyncErrorCode.SERVER_ERROR) }
        }

    private suspend fun findBackup(
        credentials: WebDavCredentials, directory: HttpUrl, source: WebDavBackupSource,
    ): RemoteObject {
        if (source != WebDavBackupSource.Latest) return at(credentials, directory, source)
        var remote = at(credentials, directory, currentSource)
        for (version in DatabaseRecoveryWebDavPathPolicy.VERSIONS.drop(1)) {
            if (remote.response.code != 404) break
            remote = at(credentials, directory, WebDavBackupSource.Version(version))
        }
        return remote
    }

    private suspend fun at(
        credentials: WebDavCredentials, directory: HttpUrl, source: WebDavBackupSource,
    ): RemoteObject {
        val url = backupUrl(directory, source)
        return RemoteObject(source, url, send(credentials, url, "GET"))
    }

    private fun backupUrl(directory: HttpUrl, source: WebDavBackupSource): HttpUrl {
        val file = when (source) {
            is WebDavBackupSource.Version -> DatabaseRecoveryWebDavPathPolicy.fileName(source.version)
            is WebDavBackupSource.History -> {
                require(source.id.matches(HISTORY_ID)) { "历史备份 ID 无效" }
                "history_${source.id}.json"
            }
            WebDavBackupSource.Latest -> error("须先解析备份对象")
        }
        return directory.newBuilder().addPathSegment(file).build()
    }

    private suspend fun send(
        credentials: WebDavCredentials, url: HttpUrl, method: String,
        body: RequestBody? = null, condition: Pair<String, String>? = null,
    ): RemoteResponse = withContext(Dispatchers.IO) {
        runSuspendCatching {
            val request = Request.Builder().url(url)
                .header("Authorization", Credentials.basic(credentials.username, credentials.password))
                .method(method, body)
                .apply { condition?.let { header(it.first, it.second) } }
                .build()
            client.newCall(request).execute().use { response ->
                val digest = MessageDigest.getInstance("SHA-256")
                val contents = if (method == "GET" && response.code == 200) {
                    response.body?.byteStream()?.use { BoundedBackupInput.readUtf8(DigestInputStream(it, digest)) }
                } else {
                    null
                }
                RemoteResponse(response.code, contents, response.header("ETag"), contents?.let { digest.digest().hex() })
            }
        }.getOrElse { RemoteResponse(-1, null, null, null) }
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
    private data class RemoteResponse(val code: Int, val body: String?, val etag: String?, val bodyDigest: String?)
    private data class UploadConfirmation(val token: WebDavUploadRevision, val revision: String)

    private companion object {
        val currentSource = WebDavBackupSource.Version(WebDavBackup.CURRENT_VERSION)
        val HISTORY_ID = Regex("[0-9a-f]{64}")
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
