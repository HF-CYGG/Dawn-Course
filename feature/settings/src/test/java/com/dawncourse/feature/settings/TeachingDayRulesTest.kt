package com.dawncourse.feature.settings

import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrenceOverride
import com.dawncourse.core.domain.model.DatedSectionTimes
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.TeachingDayOverride
import java.time.LocalDate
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
    fun removalKeepsLatestTimesAndOccurrenceOverridesAndRejectsStaleWholeDayRules() {
        val stopped = TeachingDayOverride(monday)
        val latest = CourseCalendarPolicy(
            defaultSectionTimes = listOf(SectionTime("08:00", "08:45")),
            datedSectionTimes = listOf(DatedSectionTimes(saturday, saturday, listOf(SectionTime("09:00", "09:45")))),
            teachingDayOverrides = listOf(stopped),
            occurrenceOverrides = listOf(CourseOccurrenceOverride("move-one", 5L, tuesday, actualDate = saturday)),
        )
        val removed = latest.replaceTeachingDayRules(listOf(stopped), emptyList())
        assertEquals(latest.copy(teachingDayOverrides = emptyList()), removed)
        assertThrows(TeachingDayRulesChanged::class.java) {
            latest.replaceTeachingDayRules(expected = emptyList(), replacement = listOf(TeachingDayOverride(tuesday)))
        }
    }
}
