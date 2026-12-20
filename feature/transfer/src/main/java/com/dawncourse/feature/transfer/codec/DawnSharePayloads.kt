package com.dawncourse.feature.transfer.codec

import com.dawncourse.core.domain.availability.AvailabilityInterval
import com.dawncourse.core.domain.availability.AvailabilityProfile
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.ScheduleSnapshot
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.usecase.effectiveTeachingWeekCount
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.time.Instant
import java.time.LocalTime

object DawnSharePayloads {
    /** 从同一课表快照选字段，跨设备引用由包内顺序分配。 */
    fun timetable(
        type: DawnShareType,
        snapshot: ScheduleSnapshot,
        schoolName: String,
        selectedCourseIds: Set<Long> = emptySet(),
        hideTeacher: Boolean = false,
        hideLocation: Boolean = false,
    ): JsonObject {
        require(type != DawnShareType.AVAILABILITY)
        val policy = snapshot.policy
        val ownedCourses = snapshot.ownedCourses()
        val school = JsonObject().apply {
            addProperty("name", schoolName)
            addProperty("timezone", snapshot.effectiveZoneId.id)
        }
        val weeks = if (type == DawnShareType.SCHOOL_CONFIG) snapshot.semester.weekCount
        else snapshot.semester.effectiveTeachingWeekCount(ownedCourses)
        val output = JsonObject().apply {
            add("school", school)
            add("semester", semester(snapshot, weeks))
            add("sectionTimes", sections(policy.defaultSectionTimes ?: snapshot.fallbackSectionTimes))
            add("datedSectionTimes", policy.datedSectionTimes.toJson { row ->
                addProperty("firstDate", row.firstDate.toString())
                addProperty("lastDate", row.lastDate.toString())
                add("sectionTimes", sections(row.sectionTimes))
            })
            add("teachingDayOverrides", policy.teachingDayOverrides.toJson { row ->
                addProperty("firstDate", row.firstDate.toString())
                addProperty("lastDate", row.lastDate.toString())
                row.teachingDate?.let { addProperty("teachingDate", it.toString()) }
                addProperty("moveOriginal", row.moveOriginal)
            })
        }
        if (type == DawnShareType.SCHOOL_CONFIG) return output

        val rows = if (type == DawnShareType.SELECTED_COURSES) {
            ownedCourses.filter { it.id in selectedCourseIds }.also { valid(it.size == selectedCourseIds.size && it.isNotEmpty()) }
        } else ownedCourses
        val remap = courseKeys(rows)
        output.add("courses", courses(rows, remap, hideTeacher, hideLocation))
        val activeCopies = policy.teachingDayOverrides.filter {
            !it.moveOriginal && it.firstDate == it.lastDate && it.teachingDate != null && it.teachingDate != it.firstDate
        }.associate { "day-${it.firstDate}" to it.teachingDate }
        val overrides = policy.occurrenceOverrides.filter { row ->
            row.courseId in remap && (row.sourceVariant == null || activeCopies[row.sourceVariant] == row.originalDate)
        }
        output.add("occurrenceOverrides", JsonArray().apply {
            overrides.forEachIndexed { index, row ->
                add(JsonObject().apply {
                    addProperty("key", "o${index + 1}")
                    addProperty("courseKey", remap.getValue(row.courseId))
                    addProperty("originalDate", row.originalDate.toString())
                    addProperty("actualDate", row.actualDate.toString())
                    addProperty("cancelled", row.cancelled)
                    addProperty("additional", row.additional)
                    if (!hideLocation) row.location?.let { addProperty("location", it) }
                    row.startTime?.let { addProperty("startTime", it.toString()) }
                    row.endTime?.let { addProperty("endTime", it.toString()) }
                    row.sourceVariant?.let { addProperty("sourceVariant", it) }
                })
            }
        })
        return output
    }

