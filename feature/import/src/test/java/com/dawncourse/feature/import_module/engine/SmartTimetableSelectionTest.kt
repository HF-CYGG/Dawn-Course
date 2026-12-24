package com.dawncourse.feature.import_module.engine

import com.dawncourse.feature.import_module.model.ParsedCourse
import com.dawncourse.feature.import_module.model.TimetableHtmlProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class SmartTimetableSelectionTest {
    private val providers = smartFallbackProviders(emptyList())
    private val lesson = ParsedCourse("合成课程", "合成教师", "合成教室", 1, 1, 2, 1, 5, 1)

    @Test
    fun `取唯一有效结果并保留强指纹解析失败时的兜底`() = runBlocking {
        val available = listOf(lesson)
        val preferred = TimetableHtmlProvider.QIANGZHI
        val result = selectSmartTimetable(providers, preferred) { provider ->
            if (provider == TimetableHtmlProvider.KINGOSOFT) available else emptyList()
        }
        assertEquals(SmartTimetableSelection.Ready(available), result)
        assertEquals(SmartTimetableSelection.Empty, selectSmartTimetable(providers, null) { emptyList() })
    }

    @Test
    fun `允许结果顺序和单双周分段不同的等价课表`() = runBlocking {
        val other = lesson.copy(name = "合成晚课", startSection = 9)
        val first = listOf(lesson, other)
        val split = listOf(other) + listOf(5, 1, 3).map { week ->
            lesson.copy(startWeek = week, endWeek = week, weekType = 0)
        }
        assertEquals(SmartTimetableSelection.Ready(first), compare(first, split))
    }

    @Test
    fun `课程明细和实际排课不同均须人工改选`() = runBlocking {
        for (different in listOf(
            lesson.copy(dayOfWeek = 2), lesson.copy(startSection = 2), lesson.copy(duration = 1),
            lesson.copy(weekType = 2), lesson.copy(teacher = ""), lesson.copy(location = ""), lesson.copy(name = "另一门课"),
        )) {
            assertEquals(SmartTimetableSelection.Conflict, compare(listOf(lesson), listOf(different)))
        }
        assertEquals(
            SmartTimetableSelection.Conflict,
            compare(listOf(lesson), listOf(lesson, lesson.copy(dayOfWeek = 2))),
        )
    }

    @Test
    fun `经强证据确认的解析器返回课程时直接进入核对`() = runBlocking {
        val preferred = TimetableHtmlProvider.KINGOSOFT
        val attempts = mutableListOf<TimetableHtmlProvider>()
        val result = selectSmartTimetable(providers, preferred) { provider ->
            attempts += provider
            if (provider == preferred) listOf(lesson) else emptyList()
        }
        assertEquals(SmartTimetableSelection.Ready(listOf(lesson)), result)
        assertEquals(listOf(TimetableHtmlProvider.QIANGZHI, preferred), attempts)
    }

    private suspend fun compare(first: List<ParsedCourse>, second: List<ParsedCourse>) =
        selectSmartTimetable(providers, null) { provider ->
            when (provider) {
                TimetableHtmlProvider.QIANGZHI -> first
                TimetableHtmlProvider.KINGOSOFT -> second
                TimetableHtmlProvider.ZHENGFANG -> emptyList()
            }
        }
}
