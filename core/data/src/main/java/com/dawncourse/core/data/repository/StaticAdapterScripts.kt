package com.dawncourse.core.data.repository

import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.SchoolCatalogCaptureKind
import com.dawncourse.core.domain.model.SchoolCatalogMode
import com.dawncourse.core.domain.model.SchoolCatalogParserRef
import com.dawncourse.core.domain.model.SchoolCatalogSnapshot
import com.dawncourse.core.domain.model.SchoolCatalogSource
import com.dawncourse.core.domain.model.SchoolCatalogStaticParser
import com.dawncourse.core.domain.model.SchoolCatalogStatus
import com.dawncourse.core.domain.model.SchoolCatalogUrls
import com.dawncourse.core.domain.model.ScriptSchoolContext
import com.google.gson.JsonObject
import java.net.URI

internal const val STATIC_ADAPTERS_MANIFEST = "scripts-v1.json"
private const val MAX_SOURCE_BYTES = 256 * 1024
private const val TAISHAN_ADAPTER = "tskjxy-web"
private const val TAISHAN_SCHOOL = "taishan-university-of-science-and-technology"
private val activeStatuses = setOf(SchoolCatalogStatus.TRIAL, SchoolCatalogStatus.VERIFIED)

/** 信封、修订及目录摘要独立于候选 APK 通道，原载荷用于同修订比较。 */
internal data class StaticAdapterManifest(
    val window: StaticManifestWindow,
    val payload: ByteArray,
    val directory: StaticAndroidObject,
) {
    fun identifies(other: StaticAdapterManifest): Boolean = payload.contentEquals(other.payload)
}

/** 只解释经脚本密钥核验的清单。 */
internal class StaticAdapterManifestCodec(spki: String) {
    private val signature = StaticManifestSignature(spki)
    val enabled: Boolean get() = signature.enabled

    fun decode(envelope: ByteArray): StaticAdapterManifest {
        val payload = signature.verify(envelope)
        val root = readCatalogObject(payload, STATIC_MANIFEST_LIMIT, manifestIntegers)
        require(root.keySet() == setOf("schemaVersion", "channel", "revision", "issuedAt", "expiresAt", "resources"))
        require(root.staticInteger("schemaVersion") == 1L && root.staticString("channel") == "school-adapters")
        val resources = root.getAsJsonObject("resources")
        require(resources.keySet() == setOf("directory"))
        return StaticAdapterManifest(root.staticManifestWindow(), payload, resources.getAsJsonObject("directory").staticObject())
    }
}

/** 静态目录行和脚本对象一对一绑定，实际脚本在采集后按需验证。 */
internal data class StaticAdapterEntry(
    val adapter: SchoolCatalogAdapter,
    val reference: SchoolCatalogParserRef,
    val descriptor: StaticAndroidObject,
) {
    fun decodeParser(bytes: ByteArray): SchoolCatalogStaticParser {
        descriptor.verify(bytes)
        val root = readCatalogObject(bytes, descriptor.size, scriptIntegers)
        require(root.keySet() == scriptFields)
        require(root.staticInteger("schemaVersion") == 1L && root.staticInteger("parserApiVersion") == 1L &&
            root.staticInteger("runnerContractVersion") == 1L)
        require(root.staticString("adapterId") == adapter.id && root.staticString("schoolId") == adapter.schoolId &&
            root.staticString("provider") == adapter.provider && root.staticString("captureKind") == reference.captureKind.wire)
        val source = root.staticString("source")
        require(source.isNotBlank() && '\u0000' !in source && '\uFEFF' !in source &&
            Charsets.UTF_8.newEncoder().canEncode(source) && source.toByteArray(Charsets.UTF_8).size <= MAX_SOURCE_BYTES)
        return SchoolCatalogStaticParser(reference, source)
    }
}

/** 完整发布中的有效入口及其按适配器 ID 索引的签名引用。 */
internal data class StaticAdapterRelease(
    val manifest: StaticAdapterManifest,
    val directory: SchoolCatalogSnapshot,
    val entries: Map<String, StaticAdapterEntry>,
)

internal fun decodeStaticAdapterRelease(manifest: StaticAdapterManifest, bytes: ByteArray): StaticAdapterRelease {
    manifest.directory.verify(bytes)
    val root = readCatalogObject(bytes, STATIC_RESOURCE_LIMIT, directoryIntegers)
    require(root.keySet() == setOf("version", "revision", "schools", "adapters", "parserObjects"))
    require(root.getAsJsonArray("schools").all { it.asJsonObject.keySet() == setOf("id", "name", "aliases") })
    require(root.getAsJsonArray("adapters").all { adapterFields.containsAll(it.asJsonObject.keySet()) })
    val directory = staticDirectoryCodec.decodeStaticDirectory(root)
    require(directory.revision == manifest.window.revision)
    val adapters = directory.adapters.associateBy { it.id }
    val objects = root.getAsJsonArray("parserObjects")
    require(objects.size() == adapters.size)
    val entries = objects.map { element ->
        val row = element.asJsonObject
        require(row.keySet() == setOf("adapterId", "captureKind", "path", "size", "sha256"))
        val adapter = requireNotNull(adapters[row.staticString("adapterId")])
        val kind = SchoolCatalogCaptureKind.entries.single { it.wire == row.staticString("captureKind") }
        require(adapter.mode == SchoolCatalogMode.WEB && adapter.status in activeStatuses && adapter.provider == kind.provider)
        require(kind != SchoolCatalogCaptureKind.ZHENGFANG_V9 ||
            (adapter.id == TAISHAN_ADAPTER && adapter.schoolId == TAISHAN_SCHOOL))
        val descriptor = JsonObject().apply {
            for (key in listOf("path", "size", "sha256")) add(key, row.get(key))
        }.staticObject()
        StaticAdapterEntry(adapter, SchoolCatalogParserRef(directory.revision, descriptor.sha256, kind), descriptor)
    }.associateBy { it.adapter.id }
    require(entries.size == adapters.size)
    return StaticAdapterRelease(manifest, directory, entries)
}

