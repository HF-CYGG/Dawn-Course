package com.dawncourse.feature.timetable

import com.dawncourse.core.domain.repository.CourseRepository
import com.dawncourse.core.domain.model.Course
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.runBlocking

/** 文件说明：编辑保存只有原子提交成功时才能结束页面。 */
class CourseEditorCompletionPolicyTest {

    @Test
    fun `仅原子保存成功允许关闭编辑页`() {
        assertTrue(shouldCompleteCourseSave(CourseRepository.AtomicSaveResult.Success))
        assertFalse(
            shouldCompleteCourseSave(
                CourseRepository.AtomicSaveResult.Rejected("活动课表已变化"),
            ),
        )
    }

    @Test
    fun `小组件广播异常不阻断已提交课程的成功回调`() = runBlocking {
        var completed = false

        completeSuccessfulCourseSave(
            triggerWidgetUpdate = { throw IllegalStateException("framework") },
            onSaved = { completed = true },
        )

        assertTrue(completed)
    }

    @Test
    fun `简称失败后重试保留实际拆分回执和清空意图`() = runBlocking {
        val original = Course(1, name = "课程", dayOfWeek = 1, startSection = 1, duration = 2, startWeek = 1, endWeek = 4)
        val persisted = listOf(original.copy(id = 2, endWeek = 1), original.copy(id = 3, startWeek = 3))
        val receipt = CourseRepository.SavedCourseEdit(1, "原课表", original, persisted)
        val pending = CommittedCourseShortName(receipt, "")
        val calls = mutableListOf<Pair<CourseRepository.SavedCourseEdit, String>>()
        val write: suspend (CourseRepository.SavedCourseEdit, String) -> Unit = { target, name ->
            calls += target to name
            if (calls.size == 1) throw java.io.IOException("第一次写入失败")
        }

        assertFalse(pending.tryWrite(write))
        assertTrue(pending.tryWrite(write))
        assertEquals(listOf(receipt to "", receipt to ""), calls)
    }

    @Test
    fun `普通保存按学期和课程名校验而简称重试可继续`() {
        assertFalse(canSubmitCourseEditor("有课程名", hasValidSemester = false, saving = false, shortNameRetryRequired = false))
        assertFalse(canSubmitCourseEditor(" ", hasValidSemester = true, saving = false, shortNameRetryRequired = false))
        assertTrue(canSubmitCourseEditor("有课程名", hasValidSemester = true, saving = false, shortNameRetryRequired = false))
        assertFalse(
            canSubmitCourseEditor(
                "有课程名",
                hasValidSemester = true,
                saving = false,
                shortNameRetryRequired = false,
                hasNonEmptyWeeks = false,
            ),
        )
        assertTrue(canSubmitCourseEditor("", hasValidSemester = false, saving = false, shortNameRetryRequired = true))
        assertFalse(canSubmitCourseEditor("", hasValidSemester = false, saving = true, shortNameRetryRequired = true))
    }
}
