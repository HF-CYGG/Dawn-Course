package com.dawncourse.feature.import_module.model

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalCourseImportTest {
    @Test
    fun csvKeepsQuotedFieldsAndEditableMissingValues() {
        val csv = "\uFEFF课程名,星期,开始节,结束节,开始周,结束周,教师,地点,单双周\r\n" +
            "\"数学,实践\",周日,3,4,1,15,\"老师\"\"甲\",\"教学楼\n201\",单周\r\n" +
            ",未填,1,2,1,2,,,"
        val parsed = parseLocalCourseFile("课表.csv", csv.toByteArray())
        assertEquals(ParsedCourse("数学,实践", "老师\"甲", "教学楼\n201", 7, 3, 2, 1, 15, 1), parsed[0])
        assertTrue(parsed[1].name.isBlank())
        assertEquals(0, parsed[1].dayOfWeek)
        assertThrows(LocalImportException::class.java) { readCourseCsv("课程名,\"截断") }
    }

    @Test
    fun xlsxResolvesFirstSheetAndPreservesSparseColumnsAndStrings() {
        val output = parseLocalCourseFile("课表.xlsx", workbook(sheet()))
        assertEquals(listOf(ParsedCourse("合成数学", "", "A101", 7, 2, 2, 1, 16, 0)), output)
    }

    @Test
    fun xlsxRejectsDtdAndStopsOnAggregateExpansionLimit() {
        val doctype = "<!DOCTYPE worksheet [<!ENTITY extra SYSTEM 'file:///not-a-course-file'>]>"
        assertThrows(LocalImportException::class.java) {
            parseLocalCourseFile("课表.xlsx", workbook(doctype + sheet()))
        }
        assertThrows(LocalImportException::class.java) {
            parseLocalCourseFile(
                "课表.xlsx",
                workbook(sheet(), "xl/unused.xml" to ByteArray(16 * 1024 * 1024 + 1)),
            )
        }
        val xls = assertThrows(LocalImportException::class.java) {
            parseLocalCourseFile("旧表.xls", byteArrayOf(1))
        }
        assertTrue(xls.message.orEmpty().contains("另存为"))
    }

    @Test
    fun wakeUpReadsWeekParityWithoutExpandingInputRanges() {
        val raw = """
            {}
            {}
            []
            [{"id":7,"courseName":"合成课程"}]
            [{"id":7,"day":6,"startNode":5,"step":2,"startWeek":1,"endWeek":14,"type":2}]
        """.trimIndent()
        val parsed = parseLocalCourseFile("课表.wakeup_schedule", raw.toByteArray()).single()
        assertEquals(ParsedCourse("合成课程", "", "", 6, 5, 2, 1, 14, 2), parsed)
        assertEquals("sample_key", wakeUpShareKey("复制后打开 WakeUp\n分享口令：sample_key"))
        assertEquals(null, wakeUpShareKey("https://example.invalid/share?key=sample_key"))
    }

    @Test
    fun systemSharesTreatOnlyExplicitWakeUpContentAsAnOnlineImportCandidate() {
        assertEquals(null, wakeUpShareKey("synthetic_note", allowBareKey = false))
        assertEquals(null, wakeUpShareKey("分享口令：sample_key", allowBareKey = false))
        assertEquals(null, wakeUpShareKey("https://i.wakeup.fun/other?key=sample_key", allowBareKey = false))
        assertEquals("sample_key", wakeUpShareKey("WakeUp 课程表 口令：sample_key", allowBareKey = false))
        assertEquals("sample_key", wakeUpShareKey("https://i.wakeup.fun/share_schedule/get?key=sample_key", allowBareKey = false))
        assertEquals("sample_key", wakeUpShareKey("sample_key"))
    }

    @Test
    fun csvRejectsTooManyRows() {
        val content = "name,day,startSection,endSection,startWeek,endWeek\n" +
            "合成课程,1,2,3,1,8\n".repeat(MAX_IMPORT_ROWS + 1)
        assertThrows(LocalImportException::class.java) { parseLocalCourseFile("课表.csv", content.toByteArray()) }
    }

    private fun sheet(): String {
        val headers = listOf("课程名", "星期", "开始节", "结束节", "开始周", "结束周", "教师", "地点")
        val header = headers.mapIndexed { index, name ->
            "<c r='${'A' + index}1' t='inlineStr'><is><t>$name</t></is></c>"
        }.joinToString("")
        return """<worksheet><sheetData><row r="1">$header</row><row r="2">
            <c r="A2" t="s"><v>0</v></c><c r="B2"><v>7</v></c>
            <c r="C2"><v>2</v></c><c r="D2"><v>3</v></c><c r="E2"><v>1</v></c><c r="F2"><v>16</v></c>
            <c r="H2" t="inlineStr"><is><t>A101</t></is></c></row></sheetData></worksheet>"""
    }

    private fun workbook(worksheet: String, extra: Pair<String, ByteArray>? = null): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            val entries = listOf(
                "[Content_Types].xml" to """<Types><Override PartName="/xl/workbook.xml"
                   ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/></Types>""",
                "xl/workbook.xml" to """<workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                   <sheets><sheet r:id="rId3"/><sheet r:id="rId1"/></sheets></workbook>""",
                "xl/_rels/workbook.xml.rels" to """<Relationships>
                   <Relationship Id="rId1" Type="ooxml/worksheet" Target="worksheets/sheet1.xml"/>
                   <Relationship Id="rId2" Type="ooxml/sharedStrings" Target="sharedStrings.xml"/>
                   <Relationship Id="rId3" Type="ooxml/worksheet" Target="worksheets/sheet3.xml"/></Relationships>""",
                "xl/sharedStrings.xml" to "<sst><si><r><t>合成</t></r><r><t>数学</t></r></si></sst>",
                "xl/worksheets/sheet1.xml" to "<worksheet/>",
                "xl/worksheets/sheet3.xml" to worksheet,
            ).map { (name, value) -> name to value.toByteArray(Charsets.UTF_8) }
            (entries + listOfNotNull(extra)).forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }
}
