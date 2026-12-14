package com.dawncourse.feature.import_module.catalog

import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.SchoolCatalogMode
import com.dawncourse.core.domain.model.SchoolCatalogStatus
import com.dawncourse.core.domain.model.SchoolCatalogUrls
import com.dawncourse.core.domain.model.ScriptSchoolContext

/** 第三方 SSO 可以继续用户发起的 HTTPS 登录导航，捕获权限仍只来自目录。 */
enum class SchoolNavigation { BLOCK, LOGIN_ONLY, CAPTURE_ALLOWED }

/** 页面采集与解析错误只暴露稳定短码，消息不含 URL、课表正文和签名材料。 */
class SchoolCatalogImportException(val errorCode: String, message: String) : RuntimeException(message)

/** 捕获结果携带已校验的学校与适配项身份，内容仅为课表 DOM 或强智字段投影。 */
class SchoolScheduleCapture internal constructor(
    internal val adapter: SchoolCatalogAdapter,
    internal val target: String,
    internal val input: String,
    internal val kind: Kind,
) {
    internal enum class Kind { HTML, QIANGZHI_GRID_JSON, PILOT_JSON }
}

/** WebView 以此区分导航和采集，使用 HTTPS 的站外 SSO 只允许导航。 */
object SchoolCapturePolicy {
    fun navigation(adapter: SchoolCatalogAdapter, url: String, isMainFrame: Boolean = true): SchoolNavigation {
        if (adapter.mode != SchoolCatalogMode.WEB || adapter.status == SchoolCatalogStatus.UNAVAILABLE ||
            SchoolCatalogUrls.httpsOrigin(url) == null
        ) return SchoolNavigation.BLOCK
        val recipeAllows = !PilotCapturePolicy.requiresRecipe(adapter) ||
            PilotCapturePolicy.isSupported(adapter) && SchoolCatalogUrls.httpsOrigin(url) == adapter.captureRecipe?.origin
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
        else -> "课表采集失败，请重试或选择文件导入"
    })
