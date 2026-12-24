package com.dawncourse.feature.timetable

import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.repository.CourseRepository
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 调课提交只在事务真正成功后才允许关闭当前编辑面板。 */
class CourseRescheduleCompletionPolicyTest {

    @Test
    fun `保存成功才允许关闭调课面板`() {
        val course = Course(1, name = "课程", dayOfWeek = 1, startSection = 1, duration = 1, startWeek = 1, endWeek = 1)
        val saved = CourseRepository.SavedCourseEdit(1, "课表", course, listOf(course.copy(dayOfWeek = 2)))
        assertTrue(shouldCloseReschedulePanel(CourseRepository.ScopedEditResult.Saved(saved)))
    }

    @Test
    fun `范围拒绝时必须保留调课面板`() {
        assertFalse(
            shouldCloseReschedulePanel(
                CourseRepository.ScopedEditResult.Rejected("活动课表已变化，请刷新后重试"),
            )
        )
    }

    @Test
    fun `需要确认最新重叠时保留调课面板`() {
        val overlap = Course(2, name = "并发新增", dayOfWeek = 1, startSection = 1, duration = 1, startWeek = 1, endWeek = 1)
        assertFalse(shouldCloseReschedulePanel(CourseRepository.ScopedEditResult.ConflictsChanged(listOf(overlap))))
    }

    @Test
    fun `课程冲突数据未加载时禁止提交`() {
        assertFalse(canConfirmReschedule(RescheduleUiState(conflictDataReady = false)))
        assertTrue(canConfirmReschedule(RescheduleUiState(conflictDataReady = true)))
        assertFalse(canConfirmReschedule(RescheduleUiState(conflictDataReady = true, scopeInvalidated = true)))
        assertFalse(canConfirmReschedule(RescheduleUiState(conflictDataReady = true, saving = true)))
    }
}
