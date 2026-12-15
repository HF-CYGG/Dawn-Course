package com.dawncourse.feature.import_module

import java.net.URLDecoder
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.parser.Parser

/** 脱敏后的诊断正文与对应 UTF-8 字节的完整性元数据。 */
data class SanitizedHtmlResult(
    val sanitizerVersion: Int,
    val contentSha256: String,
    val content: String
)

/** 教务诊断正文的共享隐私边界。HTML 通过新建的表格输出，页面节点与属性不会被序列化。 */
object DiagnosticHtmlSanitizer {
    const val VERSION = 5
    const val MAX_INPUT_BYTES = 4 * 1024 * 1024

    /** 直接输入的 HTML、结构化 JSON 与纯文本各自保留原有格式。 */
    fun sanitize(raw: String): SanitizedHtmlResult {
        checkInputSize(raw)
        val content = when {
            raw.trimStart().firstOrNull() in setOf('{', '[') -> sanitizeJson(raw)
            htmlTag.containsMatchIn(raw) -> cleanTables(raw, timetableOnly = false)
            else -> cleanText(raw)
        }
        return result(content)
    }

    /** 上报和 SAF 仅接收可识别且仍有可用正文的课表。 */
    internal fun sanitizeTimetable(raw: String): SanitizedHtmlResult {
        checkInputSize(raw)
        return result(cleanTables(raw, timetableOnly = true))
    }

    private fun checkInputSize(raw: String) {
        require(raw.toByteArray(Charsets.UTF_8).size <= MAX_INPUT_BYTES) {
            "diagnostic input exceeds size limit"
        }
    }

    private fun result(content: String): SanitizedHtmlResult =
        SanitizedHtmlResult(VERSION, diagnosticSha256(content), content)

    private fun cleanTables(raw: String, timetableOnly: Boolean): String {
        val body = Jsoup.parse(raw).body()
        body.select("form:has(input[type=password])").remove()
        body.select(excludedDomSelector).remove()
        clearHiddenContent(body)

        val output = Jsoup.parseBodyFragment("")
        output.outputSettings().prettyPrint(false)
        val target = output.body()
        for (table in body.select("table")) {
            if (table.closestPrivateContainer() || table.parents().any { it.normalName() == "table" }) continue
            val rows = table.select("tr").filter { row: Element -> row.closest("table") === table }.take(100)
            if (timetableOnly && !isTimetable(table, rows)) continue
            val projected = target.appendElement("table")
            projectRows(rows, projected, table.attr(TRUNCATED_TABLE_LAYOUT_ATTRIBUTE) == "1")
            if (projected.text().isBlank() || (timetableOnly && !hasCourseBody(projected))) projected.remove()
            if (target.html().length >= MAX_PROJECTION_CHARS) break
        }
        return target.html()
    }

    /** 保留隐藏的单元格和行组占位，只清除其正文及后代。 */
    private fun clearHiddenContent(body: Element) {
        body.select("[hidden], [aria-hidden=true], [style], [class]").filter { element: Element ->
            element.hasAttr("hidden") || element.attr("aria-hidden").equals("true", ignoreCase = true) ||
                hiddenInlineStyle.containsMatchIn(element.attr("style").replace(cssComment, "")) ||
                element.classNames().any { it.lowercase() in hiddenClasses }
        }.forEach { element ->
            when (element.normalName()) {
                in cellTags -> element.clearHiddenCell()
                in rowLayoutTags -> {
                    val table = element.closest("table")
                    element.select("td,th").filter { cell: Element -> cell.closest("table") === table }
                        .forEach { it.clearHiddenCell() }
                }
                else -> if (element.parent() != null) element.remove()
            }
        }
    }

    private fun Element.clearHiddenCell() {
        if (identityLabel.matches(decodeText(wholeText()).trim())) attr(PRIVATE_HEADER_ATTRIBUTE, "1")
        empty()
    }

