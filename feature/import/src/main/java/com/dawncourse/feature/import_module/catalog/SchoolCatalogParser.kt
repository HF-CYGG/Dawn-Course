package com.dawncourse.feature.import_module.catalog

import android.content.Context
import com.dawncourse.core.domain.model.MAX_COURSES
import com.dawncourse.core.domain.model.MAX_SECTIONS
import com.dawncourse.core.domain.model.MAX_WEEKS
import com.dawncourse.core.domain.model.SchoolCatalogAdapter
import com.dawncourse.core.domain.model.SchoolCatalogCaptureKind
import com.dawncourse.core.domain.model.SchoolCatalogParserRef
import com.dawncourse.core.domain.model.SchoolCatalogSnapshot
import com.dawncourse.core.domain.model.SchoolCatalogStaticParser
import com.dawncourse.core.domain.model.SchoolCatalogUrls
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.repository.SchoolCatalogRepository
import com.dawncourse.core.domain.repository.SchoolAdapterRuleRepository
import com.dawncourse.feature.import_module.authorizesSchoolAdapter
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

/** 已成功读取当前目录，原有远程会话授权已撤回、过期或替换。 */
internal class SchoolAdapterAuthorizationLost(val latest: SchoolCatalogSnapshot) : RuntimeException()

/** 课程和有证据的附加设置一同进入现有预览草稿。 */
internal data class SchoolCatalogPreview(
    val courses: List<ParsedCourse>,
    val sectionTimes: List<SectionTime> = emptyList(),
    val semesterStartDate: LocalDate? = null,
    val totalWeeks: Int? = null,
    /** 远程解析结果进入预览之前仍须复核此对象和修订。 */
    val staticParser: SchoolCatalogParserRef? = null,
)

