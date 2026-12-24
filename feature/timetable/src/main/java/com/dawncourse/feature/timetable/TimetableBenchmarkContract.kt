package com.dawncourse.feature.timetable

/**
 * 课表首帧完成契约。
 *
 * 实时投影与选中周的绘制回调必须属于同一个页面。该页可以是空课表或假期页。
 */
object TimetableBenchmarkContract {
    const val READY_TEST_TAG = "timetable_content_ready"
    const val WEEK_SWITCH_TEST_TAG = "timetable_week_switch"
    const val WEEK_OPTIONS_TEST_TAG = "timetable_week_options"

    /** 周选项由两个采集 APK 按资源 ID 查找，文案可跟随系统语言。 */
    internal fun weekOptionTag(week: Int): String = "timetable_week_option_$week"

    internal fun isContentReady(uiState: TimetableUiState, selectedWeek: Int?, drawn: DrawnTimetableWeek?): Boolean =
        drawn != null && drawn.state === uiState && drawn.week == selectedWeek
}

/** 使用同一份实时投影及实际绘制的周号识别当前页，预组合页不会产生此记录。 */
internal class DrawnTimetableWeek(val state: TimetableUiState.Success, val week: Int)
