package com.dawncourse.feature.import_module.catalog

import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.SchoolCatalogParserRef
import com.dawncourse.core.domain.model.SchoolCatalogMode
import com.dawncourse.core.domain.model.SchoolCatalogStatus
import com.dawncourse.core.domain.model.SchoolCatalogUrls
import com.dawncourse.core.domain.model.ScriptSchoolContext

/** 随包入口可继续 HTTPS SSO，签名新增入口只允许精确来源。 */
enum class SchoolNavigation { BLOCK, LOGIN_ONLY, CAPTURE_ALLOWED }

/** 页面采集与解析错误只暴露稳定短码，消息不含 URL、课表正文和签名材料。 */
class SchoolCatalogImportException(val errorCode: String, message: String) : RuntimeException(message)

/** 正方提取结果需要的显式确认。 */
internal enum class ZhengfangReviewKind {
    /** 学期和完整网格已校验，提醒用户检查表尾未排课程。 */
    DESKTOP,
    /** 学期取自页面选中项，须由用户核对刚查询的结果学期。 */
    MOBILE,
}

/** 捕获结果携带已校验的学校、适配项身份和结果学期。 */
class SchoolScheduleCapture internal constructor(
    internal val adapter: SchoolCatalogAdapter,
    internal val target: String,
    internal val input: String,
    internal val kind: Kind,
    internal val academicTerm: String? = null,
    internal val revision: String? = null,
    /** 兼容回执须经用户确认后才可解析，仍沿用正方合并预览。 */
    internal val reviewKind: ZhengfangReviewKind? = null,
    /** 新版查询回执只复核页面版本，不再执行采集请求。 */
    internal val queriedModern: Boolean = false,
    /** 采集开始时绑定的静态签名脚本，用于拒绝中途换包。 */
    internal val staticParser: SchoolCatalogParserRef? = null,
) {
    internal enum class Kind { HTML, QIANGZHI_GRID_JSON, PILOT_JSON, ZHENGFANG_V9 }

    /** 正方网页版可在同一 URL 内换学期，预览前重新读取并比较正文。 */
    internal val requiresVisibleRecheck: Boolean get() = kind == Kind.ZHENGFANG_V9

    internal fun matchesVisibleResult(other: SchoolScheduleCapture): Boolean =
        adapter == other.adapter && target == other.target && kind == other.kind &&
            academicTerm == other.academicTerm && input == other.input && revision == other.revision &&
            reviewKind == other.reviewKind && queriedModern == other.queriedModern && staticParser == other.staticParser
}

/** WebView 据此区分导航权限和采集权限。 */
object SchoolCapturePolicy {
    fun navigation(adapter: SchoolCatalogAdapter, url: String, isMainFrame: Boolean = true): SchoolNavigation {
        val origin = SchoolCatalogUrls.httpsOrigin(url) ?: return SchoolNavigation.BLOCK
        if (adapter.mode != SchoolCatalogMode.WEB || adapter.status == SchoolCatalogStatus.UNAVAILABLE) {
            return SchoolNavigation.BLOCK
        }
        if (adapter.requiredStaticParser != null && (origin !in adapter.loginOrigins || origin !in adapter.captureOrigins)) {
            return SchoolNavigation.BLOCK
        }
        val recipeAllows = !PilotCapturePolicy.requiresRecipe(adapter) ||
            PilotCapturePolicy.isSupported(adapter) && origin == adapter.captureRecipe?.origin
        return if (isMainFrame && recipeAllows && SchoolCatalogUrls.captureTarget(adapter, url) != null) {
            SchoolNavigation.CAPTURE_ALLOWED
        } else {
            SchoolNavigation.LOGIN_ONLY
        }
    }

    fun canCapture(adapter: SchoolCatalogAdapter, url: String, isMainFrame: Boolean = true): Boolean =
        navigation(adapter, url, isMainFrame) == SchoolNavigation.CAPTURE_ALLOWED

    /** 新开目录会话时要求初始入口属于该适配项的精确登录来源。 */
    fun canOpen(adapter: SchoolCatalogAdapter): Boolean =
        adapter.mode == SchoolCatalogMode.WEB && adapter.status != SchoolCatalogStatus.UNAVAILABLE &&
            adapter.loginUrl?.let { SchoolCatalogUrls.httpsOrigin(it) in adapter.loginOrigins } == true
}

/** 目录 provider 映射到项目现有内置脚本。 */
internal fun SchoolCatalogAdapter.catalogProvider(): String = ScriptSchoolContext.normalizeSystemType(provider)

/** 泰山的内置适配路径独立于已签名或带请求配方的适配器。 */
internal fun SchoolCatalogAdapter.allowsTaishanZhengfangCapture(): Boolean =
    id == "tskjxy-web" && schoolId == "taishan-university-of-science-and-technology" &&
        catalogProvider() == "ZF" && scriptPin == null && captureRecipe == null

internal fun schoolCaptureError(code: String): SchoolCatalogImportException =
    SchoolCatalogImportException(code, when (code) {
        "entry_mismatch" -> "当前入口不在学校适配范围内，请回到所选学校的课表页面"
        "semester_not_confirmed" -> "请先登录，并选择要导入的网页学期"
        "semester_unverified" -> "无法核实网页显示的学期，请在教务网页选择一个学期或改用文件导入"
        "semester_mismatch" -> "网页当前学期与已确认学期不符，请核对后重新导入"
        "unrecognized_page" -> "未识别到该校课表，请打开课表页面或改用文件导入"
        "capture_too_large" -> "课表内容过大，请缩小页面范围或改用文件导入"
        "script_untrusted" -> "学校脚本当前不可验证，请稍后刷新目录或改用文件导入"
        "no_courses" -> "未找到完整课程，请核对网页学期或改用文件导入"
        "other_schedule" -> "请返回个人课表。其他课表不能导入当前个人课表。"
        "login_required" -> "请先登录教务系统，再打开个人课表"
        "schedule_pending" -> "课表正文尚未确认，请等页面加载后重试，也可尝试电脑版或文件导入"
        "week_scope_unverified" -> "请切换到网页上的 学期课表 再提取，也可尝试电脑版或文件导入"
        "course_filter_active" -> "网页可能仍显示筛选后的课表。请刷新至无筛选的学期课表，或使用新版课表、文件导入"
        "incomplete_schedule" -> "课表有隐藏、分页、省略或结构缺项。请打开无筛选的完整学期课表，或使用文件导入"
        "desktop_unverified" -> "无法核实电脑版个人课表的正文。请使用无筛选的新版学期课表，或使用文件导入"
        "zhengfang_semester_unverified" -> "无法核实课程正文所属学期，请刷新个人课表，或尝试电脑版、文件导入"
        "zhengfang_semester_mismatch" -> "课程正文的学期与所选学期不符，请等待更新，也可尝试电脑版或文件导入"
        "zhengfang_unrecognized_page", "zhengfang_capture_failed" ->
            "无法读取完整个人课表，请切换到网页上的 学期课表，也可尝试电脑版或文件导入"
        else -> "课表采集失败，请重试或选择文件导入"
    })
