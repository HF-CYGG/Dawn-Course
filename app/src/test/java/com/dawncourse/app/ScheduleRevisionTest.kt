package com.dawncourse.app

import com.dawncourse.core.domain.model.ActiveTimetableContext
import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.model.TimetableProfile
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [ScheduleRevision] 的稳定性与字段边界测试。
 */
class ScheduleRevisionTest {
    private val semester = Semester(
        id = 7,
        profileId = 1L,
        name = "测试学期",
        startDate = 1_700_000_000_000,
        weekCount = 18,
        isCurrent = true
    )
    private val course = Course(
        id = 2,
        semesterId = semester.id,
        name = "高等数学",
        location = "A101",
        dayOfWeek = 1,
        startSection = 1,
        duration = 2,
        startWeek = 1,
        endWeek = 18
    )
    private val settings = AppSettings(
        sectionTimes = listOf(SectionTime("08:00", "08:45")),
        enableClassReminder = true,
        reminderMinutes = 10,
        enablePersistentNotification = true,
        enableAutoMute = false
    )

    @Test
    fun `与系统调度无关的视觉设置不会改变revision`() {
        val before = ScheduleRevision.create(settings, semester, listOf(course))
        val after = ScheduleRevision.create(
            settings.copy(cardCornerRadius = settings.cardCornerRadius + 4),
            semester,
            listOf(course)
        )

        assertEquals(before, after)
    }

    @Test
    fun `Widget 展示字段变化都会改变 revision`() {
        val before = ScheduleRevision.create(settings, semester, listOf(course))

        assertNotEquals(
            before,
            ScheduleRevision.create(settings, semester, listOf(course.copy(name = "线性代数")))
        )
        assertNotEquals(
            before,
            ScheduleRevision.create(settings, semester, listOf(course.copy(location = "B202")))
        )
        assertNotEquals(
            before,
            ScheduleRevision.create(settings, semester, listOf(course.copy(teacher = "李老师")))
        )
        assertNotEquals(
            before,
            ScheduleRevision.create(settings, semester, listOf(course.copy(color = "#123456")))
        )
    }

    @Test
    fun `课程输入顺序变化不会改变revision`() {
        val anotherCourse = course.copy(id = 1, name = "大学英语")

        val first = ScheduleRevision.create(settings, semester, listOf(course, anotherCourse))
        val second = ScheduleRevision.create(settings, semester, listOf(anotherCourse, course))

        assertEquals(first, second)
    }

    @Test
    fun `任一系统课程功能开启时需要周期对账`() {
        val allDisabled = ScheduleRevision.create(
            settings.copy(
                enableClassReminder = false,
                enablePersistentNotification = false,
                enableAutoMute = false
            ),
            semester,
            listOf(course)
        )
        val persistentEnabled = ScheduleRevision.create(
            settings.copy(
                enableClassReminder = false,
                enablePersistentNotification = true,
                enableAutoMute = false
            ),
            semester,
            listOf(course)
        )

        assertEquals(false, allDisabled.hasEnabledSystemSchedule)
        assertEquals(true, persistentEnabled.hasEnabledSystemSchedule)
    }

    @Test
    fun `两个空 Profile 的切换仍会改变 revision`() {
        val first = ScheduleRevision.create(
            settings = settings,
            semester = null,
            courses = emptyList(),
            profileId = 1L
        )
        val second = ScheduleRevision.create(
            settings = settings,
            semester = null,
            courses = emptyList(),
            profileId = 2L
        )

        assertNotEquals(first, second)
    }

    @Test
    fun `活动 Profile 数据流只换 UUID 时触发对账且视觉设置仍不重排`() = runBlocking {
        val original = ActiveTimetableContext(
            TimetableProfile(id = semester.profileId, uuid = "profile-original", name = "测试课表", activeSemesterId = semester.id),
            semester,
        )
        val restored = original.copy(profile = original.profile.copy(uuid = "profile-restored"))
        val activeContext = MutableStateFlow<ActiveTimetableContext?>(original)
        val settingsFlow = MutableStateFlow(settings)
        val activeSchedule = pairActiveSemesterSchedule(
            activeContext, { flowOf(CourseCalendarPolicy()) }, MutableStateFlow(0L),
        ) { semesterId ->
            assertEquals(semester.id, semesterId)
            flowOf(listOf(course))
        }
        val revisions = Channel<ScheduleRevision>()
        val observer = launch {
            scheduleRevisionFlow(settingsFlow, activeSchedule).filterIsInstance<MainUiState.Success>()
                .collect { revisions.send(it.scheduleRevision) }
        }
        try {
            withTimeout(5_000) {
                val before = revisions.receive()
                assertEquals(original.profile.uuid, before.profileUuid)

                activeContext.value = restored
                val after = revisions.receive()
                assertNotEquals(before, after)
                assertEquals(before.copy(profileUuid = restored.profile.uuid), after)

                settingsFlow.value = settings.copy(cardCornerRadius = settings.cardCornerRadius + 4)
                assertEquals(after, revisions.receive())
            }
        } finally {
            observer.cancelAndJoin()
        }
    }

    @Test
    fun `调度版本的课程映射在默认计算调度器上执行`() = runBlocking {
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "schedule-revision-test")
        }
        val dispatcher = executor.asCoroutineDispatcher()
        var upstreamThreadName: String? = null

        try {
            val result = scheduleRevisionFlow(
                settings = flow {
                    upstreamThreadName = Thread.currentThread().name
                    emit(settings)
                },
                activeSemesterSchedule = flowOf(
                    ActiveSemesterSchedule(
                        profileId = semester.profileId,
                        semester = semester,
                        courses = listOf(course),
                    )
                ),
                computationDispatcher = dispatcher,
            ).first()

            assertTrue(result is MainUiState.Success)
            assertTrue(upstreamThreadName?.contains("schedule-revision-test") == true)
        } finally {
            dispatcher.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun `根聚合上游 Exception 应收敛为安全错误状态而非冒泡`() = runBlocking {
        val result = runCatching {
            scheduleRevisionFlow(
                settings = flow { throw IllegalStateException("settings storage unavailable") },
                activeSemesterSchedule = flowOf(
                    ActiveSemesterSchedule(
                        profileId = semester.profileId,
                        semester = semester,
                        courses = listOf(course),
                    )
                ),
            ).first()
        }

        assertTrue("上游异常不应从根 Flow 冒泡", result.isSuccess)
        assertEquals("Error", result.getOrThrow()::class.simpleName)
    }
}
