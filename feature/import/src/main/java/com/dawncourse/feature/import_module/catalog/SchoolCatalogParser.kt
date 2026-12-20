package com.dawncourse.feature.import_module.catalog

import android.content.Context
import com.dawncourse.core.domain.model.MAX_COURSES
import com.dawncourse.core.domain.model.MAX_SECTIONS
import com.dawncourse.core.domain.model.MAX_WEEKS
import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.SchoolCatalogUrls
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.repository.SchoolCatalogRepository
import com.dawncourse.core.domain.repository.ScriptSyncRepository
import com.dawncourse.feature.import_module.engine.ParserSelectionPolicy
import com.dawncourse.feature.import_module.engine.QiangZhiApiEngine
import com.dawncourse.feature.import_module.engine.ScriptEngine
import com.dawncourse.feature.import_module.engine.ScriptRuntimeLimits
import com.dawncourse.feature.import_module.model.ParsedCourse
import com.dawncourse.feature.import_module.model.XiaoaiCourse
import com.dawncourse.feature.import_module.model.convertXiaoaiCoursesToParsedCourses
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.time.DayOfWeek
import java.time.LocalDate
import javax.inject.Inject

/** 课程和有证据的附加设置一同进入现有预览草稿。 */
internal data class SchoolCatalogPreview(
    val courses: List<ParsedCourse>,
    val sectionTimes: List<SectionTime> = emptyList(),
    val semesterStartDate: LocalDate? = null,
    val totalWeeks: Int? = null,
)

/** 所选学校的捕获只执行随包解析器或与目录精确绑定的已验签解析器。 */
class SchoolCatalogParser @Inject constructor(
    @ApplicationContext private val context: Context,
    private val catalogRepository: SchoolCatalogRepository,
    private val scriptRepository: ScriptSyncRepository,
    private val scriptEngine: ScriptEngine,
    private val qiangZhi: QiangZhiApiEngine,
) {
    internal suspend fun parse(
        adapter: SchoolCatalogAdapter,
        capture: SchoolScheduleCapture,
    ): Result<SchoolCatalogPreview> = withContext(Dispatchers.IO) {
        try {
            verifyCurrentAdapter(adapter, capture)
            if (capture.kind == SchoolScheduleCapture.Kind.ZHENGFANG_V9 && !adapter.allowsTaishanZhengfangCapture()) {
                throw schoolCaptureError("entry_mismatch")
            }
            if (PilotCapturePolicy.requiresRecipe(adapter)) {
                if (capture.kind != SchoolScheduleCapture.Kind.PILOT_JSON) throw schoolCaptureError("entry_mismatch")
                val preview = parsePilot(adapter, capture)
                verifyCurrentAdapter(adapter, capture)
                return@withContext Result.success(preview)
            }
            val pin = adapter.scriptPin
            val courses = if (pin == null && capture.kind == SchoolScheduleCapture.Kind.QIANGZHI_GRID_JSON) {
                qiangZhi.parseJson(capture.input)
            } else if (pin == null && adapter.catalogProvider() == "QIANGZHI" &&
                capture.input.contains("class=\"kbcontent\"")
            ) {
                qiangZhi.parseHtmlWithJsoup(capture.input).ifEmpty { parseBuiltIn(adapter, capture) }
            } else if (pin == null) {
                parseBuiltIn(adapter, capture)
            } else {
                val pinned = scriptRepository.prepareCatalogScriptCandidate(
                    adapter, ScriptEngine.SUPPORTED_PARSER_API_VERSION, ScriptEngine.SUPPORTED_CONTRACT_VERSION,
                ) ?: throw schoolCaptureError("script_untrusted")
                // 网络下载可能与目录刷新并行，执行前必须重新核对入口、状态及整个 pin。
                verifyCurrentAdapter(adapter, capture)
                execute(capture.input, pinned.content, pinned.dependencyContents.ifEmpty { defaultDependencies() })
            }
            verifyCurrentAdapter(adapter, capture)
            validatedPreview(courses)
            Result.success(SchoolCatalogPreview(courses.distinct()))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: SchoolCatalogImportException) {
            Result.failure(error)
        } catch (_: Exception) {
            Result.failure(schoolCaptureError("no_courses"))
        }
    }

    /** 采集前和脚本执行前后使用同一个有效目录，过期、撤回或变更后拒绝继续。 */
    internal suspend fun verifyCurrentAdapter(adapter: SchoolCatalogAdapter) {
        val snapshot = catalogRepository.getCatalog().getOrNull() ?: throw schoolCaptureError("entry_mismatch")
        if (snapshot.adapters.firstOrNull { it.id == adapter.id } != adapter) throw schoolCaptureError("entry_mismatch")
        if (adapter.scriptPin != null && snapshot.isStale || PilotCapturePolicy.requiresRecipe(adapter) &&
            (!PilotCapturePolicy.isSupported(adapter) || !PilotCapturePolicy.isTrusted(snapshot))
        ) throw schoolCaptureError("script_untrusted")
    }

    private suspend fun verifyCurrentAdapter(adapter: SchoolCatalogAdapter, capture: SchoolScheduleCapture) {
        if (capture.adapter != adapter || SchoolCatalogUrls.captureTarget(adapter, capture.target) != capture.target) {
            throw schoolCaptureError("entry_mismatch")
        }
        verifyCurrentAdapter(adapter)
    }

    private suspend fun parsePilot(adapter: SchoolCatalogAdapter, capture: SchoolScheduleCapture): SchoolCatalogPreview {
        val pinned = scriptRepository.prepareCatalogScriptCandidate(
            adapter, ScriptEngine.SUPPORTED_PARSER_API_VERSION, ScriptEngine.SUPPORTED_CONTRACT_VERSION,
        ) ?: throw schoolCaptureError("script_untrusted")
        // 试点代码自包含，pin 覆盖所有下载的可执行内容。
        if (pinned.dependencyContents.isNotEmpty()) throw schoolCaptureError("script_untrusted")
        verifyCurrentAdapter(adapter, capture)
        val result = scriptEngine.parseHtml(
            script = pinned.content, html = capture.input,
            harnessSource = readAsset("runtime/${ScriptEngine.SCRIPT_HOST_NAME}"),
        )
        val courses = readCatalogScriptCourses(result)
        validatedPreview(courses)
        return pilotPreview(courses, JSONObject(capture.input), JSONObject(result.raw))
    }

    private suspend fun parseBuiltIn(adapter: SchoolCatalogAdapter, capture: SchoolScheduleCapture): List<ParsedCourse> {
        val parser = when (adapter.catalogProvider()) {
            "ZF" -> "zhengfang.js"
            "QIANGZHI" -> "qiangzhi.js"
            "KINGOSOFT" -> "kingosoft.js"
            else -> throw schoolCaptureError("unrecognized_page")
        }
        return execute(capture.input, readAsset("parsers/$parser"), catalogParserDependencies(parser).map(::readAsset))
    }

    private fun defaultDependencies(): List<String> =
        listOf(readAsset("parsers/${ParserSelectionPolicy.COMMON_PARSER_UTILS}"))

    /** 执行器的输入、输出和时间限制继续由既有 QuickJS 子进程统一执行。 */
    private suspend fun execute(input: String, parser: String, dependencies: List<String>): List<ParsedCourse> {
        val result = scriptEngine.parseHtml(
            script = parser, html = input, harnessSource = readAsset("runtime/${ScriptEngine.SCRIPT_HOST_NAME}"),
            dependencies = dependencies,
        )
        return readCatalogScriptCourses(result)
    }

    private fun readAsset(path: String): String = context.assets.open(path).bufferedReader().use { it.readText() }
}

