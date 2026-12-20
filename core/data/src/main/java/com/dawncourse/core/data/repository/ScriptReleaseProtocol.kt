package com.dawncourse.core.data.repository

import com.dawncourse.core.domain.model.RemoteScriptDescriptor
import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.ScriptSchoolContext
import com.dawncourse.core.domain.model.matchesScriptPin
import com.dawncourse.core.domain.repository.ScriptFetchResult
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.MessageDigest
import java.util.Base64

internal const val SCRIPT_BUNDLE_CONTENT_BYTES = 512 * 1024
internal const val SCRIPT_BUNDLE_DOCUMENT_BYTES = SCRIPT_BUNDLE_CONTENT_BYTES * 4
internal const val COMMON_PARSER_UTILS_NAME = "common_parser_utils.js"
private const val COMMON_PARSER_UTILS_KEY = "parser/parsers/common_parser_utils.js/global/"
private val dependencyScopeFields = setOf("scriptKey", "scopeKind", "scopeId", "schoolSystemType", "targetType")

/** 解析执行链按名取材只读取 APK，宿主脚本与 parser 共用这条信任边界。 */
internal fun bundledParserComponentCategory(category: String, name: String): String? = when {
    category.equals("parsers", ignoreCase = true) -> "parsers"
    category.equals("runtime", ignoreCase = true) && name.equals("script_host.js", ignoreCase = true) -> "runtime"
    else -> null
}

/** 发布端两种签名文档使用各自的顶层算法和签名字段。 */
internal enum class ScriptSignedDocument(val algorithm: String, val signature: String) {
    MANIFEST("alg", "signature"),
    BUNDLE("bundleAlg", "bundleSignature"),
}

/**
 * 对 registry.ts 签出的 compact stableJson 做 RSA 验签，保留历史 Android canonical 验签入口。
 * 两种格式都先限制 JSON 语法、拒绝重复字段，再对去掉顶层签名字段后的对象验签。
 */
internal fun verifyScriptDocument(
    raw: String,
    document: ScriptSignedDocument,
    rsa: ScriptRsaSignature,
    legacyCanonical: (() -> String)? = null,
): JsonObject? = runCatching {
    val payload = readStrictJsonObject(raw)
    val algorithm = payload.remove(document.algorithm)
    val signature = payload.remove(document.signature)?.strictString() ?: return null
    val declaresRsa = algorithm?.strictString() == "rsa-sha256"
    val legacyWithoutAlgorithm = document == ScriptSignedDocument.MANIFEST && algorithm == null
    if (!declaresRsa && !legacyWithoutAlgorithm) return null
    val proof = Base64.getDecoder().decode(signature)
    val compact = if (declaresRsa) runCatching { scriptStableJson(payload) }.getOrNull() else null
    val valid = compact?.let { rsa.verify(it.toByteArray(Charsets.UTF_8), proof) } == true ||
        legacyCanonical?.invoke()?.let { rsa.verify(it.toByteArray(Charsets.UTF_8), proof) } == true
    payload.takeIf { valid }
}.getOrNull()

/** 与服务端 releaseScriptKey 和 release 路由对齐，校验将真正发送的 HTTPS 路径。 */
internal fun validPinnedBundleUrl(descriptor: RemoteScriptDescriptor, baseUrls: List<String>): Boolean {
    val releaseId = descriptor.releaseId
    if (!safeScriptSegment(releaseId) || !safeScriptSegment(descriptor.name)) return false
    val expectedKey = listOf(
        descriptor.targetType, descriptor.category, descriptor.name, descriptor.scopeKind, descriptor.scopeId,
    ).joinToString("/")
    val url = descriptor.bundleUrl.toHttpUrlOrNull() ?: return false
    return descriptor.scriptKey == expectedKey && url.isHttps && url.query == null && url.fragment == null &&
        url.username.isEmpty() && url.password.isEmpty() &&
        url.encodedPath == "/api/v1/scripts/releases/$releaseId/bundle" && baseUrls.any { value ->
            val base = value.toHttpUrlOrNull() ?: return@any false
            base.isHttps && url.host == base.host && url.port == base.port
        }
}

