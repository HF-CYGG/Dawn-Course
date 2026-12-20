package com.dawncourse.core.data.repository

import com.dawncourse.core.domain.model.SchoolCatalogMode
import com.dawncourse.core.domain.model.SchoolCatalogRefreshIssue
import com.dawncourse.core.domain.model.SchoolCatalogSnapshot
import com.dawncourse.core.domain.model.SchoolCatalogStatus
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.net.InetAddress
import java.net.Proxy
import java.io.Closeable
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Signature
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Base64
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** 通过实际 HTTPS 请求、RSA 原始字节验签和冷启重放验证 feed 的选择。 */
class SchoolCatalogFeedsTest {
    @Test
    fun `V3 缺省时使用 V2 并预览 V3 接受后刷新失败和冷启保留已签内容`() = runBlocking {
        withHttpsFixture { fixture ->
            val legacy = MemoryStore()
            val upstream = MemoryStore()
            val proof = MemoryStore()
            fun feeds() = fixture.feeds(codec, bundled, legacy, upstream, proof) { preview() }
            fixture.reply(legacyPath, signed(full(2, 101)))
            val initial = feeds()
            val fallback = initial.getCatalog(refresh = true).getOrThrow()
            assertEquals(2, fallback.version)
            assertEquals(101L, fallback.revision)
            assertNotNull(legacy.bytes)
            assertNull(upstream.bytes)
            assertNull(proof.bytes)
            val candidate = fallback.adapters.single { it.id == "display-only" }
            assertEquals(SchoolCatalogStatus.PENDING, candidate.status)
            assertNull(candidate.loginUrl)
            assertNull(candidate.scriptPin)
            assertTrue(candidate.captureOrigins.isEmpty())
            assertEquals("原条目", fallback.adapters.single { it.id == "mku-web" }.name)

            // V3 修订从 1 开始，V2 的 101 和 APK 的预览修订均不参与比较。
            val first = signed(full(3, 1))
            fixture.reply(upstreamPath, first)
            val updated = initial.getCatalog(refresh = true).getOrThrow()
            assertEquals(3, updated.version)
            assertEquals(1L, updated.revision)
            assertTrue(first.contentEquals(requireNotNull(proof.bytes)))
            assertFalse(updated.adapters.any { it.id == "display-only" })
            assertNotNull(updated.adapters.single().captureRecipe)

            fixture.reply(upstreamPath, first)
            assertEquals(null, initial.getCatalog(refresh = true).getOrThrow().refreshIssue)
            assertEquals("baseRevision=1", fixture.lastQuery(upstreamPath))
            fixture.reply(upstreamPath, signed(full(3, 1).replace("原条目", "同修订不同内容")))
            assertEquals(SchoolCatalogRefreshIssue.INVALID_UPDATE, initial.getCatalog(refresh = true).getOrThrow().refreshIssue)
            fixture.reply(upstreamPath, signed(full(3, 2)).apply { this[40] = '!'.code.toByte() })
            assertEquals(SchoolCatalogRefreshIssue.INVALID_SIGNATURE, initial.getCatalog(refresh = true).getOrThrow().refreshIssue)
            fixture.reply(upstreamPath, signed(full(2, 102)))
            assertEquals(SchoolCatalogRefreshIssue.INVALID_UPDATE, initial.getCatalog(refresh = true).getOrThrow().refreshIssue)
            fixture.reply(upstreamPath, null)
            assertEquals(SchoolCatalogRefreshIssue.NETWORK, initial.getCatalog(refresh = true).getOrThrow().refreshIssue)
            assertEquals(1, fixture.requestsTo(legacyPath))
            assertEquals(updated, feeds().getCatalog().getOrThrow())
            assertEquals(101L, restoreCatalogCache(bundled, requireNotNull(legacy.bytes), codec).snapshot.revision)

            // 更高修订可撤销条目。旧 V3 不能再次启用已有撤销记录的能力。
            fixture.reply(upstreamPath, signed(full(3, 2).replace(adapter(3), "")))
            assertTrue(initial.getCatalog(refresh = true).getOrThrow().adapters.isEmpty())
            fixture.reply(upstreamPath, first)
            val retained = feeds().getCatalog(refresh = true).getOrThrow()
            assertEquals(2L, retained.revision)
            assertTrue(retained.adapters.isEmpty())
            assertEquals(SchoolCatalogRefreshIssue.INVALID_UPDATE, retained.refreshIssue)
        }
    }

    @Test
    fun `缓存完全损坏后仍提供八校文件 并以独立签名高水位拒绝任意旧修订`() = runBlocking {
        withHttpsFixture { fixture ->
            val legacy = MemoryStore()
            val upstream = MemoryStore()
            val proof = MemoryStore()
            fun open() = fixture.feeds(codec, bundledWithFile, legacy, upstream, proof) { preview() }
            val active = signed(full(3, 11, adapter(3) + "," + fileAdapter()))
            fixture.reply(upstreamPath, active)
            val first = open()
            assertNotNull(first.getCatalog(refresh = true).getOrThrow().adapters.first().captureRecipe)

            val withdrawal = signed(full(3, 20, fileAdapter()))
            fixture.reply(upstreamPath, withdrawal)
            assertNull(first.getCatalog(refresh = true).getOrThrow().adapters.single().captureRecipe)
            upstream.bytes = byteArrayOf(0x3c)
            fixture.reply(legacyPath, signed(full(2, 101)))
            val cold = open()
            assertSafeRecovery(cold.getCatalog().getOrThrow())
            for (revision in listOf(1L, 11L, 19L, 20L)) {
                fixture.reply(upstreamPath, signed(full(3, revision)))
                val kept = cold.getCatalog(refresh = true).getOrThrow()
                assertEquals(SchoolCatalogRefreshIssue.INVALID_UPDATE, kept.refreshIssue)
                assertSafeRecovery(kept)
            }
            assertEquals(0, fixture.requestsTo(legacyPath))
            assertTrue(withdrawal.contentEquals(requireNotNull(proof.bytes)))

            // 已知修订的原信封可修复全量，撤回仍然有效。
            fixture.reply(upstreamPath, withdrawal)
            val recreated = cold.getCatalog(refresh = true).getOrThrow()
            assertEquals(20L, recreated.revision)
            assertEquals(listOf("mku-file"), recreated.adapters.map { it.id })
            assertEquals(recreated, open().getCatalog().getOrThrow())
        }
    }

