package com.dawncourse.feature.settings

import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.usecase.GenerateIcsUseCase
import java.time.LocalDate
import java.time.ZoneId
import java.util.TimeZone
import org.junit.Assert.assertTrue
import org.junit.Test

/** 常规课表导出也须以设备时区解释本地作息。 */
class CalendarExportPolicyTest {
    @Test
    fun emptyPolicyUsesTheDeviceZoneInsteadOfShanghai() {
        val previousZone = TimeZone.getDefault()
        try {
            val zone = ZoneId.of("America/Los_Angeles")
            TimeZone.setDefault(TimeZone.getTimeZone(zone))
            val monday = LocalDate.of(2026, 9, 7)
            val semester = Semester(50, 3, "合成学期", monday.atStartOfDay(zone).toInstant().toEpochMilli(), 1)
            val course = Course(semesterId = 50, name = "合成课", dayOfWeek = 1, startSection = 1,
                duration = 1, startWeek = 1, endWeek = 1)
            val ics = GenerateIcsUseCase().exportForDeviceCalendar(
                listOf(course), semester, listOf(SectionTime("08:15", "09:00")), CourseCalendarPolicy(),
            )
            assertTrue(ics.contains("DTSTART:20260907T151500Z"))
            assertTrue(ics.contains("DTEND:20260907T160000Z"))
        } finally {
            TimeZone.setDefault(previousZone)
        }
    }
}
