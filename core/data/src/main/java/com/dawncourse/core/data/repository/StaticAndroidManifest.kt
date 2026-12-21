package com.dawncourse.core.data.repository

import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URI
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.time.Instant
import java.util.Base64

internal const val STATIC_MANIFEST_NAME = "static-android-v1.json"
internal const val STATIC_MANIFEST_LIMIT = 64 * 1024
internal const val STATIC_RESOURCE_LIMIT = SCHOOL_CATALOG_MAX_BYTES
private const val MAX_SAFE_REVISION = 9_007_199_254_740_991L
private const val ALLOWED_CLOCK_SKEW_SECONDS = 5 * 60L
private const val MAX_VALIDITY_SECONDS = 30 * 24 * 60 * 60L

/** 内容寻址对象的精确长度和 SHA-256 由清单签名覆盖。 */
internal data class StaticAndroidObject(val size: Int, val sha256: String) {
    val path: String get() = "objects/$sha256.json"

    fun verify(bytes: ByteArray) {
        require(bytes.size == size)
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val expected = sha256.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        require(MessageDigest.isEqual(digest, expected))
    }
}

/**
 * 签名清单的通用 APK 版本下限，撤下下载时仍可保留。
 *
 * @property versionCode Android 正整数版本号。
 * @property sha256 通用 APK 的小写 SHA-256。
 */
internal data class StaticAndroidApkFloor(val versionCode: Int, val sha256: String)

/**
 * 已核验签名的清单。过期清单仍保留修订下限。
 *
 * @property revision JS 安全整数范围内的正修订号。
 * @property issuedAt Unix 秒时间戳，经解释后用于判断设备时间是否超前。
 * @property expiresAt Unix 秒时间戳，到达此刻即停用远程授权。
 * @property payload 原始签名载荷，用于识别同修订内容是否冲突。
 * @property resources 固定顺序的目录、指纹和规则对象。
 * @property updateJson 通过数据约束的可选 UpdateInfo JSON。
 * @property apkFloor 从显式下限或本次 APK 声明取得的有效下限。
 */
internal data class StaticAndroidManifest(
    val revision: Long,
    val issuedAt: Instant,
    val expiresAt: Instant,
    val payload: ByteArray,
    val resources: List<StaticAndroidObject>,
    val updateJson: String?,
    val apkFloor: StaticAndroidApkFloor?,
) {
    fun isCurrent(now: Instant): Boolean =
        isStaticIssued(issuedAt, now) && expiresAt > now
}

/** 核验标准 Base64 信封中的原始载荷；调用方分别配置各通道的信任锚。 */
internal class StaticManifestSignature(spki: String) {
    private val key = runCatching {
        KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(decodeStaticBase64(spki)))
    }.getOrNull()

    val enabled: Boolean get() = key != null

    fun verify(envelope: ByteArray): ByteArray {
        val trustKey = requireNotNull(key)
        val wrapper = readCatalogObject(envelope, STATIC_MANIFEST_LIMIT)
        require(wrapper.keySet() == setOf("payload", "signature"))
        val payload = decodeStaticBase64(wrapper.staticString("payload"))
        val signature = decodeStaticBase64(wrapper.staticString("signature"))
        val verified = Signature.getInstance("SHA256withRSA").run {
            initVerify(trustKey)
            update(payload)
            verify(signature)
        }
        if (!verified) throw InvalidCatalogSignature()
        return payload
    }
}

/** 核验候选通道的清单及 APK 下限。 */
internal class StaticAndroidManifestCodec(spki: String) {
    private val signature = StaticManifestSignature(spki)
    val enabled: Boolean get() = signature.enabled