    @Test
    fun `首次冷启已有坏链且高水位不可证时不会把重放当成首次下载`() = runBlocking {
        withHttpsFixture { fixture ->
            val upstream = MemoryStore().apply { bytes = "{\"revision\":999,\"updates\":[\"bad\"]}".toByteArray() }
            val proof = MemoryStore()
            fun open() = fixture.feeds(codec, bundledWithFile, MemoryStore(), upstream, proof) { preview() }
            val cold = open()
            assertSafeRecovery(cold.getCatalog().getOrThrow())
            fixture.reply(upstreamPath, signed(full(3, 1)))
            assertSafeRecovery(cold.getCatalog(refresh = true).getOrThrow())
            assertNull(proof.bytes)
            assertEquals(0, fixture.requestsTo(legacyPath))

            // 有效链和损坏的独立 marker 也不能推断最后已见修订。
            val validChain = MemoryStore()
            val beforeDamage = fixture.feeds(codec, bundledWithFile, MemoryStore(), validChain, proof)
            assertNotNull(beforeDamage.getCatalog(refresh = true).getOrThrow().adapters.single().captureRecipe)
            proof.bytes = "[]".toByteArray()
            val damagedProof = fixture.feeds(codec, bundledWithFile, MemoryStore(), validChain, proof) { preview() }
            assertSafeRecovery(damagedProof.getCatalog().getOrThrow())
        }
    }

    @Test
    fun `marker 未提交或目录写丢失时不会授权新 pin`() = runBlocking {
        withHttpsFixture { fixture ->
            val upstream = MemoryStore()
            val proof = MemoryStore()
            fun open() = fixture.feeds(codec, bundledWithFile, MemoryStore(), upstream, proof) { preview() }
            val first = open()
            proof.failWrite = true
            val active = signed(full(3, 11))
            fixture.reply(upstreamPath, active)
            assertSafeRecovery(first.getCatalog(refresh = true).getOrThrow())
            assertNull(upstream.bytes)
            assertNull(proof.bytes)
            assertEquals(2, open().getCatalog().getOrThrow().version)

            proof.failWrite = false
            assertEquals(11L, first.getCatalog(refresh = true).getOrThrow().revision)
            val oldCache = requireNotNull(upstream.bytes)
            upstream.dropWrite = true
            val withdrawn = signed(full(3, 12, fileAdapter()))
            fixture.reply(upstreamPath, withdrawn)
            assertSafeRecovery(first.getCatalog(refresh = true).getOrThrow())
            assertTrue(withdrawn.contentEquals(requireNotNull(proof.bytes)))
            assertTrue(oldCache.contentEquals(requireNotNull(upstream.bytes)))
            val restarted = open()
            assertSafeRecovery(restarted.getCatalog().getOrThrow())
            fixture.reply(upstreamPath, active)
            assertSafeRecovery(restarted.getCatalog(refresh = true).getOrThrow())

            upstream.dropWrite = false
            fixture.reply(upstreamPath, withdrawn)
            val restored = restarted.getCatalog(refresh = true).getOrThrow()
            assertEquals(12L, restored.revision)
            assertEquals(listOf("mku-file"), restored.adapters.map { it.id })
        }
    }

    @Test
    fun `缺失和越界有效期不授予试点 到期后只保留文件和展示资料`() = runBlocking {
        withHttpsFixture { fixture ->
            val legacy = MemoryStore()
            val upstream = MemoryStore()
            val proof = MemoryStore()
            val clock = MutableClock(now)
            val feeds = fixture.feeds(codec, bundledWithFile, legacy, upstream, proof, clock)
            fixture.reply(legacyPath, signed(full(2, 101)))
            for (expiry in listOf(null, now.plusSeconds(8 * 86400))) {
                fixture.reply(upstreamPath, signed(full(3, 100, expiry = expiry)))
                val fallback = feeds.getCatalog(refresh = true).getOrThrow()
                assertEquals(2, fallback.version)
                assertEquals(SchoolCatalogRefreshIssue.INVALID_UPDATE, fallback.refreshIssue)
                assertNull(proof.bytes)
            }
            val expires = now.plusSeconds(60)
            val current = full(3, 2, adapter(3) + "," + legacyWebAdapter() + "," + fileAdapter(), expiry = expires)
            fixture.reply(upstreamPath, signed(current))
            val adopted = feeds.getCatalog(refresh = true).getOrThrow()
            val pinned = adopted.adapters.single { it.id == "mku-web" }
            assertNotNull(pinned.captureRecipe)
            val incompleteDelta = full(3, 3, rows = fileAdapter(), expiry = null).replace("\"schools\"", "\"baseRevision\":2,\"schools\"")
            fixture.reply(upstreamPath, signed(incompleteDelta))
            assertEquals(SchoolCatalogRefreshIssue.INVALID_UPDATE, feeds.getCatalog(refresh = true).getOrThrow().refreshIssue)

            clock.current = expires
            val expired = feeds.getCatalog().getOrThrow()
            assertTrue(expired.isStale)
            assertEquals(2L, expired.revision)
            assertTrue(expired.adapters.filter { it.mode == SchoolCatalogMode.WEB }.all {
                it.status == SchoolCatalogStatus.UNAVAILABLE && it.scriptPin == null && it.captureRecipe == null && it.loginUrl == null
            })
            assertEquals(SchoolCatalogStatus.TRIAL, expired.adapters.single { it.mode == SchoolCatalogMode.FILE }.status)
            assertEquals(101L, restoreCatalogCache(bundled, requireNotNull(legacy.bytes), codec).snapshot.revision)
            assertTrue(fixture.feeds(codec, bundledWithFile, legacy, upstream, proof, clock).getCatalog().getOrThrow().isStale)
            assertNull(fixture.scripts(feeds, testRsa).prepare(pinned, 1, 1))
            assertEquals(0, fixture.requestsTo(staticBundlePath("mku-test-1")))
        }
    }

