package com.dawncourse.feature.import_module.engine

import com.dawncourse.feature.import_module.model.LocalImportException
import com.dawncourse.feature.import_module.model.readLocalTimetablePreviewCourses
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 手动强智网页入口的旧版课槽和隔离脚本结果都必须完整。 */
class GenericQiangZhiWebTest {
    private val engine = QiangZhiApiEngine()

    @Test
    fun `旧版课槽保留有效节次与跳周`() {
        val courses = engine.parseLegacyWebTimetable(table(slot("合成课", "1,3,7周[03-04节]")))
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

    private fun slot(name: String, time: String): String =
        """$name<br><font title="老师">教师甲</font><br><font title="周次(节次)">$time</font><br><font title="教室">教室甲</font>"""
}
