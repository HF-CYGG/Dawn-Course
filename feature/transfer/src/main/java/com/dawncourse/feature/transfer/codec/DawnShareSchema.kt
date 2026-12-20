package com.dawncourse.feature.transfer.codec

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

private const val MAX_COURSES = 5000
private const val MAX_WEEKS = 53L
private const val MAX_SECTIONS = 64L
private val courseKey = Regex("c[1-9][0-9]{0,5}")
private val occurrenceKey = Regex("o[1-9][0-9]{0,5}")
private val firstSupportedInstant = Instant.parse("1900-01-01T00:00:00Z")
private val untilSupportedInstant = Instant.parse("2201-01-01T00:00:00Z")

internal fun validatePayload(type: DawnShareType, data: JsonObject, version: Int) {
    if (version == DawnShareCodec.COURSES_ONLY_VERSION) {
        data.keys("semester", "courses")
        validateSemester(data.obj("semester"))
        validateCourses(data, allowEmpty = false)
        return
    }
    if (type == DawnShareType.AVAILABILITY) {
        validateAvailability(data)
        return
    }

    val fields = arrayOf("school", "semester", "sectionTimes", "datedSectionTimes", "teachingDayOverrides")
    val withCourses = type != DawnShareType.SCHOOL_CONFIG
    if (withCourses) data.keys(*fields, "courses", "occurrenceOverrides") else data.keys(*fields)
    data.obj("school").apply {
        keys("name", "timezone")
        text("name", 160)
        valid(text("timezone", 80) in ZoneId.getAvailableZoneIds())
    }
    validateSemester(data.obj("semester"))
    sections(data)
    data.objects("datedSectionTimes", 400).map { row ->
        row.keys("firstDate", "lastDate", "sectionTimes")
        sections(row)
        row.dateRange()
    }.requireDisjoint()
    val movedSources = mutableSetOf<LocalDate>()
    val copySources = buildMap {
        data.objects("teachingDayOverrides", 400).map { row ->
            row.keys("firstDate", "lastDate", "moveOriginal", optional = setOf("teachingDate"))
            val range = row.dateRange()
            val source = row.get("teachingDate")?.let { row.date("teachingDate") }
            val moves = row.boolean("moveOriginal")
            if (source != null) {
                valid(range.first == range.second)
                if (moves) valid(source != range.first && movedSources.add(source))
                else if (source != range.first) put("day-${range.first}", source)
            } else valid(!moves)
            range
        }.requireDisjoint()
    }
    if (!withCourses) return

    val keys = validateCourses(data, allowEmpty = type == DawnShareType.TIMETABLE)
    val overrideKeys = mutableSetOf<String>()
    val targets = mutableSetOf<Triple<String, LocalDate, String?>>()
    data.objects("occurrenceOverrides", 5000).forEach { row ->
        row.keys("key", "courseKey", "originalDate", "actualDate", "cancelled", "additional",
            optional = setOf("location", "startTime", "endTime", "sourceVariant"))
        val key = row.text("key", 10)
        valid(key.matches(occurrenceKey) && overrideKeys.add(key))
        val course = row.text("courseKey", 10)
        valid(course in keys)
        val original = row.date("originalDate")
        row.date("actualDate")
        row.boolean("cancelled")
        val additional = row.boolean("additional")
        if (row.has("location")) row.text("location", 240)
        if (row.has("startTime")) LocalTime.parse(row.text("startTime", 22))
        if (row.has("endTime")) LocalTime.parse(row.text("endTime", 22))
        val variant = if (row.has("sourceVariant")) row.text("sourceVariant", 20) else null
        if (variant != null) valid(!additional && copySources[variant] == original)
        if (!additional) valid(targets.add(Triple(course, original, variant)))
    }
}

private fun validateSemester(semester: JsonObject) = with(semester) {
    keys("name", "startDate", "weekCount")
    valid(text("name", 160).isNotBlank())
    date("startDate")
    count("weekCount", 1, MAX_WEEKS)
}

