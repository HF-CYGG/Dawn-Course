package com.dawncourse.core.data.repository

import com.dawncourse.core.domain.model.SchoolCatalogMode
import com.dawncourse.core.domain.model.SchoolCatalogRefreshIssue
import com.dawncourse.core.domain.model.SchoolCatalogSource
import com.dawncourse.core.domain.model.SchoolCatalogStatus
import com.google.gson.JsonObject
import com.google.gson.JsonArray
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.time.Instant
import java.util.Base64

/** 以临时 RSA 密钥覆盖原字节验签、旧版兼容及增量缓存重放。 */
class SchoolCatalogCodecTest {
    @Test
    fun `APK v1 入口仍保留学校与 HTTPS 来源`() {
        val parsed = codec.decodeBundled("""
            {"version":1,"schools":[{
              "id":"sample","name":"示例学院","aliases":["示例"],"system":"正方",
              "loginUrl":"https://school.example.edu/login","evidenceUrl":"https://school.example.edu/help",
              "entryCheckedOn":"2026-12-14","parserStatus":"pending"
            }]}
        """.trimIndent().toByteArray())
        assertEquals(1, parsed.version)
        assertEquals(0L, parsed.revision)
        assertEquals(SchoolCatalogSource.BUNDLED, parsed.source)
        assertEquals(SchoolCatalogStatus.PENDING, parsed.adapters.single().status)
        assertEquals(listOf("https://school.example.edu"), parsed.adapters.single().captureOrigins)
    }

    @Test
    fun `只按签过的 UTF8 原始字节验签 且重启不接受改写缓存`() {
        val bundled = codec.decodeBundled(full(1).toByteArray())
        val first = signed(full(2))
        val second = signed(delta(3, 2, "unavailable"))
        val replayed = restoreCatalogCache(bundled, cacheBytes(0, first, second), codec)
        assertEquals(3L, replayed.snapshot.revision)
        assertEquals(SchoolCatalogStatus.UNAVAILABLE, replayed.snapshot.adapters.single().status)

        val altered = parseEnvelope(second).apply {
            addProperty("payload", base64(delta(3, 2, "trial").toByteArray()))
        }.toString().toByteArray()
        val recovered = restoreCatalogCache(bundled, cacheBytes(999, first, altered), codec)
        assertEquals(SchoolCatalogRefreshIssue.CACHE_UNAVAILABLE, recovered.snapshot.refreshIssue)
        assertEquals(2L, recovered.minimumFullRevision)
        assertEquals(SchoolCatalogStatus.UNAVAILABLE, recovered.snapshot.adapters.single().status)
        assertThrows(InvalidCatalogSignature::class.java) { codec.decodeSigned(full(4).toByteArray()) }
        val withoutPadding = parseEnvelope(first).apply {
            addProperty("signature", get("signature").asString.trimEnd('='))
        }
        assertThrows(InvalidCatalogSignature::class.java) { codec.decodeSigned(withoutPadding.toString().toByteArray()) }
        assertThrows(Exception::class.java) { codec.decodeSigned(signed(byteArrayOf(0xC0.toByte(), 0xAF.toByte()))) }
    }

    @Test
    fun `较新 APK 仍重放独立签名链并补入包内新增文件入口`() {
        val bundled = codec.decodeBundled(full(9, adapter() + "," + fileAdapter()).toByteArray())
        val first = signed(full(2))
        val disable = signed(delta(3, 2, "unavailable"))
        val restored = restoreCatalogCache(bundled, cacheBytes(1, first, disable), codec)
        val visible = catalogWithBundledFiles(restored.snapshot, bundled)
        assertEquals(3L, visible.revision)
        assertEquals(SchoolCatalogSource.SIGNED_CACHE, visible.source)
        assertEquals(SchoolCatalogStatus.UNAVAILABLE, visible.adapters.first { it.id == "sample-web" }.status)
        assertEquals(SchoolCatalogMode.FILE, visible.adapters.first { it.id == "sample-file" }.mode)

        val broken = restoreCatalogCache(bundled, cacheBytes(9, first, disable, byteArrayOf()), codec)
        assertEquals(SchoolCatalogRefreshIssue.CACHE_UNAVAILABLE, broken.snapshot.refreshIssue)
        assertEquals(3L, broken.minimumFullRevision)
        assertEquals(SchoolCatalogStatus.UNAVAILABLE, broken.snapshot.adapters.first { it.id == "sample-web" }.status)
        assertEquals(SchoolCatalogStatus.TRIAL, broken.snapshot.adapters.first { it.id == "sample-file" }.status)
    }

    @Test
    fun `远端全量省略 baseRevision 且过期时间必须是完整 UTC 时间戳`() {
        val full = full(2).trimEnd().removeSuffix("}")
        for (suffix in listOf(
            ""","baseRevision":null}""",
            ""","expiresAt":null}""",
            ""","expiresAt":"2100-01-01"}""",
            ""","expiresAt":"2100-01-01T00:00:00+08:00"}""",
        )) {
            assertThrows(IllegalArgumentException::class.java) { codec.decodeSigned(signed(full + suffix)) }
        }
        val expiry = ""","expiresAt":"2100-01-01T00:00:00.123456789+00:00"}"""
        assertEquals(Instant.parse("2100-01-01T00:00:00.123456789Z"), codec.decodeSigned(signed(full + expiry)).snapshot.expiresAt)
    }

