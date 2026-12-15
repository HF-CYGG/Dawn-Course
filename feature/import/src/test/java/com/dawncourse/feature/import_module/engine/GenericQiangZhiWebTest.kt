package com.dawncourse.feature.import_module.engine

import com.dawncourse.core.domain.model.MAX_SECTIONS
import com.dawncourse.core.domain.model.MAX_WEEKS
import com.dawncourse.feature.import_module.catalog.catalogParserDependencies
import com.dawncourse.feature.import_module.model.LocalImportException
import com.dawncourse.feature.import_module.model.ParsedCourse
import com.dawncourse.feature.import_module.model.TimetableHtmlProvider
import com.dawncourse.feature.import_module.model.readLocalTimetablePreviewCourses
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 手动强智网页入口的旧版课槽和隔离脚本结果都必须完整。 */
class GenericQiangZhiWebTest {
    private val engine = QiangZhiApiEngine()

    @Test
    fun `旧版课槽保留有效节次与跳周`() = runBlocking {
        val html = table(slot("合成课", "1,3,7周[03-04节]"))
        val courses = readGenericQiangZhiWebTimetable(html, engine) { _ -> error("旧版课表无需运行脚本") }
        assertEquals(setOf(1, 3, 7), courses.flatMap { course ->
            (course.startWeek..course.endWeek).filter { course.weekType == 0 || it % 2 == course.weekType % 2 }
        }.toSet())
        assertTrue(courses.isNotEmpty() && courses.all { it.dayOfWeek == 1 && it.startSection == 3 && it.duration == 2 })
    }

    @Test
    fun `旧版课槽展开前拒绝超限周和节次区间`() {
        listOf("1-54周[03-04节]", "1-6周[01-65节]", "1-21474836470周[03-04节]", "1-6周[01-21474836470节]")
            .forEach { time ->
                val failure = assertThrows(LocalImportException::class.java) {
                    engine.parseLegacyWebTimetable(table(slot("合成课", time)))
                }
                assertTrue(failure.message.orEmpty().contains("超出范围"))
            }
    }

    @Test
    fun `同格完整课和缺节次课使手动预览失败 旧调用维持原行为`() {
        val html = table(slot("完整课", "1-6周[03-04节]") + "---------------------" + slot("缺节次课", "1-6周"))
        assertEquals(listOf("完整课"), engine.parseHtmlWithJsoup(html).map { it.name })
        val failure = assertThrows(LocalImportException::class.java) { engine.parseLegacyWebTimetable(html) }
        assertTrue(failure.message.orEmpty().contains("缺少有效周次或节次"))
        val genericFailure = assertThrows(LocalImportException::class.java) {
            runBlocking { parseGenericWithBundledScript(html) }
        }
        assertEquals(failure.message, genericFailure.message)
    }

    @Test
    fun standardGridWithoutNumericIdReachesBundledScript() = runBlocking {
        val html = standardGrid("""<div class="kbcontent">${slot("合成标准课", "1-3周[03-04节]")}</div>""", "")
        assertThrows(LocalImportException::class.java) { engine.parseLegacyWebTimetable(html) }

        val courses = parseGenericWithBundledScript(html)
        assertEquals(listOf("合成标准课"), courses.map { it.name })
        assertEquals(listOf(1 to 3), courses.map { it.dayOfWeek to it.startSection })
        assertEquals(2, courses.single().duration)
    }

    @Test
    fun mixedGridDoesNotReturnOnlyTheLegacySlotsOrDoubleCountThem() = runBlocking {
        val oldSlot = slot("合成旧槽课", "1-3周[03-04节]", teacher = "合成甲", room = "A101")
        val standardSlot = slot("合成标准课", "1-3周[03-04节]", teacher = "合成甲", room = "B101")
        val modernMirror = """<table><tr><td id="1-3"><div class="timetable_con">
            <u class="title">合成旧槽课</u><span title="教师">合成甲</span>
            <span title="教室">A101</span><span title="节/周">(3-4节) 1-3周</span>
            </div></td></tr></table>"""
        val html = standardGrid(
            """<div id="td13" class="kbcontent">$oldSlot</div>""",
            """<div class="kbcontent1">$standardSlot</div>""",
        ) + modernMirror
        assertEquals(listOf("合成旧槽课"), engine.parseLegacyWebTimetable(html).map { it.name })

        val courses = parseGenericWithBundledScript(html).sortedBy { it.dayOfWeek }
        assertEquals(listOf("合成旧槽课", "合成标准课"), courses.map { it.name })
        assertEquals(listOf(1, 2), courses.map { it.dayOfWeek })
        assertEquals(listOf("A101", "B101"), courses.map { it.location })
        assertTrue(courses.all { it.startSection == 3 && it.duration == 2 })
    }