    /** 文本只来自可见单元格。保留跨行占列关系，以便身份列跨行时仍能准确遮蔽。 */
    private fun projectRows(rows: List<Element>, projected: Element, truncatedLayout: Boolean) {
        val occupiedUntil = IntArray(TABLE_CELL_LIMIT * 64 + TABLE_CELL_LIMIT)
        val privateColumns = mutableSetOf<Int>()
        val hasExplicitHeader = rows.any { it.parent()?.normalName() == "thead" }
        var hasIdentityClue = false
        var uncertainLayout = truncatedLayout
        var privateHeaderWidth = 0
        var sectionEnd = 0
        var inferredHeaderSpanEnd = 0
        var redactNextSingleCell = false
        val body = projected.parent() ?: return
        rows.forEachIndexed { rowIndex, row ->
            val section = row.parent()
            val inTableHead = section?.normalName() == "thead"
            if (rowIndex == sectionEnd) {
                // HTML 的 rowspan 只在所属行组内占列，换组后重新开始计算。
                sectionEnd = ((rowIndex + 1) until rows.size).firstOrNull { rows[it].parent() !== section } ?: rows.size
                occupiedUntil.fill(0)
                inferredHeaderSpanEnd = rowIndex
            }
            val cells = row.children().filter { cell: Element -> cell.normalName() in cellTags }
            if (cells.size > TABLE_CELL_LIMIT) uncertainLayout = true
            val sourceCells = cells.take(TABLE_CELL_LIMIT)
            val headings = sourceCells.map { decodeText(it.text()).trim() }
            val headerCellCount = sourceCells.count { it.normalName() == "th" && it.headerScope() !in rowHeadingScopes }
            val hasColumnNames = headings.any(::isKnownColumnHeading)
            val headingSignals = hasColumnNames || headings.any(identityLabel::matches) ||
                sourceCells.any { it.attr(PRIVATE_HEADER_ATTRIBUTE) == "1" || it.hasPrivateMarker() }
            val allKnownHeadings = headings.all { it.isBlank() || isKnownColumnHeading(it) || identityLabel.matches(it) }
            // thead 可能只有跨列总标题，tbody 的列名需要单独判断。
            val inferredHeader = !inTableHead && (
                (headingSignals && headerCellCount == sourceCells.size) ||
                    (headings.any(::isTimetableHeading) && headerCellCount > 0) ||
                    (hasColumnNames && allKnownHeadings)
            )
            if (!inferredHeader && rowIndex < inferredHeaderSpanEnd && privateColumns.isNotEmpty() &&
                headings.any(String::isNotBlank)
            ) {
                // 旧扁平投影无法判定跨过表头的跨度原来在哪个行组结束，避免按不确定的列对齐导出。
                projected.empty()
                return
            }
            val targetRow = projected.appendElement("tr")
            var column = 0
            var redactNextCell = redactNextSingleCell
            var rowHasLabelOrText = false
            var rowHasPrivateHeading = false
            val privateRow = row.hasPrivateMarker()
            hasIdentityClue = hasIdentityClue || privateRow
            sourceCells.forEach { cell ->
                while (column < occupiedUntil.size && occupiedUntil[column] > rowIndex) column++
                val cellColspan = span(cell, "colspan")
                val cellRowspan = span(cell, "rowspan", sectionEnd - rowIndex)
                if (cellColspan == null || cellRowspan == null) uncertainLayout = true
                val colspan = cellColspan ?: 1
                val declaredRowspan = cellRowspan ?: 1
                // 输出行平铺后，只有跨到下一行组的跨度需要截断。
                val rowspan = if (sectionEnd < rows.size) declaredRowspan.coerceAtMost(sectionEnd - rowIndex) else declaredRowspan
                if (inferredHeader && !hasExplicitHeader) {
                    inferredHeaderSpanEnd = maxOf(inferredHeaderSpanEnd, rowIndex + rowspan)
                }
                val columns = column until (column + colspan).coerceAtMost(occupiedUntil.size)
                if (columns.count() != colspan || columns.any { occupiedUntil[it] > rowIndex }) uncertainLayout = true
                columns.forEach { occupiedUntil[it] = maxOf(occupiedUntil[it], rowIndex + rowspan) }
                column += colspan
                // 删除嵌套表和可识别的个人信息块，避免外层单元格把它们重新收集为正文。
                val removed = cell.select("table, [id], [class], [name]").filter { child: Element ->
                    child !== cell && (child.normalName() == "table" || child.hasPrivateMarker())
                }
                removed.forEach(Node::remove)
                val text = decodeText(cell.wholeText()).trim()
                val hiddenLabel = cell.attr(PRIVATE_HEADER_ATTRIBUTE) == "1"
                val label = identityLabel.matches(text) || hiddenLabel
                val scope = cell.headerScope()
                val explicitColumn = scope in columnHeadingScopes
                val columnHeading = explicitColumn || (scope !in rowHeadingScopes && (inTableHead || inferredHeader))
                val privateCell = cell.hasPrivateMarker()
                hasIdentityClue = hasIdentityClue || label || privateCell || identityAssignment.containsMatchIn(text)
                if (label && !columnHeading && scope !in rowHeadingScopes && (hasColumnNames || hiddenLabel) &&
                    columns.none(privateColumns::contains)
                ) {
                    // 有身份线索的匿名占位可能来自已隐藏的列名，无法确认横向键值关系。
                    uncertainLayout = true
                }
                val privateHeading = columnHeading && (label || privateCell ||
                    removed.any { it.normalName() != "table" })
                if (privateHeading) {
                    privateColumns.addAll(columns)
                    rowHasPrivateHeading = true
                    hasIdentityClue = true
                }
                val safeText = when {
                    label || privateCell || privateRow || columns.any(privateColumns::contains) -> ""
                    redactNextCell && !isKnownColumnHeading(text) -> ""
                    else -> redactText(text).take(600)
                }
                // 扁平旧表的标题是推断的。相邻的未知文本仍可能是横向键值，继续遮蔽。
                if (label || text.isNotBlank()) {
                    rowHasLabelOrText = true
                    redactNextCell = (label && !columnHeading) || (inferredHeader && !explicitColumn && privateHeading)
                }
                targetRow.appendElement(cell.normalName()).apply {
                    if (rowspan > 1) attr("rowspan", rowspan.toString())
                    if (colspan > 1) attr("colspan", colspan.toString())
                    text(safeText)
                }
            }
            if (rowHasLabelOrText) redactNextSingleCell = redactNextCell && sourceCells.size == 1
            if (rowHasPrivateHeading || (privateHeaderWidth > 0 && !inTableHead && !inferredHeader)) {
                val width = occupiedUntil.indexOfLast { it > rowIndex } + 1
                if (rowHasPrivateHeading) {
                    privateHeaderWidth = maxOf(privateHeaderWidth, width)
                } else if (targetRow.text().isNotBlank()) {
                    // 行尾缺格只在身份列是连续前缀时不会改变身份值的落位。
                    val privatePrefix = privateColumns.maxOrNull()?.plus(1) == privateColumns.size
                    uncertainLayout = uncertainLayout || width > privateHeaderWidth ||
                        (width < privateHeaderWidth && !privatePrefix) ||
                        (0 until width).any { occupiedUntil[it] <= rowIndex }
                }
            }
            if (uncertainLayout && hasIdentityClue) {
                projected.empty()
                return
            }
            if (body.html().length > MAX_PROJECTION_CHARS) {
                targetRow.remove()
                return
            }
        }
    }