/** bundle 的发布轨道、正文摘要与两种兼容版本均须和 manifest 描述一致。 */
internal fun matchesPinnedBundle(payload: JsonObject, descriptor: RemoteScriptDescriptor): Boolean {
    val artifact = payload.get("script") as? JsonObject ?: return false
    return payload.string("releaseId") == descriptor.releaseId &&
        payload.string("scriptKey") == descriptor.scriptKey &&
        payload.string("targetType") == descriptor.targetType &&
        payload.string("category") == descriptor.category && payload.string("name") == descriptor.name &&
        payload.string("scopeKind") == descriptor.scopeKind && payload.string("scopeId") == descriptor.scopeId &&
        payload.string("schoolSystemType") == descriptor.schoolSystemType &&
        payload.int("version") == descriptor.version &&
        payload.int("parserApiVersion") == descriptor.parserApiVersion &&
        payload.int("runnerContractVersion") == descriptor.runnerContractVersion &&
        artifact.string("sha256")?.equals(descriptor.sha256, ignoreCase = true) == true &&
        artifact.string("alg") == "rsa-sha256" && payload.get("dependencies") is JsonArray
}

/** 通用解析只接受与当前教务系统一致的显式系统轨道与批准的共用工具。 */
internal fun isSystemParserDescriptor(descriptor: RemoteScriptDescriptor, system: String): Boolean =
    system.isNotBlank() && system != "UNKNOWN" && descriptor.category == "parsers" &&
        descriptor.targetType == "parser" && descriptor.scopeKind == "system" &&
        descriptor.scopeId == system && descriptor.schoolSystemType == system &&
        descriptor.schoolIds.isEmpty() && descriptor.schoolBindingId == null &&
        descriptor.dependencies.all { it.category == "parsers" && it.name == COMMON_PARSER_UTILS_NAME }

/** 恢复持久缓存时从签过的正文恢复作用域；缓存目录和历史 meta 均不能为脚本提供作用域。 */
internal fun matchesSystemParserTrack(payload: JsonObject, expectedKey: String): Boolean {
    val name = payload.string("name") ?: return false
    val system = payload.string("scopeId") ?: return false
    return safeScriptSegment(name) && system.isNotBlank() && system != "UNKNOWN" &&
        payload.string("targetType") == "parser" && payload.string("category") == "parsers" &&
        payload.string("scopeKind") == "system" && payload.string("schoolSystemType") == system &&
        payload.string("scriptKey") == expectedKey && expectedKey == "parser/parsers/$name/system/$system"
}

/** 校级 registry 在脚本键之外按教务类型隔离发布轨道。 */
internal fun matchesSchoolParserTrack(payload: JsonObject, expectedKey: String, system: String): Boolean {
    val name = payload.string("name") ?: return false
    val school = payload.string("scopeId") ?: return false
    return safeScriptSegment(name) && school.isNotBlank() && system != "UNKNOWN" &&
        payload.string("targetType") == "parser" && payload.string("category") == "parsers" &&
        payload.string("scopeKind") == "school" && payload.string("schoolSystemType") == system &&
        payload.string("scriptKey") == expectedKey && expectedKey == "parser/parsers/$name/school/$school"
}

/** 校级修复的 manifest 必须明确绑定已授权目录的学校和教务类型。 */
internal fun isSchoolRepairDescriptor(descriptor: RemoteScriptDescriptor, school: String, system: String): Boolean =
    school.isNotBlank() && system != "UNKNOWN" && descriptor.targetType == "parser" &&
        descriptor.category == "parsers" && descriptor.scopeKind == "school" &&
        descriptor.scopeId == school && descriptor.schoolSystemType == system &&
        descriptor.schoolIds.all { it == school } && descriptor.schoolSystemTypes.all { it == system } &&
        descriptor.scriptKey == "parser/parsers/${descriptor.name}/school/$school" &&
        descriptor.dependencies.all { it.category == "parsers" && it.name == COMMON_PARSER_UTILS_NAME }

