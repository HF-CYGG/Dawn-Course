package com.dawncourse.feature.import_module.engine

import com.dawncourse.core.domain.util.runSuspendCatching
import com.dawncourse.feature.import_module.catalog.validatedPreview
import com.dawncourse.feature.import_module.model.ParsedCourse
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

private val qiangZhiScriptCellId = Regex("""(?:[1-7]-\d+|jc_[1-7]-\d+-\d+)""", RegexOption.IGNORE_CASE)
private val qiangZhiWeekdayHeader = Regex("(?:星期|周)?[一二三四五六日天]")

/** 两个通用网页入口共用分流，每张独立表只由对应布局的解析器处理。 */
internal suspend fun readGenericQiangZhiWebTimetable(
    html: String,
    qiangZhi: QiangZhiApiEngine,
    parseBuiltIn: suspend (String) -> List<ParsedCourse>,
): List<ParsedCourse> {
    val document = Jsoup.parseBodyFragment(html)
    if (hasBundledLayout(document)) {
        val legacyTables = document.select("table:has(.kbcontent)").filter { table ->
            table.parents().none { it.normalName() == "table" } && !hasBundledLayout(table)
        }
        if (legacyTables.isEmpty()) return parseBuiltIn(html)

        // 与网页捕获一致，以外层表为单位。表内混合交给同一次脚本执行。
        document.outputSettings().prettyPrint(false)
        val legacyHtml = legacyTables.joinToString("") { it.outerHtml() }
        legacyTables.forEach { it.remove() }
        val scriptedCourses = parseBuiltIn(document.body().html())
        val legacyCourses = qiangZhi.parseLegacyWebTimetable(legacyHtml)
        // 完整课段身份包括教师、地点和时间，合并后仍检查整体大小与字段边界。
        return (scriptedCourses + legacyCourses).distinct().also { validatedPreview(it) }
    }

    val legacy = runSuspendCatching {
        qiangZhi.parseLegacyWebTimetable(html).also { if (it.isNotEmpty()) validatedPreview(it) }
    }
    val legacyCourses = legacy.getOrNull()
    if (!legacyCourses.isNullOrEmpty()) return legacyCourses

    // 没有已知布局标志也允许脚本识别，双失败时展示旧版严格路径的明确诊断。
    return runSuspendCatching { parseBuiltIn(html) }.getOrElse { throw legacy.exceptionOrNull() ?: it }
}

private fun hasBundledLayout(root: Element): Boolean =
    root.select("td[id]").any { qiangZhiScriptCellId.matches(it.id()) } ||
        root.select("table[id]").any { table ->
            table.id().equals("kbtable", ignoreCase = true) &&
                table.select("td,th").any { qiangZhiWeekdayHeader.matches(it.text()) }
        }
