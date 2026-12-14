package com.dawncourse.feature.import_module.model

import com.dawncourse.feature.import_module.catalog.SchoolCatalogImportException
import com.dawncourse.feature.import_module.catalog.readCatalogScriptCourses
import com.dawncourse.feature.import_module.catalog.validatedPreview
import com.dawncourse.feature.import_module.engine.ScriptEngine
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.util.Locale
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.safety.Cleaner
import org.jsoup.safety.Safelist

/** 仅允许选择应用内置解析器，文件无法指定脚本位置。 */
enum class TimetableHtmlProvider(val label: String, internal val parser: String) {
    ZHENGFANG("正方", "zhengfang.js"),
    QIANGZHI("强智", "qiangzhi.js"),
    KINGOSOFT("青果", "kingosoft.js"),
}

/** 本地 HTML 的来源学期与静态课表。 */
internal data class LocalTimetableHtml(
    val html: String,
    val term: String,
    val detectedProvider: TimetableHtmlProvider?,
)

/** 文件预览沿用目录宿主校验和完整课段身份，并保留规范化结果的体积上限。 */
internal fun readLocalTimetablePreviewCourses(execution: ScriptEngine.ScriptExecutionResult): List<ParsedCourse> =
    try {
        readCatalogScriptCourses(execution).also { validatedPreview(it) }
    } catch (_: SchoolCatalogImportException) {
        throw LocalImportException("未能完整识别课表，请核对教务类型、周次和节次，或改用 XLSX、CSV")
    }

private const val MAX_STATIC_HTML_BYTES = 3 * 1024 * 1024
private val documentStart = Regex("(?is)^\\s*(?:<!--.*?-->\\s*)*<(?:!doctype\\s+html\\b|html\\b|head\\b|body\\b|table\\b)")
private val declaredCharset = Regex("""(?is)<meta\b[^>]{0,500}\bcharset\s*=\s*["']?([\w-]{1,24})""")
private val academicTerm = Regex("""(?<!\d)(20\d{2})\s*[-–—－/]\s*(20\d{2})(?:\s*学年)?\s*(?:[-–—－/]\s*([12])(?!\d)|(?:第\s*)?([一二12])\s*学期)""")
private val academicYearLabel = Regex("""(20\d{2})(?:\s*[-–—－/]\s*(20\d{2}))?(?:\s*学年)?""")
private val termNumberLabel = Regex("""(?:第\s*)?([12一二])(?:\s*学期)?""")
private val kingosoftWeekdayLabel = Regex("(?:星期[一二三四五六日天]|周[一二三四五六日])")
private val gridTimeHeading = Regex("""(?:上课)?(?:时间|时段|节次|节数|星期)(?:\s*[/／]\s*(?:星期|节次))?""")
private val cellScheduleText = Regex("""\d+\s*(?:周|[\[(（]|节)""")
private val staticTableTags = Safelist.none()
    .addTags("table", "caption", "thead", "tbody", "tfoot", "tr", "th", "td", "div", "span", "p",
        "br", "font", "u", "b", "strong", "em", "i", "small", "hr")
    .addAttributes(":all", "class", "id", "title", "rowspan", "colspan")

/** 仅判断可见的明确学期标识，保留跨年和第一、第二学期的区分。 */
internal fun findTimetableTerms(text: String): Set<String> = academicTerm.findAll(text).mapNotNull { match ->
    val (first, second, numbered, named) = match.destructured
    if (second.toInt() != first.toInt() + 1) return@mapNotNull null
    val part = if (numbered == "1" || named in setOf("一", "1")) 1 else 2
    "$first-$second-$part"
}.toSet()

/** 已有学期须能与文件或网页的一个明确学期对应。 */
internal fun sourceTermMatchesDestination(sourceTerm: String, destinationName: String): Boolean =
    findTimetableTerms(destinationName).singleOrNull() == sourceTerm