/** 验证发布包及其依赖声明，旧无作用域包沿用随包工具。 */
internal fun verifyScopedParserBundle(
    raw: String,
    rsa: ScriptRsaSignature,
    legacyCanonical: () -> String,
    readBundledCommonUtils: () -> String,
    acceptScope: (JsonObject) -> Boolean,
): CachedScriptRelease? {
    val payload = verifyBundleDocument(raw, rsa, legacyCanonical) ?: return null
    if (!acceptScope(payload)) return null
    return verifyParserArtifacts(raw, payload, rsa, readBundledCommonUtils)
}

/** 试点 bundle 使用现有签名格式，独立于通用 manifest 的激活轨道。 */
internal fun verifyStaticCatalogBundle(
    raw: String,
    rsa: ScriptRsaSignature,
    adapter: SchoolCatalogAdapter,
    supportedParserApiVersion: Int,
    supportedContractVersion: Int,
): ScriptFetchResult? {
    val pin = adapter.scriptPin ?: return null
    val scope = adapter.scriptSchoolId ?: adapter.schoolId
    val system = ScriptSchoolContext.normalizeSystemType(adapter.provider)
    val payload = verifyBundleDocument(raw, rsa) ?: return null
    val name = payload.string("name")?.takeIf(::safeScriptSegment) ?: return null
    val release = payload.string("releaseId")?.takeIf(::isCatalogReleaseId) ?: return null
    val version = payload.int("version")?.takeIf { it > 0 } ?: return null
    val parserApiVersion = payload.int("parserApiVersion") ?: return null
    val runnerContractVersion = payload.int("runnerContractVersion") ?: return null
    val dependencies = payload.get("dependencies") as? JsonArray ?: return null
    val artifact = payload.get("script") as? JsonObject ?: return null
    if (release != pin.releaseId || payload.string("scriptKey") != pin.scriptKey ||
        pin.scriptKey != "parser/parsers/$name/school/$scope" || payload.string("targetType") != "parser" ||
        payload.string("category") != "parsers" || payload.string("scopeKind") != "school" ||
        payload.string("scopeId") != scope || system == "UNKNOWN" || payload.string("schoolSystemType") != system ||
        parserApiVersion !in 1..supportedParserApiVersion || runnerContractVersion !in 1..supportedContractVersion ||
        dependencies.size() != 0 || artifact.string("sha256") != pin.sha256
    ) return null
    val verified = verifyParserArtifacts(raw, payload, rsa) { "" } ?: return null
    return ScriptFetchResult(
        content = verified.content, fromCloud = true, source = "catalog_pin", releaseId = release,
        scriptKey = pin.scriptKey, scopeKind = "school", scopeId = scope, schoolSystemType = system, version = version,
        sha256 = pin.sha256,
    )
}

private fun verifyBundleDocument(raw: String, rsa: ScriptRsaSignature, legacyCanonical: (() -> String)? = null): JsonObject? {
    if (raw.length > SCRIPT_BUNDLE_DOCUMENT_BYTES ||
        raw.toByteArray(Charsets.UTF_8).size > SCRIPT_BUNDLE_DOCUMENT_BYTES
    ) return null
    return verifyScriptDocument(raw, ScriptSignedDocument.BUNDLE, rsa, legacyCanonical)
}

/** 正文签名和摘要校验与历史 registry 包共用。 */
private fun verifyParserArtifacts(
    raw: String,
    payload: JsonObject,
    rsa: ScriptRsaSignature,
    readBundledCommonUtils: () -> String,
): CachedScriptRelease? {
    val scriptKey = payload.string("scriptKey") ?: return null
    val releaseId = payload.string("releaseId")?.takeIf(::safeScriptSegment) ?: return null
    val artifact = payload.get("script") as? JsonObject ?: return null
    val content = artifact.verifyArtifact(rsa) ?: return null
    val dependencies = payload.get("dependencies") as? JsonArray ?: return null
    val contentBytes = content.toByteArray(Charsets.UTF_8).size
    val dependencyContents = when (dependencies.size()) {
        0 -> emptyList()
        1 -> {
            val dependency = dependencies.get(0) as? JsonObject ?: return null
            if (dependency.string("category") != "parsers" || dependency.string("name") != COMMON_PARSER_UTILS_NAME ||
                dependency.string("releaseId")?.let(::safeScriptSegment) != true ||
                dependency.int("version")?.let { it > 0 } != true
            ) return null
            val code = dependency.verifyArtifact(rsa) ?: return null
            if (contentBytes + code.toByteArray(Charsets.UTF_8).size > SCRIPT_BUNDLE_CONTENT_BYTES) return null
            val executable = if (dependencyScopeFields.none(dependency::has)) {
                readBundledCommonUtils()
            } else {
                if (!dependency.isOfficialParserDependency()) return null
                code
            }
            if (executable.isBlank() ||
                contentBytes + executable.toByteArray(Charsets.UTF_8).size > SCRIPT_BUNDLE_CONTENT_BYTES
            ) return null
            listOf(executable)
        }
        else -> return null
    }
    return CachedScriptRelease(scriptKey, releaseId, content, raw, dependencyContents)
}

