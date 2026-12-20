package com.dawncourse.feature.import_module.model

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 解析结果触发高重复率时，用同一套教室别名规则补救并保留真实冲突。
 */
class DedupeParsedCoursesTest {

    private fun course(
        name: String,
        teacher: String = "张三",
        location: String = "A101",
        dayOfWeek: Int = 2,
        startSection: Int = 7,
        duration: Int = 2,
        startWeek: Int = 1,
        endWeek: Int = 16,
        weekType: Int = 0,
    ) = ParsedCourse(name, teacher, location, dayOfWeek, startSection, duration, startWeek, endWeek, weekType)

    @Test
    fun `地点别名折叠并保留教师与校区有差异的课程`() {
        val original = course("传感器与检测技术", teacher = "张老师", location = "J1-402A机房")
        val differentTeacher = original.copy(teacher = "李老师")
        val anotherCampus = original.copy(location = "南校区 J1-402A机房")
        val input = listOf(
            original, original.copy(location = "本部 J1-402A 机房"), differentTeacher, anotherCampus,
        )

        val result = dedupeParsedCourses(input)

        assertEquals(listOf(original, differentTeacher, anotherCampus), result)
    }

    @Test
    fun `2x 整体重复输入折叠为原始门数`() {
        val distinct = listOf(
            course("液压与气压传动", startSection = 1),
            course("科幻与想象力", startSection = 5),
            course("先进制造技术", startSection = 9, dayOfWeek = 4),
        )
        val doubled = (distinct + distinct).shuffled()

        assertEquals(3, dedupeParsedCourses(doubled).size)
    }

    @Test
    fun `调课拆分记录（时段相同但周次不同）不被误合并`() {
        val input = listOf(
            course("传感器与检测技术", startWeek = 1, endWeek = 8),
            course("传感器与检测技术", startWeek = 9, endWeek = 16),
        )

        assertEquals(2, dedupeParsedCourses(input).size)
    }

    @Test
    fun `不同课程名不合并`() {
        val input = listOf(course("A"), course("B"))

        assertEquals(2, dedupeParsedCourses(input).size)
    }
}
