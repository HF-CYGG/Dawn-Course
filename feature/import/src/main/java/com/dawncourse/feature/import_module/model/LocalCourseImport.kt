package com.dawncourse.feature.import_module.model

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** 仅包含可直接展示给用户的本地文件导入错误。 */
internal open class LocalImportException(message: String) : IllegalArgumentException(message)

internal const val MAX_IMPORT_BYTES = 4 * 1024 * 1024
internal const val MAX_IMPORT_ROWS = 2_000
internal const val MAX_IMPORT_COLUMNS = 64

/** 对没有可靠长度元数据的 SAF 和网络流同样实施读取上限。 */
internal fun InputStream.readImportBytes(limit: Int = MAX_IMPORT_BYTES): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count < 0) return output.toByteArray()
        if (count > limit - output.size()) throw LocalImportException("文件或解压内容过大，请拆分课表后重试")
        output.write(buffer, 0, count)
    }
}

internal fun decodeCourseText(data: ByteArray): String = try {
    Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString().removePrefix("\uFEFF")
} catch (_: CharacterCodingException) {
    throw LocalImportException("文本不是 UTF-8 编码，请重新另存为 CSV UTF-8 或 .xlsx")
}

/** 扩展名缺失时只识别具有明确容器标识的格式，其余按文本内容判断。 */
internal fun parseLocalCourseFile(name: String, data: ByteArray): List<ParsedCourse> {
    val extension = name.substringAfterLast('.', "").lowercase()
    if (extension == "xls" || data.take(4) == listOf(0xD0.toByte(), 0xCF.toByte(), 0x11.toByte(), 0xE0.toByte())) {
        throw LocalImportException("请选择普通 .xlsx，旧版 .xls 请先另存为 .xlsx 或 CSV UTF-8")
    }
    val courses = if (extension == "xlsx" || data.take(4) == listOf<Byte>(80, 75, 3, 4)) {
        coursesFromTable(readXlsxCourseTable(data))
    } else {
        val content = decodeCourseText(data)
        when {
            extension == "ics" || content.trimStart().startsWith("BEGIN:VCALENDAR", ignoreCase = true) ->
                parseIcsToParsedCourses(content)
            extension in setOf("wakeup", "wakeup_schedule", "json") || content.trimStart().startsWith("{") ->
                parseWakeUpExport(content)
            extension == "csv" -> coursesFromTable(readCourseCsv(content))
            content.lineSequence().drop(4).firstOrNull()?.trimStart()?.startsWith("[") == true -> parseWakeUpExport(content)
            content.lineSequence().firstOrNull()?.contains(',') == true -> coursesFromTable(readCourseCsv(content))
            else -> throw LocalImportException("请选择 .xlsx、CSV UTF-8、.ics 或 WakeUp 课表文件")
        }
    }
    if (courses.isEmpty()) throw LocalImportException("未找到课程，请确认文件含课表后重新导出")
    if (courses.size > MAX_IMPORT_ROWS) throw LocalImportException("课程超过 2000 行，请拆分课表后重试")
    return courses
}

/** 识别 CSV 引号、双引号转义和引号内换行，限制逻辑行及列数。 */
internal fun readCourseCsv(content: String): List<List<String>> {
    val rows = mutableListOf<List<String>>()
    val row = mutableListOf<String>()
    val field = StringBuilder()
    var quoted = false
    var closedQuote = false
    var index = 0
    fun appendField() {
        if (row.size == MAX_IMPORT_COLUMNS) throw LocalImportException("CSV 列数超过上限，请仅保留课表列")
        row += field.toString()
        field.clear()
        closedQuote = false
    }
    fun appendRow() {
        appendField()
        if (rows.size == MAX_IMPORT_ROWS + 1) throw LocalImportException("CSV 行数超过上限，请拆分课表")
        rows += row.toList()
        row.clear()
    }
    while (index < content.length) {
        val char = content[index++]
        when {
            quoted && char == '"' -> {
                if (content.getOrNull(index) == '"') {
                    field.append('"')
                    index++
                } else {
                    quoted = false
                    closedQuote = true
                }
            }
            quoted -> field.append(char)
            char == ',' -> appendField()
            char == '\r' || char == '\n' -> {
                if (char == '\r' && content.getOrNull(index) == '\n') index++
                appendRow()
            }
            char == '"' && field.isEmpty() && !closedQuote -> quoted = true
            char == '"' || closedQuote -> throw LocalImportException("CSV 引号格式错误，请用表格软件重新导出")
            else -> field.append(char)
        }
    }
    if (quoted) throw LocalImportException("CSV 中有未闭合的引号，请重新导出")
    if (field.isNotEmpty() || row.isNotEmpty() || closedQuote) appendRow()
    return rows
}

