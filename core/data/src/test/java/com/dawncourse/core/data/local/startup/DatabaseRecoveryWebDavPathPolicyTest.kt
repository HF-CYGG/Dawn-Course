package com.dawncourse.core.data.local.startup

import com.dawncourse.core.data.repository.BackupSnapshot
import com.dawncourse.core.data.repository.WebDavSyncRepositoryImpl
import com.dawncourse.core.data.repository.calendarGson
import com.dawncourse.core.data.repository.strongEtag
import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.BackupRestoreMode
import com.dawncourse.core.domain.model.LastSyncInfo
import com.dawncourse.core.domain.model.SyncErrorCode
import com.dawncourse.core.domain.model.SyncProviderType
import com.dawncourse.core.domain.model.TimetableProfile
import com.dawncourse.core.domain.model.WebDavBackup
import com.dawncourse.core.domain.model.WebDavBackupSource
import com.dawncourse.core.domain.model.WebDavCredentials
import com.dawncourse.core.domain.model.WebDavUploadRequest
import com.dawncourse.core.domain.repository.SyncStateRepository
import com.dawncourse.core.domain.repository.WebDavCredentialsRepository
import java.io.IOException
import java.net.InetAddress
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.net.SocketFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** WebDAV 恢复兼容查找顺序的纯 JVM 锁定。 */
class DatabaseRecoveryWebDavPathPolicyTest {
    @Test
    fun currentV5IsTriedBeforeAllLegacyFilenames() {
        assertEquals(
            listOf(
                "DawnCourseBackup/backup_v5.json",
                "DawnCourseBackup/backup_v4.json",
                "DawnCourseBackup/backup_v3.json",
                "DawnCourseBackup/backup_v2.json",
                "DawnCourseBackup/backup_v1.json"
            ),
            DatabaseRecoveryWebDavPathPolicy.CANDIDATES
        )
    }

    @Test
    fun onlyAnExactStrongEntityTagCanGuardRemoteReplacement() {
        assertEquals("\"version-5\"", strongEtag("\"version-5\""))
        assertNull(strongEtag("W/\"version-5\""))
        assertNull(strongEtag("*"))
        assertNull(strongEtag("\"a\", \"b\""))
        assertNull(strongEtag(null))
    }

    @Test
    fun explicitLegacyFilePinsStartupRecoveryWithoutFallingBackToCurrent() {
        val base = "https://dav.example.invalid/share/dav/".toHttpUrl()
        val legacy = base.resolve("DawnCourseBackup/backup_v2.json") ?: error("合成 URL 不合法")
        assertEquals(listOf(legacy), DatabaseRecoveryWebDavPathPolicy.recoveryUrls(legacy))
        assertEquals(
            DatabaseRecoveryWebDavPathPolicy.CANDIDATES.map { base.resolve(it) },
            DatabaseRecoveryWebDavPathPolicy.recoveryUrls(base),
        )
    }

    @Test
    fun backgroundConflictCannotTurnConfirmationOfAIntoReplacementOfB() = runBlocking {
        val fixture = FakeWebDav()
        val repository = fixture.repository()
        val a = fixture.backup("合成 A")
        val b = fixture.backup("合成 B") // 同一个业务时间戳。
        fixture.files["backup_v5.json"] = RemoteFile(a, "\"a\"")
        fixture.state.value = LastSyncInfo(100, true, "", SyncProviderType.WEBDAV)
        val manualA = repository.uploadBackup(WebDavUploadRequest.Manual)
        val tokenA = requireNotNull(manualA.uploadRevision)

        fixture.files["backup_v5.json"] = RemoteFile(b, "\"b\"")
        val backgroundB = repository.uploadBackup(WebDavUploadRequest.Automatic)
        assertFalse(backgroundB.success)
        assertNull(backgroundB.uploadRevision)
        assertFalse(repository.uploadBackup(WebDavUploadRequest.Confirm(tokenA)).success)
        assertEquals(b, fixture.files.getValue("backup_v5.json").body)
        assertEquals(0, fixture.currentWrites)

        val tokenB = requireNotNull(repository.uploadBackup(WebDavUploadRequest.Manual).uploadRevision)
        assertFalse(repository.uploadBackup(WebDavUploadRequest.Automatic).success)
        val confirmedB = repository.uploadBackup(WebDavUploadRequest.Confirm(tokenB))
        assertTrue(confirmedB.success)
        assertNotNull(confirmedB.historyId)
        assertEquals(1, fixture.currentWrites)
        assertEquals(b, fixture.files.getValue("history_${confirmedB.historyId}.json").body)
        assertNotNull(fixture.state.value.knownWebDavRevision)
    }

