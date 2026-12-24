package com.dawncourse.core.data.repository

import com.dawncourse.core.domain.model.RemoteScriptDescriptor
import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.SchoolCatalogMode
import com.dawncourse.core.domain.model.SchoolCatalogScriptPin
import com.dawncourse.core.domain.model.SchoolCatalogStatus
import com.dawncourse.core.domain.repository.ScriptFetchResult
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64

/** 公开向量由 Node crypto 用一次性 RSA 密钥签出，测试环境无需 Node、网络或私钥。 */
class ScriptReleaseProtocolTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `校级云修复只接受签名声明的同校同系统轨道`() {
        val manifest = checkNotNull(verifyCompact(document("manifest"), ScriptSignedDocument.MANIFEST))
        val bundle = checkNotNull(verifyCompact(document("bundle"), ScriptSignedDocument.BUNDLE))
        val repair = descriptor(manifest.getAsJsonArray("scripts")[0].asJsonObject)
        val school = repair.scopeId
        val system = repair.schoolSystemType
        assertTrue(isSchoolRepairDescriptor(repair, school, system))
        assertFalse(isSchoolRepairDescriptor(repair, "other-school", system))
        assertFalse(isSchoolRepairDescriptor(repair, school, "QIDI"))
        assertFalse(isSchoolRepairDescriptor(repair.copy(schoolIds = listOf(school, "other-school")), school, system))
        assertFalse(isSchoolRepairDescriptor(repair.copy(scriptKey = "different"), school, system))
        assertTrue(matchesSchoolParserTrack(bundle, repair.scriptKey, system))
        assertFalse(matchesSchoolParserTrack(bundle, repair.scriptKey, "QIDI"))
    }

    @Test
    fun `Node 紧凑 manifest 和 bundle 使用同一信任公钥验签且成功绑定 pin 发布轨道`() {
        val manifest = checkNotNull(verifyCompact(document("manifest"), ScriptSignedDocument.MANIFEST))
        val bundle = checkNotNull(verifyCompact(document("bundle"), ScriptSignedDocument.BUNDLE))
        val descriptor = descriptor(manifest.getAsJsonArray("scripts").get(0).asJsonObject)
        assertEquals("school:zf:示例学院", descriptor.scopeId)
        assertTrue(validPinnedBundleUrl(descriptor, listOf(origin)))
        assertTrue(matchesPinnedBundle(bundle, descriptor))
        val artifact = bundle.getAsJsonObject("script")
        val dependency = bundle.getAsJsonArray("dependencies").single().asJsonObject
        listOf(artifact, dependency).forEach { signed ->
            assertTrue(rsa.verify(
                signed.get("content").asString.toByteArray(Charsets.UTF_8),
                Base64.getDecoder().decode(signed.get("signature").asString),
            ))
        }
    }

    @Test
    fun `篡改 manifest 路径和 bundle 嵌套正文或重复键时拒绝`() {
        val manifest = document("manifest")
        manifest.getAsJsonArray("scripts").get(0).asJsonObject
            .addProperty("bundleUrl", "$origin/api/v1/scripts/releases/rel_other/bundle")
        assertNull(verify(manifest, ScriptSignedDocument.MANIFEST))

        val bundle = document("bundle")
        bundle.getAsJsonArray("dependencies").single().asJsonObject.addProperty("content", "// 篡改的依赖")
        assertNull(verify(bundle, ScriptSignedDocument.BUNDLE))
        val wrongAlgorithm = document("bundle").apply { addProperty("bundleAlg", "ed25519") }
        assertNull(verify(wrongAlgorithm, ScriptSignedDocument.BUNDLE))

        val duplicateRelease = document("bundle").toString().replaceFirst("{", "{\"releaseId\":\"rel_other\",")
        assertNull(verifyScriptDocument(duplicateRelease, ScriptSignedDocument.BUNDLE, rsa) {
            error("重复键应在选择任何签名字节前拒绝")
        })
    }

    @Test
    fun `历史 Android 对象空格和斜杠序列化仍经 RSA 验签`() {
        for ((fileKey, type, signatureKey) in listOf(
            Triple("manifest", ScriptSignedDocument.MANIFEST, "legacyManifestSignature"),
            Triple("bundle", ScriptSignedDocument.BUNDLE, "legacyBundleSignature"),
        )) {
            val incoming = document(fileKey).apply {
                addProperty(type.signature, fixture.get(signatureKey).asString)
            }
            assertNull(verifyCompact(incoming, type))
            assertNotNull(verify(incoming, type))
            incoming.addProperty("generatedAt", 0)
            assertNull(verify(incoming, type))
        }
    }

    @Test
    fun `bundle 作用域发布版本和兼容版本必须与签名描述一致且路径固定`() {
        val ref = descriptor(document("manifest").getAsJsonArray("scripts").get(0).asJsonObject)
        val bundle = checkNotNull(verifyCompact(document("bundle"), ScriptSignedDocument.BUNDLE))
        listOf(
            ref.copy(releaseId = "rel_other"),
            ref.copy(scopeId = "school:zf:其他"),
            ref.copy(scriptKey = ref.scriptKey + "/other"),
            ref.copy(parserApiVersion = 2),
            ref.copy(runnerContractVersion = 2),
            ref.copy(version = 999),
            ref.copy(sha256 = "a".repeat(64)),
        ).forEach { assertFalse(matchesPinnedBundle(bundle, it)) }
        assertFalse(validPinnedBundleUrl(ref.copy(bundleUrl = ref.bundleUrl.replace("https://", "http://")), listOf(origin)))
        assertFalse(validPinnedBundleUrl(ref.copy(bundleUrl = ref.bundleUrl + "?x=1"), listOf(origin)))
        assertFalse(validPinnedBundleUrl(ref.copy(bundleUrl = ref.bundleUrl.replace(ref.releaseId, "rel_other")), listOf(origin)))
        assertFalse(validPinnedBundleUrl(ref.copy(bundleUrl = ref.bundleUrl.replace(ref.releaseId, "%72el_fixture_001")), listOf(origin)))
        assertFalse(validPinnedBundleUrl(ref.copy(scriptKey = "parser/parsers/zhengfang.js/school/other"), listOf(origin)))
    }

    @Test
    fun `同名学校正文单独验签有效 仍不能成为通用系统发布或缓存`() {
        val schoolBundle = document("bundle")
        val ref = descriptor(document("manifest").getAsJsonArray("scripts")[0].asJsonObject)
        val artifact = schoolBundle.getAsJsonObject("script")
        assertTrue(rsa.verify(
            artifact.get("content").asString.toByteArray(),
            Base64.getDecoder().decode(artifact.get("signature").asString),
        ))
        assertFalse(isSystemParserDescriptor(ref, "ZF"))
        assertEquals("parsers", bundledParserComponentCategory("parsers", ref.name))
        assertEquals("runtime", bundledParserComponentCategory("runtime", "script_host.js"))
        assertNull(bundledParserComponentCategory("js", "zf_nav.js"))
        assertNull(verifyScopedParserBundle(artifact.toString(), rsa, { error("无发布包签名") }, ::bundledCommonUtils) {
            matchesSystemParserTrack(it, SYSTEM_KEY)
        })
        assertNull(verifyScopedParserBundle(schoolBundle.toString(), rsa, { error("向量为紧凑格式") }, ::bundledCommonUtils) {
            matchesSystemParserTrack(it, SYSTEM_KEY)
        })

        val systemBundle = signedSystemBundle(ref.releaseId, artifact.get("content").asString)
        val system = ref.copy(
            scopeKind = "system", scopeId = "ZF", scriptKey = SYSTEM_KEY, schoolIds = emptyList(),
        )
        assertTrue(isSystemParserDescriptor(system, "ZF"))
        assertFalse(isSystemParserDescriptor(system.copy(scopeKind = ""), "ZF"))
        assertFalse(isSystemParserDescriptor(system, "QIANGZHI"))
        val raw = systemBundle.toString()
        val verified = checkNotNull(verifyScopedParserBundle(raw, ephemeralRsa, { error("向量为紧凑格式") }, ::bundledCommonUtils) {
            matchesSystemParserTrack(it, SYSTEM_KEY) && matchesPinnedBundle(it, system)
        })
        assertEquals(SYSTEM_KEY, verified.scriptKey)
        assertEquals(raw, verified.metaRaw)
        val foreign = systemBundle.getAsJsonArray("dependencies")[0].asJsonObject
        assertTrue(ephemeralRsa.verify(
            foreign.get("content").asString.toByteArray(Charsets.UTF_8),
            Base64.getDecoder().decode(foreign.get("signature").asString),
        ))
        assertEquals(listOf(bundledCommonUtils()), verified.dependencies)
        assertFalse(verified.dependencies.single().contains("schoolOnlyDependencyRan"))

        foreign.addProperty("name", "school_dependency.js")
        val unknownDependency = signDocument(systemBundle, ScriptSignedDocument.BUNDLE)
        assertNull(verifySystemCache(unknownDependency.toString()))
    }

    @Test
    fun `官方全局工具执行精确签名内容 而旧签名包仍使用 APK 工具`() {
        val legacy = signedSystemBundle("rel_legacy", "globalThis.demo = true;")
        assertEquals(listOf(bundledCommonUtils()), verifySystemCache(legacy.toString())?.dependencies)

        val scoped = legacy.deepCopy()
        val officialCode = "globalThis.officialParserUtilityVersion = 7;"
        val dependency = scoped.getAsJsonArray("dependencies")[0].asJsonObject.apply {
            addProperty("scriptKey", "parser/parsers/common_parser_utils.js/global/")
            addProperty("scopeKind", "global")
            addProperty("scopeId", "")
            addProperty("schoolSystemType", "UNKNOWN")
            addProperty("targetType", "parser")
            addProperty("version", 7)
            signArtifact(officialCode)
        }
        fun verifySigned(bundle: JsonObject): CachedScriptRelease? =
            verifySystemCache(signDocument(bundle, ScriptSignedDocument.BUNDLE).toString())
        assertEquals(listOf(officialCode), verifySigned(scoped)?.dependencies)

        for (field in listOf("scriptKey", "scopeKind", "scopeId", "schoolSystemType")) {
            val invalid = scoped.deepCopy()
            invalid.getAsJsonArray("dependencies")[0].asJsonObject.remove(field)
            assertNull("缺少作用域字段 $field", verifySigned(invalid))
        }
        for ((field, value) in mapOf(
            "scriptKey" to "parser/parsers/common_parser_utils.js/school/other",
            "scopeKind" to "school",
            "scopeId" to "other",
            "schoolSystemType" to "ZF",
            "targetType" to "extractor",
            "sha256" to "0".repeat(64),
            "signature" to signEphemeral("different content"),
        )) {
            val invalid = scoped.deepCopy()
            invalid.getAsJsonArray("dependencies")[0].asJsonObject.addProperty(field, value)
            assertNull("拒绝错误依赖字段 $field", verifySigned(invalid))
        }
        val invalidVersion = scoped.deepCopy()
        invalidVersion.getAsJsonArray("dependencies")[0].asJsonObject.addProperty("version", 0)
        assertNull(verifySigned(invalidVersion))
        val duplicate = scoped.deepCopy()
        duplicate.getAsJsonArray("dependencies").add(dependency.deepCopy())
        assertNull(verifySigned(duplicate))
        val tooLarge = scoped.deepCopy()
        tooLarge.getAsJsonArray("dependencies")[0].asJsonObject.signArtifact("x".repeat(SCRIPT_BUNDLE_CONTENT_BYTES))
        assertNull(verifySigned(tooLarge))
    }

    @Test
    fun `缓存重用同一个 release 时终态来自当时选中的签名发布周期`() {
        val manifest = document("manifest")
        val record = manifest.getAsJsonArray("scripts")[0].asJsonObject
        val oldCycle = "2026-12-20T11:59:59.123456Z"
        val newCycle = "2026-12-20T11:59:59.123457Z"
        fun select(cycle: String): RemoteScriptDescriptor {
            record.addProperty("publicationId", cycle)
            val signed = signDocument(manifest, ScriptSignedDocument.MANIFEST)
            val verified = requireNotNull(verifyScriptDocument(signed.toString(), ScriptSignedDocument.MANIFEST, ephemeralRsa))
            return descriptor(verified.getAsJsonArray("scripts")[0].asJsonObject)
        }
        val oldDescriptor = select(oldCycle)
        val bundle = document("bundle")
        val cache = ScriptReleaseCache(temporaryFolder.newFolder())
        val original = requireNotNull(verifyScopedParserBundle(
            bundle.toString(), rsa, { error("向量为紧凑格式") }, ::bundledCommonUtils,
        ) { matchesPinnedBundle(it, oldDescriptor) })
        cache.stage(original)
        assertTrue(cache.activate(original.scriptKey, original.releaseId))
        val reused = requireNotNull(cache.readActive(original.scriptKey))
        val oldAttempt = reused.toPreparedParserResult(oldDescriptor, "release_active")
        val newAttempt = reused.toPreparedParserResult(select(newCycle), "release_active")
        val attemptId = "11111111-1111-4111-8111-111111111111"
        fun payload(result: ScriptFetchResult) =
            requireNotNull(scriptActivationEventPayload(result, "parse_succeeded", "", attemptId))
        assertEquals(oldCycle, payload(oldAttempt).get("publicationId").asString)
        assertEquals(newCycle, payload(newAttempt).get("publicationId").asString)
        assertEquals(attemptId, payload(oldAttempt).get("attemptId").asString)
        assertEquals(oldAttempt.releaseId, payload(newAttempt).get("releaseId").asString)
        assertEquals(oldDescriptor.sha256, payload(oldAttempt).get("scriptSha256").asString)
        assertNull(scriptActivationEventPayload(oldAttempt.copy(publicationId = null), "parse_succeeded", "", attemptId))
        assertNull(scriptActivationEventPayload(oldAttempt.copy(source = "catalog_pin"), "parse_succeeded", "", attemptId))
    }

    @Test
    fun `签名 active 元数据损坏时以同 release 重建并保留可信 previous stable`() {
        val root = temporaryFolder.newFolder()
        val cache = ScriptReleaseCache(root)
        val stable = checkNotNull(verifySystemCache(signedSystemBundle("rel_stable", "// 旧版").toString()))
        val current = checkNotNull(verifySystemCache(signedSystemBundle("rel_current", "// 当前版").toString()))
        fun activate(release: CachedScriptRelease): Boolean {
            cache.stage(release)
            return cache.activate(SYSTEM_KEY, release.releaseId) { verifySystemCache(it.metaRaw) == release }
        }
        assertTrue(activate(stable))
        assertTrue(activate(current))
        val track = File(root, hashSha256(SYSTEM_KEY))
        val activeMeta = File(track, "releases/${hashSha256(current.releaseId)}/meta.json")
        activeMeta.writeText("{\"damaged\":true}", Charsets.UTF_8)
        assertNull(verifySystemCache(checkNotNull(cache.readActive(SYSTEM_KEY)).metaRaw))

        // 练习移入后验证失败的路径，缓存仍须保留原指针和值得回退的版本。
        cache.stage(current)
        var verifiedReads = 0
        assertFalse(cache.activate(SYSTEM_KEY, current.releaseId) {
            verifySystemCache(it.metaRaw) == current && ++verifiedReads == 1
        })
        assertEquals(2, verifiedReads)
        assertEquals("{\"damaged\":true}", activeMeta.readText(Charsets.UTF_8))
        assertEquals(stable, verifySystemCache(checkNotNull(cache.readPreviousStable(SYSTEM_KEY)).metaRaw))

        assertTrue(activate(current))
        val reopened = ScriptReleaseCache(root)
        assertEquals(current, verifySystemCache(checkNotNull(reopened.readActive(SYSTEM_KEY)).metaRaw))
        assertEquals(stable, verifySystemCache(checkNotNull(reopened.readPreviousStable(SYSTEM_KEY)).metaRaw))
        assertNull(reopened.readStaging(SYSTEM_KEY, current.releaseId))
    }

    @Test
    fun `使用 registry 收到的安装哈希分桶 严守 25 百分比和本机版本边界`() {
        val canary = descriptor(document("manifest").getAsJsonArray("scripts")[0].asJsonObject)
            .copy(releaseStage = "canary", rolloutPercent = 25)
        // Node registry 算式对 fixture-install-130 得 24、对 fixture-install-37 得 25。
        val inside = hashSha256("fixture-install-130")
        val outside = hashSha256("fixture-install-37")
        assertTrue(isRegistryParserReleaseEligible(canary, 200, inside))
        assertFalse(isRegistryParserReleaseEligible(canary, 200, outside))
        assertFalse(isRegistryParserReleaseEligible(canary, 141, inside))
        assertFalse(isRegistryParserReleaseEligible(canary.copy(maxAppVersionCode = 210), 211, inside))
        assertFalse(isRegistryParserReleaseEligible(canary.copy(rolloutPercent = 0), 200, inside))
        assertTrue(isRegistryParserReleaseEligible(canary.copy(releaseStage = "active", rolloutPercent = 0), 200, outside))
        assertFalse(isRegistryParserReleaseEligible(canary.copy(killSwitch = true), 200, inside))
    }

    @Test
    fun `只有已签固定选版与目录 pin 完整匹配时才放行桶外 canary`() {
        fun signedCandidate(policy: String, killSwitch: Boolean = false, stage: String = "canary"): RemoteScriptDescriptor {
            val manifest = document("manifest").apply {
                getAsJsonArray("scripts")[0].asJsonObject.apply {
                    addProperty("selectionPolicy", policy)
                    addProperty("releaseStage", stage)
                    addProperty("killSwitch", killSwitch)
                    addProperty("rolloutPercent", 25)
                }
            }
            val raw = signDocument(manifest, ScriptSignedDocument.MANIFEST).toString()
            val verified = checkNotNull(verifyScriptDocument(raw, ScriptSignedDocument.MANIFEST, ephemeralRsa) {
                error("向量为紧凑格式")
            })
            return descriptor(verified.getAsJsonArray("scripts")[0].asJsonObject)
        }
        val auto = signedCandidate("auto")
        val fixed = signedCandidate("fixed_release")
        val adapter = SchoolCatalogAdapter(
            id = "example-web", schoolId = "example", name = "例校", studentType = "undergraduate",
            campus = null, provider = "zhengfang", loginUrl = origin,
            loginOrigins = listOf(origin), captureOrigins = listOf(origin), capturePathPrefixes = emptyList(),
            mode = SchoolCatalogMode.WEB, status = SchoolCatalogStatus.TRIAL, evidenceUrl = null,
            entryCheckedOn = null, parserCheckedOn = null, scriptSchoolId = auto.scopeId,
            scriptPin = SchoolCatalogScriptPin(auto.scriptKey, auto.releaseId, auto.sha256),
        )
        val inside = hashSha256("fixture-install-130")
        val outside = hashSha256("fixture-install-37")
        assertTrue(isVerifiedManifestPinEligible(adapter, auto, 200, inside))
        assertFalse(isVerifiedManifestPinEligible(adapter, auto, 200, outside))
        assertTrue(isVerifiedManifestPinEligible(adapter, fixed, 200, outside))
        assertFalse(isRegistryParserReleaseEligible(auto.copy(selectionPolicy = "fixed_release"), 200, outside))
        assertFalse(isVerifiedManifestPinEligible(adapter, fixed, 141, outside))
        assertFalse(isVerifiedManifestPinEligible(adapter, signedCandidate("fixed_release", killSwitch = true), 200, outside))
        assertFalse(isVerifiedManifestPinEligible(adapter, signedCandidate("fixed_release", stage = "draft"), 200, outside))
        assertFalse(isVerifiedManifestPinEligible(adapter.copy(scriptSchoolId = "another-school"), fixed, 200, outside))
        assertFalse(isVerifiedManifestPinEligible(adapter.copy(scriptPin = null), fixed, 200, outside))
    }

    private fun verifySystemCache(raw: String): CachedScriptRelease? =
        verifyScopedParserBundle(raw, ephemeralRsa, { error("向量为紧凑格式") }, ::bundledCommonUtils) {
            matchesSystemParserTrack(it, SYSTEM_KEY)
        }

    private fun bundledCommonUtils(): String = listOf(
        File("feature/import/src/main/assets/parsers", COMMON_PARSER_UTILS_NAME),
        File("../../feature/import/src/main/assets/parsers", COMMON_PARSER_UTILS_NAME),
    ).first(File::isFile).readText(Charsets.UTF_8)

    private fun signedSystemBundle(releaseId: String, content: String): JsonObject {
        val bundle = document("bundle").apply {
            addProperty("releaseId", releaseId)
            addProperty("scriptKey", SYSTEM_KEY)
            addProperty("scopeKind", "system")
            addProperty("scopeId", "ZF")
        }
        bundle.getAsJsonObject("script").signArtifact(content)
        bundle.getAsJsonArray("dependencies")[0].asJsonObject.apply {
            // 现行 registry 的依赖项没有 scope，只带名称、release、版本和 artifact。
            addProperty("releaseId", "rel_school_common_utils")
            signArtifact("globalThis.schoolOnlyDependencyRan = true;")
        }
        return signDocument(bundle, ScriptSignedDocument.BUNDLE)
    }

    private fun JsonObject.signArtifact(content: String) {
        addProperty("content", content)
        addProperty("sha256", hashSha256(content))
        addProperty("signature", signEphemeral(content))
    }

    private fun signDocument(payload: JsonObject, type: ScriptSignedDocument): JsonObject = payload.deepCopy().apply {
        remove(type.algorithm)
        remove(type.signature)
        val proof = signEphemeral(jvmCanonicalReference(this, false))
        addProperty(type.algorithm, "rsa-sha256")
        addProperty(type.signature, proof)
    }

    private fun signEphemeral(value: String): String = Signature.getInstance("SHA256withRSA").run {
        initSign(ephemeralKeys.private)
        update(value.toByteArray(Charsets.UTF_8))
        Base64.getEncoder().encodeToString(sign())
    }

    private fun verifyCompact(value: JsonObject, type: ScriptSignedDocument): JsonObject? =
        verifyScriptDocument(value.toString(), type, rsa) { error("本例只允许紧凑格式") }

    private fun verify(value: JsonObject, type: ScriptSignedDocument): JsonObject? =
        verifyScriptDocument(value.toString(), type, rsa) {
            val unsigned = value.deepCopy().apply {
                remove(type.signature)
                remove(type.algorithm)
            }
            jvmCanonicalReference(unsigned, true)
        }

    /** JVM 无 Android JSONStringer，依照历史格式独立构造该向量的对象分隔符和斜杠转义。 */
    private fun jvmCanonicalReference(value: JsonElement, legacy: Boolean): String = when (value) {
        is JsonObject -> value.keySet().sorted().joinToString(
            separator = if (legacy) ", " else ",", prefix = "{", postfix = "}",
        ) { key ->
            jvmCanonicalReference(JsonPrimitive(key), legacy) + ":" + jvmCanonicalReference(value.get(key), legacy)
        }
        is JsonArray -> value.joinToString(separator = ",", prefix = "[", postfix = "]") { jvmCanonicalReference(it, legacy) }
        else -> if (legacy) value.toString().replace("/", "\\/") else value.toString()
    }

    private fun document(key: String): JsonObject = fixture.getAsJsonObject(key).deepCopy()

    private fun descriptor(record: JsonObject): RemoteScriptDescriptor = with(record) {
        RemoteScriptDescriptor(
            scriptId = get("scriptId").asString,
            targetType = get("targetType").asString,
            category = get("category").asString,
            name = get("name").asString,
            version = get("version").asInt,
            releaseId = get("releaseId").asString,
            releaseStage = get("releaseStage").asString,
            channel = get("channel").asString,
            url = get("url").asString,
            metaUrl = get("metaUrl").asString,
            sha256 = get("sha256").asString,
            signature = get("signature").asString,
            alg = get("alg").asString,
            priority = get("priority").asInt,
            schoolSystemTypes = listOf(get("schoolSystemType").asString),
            schoolIds = listOf(get("scopeId").asString),
            rolloutPercent = get("rolloutPercent").asInt,
            killSwitch = get("killSwitch").asBoolean,
            minAppVersionCode = get("minAppVersionCode").asLong,
            maxAppVersionCode = null,
            parserApiVersion = get("parserApiVersion").asInt,
            runnerContractVersion = get("runnerContractVersion").asInt,
            schoolBindingId = null,
            selectionPolicy = get("selectionPolicy").asString,
            dependencies = emptyList(),
            changelog = get("changelog").asString,
            scriptKey = get("scriptKey").asString,
            bundleUrl = get("bundleUrl").asString,
            scopeKind = get("scopeKind").asString,
            scopeId = get("scopeId").asString,
            schoolSystemType = get("schoolSystemType").asString,
            publicationId = get("publicationId")?.asString,
        )
    }

    private companion object {
        const val SYSTEM_KEY = "parser/parsers/zhengfang.js/system/ZF"
        val ephemeralKeys by lazy { KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair() }
        val ephemeralRsa by lazy { ScriptRsaSignature(Base64.getEncoder().encodeToString(ephemeralKeys.public.encoded)) }
        val fixture = ScriptReleaseProtocolTest::class.java
            .getResourceAsStream("/script-release-signatures-node.json")
            ?.bufferedReader(Charsets.UTF_8)?.use { readStrictJsonObject(it.readText()) }
            ?: error("缺少 Node 公共签名测试向量")
        val rsa = ScriptRsaSignature(fixture.get("publicKey").asString)
        val origin: String = fixture.get("origin").asString
    }
}