    @Test
    fun `增量保留旧条目并拒绝错误基线 重复修订和引用错误`() {
        val base = codec.decodeBundled(full(2).toByteArray())
        val next = applyCatalogUpdate(base, codec.decodeSigned(signed(delta(3, 2, "unavailable"))))
        assertEquals(base.schools, next.schools)
        assertEquals(SchoolCatalogStatus.UNAVAILABLE, next.adapters.single().status)
        assertEquals(Instant.parse("2100-01-01T00:00:00Z"), next.expiresAt)
        assertThrows(IllegalArgumentException::class.java) {
            applyCatalogUpdate(next, codec.decodeSigned(signed(full(2))))
        }
        assertThrows(IllegalArgumentException::class.java) {
            applyCatalogUpdate(base, codec.decodeSigned(signed(delta(3, 1, "trial"))))
        }
        assertThrows(IllegalArgumentException::class.java) {
            applyCatalogUpdate(base, codec.decodeSigned(signed(delta(3, 2, "trial").replace("\"sample\"", "\"missing\""))))
        }
    }

    @Test
    fun `脚本 pin 三项同在 且 HTTP 仅可出现在文件入口`() {
        val required = ""","scriptKey":"parser/parsers/demo.js/school/sample","releaseId":"rel_123","sha256":"${"0".repeat(64)}" """
        val complete = codec.decodeSigned(signed(full(2, adapter(pin = required)))).snapshot.adapters.single()
        assertNotNull(complete.scriptPin)
        assertThrows(IllegalArgumentException::class.java) {
            codec.decodeSigned(signed(full(3, adapter(pin = ""","scriptKey":"demo" """))))
        }
        val webHttp = full(4).replace("https://school.example.edu/login", "http://school.example.edu/login")
        assertThrows(IllegalArgumentException::class.java) { codec.decodeSigned(signed(webHttp)) }
        val file = adapter().replace("\"web\"", "\"file\"").replace("https://school.example.edu/login", "http://school.example.edu/login")
            .replace("[\"https://school.example.edu\"]", "[]")
        val entry = codec.decodeSigned(signed(full(5, file))).snapshot.adapters.single()
        assertEquals(SchoolCatalogMode.FILE, entry.mode)
        assertTrue(entry.captureOrigins.isEmpty())
    }

    @Test
    fun `来源列表兼容旧目录且两个仓库可以对应同一个入口 pin`() {
        val onlyPrimary = ""","sourceRepository":"Mutx163/qingyu_warehouse","sourceRevision":"${"a".repeat(40)}" """
        val dualSources = ""","sourceRepositories":["Mutx163/qingyu_warehouse","ShiGuangSchedule/shiguang_warehouse"] """
        val pin = ""","scriptKey":"parser/parsers/demo.js/school/sample","releaseId":"rel_123","sha256":"${"0".repeat(64)}" """
        val old = codec.decodeSigned(signed(full(2, adapter(pin = pin)))).snapshot.adapters.single()
        val single = codec.decodeSigned(signed(full(3, adapter(pin = pin + onlyPrimary)))).snapshot.adapters.single()
        val dual = codec.decodeSigned(signed(full(4, adapter(pin = pin + onlyPrimary + dualSources)))).snapshot.adapters.single()
        assertTrue(old.sourceRepositories.isEmpty())
        assertEquals(listOf("Mutx163/qingyu_warehouse"), single.sourceRepositories)
        assertEquals(listOf("Mutx163/qingyu_warehouse", "ShiGuangSchedule/shiguang_warehouse"), dual.sourceRepositories)
        assertEquals(old.scriptPin, dual.scriptPin)
        assertEquals(old.captureOrigins, dual.captureOrigins)
    }

    private fun full(revision: Long, adapter: String = adapter()): String = """
        {
          "version": 2, "revision": $revision,
          "schools": [{"name":"示例学院","aliases":["示例"],"id":"sample"}],
          "adapters": [$adapter]
        }
    """.trimIndent() + "\n"

    private fun delta(revision: Long, base: Long, status: String): String = """
        {"version":2,"revision":$revision,"baseRevision":$base,"schools":[],
        "adapters":[${adapter(status)}],"expiresAt":"2100-01-01T00:00:00Z"}
    """.trimIndent()

    private fun adapter(status: String = "trial", pin: String = ""): String = """
        {"id":"sample-web","schoolId":"sample","name":"学生课表","mode":"web","status":"$status",
        "studentType":"undergraduate","campus":null,"provider":"zhengfang","loginUrl":"https://school.example.edu/login",
        "loginOrigins":["https://school.example.edu"],"captureOrigins":["https://school.example.edu"]$pin}
    """.trimIndent()

    private fun fileAdapter(): String =
        adapter().replace("\"sample-web\"", "\"sample-file\"").replace("\"web\"", "\"file\"")
            .replace("[\"https://school.example.edu\"]", "[]")

    private fun cacheBytes(outerRevision: Long, vararg envelopes: ByteArray): ByteArray = JsonObject().apply {
        addProperty("revision", outerRevision)
        add("updates", JsonArray().apply { envelopes.forEach { add(it.decodeToString()) } })
    }.toString().toByteArray()

    private fun signed(raw: String): ByteArray = signed(raw.toByteArray(Charsets.UTF_8))

    private fun signed(raw: ByteArray): ByteArray {
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(keys.private)
            update(raw)
            sign()
        }
        return JsonObject().apply {
            addProperty("alg", "rsa-sha256")
            addProperty("payload", base64(raw))
            addProperty("signature", base64(signature))
        }.toString().toByteArray(Charsets.UTF_8)
    }

    private fun parseEnvelope(raw: ByteArray) = JsonParser.parseString(raw.decodeToString()).asJsonObject
    private fun base64(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)

    private companion object {
        val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val codec = SchoolCatalogCodec(Base64.getEncoder().encodeToString(keys.public.encoded))
    }
}