    @Test
    fun manualUploadSerializesBackupOffTheCallingThread() = runBlocking {
        val callerThread = Thread.currentThread()
        val serializationThread = AtomicReference<Thread>()
        val fixture = FakeWebDav()
        val repository = fixture.repository { profiles ->
            object : AbstractList<TimetableProfile>() {
                override val size: Int get() = profiles.size

                override fun get(index: Int): TimetableProfile {
                    // 记录 Gson 遍历快照的线程，避免只观察本来就位于 IO 的 HTTP 拦截器。
                    serializationThread.compareAndSet(null, Thread.currentThread())
                    return profiles[index]
                }
            }
        }

        assertTrue(repository.uploadBackup(WebDavUploadRequest.Manual).success)
        val observedThread = serializationThread.get()
        assertNotNull(observedThread)
        assertNotSame(callerThread, observedThread)
    }

    @Test
    fun automaticUploadRechecksReadinessBeforeAnyWebDavRequest() = runBlocking {
        val fixture = FakeWebDav()
        val repository = fixture.repository()

        val deferred = repository.uploadBackup(WebDavUploadRequest.Automatic) { false }
        assertFalse(deferred.success)
        assertEquals(SyncErrorCode.NETWORK_ERROR, deferred.code)
        assertTrue(fixture.requests.isEmpty())
        assertTrue(repository.uploadBackup(WebDavUploadRequest.Manual) { error("手动上传不检查自动备份约束") }.success)
    }

    @Test
    fun losingWifiDuringSnapshotPreparationPreventsCurrentPutAndPermitsNextAttempt() = runBlocking {
        val fixture = FakeWebDav()
        val loseWifi = AtomicReference<(() -> Unit)?>(null)
        val stopWatching = { loseWifi.set(null) }
        val repository = fixture.repository { profiles ->
            loseWifi.get()?.invoke()
            profiles
        }
        val result = repository.uploadAutomaticBackupOnWifi(
            SocketFactory.getDefault(), RejectingDns,
            watchLoss = { onLost ->
                loseWifi.set(onLost)
                stopWatching
            },
            canStart = { true },
        )

        assertEquals(SyncErrorCode.NETWORK_ERROR, result.code)
        assertEquals(listOf("GET", "MKCOL"), fixture.requests.map { it.method })
        assertEquals(0, fixture.currentWrites)
        assertNull(loseWifi.get())

        assertTrue(repository.uploadAutomaticBackupOnWifi(
            SocketFactory.getDefault(), RejectingDns,
            watchLoss = { { } },
            canStart = { true },
        ).success)
        assertEquals(1, fixture.currentWrites)
    }