    /** 只使用固定的课表特征作本地判断，页面给出的 ID 和类名不会进入输出。 */
    private fun isTimetable(table: Element, rows: List<Element>): Boolean {
        val labels = rows.asSequence().map(Element::text).filter(String::isNotBlank).take(4).joinToString(" ")
        return timetableMarker.containsMatchIn(table.id() + " " + table.className()) ||
            weekday.findAll(labels).map { it.value.lowercase() }.toSet().size >= 3 ||
            timetableHeading.findAll(labels).map { it.value }.toSet().size >= 3
    }

    /** 标题、节次、空白与脱敏占位单独出现时，无法构成可解析的课表。 */
    private fun hasCourseBody(table: Element): Boolean =
        table.select("td,th").any { cell ->
            val value = cell.text().trim()
            value.isNotEmpty() && !isKnownColumnHeading(value) &&
                !scheduleAxis.matches(value) && value.replace("[已脱敏]", "").any(Char::isLetter)
        }

    private fun isTimetableHeading(text: String): Boolean = timetableHeading.matches(text) || weekday.matches(text)

    private fun isKnownColumnHeading(text: String): Boolean =
        isTimetableHeading(text) || remarkHeading.matches(text)

    private fun Element.headerScope(): String =
        if (normalName() == "th") attr("scope").trim().lowercase() else ""

    /** HTML 的 rowspan=0 延伸至当前行组末尾，出站前换算为普通跨度。 */
    private fun span(cell: Element, key: String, rowsRemaining: Int? = null): Int? {
        val raw = cell.attr(key).trim()
        if (raw.isEmpty()) return 1
        val value = raw.toIntOrNull() ?: return null
        val span = if (value == 0) rowsRemaining ?: 1 else value
        return span.takeIf { it in 1..64 }
    }

    private fun Element.hasPrivateMarker(): Boolean =
        privateDomMarker.containsMatchIn(id() + " " + className() + " " + attr("name"))