/** 所选学校的捕获在本地解析，符合同一目录授权时可执行静态签名脚本。 */
class SchoolCatalogParser @Inject constructor(
    @ApplicationContext private val context: Context,
    private val catalogRepository: SchoolCatalogRepository,
    private val rules: SchoolAdapterRuleRepository,
    private val scriptEngine: ScriptEngine,
    private val qiangZhi: QiangZhiApiEngine,
) {
    internal suspend fun parse(
        adapter: SchoolCatalogAdapter,
        capture: SchoolScheduleCapture,
        isCurrent: suspend () -> Boolean,
    ): Result<SchoolCatalogPreview> = withContext(Dispatchers.IO) {
        try {
            verifyCurrentAdapter(adapter, capture)
            if (!isCurrent()) throw schoolCaptureError("entry_mismatch")
            if (capture.kind == SchoolScheduleCapture.Kind.ZHENGFANG_V9 && !adapter.allowsTaishanZhengfangCapture()) {
                throw schoolCaptureError("entry_mismatch")
            }
            // 试点发布脚本及其依赖未随 APK 交付，禁止进入采集或执行。
            if (PilotCapturePolicy.requiresRecipe(adapter) || capture.kind == SchoolScheduleCapture.Kind.PILOT_JSON) {
                throw schoolCaptureError("script_untrusted")
            }
            val parsed = parseSchoolCapture(
                capture = capture,
                findParser = { reference -> catalogRepository.readStaticParser(adapter, reference) },
                runParser = { parser -> parseStatic(adapter, capture, parser, isCurrent) },
                runLocal = {
                    if (!isCurrent()) throw schoolCaptureError("entry_mismatch")
                    parseLocal(adapter, capture)
                },
            )
            verifyCurrentAdapter(adapter, capture)
            val reviewCourses = applyTeacherLocationRule(parsed.courses, rules.shouldSwapTeacherAndLocation(adapter.id))
            validatedPreview(reviewCourses)
            verifyCurrentPreview(adapter, parsed.staticParser)
            Result.success(parsed.copy(courses = reviewCourses.distinct()))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (revoked: SchoolAdapterAuthorizationLost) {
            Result.failure(revoked)
        } catch (error: SchoolCatalogImportException) {
            val latest = if (error.errorCode == "script_untrusted" && adapter.requiredStaticParser != null) {
                catalogRepository.getCatalog().getOrNull()
            } else null
            Result.failure(latest?.remoteAuthorizationLoss(adapter) ?: error)
        } catch (_: Exception) {
            Result.failure(schoolCaptureError("no_courses"))
        }
    }

    /** 采集前和脚本执行前后使用同一个有效目录，过期、撤回或变更后拒绝继续。 */
    internal suspend fun verifyCurrentAdapter(adapter: SchoolCatalogAdapter) {
        val snapshot = catalogRepository.getCatalog().getOrNull() ?: throw schoolCaptureError("entry_mismatch")
        snapshot.remoteAuthorizationLoss(adapter)?.let { throw it }
        if (snapshot.adapters.firstOrNull { it.id == adapter.id } != adapter) throw schoolCaptureError("entry_mismatch")
        if (PilotCapturePolicy.requiresRecipe(adapter)) throw schoolCaptureError("script_untrusted")
    }

    /** 采集前绑定当前修订，脚本对象在读取到对应课表正文后才请求。 */
    internal suspend fun bindCurrentParser(adapter: SchoolCatalogAdapter): SchoolCatalogParserRef? {
        verifyCurrentAdapter(adapter)
        val kind = when {
            adapter.allowsTaishanZhengfangCapture() -> SchoolCatalogCaptureKind.ZHENGFANG_V9
            adapter.catalogProvider() == "QIANGZHI" -> SchoolCatalogCaptureKind.QIANGZHI_GRID_JSON
            else -> return null
        }
        val reference = catalogRepository.staticParserReference(adapter, kind)
        if (adapter.requiredStaticParser?.let { it != reference } == true) failStaticAuthorization(adapter)
        return reference
    }

    /** 预览中的脚本结果必须仍由当前目录授权，随包结果仅复核入口。 */
    internal suspend fun verifyCurrentPreview(adapter: SchoolCatalogAdapter, reference: SchoolCatalogParserRef?) {
        verifyCurrentAdapter(adapter)
        if (reference != null && !catalogRepository.isStaticParserCurrent(adapter, reference)) failStaticAuthorization(adapter)
    }

    private suspend fun failStaticAuthorization(adapter: SchoolCatalogAdapter): Nothing {
        // 引用读取与目录读取之间可能提交了撤回。重新区分已确认失权与脚本暂不可读。
        if (adapter.requiredStaticParser != null) verifyCurrentAdapter(adapter)
        throw schoolCaptureError("script_untrusted")
    }

    private suspend fun verifyCurrentAdapter(adapter: SchoolCatalogAdapter, capture: SchoolScheduleCapture) {
        if (capture.adapter != adapter || SchoolCatalogUrls.captureTarget(adapter, capture.target) != capture.target) {
            throw schoolCaptureError("entry_mismatch")
        }
        verifyCurrentAdapter(adapter)
    }

    private suspend fun parseLocal(adapter: SchoolCatalogAdapter, capture: SchoolScheduleCapture): List<ParsedCourse> = when {
        capture.kind == SchoolScheduleCapture.Kind.QIANGZHI_GRID_JSON -> qiangZhi.parseJson(capture.input)
        adapter.catalogProvider() == "QIANGZHI" && capture.input.contains("class=\"kbcontent\"") ->
            qiangZhi.parseHtmlWithJsoup(capture.input).ifEmpty { parseBuiltIn(adapter, capture) }
        else -> parseBuiltIn(adapter, capture)
    }

    private suspend fun parseStatic(
        adapter: SchoolCatalogAdapter,
        capture: SchoolScheduleCapture,
        parser: SchoolCatalogStaticParser,
        isCurrent: suspend () -> Boolean,
    ): List<ParsedCourse>? {
        if (!catalogRepository.isStaticParserCurrent(adapter, parser.reference) || !isCurrent()) return null
        val result = scriptEngine.parseHtml(
            script = guardStaticParserEntry(parser.source),
            html = capture.input,
            harnessSource = readAsset("runtime/${ScriptEngine.SCRIPT_HOST_NAME}") + STATIC_PARSER_HOST_LOCK,
        )
        if (!catalogRepository.isStaticParserCurrent(adapter, parser.reference)) return null
        return readStaticParserCourses(result)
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

/** 只有已成功读取的目录能够确认会话失权，正文和脚本对象错误沿用可重试路径。 */
internal fun SchoolCatalogSnapshot.remoteAuthorizationLoss(adapter: SchoolCatalogAdapter): SchoolAdapterAuthorizationLost? =
    if (adapter.requiredStaticParser != null && !authorizesSchoolAdapter(adapter)) SchoolAdapterAuthorizationLost(this) else null

// SAFETY: 固定宿主先于签名脚本加载，避免脚本替换入口分派或结果校验函数。
private const val STATIC_PARSER_HOST_LOCK = "\n;Object.defineProperty(globalThis, '__dawnHost', " +
    "{value: Object.freeze(globalThis.__dawnHost), writable: false, configurable: false});"

/** 只有 APK 定义的两种 JSON 回执可以查包，新入口无法改走随包解析。 */
internal suspend fun parseSchoolCapture(
    capture: SchoolScheduleCapture,
    findParser: suspend (SchoolCatalogParserRef) -> SchoolCatalogStaticParser?,
    runParser: suspend (SchoolCatalogStaticParser) -> List<ParsedCourse>?,
    runLocal: suspend () -> List<ParsedCourse>,
): SchoolCatalogPreview {
    val kind = when (capture.kind) {
        SchoolScheduleCapture.Kind.QIANGZHI_GRID_JSON -> SchoolCatalogCaptureKind.QIANGZHI_GRID_JSON
        SchoolScheduleCapture.Kind.ZHENGFANG_V9 -> SchoolCatalogCaptureKind.ZHENGFANG_V9
        else -> null
    }?.takeIf { it.provider == capture.adapter.catalogProvider() && capture.academicTerm != null }
    val required = capture.adapter.requiredStaticParser
    val bound = capture.staticParser?.takeIf { it.captureKind == kind }
    if (required != null && bound != required) throw schoolCaptureError("script_untrusted")
    if (bound != null) {
        val parser = findParser(bound)?.takeIf { it.reference == bound }
        if (parser != null) {
            val courses = try {
                runParser(parser)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (!courses.isNullOrEmpty()) return SchoolCatalogPreview(courses, staticParser = parser.reference)
        }
    }
    if (required != null) throw schoolCaptureError("script_untrusted")
    return SchoolCatalogPreview(runLocal())
}

/** 在同一个 QuickJS 上下文中阻止宿主采用旧复合入口或备用入口。 */
internal fun guardStaticParserEntry(source: String): String = source + "\n" + """
    ;if (typeof scheduleHtmlParser !== 'function' || typeof scheduleHtmlProvider !== 'undefined' ||
        typeof scheduleTimer !== 'undefined' || typeof parse !== 'undefined' || typeof run !== 'undefined' ||
        typeof extractTermOptions !== 'undefined' || typeof navigateToSchedule !== 'undefined' ||
        typeof detectPageState !== 'undefined') throw new Error('Unsupported school parser entry');
""".trimIndent()

/** 仅接受由固定解析入口产生且满足已有课表输出约束的结果。 */
internal fun readStaticParserCourses(result: ScriptEngine.ScriptExecutionResult): List<ParsedCourse> {
    require(result.entryUsed == "scheduleHtmlParser" && result.contractVersion == ScriptEngine.SUPPORTED_CONTRACT_VERSION)
    return readCatalogScriptCourses(result)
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

/** 只变换已解析的这两个字段，课程、学期和提交条件仍由原流程校验。 */
internal fun applyTeacherLocationRule(courses: List<ParsedCourse>, swap: Boolean): List<ParsedCourse> =
    if (swap) courses.map { it.copy(teacher = it.location, location = it.teacher) } else courses