/** 附加设置仅使用有效、完整并覆盖课段范围的建议。空值保持现有预览规则。 */
internal fun pilotPreview(courses: List<ParsedCourse>, input: JSONObject, output: JSONObject): SchoolCatalogPreview {
    val highestSection = courses.maxOf { it.endSection }
    val highestWeek = courses.maxOf { it.endWeek }
    val rawTimes = output.optJSONArray("sectionTimes")
    val times = if (rawTimes != null && rawTimes.length() in highestSection..MAX_SECTIONS) {
        List(rawTimes.length()) { index ->
            val row = rawTimes.optJSONObject(index)
            SectionTime(row?.optString("startTime").orEmpty(), row?.optString("endTime").orEmpty())
        }.takeIf { slots ->
            slots.all { clockTime.matches(it.startTime) && clockTime.matches(it.endTime) && it.startTime < it.endTime } &&
                slots.zipWithNext().all { (earlier, later) -> earlier.endTime <= later.startTime }
        }.orEmpty()
    } else emptyList()
    val dateText = output.opt("semesterStartDate") as? String
    val year = input.optString("term").substringBefore('-').toIntOrNull()
    val startDate = if (dateText != null && dateText == input.opt("semesterStartDate") && year != null) {
        runCatching { LocalDate.parse(dateText) }.getOrNull()?.takeIf {
            it.year in year..year + 1 && it.dayOfWeek == DayOfWeek.MONDAY
        }
    } else null
    val weeks = (output.opt("totalWeeks") as? Int)?.takeIf { it == input.opt("totalWeeks") && it in highestWeek..MAX_WEEKS }
    return SchoolCatalogPreview(courses, times, startDate, weeks)
}

private val clockTime = Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]")

/** 三种随包目录解析器和本地文件入口均使用包含教师、地点的课段身份。 */
internal fun catalogParserDependencies(parserName: String): List<String> =
    listOf("parsers/${ParserSelectionPolicy.COMMON_PARSER_UTILS}") +
        if (parserName in CATALOG_TIMETABLE_PARSERS) listOf("parsers/catalog_kingosoft_campus.js") else emptyList()

/** 共享宿主的时间键会把真实同槽冲突计为重复，目录入口逐条验证完整身份。 */
internal fun readCatalogScriptCourses(execution: ScriptEngine.ScriptExecutionResult): List<ParsedCourse> {
    val duplicateWindow = execution.errorCode == ScriptEngine.ERROR_DUPLICATE_RATIO_HIGH &&
        execution.resultCount > 0
    if (execution.diagnostics.isNotEmpty() ||
        !duplicateWindow && (!execution.ok || !execution.schemaValid || execution.errorCode.isNotEmpty())
    ) throw schoolCaptureError("no_courses")
    return readCatalogCourses(execution.raw).also(::validateCatalogCourses)
}