    private fun Element.closestPrivateContainer(): Boolean =
        hasPrivateMarker() || parents().any { it.hasPrivateMarker() }

    /** 单独解码正文，解码出的标签形状只删除，避免把实体形式的活动内容重新上传。 */
    private fun decodeText(raw: String): String {
        var text = raw
        repeat(3) {
            val decoded = encodedBytes.replace(Parser.unescapeEntities(text, false)) { match ->
                URLDecoder.decode(match.value, Charsets.UTF_8.name())
            }.replace(invisibleCharacters, "").replace(unicodeSpaces, " ")
            if (decoded == text) return text
            text = decoded
        }
        return text
    }

    private fun cleanText(raw: String): String = redactText(decodeText(raw))

    private fun redactText(text: String): String {
        var redactNextLine = false
        return text.lineSequence().joinToString("\n") { line ->
            val label = identityLabel.matches(line.trim())
            val redactLine = redactNextLine || label || htmlTag.containsMatchIn(line)
            if (line.isNotBlank()) redactNextLine = label
            if (redactLine) {
                "[已脱敏]"
            } else {
                line.replace(welcomeLine, "[已脱敏]")
                    .replace(identityAssignment, "[已脱敏]")
                    .replace(textUrl, "[已脱敏]")
                    .replace(email, "[已脱敏]")
                    .replace(longNumber, "[已脱敏]")
            }
        }
    }

    /** JSON 按字段递归处理，包括别名键、数组内对象和 JSON 转义，保留非敏感数值与布尔类型。 */
    private fun sanitizeJson(raw: String): String {
        val parsed = runCatching {
            val reader = JSONTokener(raw)
            reader.nextValue().takeIf { reader.nextClean() == '\u0000' }
        }.getOrNull()
        return when (parsed) {
            is JSONObject, is JSONArray -> cleanJsonValue(parsed, depth = 0).toString()
            else -> cleanText(raw)
        }
    }

    private fun cleanJsonValue(value: Any?, depth: Int): Any {
        if (depth >= 64) return "[已脱敏]"
        return when (value) {
            is JSONObject -> JSONObject().apply {
                value.keys().forEach { key ->
                    val decodedKey = decodeText(key)
                    if (jsonIdentityKey.matches(decodedKey)) {
                        put(key, "[已脱敏]")
                    } else if (decodedKey == redactText(decodedKey)) {
                        put(key, cleanJsonValue(value.opt(key), depth + 1))
                    }
                }
            }
            is JSONArray -> JSONArray().apply {
                for (index in 0 until value.length()) put(cleanJsonValue(value.opt(index), depth + 1))
            }
            is String -> cleanText(value)
            is Number -> if (longNumber.containsMatchIn(value.toString())) "[已脱敏]" else value
            else -> value ?: JSONObject.NULL
        }
    }