    @Test
    fun independentLegacyAndScriptTablesKeepBothLayoutsAndDeduplicateExactCourses() = runBlocking {
        val oldTable = table(
            slot("合成旧表课", "1-3周[03-04节]", teacher = "合成甲", room = "A101") +
                "---------------------" +
                slot("合成两表课", "1-3周[03-04节]", teacher = "合成甲", room = "A203"),
        )
        val scriptedLessons = listOf(
            Triple("合成两表课", "合成甲", "A203"),
            Triple("合成两表课", "合成甲", "B203"),
            Triple("合成新版课", "合成乙", "B101"),
        ).joinToString("") { (name, teacher, room) ->
            """<div class="timetable_con"><u class="title">$name</u><span title="教师">$teacher</span>
                <span title="教室">$room</span><span title="节/周">(3-4节) 1-3周</span></div>"""
        }
        val scriptTable = """<table><tr><td id="1-3">$scriptedLessons</td></tr></table>"""

        val courses = readGenericQiangZhiWebTimetable(oldTable + scriptTable, engine) { scriptHtml ->
            assertFalse(scriptHtml.contains("合成旧表课"))
            replayBundledScript(scriptHtml)
        }
        assertEquals(4, courses.size)
        assertEquals(
            setOf("合成旧表课" to "A101", "合成两表课" to "A203", "合成两表课" to "B203", "合成新版课" to "B101"),
            courses.map { it.name to it.location }.toSet(),
        )
        assertTrue(courses.all {
            it.dayOfWeek == 1 && it.startSection == 3 && it.duration == 2 &&
                it.startWeek == 1 && it.endWeek == 3 && it.weekType == 0
        })
    }

    @Test
    fun independentLegacyFailureStillRejectsThePageWithAValidStandardTable() {
        val oldTable = table(slot("合成缺节次课", "1-3周"))
        val scriptTable = standardGrid("""<div class="kbcontent">${slot("合成标准课", "1-3周[03-04节]")}</div>""", "")
        val failure = assertThrows(LocalImportException::class.java) {
            runBlocking { parseGenericWithBundledScript(oldTable + scriptTable) }
        }
        assertTrue(failure.message.orEmpty().contains("缺少有效周次或节次"))
    }

    @Test
    fun mixedGridKeepsDiagnosticsWhenStandardSlotIsIncomplete() {
        val html = standardGrid(
            """<div id="td13" class="kbcontent">${slot("合成旧槽课", "1-3周[03-04节]")}</div>""",
            """<div class="kbcontent1">${slot("越界合成课", "1-99周[03-04节]")}</div>""",
        )
        assertThrows(LocalImportException::class.java) { runBlocking { parseGenericWithBundledScript(html) } }
    }

    @Test
    fun `宿主有部分课程时诊断仍显示完整性错误`() {
        val execution = ScriptEngine.ScriptExecutionResult(
            raw = """[{"name":"完整课","day":1,"weeks":[1],"sections":[1,2]}]""",
            ok = true, schemaValid = true, resultCount = 1, errorCode = "", errorMessage = "",
            entryUsed = "scheduleHtmlParser", contractVersion = ScriptEngine.SUPPORTED_CONTRACT_VERSION,
            diagnostics = listOf("no_sections"),
        )
        val failure = assertThrows(LocalImportException::class.java) { readLocalTimetablePreviewCourses(execution) }
        assertTrue(failure.message.orEmpty().contains("未能完整识别课表"))
    }

    private fun table(html: String): String = """<table><tr><td><div class="kbcontent" id="td13">$html</div></td></tr></table>"""

    private fun standardGrid(left: String, right: String): String = """<table id="kbtable">
        <tr><th>节次</th><th>星期一</th><th>星期二</th></tr>
        <tr><td>第3节</td><td>$left</td><td>$right</td></tr></table>"""

    private fun slot(name: String, time: String, teacher: String = "教师甲", room: String = "教室甲"): String =
        """$name<br><font title="老师">$teacher</font><br><font title="周次(节次)">$time</font><br><font title="教室">$room</font>"""

    /** 用生产选择逻辑运行实际随包 JS、强智严格校验和统一宿主。 */
    private suspend fun parseGenericWithBundledScript(html: String): List<ParsedCourse> =
        readGenericQiangZhiWebTimetable(html, engine) { scriptHtml -> replayBundledScript(scriptHtml) }

    private fun replayBundledScript(html: String): List<ParsedCourse> {
        val module = listOf(File("feature/import"), File(".")).first { File(it, "tools/school-directory.cjs").isFile }
        val parser = TimetableHtmlProvider.QIANGZHI.parser
        val assets = listOf("../../app/src/main/assets/runtime/script_host.js") +
            catalogParserDependencies(parser).map { "src/main/assets/$it" } + "src/main/assets/parsers/$parser"
        val script = """
            const fs = require('node:fs');
            const vm = require('node:vm');
            const html = fs.readFileSync(0, 'utf8');
            const code = process.argv.slice(1).map(file => fs.readFileSync(file, 'utf8'));
            const guard = fs.readFileSync('src/main/assets/school-catalog/qiangzhi-web-strict.js', 'utf8');
            code.push(';(' + guard + ')($MAX_WEEKS, $MAX_SECTIONS);');
            code.push('__dawnHost.begin(globalThis, html, { targetType });');
            code.push('const result = JSON.parse(__dawnHost.resultJson());');
            code.push('result.diagnostics = (globalThis.__dc_diag || []).slice(0, 512); JSON.stringify(result);');
            process.stdout.write(vm.runInNewContext(code.join('\n'), { html, targetType: 'parser' }, { timeout: 2000 }));
        """.trimIndent()
        val process = ProcessBuilder(listOf("node", "-e", script) + assets).directory(module).redirectErrorStream(true).start()
        try {
            process.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(html) }
            assertTrue("随包强智脚本回放超时", process.waitFor(10, TimeUnit.SECONDS))
            val output = process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            assertEquals(output, 0, process.exitValue())
            return readLocalTimetablePreviewCourses(scriptExecutionResultFromJson(output))
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }
}
