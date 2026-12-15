package com.dawncourse.feature.import_module

import java.security.MessageDigest
import org.json.JSONObject
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 所有输入均为合成数据，隐私断言只报告命中数。 */
class DiagnosticHtmlSanitizerTest {
    /** 相邻单元格里的身份字段和任意有值控件不能随有效课表进入正文。 */
    @Test
    fun adjacentIdentityAndFormValues_areRemovedWhileScheduleSurvives() {
        val raw = """
            <form name="timetableFilter">
                <input name="xgh" value="syntheticFormAccount">
                <input name="semester" value="syntheticControlValue">
                <textarea>syntheticTextArea</textarea>
                <table id="kbtable">
                    <tr><td>姓 名</td><td>合成访客甲</td></tr>
                    <tr><td>学号：</td><td>AlphaSyntheticAccount</td></tr>
                    <tr><th>节次</th><th>星期一</th><th>星期二</th><th>星期三</th></tr>
                    <tr><th>1-2</th><td rowspan="2" colspan="2">线性代数<br>第1-8周<br>实验楼A101</td><td>英语</td></tr>
                </table>
            </form>
        """.trimIndent()

        val sample = DiagnosticHtmlSanitizer.sanitizeTimetable(raw)
        assertAbsent(sample.content, "合成访客甲", "AlphaSyntheticAccount", "syntheticFormAccount",
            "syntheticControlValue", "syntheticTextArea", "timetableFilter")
        assertTrue(listOf("线性代数", "第1-8周", "实验楼A101", "英语").all(sample.content::contains))
        val cell = Jsoup.parse(sample.content).selectFirst("td[rowspan=2][colspan=2]")
        assertTrue(cell?.wholeText()?.contains("代数\n第1-8周") == true)
        assertEquals(sample.content, buildSanitizedDiagnosticExport(raw))
        val hash = MessageDigest.getInstance("SHA-256").digest(sample.content.toByteArray(Charsets.UTF_8))
        assertEquals(hash.joinToString("") { "%02x".format(it) }, sample.contentSha256)
    }

    /** 隐藏表单、事件、带用户信息的资源、评论和无效的实体标签不会重新出现在投影中。 */
    @Test
    fun hiddenPageAndPayloadAttributes_areRemovedStructurally() {
        val raw = """
            <!DOCTYPE html><html><head><title>合成页面身份</title>
            <meta http-equiv="refresh" content="0;url=/go?anything=syntheticMeta">
            <link href="https://member:syntheticCredential@example.test/resource?unknown=syntheticQuery">
            <script>var ignored = 'syntheticScript';</script></head>
            <body onload="syntheticEvent">
            <!-- syntheticComment --><input type=hidden name=anything value=syntheticHiddenField>
            <table id="schedule"><tr><td colspan="2">
                合成化学<br>4-6周
                <span style="font-size: 12px; DISPLAY : none !important">syntheticHiddenSpan</span>
                <span aria-hidden="true">syntheticAria</span><div hidden>syntheticHiddenNode</div>
                <img alt="syntheticAvatar" src="/syntheticImage">
                <button formaction="/syntheticButtonPath">syntheticButton</button>
                <a onclick="syntheticOnClick" title="syntheticTitle" data-value="syntheticData">实验楼B202</a>
            </td><td>&amp;lt;input value=syntheticEscapedInput&amp;gt;</td></tr></table></body></html>
        """.trimIndent()

        val projection = DiagnosticHtmlSanitizer.sanitizeTimetable(raw).content
        assertAbsent(projection, "synthetic", "合成页面身份")
        assertTrue(listOf("合成化学", "4-6周", "实验楼B202").all(projection::contains))
        val output = Jsoup.parse(projection).body()
        assertTrue(output.getAllElements().drop(1).all { tag ->
            tag.normalName() in setOf("table", "tbody", "tr", "th", "td") &&
                tag.attributes().all { it.key in setOf("rowspan", "colspan") }
        })
    }

