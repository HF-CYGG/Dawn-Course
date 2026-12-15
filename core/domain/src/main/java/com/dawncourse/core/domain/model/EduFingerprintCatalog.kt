package com.dawncourse.core.domain.model

import java.net.URI
import java.time.Instant
import java.util.Locale

/** v1 目录可调整评分，APK 固定可观测的标志及其所属系统。 */
enum class EduSignalKind { ROUTE, SELECTOR, GLOBAL, STRUCTURE }

data class EduProbeSignal(val systemType: String, val id: String, val kind: EduSignalKind, val value: String)

object EduFingerprintV1 {
    const val SCHEMA_VERSION = 1
    const val MAX_REPORTED_SIGNALS = 32

    val probes = listOf(
        EduProbeSignal("ZF", "zf.jwglxt", EduSignalKind.ROUTE, "jwglxt"),
        EduProbeSignal("ZF", "zf.xskbcx_index", EduSignalKind.ROUTE, "xskbcx_cxxskbcxindex.html"),
        EduProbeSignal("ZF", "zf.kbgrid", EduSignalKind.SELECTOR, "#kbgrid_table_0"),
        EduProbeSignal("ZF", "zf.timetable_con", EduSignalKind.SELECTOR, ".timetable_con"),
        EduProbeSignal("ZF", "zf.xskbcx", EduSignalKind.GLOBAL, "xskbcx"),
        EduProbeSignal("ZF", "zf.xskbcx_aspx", EduSignalKind.ROUTE, "xskbcx.aspx"),
        EduProbeSignal("ZF", "zf.table1", EduSignalKind.SELECTOR, "#Table1"),
        EduProbeSignal("ZF", "zf.dopostback", EduSignalKind.GLOBAL, "__doPostBack"),
        EduProbeSignal("ZF", "zf.zfca", EduSignalKind.ROUTE, "zfca"),
        EduProbeSignal("ZF", "zf.cx_xskb", EduSignalKind.ROUTE, "cx_xskb"),
        EduProbeSignal("ZF", "zf.kblist", EduSignalKind.SELECTOR, "#kblist"),
        EduProbeSignal("QIANGZHI", "qiangzhi.jsxsd", EduSignalKind.ROUTE, "jsxsd"),
        EduProbeSignal("QIANGZHI", "qiangzhi.xskb_list_do", EduSignalKind.ROUTE, "xskb_list.do"),
        EduProbeSignal("QIANGZHI", "qiangzhi.kbtable", EduSignalKind.SELECTOR, "#kbtable"),
        EduProbeSignal("QIANGZHI", "qiangzhi.kbcontent", EduSignalKind.SELECTOR, ".kbcontent"),
        EduProbeSignal("QIANGZHI", "qiangzhi.kbcx_azc", EduSignalKind.ROUTE, "kbcx_azc"),
        EduProbeSignal("QIANGZHI", "qiangzhi.kbcontent1", EduSignalKind.SELECTOR, ".kbcontent1"),
        EduProbeSignal("QIANGZHI", "qiangzhi.kbtable_global", EduSignalKind.GLOBAL, "kbtable"),
        EduProbeSignal("KINGOSOFT", "kingosoft.jwweb", EduSignalKind.ROUTE, "jwweb"),
        EduProbeSignal("KINGOSOFT", "kingosoft.kbfb_classsel", EduSignalKind.ROUTE, "kbfb_classsel.aspx"),
        EduProbeSignal("KINGOSOFT", "kingosoft.pagerept", EduSignalKind.SELECTOR, "#PageRept"),
        EduProbeSignal("KINGOSOFT", "kingosoft.encrypt", EduSignalKind.GLOBAL, "setKingoEncrypt"),
        EduProbeSignal("SHUWEI", "shuwei.eams", EduSignalKind.ROUTE, "eams"),
        EduProbeSignal("SHUWEI", "shuwei.eams5_student", EduSignalKind.ROUTE, "eams5-student"),
        EduProbeSignal("SHUWEI", "shuwei.coursetableforstd", EduSignalKind.ROUTE, "coursetableforstd.action"),
        EduProbeSignal("SHUWEI", "shuwei.eams_ui", EduSignalKind.SELECTOR, ".eams-ui"),
        EduProbeSignal("SHUWEI", "shuwei.taskactivity", EduSignalKind.GLOBAL, "TaskActivity"),
        EduProbeSignal("URP", "urp.thissemestercurriculum", EduSignalKind.ROUTE, "thissemestercurriculum"),
        EduProbeSignal("URP", "urp.curriculum", EduSignalKind.SELECTOR, "#thisSemesterCurriculum"),
        EduProbeSignal("URP", "urp.timeandplacelist", EduSignalKind.GLOBAL, "timeAndPlaceList"),
        EduProbeSignal("URP", "urp.xkaction", EduSignalKind.ROUTE, "xkaction.do"),
        EduProbeSignal("URP", "urp.displaytag", EduSignalKind.SELECTOR, ".displaytag"),
        EduProbeSignal("URP", "urp.xkaction_global", EduSignalKind.GLOBAL, "xkAction"),
        EduProbeSignal("WISEDU", "wisedu.wdkb", EduSignalKind.ROUTE, "wdkb"),
        EduProbeSignal("WISEDU", "wisedu.xskcbapp", EduSignalKind.ROUTE, "xskcbapp"),
        EduProbeSignal("WISEDU", "wisedu.wdkb_element", EduSignalKind.SELECTOR, "#wdkb"),
        EduProbeSignal("WISEDU", "wisedu.xszxkb", EduSignalKind.GLOBAL, "xszxkb"),
        EduProbeSignal("CHAOXING", "chaoxing.curriculum", EduSignalKind.SELECTOR, ".cx-curriculum"),
        EduProbeSignal("CHAOXING", "chaoxing.chaoxing", EduSignalKind.GLOBAL, "chaoxing"),
        EduProbeSignal("QIDI", "qidi.qdjw", EduSignalKind.ROUTE, "qdjw"),
        EduProbeSignal("QIDI", "qidi.qidi", EduSignalKind.SELECTOR, "#qidi"),
        EduProbeSignal("QIDI", "qidi.qidi_global", EduSignalKind.GLOBAL, "qidi"),
        EduProbeSignal("LIANYI", "lianyi.lyuap", EduSignalKind.ROUTE, "lyuap"),
        EduProbeSignal("LIANYI", "lianyi.ly_jw", EduSignalKind.ROUTE, "ly-jw"),
        EduProbeSignal("LIANYI", "lianyi.lianyi", EduSignalKind.SELECTOR, "#lianyi"),
        EduProbeSignal("LIANYI", "lianyi.lyuap_global", EduSignalKind.GLOBAL, "lyuap"),
        EduProbeSignal("QINGYUAN", "qingyuan.qyxx", EduSignalKind.ROUTE, "qyxx"),
        EduProbeSignal("QINGYUAN", "qingyuan.qingyuan", EduSignalKind.SELECTOR, "#qingyuan"),
        EduProbeSignal("QINGYUAN", "qingyuan.qingyuan_global", EduSignalKind.GLOBAL, "qingyuan"),
        EduProbeSignal("YUYOU", "yuyou.yuyou", EduSignalKind.ROUTE, "yuyou"),
        EduProbeSignal("YUYOU", "yuyou.yuyou_element", EduSignalKind.SELECTOR, "#yuyou"),
        EduProbeSignal("YUYOU", "yuyou.yuyou_global", EduSignalKind.GLOBAL, "yuyou"),
        EduProbeSignal("NEUSOFT", "neusoft.neuedu.route", EduSignalKind.ROUTE, "neuedu"),
        EduProbeSignal("NEUSOFT", "neusoft.neuedu.selector", EduSignalKind.SELECTOR, "#neuedu"),
        EduProbeSignal("NEUSOFT", "neusoft.neusoft", EduSignalKind.GLOBAL, "neusoft"),
    )
    private val supported = probes.toSet()
    private val reportIds = probes.mapTo(hashSetOf()) { it.id }