    @Test
    fun `已到期的签名 V3 仍提交高水位 刷新和冷启均拒绝旧 pin`() = runBlocking {
        withHttpsFixture { fixture ->
            val clock = MutableClock(now)
            for (withdrawal in listOf(true, false)) {
                val cache = MemoryStore()
                val proof = MemoryStore()
                fun open() = fixture.feeds(codec, bundledWithFile, MemoryStore(), cache, proof, clock)
                val old = signed(full(3, 11, adapter(3) + "," + fileAdapter(), expiry = now.plusSeconds(300)))
                fixture.reply(upstreamPath, old)
                val feeds = open()
                val active = feeds.getCatalog(refresh = true).getOrThrow().adapters.single { it.id == "mku-web" }
                assertNotNull(active.scriptPin)

                val overlong = signed(full(3, 90, fileAdapter(), expiry = clock.current.plusSeconds(8 * 86400)))
                val badSignature = signed(full(3, 91, fileAdapter())).apply { this[40] = '!'.code.toByte() }
                val badScope = signed(full(3, 92).replace("mku-01.js/school", "other.js/school"))
                for (invalid in listOf(overlong, badSignature, badScope)) {
                    fixture.reply(upstreamPath, invalid)
                    val retained = feeds.getCatalog(refresh = true).getOrThrow()
                    assertEquals(11L, retained.revision)
                    assertEquals(active, retained.adapters.single { it.id == active.id })
                    assertTrue(old.contentEquals(requireNotNull(proof.bytes)))
                }

                val expiry = clock.current.minusSeconds(1)
                val rows = if (withdrawal) fileAdapter() else adapter(3) + "," + fileAdapter()
                val next = signed(full(3, 12, rows, expiry = expiry))
                fixture.reply(upstreamPath, next)
                val updated = feeds.getCatalog(refresh = true).getOrThrow()
                assertEquals(12L, updated.revision)
                assertTrue(updated.isStale)
                assertTrue(next.contentEquals(requireNotNull(proof.bytes)))
                assertEquals(SchoolCatalogStatus.TRIAL, updated.adapters.single { it.id == "mku-file" }.status)
                assertTrue(updated.adapters.none { it.scriptPin != null || it.captureRecipe != null })
                fixture.reply(upstreamPath, old)
                val cold = open()
                assertEquals(updated, cold.getCatalog().getOrThrow())
                for (client in listOf(feeds, cold, open())) {
                    val replayed = client.getCatalog(refresh = true).getOrThrow()
                    assertEquals(12L, replayed.revision)
                    assertEquals(SchoolCatalogRefreshIssue.INVALID_UPDATE, replayed.refreshIssue)
                    assertNull(fixture.scripts(client, testRsa).prepare(active, 1, 1))
                }
                assertEquals(0, fixture.requestsTo(staticBundlePath("mku-test-1")))
            }

            fixture.reply(upstreamPath, null)
            val legacy = fixture.feeds(codec, bundled, MemoryStore(), MemoryStore(), MemoryStore(), clock)
            fixture.reply(legacyPath, signed(full(2, 101, expiry = clock.current.plusSeconds(60))))
            assertEquals(101L, legacy.getCatalog(refresh = true).getOrThrow().revision)
            fixture.reply(legacyPath, signed(full(2, 102, expiry = clock.current.minusSeconds(1))))
            val rejected = legacy.getCatalog(refresh = true).getOrThrow()
            assertEquals(101L, rejected.revision)
            assertEquals(SchoolCatalogRefreshIssue.INVALID_UPDATE, rejected.refreshIssue)
        }
    }