    @Test
    fun wifiLossAndWorkerCancellationBothCancelCallAndCloseBodyDuringRead() = runBlocking {
        for (wifiLoss in listOf(true, false)) {
            val fixture = FakeWebDav()
            val reading = CompletableDeferred<Unit>()
            val cancelled = CountDownLatch(1)
            val closed = CompletableDeferred<Unit>()
            val loseWifi = CompletableDeferred<() -> Unit>()
            val monitoringStopped = AtomicBoolean(false)
            val stopWatching = { monitoringStopped.set(true) }
            val body = object : ResponseBody() {
                private val input = object : Source {
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        reading.complete(Unit)
                        if (!cancelled.await(5, TimeUnit.SECONDS)) throw IOException("Call 未及时取消")
                        throw IOException("合成读取取消")
                    }

                    override fun timeout() = Timeout.NONE

                    override fun close() {
                        closed.complete(Unit)
                    }
                }.buffer()

                override fun contentType() = null
                override fun contentLength() = -1L
                override fun source() = input
            }
            val repository = fixture.repository(configureClient = {
                eventListener(object : EventListener() {
                    override fun canceled(call: Call) {
                        cancelled.countDown()
                    }
                })
                addInterceptor { chain ->
                    Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                        .code(200).message("Synthetic").body(body).build()
                }
            })
            val upload = async {
                repository.uploadAutomaticBackupOnWifi(
                    SocketFactory.getDefault(), RejectingDns,
                    watchLoss = { onLost ->
                        loseWifi.complete(onLost)
                        stopWatching
                    },
                    canStart = { true },
                )
            }

            withTimeout(5_000) {
                reading.await()
                if (wifiLoss) {
                    loseWifi.await().invoke()
                    assertEquals(SyncErrorCode.NETWORK_ERROR, upload.await().code)
                } else {
                    upload.cancelAndJoin()
                    assertTrue(upload.isCancelled)
                }
                closed.await()
            }
            assertEquals(0L, cancelled.count)
            assertTrue(monitoringStopped.get())
            assertNull(fixture.state.value.knownWebDavRevision)
        }
    }

    @Test
    fun archiveBodyMustMatchItsIdBeforePreviewAndAgainBeforeRestore() = runBlocking {
        val fixture = FakeWebDav()
        val repository = fixture.repository()
        val a = fixture.backup("合成历史 A")
        val b = fixture.backup("合成历史 B")
        val id = MessageDigest.getInstance("SHA-256").digest(a.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        val source = WebDavBackupSource.History(id)
        val name = "history_$id.json"
        fixture.files[name] = RemoteFile(b, "\"same\"")
        assertEquals(SyncErrorCode.PARSE_ERROR, repository.fetchRemoteInfo(source).code)
        assertFalse(repository.downloadBackup().success)
        fixture.files[name] = RemoteFile(a, "\"same\"")
        val preview = requireNotNull(repository.fetchRemoteInfo(source).restoreRevision)
        fixture.files[name] = RemoteFile(b, "\"same\"")
        assertEquals(SyncErrorCode.PARSE_ERROR, repository.downloadBackup(preview).code)
        assertTrue(fixture.restoredProfiles.isEmpty())
    }

    @Test
    fun backgroundUploadReusesKnownRevisionAcrossRepositoryRestartButRejectsANewEtag() = runBlocking {
        val fixture = FakeWebDav()
        assertTrue(fixture.repository().uploadBackup(WebDavUploadRequest.Automatic).success)
        assertNotNull(fixture.state.value.knownWebDavRevision)
        assertTrue(fixture.repository().uploadBackup(WebDavUploadRequest.Automatic).success)
        val current = fixture.files.getValue("backup_v5.json")
        fixture.files["backup_v5.json"] = current.copy(etag = "\"replaced\"")
        assertFalse(fixture.repository().uploadBackup(WebDavUploadRequest.Automatic).success)
        assertEquals(2, fixture.currentWrites)
    }

    @Test
    fun explicitLegacyPreviewCanRestoreEvenWhenV5Exists() = runBlocking {
        val fixture = FakeWebDav()
        val repository = fixture.repository()
        val current = fixture.backup("当前合成")
        val legacy = fixture.backup("旧版合成", version = 4)
        fixture.files["backup_v5.json"] = RemoteFile(current, "\"current\"")
        fixture.files["backup_v4.json"] = RemoteFile(legacy, "\"legacy\"")
        assertEquals(5, repository.fetchRemoteInfo().preview?.version)
        val chosen = repository.fetchRemoteInfo(WebDavBackupSource.Version(4))
        assertEquals(4, chosen.preview?.version)
        assertEquals("backup_v4.json", chosen.preview?.fileName)
        // 另一次预览不会把先前确认的 v4 改绑到 v5。
        assertTrue(repository.fetchRemoteInfo().success)
        assertTrue(repository.downloadBackup(requireNotNull(chosen.restoreRevision)).success)
        assertEquals(listOf(BackupRestoreMode.AllData), fixture.restoreModes)
        assertEquals(listOf("旧版合成"), fixture.restoredProfiles)
        assertEquals(current, fixture.files.getValue("backup_v5.json").body)
        assertEquals(legacy, fixture.files.getValue("backup_v4.json").body)
    }

    @Test
    fun depthOneCatalogSelectsOnlySupportedDirectFilesAndStillRequiresFreshPreview() = runBlocking {
        val fixture = FakeWebDav()
        val directory = "/dav/DawnCourseBackup/"
        val historyId = "a".repeat(64)
        fixture.propfindCode = 207
        fixture.propfindBody = multiStatus(
            davResource(directory, type = "<d:collection/>"),
            davResource("${directory}backup_v5.json"),
            davResource("https://dav.example.invalid${directory}history_${historyId}.json"),
            davResource("https://other.example.invalid${directory}backup_v4.json"),
            davResource("${directory}sub/backup_v4.json"),
            davResource("${directory}sub/%2E%2E/backup_v4.json"),
            davResource("${directory}backup_v4.json?other=1"),
            davResource("${directory}backup_v3.json", type = "<d:collection/>"),
            davResource("${directory}backup_v2.json", status = 404),
            davResource("${directory}backup_v99.json"),
        )
        val repository = fixture.repository()
        val catalog = repository.loadBackupCatalog()
        assertTrue(catalog.success)
        assertEquals(
            setOf(WebDavBackupSource.Version(5), WebDavBackupSource.History(historyId)),
            catalog.entries.map { it.source }.toSet(),
        )
        assertTrue(catalog.entries.all { it.lastModifiedMillis != null })
        assertEquals(listOf("PROPFIND"), fixture.requests.map { it.method })
        assertEquals("1", fixture.requests.single().header("Depth"))
        assertEquals(directory, fixture.requests.single().url.encodedPath)
        assertFalse(repository.downloadBackup().success)

        fixture.files["backup_v5.json"] = RemoteFile(fixture.backup("课程备份"), "\"v5\"")
        val source = catalog.entries.first { it.source is WebDavBackupSource.Version }.source
        val revision = requireNotNull(repository.fetchRemoteInfo(source).restoreRevision)
        assertTrue(repository.downloadBackup(revision, BackupRestoreMode.CoursesOnly).success)
        assertEquals(listOf(BackupRestoreMode.CoursesOnly), fixture.restoreModes)
        assertEquals(0, fixture.currentWrites)
    }

    @Test
    fun restrictedInvalidOrOversizedCatalogFallsBackToProbedVersionsOnly() = runBlocking {
        val inputs = listOf(
            403 to "",
            405 to "",
            207 to "无效目录",
            207 to "<!DOCTYPE d:multistatus>" + multiStatus(davResource("/dav/DawnCourseBackup/", type = "<d:collection/>")),
            207 to " ".repeat(512 * 1024 + 1),
        )
        for ((status, body) in inputs) {
            val fixture = FakeWebDav()
            fixture.propfindCode = status
            fixture.propfindBody = body
            fixture.files["backup_v4.json"] = RemoteFile(fixture.backup("旧版", version = 4), "\"legacy\"")
            fixture.files["history_${"b".repeat(64)}.json"] = RemoteFile("历史", "\"archive\"")
            val catalog = fixture.repository().loadBackupCatalog()
            assertTrue(catalog.success)
            assertEquals(listOf(WebDavBackupSource.Version(4)), catalog.entries.map { it.source })
            assertNotNull(catalog.message)
            assertEquals(listOf("PROPFIND") + List(5) { "HEAD" }, fixture.requests.map { it.method })
        }
    }

    @Test
    fun depthZeroConnectionChecksCollectionWithoutRequiringABackup() = runBlocking {
        val fixture = FakeWebDav()
        fixture.propfindCode = 207
        fixture.propfindBody = multiStatus(davResource("/dav/DawnCourseBackup/", type = "<d:collection/>"))
        assertTrue(fixture.repository().checkConnection())
        assertEquals("PROPFIND", fixture.requests.single().method)
        assertEquals("0", fixture.requests.single().header("Depth"))
        assertTrue(fixture.files.isEmpty())

        val denied = FakeWebDav().apply { propfindCode = 401 }
        assertFalse(denied.repository().checkConnection())
        assertEquals(1, denied.requests.size)
    }

    private fun multiStatus(vararg responses: String): String =
        """<d:multistatus xmlns:d="DAV:">${responses.joinToString("")}</d:multistatus>"""

    private fun davResource(href: String, type: String = "", status: Int = 200): String = """
        <d:response>
          <d:href>$href</d:href>
          <d:propstat>
            <d:prop><d:resourcetype>$type</d:resourcetype><d:getlastmodified>Tue, 15 Dec 2026 12:00:00 GMT</d:getlastmodified></d:prop>
            <d:status>HTTP/1.1 $status Status</d:status>
          </d:propstat>
        </d:response>
    """.trimIndent()

    /** 用 OkHttp 拦截器构造条件写入，测试中不访问网络或 Room。 */
    private class FakeWebDav {
        val files = mutableMapOf<String, RemoteFile>()
        val state = MutableStateFlow(LastSyncInfo())
        val restoredProfiles = mutableListOf<String>()
        val restoreModes = mutableListOf<BackupRestoreMode>()
        val requests = mutableListOf<Request>()
        var propfindCode = 405
        var propfindBody = ""
        var currentWrites = 0
            private set
        private val profile = TimetableProfile(1, "00000000-0000-0000-0000-000000000001", "合成课表")

        fun backup(label: String, version: Int = 5): String = calendarGson.toJson(
            WebDavBackup(
                version, 100, AppSettings(), emptyList(), emptyList(), sourceBindings = emptyList(),
                profiles = listOf(profile.copy(name = label)), activeProfileId = profile.id,
            ),
        )

        fun repository(
            configureClient: OkHttpClient.Builder.() -> Unit = {},
            wrapExportProfiles: (List<TimetableProfile>) -> List<TimetableProfile> = { it },
        ): WebDavSyncRepositoryImpl {
            val credentialsState = MutableStateFlow<WebDavCredentials?>(
                WebDavCredentials("https://dav.example.invalid/dav", "synthetic", "synthetic"),
            )
            val client = OkHttpClient.Builder().apply(configureClient).addInterceptor { chain ->
                val request = chain.request()
                requests += request
                val name = request.url.pathSegments.last()
                val previous = files[name]
                val code = when (request.method) {
                    "GET", "HEAD" -> if (previous == null) 404 else 200
                    "PROPFIND" -> propfindCode
                    "PUT" -> if (request.header("If-None-Match") == "*" && previous != null ||
                        request.header("If-Match")?.let { it != previous?.etag } == true
                    ) 412 else {
                        val buffer = Buffer()
                        requireNotNull(request.body).writeTo(buffer)
                        files[name] = RemoteFile(buffer.readUtf8(), "\"synthetic-upload\"")
                        if (name == "backup_v5.json") currentWrites++
                        201
                    }
                    "MKCOL" -> 405
                    else -> error("意外的请求方法")
                }
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("Synthetic")
                    .body((if (request.method == "PROPFIND") propfindBody else previous?.body.orEmpty()).toResponseBody())
                    .apply { if (request.method == "GET") previous?.let { header("ETag", it.etag) } }
                    .build()
            }.build()
            return WebDavSyncRepositoryImpl(
                buildSnapshot = { BackupSnapshot(AppSettings(), emptyList(), emptyList(), 0,
                    wrapExportProfiles(listOf(profile)), emptyList(),
                    profile.id, emptyList()) },
                restoreSnapshot = { snapshot, mode ->
                    restoredProfiles += snapshot.profiles.map { it.name }
                    restoreModes += mode
                    Result.success(Unit)
                },
                webDavCredentialsRepository = object : WebDavCredentialsRepository {
                    override val credentials = credentialsState
                    override suspend fun getCredentials() = credentialsState.value
                    override suspend fun saveCredentials(credentials: WebDavCredentials) { credentialsState.value = credentials }
                    override suspend fun clearCredentials() { credentialsState.value = null }
                },
                syncStateRepository = object : SyncStateRepository {
                    override val lastSyncInfo = state
                    override suspend fun setLastSyncInfo(info: LastSyncInfo) { state.value = info }
                },
                client = client,
            )
        }
    }

    /** 合成响应应由拦截器直接返回，提前发现意外的网络访问。 */
    private object RejectingDns : Dns {
        override fun lookup(hostname: String): List<InetAddress> = error("合成拦截器无需解析 DNS")
    }

    private data class RemoteFile(val body: String, val etag: String)
}
