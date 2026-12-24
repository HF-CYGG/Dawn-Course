package com.dawncourse.feature.import_module.engine

import com.dawncourse.core.domain.model.EduFingerprintCatalog
import com.dawncourse.core.domain.model.EduFingerprintV1
import com.dawncourse.core.domain.model.EduProbeSignal
import com.dawncourse.core.domain.model.PageFingerprint
import com.dawncourse.core.domain.model.SchoolSystemType
import com.dawncourse.feature.import_module.model.TimetableHtmlProvider

/** 教务类型的指纹匹配结果。学校身份与远程脚本准入分别检查。 */
internal data class EduFingerprintMatch(
    val ranked: List<EduSystemRank>,
    val topScore: Int,
    val canCorrect: Boolean,
    val revision: Int,
    val signals: List<String>,
    val isWebVpn: Boolean?,
) {
    val primarySystem: SchoolSystemType get() = ranked.firstOrNull()?.system ?: SchoolSystemType.UNKNOWN
    val systemForReport: SchoolSystemType get() = if (canCorrect) primarySystem else SchoolSystemType.UNKNOWN

    fun annotate(fingerprint: PageFingerprint): PageFingerprint = fingerprint.copy(
        signalSchemaVersion = EduFingerprintV1.SCHEMA_VERSION,
        catalogRevision = revision,
        signals = signals,
        isWebVpn = isWebVpn,
    )
}

internal data class EduSystemRank(val system: SchoolSystemType, val variant: String, val score: Int, val strong: Boolean)

/** 优先运行命中的随包实现，保留三大离线兜底。 */
internal fun smartFallbackProviders(ranked: List<SchoolSystemType>): List<TimetableHtmlProvider> =
    (ranked.mapNotNull(smartBuiltInProviders::get) + smartBuiltInProviders.values).distinct()

internal val smartBuiltInProviders = mapOf(
    SchoolSystemType.QIANGZHI to TimetableHtmlProvider.QIANGZHI,
    SchoolSystemType.ZF to TimetableHtmlProvider.ZHENGFANG,
    SchoolSystemType.KINGOSOFT to TimetableHtmlProvider.KINGOSOFT,
)

internal fun matchEduFingerprint(
    catalog: EduFingerprintCatalog,
    observed: Set<EduProbeSignal>,
    isWebVpn: Boolean?,
): EduFingerprintMatch {
    val strongSystems = mutableSetOf<SchoolSystemType>()
    val recognized = observed.filter(EduFingerprintV1::supports).toSet()
    val ranked = catalog.systems.mapNotNull { system ->
        system.variants.map { variant ->
            val signals = variant.signals.filter { it.probe in recognized }
            val strong = signals.any { it.strong }
            if (strong) strongSystems += system.systemType
            val score = signals.groupBy { it.probe.kind }.values.sumOf { kind -> kind.maxOf { it.weight } }
            EduSystemRank(system.systemType, variant.id, score.coerceAtMost(100), strong)
        }.minWithOrNull(compareByDescending<EduSystemRank> { it.score }.thenBy { it.variant })
    }.sortedWith(compareByDescending<EduSystemRank> { it.score }.thenBy { it.system.name })
    val first = ranked.firstOrNull()
    val secondScore = ranked.getOrNull(1)?.score ?: 0
    val canCorrect = first != null && first.score >= 85 && first.score - secondScore >= 20 && first.strong &&
        strongSystems.none { it != first.system }
    // v1 诊断只会发送 ID。若一个 ID 表示多个标志，须同时命中以免接收端把单一证据计两次。
    val reportIds = EduFingerprintV1.probes.groupBy { it.id }.filterValues { recognized.containsAll(it) }.keys
    return EduFingerprintMatch(
        ranked.filter { it.score >= 55 }, first?.score ?: 0, canCorrect, catalog.revision,
        EduFingerprintV1.reportSignals(reportIds), isWebVpn,
    )
}