    @Test
    fun `生产 V3 store 保留新旧 Android 中断文件 按已验签证据恢复而不续权旧修订`() = runBlocking {
        withHttpsFixture { fixture ->
            for (layout in listOf("new", "bak", "partial")) {
                val cachePath = fixture.dir.resolve("v3-$layout.json")
                val proofPath = fixture.dir.resolve("v3-head-$layout.json")
                val cacheSide = cachePath.resolveSibling("${cachePath.fileName}.$layout".replace(".partial", ".new"))
                val proofSide = proofPath.resolveSibling("${proofPath.fileName}.$layout".replace(".partial", ".new"))
                fun open() = fixture.feeds(codec, bundledWithFile, MemoryStore(),
                    UpstreamCatalogStore(cachePath.toFile(), CATALOG_CACHE_BYTES),
                    UpstreamCatalogStore(proofPath.toFile(), SCHOOL_CATALOG_MAX_BYTES),
                ) { preview() }
                Closeable {
                    check(fixture.dir.toRealPath() == fixture.dir) { "HTTPS 夹具目录已重定向" }
                    listOf(cachePath, proofPath, cacheSide, proofSide).forEach { Files.deleteIfExists(it) }
                }.use {
                    val eleven = signed(full(3, 11, adapter(3) + "," + fileAdapter()))
                    fixture.reply(upstreamPath, eleven)
                    assertNotNull(open().getCatalog(refresh = true).getOrThrow().adapters.first().captureRecipe)
                    val twelve = signed(full(3, 12, fileAdapter(), expiry = now.minusSeconds(1)))
                    val truncated = "{\"revision\":999999,\"updates\":[".toByteArray()
                    if (layout == "bak") {
                        Files.write(proofSide, eleven)
                        Files.write(proofPath, twelve)
                        Files.copy(cachePath, cacheSide)
                        Files.write(cachePath, truncated)
                    } else {
                        Files.write(proofSide, if (layout == "partial") truncated else twelve)
                        Files.write(cacheSide, truncated)
                    }
                    val preserved = listOf(cachePath, proofPath, cacheSide, proofSide).associateWith(Files::readAllBytes)
                    val cold = open()
                    assertSafeRecovery(cold.getCatalog().getOrThrow())
                    val replays = listOf(signed(full(3, 10)), eleven) +
                        if (layout == "partial") emptyList() else listOf(signed(full(3, 12)))
                    for (old in replays) {
                        fixture.reply(upstreamPath, old)
                        val rejected = cold.getCatalog(refresh = true).getOrThrow()
                        assertEquals(SchoolCatalogRefreshIssue.INVALID_UPDATE, rejected.refreshIssue)
                        assertSafeRecovery(rejected)
                        assertSafeRecovery(open().getCatalog().getOrThrow())
                    }
                    preserved.forEach { (path, bytes) -> assertTrue(bytes.contentEquals(Files.readAllBytes(path))) }
                    val revision = if (layout == "partial") 12L else 13L
                    val updated = signed(full(3, revision, fileAdapter()))
                    fixture.reply(upstreamPath, updated)
                    val recovered = cold.getCatalog(refresh = true).getOrThrow()
                    assertEquals(revision, recovered.revision)
                    assertEquals(listOf("mku-file"), recovered.adapters.map { it.id })
                    assertEquals(recovered, open().getCatalog().getOrThrow())
                    assertFalse(Files.exists(proofSide))
                    assertFalse(Files.exists(cacheSide))
                }
            }
        }
    }

    @Test
    fun `签名 V3 拒绝未知能力错误学校 scope origin 和请求路径`() {
        val valid = full(3, 1)
        val changes = listOf(
            "mku-timetable" to "other-timetable", "mku-result-selected" to "cug-result-term",
            "\"provider\":\"qiangzhi\"" to "\"provider\":\"zhengfang\"",
            "\"id\":\"mku-web\"" to "\"id\":\"other-web\"",
            "\"status\":\"trial\"" to "\"status\":\"pending\"",
            "mku-01.js/school" to "other.js/school",
            "\"origin\":\"https://jwgl.mku.edu.cn\"" to "\"origin\":\"https://jwgl.mku.edu.cn:444\"",
            "xskb_list.do\"}" to "xskb_list.do?x=1\"}",
            "\"method\":\"GET\"" to "\"method\":\"POST\"",
            "\"id\":\"courses\"" to "\"id\":\"terms\"",
        )
        for ((original, altered) in changes) {
            assertTrue(original in valid)
            assertThrows(Exception::class.java) { codec.decodeSigned(signed(valid.replace(original, altered)), 3) }
        }
    }

    @Test
    fun `同一签名在回环 TLS 可授权 CUG 生产来源和未刷新冷启仅保留 MKU`() = runBlocking {
        withHttpsFixture { fixture ->
            val cache = MemoryStore()
            val proof = MemoryStore()
            val mkuPath = staticBundlePath("mku-test-1")
            val cugPath = staticBundlePath("cug-test-1")
            val payload = readCatalogObject(full(3, 1).replace("0".repeat(64), fixtureDigest).toByteArray()).apply {
                getAsJsonArray("schools").add(JsonObject().apply {
                    addProperty("id", cugSchoolId)
                    addProperty("name", "地大夹具")
                })
                getAsJsonArray("adapters").add(readCatalogObject(cugAdapter().toByteArray()))
            }
            fixture.reply(upstreamPath, signed(payload.toString()))
            fixture.reply(mkuPath, signedBundle("mku-01.js", "mku-test-1", schoolId, "QIANGZHI"))
            fixture.reply(cugPath, signedBundle("cug-01.js", "cug-test-1", cugSchoolId, "ZF"))
            val local = fixture.feeds(codec, bundled, MemoryStore(), cache, proof)
            val served = local.getCatalog(refresh = true).getOrThrow()
            val cug = served.adapters.single { it.schoolId == cugSchoolId }
            val mku = served.adapters.single { it.id == "mku-web" }
            assertEquals("cug-test-1", fixture.scripts(local, testRsa).prepare(cug, 1, 1)?.releaseId)

            val cold = fixture.feeds(codec, bundled, MemoryStore(), cache, proof)
            assertNull(cold.getCatalog().getOrThrow().adapters.single { it.id == cug.id }.captureRecipe)
            assertNull(fixture.scripts(cold, testRsa).prepare(cug, 1, 1))
            assertEquals(mku, cold.getCatalog().getOrThrow().adapters.single { it.id == mku.id })
            assertEquals(cug, cold.getCatalog(refresh = true).getOrThrow().adapters.single { it.id == cug.id })
            assertEquals("cug-test-1", fixture.scripts(cold, testRsa).prepare(cug, 1, 1)?.releaseId)

            val cugReads = fixture.requestsTo(cugPath)
            assertNull(fixture.scripts(cold, testRsa, fixture.ipOrigin).prepare(cug, 1, 1))

            // 同一 HTTPS 服务器和签名信根。保留官方主机名，测试 DNS 将实际连接限定到回环。
            val production = fixture.feeds(codec, bundled, MemoryStore(), cache, proof, backend = fixture.productionOrigin)
            assertNull(production.getCatalog().getOrThrow().adapters.single { it.id == cug.id }.scriptPin)
            val productionRefresh = production.getCatalog(refresh = true).getOrThrow()
            assertEquals(1L, productionRefresh.revision)
            assertNull(productionRefresh.refreshIssue)
            assertEquals(SchoolCatalogStatus.UNAVAILABLE, productionRefresh.adapters.single { it.id == cug.id }.status)
            assertNull(productionRefresh.adapters.single { it.id == cug.id }.captureRecipe)
            assertEquals(mku, productionRefresh.adapters.single { it.id == mku.id })
            val source = fixture.scripts(production, testRsa, fixture.productionOrigin)
            assertNull(source.prepare(cug, 1, 1))
            assertEquals("mku-test-1", source.prepare(mku, 1, 1)?.releaseId)
            assertEquals(cugReads, fixture.requestsTo(cugPath))
        }
    }