/** 部分声明无权替换内置工具。有作用域时只执行精确固定的官方全局轨道。 */
private fun JsonObject.isOfficialParserDependency(): Boolean =
    string("scriptKey") == COMMON_PARSER_UTILS_KEY && string("scopeKind") == "global" &&
        string("scopeId") == "" && string("schoolSystemType") == "UNKNOWN" &&
        (!has("targetType") || string("targetType") == "parser")

/** 缓存只保存不可变包，发布周期来自本次选择时验过签的 manifest。 */
internal fun CachedScriptRelease.toPreparedParserResult(descriptor: RemoteScriptDescriptor, source: String): ScriptFetchResult =
    ScriptFetchResult(
        content, source == "release_staging", source, releaseId, scriptKey,
        scopeKind = descriptor.scopeKind, scopeId = descriptor.scopeId,
        schoolSystemType = descriptor.schoolSystemType, version = descriptor.version,
        pendingActivation = source == "release_staging", dependencyContents = dependencies,
        sha256 = descriptor.sha256, publicationId = descriptor.publicationId,
    )

/** 终态上报使用执行快照携带的周期。旧 manifest 仍可用于解析。 */
internal fun scriptActivationEventPayload(
    result: ScriptFetchResult,
    eventType: String,
    safeErrorCode: String,
    attemptId: String?,
): JsonObject? {
    if (result.releaseId.isBlank()) return null
    val payload = JsonObject().apply {
        addProperty("releaseId", result.releaseId)
        addProperty("schoolId", result.scopeId.takeIf { result.scopeKind == "school" }.orEmpty())
        addProperty("schoolSystemType", result.schoolSystemType)
        addProperty("eventType", eventType)
        addProperty("errorCode", safeErrorCode)
    }
    if (attemptId != null) {
        val selectedPublication = result.publicationId?.takeIf(String::isNotBlank) ?: return null
        if (result.sha256.isBlank() || result.source == "catalog_pin") return null
        payload.addProperty("attemptId", attemptId)
        payload.addProperty("scriptSha256", result.sha256.lowercase(java.util.Locale.ROOT))
        payload.addProperty("publicationId", selectedPublication)
    }
    return payload
}

private fun JsonObject.verifyArtifact(rsa: ScriptRsaSignature): String? {
    val content = string("content")?.takeIf { it.isNotBlank() } ?: return null
    val bytes = content.toByteArray(Charsets.UTF_8)
    if (bytes.size > SCRIPT_BUNDLE_CONTENT_BYTES || string("alg") != "rsa-sha256" ||
        string("sha256")?.equals(hashSha256(content), ignoreCase = true) != true
    ) return null
    val signature = string("signature") ?: return null
    val verified = runCatching { rsa.verify(bytes, Base64.getDecoder().decode(signature)) }.getOrDefault(false)
    return content.takeIf { verified }
}

/** registry 对 manifest 请求中的匿名安装哈希分桶，active 不受 canary 比例限制。 */
internal fun isRegistryParserReleaseEligible(
    descriptor: RemoteScriptDescriptor,
    appVersionCode: Long,
    installBucketIdHash: String,
): Boolean = isRegistryReleaseEligible(descriptor, appVersionCode, installBucketIdHash, fixedRelease = false)