    /** 拆开的身份标签、姓名和列对齐的编码学号均去除，节次和教室编号保留。 */
    @Test
    fun nestedAndEncodedIdentity_doesNotEnterCellText() {
        val raw = """
            <table>
                <thead><tr><th><span>姓</span><span>名</span></th><th>课程名称</th><th>教室</th><th>周次</th></tr></thead>
                <tr><td><span>合成</span><b>访客乙</b></td><td>数据结构</td><td>机房C303</td></tr>
                <tr><td>姓名：<br><span>合成访客丙</span></td><td>第1-2节</td><td>9-16周</td></tr>
                <tr><td colspan="2"><span>学</span><span>号</span>：<br>%53yntheticIdentifier</td><td>概率论</td></tr>
                <tr><td></td><td>信号处理</td><td><b>9500</b><i>880011</i></td></tr>
            </table>
        """.trimIndent()

        val projection = DiagnosticHtmlSanitizer.sanitizeTimetable(raw).content
        assertAbsent(projection, "访客乙", "访客丙", "SyntheticIdentifier", "9500880011")
        assertTrue(listOf("数据结构", "机房C303", "第1-2节", "9-16周", "概率论", "信号处理").all(projection::contains))
    }

    /** 同一课表分别按当前分组和旧版浏览器直接拼 tr 的形态送入清洗器。 */
    @Test
    fun mixedColumnHeadings_maskIdentityInGroupedAndLegacyBrowserProjections() {
        for (alias in listOf("xm", "xh", "student_no", "full_name")) {
            val heading = "<tr><th>$alias</th><th>备注</th><th>课程名称</th></tr>"
            val row = "<tr><td>SyntheticVisitorAlpha</td><td>合成保留备注</td><td>线性代数</td></tr>"
            val formats = listOf(
                "<thead>$heading</thead><tbody>$row</tbody>", heading + row,
                heading.replace("<th>备注</th>", "<td>备注</td>") + row
            )
            for (format in formats) {
                val raw = """<table id="dawn-timetable">$format</table>"""
                val sample = DiagnosticHtmlSanitizer.sanitizeTimetable(raw)
                val parsed = Jsoup.parse(sample.content).select("tr")
                assertAbsent(sample.content, "SyntheticVisitorAlpha")
                assertEquals(listOf("", "备注", "课程名称"), parsed[0].children().map { it.text() })
                assertEquals(listOf("", "合成保留备注", "线性代数"), parsed[1].children().map { it.text() })
                assertEquals(sample.content, buildSanitizedDiagnosticExport(raw))
            }
        }
    }

    /** 实际浏览器会用固定标记记录被移除的隐私别名。跨度在所属行组内计算。 */
    @Test
    fun browserHeaderMarker_masksWholeColumnGroupAndDoesNotLeaveProjection() {
        val raw = """
            <table id="dawn-timetable"><thead>
                <tr><th rowspan="3">节次</th><th colspan="2" scope="colgroup" data-dawn-private-header="1"></th><th>课程名称</th></tr>
                <tr><th>合成身份列甲</th><th>合成身份列乙</th><th>备注</th></tr>
            </thead><tbody>
                <tr><th scope="row" rowspan="2">第1-2节</th><td>SyntheticAccountBravo</td><td>SyntheticNameCharlie</td><td>概率论</td></tr>
                <tr><td colspan="2">SyntheticMergedIdentity</td><td>合成保留备注</td></tr>
            </tbody></table>
        """.trimIndent()

        val sample = DiagnosticHtmlSanitizer.sanitizeTimetable(raw)
        assertAbsent(sample.content, "SyntheticAccountBravo", "SyntheticNameCharlie", "SyntheticMergedIdentity",
            "合成身份列甲", "合成身份列乙", PRIVATE_HEADER_ATTRIBUTE, "scope=", "dawn-timetable")
        val projected = Jsoup.parse(sample.content).select("tr")
        assertEquals(listOf("第1-2节", "", "", "概率论"), projected[2].children().map { it.text() })
        assertEquals(listOf("", "合成保留备注"), projected[3].children().map { it.text() })
        assertEquals("2", projected[0].child(0).attr("rowspan"))
        assertEquals("2", projected[0].child(1).attr("colspan"))
        assertEquals("2", projected[2].child(0).attr("rowspan"))
        assertEquals("2", projected[3].child(0).attr("colspan"))
    }

