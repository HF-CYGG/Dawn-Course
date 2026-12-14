package com.dawncourse.core.domain.usecase

import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.CourseOccurrenceId
import com.dawncourse.core.domain.model.DesiredTrigger
import com.dawncourse.core.domain.model.TriggerKey
import com.dawncourse.core.domain.model.TriggerKind
import com.dawncourse.core.domain.model.TriggerOrdering
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import javax.inject.Inject

/** 将已确定时刻的课次生成为系统触发器。 */
class GenerateDailyDesiredTriggersUseCase @Inject constructor() {

    /** 兼容仅持有周次与基础作息的旧调用方。 */
    operator fun invoke(
        profileId: Long,
        date: LocalDate,
        now: Instant,
        zoneId: ZoneId,
        currentWeek: Int,
        courses: List<Course>,
        settings: AppSettings,
    ): List<DesiredTrigger> {
        if (currentWeek <= 0) return emptyList()
        val occurrences = courses.filter { it.dayOfWeek == date.dayOfWeek.value && it.occursInWeek(currentWeek) }
            .map { course ->
                val (start, end) = course.resolveTime(date, zoneId, settings.sectionTimes)
                CourseOccurrence(
                    CourseOccurrenceId(course.id, date), course, date, date,
                    currentWeek, course.location, start, end,
                )
            }
        return invoke(profileId, now, occurrences, settings)
    }

    /** 提醒、静音和恢复共用解析结果；缺任一起止时间时三者都不生成。 */
    operator fun invoke(
        profileId: Long,
        now: Instant,
        occurrences: List<CourseOccurrence>,
        settings: AppSettings,
    ): List<DesiredTrigger> {
        if (profileId <= TriggerKey.LEGACY_PROFILE_ID) return emptyList()
        return buildList {
            occurrences.forEach { occurrence ->
                val start = occurrence.startAt ?: return@forEach
                val end = occurrence.endAt ?: return@forEach
                if (occurrence.course.id <= 0) return@forEach
                val variant = if (occurrence.id.variant != null || occurrence.id.originalDate != occurrence.actualDate) {
                    UUID.nameUUIDFromBytes(occurrence.id.stableKey.toByteArray(Charsets.UTF_8)).toString().replace("-", "")
                } else {
                    null
                }
                fun addIfFuture(kind: TriggerKind, at: Instant) {
                    if (at > now) {
                        add(DesiredTrigger(TriggerKey(profileId, occurrence.course.id, occurrence.actualDate, kind, variant), at))
                    }
                }
                if (settings.enableClassReminder) {
                    addIfFuture(TriggerKind.REMINDER, start.minusSeconds(settings.reminderMinutes.coerceAtLeast(0) * 60L))
                }
                if (settings.enableAutoMute) {
                    addIfFuture(TriggerKind.MUTE, start)
                    addIfFuture(TriggerKind.UNMUTE, end)
                }
            }
        }.sortedWith(TriggerOrdering.desiredComparator)
    }
}