/** 对宿主允许的两种课表结构逐条校验，避免下游宽松解析静默丢掉部分课程。 */
internal fun readCatalogCourses(raw: String): List<ParsedCourse> {
    val array = courseArray(JSONTokener(raw).nextValue(), 0) ?: throw schoolCaptureError("no_courses")
    require(array.length() in 1..MAX_COURSES)
    return buildList {
        for (index in 0 until array.length()) {
            val course = array.getJSONObject(index)
            val name = course.courseText("name").also { require(it.isNotBlank()) }
            val teacher = course.courseText("teacher")
            if (course.has("weeks") || course.has("sections")) {
                val day = course.integer(if (course.has("day")) "day" else "dayOfWeek", 1..7)
                val xiaoai = XiaoaiCourse(
                    name, teacher, course.courseText("position"), day,
                    course.integerList("weeks", MAX_WEEKS), course.integerList("sections", MAX_SECTIONS),
                )
                addAll(convertXiaoaiCoursesToParsedCourses(listOf(xiaoai)))
            } else {
                add(ParsedCourse(
                    name, teacher, course.courseText("location"),
                    course.integer("dayOfWeek", 1..7), course.integer("startSection", 1..MAX_SECTIONS),
                    course.integer("duration", 1..MAX_SECTIONS), course.integer("startWeek", 1..MAX_WEEKS),
                    course.integer("endWeek", 1..MAX_WEEKS),
                    if (course.has("weekType")) course.integer("weekType", 0..2) else 0,
                ))
            }
            require(size <= MAX_COURSES)
        }
    }.distinct()
}

/** 预览消费经校验的同一份课程数据，解析层不访问数据库和云端解析接口。 */
internal fun validatedPreview(courses: List<ParsedCourse>): ScriptEngine.ScriptExecutionResult {
    val unique = courses.distinct().also(::validateCatalogCourses)
    val raw = JSONArray()
    unique.forEach { course ->
        raw.put(JSONObject()
            .put("name", course.name).put("teacher", course.teacher).put("location", course.location)
            .put("dayOfWeek", course.dayOfWeek).put("startSection", course.startSection)
            .put("duration", course.duration).put("startWeek", course.startWeek)
            .put("endWeek", course.endWeek).put("weekType", course.weekType))
    }
    val content = raw.toString()
    require(ScriptRuntimeLimits.isResultSizeValid(ScriptRuntimeLimits.utf8Size(content)))
    return ScriptEngine.ScriptExecutionResult(content, true, true, unique.size, "", "", "catalog", 1)
}

/** 解析主链与直接产出课段的强智路径都按同一边界验证。 */
private fun validateCatalogCourses(courses: List<ParsedCourse>) {
    require(courses.size in 1..MAX_COURSES)
    courses.forEach { course ->
        require(course.name.isNotBlank() && listOf(course.name, course.teacher, course.location)
            .all { it.length <= MAX_FIELD_CHARS && it.none(Char::isISOControl) })
        require(course.dayOfWeek in 1..7 && course.startSection in 1..MAX_SECTIONS &&
            course.duration in 1..MAX_SECTIONS && course.endSection <= MAX_SECTIONS &&
            course.startWeek in 1..MAX_WEEKS && course.endWeek in course.startWeek..MAX_WEEKS &&
            course.weekType in 0..2)
    }
}

private fun courseArray(value: Any?, depth: Int): JSONArray? {
    if (depth > 4) return null
    return when (value) {
        is JSONArray -> value
        is JSONObject -> COURSE_FIELDS.firstNotNullOfOrNull { key -> courseArray(value.opt(key), depth + 1) }
        is String -> courseArray(JSONTokener(value).nextValue(), depth + 1)
        else -> null
    }
}

private fun JSONObject.courseText(key: String): String =
    if (has(key)) requireNotNull(opt(key) as? String).trim() else ""

private fun JSONObject.integer(key: String, range: IntRange): Int = inRangeInteger(opt(key), range)

private fun JSONObject.integerList(key: String, max: Int): List<Int> {
    val array = getJSONArray(key)
    require(array.length() in 1..max)
    return List(array.length()) { index ->
        val value = array.get(index)
        inRangeInteger(if (value is JSONObject && key == "sections") value.opt("section") else value, 1..max)
    }
}

private fun inRangeInteger(value: Any?, range: IntRange): Int {
    val integer = (value as? Number)?.toString()?.toIntOrNull() ?: error("课表数值无效")
    require(integer in range)
    return integer
}

private const val MAX_FIELD_CHARS = 512
private val COURSE_FIELDS = listOf("courses", "courseInfos", "parsedCourses", "result", "data", "payload")
private val CATALOG_TIMETABLE_PARSERS = setOf("zhengfang.js", "qiangzhi.js", "kingosoft.js")
