package com.dawncourse.core.data.repository

import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.SchoolCatalogCaptureRecipe
import com.dawncourse.core.domain.model.SchoolCatalogMode
import com.dawncourse.core.domain.model.SchoolCatalogRecipeKind
import com.dawncourse.core.domain.model.SchoolCatalogRecipeRequest
import com.dawncourse.core.domain.model.SchoolCatalogStatus
import com.dawncourse.core.domain.model.SchoolCatalogUrls

/** 目录的签名只能启用 APK 已批准的学校、脚本轨道和精确请求。 */
internal fun validateCaptureRecipe(adapter: SchoolCatalogAdapter, recipe: SchoolCatalogCaptureRecipe) {
    val contract = when (recipe.kind) {
        SchoolCatalogRecipeKind.CUG_UNDERGRAD -> cug
        SchoolCatalogRecipeKind.MKU_TIMETABLE -> mku
    }
    require(adapter.id in contract.adapterIds && adapter.schoolId == contract.schoolId &&
        adapter.provider == contract.provider && adapter.studentType == "undergraduate")
    require(adapter.mode == SchoolCatalogMode.WEB &&
        adapter.status in setOf(SchoolCatalogStatus.TRIAL, SchoolCatalogStatus.VERIFIED))
    val pin = requireNotNull(adapter.scriptPin)
    require((adapter.scriptSchoolId ?: adapter.schoolId) == contract.schoolId &&
        pin.scriptKey == "parser/parsers/${contract.scriptName}/school/${contract.schoolId}" &&
        isCatalogReleaseId(pin.releaseId))
    require(recipe.origin == contract.origin && recipe.termEvidence == contract.termEvidence &&
        adapter.captureOrigins == listOf(contract.origin) && adapter.loginOrigins.all { it in contract.loginOrigins })
    require(recipe.requests.distinctBy { it.id }.size == recipe.requests.size &&
        recipe.requests.all { it in contract.requests } && recipe.requests.containsAll(contract.requests.take(2)))
    require(adapter.capturePathPrefixes.isNotEmpty() && adapter.capturePathPrefixes.all { prefix ->
        prefix == contract.pathPrefix || prefix == "${contract.pathPrefix}/" ||
            contract.requests.any { it.path == prefix }
    })
    require(recipe.requests.all { request ->
        val url = contract.origin + request.path
        SchoolCatalogUrls.captureTarget(adapter, url) == url
    })
}

/** 请求前两项为必选，后续项可按发布需要省略。 */
private data class RecipeContract(
    val adapterIds: Set<String>,
    val schoolId: String,
    val provider: String,
    val scriptName: String,
    val origin: String,
    val loginOrigins: Set<String>,
    val pathPrefix: String,
    val termEvidence: String,
    val requests: List<SchoolCatalogRecipeRequest>,
)

private val releaseSegment = Regex("[A-Za-z0-9_.-]{1,128}")

/** 目录 pin 和静态路径必须识别相同的单路径段 release ID。 */
internal fun isCatalogReleaseId(value: String): Boolean =
    releaseSegment.matches(value) && value != "." && ".." !in value

private val cug = RecipeContract(
    setOf("cug-nanwangshan-ug", "cug-weilaicheng-ug"), "china-university-of-geosciences-wuhan", "zhengfang",
    "cug-01.js", "https://jwgl.cug.edu.cn", setOf("https://i.cug.edu.cn", "https://sfrz.cug.edu.cn", "https://jwgl.cug.edu.cn"),
    "/jwglxt", "cug-result-term", listOf(
        SchoolCatalogRecipeRequest("terms", "GET", "/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html"),
        SchoolCatalogRecipeRequest("courses", "POST", "/jwglxt/kbcx/xskbcx_cxXsgrkb.html"),
        SchoolCatalogRecipeRequest("calendar", "POST", "/jwglxt/kbcx/xskbcxZccx_cxZcByXnxq.html"),
    ),
)
private val mku = RecipeContract(
    setOf("mku-web"), "minnan-university-of-science-and-technology", "qiangzhi", "mku-01.js",
    "https://jwgl.mku.edu.cn", setOf("https://jwgl.mku.edu.cn"), "/jsxsd", "mku-result-selected", listOf(
        SchoolCatalogRecipeRequest("terms", "GET", "/jsxsd/xskb/xskb_list.do"),
        SchoolCatalogRecipeRequest("courses", "GET", "/jsxsd/xskb/xskb_list.do"),
        SchoolCatalogRecipeRequest("weeks", "GET", "/jsxsd/xskb/jxzlzc_xnxq_ajax"),
        SchoolCatalogRecipeRequest("calendar", "GET", "/jsxsd/framework/xsMainV.htmlx"),
    ),
)