private fun validateCourses(data: JsonObject, allowEmpty: Boolean): Set<String> {
    val keys = mutableSetOf<String>()
    val courses = data.objects("courses", MAX_COURSES)
    valid(courses.isNotEmpty() || allowEmpty)
    courses.forEach { row ->
        row.keys("key", "name", "teacher", "location", "dayOfWeek", "startSection", "duration",
            "startWeek", "endWeek", "weekType", "color")
        val key = row.text("key", 10)
        valid(key.matches(courseKey) && keys.add(key))
        valid(row.text("name", 240).isNotBlank())
        row.text("teacher", 160)
        row.text("location", 240)
        row.text("color", 24)
        row.count("dayOfWeek", 1, 7)
        val section = row.count("startSection", 1, MAX_SECTIONS)
        row.count("duration", 1, MAX_SECTIONS + 1 - section)
        val week = row.count("startWeek", 1, MAX_WEEKS)
        row.count("endWeek", week, MAX_WEEKS)
        row.count("weekType", 0, 2)
    }
    return keys
}

private fun validateAvailability(data: JsonObject) {
    data.keys("startAt", "endAt", "expiresAt", "busy", "unknown")
    val start = data.instant("startAt")
    val end = data.instant("endAt")
    valid(start < end && Duration.between(start, end) <= Duration.ofDays(93))
    data.instant("expiresAt")
    listOf("busy", "unknown").forEach { field ->
        var previous = start
        data.objects(field, 12_000).forEach { row ->
            row.keys("startAt", "endAt")
            val current = row.instant("startAt")
            val until = row.instant("endAt")
            valid(current >= previous && current < until && until <= end)
            previous = until
        }
    }
}

private fun sections(data: JsonObject) {
    data.objects("sectionTimes", MAX_SECTIONS.toInt()).forEachIndexed { index, row ->
        row.keys("section", "startTime", "endTime")
        valid(row.number("section") == index + 1L)
        val start = LocalTime.parse(row.text("startTime", 5))
        val end = row.text("endTime", 5)
        if (end != "24:00") valid(LocalTime.parse(end) != start)
    }
}

private fun JsonObject.dateRange(): Pair<LocalDate, LocalDate> {
    val first = date("firstDate")
    val last = date("lastDate")
    valid(first <= last)
    return first to last
}

private fun List<Pair<LocalDate, LocalDate>>.requireDisjoint() =
    valid(sortedBy { it.first }.zipWithNext().all { (left, right) -> left.second < right.first })

internal fun JsonObject.keys(vararg required: String, optional: Set<String> = emptySet()) {
    valid(required.all(::has) && keySet().all { it in required || it in optional })
}

internal fun JsonObject.text(key: String, maxLength: Int): String {
    val value = get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
        ?: fail(DawnShareError.INVALID)
    valid(value.length <= maxLength && value.none { it.isISOControl() })
    valid(Charsets.UTF_8.newEncoder().canEncode(value))
    return value
}

internal fun JsonObject.number(key: String): Long =
    get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asString?.toLongOrNull()
        ?: fail(DawnShareError.INVALID)

private fun JsonObject.boolean(key: String): Boolean =
    get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean
        ?: fail(DawnShareError.INVALID)

private fun JsonObject.count(key: String, lo: Long, hi: Long): Long = number(key).also { valid(it in lo..hi) }

internal fun JsonObject.obj(key: String): JsonObject = get(key)?.asObject() ?: fail(DawnShareError.INVALID)

internal fun JsonObject.objects(key: String, maxCount: Int): List<JsonObject> {
    val rows = get(key)?.takeIf(JsonElement::isJsonArray)?.asJsonArray ?: fail(DawnShareError.INVALID)
    if (rows.size() > maxCount) fail(DawnShareError.TOO_LARGE)
    return rows.map(JsonElement::asObject)
}

internal fun JsonObject.instant(key: String): Instant = Instant.parse(text(key, 40)).also {
    valid(it >= firstSupportedInstant && it < untilSupportedInstant)
}

private fun JsonObject.date(key: String): LocalDate = LocalDate.parse(text(key, 10)).also { valid(it.year in 1900..2200) }

private fun JsonElement.asObject(): JsonObject = if (isJsonObject) asJsonObject else fail(DawnShareError.INVALID)
