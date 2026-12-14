package com.dawncourse.feature.timetable.notification

import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.TriggerKey
import com.dawncourse.core.domain.repository.CourseCalendarRepository
import com.dawncourse.core.domain.usecase.GenerateDailyDesiredTriggersUseCase
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject

/** 在活动范围门内，按排程所用的实际日期和课次键重新核实待投递的触发器。 */
class ActualTriggerOccurrenceResolver @Inject constructor(
    private val calendar: CourseCalendarRepository,
    private val generateTriggers: GenerateDailyDesiredTriggersUseCase,
) {
    suspend fun find(
        key: TriggerKey,
        semesterId: Long,
        zone: ZoneId,
        settings: AppSettings,
    ): CourseOccurrence? = calendar.readOccurrences(
        semesterId, key.occurrenceDate, key.occurrenceDate, zone, settings.sectionTimes,
    ).getOrThrow().firstOrNull { occurrence ->
        occurrence.id.courseId == key.courseId &&
            // 成功投递的触发点现在可能已经过去，课次身份与真实可投递窗口分开复核。
            generateTriggers(key.profileId, Instant.MIN, listOf(occurrence), settings).any { it.key == key }
    }
}
