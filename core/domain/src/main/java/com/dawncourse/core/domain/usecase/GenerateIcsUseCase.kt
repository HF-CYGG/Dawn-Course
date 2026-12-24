package com.dawncourse.core.domain.usecase

import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import javax.inject.Inject

/** 统一课次的 iCalendar 导出。 */
class GenerateIcsUseCase @Inject constructor() {
    /** 兼容旧调用签名，常规课保持每门课单个循环事件。 */
    operator fun invoke(courses: List<Course>, semester: Semester, sectionTimes: List<SectionTime>): String =
        withCalendar { stamp ->
            val resolved = resolve(courses, semester, sectionTimes, CourseCalendarPolicy(), TIMEZONE)
            resolved.groupBy { it.course }.forEach { (course, occurrences) ->
                val first = occurrences.first()
                val interval = if (course.weekType == Course.WEEK_TYPE_ALL) 1 else 2
                val identity = if (course.id > 0) course.id else course
                event(first, uid("${semester.id}/$identity"), stamp, interval, occurrences.size)
            }
        }

    /** 导出含日期例外的学期，移动及补课按实际课次落为单独事件。 */
    operator fun invoke(
        courses: List<Course>,
        semester: Semester,
        sectionTimes: List<SectionTime>,
        policy: CourseCalendarPolicy,
        zoneId: ZoneId = TIMEZONE,
    ): String = invoke(resolve(courses, semester, sectionTimes, policy, zoneId), semester.id.toString())

    /** 已查询课次也可直接导出，确保与 UI 与触达消费同一结果。 */
    operator fun invoke(occurrences: List<CourseOccurrence>, scopeId: String): String =
        withCalendar { stamp ->
            occurrences.forEach { occurrence ->
                event(occurrence, uid("$scopeId/${occurrence.id.stableKey}"), stamp)
            }
        }

    private fun resolve(
        courses: List<Course>, semester: Semester, sectionTimes: List<SectionTime>,
        policy: CourseCalendarPolicy, zoneId: ZoneId,
    ): List<CourseOccurrence> {
        val start = Instant.ofEpochMilli(semester.startDate).atZone(policy.resolveZone(zoneId)).toLocalDate()
        val end = start.plusDays(semester.effectiveTeachingWeekCount(courses) * 7L - 1)
        val dates = policy.teachingDayOverrides.filter { it.teachingDate != null }.map { it.firstDate } +
            policy.occurrenceOverrides.map { it.actualDate }
        return ResolveCourseOccurrencesUseCase()(
            semester, courses, minOf(start, dates.minOrNull() ?: start), maxOf(end, dates.maxOrNull() ?: end),
            zoneId, sectionTimes, policy,
        )
    }

    private fun withCalendar(events: StringBuilder.(String) -> Unit): String = buildString {
        line("BEGIN:VCALENDAR")
        line("VERSION:2.0")
        line("PRODID:-//DawnCourse//Timetable//CN")
        line("CALSCALE:GREGORIAN")
        line("METHOD:PUBLISH")
        line("X-WR-CALNAME:DawnCourse")
        events(UTC.format(Instant.now()))
        line("END:VCALENDAR")
    }

    private fun StringBuilder.event(
        occurrence: CourseOccurrence, uid: String, stamp: String, interval: Int = 1, count: Int = 1,
    ) {
        val start = occurrence.startAt ?: return
        val end = occurrence.endAt ?: return
        val course = occurrence.course
        line("BEGIN:VEVENT")
        line("UID:$uid")
        line("DTSTAMP:$stamp")
        line("DTSTART:${UTC.format(start)}")
        line("DTEND:${UTC.format(end)}")
        line("SUMMARY:${escape(course.name)}")
        line("LOCATION:${escape(occurrence.location.ifBlank { "未知地点" })}")
        val description = buildString {
            append("教师：").append(course.teacher.ifBlank { "未知" })
            if (course.note.isNotBlank()) append("\n备注：").append(course.note)
            append("\n节次：第 ${course.startSection} - ${course.startSection + course.duration - 1} 节")
            append("\n周次：第 ${course.startWeek} - ${course.endWeek} 周")
        }
        line("DESCRIPTION:${escape(description)}")
        if (count > 1) line("RRULE:FREQ=WEEKLY;INTERVAL=$interval;COUNT=$count")
        line("END:VEVENT")
    }

    /** 按 UTF-8 八位字节折行，保持中文码点完整。 */
    private fun StringBuilder.line(value: String) {
        var used = 0
        var index = 0
        while (index < value.length) {
            val codePoint = value.codePointAt(index)
            val width = when {
                codePoint <= 0x7F -> 1
                codePoint <= 0x7FF -> 2
                codePoint <= 0xFFFF -> 3
                else -> 4
            }
            if (used + width > 75) {
                append("\r\n ")
                used = 1
            }
            appendCodePoint(codePoint)
            used += width
            index += Character.charCount(codePoint)
        }
        append("\r\n")
    }

    private fun uid(identity: String): String =
        UUID.nameUUIDFromBytes(identity.toByteArray(Charsets.UTF_8)).toString() + "@dawncourse.com"

    private fun escape(value: String): String =
        value.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,")
            .replace("\r\n", "\\n").replace("\r", "\\n").replace("\n", "\\n")

    private companion object {
        val UTC: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'", Locale.ROOT)
            .withZone(ZoneOffset.UTC)
        val TIMEZONE: ZoneId = ZoneId.of("Asia/Shanghai")
    }
}