    @Test
    fun `真实 CLI 制品经静态 HTTPS 切换 回滚和撤回并支持冷启`() = runBlocking {
        val location = System.getenv("DAWN_UPSTREAM_RELEASE_QA")
        assumeTrue("需提供 release.test.cjs 生成的验收目录", !location.isNullOrBlank())
        val qa = Path.of(requireNotNull(location))
        val stage = qa.resolve("one")
        val publicKey = Files.readString(qa.resolve("public.pem"))
        val artifactCodec = SchoolCatalogCodec(publicKey)
        val rsa = ScriptRsaSignature(publicKey)
        withHttpsFixture { fixture ->
            val v2Path = fixture.dir.resolve("legacy.json")
            val cachePath = fixture.dir.resolve("upstream.json")
            val proofPath = fixture.dir.resolve("upstream-head.json")
            fun open() = fixture.feeds(artifactCodec, bundled, DiskStore(v2Path), DiskStore(cachePath),
                DiskStore(proofPath), Clock.systemUTC())
            val feeds = open()
            val source = fixture.scripts(feeds, rsa)
            Closeable {
                check(fixture.dir.toRealPath() == fixture.dir) { "HTTPS 夹具目录已重定向" }
                listOf(v2Path, cachePath, proofPath).forEach { Files.deleteIfExists(it) }
            }.use {
                val firstPath = staticBundlePath("mku-test-1")
                val secondPath = staticBundlePath("mku-test-2")
                val firstBundle = Files.readAllBytes(stage.resolve(firstPath.removePrefix("/")))
                for (path in listOf(firstPath, secondPath, staticBundlePath("cug-test-1"))) {
                    fixture.reply(path, Files.readAllBytes(stage.resolve(path.removePrefix("/"))))
                }
                // 新旧静态包同时可读。目录切换前旧 pin 仍可核对。
                fixture.reply(upstreamPath, Files.readAllBytes(qa.resolve("upstream-revision-1.json")))
                val revision1 = feeds.getCatalog(refresh = true).getOrThrow()
                assertEquals(1L, revision1.revision)
                assertEquals(3, revision1.adapters.count { it.captureRecipe != null })
                val firstMku = revision1.adapters.single { it.id == "mku-web" }
                val oldClient = open()
                val oldSource = fixture.scripts(oldClient, rsa)
                assertEquals(revision1.withInactiveCugFixtures(), oldClient.getCatalog().getOrThrow())
                for (adapter in revision1.adapters.filter { it.captureRecipe != null }) {
                    val candidate = requireNotNull(source.prepare(adapter, 1, 1))
                    assertEquals(adapter.scriptPin?.releaseId, candidate.releaseId)
                    assertEquals(adapter.scriptPin?.sha256, hashSha256(candidate.content))
                    assertTrue(candidate.dependencyContents.isEmpty())
                }
                assertEquals("mku-test-1", source.prepare(firstMku, 1, 1)?.releaseId)

                fixture.redirect(firstPath, secondPath)
                assertNull(source.prepare(firstMku, 1, 1))
                assertEquals(0, fixture.requestsTo(secondPath))
                for (name in listOf("signed-extra-dependency.json", "invalid-bundle-signature.json")) {
                    fixture.reply(firstPath, Files.readAllBytes(qa.resolve(name)))
                    assertNull(source.prepare(firstMku, 1, 1))
                }
                fixture.reply(firstPath, Files.readAllBytes(stage.resolve(secondPath.removePrefix("/"))))
                assertNull(source.prepare(firstMku, 1, 1))
                fixture.reply(firstPath, firstBundle)
                assertNull(source.prepare(firstMku, 0, 1))

                fixture.reply(upstreamPath, Files.readAllBytes(qa.resolve("upstream-revision-2.json")))
                val revision2 = feeds.getCatalog(refresh = true).getOrThrow()
                assertEquals(2L, revision2.revision)
                assertEquals("mku-test-1", oldSource.prepare(firstMku, 1, 1)?.releaseId)
                assertNull(source.prepare(firstMku, 1, 1))
                val secondMku = revision2.adapters.single { it.id == "mku-web" }
                assertEquals("mku-test-2", source.prepare(secondMku, 1, 1)?.releaseId)

                fixture.reply(upstreamPath, Files.readAllBytes(qa.resolve("upstream-revision-3.json")))
                val revision3 = open().getCatalog(refresh = true).getOrThrow()
                assertEquals(3L, revision3.revision)
                assertEquals("mku-test-1", fixture.scripts(open(), rsa).prepare(firstMku, 1, 1)?.releaseId)

                val revokingClient = open()
                val storedParsers = ScriptReleaseCache(fixture.dir.resolve("catalog-parser-cache").toFile())
                val cachedSource = fixture.scripts(revokingClient, rsa, cache = storedParsers)
                val good = requireNotNull(cachedSource.prepare(firstMku, 1, 1))
                cachedSource.finishTrial(firstMku, good, successful = true)
                val beforeReuse = fixture.requestsTo(firstPath)
                val fromCache = requireNotNull(cachedSource.prepare(firstMku, 1, 1, cachedOnly = true))
                assertEquals(good.releaseId, fromCache.releaseId)
                assertFalse(fromCache.pendingActivation)
                assertTrue(cachedSource.stillAuthorized(firstMku, fromCache))
                assertFalse(cachedSource.stillAuthorized(firstMku, fromCache.copy(sha256 = "0".repeat(64))))
                assertEquals(beforeReuse, fixture.requestsTo(firstPath))

                fixture.reply(upstreamPath, Files.readAllBytes(stage.resolve(upstreamPath.removePrefix("/"))))
                val revision4 = revokingClient.getCatalog(refresh = true).getOrThrow()
                assertEquals(4L, revision4.revision)
                val retired = revision4.adapters.single { it.id == "mku-web" }
                assertEquals(SchoolCatalogStatus.UNAVAILABLE, retired.status)
                assertNull(retired.loginUrl)
                assertTrue(retired.captureOrigins.isEmpty())
                assertNull(retired.captureRecipe)
                assertNull(retired.scriptPin)
                assertFalse(cachedSource.stillAuthorized(firstMku, fromCache))
                assertNull(cachedSource.prepare(firstMku, 1, 1, cachedOnly = true))

                val oldBundleReads = fixture.requestsTo(firstPath)
                val cold = open()
                assertEquals(revision4.withInactiveCugFixtures(), cold.getCatalog().getOrThrow())
                assertNull(fixture.scripts(cold, rsa).prepare(firstMku, 1, 1))
                assertNull(fixture.scripts(cold, rsa).prepare(retired, 1, 1))
                fixture.reply(upstreamPath, Files.readAllBytes(qa.resolve("upstream-revision-1.json")))
                assertEquals(4L, cold.getCatalog(refresh = true).getOrThrow().revision)
                assertEquals(oldBundleReads, fixture.requestsTo(firstPath))
                assertEquals(0, fixture.registryRequests())
            }

            // 实际上游合并稿也用同一 TLS、RSA 和 Android 目录解析链验收。
            val combined = qa.resolve("with-source-candidates").resolve(upstreamPath.removePrefix("/"))
            if (Files.isRegularFile(combined)) {
                fixture.reply(upstreamPath, Files.readAllBytes(combined))
                val draftFeeds = fixture.feeds(artifactCodec, bundled, MemoryStore(), MemoryStore(), MemoryStore(), Clock.systemUTC())
                val draft = draftFeeds.getCatalog(refresh = true).getOrThrow()
                assertEquals(3, draft.version)
                assertTrue(draft.schools.size > 8)
                assertTrue(draft.adapters.size > 17)
                assertEquals(1, draft.adapters.count { it.captureRecipe != null })
            }
        }
    }