    @Test
    fun hiddenTableSlots_preserveIdentityColumnsAndSpanPositions() {
        val raw = """
            <table id="dawn-timetable">
                <thead><tr><th hidden colspan="2">SyntheticHiddenHeading</th><th>xm</th>
                    <th>课程名称</th><th>任课教师</th><th>教室</th></tr></thead>
                <tbody>
                    <tr><th scope="row" rowspan="2" colspan="2">第1-2节</th>
                        <td>SyntheticIdentityAlpha</td><td>线性代数</td><td>合成教师甲</td><td>实验楼A101</td></tr>
                    <tr hidden><td colspan="4">SyntheticHiddenRow</td></tr>
                    <tr><td style="display:none" colspan="2">SyntheticHiddenCell</td>
                        <td>SyntheticIdentityBravo</td><td>概率论</td><td>合成教师乙</td><td>实验楼B202</td></tr>
                </tbody>
            </table>
        """.trimIndent()
        val visible = raw
            .replace("""<th hidden colspan="2">SyntheticHiddenHeading</th>""", """<th colspan="2"></th>""")
            .replace("""<tr hidden><td colspan="4">SyntheticHiddenRow</td></tr>""", """<tr><td colspan="4"></td></tr>""")
            .replace("""<td style="display:none" colspan="2">SyntheticHiddenCell</td>""", """<td colspan="2"></td>""")

        for (input in listOf(raw, visible)) {
            val sample = DiagnosticHtmlSanitizer.sanitizeTimetable(input)
            assertAbsent(sample.content, "Synthetic")
            val rows = Jsoup.parse(sample.content).select("tr")
            assertEquals(listOf("第1-2节", "", "线性代数", "合成教师甲", "实验楼A101"), rows[1].children().map { it.text() })
            assertEquals(listOf("", "", "概率论", "合成教师乙", "实验楼B202"), rows[3].children().map { it.text() })
            assertEquals("2", rows[0].child(0).attr("colspan"))
            assertEquals("2", rows[1].child(0).attr("rowspan"))
            assertEquals("4", rows[2].child(0).attr("colspan"))
            assertEquals("2", rows[3].child(0).attr("colspan"))
            assertEquals(sample.content, buildSanitizedDiagnosticExport(input))
        }
    }

    @Test
    fun titleOnlyThead_keepsBodyColumnHeadingsAndCourseFields() {
        val raw = """
            <table id="dawn-timetable">
                <thead><tr><th colspan="5">本学期课表</th></tr></thead>
                <tbody>
                    <tr><td>student_no</td><td>课程名称</td><td>任课教师</td><td>地点</td><td>节次</td></tr>
                    <tr><td>SyntheticAccountCharlie</td><td>数据结构</td><td>合成教师丙</td><td>教室C303</td><td>第3-4节</td></tr>
                </tbody>
            </table>
        """.trimIndent()

        val sample = DiagnosticHtmlSanitizer.sanitizeTimetable(raw)
        assertAbsent(sample.content, "SyntheticAccountCharlie")
        val rows = Jsoup.parse(sample.content).select("tr")
        assertEquals(listOf("", "课程名称", "任课教师", "地点", "节次"), rows[1].children().map { it.text() })
        assertEquals(listOf("", "数据结构", "合成教师丙", "教室C303", "第3-4节"), rows[2].children().map { it.text() })
        assertEquals(sample.content, buildSanitizedDiagnosticExport(raw))
        assertEquals(diagnosticSha256(sample.content), sample.contentSha256)
    }

    @Test
    fun hiddenRowSpanZero_isResolvedWithinItsBodyGroup() {
        val raw = """
            <table id="dawn-timetable">
                <thead><tr><th>节次</th><th>xh</th><th>课程名称</th><th>教室</th></tr></thead>
                <tbody>
                    <tr><td aria-hidden="true" rowspan="0">SyntheticHiddenAxis</td>
                        <td>SyntheticAccountFirst</td><td>图论</td><td>教室A101</td></tr>
                    <tr><td>SyntheticAccountSecond</td><td>算法设计</td><td>教室B202</td></tr>
                </tbody>
                <tbody><tr><th scope="row">第5-6节</th><td>SyntheticAccountThird</td><td>数据库</td><td>教室C303</td></tr></tbody>
            </table>
        """.trimIndent()

        val content = DiagnosticHtmlSanitizer.sanitizeTimetable(raw).content
        assertAbsent(content, "Synthetic", "aria-hidden")
        val rows = Jsoup.parse(content).select("tr")
        assertEquals("2", rows[1].child(0).attr("rowspan"))
        assertEquals(listOf("", "算法设计", "教室B202"), rows[2].children().map { it.text() })
        assertEquals(listOf("第5-6节", "", "数据库", "教室C303"), rows[3].children().map { it.text() })
    }