    /** v2 仅携带建学期所需的基准与所选课程，按日期生效的规则不参与封包。 */
    fun coursesOnly(
        snapshot: ScheduleSnapshot,
        selectedCourseIds: Set<Long>,
        hideTeacher: Boolean = false,
        hideLocation: Boolean = false,
    ): JsonObject {
        val owned = snapshot.ownedCourses()
        val rows = owned.filter { it.id in selectedCourseIds }
        valid(rows.isNotEmpty() && rows.size == selectedCourseIds.size)
        return JsonObject().apply {
            add("semester", semester(snapshot, snapshot.semester.effectiveTeachingWeekCount(rows)))
            add("courses", courses(rows, courseKeys(rows), hideTeacher, hideLocation))
        }
    }

    private fun ScheduleSnapshot.ownedCourses() = courses.filter { it.semesterId == scope.semesterId }

    private fun semester(snapshot: ScheduleSnapshot, weeks: Int) = JsonObject().apply {
        addProperty("name", snapshot.semester.name)
        val first = Instant.ofEpochMilli(snapshot.semester.startDate).atZone(snapshot.effectiveZoneId).toLocalDate()
        addProperty("startDate", first.toString())
        addProperty("weekCount", weeks)
    }

    private fun courseKeys(rows: List<Course>): Map<Long, String> =
        rows.mapIndexed { index, course -> course.id to "c${index + 1}" }.toMap().also { valid(it.size == rows.size) }

    private fun courses(rows: List<Course>, keys: Map<Long, String>, hideTeacher: Boolean, hideLocation: Boolean) =
        rows.toJson { row ->
            addProperty("key", keys.getValue(row.id))
            addProperty("name", row.name)
            addProperty("teacher", if (hideTeacher) "" else row.teacher)
            addProperty("location", if (hideLocation) "" else row.location)
            addProperty("dayOfWeek", row.dayOfWeek)
            addProperty("startSection", row.startSection)
            addProperty("duration", row.duration)
            addProperty("startWeek", row.startWeek)
            addProperty("endWeek", row.endWeek)
            addProperty("weekType", row.weekType)
            addProperty("color", row.color)
        }

    fun availability(profile: AvailabilityProfile): JsonObject = JsonObject().apply {
        addProperty("startAt", profile.coverage.start.toString())
        addProperty("endAt", profile.coverage.end.toString())
        addProperty("expiresAt", profile.expiresAt.toString())
        val comparable = AvailabilityProfile(profile.coverage, profile.busy + profile.personalUnavailable, profile.unknown,
            profile.expiresAt)
        add("busy", comparable.busy.toJson { range -> putInterval(range) })
        add("unknown", comparable.unknown.toJson { range -> putInterval(range) })
    }

    fun readAvailability(share: VerifiedDawnShare): AvailabilityProfile {
        require(share.type == DawnShareType.AVAILABILITY)
        val data = share.payload()
        return AvailabilityProfile(data.interval(), data.objects("busy", 12_000).map { it.interval() },
            data.objects("unknown", 12_000).map { it.interval() }, data.instant("expiresAt"))
    }

    private fun sections(times: List<SectionTime>): JsonArray = JsonArray().apply {
        times.forEachIndexed { index, row ->
            add(JsonObject().apply {
                addProperty("section", index + 1)
                addProperty("startTime", normalizeSection(row.startTime))
                addProperty("endTime", if (row.endTime == "24:00") row.endTime else normalizeSection(row.endTime))
            })
        }
    }

    private fun normalizeSection(value: String): String {
        val parts = value.split(':')
        valid(parts.size == 2)
        val hour = parts[0].toIntOrNull() ?: fail(DawnShareError.INVALID)
        val minute = parts[1].toIntOrNull() ?: fail(DawnShareError.INVALID)
        valid(hour in 0..23 && minute in 0..59)
        return LocalTime.of(hour, minute).toString()
    }

    private fun JsonObject.putInterval(interval: AvailabilityInterval) {
        addProperty("startAt", interval.start.toString())
        addProperty("endAt", interval.end.toString())
    }

    private fun JsonObject.interval(): AvailabilityInterval = AvailabilityInterval(instant("startAt"), instant("endAt"))
}

private fun <T> Iterable<T>.toJson(put: JsonObject.(T) -> Unit): JsonArray = JsonArray().apply {
    this@toJson.forEach { value -> add(JsonObject().apply { put(value) }) }
}
