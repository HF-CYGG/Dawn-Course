package com.dawncourse.feature.import_module.engine

import com.dawncourse.core.domain.model.EduSignalKind
import com.dawncourse.core.domain.util.runSuspendCatching
import com.dawncourse.feature.import_module.catalog.validatedPreview
import com.dawncourse.feature.import_module.model.LocalImportException
import com.dawncourse.feature.import_module.model.ParsedCourse
import com.dawncourse.feature.import_module.model.readLocalTimetablePreviewCourses
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

private val qiangZhiScriptCellId = Regex("""(?:[1-7]-\d+|jc_[1-7]-\d+-\d+)""", RegexOption.IGNORE_CASE)
private val qiangZhiWeekdayHeader = Regex("(?:星期|周)?[一二三四五六日天]")
private val qiangZhiPersonalRoutes = setOf("qiangzhi.xskb_list_do", "qiangzhi.kbcx_azc")

/** 只有单表投影能确认这些路由证据与该课表来自同一文档。 */
internal fun SmartTimetableCapture.hasQiangZhiPersonalRoute(): Boolean =
    tableCount == 1 && probes.any { it.kind == EduSignalKind.ROUTE && it.id in qiangZhiPersonalRoutes }

/** 已识别的强智布局中至少有一个课段未通过严格结构检查。 */
internal class IncompleteQiangZhiWebTimetable(message: String) : LocalImportException(message)

/** 两个通用网页入口共用分流，每张独立表只由对应布局的解析器处理。 */
internal suspend fun readGenericQiangZhiWebTimetable(
    html: String,
    qiangZhi: QiangZhiApiEngine,
    smart: Boolean = false,
    confirmedPersonalRoute: Boolean = false,
    parseBuiltIn: suspend (String) -> List<ParsedCourse>,
): List<ParsedCourse> {
    val requireLegacySlotEvidence = smart && !confirmedPersonalRoute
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
        val legacyCourses = qiangZhi.parseLegacyWebTimetable(legacyHtml, requireSlotEvidence = requireLegacySlotEvidence)
        // 完整课段身份包括教师、地点和时间，合并后仍检查整体大小与字段边界。
        return (scriptedCourses + legacyCourses).distinct().also { validatedPreview(it) }
    }

    val legacy = runSuspendCatching {
        qiangZhi.parseLegacyWebTimetable(html, requireSlotEvidence = requireLegacySlotEvidence).also {
            if (it.isNotEmpty()) validatedPreview(it)
        }
    }
    val legacyCourses = legacy.getOrNull()
    if (!legacyCourses.isNullOrEmpty()) return legacyCourses

    val legacyFailure = legacy.exceptionOrNull()
    if (smart && legacyFailure is IncompleteQiangZhiWebTimetable) throw legacyFailure
    // 没有已知布局标志也允许脚本识别，双失败时展示旧版严格路径的明确诊断。
    return runSuspendCatching { parseBuiltIn(html) }.getOrElse {
        throw if (smart && it is IncompleteQiangZhiWebTimetable) it else legacyFailure ?: it
    }
}

/** 只在已识别的标准强智表格中把随包脚本的丢课诊断提升为结构拒绝。 */
internal fun readQiangZhiWebPreviewCourses(
    html: String,
    execution: ScriptEngine.ScriptExecutionResult,
): List<ParsedCourse> {
    if (execution.diagnostics.isNotEmpty() && hasStandardGrid(Jsoup.parseBodyFragment(html))) {
        throw IncompleteQiangZhiWebTimetable("未能完整识别课表，请核对教务类型、周次和节次，或改用 XLSX、CSV")
    }
    return readLocalTimetablePreviewCourses(execution)
}

private fun hasBundledLayout(root: Element): Boolean =
    hasScriptCell(root) || hasStandardGrid(root)

private fun hasScriptCell(root: Element): Boolean =
    root.select("td[id]").any { qiangZhiScriptCellId.matches(it.id()) }

private fun hasStandardGrid(root: Element): Boolean =
    root.select("table[id]").any { table ->
        table.id().equals("kbtable", ignoreCase = true) &&
            (hasScriptCell(table) || table.select("td,th").any { qiangZhiWeekdayHeader.matches(it.text()) })
    }