    private fun assertSafeRecovery(snapshot: SchoolCatalogSnapshot) {
        assertEquals(3, snapshot.version)
        assertTrue(snapshot.adapters.any { it.id == "mku-file" && it.status == SchoolCatalogStatus.TRIAL })
        assertTrue(snapshot.adapters.any { it.id == "display-only" && it.status == SchoolCatalogStatus.PENDING })
        assertTrue(snapshot.adapters.filter { it.mode == SchoolCatalogMode.WEB }.all {
            it.scriptPin == null && it.captureRecipe == null && it.loginUrl == null && it.captureOrigins.isEmpty()
        })
    }

    private class MemoryStore : CatalogEnvelopeStore {
        var bytes: ByteArray? = null
        var failWrite = false
        var dropWrite = false
        override fun read(): ByteArray? = bytes
        override fun write(bytes: ByteArray) {
            if (failWrite) throw IOException("测试拒绝写入")
            if (!dropWrite) this.bytes = bytes
        }
    }

    private class DiskStore(private val path: Path) : CatalogEnvelopeStore {
        override fun read(): ByteArray? = if (Files.isRegularFile(path)) Files.readAllBytes(path) else null
        override fun write(bytes: ByteArray) { Files.write(path, bytes) }
    }

    private class MutableClock(var current: Instant) : Clock() {
        override fun instant(): Instant = current
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = fixed(current, zone)
    }

    private class Fixture(val server: HttpsServer, val client: OkHttpClient, val dir: Path) {
        private data class Reply(val bytes: ByteArray? = null, val redirect: String? = null)
        private val responses = mutableMapOf<String, Reply>()
        private val requests = mutableListOf<HttpUrl>()
        private val base = "https://localhost:${server.address.port}/".toHttpUrl()
        val ipOrigin: HttpUrl = base.newBuilder().host("127.0.0.1").build()
        val productionOrigin: HttpUrl = base.newBuilder().host(productionFixtureHost).build()

