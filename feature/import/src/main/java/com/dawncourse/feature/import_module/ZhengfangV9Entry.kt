package com.dawncourse.feature.import_module

import android.webkit.WebView
import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.SchoolCatalogUrls
import com.dawncourse.feature.import_module.catalog.SchoolCapturePolicy
import com.dawncourse.feature.import_module.catalog.allowsTaishanZhengfangCapture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.URI

internal const val TAISHAN_ZHENGFANG_ORIGIN = "https://jw.tskjxy.edu.cn"
internal const val TAISHAN_ZHENGFANG_MOBILE_TERM = "$TAISHAN_ZHENGFANG_ORIGIN/jwglxt/kbcx/xskbcxMobile_cxXskbcxIndex.html"
internal const val TAISHAN_ZHENGFANG_MOBILE_OVERVIEW = "$TAISHAN_ZHENGFANG_ORIGIN/jwglxt/kbcx/xskbcxMobile_cxTimeTableIndex.html"
private const val TAISHAN_ZHENGFANG_DESKTOP_PERSONAL = "$TAISHAN_ZHENGFANG_ORIGIN/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html"

// 已知个人课表路由必须经过主文档确认，识别范围独立于实际来源授权。
internal val ZHENGFANG_DESKTOP_PATH = Regex("/(?:jwglxt/)?kbcx/xskbcx_cxXskbcxIndex\\.html", RegexOption.IGNORE_CASE)
internal val ZHENGFANG_MOBILE_PATH = Regex("/(?:jwglxt/)?kbcx/xskbcxMobile_[a-z]+\\.html", RegexOption.IGNORE_CASE)

/** 目录只允许泰山内置路径。通用入口以用户主动提交的来源为边界，站外 SSO 不能改变它。 */
internal fun allowsZhengfangV9Entry(adapter: SchoolCatalogAdapter?, entryKey: String?, currentUrl: String): Boolean {
    val origin = SchoolCatalogUrls.httpsOrigin(currentUrl) ?: return false
    return if (adapter == null) entryKey != null && importBrowserOriginModeKey(origin) == entryKey
    else adapter.allowsTaishanZhengfangCapture() && origin in adapter.captureOrigins
}

/** 学期明细只对官网的旧移动个人课表开启，仍受原入口的来源和目录路径约束。 */
internal fun allowsTaishanZhengfangMobileReview(adapter: SchoolCatalogAdapter?, entryKey: String?, url: String): Boolean =
    taishanZhengfangPage(url) == TAISHAN_ZHENGFANG_MOBILE_TERM &&
        allowsZhengfangV9Entry(adapter, entryKey, url) && (adapter == null || SchoolCapturePolicy.canCapture(adapter, url))

/** 新版查询仅属于泰山个人课表的精确主文档。调用前还须由采集器核对学期网格。 */
internal fun allowsTaishanZhengfangModernQuery(adapter: SchoolCatalogAdapter?, entryKey: String?, url: String): Boolean =
    taishanZhengfangPage(url) == TAISHAN_ZHENGFANG_MOBILE_OVERVIEW &&
        allowsZhengfangV9Entry(adapter, entryKey, url) && (adapter == null || SchoolCapturePolicy.canCapture(adapter, url))

/** 旧页恢复依赖同一入口仍可打开新版。通用入口还须选择正方或智能导入。 */
internal fun allowsTaishanZhengfangMobileControls(
    adapter: SchoolCatalogAdapter?,
    entryKey: String?,
    acceptsZhengfang: Boolean,
): Boolean = (adapter != null || acceptsZhengfang) &&
    allowsTaishanZhengfangModernQuery(adapter, entryKey, TAISHAN_ZHENGFANG_MOBILE_OVERVIEW)

/** 新版手机和电脑版个人课表可手动切换，固定目标不携带当前页面的查询和片段。 */
internal fun zhengfangV9MobileDetailsEntry(currentUrl: String, entryKey: String?, adapter: SchoolCatalogAdapter?): String? {
    val page = taishanZhengfangPage(currentUrl)
    if (page != TAISHAN_ZHENGFANG_MOBILE_OVERVIEW && page != TAISHAN_ZHENGFANG_DESKTOP_PERSONAL) return null
    if (adapter != null && !SchoolCapturePolicy.canCapture(adapter, currentUrl)) return null
    // 固定目标与来源同域，复用目标校验也约束当前入口的来源。
    return TAISHAN_ZHENGFANG_MOBILE_TERM.takeIf { allowsTaishanZhengfangMobileReview(adapter, entryKey, it) }
}

internal fun taishanZhengfangPage(url: String): String? {
    val origin = SchoolCatalogUrls.httpsOrigin(url)?.takeIf { it == TAISHAN_ZHENGFANG_ORIGIN } ?: return null
    return origin + URI(url).rawPath
}

/** 解析固定回执。网页提供的任意 URL、查询及片段都不会成为应用主动导航的目标。 */
internal fun zhengfangV9DesktopEntry(currentUrl: String, receipt: String?, adapter: SchoolCatalogAdapter?): String? {
    val origin = SchoolCatalogUrls.httpsOrigin(currentUrl) ?: return null
    val path = when (receipt) {
        "1", "5" -> "/kbcx/xskbcx_cxXskbcxIndex.html"
        "2", "6" -> "/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html"
        else -> return null
    }
    if (path == URI(currentUrl).rawPath) return null
    val menuQuery = if (receipt == "5" || receipt == "6") "?gnmkdm=N2151" else ""
    return (origin + path + menuQuery).takeIf { adapter == null || SchoolCapturePolicy.canCapture(adapter, it) }
}

/** 浏览器线程调用。等候回执期间由调用方校验主文档和请求所有权。 */
internal suspend fun readZhengfangV9Entry(webView: WebView, currentUrl: String): String? {
    val origin = SchoolCatalogUrls.httpsOrigin(currentUrl) ?: return null
    val path = URI(currentUrl).rawPath.ifEmpty { "/" }
    val source = withContext(Dispatchers.IO) {
        try {
            webView.context.assets.open("zhengfang_v9_entry.js").bufferedReader().use { it.readText() }
        } catch (_: IOException) {
            null
        }
    } ?: return null
    if (webView.url != currentUrl) return null
    return evaluateWebViewHintScript(webView, "($source)(${JSONObject.quote(origin)}, ${JSONObject.quote(path)})")
}
