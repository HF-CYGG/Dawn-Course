package com.dawncourse.feature.import_module

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Tag

private val weekday = Regex("(?:星期|周)[一二三四五六日天]|\\b(?:mon|tue|wed|thu|fri|sat|sun)(?:day)?\\b", RegexOption.IGNORE_CASE)
private val timetableFields = Regex("课[程表名]|上课|节次|教室|周次|授课|星期")
private val identityFields = Regex("学籍号|学号|账号|用户名|用户号|姓名|身份证|验证码|密码|student\\s*id", RegexOption.IGNORE_CASE)
private val cssComment = Regex("(?s)/\\*.*?\\*/")
private val hiddenInlineStyle = Regex(
    """(?:^|;)\s*(?:display\s*:\s*none|visibility\s*:\s*(?:hidden|collapse)|content-visibility\s*:\s*hidden|opacity\s*:\s*0(?:\.0+)?)(?:\s*!\s*important)?\s*(?:;|$)""",
    RegexOption.IGNORE_CASE,
)
private const val CLOUD_PREVIEW_CHARS = 32_000

/** 只投影可识别课表的单元格与跨度。预览、诊断副本和解析请求共用同一串文本。 */
internal fun projectCloudTimetable(sanitizedHtml: String): String {
    val document = Jsoup.parse(sanitizedHtml)
    document.select("script,style,form,input,textarea,select,button,iframe,noscript,template,[hidden],[aria-hidden=true]").remove()
    document.select("[style]").asSequence().filter {
        hiddenInlineStyle.containsMatchIn(it.attr("style").replace(cssComment, ""))
    }.toList().forEach { it.remove() }
    val output = Jsoup.parseBodyFragment("").body()
    output.ownerDocument()?.outputSettings()?.prettyPrint(false)
    for (table in document.select("table")) {
        if (table.parents().any { it.normalName() == "table" }) continue
        val rows = table.select("tr").asSequence().filter { row -> row.closest("table") === table }.toList()
        val tableKey = (table.id() + " " + table.className()).lowercase()
        val labels = rows.take(4).joinToString(" ") { it.text() }
        val timetable = weekday.findAll(labels).map { it.value }.toSet().size >= 3 ||
            listOf("kbgrid", "kbtable", "timetable", "schedule").any(tableKey::contains) ||
            (timetableFields.findAll(labels).map { it.value }.toSet().size >= 3)
        if (!timetable) continue
        val projected = output.appendElement("table")
        rows.take(100).forEach { row ->
            val cells = row.children().asSequence().filter { it.normalName() == "td" || it.normalName() == "th" }.toList()
            if (cells.isEmpty() || cells.any { identityFields.containsMatchIn(it.text()) }) return@forEach
            val targetRow = projected.appendElement("tr")
            cells.take(16).forEach { cell ->
                val target = targetRow.appendElement(cell.normalName())
                listOf("rowspan", "colspan").forEach { attr ->
                    cell.attr(attr).toIntOrNull()?.takeIf { it in 2..64 }?.let { target.attr(attr, it.toString()) }
                }
                // text() 去掉链接地址和页面属性；wholeText 保留课程卡片里的换行。
                cell.select("table").remove()
                cell.select("br").forEach { it.after(Element(Tag.valueOf("span"), "").text("\n")) }
                target.text(cell.wholeText().trim().take(600))
            }
            if (output.html().length > CLOUD_PREVIEW_CHARS) {
                targetRow.remove()
                if (projected.text().isBlank()) projected.remove()
                return output.html().takeIf { output.text().isNotBlank() }.orEmpty()
            }
        }
        if (projected.text().isBlank()) projected.remove()
    }
    return output.html()
}

