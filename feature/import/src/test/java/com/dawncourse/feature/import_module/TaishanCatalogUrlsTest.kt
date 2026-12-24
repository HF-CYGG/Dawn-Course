package com.dawncourse.feature.import_module

import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.SchoolCatalogCaptureKind
import com.dawncourse.core.domain.model.SchoolCatalogMode
import com.dawncourse.core.domain.model.SchoolCatalogParserRef
import com.dawncourse.core.domain.model.SchoolCatalogStaticParser
import com.dawncourse.core.domain.model.SchoolCatalogStatus
import com.dawncourse.core.domain.model.SchoolCatalogUrls
import com.dawncourse.feature.import_module.catalog.SchoolCatalogImportException
import com.dawncourse.feature.import_module.catalog.SchoolScheduleCapture
import com.dawncourse.feature.import_module.catalog.ZhengfangReviewKind
import com.dawncourse.feature.import_module.catalog.parseSchoolCapture
import com.dawncourse.feature.import_module.catalog.readCatalogCourses
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 使用随包目录和生产 URL 规则，验证泰山试用入口的来源与路径边界。 */
class TaishanCatalogUrlsTest {
    @Test
    fun `正方导航回执只构造当前来源的目录许可路由`() {
        val adapter = bundledAdapter()
        val origin = "https://jw.tskjxy.edu.cn"
        val entry = "$origin/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html"
        assertEquals(entry, zhengfangV9DesktopEntry("$origin/", "2", adapter))
        assertNull(zhengfangV9DesktopEntry(entry, "2", adapter))
        assertNull(zhengfangV9DesktopEntry("https://fixture.example/", "2", adapter))
        assertNull(zhengfangV9DesktopEntry("$origin/", "https://fixture.example/", adapter))
        assertNull(zhengfangV9DesktopEntry("http://fixture.example/", "2", null))
        assertEquals(false, allowsZhengfangV9Entry(null, importBrowserOriginModeKey(origin), "https://fixture.example/"))
        assertEquals(true, allowsZhengfangV9Entry(null, importBrowserOriginModeKey(origin), "$origin/"))
    }

    @Test
    fun `正方预览比较保留正文版本并拒绝畸形周次和额外字段`() {
        val adapter = bundledAdapter()
        val url = "https://jw.tskjxy.edu.cn/jwglxt/kbcx/fixture.html"
        val term = "2026-2027-1"
        val row = JSONObject().put("kcmc", "示例课").put("xm", "").put("cdmc", "")
            .put("xqj", 3).put("zcd", "1,3,5").put("jcs", "1,2")
        fun receipt(version: Int, kind: String = "zhengfang_v9"): Result<SchoolScheduleCapture> {
            val envelope = JSONObject().put("kind", kind).put("target", url).put("mainFrame", true)
                .put("contentTerm", term).put("revision", "12345678-1234-4abc-abcd-123456789abc:$version")
                .put("input", JSONObject().put("kbList", JSONArray().put(row)).toString())
            return decodeSchoolScheduleCapture(adapter, url, url, envelope.toString(), term)
        }
        val before = receipt(0).getOrThrow()
        assertTrue(before.matchesVisibleResult(receipt(0).getOrThrow()))
        assertFalse(before.matchesVisibleResult(receipt(1).getOrThrow()))
        val localOnly = receipt(0, "zhengfang_v9_desktop_review").exceptionOrNull() as? SchoolCatalogImportException
        assertEquals("entry_mismatch", localOnly?.errorCode)
        row.put("zcd", "1,99")
        assertEquals("zhengfang_unrecognized_page", (receipt(1).exceptionOrNull() as? SchoolCatalogImportException)?.errorCode)
        row.put("zcd", "1,3,5").put("ignored", "合成非课程字段")
        assertEquals("zhengfang_unrecognized_page", (receipt(1).exceptionOrNull() as? SchoolCatalogImportException)?.errorCode)
    }

    @Test
    fun `泰山电脑版网格回执须复核且不能与普通回执互认`() {
        val adapter = bundledAdapter()
        val term = "2026-2027-1"
        for (prefix in listOf("/kbcx/", "/jwglxt/kbcx/")) {
            val url = "https://jw.tskjxy.edu.cn${prefix}xskbcx_cxXskbcxIndex.html"
            val envelope = desktopReceipt(url, term)
            fun decode() = decodeSchoolScheduleCapture(adapter, url, url, envelope.toString(), term).getOrThrow()

            val desktop = decode()
            assertEquals(adapter, desktop.adapter)
            assertEquals(url, desktop.target)
            assertEquals(term, desktop.academicTerm)
            assertEquals(SchoolScheduleCapture.Kind.ZHENGFANG_V9, desktop.kind)
            assertEquals(ZhengfangReviewKind.DESKTOP, desktop.reviewKind)
            assertTrue(desktop.requiresVisibleRecheck)
            assertTrue(desktop.matchesVisibleResult(decode()))
            envelope.put("kind", "zhengfang_v9")
            val strict = decode()
            assertNull(strict.reviewKind)
            assertTrue(strict.requiresVisibleRecheck)
            assertFalse(desktop.matchesVisibleResult(strict))
        }
    }