        init {
            server.createContext("/") { exchange ->
                val reply = synchronized(this) {
                    requests.add(requireNotNull(base.resolve(exchange.requestURI.toString())))
                    responses[exchange.requestURI.path]
                }
                try {
                    val redirect = reply?.redirect
                    val bytes = reply?.bytes
                    if (redirect != null) exchange.responseHeaders.set("Location", redirect)
                    val status = if (redirect != null) 302 else if (bytes == null) 404 else 200
                    exchange.sendResponseHeaders(status, bytes?.size?.toLong() ?: -1)
                    bytes?.let { exchange.responseBody.write(it) }
                } finally {
                    exchange.close()
                }
            }
            server.start()
        }

        @Synchronized fun reply(path: String, bytes: ByteArray?) {
            if (bytes == null) responses.remove(path) else responses[path] = Reply(bytes = bytes)
        }

        @Synchronized fun redirect(path: String, destination: String) {
            responses[path] = Reply(redirect = destination)
        }

        @Synchronized fun lastQuery(path: String) = requests.last { it.encodedPath == path }.query

        @Synchronized fun requestsTo(path: String) = requests.count { it.encodedPath == path }
        @Synchronized fun registryRequests() = requests.count { it.encodedPath.startsWith("/api/v1/") }

        fun feeds(
            codec: SchoolCatalogCodec,
            bundled: SchoolCatalogSnapshot,
            legacy: CatalogEnvelopeStore,
            upstream: CatalogEnvelopeStore,
            proof: CatalogEnvelopeStore,
            clock: Clock = Clock.fixed(now, ZoneOffset.UTC),
            backend: HttpUrl = base,
            preview: () -> SchoolCatalogSnapshot? = { null },
        ) = SchoolCatalogFeeds(
            codec, requireNotNull(backend.resolve("/scripts/school-directory/")), client, bundled, legacy, upstream,
            proof, clock, preview,
        )

        fun scripts(
            feeds: SchoolCatalogFeeds,
            rsa: ScriptRsaSignature,
            backend: HttpUrl = base,
            cache: ScriptReleaseCache? = null,
        ) = StaticCatalogScriptSource(feeds, backend, client, rsa, cache)
    }

