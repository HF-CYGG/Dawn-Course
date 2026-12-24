package com.dawncourse.feature.import_module

import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.SchoolCatalogCaptureKind
import com.dawncourse.core.domain.model.SchoolCatalogMode
import com.dawncourse.core.domain.model.SchoolCatalogParserRef
import com.dawncourse.core.domain.model.SchoolCatalogStaticParser
import com.dawncourse.core.domain.model.SchoolCatalogStatus
import com.dawncourse.feature.import_module.catalog.SchoolCapturePolicy
import com.dawncourse.feature.import_module.catalog.SchoolCatalogImportException
import com.dawncourse.feature.import_module.catalog.SchoolNavigation
import com.dawncourse.feature.import_module.catalog.parseSchoolCapture
import com.dawncourse.feature.import_module.catalog.readCatalogCourses
import com.dawncourse.feature.import_module.catalog.readCatalogScriptCourses
import com.dawncourse.feature.import_module.catalog.readStaticParserCourses
import com.dawncourse.feature.import_module.catalog.validatedPreview
import com.dawncourse.feature.import_module.engine.ScriptEngine
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SchoolCatalogCaptureTest {
    @Test
    fun `精确来源和路径控制采集 外域 SSO 仅可导航`() {
        val adapter = adapter()
        assertTrue(SchoolCapturePolicy.canOpen(adapter))
        assertTrue(SchoolCapturePolicy.canCapture(adapter, "$ORIGIN/classes/list?semester=1"))
        assertTrue(SchoolCapturePolicy.canCapture(adapter, "$ORIGIN/classes"))
        assertEquals(SchoolNavigation.LOGIN_ONLY, SchoolCapturePolicy.navigation(adapter, "https://sso.example.edu/auth"))
        assertEquals(SchoolNavigation.LOGIN_ONLY, SchoolCapturePolicy.navigation(adapter, "$ORIGIN/classes", false))
        listOf(
            "$ORIGIN/classes-other",
            "$ORIGIN/classes/%2e%2e/account",
            "$ORIGIN/classes/%252faccount",
            "https://portal.example.edu.evil.test/classes",
            "https://portal.example.edu:443@other.example.edu/classes",
            "https://portal.example.edu:444/classes",
            "http://portal.example.edu/classes",
        ).forEach { assertFalse(it, SchoolCapturePolicy.canCapture(adapter, it)) }
        assertEquals(SchoolNavigation.BLOCK, SchoolCapturePolicy.navigation(adapter, "http://portal.example.edu/classes"))
        assertFalse(SchoolCapturePolicy.canOpen(adapter.copy(mode = SchoolCatalogMode.FILE)))
        assertFalse(SchoolCapturePolicy.canOpen(adapter.copy(status = SchoolCatalogStatus.UNAVAILABLE)))
    }

    @Test
    fun `主帧与导航一致性和网页学期不符立即拒绝`() {
        val url = "$ORIGIN/classes?term=1"
        val response = JSONObject().put("target", "$ORIGIN/classes").put("mainFrame", true)
            .put("kind", "html").put("input", "<table><tr><td>课程</td></tr></table>")
            .put("contentTerm", "2026-2027-1")
        assertTrue(decodeSchoolScheduleCapture(adapter(), url, url, response.toString(), "2026-2027-1").isSuccess)
        assertError("semester_mismatch", decodeSchoolScheduleCapture(adapter(), url, url, response.toString(), "2026-2027-2"))
        assertError("entry_mismatch", decodeSchoolScheduleCapture(
            adapter(), url, "$ORIGIN/classes?term=2", response.toString(), "2026-2027-1",
        ))
        assertError("entry_mismatch", decodeSchoolScheduleCapture(
            adapter(), url, url, response.put("mainFrame", false).toString(), "2026-2027-1",
        ))
    }

    @Test
    fun `目录入口拒绝缺失 空白及多值学期回执`() {
        val url = "$ORIGIN/classes"
        val response = JSONObject().put("target", url).put("mainFrame", true)
            .put("kind", "html").put("input", "<table><tr><td>课程</td></tr></table>")
            .put("term", "2026-2027-1")
        assertError("semester_unverified", decodeSchoolScheduleCapture(
            adapter(), url, url, response.toString(), "2026-2027-1",
        ))
        listOf("", "2026-2027-1 / 2026-2027-2").forEach { value ->
            assertError("semester_unverified", decodeSchoolScheduleCapture(
                adapter(), url, url, response.put("contentTerm", value).toString(), "2026-2027-1",
            ))
        }
    }

    @Test
    fun `选择新学校的主帧网格回执只执行绑定的签名解析器`() = runBlocking {
        val ref = SchoolCatalogParserRef(15, "a".repeat(64), SchoolCatalogCaptureKind.QIANGZHI_GRID_JSON)
        val school = adapter().copy(provider = "QIANGZHI", requiredStaticParser = ref)
        val url = "$ORIGIN/classes"
        val term = "2026-2027-1"
        val input = """{"data":[{"row":1,"col":2,"text":"合成课"}]}"""
        val receipt = JSONObject().put("target", url).put("mainFrame", true).put("contentTerm", term)
            .put("kind", "qiangzhi_grid_json").put("input", input)
        val capture = decodeSchoolScheduleCapture(school, url, url, receipt.toString(), term, staticParser = ref).getOrThrow()
        val result = ScriptEngine.ScriptExecutionResult(
            raw = """[{"name":"合成课","day":2,"weeks":[1],"sections":[1]}]""",
            ok = true, schemaValid = true, resultCount = 1, errorCode = "", errorMessage = "",
            entryUsed = "scheduleHtmlParser", contractVersion = ScriptEngine.SUPPORTED_CONTRACT_VERSION,
        )
        val preview = parseSchoolCapture(
            capture,
            findParser = { requested ->
                assertEquals(ref, requested)
                SchoolCatalogStaticParser(ref, "function scheduleHtmlParser(input) {}")
            },
            runParser = {
                assertEquals(input, capture.input)
                readStaticParserCourses(result)
            },
            runLocal = { error("远程新入口不得回退到随包解析") },
        )
        assertEquals(ref, preview.staticParser)
        assertEquals("合成课", preview.courses.single().name)
        assertEquals(2, preview.courses.single().dayOfWeek)

        val missing = runCatching {
            parseSchoolCapture(capture, { null }, { error("没有可执行对象") }, { error("不允许使用随包解析") })
        }
        assertError("script_untrusted", missing)
        val mismatched = runCatching {
            parseSchoolCapture(capture, { SchoolCatalogStaticParser(ref.copy(revision = 16), "脚本") },
                { error("不得执行另一修订") }, { error("不允许使用随包解析") })
        }
        assertError("script_untrusted", mismatched)
        assertError("script_untrusted", decodeSchoolScheduleCapture(
            school, url, url, receipt.put("kind", "html").toString(), term, staticParser = ref,
        ))
        assertThrows(IllegalArgumentException::class.java) {
            readStaticParserCourses(result.copy(entryUsed = "scheduleHtmlProvider"))
        }
        Unit
    }

    @Test
    fun `新增签名学校禁止站外导航且随包入口继续允许 HTTPS 单点登录`() {
        val bundled = adapter()
        val required = SchoolCatalogParserRef(15, "a".repeat(64), SchoolCatalogCaptureKind.QIANGZHI_GRID_JSON)
        val remote = bundled.copy(provider = "QIANGZHI", requiredStaticParser = required)
        assertEquals(SchoolNavigation.CAPTURE_ALLOWED, SchoolCapturePolicy.navigation(remote, "$ORIGIN/classes"))
        assertEquals(SchoolNavigation.LOGIN_ONLY, SchoolCapturePolicy.navigation(remote, "$ORIGIN/login"))
        assertEquals(SchoolNavigation.LOGIN_ONLY, SchoolCapturePolicy.navigation(remote, "$ORIGIN/classes", false))
        for (foreign in listOf("https://sso.example.edu/auth", "$ORIGIN:444/classes", "about:blank")) {
            assertEquals(SchoolNavigation.BLOCK, SchoolCapturePolicy.navigation(remote, foreign))
            assertEquals(SchoolNavigation.BLOCK, SchoolCapturePolicy.navigation(remote, foreign, false))
        }
        assertEquals(SchoolNavigation.LOGIN_ONLY, SchoolCapturePolicy.navigation(bundled, "https://sso.example.edu/auth"))
    }

    @Test
    fun `随包学校的网格缺包仍走原生入口且旧 HTML 不查签名脚本`() = runBlocking {
        val ref = SchoolCatalogParserRef(15, "a".repeat(64), SchoolCatalogCaptureKind.QIANGZHI_GRID_JSON)
        val school = adapter().copy(provider = "QIANGZHI")
        val url = "$ORIGIN/classes"
        val term = "2026-2027-1"
        val receipt = JSONObject().put("target", url).put("mainFrame", true).put("contentTerm", term)
            .put("kind", "qiangzhi_grid_json").put("input", """{"data":[{"row":1,"col":2,"text":"合成课"}]}""")
        val capture = decodeSchoolScheduleCapture(school, url, url, receipt.toString(), term, staticParser = ref).getOrThrow()
        val native = readCatalogCourses("""[{"name":"随包课","day":1,"weeks":[1],"sections":[1]}]""")
        assertEquals(native, parseSchoolCapture(capture, { null }, { error("无对象") }, { native }).courses)

        val legacy = decodeSchoolScheduleCapture(
            school, url, url, receipt.put("kind", "html").put("input", "<table></table>").toString(), term, staticParser = ref,
        ).getOrThrow()
        assertEquals(native, parseSchoolCapture(legacy, { error("HTML 不查对象") }, { error("HTML 不执行远程") }, { native }).courses)
    }

    @Test
    fun `宿主同槽告警后按教师和地点区分真实课段并拒绝有损输出`() {
        val first = """{"name":"合成课","teacher":"甲教师","position":"东校区 甲楼","day":1,"weeks":[1],"sections":[1]}"""
        val second = first.replace("甲教师", "乙教师").replace("东校区 甲楼", "西校区 乙楼")
        val result = ScriptEngine.ScriptExecutionResult(
            raw = "[$first,$second,$first]", ok = false, schemaValid = false, resultCount = 3,
            errorCode = ScriptEngine.ERROR_DUPLICATE_RATIO_HIGH, errorMessage = "", entryUsed = "scheduleHtmlParser",
            contractVersion = ScriptEngine.SUPPORTED_CONTRACT_VERSION,
        )
        assertEquals(listOf("东校区 甲楼", "西校区 乙楼"), readCatalogScriptCourses(result).map { it.location })
        val invalid = result.copy(raw = "[$first,${second.replace("\"day\":1", "\"day\":8")}]")
        assertThrows(IllegalArgumentException::class.java) { readCatalogScriptCourses(invalid) }
        assertThrows(SchoolCatalogImportException::class.java) {
            readCatalogScriptCourses(result.copy(diagnostics = listOf("no_weeks")))
        }
    }

    @Test
    fun `课表输出完整验证 无法将错误日期节次周次或部分课程送入预览`() {
        val valid = """{"name":"示例","teacher":"","position":"","day":1,"weeks":[1,3],"sections":[2,3]}"""
        val courses = readCatalogCourses("[$valid]")
        val preview = validatedPreview(courses)
        assertEquals(1, preview.resultCount)
        assertEquals(courses, readCatalogCourses(preview.raw))
        listOf(
            """[$valid,${valid.replace("\"day\":1", "\"day\":8")}]""",
            """[${valid.replace("[1,3]", "[1,55]")}]""",
            """[${valid.replace("[2,3]", "[2,65]")}]""",
            """[{"name":"非法区间","dayOfWeek":1,"startSection":64,"duration":2,"startWeek":1,"endWeek":2}]""",
        ).forEach { raw ->
            assertThrows(IllegalArgumentException::class.java) { validatedPreview(readCatalogCourses(raw)) }
        }
    }

    private fun assertError(code: String, result: Result<*>) {
        assertEquals(code, (result.exceptionOrNull() as? SchoolCatalogImportException)?.errorCode)
    }

    private fun adapter() = SchoolCatalogAdapter(
        id = "sample-web",
        schoolId = "sample",
        name = "学校课表",
        studentType = "undergraduate",
        campus = null,
        provider = "zhengfang",
        loginUrl = "$ORIGIN/login",
        loginOrigins = listOf(ORIGIN),
        captureOrigins = listOf(ORIGIN),
        capturePathPrefixes = listOf("/classes"),
        mode = SchoolCatalogMode.WEB,
        status = SchoolCatalogStatus.TRIAL,
        evidenceUrl = null,
        entryCheckedOn = null,
        parserCheckedOn = null,
    )

    private companion object {
        const val ORIGIN = "https://portal.example.edu"
    }
}
