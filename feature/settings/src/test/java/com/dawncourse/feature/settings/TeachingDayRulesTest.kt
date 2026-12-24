package com.dawncourse.feature.settings

import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrenceOverride
import com.dawncourse.core.domain.model.DatedSectionTimes
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.model.TeachingDayOverride
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** 验证设置字段映射和跨入口更新时的合并语义。 */
class TeachingDayRulesTest {
    private val monday = LocalDate.of(2026, 12, 14)
    private val tuesday = monday.plusDays(1)
    private val saturday = monday.plusDays(5)

    @Test
    fun buildsSingleDayIntervalAndApplyRulesFromTheirOwnFields() {
        val draft = TeachingDayRuleEdit(TeachingDayRuleKind.APPLY, saturday, tuesday, monday, moveOriginal = true)
        assertEquals(TeachingDayOverride(saturday, teachingDate = monday, moveOriginal = true), draft.toRule())
        assertEquals(TeachingDayOverride(saturday, teachingDate = monday), draft.copy(moveOriginal = false).toRule())
        assertNull(draft.copy(teachingDate = null).toRule())
        assertEquals(TeachingDayOverride(saturday), draft.copy(kind = TeachingDayRuleKind.SINGLE_CANCEL).toRule())
        assertEquals(
            TeachingDayOverride(monday, tuesday),
            draft.copy(kind = TeachingDayRuleKind.RANGE_CANCEL, firstDate = monday).toRule(),
        )
    }

    @Test
    fun validatesMissingAndReversedDatesOverlapAndDuplicateMoves() {
        val moved = TeachingDayOverride(saturday, teachingDate = monday, moveOriginal = true)
        val stopped = TeachingDayOverride(monday, tuesday)
        assertNotNull(teachingDayRuleError(null, emptyList()))
        assertNotNull(teachingDayRuleError(TeachingDayOverride(tuesday, monday), emptyList()))
        assertNotNull(teachingDayRuleError(TeachingDayOverride(tuesday), listOf(stopped)))
        assertNotNull(teachingDayRuleError(TeachingDayOverride(saturday, teachingDate = saturday), emptyList()))
        assertNotNull(teachingDayRuleError(moved.copy(firstDate = tuesday, lastDate = tuesday), listOf(moved)))
        val copied = moved.copy(firstDate = tuesday, lastDate = tuesday, moveOriginal = false)
        assertNull(teachingDayRuleError(copied, listOf(moved)))
    }

    @Test
    fun singleRuleEditAndRemoveKeepConcurrentNonOverlappingRulesAndOtherPolicyFields() {
        val stopped = TeachingDayOverride(monday, note = "原备注")
        val addedConcurrently = TeachingDayOverride(saturday)
        val latest = CourseCalendarPolicy(
            defaultSectionTimes = listOf(SectionTime("08:00", "08:45")),
            datedSectionTimes = listOf(DatedSectionTimes(saturday, saturday, listOf(SectionTime("09:00", "09:45")))),
            teachingDayOverrides = listOf(stopped, addedConcurrently),
            occurrenceOverrides = listOf(CourseOccurrenceOverride("move-one", 5L, tuesday, actualDate = saturday)),
        )
        val edited = stopped.copy(note = "新备注")
        val changed = latest.changeTeachingDayRule(stopped, edited)
        assertEquals(latest.copy(teachingDayOverrides = listOf(edited, addedConcurrently)), changed)
        assertThrows(TeachingDayRulesChanged::class.java) {
            changed.changeTeachingDayRule(stopped, null)
        }
        assertEquals(latest.copy(teachingDayOverrides = listOf(addedConcurrently)), changed.changeTeachingDayRule(edited, null))
    }

    @Test
    fun undoRejectsNewOverlapAndCanRetryWithoutOverwritingLatestRule() {
        val removed = TeachingDayOverride(monday, tuesday, note = "假期")
        val empty = CourseCalendarPolicy()
        val concurrent = TeachingDayOverride(tuesday, note = "后来追加")
        val latest = empty.changeTeachingDayRule(null, concurrent)
        assertThrows(TeachingDayRuleConflict::class.java) { latest.changeTeachingDayRule(null, removed, restoring = true) }
        assertEquals(listOf(concurrent), latest.teachingDayOverrides)
        val newest = latest.changeTeachingDayRule(concurrent, TeachingDayOverride(saturday))
        assertEquals(listOf(removed, TeachingDayOverride(saturday)),
            newest.changeTeachingDayRule(null, removed, restoring = true).teachingDayOverrides)
        val legacy = TeachingDayOverride(monday, teachingDate = monday, note = "旧精确日期")
        assertEquals(listOf(legacy), empty.changeTeachingDayRule(null, legacy, restoring = true).teachingDayOverrides)
    }