    @Test
    fun `泰山签名附件使用已复核的 KB 列表并保留随包回退`() = runBlocking {
        val adapter = bundledAdapter()
        val url = "https://jw.tskjxy.edu.cn/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html"
        val term = "2026-2027-1"
        val ref = SchoolCatalogParserRef(17, "b".repeat(64), SchoolCatalogCaptureKind.ZHENGFANG_V9)
        val receipt = desktopReceipt(url, term)
        val capture = decodeSchoolScheduleCapture(adapter, url, url, receipt.toString(), term, staticParser = ref).getOrThrow()
        assertTrue(capture.requiresVisibleRecheck)
        assertEquals(ZhengfangReviewKind.DESKTOP, capture.reviewKind)
        val courses = readCatalogCourses("""[{"name":"泰山合成课","day":3,"weeks":[1],"sections":[1]}]""")
        val remote = parseSchoolCapture(
            capture,
            findParser = {
                assertEquals(ref, it)
                SchoolCatalogStaticParser(ref, "function scheduleHtmlParser(input) {}")
            },
            runParser = {
                assertEquals("示例课", JSONObject(capture.input).getJSONArray("kbList").getJSONObject(0).getString("kcmc"))
                courses
            },
            runLocal = { error("应先尝试当前已绑定的附件") },
        )
        assertEquals(ref, remote.staticParser)
        val fallback = parseSchoolCapture(capture, { null }, { error("撤下后不可执行") }, { courses })
        assertEquals(courses, fallback.courses)
        assertNull(fallback.staticParser)
    }

    @Test
    fun `仅泰山旧手机版学期明细接受移动复核回执`() {
        val adapter = bundledAdapter()
        val term = "2026-2027-1"
        val url = TAISHAN_ZHENGFANG_MOBILE_TERM
        val envelope = desktopReceipt(url, term).put("kind", "zhengfang_v9_mobile_review")
        fun decode(entry: String, confirmed: String = term, activeAdapter: SchoolCatalogAdapter = adapter) =
            decodeSchoolScheduleCapture(activeAdapter, entry, entry, envelope.toString(), confirmed)

        val mobile = decode(url).getOrThrow()
        assertEquals(ZhengfangReviewKind.MOBILE, mobile.reviewKind)
        assertEquals(SchoolScheduleCapture.Kind.ZHENGFANG_V9, mobile.kind)
        assertTrue(mobile.requiresVisibleRecheck)
        assertEquals("zhengfang_semester_mismatch", (decode(url, "2026-2027-2").exceptionOrNull() as? SchoolCatalogImportException)?.errorCode)
        for (other in listOf(TAISHAN_ZHENGFANG_MOBILE_OVERVIEW, "$url/extra", url.replace("/jwglxt/", "/"))) {
            envelope.put("target", other)
            assertEquals("entry_mismatch", (decode(other).exceptionOrNull() as? SchoolCatalogImportException)?.errorCode)
        }
        val foreign = "https://fixture.example"
        val foreignUrl = url.replace(TAISHAN_ZHENGFANG_ORIGIN, foreign)
        envelope.put("target", foreignUrl)
        assertEquals("entry_mismatch", (decode(foreignUrl, activeAdapter = adapter.copy(captureOrigins = listOf(foreign)))
            .exceptionOrNull() as? SchoolCatalogImportException)?.errorCode)
        envelope.put("target", url).put("kind", "zhengfang_v9_desktop_review")
        assertEquals("entry_mismatch", (decode(url).exceptionOrNull() as? SchoolCatalogImportException)?.errorCode)
    }

