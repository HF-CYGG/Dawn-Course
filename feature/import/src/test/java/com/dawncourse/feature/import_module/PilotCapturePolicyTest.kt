package com.dawncourse.feature.import_module

import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.SchoolCatalogCaptureRecipe
import com.dawncourse.core.domain.model.SchoolCatalogMode
import com.dawncourse.core.domain.model.SchoolCatalogRecipeKind
import com.dawncourse.core.domain.model.SchoolCatalogRecipeRequest
import com.dawncourse.core.domain.model.SchoolCatalogScriptPin
import com.dawncourse.core.domain.model.SchoolCatalogSnapshot
import com.dawncourse.core.domain.model.SchoolCatalogSource
import com.dawncourse.core.domain.model.SchoolCatalogStatus
import com.dawncourse.feature.import_module.catalog.PilotCapturePolicy
import com.dawncourse.feature.import_module.catalog.SchoolCapturePolicy
import com.dawncourse.feature.import_module.catalog.SchoolCatalogImportException
import com.dawncourse.feature.import_module.catalog.pilotPreview
import com.dawncourse.feature.import_module.catalog.readCatalogCourses
import com.dawncourse.feature.import_module.model.TimetableHtmlProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PilotCapturePolicyTest {
    @Test
    fun `静态候选目录保留试点信息并禁用专用解析入口`() {
        val snapshot = SchoolCatalogSnapshot(3, 30, emptyList(), listOf(mku), SchoolCatalogSource.SIGNED_CACHE)
        assertFalse(canOpenSchoolAdapter(mku, snapshot))
        assertFalse(canOpenSchoolAdapter(mku, snapshot.copy(version = 2)))
        assertFalse(canOpenSchoolAdapter(mku, snapshot.copy(isStale = true)))
        assertFalse(canOpenSchoolAdapter(mku, snapshot.copy(source = SchoolCatalogSource.BUNDLED)))
        assertFalse(canOpenSchoolAdapter(mku.copy(status = SchoolCatalogStatus.PENDING), snapshot))
        assertFalse(canOpenSchoolAdapter(mku.copy(captureRecipe = null), snapshot))
        assertFalse(canOpenSchoolAdapter(mku.copy(scriptPin = null), snapshot))
        assertFalse(canOpenSchoolAdapter(mku.copy(id = "another-campus"), snapshot))
        for (bad in listOf(
            recipe.copy(origin = "$origin.evil.test"), recipe.copy(origin = "$origin:8443"),
            recipe.copy(termEvidence = "live-dom"), recipe.copy(requests = recipe.requests.take(1)),
            recipe.copy(requests = recipe.requests + recipe.requests[0]),
            recipe.copy(requests = listOf(recipe.requests[0], recipe.requests[1].copy(method = "POST"))),
            recipe.copy(requests = listOf(recipe.requests[0], recipe.requests[1].copy(path = "$path?account=2"))),
        )) assertNull(PilotCapturePolicy.plan(mku.copy(captureRecipe = bad), "2026-2027-1"))
    }

    @Test
    fun `相同入口 URL 切换学期时只有固定请求参数改变`() {
        val first = requireNotNull(PilotCapturePolicy.plan(mku, "2026-2027-1")).getJSONArray("requests")
        assertEquals("$path?viweType=0&zc=&cj0701id=", first.getJSONObject(0).getString("url"))
        assertEquals("$path?viweType=0&zc=&cj0701id=&xnxq01id=2026-2027-1", first.getJSONObject(1).getString("url"))
        val second = requireNotNull(PilotCapturePolicy.plan(mku, "2026-2027-2")).getJSONArray("requests")
        assertEquals(first.getJSONObject(0).toString(), second.getJSONObject(0).toString())
        assertEquals("$path?viweType=0&zc=&cj0701id=&xnxq01id=2026-2027-2", second.getJSONObject(1).getString("url"))
        assertNull(PilotCapturePolicy.plan(mku, "2026-2027-1&account=b"))
        assertNull(PilotCapturePolicy.plan(mku, "2026-2026-1"))
        assertFalse(SchoolCapturePolicy.canCapture(mku.copy(captureOrigins = listOf(origin, "https://other.test")), "https://other.test$path"))
        assertFalse(SchoolCapturePolicy.canCapture(mku, "$origin$path", false))

        val url = "$origin$path"
        val result = JSONObject().put("mainFrame", true).put("target", url).put("kind", "pilot_json")
            .put("contentTerm", "2026-2027-2").put("input", """{"term":"2026-2027-1","rows":[]}""")
        val error = decodeSchoolScheduleCapture(mku, url, url, result.toString(), "2026-2027-2").exceptionOrNull()
        assertEquals("semester_mismatch", (error as? SchoolCatalogImportException)?.errorCode)
    }

    @Test
    fun `地大本科两个合成校区同一请求契约 待验证状态拒绝采集`() {
        val candidate = "https://jwgl.cug.edu.cn"
        val cugRecipe = SchoolCatalogCaptureRecipe(SchoolCatalogRecipeKind.CUG_UNDERGRAD, candidate, "cug-result-term", listOf(
            SchoolCatalogRecipeRequest("terms", "GET", "/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html"),
            SchoolCatalogRecipeRequest("courses", "POST", "/jwglxt/kbcx/xskbcx_cxXsgrkb.html"),
        ))
        for (campus in listOf("nanwangshan", "weilaicheng")) {
            val sandbox = mku.copy(id = "cug-$campus-ug", captureRecipe = cugRecipe, captureOrigins = listOf(candidate))
            val plan = requireNotNull(PilotCapturePolicy.plan(sandbox, "2026-2027-2"))
            val courses = plan.getJSONArray("requests").getJSONObject(1)
            assertEquals("xnm=2026&xqm=12&kzlx=ck&xsdm=&kclbdm=", courses.getString("body"))
            assertNull(PilotCapturePolicy.plan(sandbox.copy(status = SchoolCatalogStatus.PENDING), "2026-2027-2"))
        }
    }

    @Test
    fun `直接网页路由在通用脚本选择前没有学校身份`() {
        val direct = ImportUiState(step = ImportStep.WebView)
        assertTrue(direct.needsGenericTimetableChoice())
        for (provider in TimetableHtmlProvider.entries) {
            val generic = direct.copy(genericWebProvider = provider)
            assertFalse(generic.needsGenericTimetableChoice())
            assertNull(generic.webSchoolAdapter)
        }
        assertFalse(direct.copy(webSchoolAdapter = mku).needsGenericTimetableChoice())
    }

    @Test
    fun `课程和冲突保留 定义不完整的附加设置丢弃`() {
        val rows = """[{"name":"课段","teacher":"甲","position":"A","day":1,"weeks":[1,3,7],"sections":[1,2]},
            {"name":"课段","teacher":"乙","position":"B","day":1,"weeks":[1,3,7],"sections":[1,2]}]"""
        val courses = readCatalogCourses(rows)
        assertEquals(setOf("甲", "乙"), courses.map { it.teacher }.toSet())
        assertEquals(setOf(1, 3, 7), courses.flatMap { course ->
            (course.startWeek..course.endWeek).filter { course.weekType == 0 || it % 2 == course.weekType % 2 }
        }.toSet())
        val input = JSONObject("""{"term":"2026-2027-1","semesterStartDate":"2026-09-07","totalWeeks":18}""")
        val valid = JSONObject("""{"semesterStartDate":"2026-09-07","totalWeeks":18,"sectionTimes":[
            {"startTime":"08:00","endTime":"08:45"},{"startTime":"08:55","endTime":"09:40"}]}""")
        val preview = pilotPreview(courses, input, valid)
        assertEquals(2, preview.sectionTimes.size)
        assertEquals("2026-09-07", preview.semesterStartDate.toString())
        assertEquals(18, preview.totalWeeks)
        val invalid = pilotPreview(courses, input, valid.put("totalWeeks", 3).put("semesterStartDate", "2026-09-14")
            .put("sectionTimes", "unknown"))
        assertTrue(invalid.sectionTimes.isEmpty())
        assertNull(invalid.totalWeeks)
        assertNull(invalid.semesterStartDate)
        assertEquals(courses, invalid.courses)
    }

    private val origin = "https://jwgl.mku.edu.cn"
    private val path = "/jsxsd/xskb/xskb_list.do"
    private val recipe = SchoolCatalogCaptureRecipe(SchoolCatalogRecipeKind.MKU_TIMETABLE, origin, "mku-result-selected", listOf(
        SchoolCatalogRecipeRequest("terms", "GET", path), SchoolCatalogRecipeRequest("courses", "GET", path),
    ))
    private val mku = SchoolCatalogAdapter(
        id = "mku-web", schoolId = "minnan-university-of-science-and-technology", name = "合成课表",
        studentType = "undergraduate", campus = null, provider = "qiangzhi", loginUrl = "$origin/",
        loginOrigins = listOf(origin), captureOrigins = listOf(origin), capturePathPrefixes = listOf("/jsxsd"),
        mode = SchoolCatalogMode.WEB, status = SchoolCatalogStatus.TRIAL, evidenceUrl = null,
        entryCheckedOn = null, parserCheckedOn = null, scriptPin = SchoolCatalogScriptPin("mku-01.js", "test", "f".repeat(64)),
        captureRecipe = recipe,
    )
}