/** CSV 与 XLSX 使用同一套标题；未填写或不可读的值保留给检查页修正。 */
internal fun coursesFromTable(rows: List<List<String>>): List<ParsedCourse> {
    val headerIndex = rows.indexOfFirst { row -> row.any(String::isNotBlank) }
    if (headerIndex < 0) return emptyList()
    val header = rows[headerIndex].map { it.trim().lowercase().replace(" ", "") }
    fun column(vararg names: String) = header.indexOfFirst { it in names }
    val name = column("课程", "课程名", "课程名称", "name", "course")
    val day = column("星期", "星期几", "day", "dayofweek")
    val start = column("开始节", "开始节次", "startsection")
    val end = column("结束节", "结束节次", "endsection")
    val duration = column("持续节数", "节数", "duration")
    val startWeek = column("开始周", "开始周次", "startweek")
    val endWeek = column("结束周", "结束周次", "endweek")
    val weekType = column("单双周", "周次类型", "weektype")
    val teacher = column("教师", "老师", "teacher")
    val location = column("教室", "地点", "location", "room")
    if (listOf(name, day, start, startWeek, endWeek).any { it < 0 } || (end < 0 && duration < 0)) {
        throw LocalImportException("表头需要课程名、星期、开始节、结束节（或节数）、开始周、结束周")
    }
    return rows.drop(headerIndex + 1).filter { row -> row.any(String::isNotBlank) }.map { row ->
        fun value(index: Int) = row.getOrNull(index).orEmpty().trim()
        fun number(index: Int) = value(index).toIntOrNull()?.takeIf { it in 1..1000 } ?: 0
        val startValue = number(start)
        val endValue = number(end)
        val dayText = value(day).removePrefix("星期").removePrefix("周")
        val weekday = dayText.toIntOrNull() ?: when (dayText) {
            "一" -> 1
            "二" -> 2
            "三" -> 3
            "四" -> 4
            "五" -> 5
            "六" -> 6
            "日", "天" -> 7
            else -> 0
        }
        ParsedCourse(
            name = value(name), teacher = value(teacher), location = value(location), dayOfWeek = weekday,
            startSection = startValue,
            duration = if (end >= 0) (endValue - startValue + 1).takeIf { startValue > 0 && endValue >= startValue } ?: 0
                else number(duration),
            startWeek = number(startWeek), endWeek = number(endWeek),
            weekType = when (value(weekType)) {
                "", "0", "全周", "每周" -> 0
                "1", "单", "单周" -> 1
                "2", "双", "双周" -> 2
                else -> -1
            },
        )
    }
}

/** WakeUp 本地导出和既有分享响应共用课程映射，直接保留单双周。 */
internal fun parseWakeUpExport(raw: String): List<ParsedCourse> = try {
    val text = raw.removePrefix("\uFEFF").trimEnd()
    val wrapper = if (text.trimStart().startsWith("{")) {
        runCatching { JSONObject(text) }.getOrNull()?.takeIf { it.has("code") && it.has("data") }
    } else null
    val data = if (wrapper != null) {
        if (wrapper.optInt("code") != 200) throw LocalImportException("WakeUp 分享已失效，请重新分享")
        wrapper.getString("data")
    } else {
        // 本地导出前 3 行是课表元数据。它本身也可能以 JSON 对象开头。
        text
    }
    val parts = data.lineSequence().take(6).toList()
    if (parts.size < 5) throw LocalImportException("WakeUp 文件不完整，请从 WakeUp 重新导出")
    val courses = JSONArray(parts[3])
    val slots = JSONArray(parts[4])
    if (courses.length() > MAX_IMPORT_ROWS || slots.length() > MAX_IMPORT_ROWS) {
        throw LocalImportException("WakeUp 课程超过 2000 行，请拆分课表")
    }
    val names = buildMap {
        for (index in 0 until courses.length()) {
            val course = courses.getJSONObject(index)
            put(course.getInt("id"), course.getString("courseName"))
        }
    }
    List(slots.length()) { index ->
        val slot = slots.getJSONObject(index)
        ParsedCourse(
            name = names[slot.getInt("id")].orEmpty(), teacher = slot.optString("teacher"),
            location = slot.optString("room"), dayOfWeek = slot.optInt("day"),
            startSection = slot.optInt("startNode"), duration = slot.optInt("step"),
            startWeek = slot.optInt("startWeek"), endWeek = slot.optInt("endWeek"),
            weekType = slot.optInt("type", 0),
        )
    }
} catch (_: JSONException) {
    throw LocalImportException("无法读取 WakeUp 课表结构，请重新导出或复制完整分享文本")
}

/** 仅从 WakeUp 官方分享链接或带明确标签的口令提取有限字符。 */
internal fun wakeUpShareKey(text: String, allowBareKey: Boolean = true): String? {
    val key = "[A-Za-z0-9_-]{4,128}"
    val trimmed = text.trim()
    if (allowBareKey && Regex(key).matches(trimmed)) return trimmed
    val url = Regex("""https://[^\s，。！？<>"']+""").findAll(trimmed)
        .mapNotNull { match -> runCatching { URI(match.value) }.getOrNull() }
        .firstOrNull {
            it.host.equals("i.wakeup.fun", ignoreCase = true) && it.userInfo == null &&
                it.port in setOf(-1, 443) && it.path in setOf("/share_schedule", "/share_schedule/get")
        }
    val query = url?.rawQuery?.split('&')?.firstOrNull { it.startsWith("key=") }?.substringAfter('=')
    if (query != null && Regex(key).matches(query)) return query
    if (!allowBareKey && !trimmed.contains("WakeUp", ignoreCase = true)) return null
    return Regex("""(?:分享口令|口令|分享码)\s*[:：]?\s*[「【"'“]?($key)(?![A-Za-z0-9_-])""")
        .find(trimmed)?.groupValues?.get(1)
}