    @Test
    fun uncertainIdentityColumnLayout_omitsTheTableBody() {
        val header = "<thead><tr><th>节次</th><th>xh</th><th>课程名称</th><th>教师</th></tr></thead>"
        val missingSlot = "<tr><td>SyntheticUnalignedAccount</td><td>合成课程</td><td>合成教师</td></tr>"
        val conflictingSpan = """
            <tr><td>第1节</td><td rowspan="2">SyntheticAccount</td><td>合成课程</td><td>合成教师</td></tr>
            <tr><td colspan="2">SyntheticOverlap</td><td>合成课程</td><td>合成教师</td></tr>
        """.trimIndent()
        val inputs = listOf(
            """<table id="dawn-timetable">$header<tbody>$missingSlot</tbody></table>""",
            """<table id="dawn-timetable">$header<tbody>$conflictingSpan</tbody></table>""",
            """<table id="dawn-timetable"><thead><tr><th colspan="3">课表</th></tr></thead><tbody>
                <tr hidden><td>xh</td><td>课程名称</td><td>教师</td></tr>
                $missingSlot</tbody></table>""",
            """<table id="dawn-timetable" $TRUNCATED_TABLE_LAYOUT_ATTRIBUTE="1">$header<tbody>
                <tr><td>第1节</td><td>SyntheticAccount</td><td>合成课程</td><td>合成教师</td></tr>
                </tbody></table>"""
        )

        for (input in inputs) {
            assertTrue(DiagnosticHtmlSanitizer.sanitizeTimetable(input).content.isBlank())
            assertTrue(buildSanitizedDiagnosticExport(input).isBlank())
        }
    }

    @Test
    fun legacyHeaderWithAmbiguousCrossingSpan_hasNoUsableProjection() {
        val raw = """
            <table id="dawn-timetable">
                <tr><th rowspan="2">节次</th><th>xm</th><th>备注</th><th>课程名称</th></tr>
                <tr><td>第1-2节</td><td>SyntheticAmbiguousIdentity</td><td>合成保留备注</td><td>概率论</td></tr>
            </table>
        """.trimIndent()

        assertTrue(DiagnosticHtmlSanitizer.sanitizeTimetable(raw).content.isBlank())
    }

    @Test
    fun weekdayHeadingsAndRowAxis_preserveOrdinaryScheduleAndWeekText() {
        val raw = """
            <table>
                <tr><th>节次</th><th>Mon</th><th>Tue</th><th>Wed</th></tr>
                <tr><th scope="row">xm</th><td>SyntheticHorizontalName</td><td>空</td><td>空</td></tr>
                <tr><th scope="row" data-dawn-private-header="1"></th><td>SyntheticMarkedName</td><td>空</td><td>空</td></tr>
                <tr><th scope="row" rowspan="2">第1-2节</th><td>组合数学<br>3-12周（长周）</td><td>科学史<br>1-4周（短周）</td><td>英语</td></tr>
                <tr><td colspan="2">数据库</td><td>计算机图形学</td></tr>
            </table>
        """.trimIndent()

        val projection = DiagnosticHtmlSanitizer.sanitizeTimetable(raw).content
        assertAbsent(projection, "SyntheticHorizontalName", "SyntheticMarkedName", "scope=", PRIVATE_HEADER_ATTRIBUTE)
        assertTrue(listOf("Mon", "Tue", "Wed", "第1-2节", "组合数学", "3-12周（长周）", "科学史", "1-4周（短周）",
            "英语", "数据库", "计算机图形学", "rowspan=\"2\"", "colspan=\"2\"").all(projection::contains))
    }

