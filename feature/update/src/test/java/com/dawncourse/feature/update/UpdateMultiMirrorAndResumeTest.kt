/**
 * 文件说明：验证多镜像容灾（CNB/GitCode/GitHub）、ABI 自动分包匹配、HTTP Range 断点续传与精准强更。
 */
package com.dawncourse.feature.update

import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UpdateMultiMirrorAndResumeTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var tlsClient: OkHttpClient

    @Before
    fun setUp() {
        val cert = HeldCertificate.Builder()
            .addSubjectAlternativeName("localhost")
            .addSubjectAlternativeName("127.0.0.1")
            .build()
        val serverCerts = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val clientCerts = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        server = MockWebServer()
        server.useHttps(serverCerts.sslSocketFactory(), false)
        server.start()
        tlsClient = OkHttpClient.Builder()
            .sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager)
            .connectionSpecs(buildUpdateConnectionSpecs())
            .build()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `优先按设备 ABI 匹配瘦身专包并保留全部有效镜像，未匹配时回退 universal`() {
        val arm64Sha = "b".repeat(64)
        val universalSha = "a".repeat(64)
        val info = UpdateInfo(
            versionCode = 141,
            versionName = "v2.0.0.00",
            title = "2.0",
            content = "test",
            downloadUrl = "https://github.com/org/repo/releases/download/v2.0.0.00/universal.apk",
            releaseDate = "2026-12-14",
            sha256 = universalSha,
            fileSize = 17_000_000L,
            mirrors = listOf(
                UpdateMirror("CNB 国内高速", "https://cnb.cool/org/repo/-/releases/download/v2.0.0.00/universal.apk", "cnb", 10),
                UpdateMirror("不安全明文", "http://bad.example.com/universal.apk", "bad", 1),
                UpdateMirror("GitCode 国内备用", "https://gitcode.com/org/repo/releases/download/v2.0.0.00/universal.apk", "gitcode", 20)
            ),
            abiPackages = mapOf(
                "arm64-v8a" to UpdateAbiPackage(
                    sha256 = arm64Sha,
                    fileSize = 11_000_000L,
                    mirrors = listOf(
                        UpdateMirror("CNB 国内高速", "https://cnb.cool/org/repo/-/releases/download/v2.0.0.00/arm64.apk", "cnb", 10),
                        UpdateMirror("GitCode 国内备用", "https://gitcode.com/org/repo/releases/download/v2.0.0.00/arm64.apk", "gitcode", 20)
                    )
                )
            )
        )

        val arm64Req = info.toApkDownloadRequest(supportedAbis = listOf("arm64-v8a", "armeabi-v7a"))
        assertNotNull(arm64Req)
        assertEquals("arm64-v8a", arm64Req?.abiTag)
        assertEquals("Dawn-Course-v2.0.0.00-arm64-v8a.apk", arm64Req?.fileName)
        assertEquals(arm64Sha, arm64Req?.expectedSha256)
        assertEquals(2, arm64Req?.urls?.size)

        val x86Req = info.toApkDownloadRequest(supportedAbis = listOf("x86_64"))
        assertNotNull(x86Req)
        assertEquals("universal", x86Req?.abiTag)
        assertEquals("Dawn-Course-v2.0.0.00.apk", x86Req?.fileName)
        assertEquals(universalSha, x86Req?.expectedSha256)
        // 过滤掉了 http://bad.example.com，保留 CNB + GitCode + 顶层 GitHub 兜底
        assertEquals(3, x86Req?.urls?.size)
        assertTrue(x86Req?.urls?.first()?.contains("cnb.cool") == true)
    }

    @Test
    fun `既有版本信息的精准强更计算`() {
        val info = UpdateInfo(
            versionCode = 141,
            versionName = "v2.0.0.00",
            isForce = false,
            title = null,
            content = null,
            downloadUrl = "https://cnb.cool/a/b.apk",
            releaseDate = null,
            sha256 = "a".repeat(64),
            minSupportedVersionCode = 138
        )
        assertTrue(info.isForceRequiredFor(136L))
        assertFalse(info.isForceRequiredFor(138L))
        assertFalse(info.isForceRequiredFor(140L))    }

    @Test
    fun `主镜像返回 HTML 登录拦截页时自动静默切换备用镜像并完成下载校验`() = runBlocking {
        val apkBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + "valid-apk-payload-from-backup".toByteArray()
        val expectedSha = sha256(apkBytes)

        // 1. 模拟第 1 条线路返回 200 但内容是登录 HTML 拦截页
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/html")
                .setBody("<html><body>请先登录</body></html>")
        )
        // 2. 模拟第 2 条线路返回真实 APK
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(Buffer().write(apkBytes))
        )

        val request = ApkDownloadRequest(
            url = server.url("/mirror1/app.apk").toString(),
            urls = listOf(
                server.url("/mirror1/app.apk").toString(),
                server.url("/mirror2/app.apk").toString()
            ),
            fileName = "Dawn-Course-v2.0.0.00-arm64-v8a.apk",
            expectedSha256 = expectedSha,
            expectedVersionCode = 141L,
            abiTag = "arm64-v8a"
        )
        val updateDir = temporaryFolder.newFolder("failover-cache")
        val progressHistory = mutableListOf<Int?>()

        val result = downloadUpdateWithFailover(
            httpClient = tlsClient,
            downloadRequest = request,
            updateDirectory = updateDir,
            verifyIdentity = { _, _ -> true },
            onProgress = { progressHistory += it }
        )

        assertEquals(2, server.requestCount)
        assertEquals("Dawn-Course-v2.0.0.00-arm64-v8a.apk", result.fileName)
        assertTrue(File(result.filePath).readBytes().contentEquals(apkBytes))
        assertEquals(100, progressHistory.last())
    }

    @Test
    fun `存在未完成 part 文件时自动发送 HTTP Range 断点续传并校验完整包`() = runBlocking {
        val apkBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + ByteArray(4096) { idx -> (idx % 127).toByte() }
        val splitPoint = 1024
        val firstChunk = apkBytes.copyOfRange(0, splitPoint)
        val remainingChunk = apkBytes.copyOfRange(splitPoint, apkBytes.size)
        val expectedSha = sha256(apkBytes)

        val updateDir = temporaryFolder.newFolder("resume-cache")
        val fileName = "Dawn-Course-v2.0.0.00-arm64-v8a.apk"

        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes $splitPoint-${apkBytes.size - 1}/${apkBytes.size}")
                .setBody(Buffer().write(remainingChunk))
        )

        val request = ApkDownloadRequest(
            url = server.url("/cnb/app.apk").toString(),
            urls = listOf(server.url("/cnb/app.apk").toString()),
            fileName = fileName,
            expectedSha256 = expectedSha,
            expectedVersionCode = 141L,
            abiTag = "arm64-v8a"
        )

        val source = request.url.toHttpUrl()
        val snapshot = UpdateResumeFiles(updateDir, request, source).fileFor(updateResumeSource(source))
        snapshot.writeBytes(firstChunk)

        val result = downloadUpdateWithFailover(
            httpClient = tlsClient,
            downloadRequest = request,
            updateDirectory = updateDir,
            verifyIdentity = { _, _ -> true },
            onProgress = {}
        )

        val recorded = server.takeRequest()
        assertEquals("bytes=$splitPoint-", recorded.getHeader("Range"))
        assertTrue(File(result.filePath).readBytes().contentEquals(apkBytes))
        assertFalse(snapshot.exists())
    }

    @Test
    fun `Content-Range 校验拒绝偏移不匹配或超大响应`() {
        assertEquals(2048L, parseValidatedContentRangeTotal("bytes 1024-2047/2048", 1024L))
        assertNull(parseValidatedContentRangeTotal("bytes 0-2047/2048", 1024L))
        assertNull(parseValidatedContentRangeTotal("invalid-header", 1024L))
    }

    @Test
    fun `真实校验失败切换到传输状态且缓存复用先校验`() = runBlocking {
        val apkBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + ByteArray(16)
        val mainUrl = server.url("/main.apk").toString()
        val request = ApkDownloadRequest(
            url = mainUrl,
            urls = listOf(mainUrl, server.url("/backup.apk").toString()),
            fileName = "update.apk",
            expectedSha256 = sha256(apkBytes),
            expectedVersionCode = 141L,
        )
        val cache = temporaryFolder.newFolder()
        server.enqueue(MockResponse().setBody(Buffer().write(apkBytes.copyOf().apply { this[4] = 1 })))
        server.enqueue(MockResponse().setBody(Buffer().write(apkBytes)))
        val statuses = mutableListOf<UpdateDownloadStatus>()
        val identityChecks = mutableListOf<UpdateDownloadStatus>()

        repeat(2) {
            downloadUpdateWithFailover(
                tlsClient, request, cache,
                verifyIdentity = { _, _ ->
                    identityChecks += statuses.last()
                    true
                },
                onStatus = { statuses += it },
            )
        }

        val phaseChecks = statuses.map { it is UpdateDownloadStatus.Verifying }
        assertEquals(listOf(false, true, false, true), phaseChecks.fold(mutableListOf<Boolean>()) { phases, verifying ->
            if (phases.lastOrNull() != verifying) phases += verifying
            phases
        })
        assertEquals(3, phaseChecks.count { it })
        assertEquals(List(2) { UpdateDownloadStatus.Verifying }, identityChecks)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `备用镜像取消等待写入退出后只向原镜像续传`() = runBlocking {
        val apkBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + ByteArray(128 * 1024)
        val primary = server.url("/primary.apk")
        val backup = server.url("/backup.apk")
        val request = ApkDownloadRequest(
            url = primary.toString(),
            urls = listOf(primary.toString(), backup.toString()),
            fileName = "update.apk",
            expectedSha256 = sha256(apkBytes),
            expectedVersionCode = 141L,
        )
        val cache = temporaryFolder.newFolder()
        val writerPaused = CompletableDeferred<Unit>()
        val releaseWriter = CountDownLatch(1)
        server.enqueue(MockResponse().setResponseCode(502))
        server.enqueue(MockResponse().setBody(Buffer().write(apkBytes)))
        val transfer = launch {
            downloadUpdateWithFailover(
                tlsClient, request, cache,
                verifyIdentity = { _, _ -> true },
                onProgress = { percent ->
                    if (percent != null && percent >= 10 && writerPaused.complete(Unit)) {
                        check(releaseWriter.await(5, TimeUnit.SECONDS))
                    }
                },
            )
        }

        try {
            withTimeout(5_000) { writerPaused.await() }
            transfer.cancel()
            assertNull(withTimeoutOrNull(150) { transfer.join() })
        } finally {
            releaseWriter.countDown()
        }
        withTimeout(5_000) { transfer.join() }
        assertNull(UpdateResumeFiles(cache, request, primary).find())
        val snapshot = requireNotNull(UpdateResumeFiles(cache, request, backup).find())
        assertFalse(snapshot.name.contains("backup.apk"))
        val offset = snapshot.length()
        assertTrue(offset in 1L until apkBytes.size.toLong())
        server.enqueue(MockResponse().setResponseCode(502))
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes $offset-${apkBytes.lastIndex}/${apkBytes.size}")
                .setBody(Buffer().write(apkBytes.copyOfRange(offset.toInt(), apkBytes.size))),
        )
        val result = downloadUpdateWithFailover(
            tlsClient, request, cache,
            verifyIdentity = { _, _ -> true },
        )
        assertTrue(File(result.filePath).readBytes().contentEquals(apkBytes))
        assertEquals("/primary.apk", server.takeRequest(5, TimeUnit.SECONDS)?.path)
        assertEquals("/backup.apk", server.takeRequest(5, TimeUnit.SECONDS)?.path)
        val secondPrimary = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        val secondBackup = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        assertEquals("/primary.apk", secondPrimary.path)
        assertNull(secondPrimary.getHeader("Range"))
        assertEquals("/backup.apk", secondBackup.path)
        assertEquals("bytes=$offset-", secondBackup.getHeader("Range"))
    }

    @Test
    fun `无来源或哈希不匹配的旧快照只能全量重下`() = runBlocking {
        val apkBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + ByteArray(256)
        val source = server.url("/primary.apk")
        val request = ApkDownloadRequest(
            url = source.toString(),
            fileName = "update.apk",
            expectedSha256 = sha256(apkBytes),
            expectedVersionCode = 141L,
        )
        val cache = temporaryFolder.newFolder()
        val prefix = apkBytes.copyOfRange(0, 128)
        File(cache, "${request.fileName}.part").writeBytes(prefix)
        UpdateResumeFiles(cache, request.copy(expectedSha256 = "a".repeat(64)), source)
            .fileFor(updateResumeSource(source)).writeBytes(prefix)
        server.enqueue(MockResponse().setBody(Buffer().write(apkBytes)))

        val result = downloadUpdateWithFailover(tlsClient, request, cache, verifyIdentity = { _, _ -> true })

        assertTrue(File(result.filePath).readBytes().contentEquals(apkBytes))
        assertNull(requireNotNull(server.takeRequest(5, TimeUnit.SECONDS)).getHeader("Range"))
    }

    @Test
    fun `重定向入口不会收到实际响应地址的 Range`() = runBlocking {
        val apkBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + ByteArray(256)
        val candidate = server.url("/primary.apk")
        val otherHost = if (candidate.host == "localhost") "127.0.0.1" else "localhost"
        val source = server.url("/served.apk?ticket=source-only").newBuilder().host(otherHost).build()
        val allowed = "https://$otherHost:${source.port}"
        val client = tlsClient.withApkRedirectPolicy(parseApprovedApkRedirectOrigins(allowed))
        val request = ApkDownloadRequest(
            url = candidate.toString(),
            fileName = "update.apk",
            expectedSha256 = sha256(apkBytes),
            expectedVersionCode = 141L,
            expectedFileSize = apkBytes.size.toLong(),
        )
        val cache = temporaryFolder.newFolder()
        val offset = 128
        val snapshot = UpdateResumeFiles(cache, request, candidate).fileFor(updateResumeSource(source))
        snapshot.writeBytes(apkBytes.copyOfRange(0, offset))
        assertFalse(snapshot.name.contains("source-only"))
        server.enqueue(MockResponse().setResponseCode(302)
            .setHeader("Location", source.toString()).setHeader("Set-Cookie", "account=private; Path=/"))
        server.enqueue(
            MockResponse().setResponseCode(206)
                .setHeader("Content-Range", "bytes $offset-${apkBytes.lastIndex}/${apkBytes.size}")
                .setBody(Buffer().write(apkBytes.copyOfRange(offset, apkBytes.size))),
        )

        val result = downloadUpdateWithFailover(client, request, cache, verifyIdentity = { _, _ -> true })

        assertTrue(File(result.filePath).readBytes().contentEquals(apkBytes))
        assertNull(requireNotNull(server.takeRequest(5, TimeUnit.SECONDS)).getHeader("Range"))
        val served = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        assertEquals("/served.apk?ticket=source-only", served.path)
        assertEquals("bytes=$offset-", served.getHeader("Range"))
        assertNull(served.getHeader("Cookie"))
        assertNull(served.getHeader("Authorization"))
    }

    @Test
    fun `拒绝越权和非 HTTPS 跳转并切换到已签的备用镜像`() = runBlocking {
        val primary = server.url("/primary.apk")
        val backup = server.url("/backup.apk")
        val otherHost = if (primary.host == "localhost") "127.0.0.1" else "localhost"
        val approved = "https://${primary.host}:${primary.port}"
        val client = tlsClient.withApkRedirectPolicy(parseApprovedApkRedirectOrigins(approved))
        val apkBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + ByteArray(256)
        val request = ApkDownloadRequest(
            url = primary.toString(),
            urls = listOf(primary.toString(), backup.toString()),
            fileName = "update.apk",
            expectedSha256 = sha256(apkBytes),
            expectedVersionCode = 141L,
            expectedFileSize = apkBytes.size.toLong(),
        )
        for (location in listOf("https://$otherHost:${primary.port}/unapproved.apk",
            "http://${primary.host}:${primary.port}/unapproved.apk",
            "https://user:secret@${primary.host}:${primary.port}/unapproved.apk"
        )) {
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", location))
            server.enqueue(MockResponse().setBody(Buffer().write(apkBytes)))
            val result = downloadUpdateWithFailover(client, request, temporaryFolder.newFolder(), verifyIdentity = { _, _ -> true })
            assertTrue(File(result.filePath).readBytes().contentEquals(apkBytes))
            assertEquals("/primary.apk", requireNotNull(server.takeRequest(5, TimeUnit.SECONDS)).path)
            assertEquals("/backup.apk", requireNotNull(server.takeRequest(5, TimeUnit.SECONDS)).path)
        }
    }

    @Test
    fun `批准的跳转超过三跳时停止`() {
        val root = server.url("/")
        val allowed = "https://${root.host}:${root.port}"
        val client = tlsClient.withApkRedirectPolicy(parseApprovedApkRedirectOrigins(allowed))
        repeat(4) { step ->
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/${step + 1}"))
        }
        val request = okhttp3.Request.Builder().url(server.url("/0")).build()
        org.junit.Assert.assertThrows(java.io.IOException::class.java) { client.newCall(request).execute().close() }
        assertEquals(4, server.requestCount)
    }

    @Test
    fun `合法镜像前后的越界端口都不妨碍下载和成功清理`() = runBlocking {
        val first = "https://localhost:70000/first.apk"
        val last = "https://localhost:70001/last.apk"
        assertTrue(isValidUpdateDownloadUrl(first))
        assertTrue(isValidUpdateDownloadUrl(last))
        val apkBytes = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + ByteArray(256)
        val mirror = server.url("/valid.apk")
        val request = ApkDownloadRequest(
            url = first,
            urls = listOf(first, mirror.toString(), last),
            fileName = "update.apk",
            expectedSha256 = sha256(apkBytes),
            expectedVersionCode = 141L,
        )
        val cache = temporaryFolder.newFolder()
        val offset = 128
        val snapshot = UpdateResumeFiles(cache, request, mirror).fileFor(updateResumeSource(mirror))
        snapshot.writeBytes(apkBytes.copyOfRange(0, offset))
        server.enqueue(
            MockResponse().setResponseCode(206)
                .setHeader("Content-Range", "bytes $offset-${apkBytes.lastIndex}/${apkBytes.size}")
                .setBody(Buffer().write(apkBytes.copyOfRange(offset, apkBytes.size))),
        )

        val result = downloadUpdateWithFailover(tlsClient, request, cache, verifyIdentity = { _, _ -> true })

        assertTrue(File(result.filePath).readBytes().contentEquals(apkBytes))
        assertFalse(snapshot.exists())
        assertEquals(1, server.requestCount)
        val recorded = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        assertEquals("/valid.apk", recorded.path)
        assertEquals("bytes=$offset-", recorded.getHeader("Range"))
    }

    @Test
    fun `所有镜像都不能解析时返回原有安全提示并保留下载页`() = runBlocking {
        val malformed = "https://localhost:70000/app.apk"
        val fallback = "https://example.com/releases"
        val request = ApkDownloadRequest(
            url = malformed,
            urls = listOf(malformed, "https://localhost:70001/backup.apk"),
            fileName = "update.apk",
            expectedSha256 = "a".repeat(64),
            expectedVersionCode = 141L,
            downloadPageUrl = fallback,
        )

        val failure = runCatching {
            downloadUpdateWithFailover(tlsClient, request, temporaryFolder.newFolder(), verifyIdentity = { _, _ -> true })
        }.exceptionOrNull()

        assertTrue(failure is UpdatePackageException)
        val error = failure as UpdatePackageException
        assertEquals("更新信息缺少有效的 HTTPS 地址或 SHA-256，已停止下载", error.userMessage)
        assertEquals(fallback, error.fallbackDownloadPageUrl)
        assertEquals(0, server.requestCount)
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest
        .getInstance("SHA-256")
        .digest(bytes)
        .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xFF) }
}