    private const val MAX_PROJECTION_CHARS = 32_000
    private val cellTags = setOf("td", "th")
    private val rowLayoutTags = setOf("tr", "thead", "tbody", "tfoot")
    private val columnHeadingScopes = setOf("col", "colgroup")
    private val rowHeadingScopes = setOf("row", "rowgroup")
    private val hiddenClasses = setOf("hidden", "d-none", "sr-only", "visually-hidden")
    private const val excludedDomSelector =
        "script,style,link,meta,base,iframe,frame,object,embed,svg,math,template,noscript,input," +
            "button,select,textarea,datalist,option,img,canvas,video,audio"
    private val cssComment = Regex("(?s)/\\*.*?\\*/")
    private val hiddenInlineStyle = Regex(
        """(?:^|;)\s*(?:display\s*:\s*none|visibility\s*:\s*(?:hidden|collapse)|content-visibility\s*:\s*hidden|opacity\s*:\s*0(?:\.0+)?|font-size\s*:\s*0(?:px|em|rem|%)?|color\s*:\s*transparent)(?:\s*!\s*important)?\s*(?:;|$)""",
        RegexOption.IGNORE_CASE
    )
    private val timetableMarker = Regex("kbgrid|kbtable|timetable|schedule", RegexOption.IGNORE_CASE)
    private val weekday = Regex("""(?:星期|周)[一二三四五六日天]|\b(?:mon|tue|wed|thu|fri|sat|sun)(?:day)?\b""", RegexOption.IGNORE_CASE)
    private val timetableHeading = Regex(
        "课程(?:表|名称?|信息)?|课名|上课(?:时间|地点)?|节次|教室|周次|授课(?:教师)?|任课教师|星期|时间|地点|教师(?:姓名)?"
    )
    private val remarkHeading = Regex("备注|课程备注|说明|notes?|remarks?", RegexOption.IGNORE_CASE)
    private val scheduleAxis = Regex("""(?:第\s*)?[\d\s:：.、~～,—-]+(?:节|周)?|[-—/]+""")
    private val htmlTag = Regex("(?is)<!--|<!doctype\\b|<\\s*/?\\s*[a-z][a-z0-9:_-]*(?:\\s|/?>)")
    private val encodedBytes = Regex("(?:%[a-fA-F0-9]{2})+")
    private val unicodeSpaces = Regex("""\p{Zs}""")
    private val invisibleCharacters = Regex("[\\u00ad\\u200b-\\u200f\\u202a-\\u202e\\u2060-\\u206f\\ufeff]")
    private const val chineseIdentity =
        """(?:学生\s*姓\s*名|姓\s*名(?:\s*拼\s*音)?|学\s*(?:生\s*编\s*号|籍\s*号|号)|用\s*户\s*(?:名|号)|账\s*号|身\s*份\s*证(?:号|号码)?|手\s*机(?:号|号码)?|邮\s*箱|密\s*码|验\s*证\s*码)"""
    private const val aliasSeparator = """[\s_.-]*"""
    private val fieldAlias =
        """(?:xh|xgh|xm|yhm|sfzh|mm|hidmm|student(?:${aliasSeparator}(?:id|no|number|name|code))?|user(?:${aliasSeparator}(?:id|name|code))|account(?:${aliasSeparator}(?:id|name))?|real${aliasSeparator}name|full${aliasSeparator}name|login${aliasSeparator}name|mobile|phone|tel|email|id${aliasSeparator}card|identity|password|passwd|pwd|(?:access${aliasSeparator}|id${aliasSeparator}|auth${aliasSeparator})?token|(?:csrf|xsrf)(?:${aliasSeparator}token)?|ticket|lt|session(?:${aliasSeparator}id)?|execution|saml(?:request|response)|relaystate|viewstate|eventvalidation)"""
    internal val identityLabel =
        Regex("""(?:$chineseIdentity|$fieldAlias|欢迎(?:您|你)?|您好|你好|welcome)\s*[:：=＝]?""", RegexOption.IGNORE_CASE)
    private val jsonIdentityKey =
        Regex("""(?:(?:student|user|profile)[.\[\]_-]+)?(?:$chineseIdentity|$fieldAlias)""", RegexOption.IGNORE_CASE)
    private val identityAssignment = Regex(
        """(?:$chineseIdentity\s*[:：=＝]?\s*\S|(?<![\p{L}\p{N}_])$fieldAlias\s*["']?\s*[:：=＝]).*""",
        RegexOption.IGNORE_CASE
    )
    private val welcomeLine = Regex("""^\s*(?:欢迎(?:您|你)?|您好|你好|welcome\b).*""", RegexOption.IGNORE_CASE)
    private val textUrl = Regex("""(?i)(?:(?:[a-z][a-z0-9+.-]*://|www\.|(?:data|javascript|mailto|blob):)[^\s<>]+|(?:^|\s|[("'=])(?:/|\.\.?/)[^\s<>]+|\S+[?;&][^\s<>]*=[^\s<>]+)""")
    private val email = Regex("""[\w.%+-]+@[\w.-]+\.[\p{L}]{2,}""")
    private val longNumber = Regex("""(?<![\p{Nd}A-Za-z])\p{Nd}{8,}[Xx]?(?![\p{Nd}A-Za-z])""")
}

/** 浏览器投影和原始 HTML 清洗共同识别教务系统的个人资料容器。 */
internal val privateDomMarker = Regex(
    """(?:^|[\s_:-])(?:xh|xgh|xm|yhm|sfzh|profile|avatar|userinfo|user[-_]?info|user[-_]?name|student[-_]?(?:id|no|name)|welcome)(?:$|[\s_:-])""",
    RegexOption.IGNORE_CASE
)

/** 对实际序列化的 UTF-8 文本计算小写十六进制 SHA-256。 */
internal fun diagnosticSha256(content: String): String =
    MessageDigest.getInstance("SHA-256").digest(content.toByteArray(Charsets.UTF_8))
        .joinToString("") { byte -> "%02x".format(byte) }

/** 用户手动导出与云端同意预览共用相同的课表投影。 */
fun buildSanitizedDiagnosticExport(raw: String): String = DiagnosticHtmlSanitizer.sanitizeTimetable(raw).content
