package com.dawncourse.core.data.repository

import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.ImportApplyMode
import org.junit.Assert.assertEquals
import org.junit.Test

/** 导入收敛精确副本，同名同时间异师异地仍分别预览。 */
class ImportCommitResultCountingTest {
    @Test
    fun onlyExactDuplicatesAreCollapsed() {
        val original = Course(name = "线性代数", teacher = "王", location = "A101",
            dayOfWeek = 1, startSection = 1, duration = 2, startWeek = 1, endWeek = 16)
        val other = original.copy(teacher = "李", location = "B202")
        val changes = planImportCourses(
            emptyList(), listOf(original, original, other).asImportCandidates(1),
            ImportApplyMode.MERGE, emptySet(),
        )
        assertEquals(listOf(original, other), changes.map { it.after })
    }
}
