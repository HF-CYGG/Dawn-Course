package com.dawncourse.feature.import_module.engine

import com.dawncourse.core.domain.model.EduFingerprintV1
import com.dawncourse.core.domain.model.MAX_SECTIONS
import com.dawncourse.core.domain.model.MAX_WEEKS
import com.dawncourse.core.domain.util.runSuspendCatching
import com.dawncourse.feature.import_module.catalog.catalogParserDependencies
import com.dawncourse.feature.import_module.model.LocalImportException
import com.dawncourse.feature.import_module.model.LocalTimetableHtml
import com.dawncourse.feature.import_module.model.ParsedCourse
import com.dawncourse.feature.import_module.model.TimetableHtmlProvider
import com.dawncourse.feature.import_module.model.readLocalTimetablePreviewCourses
import com.dawncourse.feature.import_module.model.staticTimetableForParser
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
    fun `旧版和标准强智课槽缺节次时不能使用其他解析器的局部结果`() = runBlocking {
        val complete = slot("完整课", "1-6周[03-04节]")
        val incomplete = slot("缺节次课", "1-6周")
        val legacy = table(complete + "---------------------" + incomplete)
        val standard = standardGrid(
            """<div class="kbcontent1">$complete</div>""",
            """<div class="kbcontent1">$incomplete</div>""",
        ).replace("第3节", "时段")
        val partial = engine.parseHtmlWithJsoup(legacy)
        assertEquals(listOf("完整课"), partial.map { it.name })
        for (html in listOf(legacy, standard)) {
            val result = selectSmartTimetable(smartFallbackProviders(emptyList()), TimetableHtmlProvider.KINGOSOFT) { provider ->
                if (provider == TimetableHtmlProvider.QIANGZHI) {
                    readGenericQiangZhiWebTimetable(html, engine, smart = true) { replayBundledScript(it) }
                } else partial
            }
            assertEquals(SmartTimetableSelection.IncompleteQiangZhi, result)
        }
    }

    @Test
    fun `没有星期表头的标准强智课格缺节次时拒绝青果局部结果`() = runBlocking {
        fun course(name: String, time: String) = """<div class="timetable_con"><u class="title">$name</u>
            <span title="节/周">$time</span><span title="教师">合成甲</span><span title="教室">A101</span></div>"""
        val html = """<table id="kbtable"><tr>
            <td id="1-3" class="td">${course("合成完整课", "(3-4节) 1-3周")}</td>
            <td id="2-3">${course("合成缺节次课", "1-3周")}</td>
            </tr></table>"""
        val alternative = replayBundledScript(html, TimetableHtmlProvider.KINGOSOFT)
        assertEquals(listOf("合成完整课"), alternative.map { it.name })
        assertEquals(SmartTimetableSelection.IncompleteQiangZhi, replaySmart(html))
    }

    @Test
    fun `青果明细复用强智样式只有在确认强智个人课表路由时才触发结构拒绝`() = runBlocking {
        val html = """<table>
            <tr><th>课程名称</th><th>星期</th><th>周次</th><th>节次</th><th>教师</th><th>上课地点</th></tr>
            <tr><td><span class="kbcontent">合成青果课</span></td><td>星期三</td>
                <td>1,3,7周</td><td>3-4节</td><td>合成甲</td><td>A101</td></tr></table>"""
        assertThrows(IncompleteQiangZhiWebTimetable::class.java) { engine.parseLegacyWebTimetable(html) }

        val kingosoft = replayBundledScript(html, TimetableHtmlProvider.KINGOSOFT)
        assertTrue(kingosoft.isNotEmpty() && kingosoft.all { it.name == "合成青果课" && it.dayOfWeek == 3 })
        assertEquals(SmartTimetableSelection.Ready(kingosoft), replaySmart(html))

        val route = EduFingerprintV1.probes.single { it.id == "qiangzhi.xskb_list_do" }
        val capture = SmartTimetableCapture(html, false, setOf(route), listOf(0), tableCount = 1)
        assertEquals(SmartTimetableSelection.IncompleteQiangZhi, replaySmart(html, capture))
        assertFalse(capture.copy(tableCount = 2).hasQiangZhiPersonalRoute())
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
        val foreignGrid = standardGrid("", "").replace("id=\"kbtable\"", "id=\"another-grid\"")
        val mismatched = assertThrows(LocalImportException::class.java) { readQiangZhiWebPreviewCourses(foreignGrid, execution) }
        assertNotEquals(IncompleteQiangZhiWebTimetable::class.java, mismatched.javaClass)
        val timedOut = execution.copy(ok = false, errorCode = ScriptEngine.ERROR_TIMEOUT, diagnostics = emptyList())
        val timedOutFailure = assertThrows(LocalImportException::class.java) {
            readQiangZhiWebPreviewCourses(standardGrid("", ""), timedOut)
        }
        assertNotEquals(IncompleteQiangZhiWebTimetable::class.java, timedOutFailure.javaClass)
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

    private suspend fun replaySmart(html: String, capture: SmartTimetableCapture? = null): SmartTimetableSelection =
        selectSmartTimetable(smartFallbackProviders(emptyList()), preferred = null) { provider ->
            runSuspendCatching {
                if (provider == TimetableHtmlProvider.QIANGZHI) {
                    readGenericQiangZhiWebTimetable(
                        html, engine, smart = true, confirmedPersonalRoute = capture?.hasQiangZhiPersonalRoute() == true,
                    ) { replayBundledScript(it) }
                } else {
                    replayBundledScript(html, provider)
                }
            }.getOrElse {
                if (it is IncompleteQiangZhiWebTimetable) throw it
                emptyList()
            }
        }

    private fun replayBundledScript(
        html: String,
        provider: TimetableHtmlProvider = TimetableHtmlProvider.QIANGZHI,
    ): List<ParsedCourse> {
        val module = listOf(File("feature/import"), File(".")).first { File(it, "tools/school-directory.cjs").isFile }
        val parser = provider.parser
        val assets = listOf("../../app/src/main/assets/runtime/script_host.js") +
            catalogParserDependencies(parser).map { "src/main/assets/$it" } + "src/main/assets/parsers/$parser"
        val script = """
            const fs = require('node:fs');
            const vm = require('node:vm');
            const html = fs.readFileSync(0, 'utf8');
            const [parser, ...files] = process.argv.slice(1);
            const code = files.map(file => fs.readFileSync(file, 'utf8'));
            if (parser === 'qiangzhi.js') {
              const guard = fs.readFileSync('src/main/assets/school-catalog/qiangzhi-web-strict.js', 'utf8');
              code.push(';(' + guard + ')($MAX_WEEKS, $MAX_SECTIONS);');
            }
            code.push('__dawnHost.begin(globalThis, html, { targetType });');
            code.push('const result = JSON.parse(__dawnHost.resultJson());');
            code.push('result.diagnostics = (globalThis.__dc_diag || []).slice(0, 512); JSON.stringify(result);');
            process.stdout.write(vm.runInNewContext(code.join('\n'), { html, targetType: 'parser' }, { timeout: 2000 }));
        """.trimIndent()
        val process = ProcessBuilder(listOf("node", "-e", script, parser) + assets).directory(module).redirectErrorStream(true).start()
        try {
            val input = staticTimetableForParser(LocalTimetableHtml(html, "", provider), provider)
            process.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(input) }
            assertTrue("随包解析脚本回放超时", process.waitFor(10, TimeUnit.SECONDS))
            val output = process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            assertEquals(output, 0, process.exitValue())
            val execution = scriptExecutionResultFromJson(output)
            return if (provider == TimetableHtmlProvider.QIANGZHI) readQiangZhiWebPreviewCourses(html, execution)
            else readLocalTimetablePreviewCourses(execution)
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }
}
