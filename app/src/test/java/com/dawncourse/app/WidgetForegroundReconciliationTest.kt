package com.dawncourse.app

import com.dawncourse.core.domain.model.ActiveTimetableContext
import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.TimetableProfile
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 对账触发不依赖非活动课表的内容出现在主界面数据流里。 */
class WidgetForegroundReconciliationTest {
    @Test
    fun `活动空课表和代际不变时再次前台也能读到固定课表批量修改后的时长`() = runBlocking {
        val settings = AppSettings()
        val emptyProfile = TimetableProfile(id = 1L, uuid = "profile-a", name = "A", activeSemesterId = null)
        val emptyState = MainUiState.Success(
            settings = settings,
            scheduleRevision = ScheduleRevision.create(settings, semester = null, courses = emptyList(), profileId = 1L),
            activeTimetableContext = ActiveTimetableContext(emptyProfile),
        )
        val state = MutableStateFlow<MainUiState>(emptyState)
        val mutationRevision = MutableStateFlow(0L)
        val localDay = MutableStateFlow(LocalDate.of(2026, 9, 7) to ZoneId.of("Asia/Shanghai"))
        val fixedProfileId = 2L
        val coursesByProfile = mutableMapOf(
            fixedProfileId to listOf(Course(
                id = 21L, semesterId = 12L, name = "B 的课程", dayOfWeek = 1,
                startSection = 1, duration = 1, startWeek = 1, endWeek = 2,
            )),
        )
        val reconciledDurations = Channel<Int>(Channel.UNLIMITED)

        // 模拟实际 Widget 对账从固定绑定读取课程，而 A 的聚合与快照代际始终相同。
        fun startForeground() = launch {
            reconcileWidgetInForeground(state, mutationRevision, localDay) {
                reconciledDurations.send(coursesByProfile.getValue(fixedProfileId).single().duration)
            }
        }

        val first = startForeground()
        try {
            assertEquals(1, withTimeout(5_000) { reconciledDurations.receive() })
        } finally {
            first.cancelAndJoin()
        }
        coursesByProfile[fixedProfileId] = coursesByProfile.getValue(fixedProfileId).map { it.copy(duration = 3) }
        assertEquals(emptyState, state.value)
        assertEquals(0L, mutationRevision.value)
        assertTrue(reconciledDurations.tryReceive().isFailure)

        val resumed = startForeground()
        try {
            assertEquals(3, withTimeout(5_000) { reconciledDurations.receive() })
        } finally {
            resumed.cancelAndJoin()
        }
    }
}
