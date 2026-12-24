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
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.net.URI

/** 教务脚本使用独立的固定发布来源，候选 APK 镜像不参与选址。 */
internal val staticAdaptersRoot = "https://raw.githubusercontent.com/HF-CYGG/Dawn-Course-Adapters/refs/heads/main/".toHttpUrl()

/** 教务脚本多镜像匿名源（按国内优先顺序：CNB → GitCode API → GitHub Raw）。 */
internal val staticAdapterMirrorRoots: List<HttpUrl> = listOf(
    "https://cnb.cool/HF-CYGG/Dawn-Course-Adapters/-/git/raw/main/".toHttpUrl(),
    "https://api.gitcode.com/api/v5/repos/yyh163/Dawn-Course-Adapters/raw/".toHttpUrl(),
    staticAdaptersRoot,
)

private val adapterGitCodeApiRoot = Regex("/api/v5/repos/([A-Za-z0-9._-]+)/([A-Za-z0-9._-]+)/raw/")

/** 构造教务脚本请求地址；仅 GitCode Raw API 的固定路径附加 `?ref=main`。 */
internal fun staticAdapterRequestUrl(root: HttpUrl, path: String): HttpUrl {
    val url = requireNotNull(root.resolve(path))
    return if (root.host == "api.gitcode.com" && root.port == 443 && adapterGitCodeApiRoot.matches(root.encodedPath)) {
        url.newBuilder().addQueryParameter("ref", "main").build()
    } else url
}

internal const val STATIC_ADAPTERS_MANIFEST = "index/school_index.sig.json"
private const val STATIC_ADAPTERS_DIRECTORY = "index/school_index.json"
private const val MAX_SOURCE_BYTES = 256 * 1024
private const val TAISHAN_ADAPTER = "tskjxy-web"
private const val TAISHAN_SCHOOL = "taishan-university-of-science-and-technology"
private val activeStatuses = setOf(SchoolCatalogStatus.TRIAL, SchoolCatalogStatus.VERIFIED)

/** 信封、修订及目录摘要独立于候选 APK 通道，原载荷用于同修订比较。 */
internal data class StaticAdapterManifest(
    val window: StaticManifestWindow,
    val payload: ByteArray,
    val directory: StaticAdapterObject,
    val isLegacy: Boolean,
) {
    fun identifies(other: StaticAdapterManifest): Boolean = payload.contentEquals(other.payload)
}

/** 只解释经脚本密钥核验的清单。 */
internal class StaticAdapterManifestCodec(spki: String) {
    private val signature = StaticManifestSignature(spki)
    val enabled: Boolean get() = signature.enabled

    fun decode(envelope: ByteArray): StaticAdapterManifest = decodeStored(envelope).also { require(!it.isLegacy) }

    /** 旧格式只在恢复已落盘的签名高水位时被接受。 */
    fun decodeStored(envelope: ByteArray): StaticAdapterManifest {
        val payload = signature.verify(envelope)
        val root = readCatalogObject(payload, STATIC_MANIFEST_LIMIT, manifestIntegers)
        require(root.keySet() == setOf("schemaVersion", "channel", "revision", "issuedAt", "expiresAt", "resources"))
        val version = root.staticInteger("schemaVersion")
        require(version in 1L..2L && root.staticString("channel") == "school-adapters")
        val resources = root.getAsJsonObject("resources")
        require(resources.keySet() == setOf("directory"))
        val descriptor = resources.getAsJsonObject("directory")
        require(descriptor.keySet() == setOf("path", "size", "sha256"))
        val directory = if (version == 1L) {
            descriptor.staticObject().let { StaticAdapterObject(it.path, it) }
        } else {
            require(descriptor.staticString("path") == STATIC_ADAPTERS_DIRECTORY)
            descriptor.adapterObject(STATIC_RESOURCE_LIMIT)
        }
        return StaticAdapterManifest(root.staticManifestWindow(), payload, directory, isLegacy = version == 1L)
    }
}

/** 脚本通道单独约束可请求路径，复用静态对象的长度与摘要校验。 */
internal data class StaticAdapterObject(val path: String, val integrity: StaticAndroidObject)

private fun JsonObject.adapterObject(limit: Int): StaticAdapterObject {
    val size = staticInteger("size").also { require(it in 1..limit.toLong()) }
    val hash = staticString("sha256").also { require(adapterSha256.matches(it)) }
    return StaticAdapterObject(staticString("path"), StaticAndroidObject(size.toInt(), hash))
}

/** 静态目录行和脚本对象一对一绑定，实际脚本在采集后按需验证。 */
internal data class StaticAdapterEntry(
    val adapter: SchoolCatalogAdapter,
    val reference: SchoolCatalogParserRef,
    val descriptor: StaticAdapterObject,
) {
    fun decodeParser(bytes: ByteArray): SchoolCatalogStaticParser {
        descriptor.integrity.verify(bytes)
        val source = bytes.decodeToString(throwOnInvalidSequence = true)
        require(source.isNotBlank() && '\u0000' !in source && '\uFEFF' !in source)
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
    require(!manifest.isLegacy)
    manifest.directory.integrity.verify(bytes)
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
        val descriptor = row.adapterObject(MAX_SOURCE_BYTES)
        require(parserPath.matches(descriptor.path))
        StaticAdapterEntry(adapter, SchoolCatalogParserRef(directory.revision, descriptor.integrity.sha256, kind), descriptor)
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
private val adapterSha256 = Regex("[0-9a-f]{64}")
private val parserPath = Regex("resources/[A-Za-z0-9][A-Za-z0-9_-]{0,79}/[A-Za-z0-9][A-Za-z0-9._-]{0,127}\\.js")
private val adapterFields = setOf(
    "id", "schoolId", "name", "studentType", "campus", "provider", "loginUrl", "loginOrigins", "captureOrigins",
    "capturePathPrefixes", "mode", "status", "evidenceUrl", "entryCheckedOn", "parserCheckedOn", "parserScope",
    "supports", "supportNote",
)