    @Test
    fun `新版手机和电脑版只能手动取得同源固定学期明细地址`() {
        val adapter = bundledAdapter()
        val key = importBrowserOriginModeKey(TAISHAN_ZHENGFANG_ORIGIN)
        val desktop = "$TAISHAN_ZHENGFANG_ORIGIN/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html"
        for (page in listOf(TAISHAN_ZHENGFANG_MOBILE_OVERVIEW, desktop)) {
            val url = "$page?fixtureParam=example#fixture"
            assertEquals(TAISHAN_ZHENGFANG_MOBILE_TERM, zhengfangV9MobileDetailsEntry(url, null, adapter))
            assertEquals(TAISHAN_ZHENGFANG_MOBILE_TERM, zhengfangV9MobileDetailsEntry(url, key, null))
            assertNull(zhengfangV9MobileDetailsEntry(url, importBrowserOriginModeKey("https://fixture.example"), null))
            assertNull(zhengfangV9MobileDetailsEntry(url, key, adapter.copy(id = "other-zf")))
            assertNull(zhengfangV9MobileDetailsEntry(url, null, adapter.copy(capturePathPrefixes = listOf("/kbcx/"))))
            val foreign = url.replace(TAISHAN_ZHENGFANG_ORIGIN, "https://fixture.example")
            assertNull(zhengfangV9MobileDetailsEntry(foreign, importBrowserOriginModeKey("https://fixture.example"), null))
            assertNull(zhengfangV9MobileDetailsEntry("$page-extra", key, null))
        }
        assertNull(zhengfangV9MobileDetailsEntry(TAISHAN_ZHENGFANG_MOBILE_TERM, key, null))
    }

    @Test
    fun `新版查询回执只用于经明确授权的泰山新版且快照不能导入`() {
        val adapter = bundledAdapter()
        val key = importBrowserOriginModeKey(TAISHAN_ZHENGFANG_ORIGIN)
        val url = TAISHAN_ZHENGFANG_MOBILE_OVERVIEW
        val term = "2026-2027-1"
        assertTrue(allowsTaishanZhengfangModernQuery(null, key, "$url?fixture=1#term"))
        assertTrue(allowsTaishanZhengfangModernQuery(adapter, null, url))
        assertFalse(allowsTaishanZhengfangModernQuery(null, null, url))
        assertFalse(allowsTaishanZhengfangModernQuery(adapter.copy(id = "other-zf"), key, url))
        assertFalse(allowsTaishanZhengfangModernQuery(adapter, null, TAISHAN_ZHENGFANG_MOBILE_TERM))
        assertFalse(allowsTaishanZhengfangModernQuery(adapter, null, url.replace("https:", "http:")))
        val receipt = desktopReceipt(url, term).put("kind", "zhengfang_v9_mobile_review")
        fun decode(queried: Boolean) = decodeSchoolScheduleCapture(adapter, url, url, receipt.toString(), term, queried)
        assertTrue(decode(false).isFailure)
        assertTrue(decode(true).getOrThrow().queriedModern)
        receipt.put("kind", "zhengfang_v9_mobile_snapshot")
        assertTrue(decode(true).isFailure)
        assertFalse(matchesZhengfangSnapshot(receipt.toString(), term, receipt.getString("revision")))
        receipt.remove("input")
        assertTrue(matchesZhengfangSnapshot(receipt.toString(), term, receipt.getString("revision")))
        assertFalse(matchesZhengfangSnapshot(receipt.toString(), term, "changed"))
    }

    @Test
    fun `直接输入泰山旧课表地址不会给非正方通用入口授予恢复权限`() {
        val key = importBrowserOriginModeKey(TAISHAN_ZHENGFANG_ORIGIN)
        val adapter = bundledAdapter()
        assertTrue(allowsTaishanZhengfangMobileReview(null, key, TAISHAN_ZHENGFANG_MOBILE_TERM))
        assertFalse(allowsTaishanZhengfangMobileControls(null, key, acceptsZhengfang = false))
        assertTrue(allowsTaishanZhengfangMobileControls(null, key, acceptsZhengfang = true))
        assertFalse(allowsTaishanZhengfangMobileControls(null, importBrowserOriginModeKey("https://fixture.example"), true))
        assertTrue(allowsTaishanZhengfangMobileControls(adapter, null, acceptsZhengfang = false))
        assertFalse(allowsTaishanZhengfangMobileControls(adapter.copy(id = "other-zf"), key, true))
    }

    @Test
    fun `泰山电脑版网格复核拒绝越界回执和未匹配学期`() {
        val adapter = bundledAdapter()
        val term = "2026-2027-1"
        val origin = "https://jw.tskjxy.edu.cn"
        val path = "/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html"
        val url = origin + path
        fun assertError(
            expected: String,
            entry: String = url,
            activeAdapter: SchoolCatalogAdapter = adapter,
            end: String = entry,
            confirmedTerm: String = term,
            envelope: JSONObject = desktopReceipt(entry, term),
        ) {
            val result = decodeSchoolScheduleCapture(activeAdapter, entry, end, envelope.toString(), confirmedTerm)
            assertEquals(expected, (result.exceptionOrNull() as? SchoolCatalogImportException)?.errorCode)
        }

        assertError("entry_mismatch", entry = "$origin/jwglxt/kbcx/xskbcxMobile_cxXskbcxView.html")
        assertError("entry_mismatch", entry = "$url/other")
        assertError("entry_mismatch", activeAdapter = adapter.copy(id = "other-zf"))
        assertError("entry_mismatch", activeAdapter = adapter.copy(capturePathPrefixes = listOf("/kbcx/")))
        val foreign = "https://fixture.example"
        assertError("entry_mismatch", entry = foreign + path)
        assertError("entry_mismatch", entry = foreign + path, activeAdapter = adapter.copy(captureOrigins = listOf(foreign)))
        assertError("entry_mismatch", end = "$url?gnmkdm=N2151")
        assertError("entry_mismatch", envelope = desktopReceipt(foreign + path, term))
        assertError("entry_mismatch", envelope = desktopReceipt(url, term).put("mainFrame", false))
        assertError("zhengfang_semester_mismatch", confirmedTerm = "2026-2027-2")
        assertError("zhengfang_capture_failed", envelope = desktopReceipt(url, term).put("revision", "invalid"))
        assertError("zhengfang_unrecognized_page", envelope = desktopReceipt(url, term).put("input", "{\"kbList\":[]}"))
    }

