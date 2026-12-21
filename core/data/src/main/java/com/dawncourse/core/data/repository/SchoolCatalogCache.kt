package com.dawncourse.core.data.repository

import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.SchoolCatalogMode
import com.dawncourse.core.domain.model.SchoolCatalogRecipeKind
import com.dawncourse.core.domain.model.SchoolCatalogRefreshIssue
import com.dawncourse.core.domain.model.SchoolCatalogSnapshot
import com.dawncourse.core.domain.model.SchoolCatalogStatus
import com.google.gson.JsonPrimitive
import okhttp3.HttpUrl

internal const val MAX_CATALOG_CHAIN_LENGTH = 8
internal const val CATALOG_CACHE_BYTES = (SCHOOL_CATALOG_MAX_BYTES + 256) * MAX_CATALOG_CHAIN_LENGTH
/** 有 V3 残留但没有可靠的高水位时，任何网络修订都无法证明自己更新。 */
internal const val UNKNOWN_CATALOG_RECOVERY_FLOOR = Long.MAX_VALUE

/** 本地缓存状态。损坏链只展示可用的文件条目，恢复联网需更新的签名全量。 */
internal data class CatalogCache(
    val snapshot: SchoolCatalogSnapshot,
    val envelopes: List<ByteArray> = emptyList(),
    val minimumFullRevision: Long? = null,
    val recoveryEnvelope: ByteArray? = null,
    // 夹具授权来自本进程的一次真实回环 TLS 响应，磁盘签名链本身不会恢复此授权。
    val cugFixtureOrigin: HttpUrl? = null,
) {
    fun withIssue(issue: SchoolCatalogRefreshIssue) = copy(snapshot = snapshot.copy(refreshIssue = issue))
}

/** 冷启只信可重验的签名链。全量信封自身是基线，不依赖安装包内目录的修订号。 */
internal fun restoreCatalogCache(
    bundled: SchoolCatalogSnapshot,
    bytes: ByteArray,
    codec: SchoolCatalogCodec,
    version: Int = 2,
    checkSnapshot: (SchoolCatalogSnapshot) -> Unit = {},
): CatalogCache {
    val records = runCatching {
        readCatalogObject(bytes, CATALOG_CACHE_BYTES).getAsJsonArray("updates")
            .also { require(it.size() in 1..MAX_CATALOG_CHAIN_LENGTH) }
    }.getOrElse { return recoverCatalogCache(bundled) }
    var head = bundled
    var highestSignedRevision: Long? = null
    var incomplete = false
    val envelopes = mutableListOf<ByteArray>()
    for ((index, record) in records.withIndex()) {
        val envelope = (record as? JsonPrimitive)?.takeIf { it.isString }?.asString?.toByteArray(Charsets.UTF_8)
        if (envelope == null) {
            incomplete = true
            continue
        }
        val update = runCatching { codec.decodeSigned(envelope, version) }.getOrNull()
        if (update == null) {
            incomplete = true
            continue
        }
        if (version == 2) highestSignedRevision = maxOf(highestSignedRevision ?: 0, update.snapshot.revision)
        if (incomplete) continue
        val next = runCatching {
            val snapshot = if (index == 0) {
                require(update.baseRevision == null)
                update.snapshot
            } else {
                applyCatalogUpdate(head, update)
            }
            checkSnapshot(snapshot)
            snapshot
        }.getOrNull()
        if (next == null) {
            incomplete = true
        } else {
            head = next
            envelopes.add(envelope)
            if (version == 3) highestSignedRevision = head.revision
        }
    }
    return if (incomplete) {
        recoverCatalogCache(bundled, head, highestSignedRevision ?: bundled.revision).copy(
            recoveryEnvelope = envelopes.lastOrNull().takeIf { version == 3 },
        )
    } else {
        CatalogCache(head, envelopes)
    }
}

/** 较新 APK 的新增文件入口可离线使用；签名目录仍决定所有重名条目和 Web 权限。 */
internal fun catalogWithBundledFiles(
    snapshot: SchoolCatalogSnapshot,
    bundled: SchoolCatalogSnapshot,
): SchoolCatalogSnapshot {
    if (snapshot.version == 3 || snapshot.revision >= bundled.revision) return snapshot
    val existingIds = snapshot.adapters.map { it.id }.toSet()
    val files = bundled.adapters.filter { it.mode == SchoolCatalogMode.FILE && it.id !in existingIds }
    if (files.isEmpty()) return snapshot
    val fileSchools = files.map { it.schoolId }.toSet()
    val knownSchools = snapshot.schools.map { it.id }.toSet()
    return snapshot.copy(
        schools = snapshot.schools + bundled.schools.filter { it.id in fileSchools && it.id !in knownSchools },
        adapters = snapshot.adapters + files,
    )
}

