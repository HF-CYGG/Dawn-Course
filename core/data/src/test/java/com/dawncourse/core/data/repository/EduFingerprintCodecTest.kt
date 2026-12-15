package com.dawncourse.core.data.repository

import com.dawncourse.core.domain.model.EduFingerprintV1
import com.google.gson.JsonObject
import java.io.File
import java.security.KeyPairGenerator
import java.security.Signature
import java.time.Instant
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EduFingerprintCodecTest {
    @Test
    fun bundledRulesAndFixedProbesMatch() {
        val rules = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "app/src/main/assets/edu_fingerprints.json") }.first { it.isFile }
        val catalog = codec.decodeBundled(rules.readBytes(), null)
        val decoded = catalog.systems.flatMap { it.variants }.flatMap { it.signals }.map { it.probe }.toSet()
        assertEquals(EduFingerprintV1.probes.toSet(), decoded)
    }

    @Test
    fun signedCatalogUsesOriginalBytesAndFiltersUnregisteredProbes() {
        val raw = catalog(2).toByteArray()
        val sealed = signed(raw)
        val verified = codec.decodeSigned(sealed.bytes())
        assertTrue(verified.payload.contentEquals(raw))
        assertEquals(listOf("zf.kbgrid"), verified.catalog.systems.single().variants.single().signals.map { it.probe.id })
        sealed.addProperty("payload", b64(raw + ' '.code.toByte()))
        assertTrue(runCatching { codec.decodeSigned(sealed.bytes()) }.isFailure)
        assertTrue(runCatching { codec.decodeSigned(signed(catalog(2, schema = 2).toByteArray()).bytes()) }.isFailure)
    }

    @Test
    fun expiredCacheFallsBackButRetainsRevisionFloor() {
        val bundled = codec.decodeBundled(catalog(1).toByteArray(), null)
        val expired = codec.decodeSigned(signed(catalog(4, expiry = "2026-01-01T00:00:00Z").toByteArray()).bytes())
        val older = codec.decodeSigned(signed(catalog(3).toByteArray()).bytes())
        val changedSameRevision = codec.decodeSigned(signed(catalog(4).toByteArray()).bytes())
        val newer = codec.decodeSigned(signed(catalog(5).toByteArray()).bytes())
        val now = Instant.parse("2026-12-15T00:00:00Z")
        assertEquals(bundled, expired.usableOver(bundled, now))
        assertNull(expired.usableOver(null, now))
        assertFalse(older.canReplace(expired, 1, now))
        assertFalse(changedSameRevision.canReplace(expired, 1, now))
        assertTrue(newer.canReplace(expired, 1, now))
        assertTrue(newer.canReplace(newer.copy(payload = newer.payload.copyOf()), 1, now))
        assertEquals(5, newer.usableOver(bundled, now)?.revision)
        val newerApk = bundled.copy(revision = 6)
        assertEquals(newerApk, newer.usableOver(newerApk, now))
    }

    @Test
    fun bundledSchoolDirectoryMatchesVerifiedAliasAndRejectsSuffixLookalikes() {
        val directory = """{"schemaVersion":1,"schools":[{"rootDomain":"fixture.edu.cn","schoolId":"directory-id",
            "name":"合成大学","aliases":["fixture-alias.edu.cn"],"sourceUrl":"https://fixture.edu.cn/about"}]}"""
        val rules = codec.decodeBundled(catalog(1).toByteArray(), directory.toByteArray())
        assertEquals("directory-id", rules.schoolFor("https://webvpn.fixture-alias.edu.cn/https/0123456789abcdef/jwglxt")?.id)
        assertEquals("合成大学", rules.schoolFor("https://jw.fixture.edu.cn/")?.name)
        assertEquals("edu:other.edu.cn", rules.schoolFor("https://jw.other.edu.cn/")?.id)
        assertNull(rules.schoolFor("https://jw.other.edu.cn/")?.name)
        assertNull(rules.schoolFor("https://fixture.edu.cn.example.test/"))
    }

    private fun catalog(revision: Int, schema: Int = 1, expiry: String = "2027-12-15T00:00:00Z"): String =
        """{"kind":"dawn-edu-fingerprints","schemaVersion":$schema,"revision":$revision,"expiresAt":"$expiry",
          "systems":[{"systemType":"ZF","displayName":"正方","isThreeMajor":true,"defaultParser":null,
            "variants":[{"id":"ZF:v9","isModified":false,"signals":[
              {"id":"zf.kbgrid","kind":"selector","value":"#kbgrid_table_0","weight":60,"strong":true},
              {"id":"zf.kbgrid","kind":"selector","value":"input[type=password]","weight":100,"strong":true},
              {"id":"not-installed","kind":"global","value":"document","weight":100,"strong":true}
            ]}]}],"schools":[]}"""

    private fun signed(raw: ByteArray): JsonObject {
        val proof = Signature.getInstance("SHA256withRSA").apply {
            initSign(keys.private)
            update(raw)
        }.sign()
        return JsonObject().apply {
            addProperty("alg", "rsa-sha256")
            addProperty("payload", b64(raw))
            addProperty("signature", b64(proof))
        }
    }

    private fun JsonObject.bytes() = toString().toByteArray()

    private companion object {
        val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        fun b64(value: ByteArray): String = Base64.getEncoder().encodeToString(value)
        val codec = EduFingerprintCodec(ScriptRsaSignature(b64(keys.public.encoded)))
    }
}