/** 两条发布链可以同时展示，只有静态脚本链能额外启用已校验的新入口。 */
internal fun projectStaticAdapterDirectory(
    base: SchoolCatalogSnapshot,
    bundled: SchoolCatalogSnapshot,
    release: StaticAdapterRelease?,
): SchoolCatalogSnapshot {
    if (release == null) return base
    val additions = release.entries.values.mapNotNull { entry ->
        entry.newAdapter(bundled)
    }
    if (additions.isEmpty()) return base
    val addedIds = additions.mapTo(hashSetOf()) { it.id }
    val newSchoolIds = additions.mapTo(hashSetOf()) { it.schoolId }
    return base.copy(
        // 已展示的候选学校也要按独立脚本目录的正式身份呈现，避免点错同名入口。
        schools = base.schools.filterNot { it.id in newSchoolIds } + release.directory.schools.filter { it.id in newSchoolIds },
        adapters = base.adapters.filterNot { it.id in addedIds } + additions,
        source = SchoolCatalogSource.SIGNED_CACHE,
    )
}

/** 既有入口使用 APK 语义，新入口则必须与当前签名投影完全一致。 */
internal fun StaticAdapterRelease.authorizedEntry(
    adapter: SchoolCatalogAdapter,
    bundled: SchoolCatalogSnapshot,
    kind: SchoolCatalogCaptureKind,
): StaticAdapterEntry? {
    val entry = entries[adapter.id] ?: return null
    if (entry.reference.captureKind != kind || entry.adapter.schoolId != adapter.schoolId) return null
    val local = bundled.adapters.firstOrNull { it.id == adapter.id }
    if (local == null) return entry.takeIf { it.newAdapter(bundled) == adapter }
    val expected = local.copy(scriptPin = null)
    return entry.takeIf {
        adapter == expected && expected.mode == SchoolCatalogMode.WEB && expected.status in activeStatuses &&
            expected.captureRecipe == null && it.adapter.matchesBundledScope(expected)
    }
}

/** 附件必须与 APK 的登录及采集边界等价，集合字段顺序不参与授权。 */
private fun SchoolCatalogAdapter.matchesBundledScope(bundled: SchoolCatalogAdapter): Boolean =
    id == bundled.id && schoolId == bundled.schoolId && provider == ScriptSchoolContext.normalizeSystemType(bundled.provider) &&
        studentType == bundled.studentType && campus == bundled.campus && mode == bundled.mode &&
        loginUrl == bundled.loginUrl && loginOrigins.toSet() == bundled.loginOrigins.toSet() &&
        captureOrigins.toSet() == bundled.captureOrigins.toSet() && capturePathPrefixes.toSet() == bundled.capturePathPrefixes.toSet()

private fun StaticAdapterEntry.newAdapter(bundled: SchoolCatalogSnapshot): SchoolCatalogAdapter? {
    if (reference.captureKind != SchoolCatalogCaptureKind.QIANGZHI_GRID_JSON) return null
    if (bundled.schools.any { it.id == adapter.schoolId } || bundled.adapters.any { it.id == adapter.id }) return null
    val login = adapter.loginUrl ?: return null
    val origin = SchoolCatalogUrls.httpsOrigin(login) ?: return null
    if (adapter.entryCheckedOn == null || adapter.evidenceUrl == null ||
        adapter.loginOrigins != listOf(origin) || adapter.captureOrigins != listOf(origin) ||
        URI(login).rawPath in setOf("", "/") || adapter.capturePathPrefixes.isEmpty() ||
        adapter.capturePathPrefixes.any { it == "/" }
    ) return null
    return adapter.copy(requiredStaticParser = reference)
}

private val manifestIntegers = setOf("schemaVersion", "revision", "issuedAt", "expiresAt", "size")
private val directoryIntegers = setOf("version", "revision", "size")
private val scriptIntegers = setOf("schemaVersion", "parserApiVersion", "runnerContractVersion")
private val scriptFields = scriptIntegers + setOf("adapterId", "schoolId", "provider", "captureKind", "source")
private val adapterFields = setOf(
    "id", "schoolId", "name", "studentType", "campus", "provider", "loginUrl", "loginOrigins", "captureOrigins",
    "capturePathPrefixes", "mode", "status", "evidenceUrl", "entryCheckedOn", "parserCheckedOn", "parserScope",
    "supports", "supportNote",
)