    private fun desktopReceipt(target: String, term: String): JSONObject {
        val row = JSONObject().put("kcmc", "示例课").put("xm", "").put("cdmc", "")
            .put("xqj", 3).put("zcd", "1,3,5").put("jcs", "1,2")
        return JSONObject().put("kind", "zhengfang_v9_desktop_review").put("target", target).put("mainFrame", true)
            .put("contentTerm", term).put("revision", "12345678-1234-4abc-abcd-123456789abc:0")
            .put("input", JSONObject().put("kbList", JSONArray().put(row)).toString())
    }

    @Test
    fun `泰山试用入口仅允许指定 HTTPS 来源的两个课表命名空间`() {
        val adapter = bundledAdapter()
        val origin = "https://jw.tskjxy.edu.cn"
        assertEquals(SchoolCatalogMode.WEB, adapter.mode)
        assertEquals(SchoolCatalogStatus.TRIAL, adapter.status)
        assertEquals(listOf(origin), adapter.captureOrigins)
        assertEquals(listOf("/kbcx/", "/jwglxt/kbcx/"), adapter.capturePathPrefixes)

        // 使用合成端点后缀覆盖新旧命名空间，无需访问教务站点。
        listOf("/kbcx/fixture.html", "/jwglxt/kbcx/fixture.html").forEach { path ->
            val url = origin + path
            assertEquals(url, SchoolCatalogUrls.captureTarget(adapter, url))
        }

        listOf(
            "$origin/",
            "$origin/jwglxt/",
            "$origin/jwglxt/xtgl/login.html",
            "$origin/jwglxt/kbcx",
            "$origin/jwglxt/kbcx-other/fixture.html",
            "$origin/jwglxt/kbcx/../fixture.html",
            "$origin/jwglxt/kbcx/%2e%2e/fixture.html",
            "$origin/jwglxt/kbcx%2ffixture.html",
            "$origin:444/jwglxt/kbcx/fixture.html",
            "http://jw.tskjxy.edu.cn/jwglxt/kbcx/fixture.html",
            "https://fixture.example/jwglxt/kbcx/fixture.html",
        ).forEach { url -> assertNull(url, SchoolCatalogUrls.captureTarget(adapter, url)) }
    }

    /** 仅从实际目录读取 URL 检查所依赖的配置，避免在测试中另建一份路径白名单。 */
    private fun bundledAdapter(): SchoolCatalogAdapter {
        val catalog = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "app/src/main/assets/school-directory/directory.json") }
            .first { it.isFile }
        val rows = JSONObject(catalog.readText()).getJSONArray("adapters")
        val row = (0 until rows.length()).asSequence().map(rows::getJSONObject)
            .single { it.getString("id") == "tskjxy-web" }
        return SchoolCatalogAdapter(
            id = row.getString("id"),
            schoolId = row.getString("schoolId"),
            name = row.getString("name"),
            studentType = row.getString("studentType"),
            campus = row.getString("campus"),
            provider = row.getString("provider"),
            loginUrl = row.getString("loginUrl"),
            loginOrigins = row.readStrings("loginOrigins"),
            captureOrigins = row.readStrings("captureOrigins"),
            capturePathPrefixes = row.readStrings("capturePathPrefixes"),
            mode = SchoolCatalogMode.valueOf(row.getString("mode").uppercase()),
            status = SchoolCatalogStatus.valueOf(row.getString("status").uppercase()),
            evidenceUrl = null,
            entryCheckedOn = null,
            parserCheckedOn = null,
        )
    }

    /** 保留目录原有顺序，断言时检查实际加载的完整配置。 */
    private fun JSONObject.readStrings(key: String): List<String> {
        val values = getJSONArray(key)
        return List(values.length(), values::getString)
    }
}
