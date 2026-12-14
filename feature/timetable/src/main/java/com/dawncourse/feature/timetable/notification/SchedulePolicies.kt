package com.dawncourse.feature.timetable.notification

import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.TriggerKey
import com.dawncourse.core.domain.model.TriggerKind
import com.dawncourse.core.domain.usecase.GenerateDailyDesiredTriggersUseCase
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** 课程 Alarm 的滚动窗口；每日与触发后续排都使用同一值。 */
object ScheduleHorizonPolicy {
    const val DAY_COUNT = 7
}

/** 冷启动时需要立即补投的静音 occurrence。 */
data class MissedMuteCatchUp(
    val muteKey: TriggerKey,
    val recoveryAt: Instant,
)

/** 只补仍位于 `[start, end)` 且尚未建立 UNMUTE 责任的课程。 */
object MissedMuteCatchUpPolicy {
    /** 补投沿用真实课次的 UNMUTE 身份，保留已持久化的恢复责任。 */
    internal fun find(
        generateDesired: GenerateDailyDesiredTriggersUseCase,
        profileId: Long,
        now: Instant,
        occurrences: List<CourseOccurrence>,
        settings: AppSettings,
        protectedUnmuteKeys: Set<TriggerKey>,
    ): List<MissedMuteCatchUp> {
        if (!settings.enableAutoMute) return emptyList()
        return runningUnmuteTimes(generateDesired, profileId, now, occurrences, settings)
            .filterKeys { it !in protectedUnmuteKeys }
            .map { (key, end) -> MissedMuteCatchUp(key.copy(kind = TriggerKind.MUTE), end) }
    }

    /** 已持有的会话即使关闭自动静音，也需要按实际课次更新安全恢复时间。 */
    internal fun runningUnmuteTimes(
        generateDesired: GenerateDailyDesiredTriggersUseCase,
        profileId: Long,
        now: Instant,
        occurrences: List<CourseOccurrence>,
        settings: AppSettings,
    ): Map<TriggerKey, Instant> {
        val running = occurrences.filter { TriggerOccurrencePolicy.isInCourseWindow(it, now) }
        return generateDesired(
            profileId, now, running, settings.copy(enableClassReminder = false, enableAutoMute = true),
        ).filter { it.key.kind == TriggerKind.UNMUTE }.associate { it.key to it.triggerAt }
    }

    fun find(
        enabled: Boolean,
        profileId: Long,
        now: Instant,
        zoneId: ZoneId,
        semesterStartDateMillis: Long,
        semesterWeekCount: Int,
        courses: List<Course>,
        sectionTimes: List<SectionTime>,
        protectedUnmuteKeys: Set<TriggerKey>,
    ): List<MissedMuteCatchUp> {
        if (!enabled || profileId <= TriggerKey.LEGACY_PROFILE_ID || semesterWeekCount <= 0) {
            return emptyList()
        }
        val today = now.atZone(zoneId).toLocalDate()
        val semesterStartDate = Instant.ofEpochMilli(semesterStartDateMillis)
            .atZone(zoneId)
            .toLocalDate()
        return listOf(today.minusDays(1), today).flatMap { occurrenceDate ->
            val week = Math.floorDiv(
                ChronoUnit.DAYS.between(semesterStartDate, occurrenceDate),
                7L,
            ).toInt() + 1
            if (week !in 1..semesterWeekCount) return@flatMap emptyList()
            courses.mapNotNull { course ->
                if (!TriggerOccurrencePolicy.isInCourseWindow(
                        course = course,
                        occurrenceDate = occurrenceDate,
                        currentWeek = week,
                        now = now,
                        zoneId = zoneId,
                        sectionTimes = sectionTimes,
                    )
                ) return@mapNotNull null
                val unmuteKey = TriggerKey(
                    profileId = profileId,
                    courseId = course.id,
                    occurrenceDate = occurrenceDate,
                    kind = TriggerKind.UNMUTE,
                )
                if (unmuteKey in protectedUnmuteKeys) return@mapNotNull null
                val recoveryAt = TriggerOccurrencePolicy.courseEndAt(
                    course = course,
                    occurrenceDate = occurrenceDate,
                    zoneId = zoneId,
                    sectionTimes = sectionTimes,
                ) ?: return@mapNotNull null
                MissedMuteCatchUp(
                    muteKey = unmuteKey.copy(kind = TriggerKind.MUTE),
                    recoveryAt = recoveryAt,
                )
            }
        }.distinctBy { catchUp -> catchUp.muteKey }
            .sortedWith(compareBy({ it.recoveryAt }, { it.muteKey.courseId }))
    }
}