/** 仅供已验签 manifest 的学校候选使用。Pin 和固定发布标记均来自已验证的上下文。 */
internal fun isVerifiedManifestPinEligible(
    adapter: SchoolCatalogAdapter,
    descriptor: RemoteScriptDescriptor,
    appVersionCode: Long,
    installBucketIdHash: String,
): Boolean = adapter.matchesScriptPin(descriptor) && isRegistryReleaseEligible(
    descriptor, appVersionCode, installBucketIdHash, fixedRelease = descriptor.selectionPolicy == "fixed_release",
)

private fun isRegistryReleaseEligible(
    descriptor: RemoteScriptDescriptor,
    appVersionCode: Long,
    installBucketIdHash: String,
    fixedRelease: Boolean,
): Boolean {
    if (descriptor.killSwitch || appVersionCode <= 0 || appVersionCode < descriptor.minAppVersionCode ||
        descriptor.maxAppVersionCode?.let { appVersionCode > it } == true
    ) return false
    if (descriptor.releaseStage == "active") return true
    if (descriptor.releaseStage != "canary") return false
    if (fixedRelease) return true
    val percent = descriptor.rolloutPercent
    if (percent >= 100) return true
    if (percent <= 0) return false
    val bucket = hashSha256("$installBucketIdHash:${descriptor.scriptId}:${descriptor.releaseId}").take(8).toLong(16) % 100
    return bucket < percent
}

internal fun hashSha256(content: String): String =
    MessageDigest.getInstance("SHA-256").digest(content.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

private val scriptSegment = Regex("[a-zA-Z0-9_.-]+")
private fun safeScriptSegment(value: String): Boolean =
    value != "." && ".." !in value && scriptSegment.matches(value)

private fun JsonElement.strictString(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.asString
private fun JsonObject.string(key: String): String? = get(key)?.strictString()
private fun JsonObject.int(key: String): Int? =
    (get(key) as? JsonPrimitive)?.takeIf { it.isNumber }?.asString?.toIntOrNull()

/** 只接受发布协议使用的安全整数，避免 JVM 与 JSON.stringify 的浮点表示差异。 */
private val safeIntegerSyntax = Regex("-?(?:0|[1-9][0-9]{0,15})")
private const val MAX_JS_INTEGER = 9_007_199_254_740_991L

private fun scriptStableJson(payload: JsonObject): String = buildString { appendScriptStableValue(payload) }

private fun StringBuilder.appendScriptStableValue(value: JsonElement) {
    when (value) {
        is JsonObject -> {
            append('{')
            value.keySet().sorted().forEachIndexed { index, key ->
                if (index > 0) append(',')
                appendJsString(key)
                append(':')
                appendScriptStableValue(value.get(key))
            }
            append('}')
        }
        is JsonArray -> {
            append('[')
            value.forEachIndexed { index, item ->
                if (index > 0) append(',')
                appendScriptStableValue(item)
            }
            append(']')
        }
        is JsonPrimitive -> when {
            value.isString -> appendJsString(value.asString)
            value.isBoolean -> append(value.asBoolean)
            else -> {
                val text = value.asString
                require(safeIntegerSyntax.matches(text))
                val integer = text.toLong()
                require(integer in -MAX_JS_INTEGER..MAX_JS_INTEGER)
                append(integer)
            }
        }
        is JsonNull -> append("null")
    }
}

/** JSON.stringify 保留 URL 斜杠、非 ASCII 字符及成对代理项，只转义语法和控制字符。 */
private fun StringBuilder.appendJsString(value: String) {
    append('"')
    value.forEachIndexed { index, char ->
        when (char) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\b' -> append("\\b")
            '\t' -> append("\\t")
            '\n' -> append("\\n")
            '\u000C' -> append("\\f")
            '\r' -> append("\\r")
            else -> {
                val loneSurrogate = (char.isHighSurrogate() && value.getOrNull(index + 1)?.isLowSurrogate() != true) ||
                    (char.isLowSurrogate() && value.getOrNull(index - 1)?.isHighSurrogate() != true)
                if (char.code < 0x20 || loneSurrogate) {
                    append("\\u").append(char.code.toString(16).padStart(4, '0'))
                } else {
                    append(char)
                }
            }
        }
    }
    append('"')
}
