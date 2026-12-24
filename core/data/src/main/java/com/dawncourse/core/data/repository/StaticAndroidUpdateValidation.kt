package com.dawncourse.core.data.repository

import com.google.gson.JsonObject

// 与 APK 下载器的硬上限一致，远程元数据不能调高。
private const val STATIC_APK_LIMIT = 200L * 1024 * 1024
private val apkDigest = Regex("[0-9a-fA-F]{64}")
private val abiName = Regex("[A-Za-z0-9_-]{2,24}")
private val updateTypes = setOf("standard", "bugfix", "security", "feature", "major")

/** 完整校验 UpdateInfo 的下载字段，然后按其既有线格式补齐默认值。 */
internal fun validateStaticAndroidUpdate(update: JsonObject): JsonObject {
    val normalized = update.deepCopy()
    require(update.staticInteger("versionCode") in 1..Int.MAX_VALUE.toLong())
    require(update.staticString("versionName").let { it.isNotBlank() && it.length <= 120 && it.none(Char::isISOControl) })
    require(!update.has("forceUpdate") || update.get("forceUpdate").let {
        it.isJsonPrimitive && it.asJsonPrimitive.isBoolean && !it.asBoolean
    })
    require(!update.has("minSupportedVersionCode") || update.staticInteger("minSupportedVersionCode") == 0L)
    val type = update.optionalStaticString("type") ?: "standard"
    require(type in updateTypes)
    normalized.addProperty("type", type)
    for (field in listOf("title", "updateContent", "date", "channel")) {
        require((update.optionalStaticString(field)?.length ?: 0) <= 16_384)
    }
    update.optionalStaticString("downloadPageUrl")?.let { require(parseStaticAndroidUrl(it) != null) }
    val mirrorUrl = validateStaticApk(update)
    val fallbackUrl = update.optionalStaticString("downloadUrl")?.takeIf(String::isNotEmpty)
    require(fallbackUrl == null || parseStaticAndroidUrl(fallbackUrl) != null)
    normalized.addProperty("downloadUrl", requireNotNull(fallbackUrl ?: mirrorUrl))
    update.get("abiPackages")?.takeUnless { it.isJsonNull }?.asJsonObject?.let { packages ->
        require(packages.size() <= 16)
        for ((abi, variant) in packages.entrySet()) {
            require(abiName.matches(abi))
            require(validateStaticApk(variant.asJsonObject) != null)
        }
    }
    return normalized
}

private fun validateStaticApk(metadata: JsonObject): String? {
    require(metadata.staticString("sha256").matches(apkDigest))
    require(metadata.staticInteger("fileSize") in 1..STATIC_APK_LIMIT)
    val mirrors = metadata.get("mirrors")?.takeUnless { it.isJsonNull }?.asJsonArray ?: return null
    require(mirrors.size() <= 16)
    for (mirror in mirrors) {
        val row = mirror.asJsonObject
        require(parseStaticAndroidUrl(row.staticString("url")) != null)
        require((row.optionalStaticString("label")?.length ?: 0) <= 120)
        require((row.optionalStaticString("provider")?.length ?: 0) <= 120)
        if (row.has("priority")) require(row.staticInteger("priority") in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong())
    }
    return mirrors.firstOrNull()?.asJsonObject?.staticString("url")
}

private fun JsonObject.optionalStaticString(name: String): String? =
    if (!has(name) || get(name).isJsonNull) null else staticString(name)