    fun decode(envelope: ByteArray): StaticAndroidManifest {
        val payload = signature.verify(envelope)
        val root = readCatalogObject(payload, STATIC_MANIFEST_LIMIT, integerFields = manifestIntegerFields)
        require(root.keySet() - setOf("update", "apkFloor") ==
            setOf("schemaVersion", "channel", "revision", "issuedAt", "expiresAt", "resources"))
        require(root.staticInteger("schemaVersion") == 1L && root.staticString("channel") == "candidate")
        val (revision, issuedAt, expiresAt) = root.staticManifestWindow()

        val resources = root.getAsJsonObject("resources")
        val resourceNames = listOf("directory", "fingerprints", "rules")
        require(resources.keySet() == resourceNames.toSet())
        val update = root.get("update")?.asJsonObject?.let(::validateStaticAndroidUpdate)
        val floor = root.get("apkFloor")?.let { value ->
            require(value is JsonObject && value.keySet() == setOf("versionCode", "sha256"))
            val versionCode = value.staticInteger("versionCode").also { require(it in 1..Int.MAX_VALUE.toLong()) }
            val digest = value.staticString("sha256").also { require(staticSha256.matches(it)) }
            StaticAndroidApkFloor(versionCode.toInt(), digest)
        }
        val updateFloor = update?.let {
            val digest = it.staticString("sha256").also { require(staticSha256.matches(it)) }
            StaticAndroidApkFloor(it.staticInteger("versionCode").toInt(), digest)
        }
        require(floor == null || updateFloor == null || floor == updateFloor)
        return StaticAndroidManifest(
            revision = revision,
            issuedAt = issuedAt,
            expiresAt = expiresAt,
            payload = payload,
            resources = resourceNames.map { name -> resources.getAsJsonObject(name).staticObject() },
            updateJson = update?.toString(),
            apkFloor = updateFloor ?: floor,
        )
    }
}

/** 两条独立签名通道共用的修订和时间上下界。 */
internal data class StaticManifestWindow(val revision: Long, val issuedAt: Instant, val expiresAt: Instant) {
    fun isCurrent(now: Instant): Boolean = isStaticIssued(issuedAt, now) && expiresAt > now
}

internal fun isStaticIssued(issuedAt: Instant, now: Instant): Boolean =
    issuedAt <= now.plusSeconds(ALLOWED_CLOCK_SKEW_SECONDS)

internal fun JsonObject.staticManifestWindow(): StaticManifestWindow {
    val revision = staticInteger("revision").also { require(it in 1..MAX_SAFE_REVISION) }
    val issued = staticInteger("issuedAt")
    val expires = staticInteger("expiresAt")
    require(issued in 1..MAX_SAFE_REVISION && expires in (issued + 1)..(issued + MAX_VALIDITY_SECONDS))
    return StaticManifestWindow(revision, Instant.ofEpochSecond(issued), Instant.ofEpochSecond(expires))
}

internal fun JsonObject.staticObject(): StaticAndroidObject {
    require(keySet() == setOf("path", "size", "sha256"))
    val size = staticInteger("size").also { require(it in 1..STATIC_RESOURCE_LIMIT.toLong()) }
    val sha256 = staticString("sha256").also { require(staticSha256.matches(it)) }
    return StaticAndroidObject(size.toInt(), sha256).also { require(staticString("path") == it.path) }
}

private val staticSha256 = Regex("[0-9a-f]{64}")
private val manifestIntegerFields = setOf("revision", "versionCode")

private fun decodeStaticBase64(text: String): ByteArray =
    Base64.getDecoder().decode(text).also { require(Base64.getEncoder().encodeToString(it) == text) }

internal fun JsonObject.staticString(name: String): String =
    requireNotNull((get(name) as? JsonPrimitive)?.takeIf { it.isString }?.asString)

internal fun JsonObject.staticInteger(name: String): Long =
    requireNotNull((get(name) as? JsonPrimitive)?.takeIf { it.isNumber }?.asString?.toLongOrNull())

/** 固定匿名 HTTPS 对象地址。登录信息、片段和查询参数不属于候选公开镜像。 */
internal fun parseStaticAndroidUrl(value: String): HttpUrl? {
    val uri = runCatching { URI(value) }.getOrNull() ?: return null
    if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrEmpty() ||
        uri.rawUserInfo != null || uri.rawFragment != null || uri.rawQuery != null
    ) return null
    return value.toHttpUrlOrNull()
}