/** 识别 HTML 格式的 .xls，旧式二进制表格继续由原文件导入流程提示转换。 */
internal fun readLocalTimetableHtml(
    name: String,
    bytes: ByteArray,
    expectedProvider: TimetableHtmlProvider? = null,
): LocalTimetableHtml? {
    val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    if (extension !in setOf("", "html", "htm", "xls")) return null
    val prefix = bytes.copyOf(minOf(bytes.size, 8192))
    val bom = when {
        prefix.size >= 2 && prefix[0] == 0xFF.toByte() && prefix[1] == 0xFE.toByte() -> Charsets.UTF_16LE
        prefix.size >= 2 && prefix[0] == 0xFE.toByte() && prefix[1] == 0xFF.toByte() -> Charsets.UTF_16BE
        else -> null
    }
    val header = prefix.toString(bom ?: Charsets.ISO_8859_1).removePrefix("\uFEFF")
        .removePrefix("\u00EF\u00BB\u00BF")
    if (!documentStart.containsMatchIn(header)) {
        if (extension == "html" || extension == "htm") {
            throw LocalImportException("请选择浏览器保存的个人课表 HTML 文件")
        }
        return null
    }
    if (bytes.size > MAX_STATIC_HTML_BYTES) {
        throw LocalImportException("网页课表文件过大，请仅保存课表页面或改用 XLSX、CSV")
    }
    val encoding = declaredCharset.find(header)?.groupValues?.get(1)?.lowercase(Locale.ROOT)
    val charset = bom ?: when (encoding) {
        null, "utf-8", "utf8" -> Charsets.UTF_8
        "gbk", "gb2312", "gb18030", "cp936", "gb_2312-80" -> Charset.forName("GB18030")
        else -> throw LocalImportException("此网页编码暂不支持，请将课表另存为 UTF-8 HTML")
    }
    val decoded = try {
        charset.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
    } catch (_: CharacterCodingException) {
        throw LocalImportException("无法读取网页编码，请将课表另存为 UTF-8 HTML")
    }
    return prepareTimetableHtml(decoded).also { draft ->
        if (expectedProvider != null && draft.detectedProvider != null && expectedProvider != draft.detectedProvider) {
            throw LocalImportException("文件教务类型与所选入口不符，请重新选择课表")
        }
    }
}

/** 仅保留静态表格结构和可见文字。Jsoup 解析字符串，不启用浏览器或网络。 */
internal fun prepareTimetableHtml(raw: String): LocalTimetableHtml {
    if (raw.length > MAX_STATIC_HTML_BYTES || raw.count { it == '<' } > 50_000) {
        throw LocalImportException("网页课表过大，请缩小后重试")
    }
    val document = Jsoup.parse(raw)
    document.select("script,style,template,noscript,iframe,object,embed,svg,math,[hidden],[aria-hidden=true]").remove()
    document.select("[style]").filter { element ->
        val style = element.attr("style").replace(Regex("\\s+"), "").lowercase(Locale.ROOT)
        "display:none" in style || "visibility:hidden" in style
    }.forEach { it.remove() }
    document.select("input,button,textarea").remove()
    val term = localTimetableTerm(document) ?: throw LocalImportException(
        "无法确认网页课表的学期，请回到教务系统选择单一学期后重新保存，或改用 XLSX、CSV"
    )
    val clean = Cleaner(staticTableTags).clean(document)
    clean.outputSettings().prettyPrint(false)
    val tables = clean.select("table").filter { table ->
        // Jsoup 的后代查询也会匹配当前表，排除的只是实际嵌套的子表。
        table.select("td,th").any { it.closest("table") === table } &&
            table.select("table").none { it !== table }
    }
    if (tables.isEmpty()) throw LocalImportException("未找到静态课表，请保存显示个人课表的页面，或改用 XLSX、CSV")
    val markers = (document.title() + " " + document.select("caption,h1,h2,h3").text()).lowercase(Locale.ROOT)
    // 星期表头和课程单元格编号是多家系统共用的结构，提供方仅由明确标识判定。
    val providers = buildList {
        if ("青果" in markers || "kingosoft" in markers) add(TimetableHtmlProvider.KINGOSOFT)
        if ("强智" in markers || "qiangzhi" in markers || "jsxsd" in markers) add(TimetableHtmlProvider.QIANGZHI)
        if ("正方" in markers || "zhengfang" in markers) add(TimetableHtmlProvider.ZHENGFANG)
    }
    if (providers.size > 1) throw LocalImportException("文件含多个教务系统标识，请重新保存个人课表")
    val html = tables.joinToString("") { it.outerHtml() }
    if (html.toByteArray(Charsets.UTF_8).size > MAX_STATIC_HTML_BYTES) {
        throw LocalImportException("网页课表过大，请缩小后重试")
    }
    return LocalTimetableHtml(html, term, providers.singleOrNull())
}

