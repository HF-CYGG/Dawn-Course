package com.dawncourse.feature.timetable.notification

import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.CourseOccurrenceId
import com.dawncourse.core.domain.model.TriggerKind
import com.dawncourse.core.domain.usecase.GenerateDailyDesiredTriggersUseCase
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 同日两条课次应分配独立系统键，发送时根据移课后的时间和教室重新核实。 */
class ActualOccurrenceSchedulingTest {
    private val date = LocalDate.parse("2026-12-14")
    private val course = Course(id = 10, name = "线性代数", dayOfWeek = 1, startSection = 1, duration = 1, startWeek = 1, endWeek = 1)
    private val now = Instant.parse("2026-12-14T09:10:00Z")
    private val generate = GenerateDailyDesiredTriggersUseCase()
    private val settings = AppSettings(enableClassReminder = true, enableAutoMute = true)
    private val regular = occurrence(null, "08:00", "08:45")
    private val replacement = occurrence("extra-1", "09:00", "09:45")

    @Test
    fun `补静音对应补课自己的 UNMUTE 键且保留已持有责任`() {
        val occurrences = listOf(regular, replacement)
        val generated = generate(2, Instant.MIN, occurrences, settings)
        val scheduled = generated.filter { it.key.kind == TriggerKind.UNMUTE }
        assertEquals(2, scheduled.map { it.key }.distinct().size)
        val result = MissedMuteCatchUpPolicy.find(generate, 2, now, occurrences, settings, emptySet()).single()
        val replacementKey = scheduled.single { it.triggerAt == replacement.endAt }.key
        assertEquals(replacementKey.copy(kind = TriggerKind.MUTE), result.muteKey)
        assertTrue(MissedMuteCatchUpPolicy.find(generate, 2, now, occurrences, settings, setOf(replacementKey)).isEmpty())
    }

    @Test
    fun `状态和提醒按变更后的时间和地点判定`() {
        assertFalse(TriggerOccurrencePolicy.isInCourseWindow(regular, now))
        assertTrue(TriggerOccurrencePolicy.isInCourseWindow(replacement, now))
        assertFalse(TriggerOccurrencePolicy.isInReminderWindow(replacement, now, 10, 0))
        assertTrue(TriggerOccurrencePolicy.isInReminderWindow(replacement, now, 10, 15))
        val plan = PersistentNotificationPlanResolver.resolveActual(now, ZoneOffset.UTC, listOf(regular, replacement))
        assertEquals("教室 302", plan.currentCourses.single().course.location)
        assertEquals(replacement.endAt, plan.nextRefreshAt)
    }

    private fun occurrence(variant: String?, start: String, end: String): CourseOccurrence =
        CourseOccurrence(
            CourseOccurrenceId(course.id, date, variant), course, date, date, 1, "教室 302",
            Instant.parse("${date}T$start:00Z"), Instant.parse("${date}T$end:00Z"),
        )
}
