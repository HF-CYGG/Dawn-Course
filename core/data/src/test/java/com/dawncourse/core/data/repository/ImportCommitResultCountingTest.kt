package com.dawncourse.core.data.repository

import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.ImportApplyMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    @Test
    fun plainImportReusesColoredExactCopiesAndConfirmedTeacherCopies() {
        val incoming = Course(name = "合成课程", teacher = "甲", location = "J3-413",
            dayOfWeek = 1, startSection = 1, duration = 2, startWeek = 1, endWeek = 16)
        val first = incoming.copy(id = 4, color = "#112233")
        val second = first.copy(id = 5, color = "#445566")
        val enriched = second.copy(teacher = "甲 教学班:01 考核方式:考试")

        for (mode in ImportApplyMode.entries) {
            assertTrue(planImportCourses(listOf(first, second), listOf(incoming), mode, emptySet()).isEmpty())
            assertTrue(planImportCourses(listOf(first, enriched), listOf(incoming), mode, emptySet()).isEmpty())
        }
        val otherClass = incoming.copy(teacher = "甲 教学班:02 考核方式:考试")
        val conflict = planImportCourses(listOf(first, enriched), listOf(otherClass), ImportApplyMode.MERGE, emptySet())
        assertEquals(otherClass, conflict.single().after)
    }

    @Test
    fun aliasMatchingRequiresAnUnambiguousGroupAndPreservesProtectedRows() {
        val original = Course(id = 4, name = "合成课程", teacher = "甲", location = "本部 J3-413",
            dayOfWeek = 1, startSection = 1, duration = 2, startWeek = 1, endWeek = 16)
        val newSpelling = original.copy(id = 0, location = "J3-413", color = "#112233")
        val candidates = listOf(newSpelling).asImportCandidates(1)
        for (mode in ImportApplyMode.entries) {
            assertTrue(planImportCourses(listOf(original), candidates, mode, emptySet()).isEmpty())
            listOf(original.copy(locallyEdited = true), original.copy(note = "我的备注"), original).forEach { row ->
                val protected = if (row == original) setOf(original.id) else emptySet()
                val changes = planImportCourses(listOf(row), candidates, mode, protected)
                assertEquals(newSpelling, changes.single().after)
                assertEquals(null, changes.single().before)
            }
        }

        val labOriginal = Course(
            id = 6,
            name = "单片机应用技术★",
            teacher = "刘敏",
            location = "本部 S1--301传感器与工程测试实验室",
            dayOfWeek = 4,
            startSection = 7,
            duration = 2,
            startWeek = 1,
            endWeek = 16,
        )
        val labWithoutCampus = labOriginal.copy(id = 0, location = "S1--301传感器与工程测试实验室", color = "#6E5849")
        val otherCampusOriginal = labOriginal.copy(id = 7, location = "望江校区 综合教学楼B座301")
        val otherCampusPlain = otherCampusOriginal.copy(id = 0, location = "综合教学楼B座301")
        for (mode in ImportApplyMode.entries) {
            assertTrue(
                planImportCourses(listOf(labOriginal), listOf(labWithoutCampus).asImportCandidates(1), mode, emptySet()).isEmpty(),
            )
            assertTrue(
                planImportCourses(listOf(otherCampusOriginal), listOf(otherCampusPlain).asImportCandidates(1), mode, emptySet()).isEmpty(),
            )
        }
    }
}