    fun supports(probe: EduProbeSignal): Boolean = probe in supported

    /** 诊断序列化再次按 APK 白名单过滤，服务端目录不能新增可发送值。 */
    fun reportSignals(signals: Iterable<String>): List<String> =
        signals.asSequence().filter { it in reportIds }.distinct().sorted().take(MAX_REPORTED_SIGNALS).toList()
}

data class EduFingerprintSignal(val probe: EduProbeSignal, val weight: Int, val strong: Boolean)
data class EduFingerprintVariant(val id: String, val isModified: Boolean, val signals: List<EduFingerprintSignal>)
data class EduFingerprintSystem(
    val systemType: SchoolSystemType,
    val displayName: String,
    val isThreeMajor: Boolean,
    val defaultParser: String?,
    val variants: List<EduFingerprintVariant>,
)

data class EduSchoolDomain(
    val rootDomain: String,
    val schoolId: String,
    val name: String,
    val aliases: List<String>,
    val sourceUrl: String,
) {
    fun matches(host: String): Boolean = sequenceOf(rootDomain).plus(aliases).any { domain ->
        host == domain || host.endsWith(".$domain")
    }
}

data class EduFingerprintCatalog(
    val revision: Int,
    val expiresAt: Instant,
    val systems: List<EduFingerprintSystem>,
    val schools: List<EduSchoolDomain>,
) {
    /** 只接受目录里可核实的域名归属。未知 edu.cn 根域只有身份，不提供提示名称。 */
    fun schoolFor(url: String): EduSchoolIdentity? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        if ((!uri.scheme.equals("https", true) && !uri.scheme.equals("http", true)) || uri.rawUserInfo != null) return null
        val host = uri.host?.trimEnd('.')?.lowercase(Locale.ROOT) ?: return null
        val matches = schools.filter { it.matches(host) }
        if (matches.isNotEmpty()) {
            return matches.map { EduSchoolIdentity(it.schoolId, it.name) }.distinct().singleOrNull()
        }
        val labels = host.split('.')
        return if (labels.size >= 3 && host.endsWith(".edu.cn")) {
            EduSchoolIdentity("edu:${labels.takeLast(3).joinToString(".")}", null)
        } else null
    }
}

data class EduSchoolIdentity(val id: String, val name: String?)