/** 读取选中标签、唯一可用的默认选项和旧正方 Chosen 控件的显示文字。 */
private fun localTimetableTerm(document: Document): String? {
    fun selectedLabels(field: String): List<String> =
        document.select("select#$field, select[name=$field]").flatMap { select ->
            val selected = select.select("option[selected]")
            if (selected.isNotEmpty()) {
                selected.eachText()
            } else if (!select.hasAttr("multiple")) {
                val options = select.select("option").filterNot { option ->
                    option.hasAttr("disabled") || option.parent()?.`is`("optgroup[disabled]") == true
                }
                listOfNotNull(options.singleOrNull()?.text())
            } else {
                emptyList()
            }
        } +
            document.select("#${field}_chosen .chosen-single span").eachText()

    val years = selectedLabels("xnm").mapNotNull { label ->
        val (first, second) = academicYearLabel.matchEntire(label)?.destructured ?: return@mapNotNull null
        first.toInt().takeIf { second.isEmpty() || second.toInt() == it + 1 }
    }.toSet()
    val parts = selectedLabels("xqm").mapNotNull { label ->
        termNumberLabel.matchEntire(label)?.groupValues?.get(1)?.let { if (it in setOf("1", "一")) 1 else 2 }
    }.toSet()
    if (years.size > 1 || parts.size > 1) return null
    val year = years.singleOrNull()
    val part = parts.singleOrNull()
    val split = if (year != null && part != null) findTimetableTerms("$year-${year + 1}-$part") else emptySet()
    // 分别校验选中标签，避免相邻控件的数字粘连，让完整学期逃过冲突检查。
    val selects = document.select("select")
    val combinedTerms = selects.select("option[selected]").eachText().flatMap(::findTimetableTerms)
    selects.remove()
    return (split + combinedTerms + findTimetableTerms(document.title()) + findTimetableTerms(document.body().text()))
        .singleOrNull()?.takeIf { term ->
            (year == null || term.startsWith("$year-")) && (part == null || term.endsWith("-$part"))
        }
}

/** 青果解析器以列位置区分星期。补全跨行占位，但不复制跨行的课程或猜测跨星期归属。 */
internal fun staticTimetableForParser(draft: LocalTimetableHtml, provider: TimetableHtmlProvider): String {
    if (provider != TimetableHtmlProvider.KINGOSOFT) return draft.html
    val doc = Jsoup.parseBodyFragment(draft.html)
    doc.outputSettings().prettyPrint(false)
    val tables = doc.select("table")
    val grids = tables.filter { table ->
        table.select("tr").any(::isKingosoftWeekdayHeader)
    }
    if (grids.size > 1) throw LocalImportException("文件有多个周课表，请仅保存目标学期与校区的个人课表")
    val grid = grids.singleOrNull() ?: return draft.html
    val remaining = IntArray(MAX_IMPORT_COLUMNS)
    val rows = grid.select("tr")
    if (rows.size > MAX_IMPORT_ROWS) throw LocalImportException("网页课表行数过多，请仅保存个人课表")
    // 标题跨列可以保留在原行。它不会占用后续教学行的列。
    val firstWeekdayRow = rows.indexOfFirst(::isKingosoftWeekdayHeader)
    val width = rows[firstWeekdayRow].children().sumOf { cell -> span(cell, "colspan") }
    if (width !in 1..MAX_IMPORT_COLUMNS) throw LocalImportException("课表列过多，请改用 XLSX、CSV")
    rows.drop(firstWeekdayRow).forEach { row ->
        val cells = row.children().filter { it.tagName() == "td" || it.tagName() == "th" }
        val layout = arrayOfNulls<Element>(width)
        val occupied = BooleanArray(width) { remaining[it] > 0 }
        for (column in 0 until width) if (remaining[column] > 0) remaining[column]--
        var column = 0
        cells.forEach { cell ->
            val columns = span(cell, "colspan")
            val rowCount = span(cell, "rowspan")
            while (column < width && occupied[column]) column++
            if (column + columns > width || (column until column + columns).any { occupied[it] } ||
                columns > 1 && cellScheduleText.containsMatchIn(cell.text())) {
                throw LocalImportException("课表合并列无法确定课程星期，请改用 XLSX、CSV")
            }
            layout[column] = cell.clone().removeAttr("rowspan").removeAttr("colspan")
            for (index in column until column + columns) remaining[index] = rowCount - 1
            column += columns
        }
        row.empty()
        layout.forEach { row.appendChild(it ?: Element("td")) }
    }
    return grid.outerHtml()
}

/** 青果支持任意数量的星期列。单列须有表头语境，避免把明细行的“星期三”当成表头。 */
private fun isKingosoftWeekdayHeader(row: Element): Boolean {
    val labels = row.children().eachText()
    val weekdays = labels.count(kingosoftWeekdayLabel::matches)
    return weekdays >= 2 || weekdays == 1 && (
        row.children().any { it.tagName() == "th" && kingosoftWeekdayLabel.matches(it.text()) } ||
            labels.all { it.isBlank() || kingosoftWeekdayLabel.matches(it) || gridTimeHeading.matches(it) }
        )
}

private fun span(cell: Element, attribute: String): Int {
    if (!cell.hasAttr(attribute)) return 1
    return cell.attr(attribute).toIntOrNull()?.takeIf { it in 1..MAX_IMPORT_COLUMNS }
        ?: throw LocalImportException("课表含无法识别的合并单元格，请改用 XLSX、CSV")
}
