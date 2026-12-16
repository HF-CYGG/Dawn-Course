package com.dawncourse.feature.timetable

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 就绪标记与 fully drawn 共用选中周的实际绘制记录。 */
class TimetableBenchmarkContractTest {
    private val empty = TimetableUiState.Success(courses = emptyList(), currentWeek = 1)

    @Test
    fun `加载和错误态不能继承旧画面的就绪记录`() {
        val drawn = DrawnTimetableWeek(empty, 1)
        assertFalse(TimetableBenchmarkContract.isContentReady(TimetableUiState.Loading, 1, drawn))
        assertFalse(TimetableBenchmarkContract.isContentReady(TimetableUiState.Error, 1, drawn))
    }

    @Test
    fun `真实空课表必须实际绘制选中周才能就绪`() {
        assertFalse(TimetableBenchmarkContract.isContentReady(empty, 1, null))
        assertFalse(TimetableBenchmarkContract.isContentReady(empty, 1, DrawnTimetableWeek(empty, 2)))
        assertFalse(TimetableBenchmarkContract.isContentReady(empty, null, DrawnTimetableWeek(empty, 1)))
        assertTrue(TimetableBenchmarkContract.isContentReady(empty, 1, DrawnTimetableWeek(empty, 1)))
    }

    @Test
    fun `恢复后的新投影必须由自己的绘制回调确认`() {
        assertFalse(TimetableBenchmarkContract.isContentReady(empty.copy(), 1, DrawnTimetableWeek(empty, 1)))
    }

}