/** 从正在渲染的页面采集课表投影，以浏览器计算样式判定隐藏内容。 */
internal val cloudVisibleTimetableScript = """
(function () {
    try {
        var output = document.createElement('div');
        var chars = 0, tableCount = 0, visited = 0;
        var excluded = /^(SCRIPT|STYLE|FORM|INPUT|TEXTAREA|SELECT|BUTTON|NOSCRIPT|TEMPLATE)$/;
        function visible(element) {
            if (element.hidden || element.getAttribute('aria-hidden') === 'true' || excluded.test(element.tagName)) return false;
            var style = element.ownerDocument.defaultView.getComputedStyle(element);
            return style.display !== 'none' && style.visibility !== 'hidden' && style.visibility !== 'collapse' &&
                style.contentVisibility !== 'hidden' && Number(style.opacity) > 0 &&
                !/^rect\(0px,\s*0px,\s*0px,\s*0px\)$/.test(style.clip) && style.clipPath !== 'inset(50%)';
        }
        function visiblePath(element) {
            for (var node = element; node; node = node.parentElement) {
                if (!visible(node)) return false;
            }
            return true;
        }
        function visibleText(node, remaining, depth) {
            if (remaining <= 0 || depth > 36 || ++visited > 20000) return '';
            if (node.nodeType === 3) return node.nodeValue.slice(0, remaining);
            if (node.nodeType !== 1 || /^(TABLE|IFRAME|FRAME)$/.test(node.tagName) || !visible(node)) return '';
            var style = node.ownerDocument.defaultView.getComputedStyle(node);
            if (style.fontSize === '0px' || /^(transparent|rgba\([^,]*,[^,]*,[^,]*,\s*0\))$/.test(style.color)) return '';
            if (node.tagName === 'BR') return '\n';
            var value = '';
            for (var child = node.firstChild; child && value.length < remaining; child = child.nextSibling) {
                value += visibleText(child, remaining - value.length, depth + 1);
            }
            return /^(DIV|P|LI)$/.test(node.tagName) && value && value.length < remaining ? value + '\n' : value;
        }
        function collect(doc, depth) {
            if (depth > 2 || !doc || !doc.defaultView) return;
            var tables = doc.querySelectorAll('table');
            for (var i = 0; i < tables.length && tableCount < 24 && chars < 31500; i++) {
                var table = tables[i];
                if (!visiblePath(table) || (table.parentElement && table.parentElement.closest('table'))) continue;
                tableCount++;
                var projected = document.createElement('table');
                if (/kbgrid|kbtable|timetable|schedule/i.test(table.id + ' ' + table.className)) {
                    projected.id = 'dawn-timetable';
                }
                for (var j = 0; j < table.rows.length && j < 100 && chars < 31500; j++) {
                    var row = table.rows[j];
                    if (!visiblePath(row)) continue;
                    var targetRow = document.createElement('tr');
                    for (var k = 0; k < row.cells.length && k < 16; k++) {
                        var cell = row.cells[k];
                        if (!visible(cell)) continue;
                        var target = document.createElement(cell.tagName === 'TH' ? 'th' : 'td');
                        if (cell.rowSpan > 1 && cell.rowSpan <= 64) target.rowSpan = cell.rowSpan;
                        if (cell.colSpan > 1 && cell.colSpan <= 64) target.colSpan = cell.colSpan;
                        target.textContent = visibleText(cell, 600, 0).trim();
                        targetRow.appendChild(target);
                    }
                    if (targetRow.children.length === 0) continue;
                    var length = targetRow.outerHTML.length;
                    if (chars + length > 31500) break;
                    chars += length;
                    projected.appendChild(targetRow);
                }
                if (projected.textContent.trim()) output.appendChild(projected);
            }
            var frames = doc.querySelectorAll('iframe,frame');
            for (var f = 0; f < frames.length && f < 8 && chars < 31500; f++) {
                try { if (visiblePath(frames[f])) collect(frames[f].contentDocument, depth + 1); } catch (ignored) {}
            }
        }
        collect(document, 0);
        return output.innerHTML;
    } catch (ignored) {
        return '';
    }
})();
""".trimIndent()