    /** 正方链接的 xh/xm、欢迎条、路径与未知参数一起丢弃。 */
    @Test
    fun zhengfangLinksAndWelcome_doNotLeakIntoCourseTable() {
        val links = (1..15).joinToString(" ") { index ->
            """<a href="/jwglxt/xskbcx/IdentityAlpha;jsessionid=syntheticSession?xh=9500880011&xm=%E5%90%88%E6%88%90&gnmkdm=N2151&anything=synthetic$index#privateFragment">高等数学</a>"""
        }
        val raw = """
            <form action="/jwglxt/xskbcx?xh=9500880011&xm=syntheticName">
                <input name="unrecognized" type="hidden" value="privateValue">
                <table id="kbgrid" data-user="privateData">
                    <tr><td><span class="welcome">欢迎您，合成访客丁</span></td></tr>
                    <tr><td>欢迎您：</td><td>合成访客戊</td></tr>
                    <tr><td onmouseover="syntheticHandler">$links<br>2-4节<br>3-12周</td></tr>
                </table>
            </form>
        """.trimIndent()

        val projection = DiagnosticHtmlSanitizer.sanitizeTimetable(raw).content
        assertAbsent(projection, "9500880011", "访客丁", "访客戊", "IdentityAlpha", "synthetic",
            "gnmkdm", "private", "href=", "jsessionid")
        assertEquals(15, Regex("高等数学").findAll(projection).count())
        assertTrue(projection.contains("3-12周") && projection.contains("2-4节"))
    }

    @Test
    fun noUsableTimetable_hasNoProjectionOrExport() {
        val raw = """<form><input value="syntheticSecret"><table id="schedule">
            <tr><th>周一</th><th>周二</th><th>周三</th></tr>
            <tr><td>姓名：合成访客</td><td>学号：</td><td>IdentifierAlpha</td></tr>
            </table></form>"""
        assertTrue(DiagnosticHtmlSanitizer.sanitizeTimetable(raw).content.isBlank())
        assertTrue(buildSanitizedDiagnosticExport(raw).isBlank())
    }

    @Test
    fun structuredInput_preservesCourseDataAndRedactsAliasedFields() {
        val raw = """{"courses":[{"course":"拓扑学","week":12,"full_name":"合成访客",
            "x\u0068":"SyntheticAlpha","student_no":9500880011,"token":"credential",
            "location":"教室C404","notes":"https://stub.test/session?unknown=hidden"}]}"""
        val result = DiagnosticHtmlSanitizer.sanitize(raw).content
        val course = JSONObject(result).getJSONArray("courses").getJSONObject(0)
        assertEquals("拓扑学", course.getString("course"))
        assertEquals(12, course.getInt("week"))
        assertEquals("教室C404", course.getString("location"))
        assertAbsent(result, "合成访客", "SyntheticAlpha", "9500880011", "credential", "stub.test")
        assertEquals("线性代数 第1-8周", DiagnosticHtmlSanitizer.sanitize("线性代数 第1-8周").content)
    }

    @Test
    fun pageFingerprint_keepsOnlyOriginRouteAndStructureSignals() {
        val url = "https://user:credential@edu.example.test/jwglxt/AlphaUser;x=token/xskbcx_cxXskbcxIndex.html?xh=beta#private"
        val path = diagnosticPathPattern(url)
        val markup = "<title>SyntheticNickname</title><form action='/foo?session=token'><table><tr><td>课表 SyntheticId</td></tr></table></form>"
        val report = buildDiagnosticPageFingerprint(markup, "https://edu.example.test", path)

        assertEquals("/jwglxt/*/xskbcx_cxxskbcxindex.html", report.pathPattern)
        assertEquals("/jsxsd/*/kbxx_jsxsd", diagnosticPathPattern("https://edu.example.test/jsxsd/%41bc/kbxx_jsxsd"))
        assertEquals("edu.example.test", report.host)
        assertEquals("rows=1,cells=1", report.tableShape)
        assertTrue(report.hasCourseKeyword)
        assertNull(report.titleHash)
        assertNull(report.bodyTextHash)
        assertNull(report.formActionHash)
        val withDifferentIdentity = buildDiagnosticPageFingerprint(
            markup.replace("Synthetic", "Other").replace("token", "OtherToken"),
            "https://edu.example.test",
            path
        )
        assertEquals(report, withDifferentIdentity)
        assertAbsent(report.toString(), "AlphaUser", "credential", "beta", "private", "SyntheticNickname", "SyntheticId", "token")
    }

    private fun assertAbsent(output: String, vararg forbidden: String) {
        assertEquals(0, forbidden.count { output.contains(it, ignoreCase = true) })
    }
}
