package com.dawncourse.feature.import_module

import com.dawncourse.feature.import_module.catalog.applyTeacherLocationRule
import com.dawncourse.feature.import_module.model.ParsedCourse
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportSupportAndRuleTest {
    @Test
    fun syntheticExamplesUseOnlyFixedFields() {
        val table = syntheticImportExample(ImportExampleFormat.TABLE)
        assertTrue(table.startsWith("<table>"))
        assertTrue(table.contains("<td>示例课程甲</td>"))
        assertFalse(table.contains("https://"))
        assertFalse(table.contains("<script"))
        val course = JSONObject(syntheticImportExample(ImportExampleFormat.JSON))
            .getJSONArray("courses").getJSONObject(0)
        assertEquals("示例课程甲", course.getString("name"))
        assertEquals(setOf("name", "teacher", "location", "dayOfWeek", "startSection", "duration", "startWeek", "endWeek"),
            course.keys().asSequence().toSet())
    }

    @Test
    fun ruleChangesOnlyTeacherAndLocationWhenEnabled() {
        val course = ParsedCourse("示例课程甲", "示例教师", "示例教室", 1, 1, 2, 1, 8, 0)
        val courses = listOf(course)
        assertEquals(courses, applyTeacherLocationRule(courses, swap = false))
        assertEquals(listOf(course.copy(teacher = course.location, location = course.teacher)),
            applyTeacherLocationRule(courses, swap = true))
    }
}