/** 可选 APK 预览只补新 ID，清除入口和脚本字段且不触碰签名链。 */
internal fun catalogWithUpstreamPreview(snapshot: SchoolCatalogSnapshot, preview: SchoolCatalogSnapshot?): SchoolCatalogSnapshot {
    if (preview?.version != 2) return snapshot
    val existingAdapters = snapshot.adapters.map { it.id }.toSet()
    val adapters = preview.adapters.filter { adapter ->
        adapter.id !in existingAdapters && adapter.status in setOf(SchoolCatalogStatus.PENDING, SchoolCatalogStatus.UNAVAILABLE)
    }.map { it.displayOnly(it.status) }
    val existingSchools = snapshot.schools.map { it.id }.toSet()
    val newSchoolIds = adapters.map { it.schoolId }.toSet() - existingSchools
    return snapshot.copy(
        schools = snapshot.schools + preview.schools.filter { it.id in newSchoolIds },
        adapters = snapshot.adapters + adapters,
    )
}

/** V3 链不可用时只启用 APK 已知的文件入口，签名残片和预览都只参与展示。 */
internal fun upstreamRecoveryView(
    snapshot: SchoolCatalogSnapshot,
    bundled: SchoolCatalogSnapshot,
    preview: SchoolCatalogSnapshot?,
): SchoolCatalogSnapshot {
    val files = bundled.adapters.filter { it.mode == SchoolCatalogMode.FILE }
    val fileIds = files.mapTo(mutableSetOf()) { it.id }
    val fileSchools = files.mapTo(mutableSetOf()) { it.schoolId }
    val schools = snapshot.schools + bundled.schools.filter { it.id in fileSchools && snapshot.schools.none { row -> row.id == it.id } }
    val adapters = files + snapshot.adapters.filterNot { it.id in fileIds }
        .map { it.displayOnly(SchoolCatalogStatus.UNAVAILABLE) }
    return catalogWithUpstreamPreview(snapshot.copy(schools = schools, adapters = adapters), preview)
}

/** 到期的已签目录仍可用于文件导入和信息展示。 */
internal fun SchoolCatalogSnapshot.withInactiveWeb() = copy(adapters = adapters.map {
    if (it.mode == SchoolCatalogMode.WEB) it.displayOnly(SchoolCatalogStatus.UNAVAILABLE) else it
})

/** 生产和冷启视图保留学校资料，只有当前回环 TLS 授权能提供 CUG 夹具能力。 */
internal fun SchoolCatalogSnapshot.withInactiveCugFixtures() = copy(adapters = adapters.map {
    if (it.captureRecipe?.kind == SchoolCatalogRecipeKind.CUG_UNDERGRAD) {
        it.displayOnly(SchoolCatalogStatus.UNAVAILABLE)
    } else {
        it
    }
})

internal fun SchoolCatalogAdapter.displayOnly(status: SchoolCatalogStatus) = copy(
    status = status, loginUrl = null, loginOrigins = emptyList(), captureOrigins = emptyList(),
    capturePathPrefixes = emptyList(), scriptPin = null, scriptSchoolId = null, captureRecipe = null,
    parserCheckedOn = null, parserScope = null, supports = emptyList(), requiredStaticParser = null,
)

/** 损坏时保留可信前缀和包内文件入口，所有 Web 入口等待新的签名全量。 */
internal fun recoverCatalogCache(
    bundled: SchoolCatalogSnapshot,
    verified: SchoolCatalogSnapshot = bundled,
    floor: Long = bundled.revision,
): CatalogCache {
    val schools = (bundled.schools + verified.schools).associateBy { it.id }.values.toList()
    val adapters = (bundled.adapters + verified.adapters).associateBy { it.id }.values.map { adapter ->
        if (adapter.mode == SchoolCatalogMode.WEB) {
            adapter.copy(status = SchoolCatalogStatus.UNAVAILABLE, captureRecipe = null)
        } else {
            adapter
        }
    }
    return CatalogCache(
        snapshot = verified.copy(schools = schools, adapters = adapters, refreshIssue = SchoolCatalogRefreshIssue.CACHE_UNAVAILABLE),
        minimumFullRevision = floor,
    )
}
