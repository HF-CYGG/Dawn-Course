package com.dawncourse.feature.timetable

import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseOccurrenceOverride
import com.dawncourse.core.domain.repository.CourseRepository
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TimetableDeleteUndoTest {
    private val scope = CourseAdjustmentScope(1, 2, "profile-a")

    @Test
    fun olderPromptClaimsOnlyItsOwnCoursesAndCalendarRulesOnce() {
        val undo = TimetableDeleteUndo()
        undo.updateScope(scope)
        val origin = requireNotNull(undo.activeScope)
        val first = snapshot(courseId = 11)
        val second = snapshot(courseId = 12)
        val firstBatch = requireNotNull(undo.record(origin, first))
        val secondBatch = requireNotNull(undo.record(origin, second))

        assertEquals(listOf(firstBatch, secondBatch), undo.batches.value)
        assertSame(first, undo.take(firstBatch))
        assertEquals(listOf(secondBatch), undo.batches.value)
        assertNull(undo.take(firstBatch))
        assertSame(second, undo.take(secondBatch))
    }

    @Test
    fun switchingAnyPartOfScopeInvalidatesOldPromptsAndInFlightDeleteResults() {
        val replacements = listOf(
            scope.copy(profileId = 3),
            scope.copy(semesterId = 4),
            scope.copy(profileUuid = "profile-replaced"),
            null,
        )
        for (replacement in replacements) {
            val undo = TimetableDeleteUndo()
            undo.updateScope(scope)
            val origin = requireNotNull(undo.activeScope)
            val snapshot = snapshot(courseId = 11)
            val oldBatch = requireNotNull(undo.record(origin, snapshot))

            undo.updateScope(replacement)
            assertTrue(undo.batches.value.isEmpty())
            assertNull(undo.take(oldBatch))
            undo.updateScope(scope)
            assertNull(undo.take(oldBatch))
            assertNull(undo.record(origin, snapshot))
        }
    }

    private fun snapshot(courseId: Long) = CourseRepository.DeletedCoursesSnapshot(
        courses = listOf(
            Course(
                id = courseId,
                semesterId = scope.semesterId,
                name = "测试课程",
                dayOfWeek = 1,
                startSection = 1,
                duration = 1,
                startWeek = 1,
                endWeek = 1,
            ),
        ),
        occurrenceOverrides = listOf(
            CourseOccurrenceOverride("rule-$courseId", courseId, LocalDate.of(2026, 12, 14), cancelled = true),
        ),
        profileUuid = scope.profileUuid,
    )
}
