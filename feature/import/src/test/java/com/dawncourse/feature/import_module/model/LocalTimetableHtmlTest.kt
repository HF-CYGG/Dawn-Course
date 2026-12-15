package com.dawncourse.feature.import_module.model

import com.dawncourse.feature.import_module.catalog.catalogParserDependencies
import com.dawncourse.feature.import_module.engine.ScriptEngine
import com.dawncourse.feature.import_module.engine.scriptExecutionResultFromJson
import java.io.File
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalTimetableHtmlTest {
    private val module = listOf(File("feature/import"), File(".")).first { File(it, "tools/school-directory.cjs").isFile }

    private val zhengfang = """<!doctype html><html><head><meta charset="gb18030"><title>正方课表 2026-2027-1</title></head>
        <body><table><tr><td id="1-1" onclick="staged()" style="color:blue">
        <div class="timetable_con"><div class="title">合成课程</div>
        <span title="节/周">(1-2节) 1,3,7周</span>
        <script>throw Error('syntheticCodeMarker')</script>
        <img src="https://example.invalid/away"><span hidden>hiddenMarker</span>
        <a href="https://example.invalid/evidence">合成课堂</a></div></td></tr></table></body></html>"""

    private val yearSelect = """<select name="xnm"><option value="2025">2025-2026</option>
        <option value="2026" selected="selected">2026</option></select>"""
    // 正方的内部学期编码 3 对应页面显示的第一学期。
    private val termSelect = """<select id="xqm"><option value="3" selected="selected">1</option>
        <option value="12">2</option></select>"""

    @Test
    fun documentFormatXlsUsesDeclaredEncodingAndOnlyStaticContent() {
        val bytes = zhengfang.toByteArray(Charset.forName("GB18030"))
        val draft = requireNotNull(readLocalTimetableHtml("导出.xls", bytes))
        assertEquals(TimetableHtmlProvider.ZHENGFANG, draft.detectedProvider)
        assertEquals("2026-2027-1", draft.term)
        assertTrue(draft.html.contains("合成课程") && draft.html.contains("1,3,7周"))
        assertTrue(draft.html.contains("id=\"1-1\""))
        assertFalse(listOf("staged()", "syntheticCodeMarker", "example.invalid", "hiddenMarker", "style=")
            .any(draft.html::contains))
        assertNull(readLocalTimetableHtml("二进制.xls", byteArrayOf(0xd0.toByte(), 0xcf.toByte(), 0x11, 0xe0.toByte())))
    }

    @Test
    fun missingOrAmbiguousTermCannotBecomeDraft() {
        val missing = zhengfang.replace("2026-2027-1", "")
        val two = zhengfang.replace("2026-2027-1", "2026-2027-1 2026-2027-2")
        assertThrows(LocalImportException::class.java) { prepareTimetableHtml(missing) }
        assertThrows(LocalImportException::class.java) { prepareTimetableHtml(two) }
        assertThrows(LocalImportException::class.java) {
            readLocalTimetableHtml("downloads.html", "合成普通文本".encodeToByteArray())
        }
    }

    @Test
    fun existingTermRequiresAnExactSingleAcademicTerm() {
        assertTrue(sourceTermMatchesDestination("2026-2027-1", "甲校区 2026—2027学年第一学期"))
        assertFalse(sourceTermMatchesDestination("2026-2027-1", "2026—2027学年第二学期"))
        assertFalse(sourceTermMatchesDestination("2026-2027-1", "未命名课表"))
    }

    @Test
    fun splitZhengfangTermAndLegacyGridWorkForHtmlAndDocumentXls() {
        val selectors = yearSelect + termSelect
        val chosen = selectors.replace("<select", "<select style=\"display: none\"") +
            """<div id="xnm_chosen"><a class="chosen-single"><span>2026-2027</span></a></div>
                <div id="xqm_chosen"><a class="chosen-single"><span>1</span></a></div>"""
        for ((name, controls) in listOf("旧正方.html" to selectors, "旧正方.xls" to chosen)) {
            val draft = requireNotNull(readLocalTimetableHtml(
                name, legacyZhengfangPage(controls).encodeToByteArray(), TimetableHtmlProvider.ZHENGFANG,
            ))
            assertEquals("2026-2027-1", draft.term)
            assertNull("一般星期表头不提供教务类型证据", draft.detectedProvider)
            val course = replay(draft, TimetableHtmlProvider.ZHENGFANG).single()
            assertEquals("合成周一课程", course.getString("name"))
            assertEquals(1, course.getInt("day"))
            assertEquals("[1,3,7]", course.getJSONArray("weeks").toString())
            assertEquals("[1,2]", course.getJSONArray("sections").toString())
        }
    }

    @Test
    fun splitTermRejectsMissingPartAndConflictingValidTerms() {
        assertThrows(LocalImportException::class.java) { prepareTimetableHtml(legacyZhengfangPage(yearSelect)) }
        assertThrows(LocalImportException::class.java) {
            prepareTimetableHtml(legacyZhengfangPage(yearSelect + termSelect, title = "个人课表 2026-2027-2"))
        }
        val secondTerm = """<select name="xnxq"><option selected>2027-2028-1</option></select>"""
        assertThrows(LocalImportException::class.java) {
            prepareTimetableHtml(legacyZhengfangPage(yearSelect + termSelect + secondTerm))
        }
    }

    @Test
    fun splitTermDefaultsOnlyToSingleAvailableOptions() {
        val onlyYear = """<select name="xnm"><option disabled>请选择</option><option value="2026">2026</option></select>"""
        val onlyPart = """<select id="xqm"><option value="3">1</option></select>"""
        val draft = readLocalTimetableHtml("单选课表.html", legacyZhengfangPage(onlyYear + onlyPart).encodeToByteArray())
        assertEquals("2026-2027-1", draft?.term)
        val ambiguousYear = yearSelect.replace(" selected=\"selected\"", "")
        val ambiguousPart = termSelect.replace(" selected=\"selected\"", "")
        for (controls in listOf(ambiguousYear + onlyPart, onlyYear + ambiguousPart)) {
            assertThrows(LocalImportException::class.java) { prepareTimetableHtml(legacyZhengfangPage(controls)) }
        }
        assertThrows(LocalImportException::class.java) {
            prepareTimetableHtml(legacyZhengfangPage(onlyYear + onlyPart, title = "个人课表 2026-2027-2"))
        }
    }

    @Test
    fun directoryFileRejectsExplicitDifferentProvider() {
        val clearKingosoft = legacyZhengfangPage(yearSelect + termSelect, title = "青果个人课表").encodeToByteArray()
        assertEquals(TimetableHtmlProvider.KINGOSOFT, readLocalTimetableHtml("课表.html", clearKingosoft)?.detectedProvider)
        val error = assertThrows(LocalImportException::class.java) {
            readLocalTimetableHtml("课表.html", clearKingosoft, TimetableHtmlProvider.ZHENGFANG)
        }
        assertTrue(error.message.orEmpty().contains("与所选入口不符"))
    }

    @Test
    fun kingosoftRowSpanLeavesTheFollowingCourseInTheCorrectWeekdayColumn() {
        val input = """<html><title>青果 2026-2027-1</title><body><table>
            <tr><th>时间</th><th>星期一</th><th>星期二</th><th>星期三</th></tr>
            <tr><td>上午</td><td rowspan="2"><font>合成甲</font><br>1,3,7[1-2]</td><td></td><td></td></tr>
            <tr><td>下午</td><td><font>合成乙</font><br>2,4,8[4-5]</td><td></td></tr>
            </table></body></html>"""
        val courses = replay(prepareTimetableHtml(input), TimetableHtmlProvider.KINGOSOFT)
        assertEquals(listOf("合成甲" to 1, "合成乙" to 2), courses.map { it.getString("name") to it.getInt("day") })
    }

    @Test
    fun kingosoftTwoWeekdaysKeepsMondayBeforeTrailingTuesdayRowSpan() {
        val input = """<html><title>青果 2026-2027-1</title><body><table>
            <tr><td>时段</td><td>周一</td><td>周二</td></tr>
            <tr><td>上午</td><td></td><td rowspan="2"><font>合成乙</font><br>1,3,7[1-2]</td></tr>
            <tr><td>下午</td><td><font>合成甲</font><br>2,4,8[4-5]</td></tr>
            </table></body></html>"""
        val courses = replay(prepareTimetableHtml(input), TimetableHtmlProvider.KINGOSOFT)
        assertEquals(listOf("合成乙" to 2, "合成甲" to 1), courses.map { it.getString("name") to it.getInt("day") })
    }

    @Test
    fun kingosoftOrdinaryGridKeepsWeekdaysAndCampusLocations() {
        val input = """<html><title>青果 2026-2027-1</title><body><table>
            <tr><th>时间</th><th>星期一</th><th>星期二</th></tr>
            <tr><td>上午</td><td></td><td><font>合成乙</font><br>1,3,7[1-2]<br>合成乙校区 乙楼101</td></tr>
            <tr><td>下午</td><td><font>合成甲</font><br>2,4,8[4-5]<br>合成甲校区 甲楼101</td><td></td></tr>
            </table></body></html>"""
        val courses = replay(prepareTimetableHtml(input), TimetableHtmlProvider.KINGOSOFT)
        assertEquals(listOf(2 to "合成乙校区 乙楼101", 1 to "合成甲校区 甲楼101"),
            courses.map { it.getInt("day") to it.getString("position") })
    }

    @Test
    fun kingosoftHostKeepsDifferentLocationsAndCountsExactRepeatsOnce() {
        val provider = TimetableHtmlProvider.KINGOSOFT
        val sample = File(module, "tools/fixtures/kingosoft-campus-list.html").readText().replace("1,3,7周", "1-3周")
        val draft = requireNotNull(readLocalTimetableHtml("青果课表.html", sample.encodeToByteArray(), provider))
        val assets = listOf("../../app/src/main/assets/runtime/script_host.js") +
            catalogParserDependencies(provider.parser).map { "src/main/assets/$it" } +
            "src/main/assets/parsers/${provider.parser}"
        val script = """
            const fs = require('node:fs');
            const vm = require('node:vm');
            const html = fs.readFileSync(0, 'utf8');
            const code = process.argv.slice(1).map(file => fs.readFileSync(file, 'utf8'));
            code.push(`
                __dawnHost.begin(globalThis, html, { targetType });
                const accepted = JSON.parse(__dawnHost.resultJson());
                const firstCourse = JSON.parse(accepted.raw)[0];
                const duplicateParser = { scheduleHtmlParser: () => JSON.stringify([firstCourse, firstCourse]) };
                __dawnHost.begin(duplicateParser, html, { targetType });
                JSON.stringify({ accepted, duplicated: JSON.parse(__dawnHost.resultJson()) });
            `);
            process.stdout.write(vm.runInNewContext(code.join('\n'), { html, targetType: 'parser' }, { timeout: 2000 }));
        """.trimIndent()
        val replay = JSONObject(runNode(staticTimetableForParser(draft, provider), script, assets))
        val execution = scriptExecutionResultFromJson(replay.getJSONObject("accepted").toString())
        assertTrue(execution.ok)
        assertTrue(execution.schemaValid)
        assertEquals(2, execution.resultCount)
        assertEquals("", execution.errorCode)
        assertEquals(listOf("合成甲校区 甲楼101", "合成乙校区 乙楼101"),
            readLocalTimetablePreviewCourses(execution).map { it.location })

        val duplicate = scriptExecutionResultFromJson(replay.getJSONObject("duplicated").toString())
        assertFalse(duplicate.ok)
        assertEquals(ScriptEngine.ERROR_DUPLICATE_RATIO_HIGH, duplicate.errorCode)
        assertThrows(LocalImportException::class.java) {
            readLocalTimetablePreviewCourses(execution.copy(errorCode = ScriptEngine.ERROR_SCHEMA_INVALID))
        }
    }

    /** 复用仓库已有 Node 回放，使用旧正方没有新正方课程 ID 的 HTML 结构。 */
    private fun legacyZhengfangPage(controls: String, title: String = "个人课表"): String = """
        <!doctype html><html><head><title>$title</title></head><body>
        <form>$controls</form>
        <table id="Table1">
            <tr><td>时间</td><td>星期一</td><td>星期二</td><td>星期三</td></tr>
            <tr><td colspan="4">上午</td></tr>
            <tr><td>第1-2节</td><td>合成周一课程<br>周一第1-2节 1,3,7周<br>合成教师<br>合成教学楼</td><td></td><td></td></tr>
        </table></body></html>
    """.trimIndent()

    /** 把应用预处理后的 HTML 送给实际随包脚本，断言解析结果中的星期和课程字段。 */
    private fun replay(draft: LocalTimetableHtml, provider: TimetableHtmlProvider): List<JSONObject> {
        val script = """
            const {executeParser} = require('./tools/school-directory.cjs');
            const html = require('node:fs').readFileSync(0, 'utf8');
            process.stdout.write(JSON.stringify(executeParser(process.argv[1], html)));
        """.trimIndent()
        val output = runNode(staticTimetableForParser(draft, provider), script, listOf(provider.parser.removeSuffix(".js")))
        val parsed = JSONArray(output)
        return List(parsed.length(), parsed::getJSONObject)
    }

    private fun runNode(html: String, script: String, arguments: List<String>): String {
        val process = ProcessBuilder(listOf("node", "-e", script) + arguments)
            .directory(module).redirectErrorStream(true).start()
        try {
            process.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(html) }
            assertTrue("随包解析脚本回放超时", process.waitFor(10, TimeUnit.SECONDS))
            val output = process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            assertEquals(output, 0, process.exitValue())
            return output
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }
}
