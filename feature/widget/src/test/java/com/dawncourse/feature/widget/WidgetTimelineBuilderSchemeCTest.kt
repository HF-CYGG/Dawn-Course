package com.dawncourse.feature.widget

import com.dawncourse.core.domain.model.ActiveTimetableContext
import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.CourseOccurrenceOverride
import com.dawncourse.core.domain.model.DatedSectionTimes
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.model.TeachingDayOverride
import com.dawncourse.core.domain.model.TimetableProfile
import com.dawncourse.core.domain.model.TimetableProfileSummary
import com.dawncourse.core.domain.repository.CourseCalendarRepository
import com.dawncourse.core.domain.repository.CourseRepository
import com.dawncourse.core.domain.repository.SettingsRepository
import com.dawncourse.core.domain.repository.TimetableProfileRepository
import com.dawncourse.core.domain.usecase.ResolveCourseOccurrencesUseCase
import java.lang.reflect.Proxy
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetTimelineBuilderSchemeCTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val today = LocalDate.of(2026, 9, 2)

    @Test
    fun `开课前进入六十分钟倒计时且仅在真实区间内显示进度`() = runBlocking {
        val profile = context(1, today)
        val data = WidgetDataFake(
            profile, listOf(profile),
            listOf(lesson(1, profile, today), lesson(2, profile, today.plusDays(1))),
        )
        val before = data.build("06:59:59")
        assertEquals(CourseLiveStatus.UPCOMING, before.displayItems.single().status)
        assertEquals(at(today, "07:00").toEpochMilli(), before.nextUpdateMillis)

        val soon = data.build("07:00")
        assertEquals(60, soon.todayItems.single().minutesUntilStart)
        assertEquals(at(today, "08:00").toEpochMilli(), soon.nextUpdateMillis)
        assertEquals(1, data.build("07:59:59.999").todayItems.single().minutesUntilStart)

        val start = data.build("08:00")
        val middle = data.build("08:30")
        val almostDone = data.build("08:59:59")
        assertEquals(CourseLiveStatus.LIVE, start.todayItems.single().status)
        assertEquals(1, start.todayItems.single().progressPercent)
        assertEquals(50, middle.todayItems.single().progressPercent)
        assertEquals(99, almostDone.todayItems.single().progressPercent)
        assertEquals(at(today, "08:10").toEpochMilli(), start.nextUpdateMillis)
        assertEquals(at(today, "08:40").toEpochMilli(), middle.nextUpdateMillis)
        assertEquals(at(today, "09:00").toEpochMilli(), almostDone.nextUpdateMillis)

        val done = data.build("09:00")
        assertTrue(done.todayItems.isEmpty())
        assertTrue(done.isTodayFinished)
        assertEquals(1, done.todayCourseCount)
        assertEquals(0, done.tomorrowItems.single().progressPercent)
        assertNull(done.tomorrowItems.single().minutesUntilStart)
        assertNull(done.nextUpdateMillis)
    }

    @Test
    fun `学期已到明天时实时课次仍可倒计时和上课且预告独立`() = runBlocking {
        val widgetZone = ZoneId.of("America/Los_Angeles")
        val schoolDate = today.plusDays(1)
        val profile = context(1, today)
        val data = WidgetDataFake(
            active = profile,
            contexts = listOf(profile),
            courses = listOf(lesson(1, profile, schoolDate)),
            settings = AppSettings(sectionTimes = listOf(SectionTime("00:30", "01:30"))),
            policy = CourseCalendarPolicy(timeZoneId = zone.id),
        )
        val before = data.build("08:29", deviceZone = widgetZone)
        assertEquals(at(schoolDate, "00:30").minusSeconds(3_600).toEpochMilli(), before.nextUpdateMillis)
        val next = data.build("09:00", binding = WidgetBinding(purpose = WidgetPurpose.NEXT), deviceZone = widgetZone)
        assertEquals(CourseLiveStatus.SOON, next.displayItems.single().status)
        assertEquals(30, next.displayItems.single().minutesUntilStart)
        assertEquals(at(schoolDate, "00:30").toEpochMilli(), next.nextUpdateMillis)

        val current = data.build("09:45", binding = WidgetBinding(purpose = WidgetPurpose.CURRENT), deviceZone = widgetZone)
        val live = current.displayItems.single()
        assertEquals(today, current.today)
        assertEquals(schoolDate, live.row.date)
        assertEquals(CourseLiveStatus.LIVE, live.status)
        assertEquals(25, live.progressPercent)
        assertEquals(live, current.todayItems.single())
        val preview = current.tomorrowItems.single()
        assertEquals(live.row, preview.row)
        assertEquals(CourseLiveStatus.TOMORROW, preview.status)
        assertEquals(0, preview.progressPercent)
        assertNull(preview.minutesUntilStart)
    }

    @Test
    fun `设备先跨日时仍读取两天前开始的学期跨夜课`() = runBlocking {
        val widgetZone = ZoneId.of("Pacific/Kiritimati")
        val schoolZone = ZoneId.of("America/Los_Angeles")
        val schoolDate = today.minusDays(1)
        val deviceDate = today.plusDays(1)
        val profile = context(1, schoolDate.minusDays(1))
        val data = WidgetDataFake(
            active = profile,
            contexts = listOf(profile),
            courses = listOf(lesson(1, profile, schoolDate)),
            settings = AppSettings(sectionTimes = listOf(SectionTime("23:30", "04:15"))),
            policy = CourseCalendarPolicy(timeZoneId = schoolZone.id),
        )
        val current = data.build("00:00", deviceDate, WidgetBinding(purpose = WidgetPurpose.CURRENT), widgetZone)
        assertEquals(deviceDate, current.today)
        val live = current.displayItems.single()
        assertEquals(schoolDate, live.row.originalDate)
        assertEquals(schoolDate, live.row.date)
        assertEquals(CourseLiveStatus.LIVE, live.status)
        assertEquals(at(deviceDate, "00:10", widgetZone).toEpochMilli(), current.nextUpdateMillis)
    }

    @Test
    fun `空日只在有明日课时增加二十点边界并按真实学期起始计算周次`() = runBlocking {
        val sunday = LocalDate.of(2026, 9, 6)
        val monday = sunday.plusDays(1)
        val profile = context(1, today)
        val data = WidgetDataFake(profile, listOf(profile), listOf(lesson(1, profile, monday)))

        val before = data.build("19:59:59", sunday)
        assertFalse(before.isTodayFinished)
        assertEquals(0, before.todayCourseCount)
        assertEquals(1, before.tomorrowCourseCount)
        assertEquals(at(sunday, "20:00").toEpochMilli(), before.nextUpdateMillis)
        assertEquals(monday, before.tomorrowDate)
        assertEquals(1, before.tomorrowWeek)
        assertEquals(CourseLiveStatus.TOMORROW, before.tomorrowItems.single().status)
        assertTrue(data.build("20:00", sunday).isTodayFinished)
        assertNull(data.build("20:00", sunday).nextUpdateMillis)
        assertNull(data.build("19:59", sunday.minusDays(1)).nextUpdateMillis)
        assertEquals(
            at(monday, "07:00").toEpochMilli(),
            data.build("08:00", sunday, WidgetBinding(purpose = WidgetPurpose.NEXT)).nextUpdateMillis,
        )
    }

    @Test
    fun `学期末的补课保留真实身份和日期级作息且开学前可读取首日预告`() = runBlocking {
        val profile = context(1, today, weekCount = 1)
        val lastDay = today.plusDays(6)
        val extraDay = lastDay.plusDays(1)
        val base = lesson(1, profile, today)
        val cancelled = lesson(2, profile, lastDay)
        val data = WidgetDataFake(
            active = profile,
            contexts = listOf(profile),
            courses = listOf(base, cancelled),
            settings = AppSettings(
                sectionTimes = listOf(SectionTime("08:00", "09:00")),
                courseShortNames = mapOf(1L to "简称"),
            ),
            policy = CourseCalendarPolicy(
                datedSectionTimes = listOf(DatedSectionTimes(extraDay, extraDay, listOf(SectionTime("10:30", "11:20")))),
                teachingDayOverrides = listOf(TeachingDayOverride(lastDay)),
                occurrenceOverrides = listOf(
                    CourseOccurrenceOverride("last", base.id, today, extraDay, additional = true, location = "新教室"),
                ),
            ),
        )

        val end = data.build("20:00", lastDay)
        val item = end.tomorrowItems.single()
        assertTrue(end.todayItems.isEmpty())
        assertEquals(1, end.tomorrowWeek)
        assertEquals(1L, item.courseId)
        assertEquals(today, item.row.originalDate)
        assertEquals(extraDay, item.row.date)
        assertEquals("extra-last", item.row.variant)
        assertEquals("简称", item.name)
        assertEquals("新教室", item.location)
        assertEquals("10:30", item.startTimeText)
        assertEquals("11:20", item.endTimeText)

        val beforeStart = data.build("19:30", today.minusDays(1))
        assertTrue(beforeStart.isBeforeSemesterStart)
        assertEquals(0, beforeStart.currentWeek)
        assertEquals(1, beforeStart.tomorrowWeek)
        assertEquals(base.id, beforeStart.tomorrowItems.single().courseId)
        assertNull(beforeStart.nextUpdateMillis)
    }

    @Test
    fun `两次挂起期间连续切档时清空全部投影而固定实例只读取自己的学期`() = runBlocking {
        val first = context(1, today)
        val second = context(2, today)
        val third = context(3, today)
        val contexts = listOf(first, second, third)
        val data = WidgetDataFake(
            first, contexts,
            contexts.flatMap {
                listOf(lesson(it.profile.id, it, today), lesson(it.profile.id + 10, it, today.plusDays(1)))
            },
        )
        val enteredFirst = CompletableDeferred<Unit>()
        val enteredSecond = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val releaseSecond = CompletableDeferred<Unit>()
        data.beforeCalendarRead = { semester ->
            when (semester) {
                first.semester?.id -> {
                    enteredFirst.complete(Unit)
                    releaseFirst.await()
                }
                second.semester?.id -> {
                    enteredSecond.complete(Unit)
                    releaseSecond.await()
                }
                else -> Unit
            }
        }

        val following = async { data.build("08:10") }
        withTimeout(5_000) { enteredFirst.await() }
        data.active.value = second
        releaseFirst.complete(Unit)
        withTimeout(5_000) { enteredSecond.await() }
        data.active.value = third
        releaseSecond.complete(Unit)
        val switching = following.await()
        assertEquals(third.profile.id, switching.profileId)
        assertEquals(WidgetEmptyMessage.Label(R.string.widget_empty_switching), switching.emptyMessage)
        assertTrue(switching.displayCourses.isEmpty() && switching.rows.isEmpty())
        assertTrue(switching.displayItems.isEmpty() && switching.todayItems.isEmpty() && switching.tomorrowItems.isEmpty())
        assertEquals(0, switching.todayCourseCount)
        assertEquals(0, switching.tomorrowCourseCount)
        assertNull(switching.nextUpdateMillis)

        val fixed = data.build("08:10", binding = WidgetBinding(profileId = first.profile.id))
        assertEquals(first.profile.id, fixed.profileId)
        assertEquals(listOf(1L), fixed.todayItems.map(WidgetCourseItem::courseId))
        assertEquals(listOf(11L), fixed.tomorrowItems.map(WidgetCourseItem::courseId))
        assertEquals(third.profile.id, data.active.value.profile.id)
        assertEquals(listOf(3L), data.build("08:10").todayItems.map(WidgetCourseItem::courseId))
    }

    private fun context(profileId: Long, starts: LocalDate, weekCount: Int = 16): ActiveTimetableContext {
        val semester = Semester(100 + profileId, profileId, "学期", at(starts, "00:00").toEpochMilli(), weekCount)
        return ActiveTimetableContext(
            TimetableProfile(id = profileId, uuid = "profile-$profileId", name = "档案", activeSemesterId = semester.id),
            semester,
        )
    }

    private fun lesson(id: Long, context: ActiveTimetableContext, date: LocalDate) = Course(
        id = id, semesterId = checkNotNull(context.semester).id, name = "课程$id", dayOfWeek = date.dayOfWeek.value,
        startSection = 1, duration = 1, startWeek = 1, endWeek = 1,
    )

    private fun at(date: LocalDate, time: String, timeZone: ZoneId = zone): Instant =
        date.atTime(LocalTime.parse(time)).atZone(timeZone).toInstant()

    /** 挂起发生在真实课次解析前，测试可在每次读完档案范围后改变活动档案。 */
    private inner class WidgetDataFake(
        active: ActiveTimetableContext,
        contexts: List<ActiveTimetableContext>,
        courses: List<Course>,
        settings: AppSettings = AppSettings(sectionTimes = listOf(SectionTime("08:00", "09:00"))),
        policy: CourseCalendarPolicy = CourseCalendarPolicy(),
    ) {
        val active = MutableStateFlow(active)
        var beforeCalendarRead: suspend (Long) -> Unit = {}
        private val coursesBySemester = courses.groupBy(Course::semesterId)
        private val semesters = contexts.mapNotNull(ActiveTimetableContext::semester).associateBy(Semester::id)
        private val builder = WidgetTimelineBuilder(
            repositoryFake<CourseRepository> { method, arguments ->
                check(method == "getCoursesBySemester")
                flowOf(coursesBySemester[arguments.single() as Long].orEmpty())
            },
            repositoryFake<TimetableProfileRepository> { method, _ ->
                when (method) {
                    "getActiveContext" -> this.active.value
                    "observeProfileSummaries" -> flowOf(contexts.map {
                        TimetableProfileSummary(it.profile, it.semester, 1, 2, it == this.active.value)
                    })
                    else -> error("意外调用 $method")
                }
            },
            repositoryFake<SettingsRepository> { method, _ ->
                check(method == "getSettings")
                flowOf(settings)
            },
            object : CourseCalendarRepository by repositoryFake({ method, _ -> error("意外调用 $method") }) {
                override fun observePolicy(semesterId: Long) = flowOf(policy)

                override suspend fun readOccurrences(
                    semesterId: Long,
                    firstDate: LocalDate,
                    lastDate: LocalDate,
                    zoneId: ZoneId,
                    sectionTimes: List<SectionTime>,
                    protectedCourseIds: Set<Long>,
                ): Result<List<CourseOccurrence>> {
                    beforeCalendarRead(semesterId)
                    return Result.success(ResolveCourseOccurrencesUseCase()(
                        semesters.getValue(semesterId), coursesBySemester[semesterId].orEmpty(),
                        firstDate, lastDate, zoneId, sectionTimes, policy, protectedCourseIds,
                    ))
                }
            },
        )

        suspend fun build(
            time: String,
            date: LocalDate = today,
            binding: WidgetBinding = WidgetBinding(),
            deviceZone: ZoneId = zone,
        ) = builder.build(binding, at(date, time, deviceZone), deviceZone)
    }

    /** 未列出的仓库读取或写入会直接使测试失败。 */
    private inline fun <reified T : Any> repositoryFake(
        crossinline invoke: (String, Array<out Any?>) -> Any,
    ): T = T::class.java.cast(Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
        invoke(method.name, args.orEmpty())
    })
}
