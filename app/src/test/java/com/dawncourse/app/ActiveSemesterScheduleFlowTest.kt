package com.dawncourse.app

import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.ActiveTimetableContext
import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.model.TimetableProfile
import com.dawncourse.feature.timetable.TimetableUiState
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 当前学期与课程原子配对 Flow 的回归测试。
 */
class ActiveSemesterScheduleFlowTest {
    @Test
    fun `无学期不打开课程查询 有学期的空首条和后续课程共享一次订阅`() = runBlocking {
        val semester = semester(1L)
        val profile = context(semester).profile.copy(activeSemesterId = null)
        val activeContext = MutableStateFlow(ActiveTimetableContext(profile))
        val courses = MutableStateFlow<List<Course>>(emptyList())
        val emissions = Channel<ActiveSemesterSchedule>(Channel.UNLIMITED)
        val subscriptions = mutableListOf<Long>()
        val collection = launch {
            pairActiveSemesterSchedule(
                activeContext, { flowOf(CourseCalendarPolicy()) }, MutableStateFlow(0L),
            ) { semesterId ->
                courses.onStart { subscriptions += semesterId }
            }.collect { value -> emissions.send(value) }
        }

        try {
            withTimeout(5_000) {
                assertNull(emissions.receive().semester)
                assertEquals(emptyList<Long>(), subscriptions)

                activeContext.value = context(semester)
                val empty = emissions.receive()
                assertEquals(semester, empty.semester)
                assertEquals(emptyList<Course>(), empty.courses)

                val updated = listOf(course(21L, semester.id))
                courses.value = updated
                assertEquals(updated, emissions.receive().courses)
                assertEquals(listOf(semester.id), subscriptions)
            }
        } finally {
            collection.cancelAndJoin()
        }
    }

    @Test
    fun `切换学期时不会发射新学期配旧课程或旧日历的瞬时组合`() = runBlocking {
        val firstSemester = semester(id = 1)
        val secondSemester = semester(id = 2)
        val activeContext = MutableStateFlow(context(firstSemester))
        val firstCourses = MutableStateFlow(listOf(course(id = 11, semesterId = 1)))
        val secondCourses = MutableStateFlow(listOf(course(id = 22, semesterId = 2)))
        val firstPolicy = CourseCalendarPolicy(defaultSectionTimes = listOf(SectionTime("08:00", "08:45")))
        val secondPolicy = CourseCalendarPolicy(defaultSectionTimes = listOf(SectionTime("09:00", "09:45")))
        val calendarPolicies = mapOf(1L to MutableStateFlow(firstPolicy), 2L to MutableStateFlow(secondPolicy))
        val emissions = Channel<ActiveSemesterSchedule>(capacity = Channel.UNLIMITED)
        val collection = launch(start = CoroutineStart.UNDISPATCHED) {
            pairActiveSemesterSchedule(activeContext, calendarPolicies::getValue, MutableStateFlow(0L)) { semesterId ->
                if (semesterId == 1L) firstCourses else secondCourses
            }.collect { value -> emissions.send(value) }
        }

        val firstEmission = withTimeout(1_000) { emissions.receive() }
        activeContext.value = context(secondSemester)
        val secondEmission = withTimeout(1_000) {
            var value = emissions.receive()
            while (value.semester?.id != secondSemester.id) {
                value = emissions.receive()
            }
            value
        }
        collection.cancel()

        assertEquals(1L, firstEmission.semester?.id)
        assertEquals(2L, secondEmission.semester?.id)
        assertEquals(firstPolicy, firstEmission.calendarPolicy)
        assertEquals(secondPolicy, secondEmission.calendarPolicy)
        assertFalse(
            secondEmission.courses.any { course -> course.semesterId == 1L }
        )
    }

    @Test
    fun `坏日历撤下当前课次但设置仍更新同表恢复和切换课表仍可用`() = runBlocking {
        val first = context(semester(1))
        val second = context(semester(2).copy(profileId = 2))
        val activeContext = MutableStateFlow(first)
        val firstPolicy = CourseCalendarPolicy(defaultSectionTimes = listOf(SectionTime("08:00", "08:45")))
        val secondPolicy = CourseCalendarPolicy(defaultSectionTimes = listOf(SectionTime("09:00", "09:45")))
        val firstDecodable = MutableStateFlow(true)
        val mutations = MutableStateFlow(0L)
        val settings = MutableStateFlow(AppSettings())
        val firstCourse = course(id = 11, semesterId = 1)
        val secondCourse = course(id = 22, semesterId = 2)
        val subscriptions = mutableListOf<Long>()
        val activeSchedule = pairActiveSemesterSchedule(
            activeContext = activeContext,
            calendarBySemester = { semesterId ->
                if (semesterId == 1L) {
                    firstDecodable.map {
                        check(it) { "无法解码日历" }
                        firstPolicy
                    }
                } else {
                    flowOf(secondPolicy)
                }
            },
            calendarMutationRevision = mutations,
            coursesBySemester = { semesterId ->
                flowOf(listOf(if (semesterId == 1L) firstCourse else secondCourse))
                    .onStart { subscriptions += semesterId }
            },
        )
        val emissions = Channel<MainUiState>(Channel.UNLIMITED)
        val collection = launch {
            scheduleRevisionFlow(settings, activeSchedule).collect { emissions.send(it) }
        }
        try {
            withTimeout(5_000) {
                suspend fun receiveRoot() = emissions.receive() as MainUiState.Success
                assertEquals(firstPolicy, receiveRoot().calendarPolicy)

                firstDecodable.value = false
                val broken = receiveRoot()
                assertEquals(first, broken.activeTimetableContext)
                assertEquals(listOf(firstCourse), broken.activeCourses)
                assertEquals(TimetableUiState.Error, broken.timetable)
                assertNull(broken.calendarPolicy)

                settings.value = settings.value.copy(cardCornerRadius = settings.value.cardCornerRadius + 1)
                val updatedSettings = receiveRoot()
                assertEquals(settings.value, updatedSettings.settings)
                assertEquals(TimetableUiState.Error, updatedSettings.timetable)

                firstDecodable.value = true
                mutations.value += 1L
                val restored = receiveRoot()
                assertEquals(firstPolicy, restored.calendarPolicy)
                assertEquals(listOf(firstCourse), restored.activeCourses)

                firstDecodable.value = false
                assertEquals(TimetableUiState.Error, receiveRoot().timetable)
                activeContext.value = second
                val switched = receiveRoot()
                assertEquals(second, switched.activeTimetableContext)
                assertEquals(secondPolicy, switched.calendarPolicy)
                assertEquals(listOf(secondCourse), switched.activeCourses)
                assertEquals(listOf(1L, 2L), subscriptions)
            }
        } finally {
            collection.cancel()
        }
    }

    private fun semester(id: Long): Semester = Semester(
        id = id,
        profileId = 1L,
        name = "学期$id",
        startDate = 1_700_000_000_000,
        weekCount = 18,
        isCurrent = true
    )

    private fun context(semester: Semester): ActiveTimetableContext = ActiveTimetableContext(
        profile = TimetableProfile(
            id = semester.profileId,
            uuid = "00000000-0000-0000-0000-${semester.profileId.toString().padStart(12, '0')}",
            name = "课表${semester.profileId}",
            activeSemesterId = semester.id,
        ),
        semester = semester,
    )

    private fun course(id: Long, semesterId: Long): Course = Course(
        id = id,
        semesterId = semesterId,
        name = "课程$id",
        dayOfWeek = 1,
        startSection = 1,
        duration = 1,
        startWeek = 1,
        endWeek = 18
    )
}
