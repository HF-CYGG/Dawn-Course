package com.dawncourse.core.data.repository

import com.dawncourse.core.domain.model.EduFingerprintCatalog
import com.dawncourse.core.domain.model.SchoolCatalogSnapshot
import com.dawncourse.core.domain.model.SchoolCatalogStatus
import java.time.Instant

/** 完整验签快照中的业务数据，原始对象只保留在缓存文件中。 */
internal data class StaticAndroidRelease(
    val manifest: StaticAndroidManifest,
    val directory: SchoolCatalogSnapshot,
    val fingerprints: EduFingerprintCatalog,
    val swapAdapterIds: Set<String>,
) {
    fun isCurrent(now: Instant): Boolean = manifest.isCurrent(now) &&
        directory.expiresAt?.let { it > now } != false && fingerprints.expiresAt > now

    /** 远程规则只能调整 APK 已批准的适配器。 */
    fun shouldSwap(adapterId: String, trustedAdapterIds: Set<String>): Boolean =
        adapterId in trustedAdapterIds && adapterId in swapAdapterIds
}

internal val staticDirectoryCodec = SchoolCatalogCodec("")
internal val staticFingerprintCodec = EduFingerprintCodec(ScriptRsaSignature(""))

/** 对象必须按清单规定的固定顺序校验和解析，任一对象异常即拒绝整批。 */
internal fun decodeStaticResources(manifest: StaticAndroidManifest, objects: List<ByteArray>): StaticAndroidRelease {
    require(objects.size == manifest.resources.size)
    manifest.resources.zip(objects).forEach { (descriptor, bytes) -> descriptor.verify(bytes) }
    val (directory, fingerprints, rules) = objects
    val root = readCatalogObject(rules, STATIC_RESOURCE_LIMIT)
    require(root.keySet() == setOf("schemaVersion", "rules") && root.staticInteger("schemaVersion") == 1L)
    val rows = root.getAsJsonArray("rules").also { require(it.size() <= 2_000) }
    val swaps = rows.map { element ->
        val row = element.asJsonObject
        require(row.keySet() == setOf("adapterId", "kind") && row.staticString("kind") == "swap-teacher-location")
        row.staticString("adapterId").also { require(schoolCatalogStableId.matches(it)) }
    }.toSet()
    require(swaps.size == rows.size())
    return StaticAndroidRelease(
        manifest,
        staticDirectoryCodec.decodeStaticDirectory(directory),
        staticFingerprintCodec.decodeStaticCatalog(fingerprints),
        swaps,
    )
}

/** 既有适配器由 APK 授权，新条目一律仅展示。 */
internal fun projectStaticDirectory(
    bundled: SchoolCatalogSnapshot,
    remote: SchoolCatalogSnapshot?,
    preview: SchoolCatalogSnapshot?,
): SchoolCatalogSnapshot {
    // APK 目录可保留已审核入口，旧发布 pin 不再作为本地脚本能力标识。
    val local = bundled.copy(adapters = bundled.adapters.map { it.copy(scriptPin = null) }).withInactiveCugFixtures()
    if (remote == null) return catalogWithUpstreamPreview(local, preview)
    val localSchoolIds = local.schools.mapTo(hashSetOf()) { it.id }
    val localAdapterIds = local.adapters.mapTo(hashSetOf()) { it.id }
    val remoteSchools = remote.schools.associateBy { it.id }
    val knownSchools = local.schools.map { school ->
        val publicInfo = remoteSchools[school.id] ?: return@map school
        // 保留旧名称和别名的可检索性。入口与账号作用域仍来自下方 APK 适配器。
        publicInfo.copy(aliases = (school.aliases + publicInfo.aliases + school.name)
            .distinct().filterNot { it == publicInfo.name })
    }
    val projected = remote.copy(
        schools = knownSchools + remote.schools.filterNot { it.id in localSchoolIds },
        adapters = local.adapters + remote.adapters.filterNot { it.id in localAdapterIds }.map {
            it.displayOnly(SchoolCatalogStatus.UNAVAILABLE).copy(evidenceUrl = null, entryCheckedOn = null)
        },
    )
    return catalogWithUpstreamPreview(projected, preview)
}

/** 调整探针评分时保留 APK 自己的解析器选择和本地学校域名资料。 */
internal fun projectStaticFingerprints(
    bundled: EduFingerprintCatalog,
    remote: EduFingerprintCatalog?,
): EduFingerprintCatalog {
    if (remote == null) return bundled
    val builtInSystems = bundled.systems.associateBy { it.systemType }
    val knownDomains = bundled.schools.flatMap { listOf(it.rootDomain) + it.aliases }.toSet()
    val systems = remote.systems.mapNotNull { incoming ->
        builtInSystems[incoming.systemType]?.copy(variants = incoming.variants)
    }.associateBy { it.systemType }
    return remote.copy(
        systems = bundled.systems.map { systems[it.systemType] ?: it },
        schools = bundled.schools + remote.schools.filter { school ->
            (listOf(school.rootDomain) + school.aliases).none(knownDomains::contains)
        },
    )
}
