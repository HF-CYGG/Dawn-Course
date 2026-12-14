/**
 * 文件说明：验证多镜像容灾（CNB/GitCode/GitHub）、ABI 自动分包匹配、HTTP Range 断点续传与精准强更。
 */
package com.dawncourse.feature.update

import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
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
    fun `精准强更判定与动态更新端点优先级`() {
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
        assertFalse(info.isForceRequiredFor(140L))

        val endpoints = buildDynamicUpdateEndpointConfigs(currentVersionCode = 140L, channel = "stable", abi = "arm64-v8a")
        assertEquals(5, endpoints.size)
        assertEquals("Dawn Server Dynamic", endpoints[0].label)
        assertTrue(endpoints[0].versionInfoUrl.contains("/api/v1/app/update/check?channel=stable&versionCode=140&abi=arm64-v8a"))
        assertEquals("Dawn Server", endpoints[1].label)
    }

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
        resolveResumablePartFile(updateDir, fileName).writeBytes(firstChunk)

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
        assertFalse(resolveResumablePartFile(updateDir, fileName).exists())
    }

    @Test
    fun `Content-Range 校验拒绝偏移不匹配或超大响应`() {
        assertEquals(2048L, parseValidatedContentRangeTotal("bytes 1024-2047/2048", 1024L))
        assertNull(parseValidatedContentRangeTotal("bytes 0-2047/2048", 1024L))
        assertNull(parseValidatedContentRangeTotal("invalid-header", 1024L))
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest
        .getInstance("SHA-256")
        .digest(bytes)
        .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xFF) }
}
