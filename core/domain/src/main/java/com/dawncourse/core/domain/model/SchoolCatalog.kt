package com.dawncourse.core.domain.model

import java.time.Instant
import java.time.LocalDate

/** 目录中的学校身份。多个学生类型、校区或教务入口共享学校 ID。 */
data class SchoolCatalogSchool(val id: String, val name: String, val aliases: List<String>)

enum class SchoolCatalogMode { WEB, FILE }
enum class SchoolCatalogStatus { PENDING, TRIAL, VERIFIED, UNAVAILABLE }
enum class SchoolCatalogSource { BUNDLED, SIGNED_CACHE }
enum class SchoolCatalogRefreshIssue { NETWORK, INVALID_SIGNATURE, INVALID_UPDATE, CACHE_UNAVAILABLE }

/** 受信目录绑定的不可变学校脚本版本和正文摘要。 */
data class SchoolCatalogScriptPin(val scriptKey: String, val releaseId: String, val sha256: String)

/** APK 产出的课表正文投影，供静态签名解析器消费。 */
enum class SchoolCatalogCaptureKind(val wire: String, val provider: String) {
    /** 强智服务返回的网格正文，学期已与同一响应核对。 */
    QIANGZHI_GRID_JSON("qiangzhi_grid_json", "QIANGZHI"),
    /** 泰山正方个人课表回执，保留学期与页面复核。 */
    ZHENGFANG_V9("zhengfang_v9", "ZF"),
}

/**
 * 静态签名清单中的解析器引用，独立于旧脚本发布 pin。
 *
 * @property revision 签名清单修订，用于阻止跨快照使用。
 * @property sha256 完整脚本对象的摘要。
 * @property captureKind APK 必须提供的课表输入种类。
 */
data class SchoolCatalogParserRef(val revision: Long, val sha256: String, val captureKind: SchoolCatalogCaptureKind)

/** 已核验身份、摘要和运行版本的本地解析脚本。 */
data class SchoolCatalogStaticParser(val reference: SchoolCatalogParserRef, val source: String)

/** APK 支持的课表请求契约。Wire 名称独立于枚举常量。 */
enum class SchoolCatalogRecipeKind(val wire: String) {
    CUG_UNDERGRAD("cug-undergrad"),
    MKU_TIMETABLE("mku-timetable"),
}

/** 单个请求的精确端点。参数和请求体由 APK 内的契约生成。 */
data class SchoolCatalogRecipeRequest(val id: String, val method: String, val path: String)

/** 受信目录声明的采集能力，校验通过后才能交给客户端执行。 */
data class SchoolCatalogCaptureRecipe(
    val kind: SchoolCatalogRecipeKind,
    val origin: String,
    val termEvidence: String,
    val requests: List<SchoolCatalogRecipeRequest>,
)

/** 课表入口及其网络边界。登录来源与可捕获来源分别声明。 */
data class SchoolCatalogAdapter(
    val id: String,
    val schoolId: String,
    val name: String,
    val studentType: String,
    val campus: String?,
    val provider: String,
    val loginUrl: String?,
    val loginOrigins: List<String>,
    val captureOrigins: List<String>,
    val capturePathPrefixes: List<String>,
    val mode: SchoolCatalogMode,
    val status: SchoolCatalogStatus,
    val evidenceUrl: String?,
    val entryCheckedOn: LocalDate?,
    val parserCheckedOn: LocalDate?,
    val parserScope: String? = null,
    val supports: List<String> = emptyList(),
    val scriptPin: SchoolCatalogScriptPin? = null,
    val scriptSchoolId: String? = null,
    val supportNote: String? = null,
    val captureRecipe: SchoolCatalogCaptureRecipe? = null,
    /** 上游仓库标识，仅用于展示。 */
    val sourceRepository: String? = null,
    /** 上游不可变修订，仅用于展示。 */
    val sourceRevision: String? = null,
    /** 上游维护者，仅用于展示。 */
    val sourceMaintainer: String? = null,
    /** 完全相同产物的其他受认可出处，仅用于展示。 */
    val sourceRepositories: List<String> = emptyList(),
    /** 仅签名静态目录启用的新入口携带此引用，失效时整个入口停止导入。 */
    val requiredStaticParser: SchoolCatalogParserRef? = null,
)

/** 最新可用目录。过期、离线及更新异常通过状态呈现，调用方可继续显示已有条目。 */
data class SchoolCatalogSnapshot(
    val version: Int,
    val revision: Long,
    val schools: List<SchoolCatalogSchool>,
    val adapters: List<SchoolCatalogAdapter>,
    val source: SchoolCatalogSource,
    val expiresAt: Instant? = null,
    val isStale: Boolean = false,
    val refreshIssue: SchoolCatalogRefreshIssue? = null,
)

/** 固定学校脚本必须同时匹配发布身份、学校作用域和声明的教务类型。 */
fun SchoolCatalogAdapter.matchesScriptPin(descriptor: RemoteScriptDescriptor): Boolean {
    val pin = scriptPin ?: return false
    val scope = scriptSchoolId ?: schoolId
    val system = ScriptSchoolContext.normalizeSystemType(provider)
    return mode == SchoolCatalogMode.WEB && status != SchoolCatalogStatus.UNAVAILABLE &&
        descriptor.targetType == "parser" && descriptor.category == "parsers" &&
        descriptor.scopeKind == "school" && descriptor.scopeId == scope &&
        (descriptor.schoolIds.isEmpty() || scope in descriptor.schoolIds) &&
        (descriptor.schoolSystemType == "UNKNOWN" || descriptor.schoolSystemType == system) &&
        (descriptor.schoolSystemTypes.isEmpty() || system in descriptor.schoolSystemTypes) &&
        !descriptor.killSwitch && descriptor.version > 0 &&
        descriptor.scriptKey == pin.scriptKey && descriptor.releaseId == pin.releaseId &&
        descriptor.sha256.equals(pin.sha256, ignoreCase = true)
}
