package com.dawncourse.core.data.local.startup

import okhttp3.Request
import org.junit.Assert.assertNotSame
import java.util.concurrent.atomic.AtomicReference
import com.dawncourse.core.domain.model.BackupRestoreMode
import com.dawncourse.core.data.repository.BackupSnapshot
import com.dawncourse.core.data.repository.WebDavSyncRepositoryImpl
import com.dawncourse.core.data.repository.calendarGson
import com.dawncourse.core.data.repository.strongEtag
import com.dawncourse.core.domain.model.AppSettings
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
import java.security.MessageDigest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

    /** 用 OkHttp 拦截器构造条件写入，测试中不访问网络或 Room。 */
    private class FakeWebDav {
        val files = mutableMapOf<String, RemoteFile>()
        val state = MutableStateFlow(LastSyncInfo())
        val restoredProfiles = mutableListOf<String>()
        val restoreModes = mutableListOf<BackupRestoreMode>()
        val requests = mutableListOf<Request>()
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
                    "GET" -> if (previous == null) 404 else 200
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
                    .body(previous?.body.orEmpty().toResponseBody())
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

    private data class RemoteFile(val body: String, val etag: String)
}
