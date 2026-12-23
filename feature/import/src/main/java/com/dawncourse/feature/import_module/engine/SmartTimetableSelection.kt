package com.dawncourse.feature.import_module.engine

import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.EduFingerprintCatalog
import com.dawncourse.core.domain.model.EduSignalKind
import com.dawncourse.core.domain.model.MAX_WEEKS
import com.dawncourse.feature.import_module.model.ParsedCourse
import com.dawncourse.feature.import_module.model.TimetableHtmlProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val timetableRouteIds = setOf(
    "zf.xskbcx_index", "zf.xskbcx_aspx", "zf.cx_xskb",
    "qiangzhi.xskb_list_do", "qiangzhi.kbcx_azc", "kingosoft.kbfb_classsel",
)

/**
 * 优先选择需要同一张投影表与同一文档路由相互印证。
 * 共享样式只在明确的课表路由下参与确认。多个表格可能来自不同页面，本地解析结果须互相核对。
 */
internal fun preferredSmartProvider(
    catalog: EduFingerprintCatalog,
    capture: SmartTimetableCapture,
    match: EduFingerprintMatch,
): TimetableHtmlProvider? {
    if (!match.canCorrect || capture.tableCount != 1) return null
    val rank = match.ranked.firstOrNull() ?: return null
    val provider = smartBuiltInProviders[rank.system] ?: return null
    val variant = catalog.systems.firstOrNull { it.systemType == rank.system }
        ?.variants?.firstOrNull { it.id == rank.variant } ?: return null
    val observed = variant.signals.filter { it.probe in capture.probes }
    val routes = observed.filter { it.probe.kind == EduSignalKind.ROUTE }
    val selectors = observed.filter { it.probe.kind == EduSignalKind.SELECTOR }
    return provider.takeIf {
        routes.isNotEmpty() && selectors.isNotEmpty() &&
            (selectors.any { it.strong } || routes.any { it.probe.id in timetableRouteIds })
    }
}

internal sealed interface SmartTimetableSelection {
    /** 唯一、等价或由强指纹确认的现有解析结果。 */
    data class Ready(val courses: List<ParsedCourse>) : SmartTimetableSelection

    /** 多个可用结果的课程安排或明细存在差异。 */
    data object Conflict : SmartTimetableSelection

    /** 已识别的强智课表有课段被严格校验拒绝。 */
    data object IncompleteQiangZhi : SmartTimetableSelection

    /** 随包解析器均未返回可供核对的课程。 */
    data object Empty : SmartTimetableSelection
}

/** 输入均已通过随包解析器的结构校验，返回原解析结果供课程核对。 */
internal suspend fun selectSmartTimetable(
    providers: List<TimetableHtmlProvider>,
    preferred: TimetableHtmlProvider?,
    read: suspend (TimetableHtmlProvider) -> List<ParsedCourse>,
): SmartTimetableSelection {
    // 即使可优先选择另一系统，也须先排除强智严格解析已确认的课段缺失。
    val qiangZhi = TimetableHtmlProvider.QIANGZHI
    val qiangZhiCourses = try {
        if (qiangZhi in providers) read(qiangZhi) else emptyList()
    } catch (_: IncompleteQiangZhiWebTimetable) {
        return SmartTimetableSelection.IncompleteQiangZhi
    }
    suspend fun readCandidate(provider: TimetableHtmlProvider) = if (provider == qiangZhi) qiangZhiCourses else read(provider)

    if (preferred != null) {
        val courses = readCandidate(preferred)
        if (courses.isNotEmpty()) return SmartTimetableSelection.Ready(courses)
    }

    var accepted: List<ParsedCourse>? = null
    for (provider in providers) {
        if (provider == preferred) continue
        val courses = readCandidate(provider)
        if (courses.isEmpty()) continue
        val previous = accepted
        if (previous == null) {
            accepted = courses
        } else if (previous != courses && !withContext(Dispatchers.Default) {
            previous.scheduledWeeks() == courses.scheduledWeeks()
        }) {
            return SmartTimetableSelection.Conflict
        }
    }
    return accepted?.let { SmartTimetableSelection.Ready(it) } ?: SmartTimetableSelection.Empty
}

// 同一课段可以用单双周或多个周次区间表示。保留连堂边界及同周重复数，以免把不同排课当成等价。
private fun List<ParsedCourse>.scheduledWeeks(): Map<ParsedCourse, List<Int>> =
    groupBy { it.copy(startWeek = 1, endWeek = 1, weekType = Course.WEEK_TYPE_ALL) }.mapValues { (_, ranges) ->
        val counts = IntArray(MAX_WEEKS)
        for (range in ranges) {
            for (week in range.startWeek..range.endWeek) {
                if (range.weekType == Course.WEEK_TYPE_ALL || week % 2 == range.weekType % 2) counts[week - 1]++
            }
        }
        counts.toList()
    }