    /** JDK keytool 产生一次性 localhost 证书，无需 Android 库或系统信任修改。 */
    private suspend fun withHttpsFixture(block: suspend (Fixture) -> Unit) {
        val workspace = generateSequence(Path.of("").toAbsolutePath()) { it.parent }
            .first { Files.isRegularFile(it.resolve("settings.gradle.kts")) }.toRealPath()
        val root = workspace.resolve(".codex_tmp")
        check(Files.createDirectories(root).toRealPath() == root) { "HTTPS 夹具的临时根已重定向" }
        val temp = Files.createTempDirectory(root, "school-upstream-b-tls-")
        // use 将清理错误附在主体异常上，保留断言失败和协程取消的原始证据。
        Closeable {
            check(temp.parent == root && temp.toRealPath() == temp) { "HTTPS 夹具目录已离开临时根" }
            deleteFixtureTree(temp)
        }.use {
            val pkcs = temp.resolve("localhost.p12")
            val password = "dawn-test-only"
            val executable = if (System.getProperty("os.name").orEmpty().startsWith("Windows")) "keytool.exe" else "keytool"
            val keytool = Path.of(System.getProperty("java.home"), "bin", executable)
            val process = ProcessBuilder(keytool.toString(), "-genkeypair", "-keyalg", "RSA", "-keysize", "2048",
                "-alias", "localhost", "-dname", "CN=localhost", "-ext",
                "SAN=dns:localhost,dns:$productionFixtureHost,ip:127.0.0.1", "-validity", "2",
                "-storetype", "PKCS12", "-keystore", pkcs.toString(), "-storepass", password)
                .redirectErrorStream(true).start()
            process.inputStream.use { it.readBytes() }
            assertEquals("临时 HTTPS 证书生成失败", 0, process.waitFor())
            val store = KeyStore.getInstance("PKCS12")
            Files.newInputStream(pkcs).use { store.load(it, password.toCharArray()) }
            val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            managers.init(store, password.toCharArray())
            val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            trust.init(store)
            val tls = SSLContext.getInstance("TLS")
            tls.init(managers.keyManagers, trust.trustManagers, null)
            val server = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            server.httpsConfigurator = HttpsConfigurator(tls)
            val client = OkHttpClient.Builder().sslSocketFactory(tls.socketFactory, trust.trustManagers.single() as X509TrustManager)
                .proxy(Proxy.NO_PROXY)
                .dns(object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> {
                        check(hostname in setOf("localhost", "127.0.0.1", productionFixtureHost))
                        return listOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
                    }
                })
                .followRedirects(false).followSslRedirects(false).build()
            Closeable {
                server.stop(0)
                client.connectionPool.evictAll()
            }.use {
                block(Fixture(server, client, temp))
            }
        }
    }

    /** 只遍历已确认的夹具子目录。符号链接作为单个条目移除，重定向目录保留以便排查。 */
    private fun deleteFixtureTree(path: Path) {
        if (Files.isDirectory(path, NOFOLLOW_LINKS)) {
            check(path.toRealPath() == path) { "HTTPS 夹具的子目录已重定向：$path" }
            Files.newDirectoryStream(path).use { entries -> entries.forEach(::deleteFixtureTree) }
        }
        Files.deleteIfExists(path)
    }

    private companion object {
        const val legacyPath = "/scripts/school-directory/directory.json"
        const val upstreamPath = "/scripts/school-directory/upstream-v1.json"
        const val schoolId = "minnan-university-of-science-and-technology"
        const val cugSchoolId = "china-university-of-geosciences-wuhan"
        const val productionFixtureHost = "yyh163.xyz"
        const val fixtureScript = "function scheduleHtmlParser() { return []; }"
        val fixtureDigest = hashSha256(fixtureScript)
        val now: Instant = Instant.parse("2030-04-01T00:00:00Z")
        val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val publicKey: String = Base64.getEncoder().encodeToString(keys.public.encoded)
        val codec = SchoolCatalogCodec(publicKey)
        val testRsa = ScriptRsaSignature(publicKey)
        val bundled = codec.decodeBundled(full(2, 100).toByteArray())
        val bundledWithFile = codec.decodeBundled(full(2, 100, adapter(2) + "," + fileAdapter()).toByteArray())

        fun preview() = codec.decodeBundled(full(2, 888, adapter(2).replace("mku-web", "display-only")
            .replace("\"trial\"", "\"pending\"") + "," + adapter(2).replace("原条目", "重名预览")).toByteArray())

        fun full(version: Int, revision: Long, rows: String = adapter(version),
            expiry: Instant? = if (version == 3) now.plusSeconds(86400) else null,
        ): String {
            val lifetime = if (expiry == null) "" else ",\"expiresAt\":\"$expiry\""
            return """{"version":$version,"revision":$revision,"schools":[{"id":"$schoolId","name":"示例学院"}],"adapters":[$rows]$lifetime}"""
        }

        fun staticBundlePath(id: String) = "/scripts/school-directory/releases/$id/bundle.json"

        fun fileAdapter() = """{"id":"mku-file","schoolId":"$schoolId","name":"离线文件","studentType":"undergraduate","provider":"qiangzhi","mode":"file","status":"trial"}"""

        fun legacyWebAdapter() = adapter(2).replace("mku-web", "mku-legacy-web")

        fun adapter(version: Int): String {
            val origin = "https://jwgl.mku.edu.cn"
            val base = """{"id":"mku-web","schoolId":"$schoolId","name":"原条目","studentType":"undergraduate","provider":"qiangzhi","mode":"web","status":"trial","loginUrl":"$origin/","loginOrigins":["$origin"],"captureOrigins":["$origin"],"capturePathPrefixes":["/jsxsd"]"""
            if (version == 2) return "$base}"
            return base + ""","scriptKey":"parser/parsers/mku-01.js/school/$schoolId","releaseId":"mku-test-1","sha256":"${"0".repeat(64)}","captureRecipe":{"kind":"mku-timetable","origin":"$origin","termEvidence":"mku-result-selected","requests":[{"id":"terms","method":"GET","path":"/jsxsd/xskb/xskb_list.do"},{"id":"courses","method":"GET","path":"/jsxsd/xskb/xskb_list.do"}]}}"""
        }

        fun cugAdapter() = """{"id":"cug-nanwangshan-ug","schoolId":"$cugSchoolId","name":"地大夹具","studentType":"undergraduate","provider":"zhengfang","mode":"web","status":"trial","loginUrl":"https://i.cug.edu.cn/","loginOrigins":["https://i.cug.edu.cn"],"captureOrigins":["https://jwgl.cug.edu.cn"],"capturePathPrefixes":["/jwglxt"],"scriptKey":"parser/parsers/cug-01.js/school/$cugSchoolId","releaseId":"cug-test-1","sha256":"$fixtureDigest","captureRecipe":{"kind":"cug-undergrad","origin":"https://jwgl.cug.edu.cn","termEvidence":"cug-result-term","requests":[{"id":"terms","method":"GET","path":"/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html"},{"id":"courses","method":"POST","path":"/jwglxt/kbcx/xskbcx_cxXsgrkb.html"}]}}"""

        fun signedBundle(name: String, release: String, scope: String, system: String): ByteArray {
            // 发布协议按键排序，测试向量以排序后的字段直接构造签名字节。
            val bundle = JsonObject().apply {
                addProperty("category", "parsers")
                add("dependencies", JsonArray())
                addProperty("name", name)
                addProperty("parserApiVersion", 1)
                addProperty("releaseId", release)
                addProperty("runnerContractVersion", 1)
                addProperty("schoolSystemType", system)
                addProperty("scopeId", scope)
                addProperty("scopeKind", "school")
                add("script", JsonObject().apply {
                    addProperty("alg", "rsa-sha256")
                    addProperty("content", fixtureScript)
                    addProperty("sha256", fixtureDigest)
                    addProperty("signature", rsaProof(fixtureScript.toByteArray()))
                })
                addProperty("scriptKey", "parser/parsers/$name/school/$scope")
                addProperty("targetType", "parser")
                addProperty("version", 1)
            }
            val proof = rsaProof(bundle.toString().toByteArray())
            bundle.addProperty("bundleAlg", "rsa-sha256")
            bundle.addProperty("bundleSignature", proof)
            return bundle.toString().toByteArray()
        }

        fun signed(raw: String): ByteArray {
            val bytes = raw.toByteArray()
            return JsonObject().apply {
                addProperty("alg", "rsa-sha256")
                addProperty("payload", Base64.getEncoder().encodeToString(bytes))
                addProperty("signature", rsaProof(bytes))
            }.toString().toByteArray()
        }

        fun rsaProof(bytes: ByteArray): String = Base64.getEncoder().encodeToString(Signature.getInstance("SHA256withRSA").run {
            initSign(keys.private)
            update(bytes)
            sign()
        })
    }
}
