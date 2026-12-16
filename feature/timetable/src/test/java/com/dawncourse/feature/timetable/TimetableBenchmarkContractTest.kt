package com.dawncourse.feature.timetable

import java.io.File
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

    @Test
    fun `周菜单 Trace 仅在 Popup 首次可见绘制时消费本次打开标记`() {
        val source = File("src/main/java/com/dawncourse/feature/timetable/TimetableComponents.kt").readText()
        val sharedMenu = File("../../core/ui/src/main/java/com/dawncourse/core/ui/components/DawnDatePickerDialog.kt").readText()
        val topBar = source.substringAfter("fun TimetableTopBar(")
        val menuCall = "AnimatedDropdownMenuWithVisibleDraw("
        val trigger = topBar.substringBefore(menuCall)
        val popup = topBar.substringAfter(menuCall)
            .substringBefore("// 周次独立滚动")
        val visibleDraw = sharedMenu.substringAfter("val visibleDraw =").substringBefore("Surface(")

        assertTrue(trigger.contains(".clickable {"))
        assertTrue(trigger.contains("if (weekMenuOpening == null) weekMenuOpening = AtomicBoolean(true)"))
        assertFalse(trigger.contains("Dawn#StartupWeekMenuFirstDraw"))
        assertTrue(popup.contains("onDismissRequest = { weekMenuOpening = null }"))
        assertTrue(popup.contains("drawVisibleContent = {"))
        assertTrue(popup.contains("weekMenuOpening === opening && opening.compareAndSet(true, false)"))
        assertTrue(popup.contains("Trace.beginSection(\"Dawn#StartupWeekMenuFirstDraw\")"))
        assertTrue(popup.contains("Trace.endSection()"))
        assertTrue(sharedMenu.contains("derivedStateOf { progress.value > 0f }"))
        assertTrue(visibleDraw.contains("Modifier.drawWithContent {"))
        assertTrue(visibleDraw.contains("if (currentExpanded && hasVisibleProgress && size.width > 0f && size.height > 0f)"))
        assertTrue(visibleDraw.substringBefore("} else {").contains("drawVisibleContent()"))
        assertFalse(visibleDraw.substringAfter("} else {").contains("drawVisibleContent()"))
        assertTrue(sharedMenu.contains("modifier = modifier.then(visibleDraw)"))
    }
}
