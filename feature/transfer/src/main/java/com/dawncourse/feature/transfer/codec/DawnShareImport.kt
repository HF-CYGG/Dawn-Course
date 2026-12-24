package com.dawncourse.feature.transfer.codec

import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrenceOverride
import com.dawncourse.core.domain.model.DatedSectionTimes
import com.dawncourse.core.domain.model.NewSemesterSpec
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.SharedCourseEntry
import com.dawncourse.core.domain.model.SharedImportDestination
import com.dawncourse.core.domain.model.SharedImportPayload
import com.dawncourse.core.domain.model.SharedOccurrenceRule
import com.dawncourse.core.domain.model.SharedScheduleContents
import com.dawncourse.core.domain.model.SharedScheduleImportRequest
import com.dawncourse.core.domain.model.SharedSemesterStrategy
import com.dawncourse.core.domain.model.TeachingDayOverride
import com.google.gson.JsonObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** 转换通过完整性验证后的可移植字段，不产生本地 ID。 */
internal fun VerifiedDawnShare.importRequest(
    destination: SharedImportDestination,
    selectedKeys: Set<String>,
): SharedScheduleImportRequest {
    require(type != DawnShareType.AVAILABILITY && destination != SharedImportDestination.OfflineComparison)
    val data = payload()
    val applyOnly = (destination as? SharedImportDestination.ExistingSemester)?.strategy ==
        SharedSemesterStrategy.APPLY_SCHOOL_SCHEDULE
    require(type != DawnShareType.SCHOOL_CONFIG || applyOnly)
    if (coursesOnly && destination is SharedImportDestination.ExistingSemester) {
        require(destination.strategy == SharedSemesterStrategy.MERGE_SELECTED_COURSES)
    }
    val courseRows = if (applyOnly) emptyList() else data.objects("courses", 5000)
    val highestWeek = courseRows.maxOfOrNull { it.number("endWeek").toInt() } ?: 0
    val semester = data.obj("semester")
    val semesterName = semester.text("name", 160)
    val start = semester.date("startDate")
    val weeks = maxOf(semester.number("weekCount").toInt(), highestWeek)
    val courses = courseRows.filter { it.text("key", 10) in selectedKeys }.map(JsonObject::courseEntry)
    val newTarget = destination is SharedImportDestination.NewProfile || destination is SharedImportDestination.NewSemester
    val emptyTimetable = type == DawnShareType.TIMETABLE && courseRows.isEmpty() && newTarget
    if (!applyOnly) require(courses.size == selectedKeys.size && (courses.isNotEmpty() || emptyTimetable))
    if (coursesOnly) {
        return SharedScheduleImportRequest(packageId, digest, destination,
            SharedImportPayload.CoursesOnly(semesterName, start, weeks, courses))
    }
    val timezone = data.obj("school").text("timezone", 80)
    val spec = NewSemesterSpec(semesterName, start.atStartOfDay(ZoneId.of(timezone)).toInstant().toEpochMilli(), weeks)
    val policy = CourseCalendarPolicy(
        timeZoneId = timezone,
        defaultSectionTimes = data.sectionTimes(),
        datedSectionTimes = data.objects("datedSectionTimes", 400).map { rule ->
            DatedSectionTimes(rule.date("firstDate"), rule.date("lastDate"), rule.sectionTimes())
        },
        teachingDayOverrides = data.objects("teachingDayOverrides", 400).map { rule ->
            TeachingDayOverride(rule.date("firstDate"), rule.date("lastDate"),
                rule.get("teachingDate")?.let { rule.date("teachingDate") }, rule.get("moveOriginal").asBoolean)
        },
    )
    val payload = if (applyOnly) {
        SharedImportPayload.SchoolConfig(spec, policy)
    } else {
        val schedule = SharedScheduleContents(spec, policy, courses,
            data.objects("occurrenceOverrides", 5000).filter { it.text("courseKey", 10) in selectedKeys }.map { row ->
            SharedOccurrenceRule(row.text("courseKey", 10), CourseOccurrenceOverride(
                id = row.text("key", 10), courseId = 0L, originalDate = row.date("originalDate"), actualDate = row.date("actualDate"),
                cancelled = row.get("cancelled").asBoolean, additional = row.get("additional").asBoolean,
                location = row.get("location")?.asString, startTime = row.get("startTime")?.asString?.let(LocalTime::parse),
                endTime = row.get("endTime")?.asString?.let(LocalTime::parse), sourceVariant = row.get("sourceVariant")?.asString,
            ))
        })
        if (type == DawnShareType.TIMETABLE) SharedImportPayload.Timetable(schedule) else SharedImportPayload.SelectedCourses(schedule)
    }
    return SharedScheduleImportRequest(packageId, digest, destination, payload)
}

private fun JsonObject.courseEntry() = SharedCourseEntry(text("key", 10), Course(
    name = text("name", 240), teacher = text("teacher", 160), location = text("location", 240),
    dayOfWeek = number("dayOfWeek").toInt(), startSection = number("startSection").toInt(),
    duration = number("duration").toInt(), startWeek = number("startWeek").toInt(),
    endWeek = number("endWeek").toInt(), weekType = number("weekType").toInt(), color = text("color", 24),
))

private fun JsonObject.sectionTimes(): List<SectionTime> = objects("sectionTimes", 64)
    .map { row -> SectionTime(row.text("startTime", 5), row.text("endTime", 5)) }

private fun JsonObject.date(key: String): LocalDate = LocalDate.parse(text(key, 10))