    @Test
    fun weekdayShortcutUsesEffectiveDatesTeachingWeekWhileExactSourceStaysFixed() {
        val zone = ZoneId.of("Asia/Shanghai")
        val wednesday = monday.plusDays(2)
        val target = SettingsCalendarTarget(
            7L, "profile-uuid", Semester(5L, 7L, "秋季", wednesday.atStartOfDay(zone).toInstant().toEpochMilli(), 2),
            CourseCalendarPolicy(timeZoneId = zone.id), generation = "original",
        )
        val deviceZone = ZoneId.of("America/Los_Angeles")
        val shortcut = TeachingDayRuleEdit(TeachingDayRuleKind.APPLY, saturday, note = "补课", weekday = DayOfWeek.TUESDAY)
        assertEquals(TeachingDayOverride(saturday, teachingDate = tuesday.plusWeeks(1), note = "补课") to zone,
            shortcut.resolve(target, deviceZone))
        assertEquals(tuesday.plusWeeks(2),
            shortcut.changeFirstDate(saturday.plusWeeks(1)).resolve(target, deviceZone).first?.teachingDate)
        assertNull(shortcut.changeFirstDate(monday).resolve(target, deviceZone).first)
        val exact = TeachingDayOverride(saturday, teachingDate = tuesday, moveOriginal = true, note = "保留")
        assertEquals(exact to zone, exact.editorFields().resolve(target, deviceZone))
        val range = TeachingDayRuleEdit(TeachingDayRuleKind.RANGE_CANCEL, monday, tuesday).changeFirstDate(saturday)
        val single = requireNotNull(range.toRule())
        assertEquals(TeachingDayOverride(saturday), single)
        assertEquals(TeachingDayRuleKind.SINGLE_CANCEL, single.editorFields().kind)
    }

    @Test
    fun undoKeepsOnlyTheRemainingTimeAfterRotationAndExpiresWithTheOriginalVisitOrScope() {
        val zone = ZoneId.of("Asia/Shanghai")
        val visit = 8L
        val original = SettingsCalendarTarget(
            7L, "profile-uuid", Semester(5L, 7L, "秋季", 1L), CourseCalendarPolicy(timeZoneId = zone.id),
            generation = "original",
        )
        val removed = TeachingDayOverride(saturday, note = "会议")
        val undo = TeachingDayUndo(visit, original, removed, zone, deadlineMillis = 4_000L)
        val afterRotation = original.copy(policy = original.policy.copy(defaultSectionTimes = listOf(SectionTime("08:00", "09:00"))))
        assertEquals(2_900L, undo.remainingForVisit(visit, afterRotation, zone, nowMillis = 1_100L))
        assertEquals(0L, undo.remainingForVisit(visit, afterRotation, zone, nowMillis = 4_000L))
        assertEquals(0L, undo.remainingForVisit(visit + 1, afterRotation, zone, nowMillis = 1_100L))
        assertEquals(0L, undo.remainingForVisit(visit, afterRotation.copy(generation = "reopened"), zone, nowMillis = 1_100L))
        val otherSemester = afterRotation.copy(semester = original.semester.copy(id = 6L))
        assertEquals(0L, undo.remainingForVisit(visit, otherSemester, zone, nowMillis = 1_100L))
        val newWeeks = afterRotation.copy(semester = original.semester.copy(weekCount = 5))
        assertEquals(0L, undo.remainingForVisit(visit, newWeeks, zone, nowMillis = 1_100L))
        val newZone = afterRotation.copy(policy = afterRotation.policy.copy(timeZoneId = "Asia/Tokyo"))
        assertEquals(0L, undo.remainingForVisit(visit, newZone, zone, nowMillis = 1_100L))
        val retry = undo.copy(presentation = 1)
        assertEquals(900L, retry.remainingForVisit(visit, afterRotation, zone, nowMillis = 3_100L))
        assertEquals(removed, retry.removed)
    }
}
