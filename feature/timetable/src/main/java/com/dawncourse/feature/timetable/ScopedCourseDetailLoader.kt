package com.dawncourse.feature.timetable

import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.repository.CourseCalendarRepository
import com.dawncourse.core.domain.repository.SettingsRepository
import com.dawncourse.core.domain.repository.TimetableProfileRepository
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.flow.first

/** 解析外部提供的只读课次详情范围，无需更改活动课表。 */
class ScopedCourseDetailLoader @Inject constructor(
    private val profiles: TimetableProfileRepository,
    private val settings: SettingsRepository,
    private val calendar: CourseCalendarRepository,
) {
    suspend fun load(
        profileId: Long,
        semesterId: Long,
        courseId: Long,
        originalDate: LocalDate,
        actualDate: LocalDate,
        variant: String?,
    ): CourseOccurrence? {
        if (profiles.observeSemesters(profileId).first().none { it.id == semesterId }) return null
        return calendar.readOccurrences(
            semesterId, actualDate, actualDate, ZoneId.systemDefault(), settings.settings.first().sectionTimes,
            protectedCourseIds = setOf(courseId),
        ).getOrThrow().firstOrNull {
            it.id.courseId == courseId && it.id.originalDate == originalDate && it.id.variant == variant
        }
    }
}
