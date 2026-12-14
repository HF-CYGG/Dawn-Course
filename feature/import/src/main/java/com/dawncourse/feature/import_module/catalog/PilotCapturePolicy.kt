package com.dawncourse.feature.import_module.catalog

import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.SchoolCatalogRecipeKind
import com.dawncourse.core.domain.model.SchoolCatalogRecipeRequest
import com.dawncourse.core.domain.model.SchoolCatalogSnapshot
import com.dawncourse.core.domain.model.SchoolCatalogSource
import com.dawncourse.core.domain.model.SchoolCatalogStatus
import org.json.JSONArray
import org.json.JSONObject

/** APK 固定试点的校区、来源、证明类型、端点、方法和参数。目录只选择已支持能力。 */
internal object PilotCapturePolicy {
    // 合成回放使用该候选来源。生产目录的 CUG 试点在授权账号核实前保持 PENDING。
    private const val CUG_ORIGIN = "https://jwgl.cug.edu.cn"
    private const val MKU_ORIGIN = "https://jwgl.mku.edu.cn"
    private const val CUG_INDEX = "/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html"
    private const val CUG_COURSES = "/jwglxt/kbcx/xskbcx_cxXsgrkb.html"
    private const val CUG_CALENDAR = "/jwglxt/kbcx/xskbcxZccx_cxZcByXnxq.html"
    private const val MKU_TABLE = "/jsxsd/xskb/xskb_list.do"
    private const val MKU_WEEKS = "/jsxsd/xskb/jxzlzc_xnxq_ajax"
    private const val MKU_HOME = "/jsxsd/framework/xsMainV.htmlx"

    private val kinds = mapOf(
        "cug-nanwangshan-ug" to SchoolCatalogRecipeKind.CUG_UNDERGRAD,
        "cug-weilaicheng-ug" to SchoolCatalogRecipeKind.CUG_UNDERGRAD,
        "mku-web" to SchoolCatalogRecipeKind.MKU_TIMETABLE,
    )
    private val cugRequests = listOf(
        SchoolCatalogRecipeRequest("terms", "GET", CUG_INDEX),
        SchoolCatalogRecipeRequest("courses", "POST", CUG_COURSES),
        SchoolCatalogRecipeRequest("calendar", "POST", CUG_CALENDAR),
    )
    private val mkuRequests = listOf(
        SchoolCatalogRecipeRequest("terms", "GET", MKU_TABLE),
        SchoolCatalogRecipeRequest("courses", "GET", MKU_TABLE),
        SchoolCatalogRecipeRequest("weeks", "GET", MKU_WEEKS),
        SchoolCatalogRecipeRequest("calendar", "GET", MKU_HOME),
    )
    private val academicTerm = Regex("(20[0-9]{2})-(20[0-9]{2})-([12])")

    fun requiresRecipe(adapter: SchoolCatalogAdapter): Boolean = adapter.id in kinds || adapter.captureRecipe != null

    fun isTrusted(snapshot: SchoolCatalogSnapshot): Boolean =
        snapshot.version == 3 && snapshot.source == SchoolCatalogSource.SIGNED_CACHE && !snapshot.isStale

    fun isSupported(adapter: SchoolCatalogAdapter): Boolean {
        val recipe = adapter.captureRecipe ?: return false
        if (recipe.kind != kinds[adapter.id] || adapter.scriptPin == null || recipe.origin !in adapter.captureOrigins ||
            adapter.status !in setOf(SchoolCatalogStatus.TRIAL, SchoolCatalogStatus.VERIFIED)
        ) {
            return false
        }
        val (origin, evidence, allowed) = when (recipe.kind) {
            SchoolCatalogRecipeKind.CUG_UNDERGRAD -> Triple(CUG_ORIGIN, "cug-result-term", cugRequests)
            SchoolCatalogRecipeKind.MKU_TIMETABLE -> Triple(MKU_ORIGIN, "mku-result-selected", mkuRequests)
        }
        return recipe.origin == origin && recipe.termEvidence == evidence &&
            recipe.requests.size == recipe.requests.map { it.id }.distinct().size &&
            recipe.requests.all { it in allowed } && allowed.take(2).all { it in recipe.requests }
    }

    /** 只用已核对的学期生成固定形状的查询和表单。页面及目录均无法提供参数。 */
    fun plan(adapter: SchoolCatalogAdapter, term: String): JSONObject? {
        if (!isSupported(adapter)) return null
        val recipe = adapter.captureRecipe ?: return null
        val (year, nextYear, part) = academicTerm.matchEntire(term)?.destructured ?: return null
        if (year.toInt() + 1 != nextYear.toInt()) return null
        val semesterCode = if (part == "1") "3" else "12"
        val termForm = "xnm=$year&xqm=$semesterCode"
        val endpoints = when (recipe.kind) {
            SchoolCatalogRecipeKind.CUG_UNDERGRAD -> listOf(
                request("terms", "GET", "$CUG_INDEX?gnmkdm=N2151"),
                request("courses", "POST", "$CUG_COURSES?gnmkdm=N2151", "$termForm&kzlx=ck&xsdm=&kclbdm="),
                request("calendar", "POST", "$CUG_CALENDAR?gnmkdm=N2154", termForm),
            )
            SchoolCatalogRecipeKind.MKU_TIMETABLE -> listOf(
                request("terms", "GET", "$MKU_TABLE?viweType=0&zc=&cj0701id="),
                request("courses", "GET", "$MKU_TABLE?viweType=0&zc=&cj0701id=&xnxq01id=$term"),
                request("weeks", "GET", "$MKU_WEEKS?xnxq01id=$term"),
                request("calendar", "GET", MKU_HOME),
            )
        }
        val ids = recipe.requests.map { it.id }.toSet()
        return JSONObject().put("origin", recipe.origin).put("kind", recipe.kind.wire)
            .put("term", term).put("year", year).put("semesterCode", semesterCode)
            .put("requests", JSONArray(endpoints.filter { it.getString("id") in ids }))
    }

    private fun request(id: String, method: String, url: String, body: String? = null): JSONObject =
        JSONObject().put("id", id).put("method", method).put("url", url).put("body", body)
}
