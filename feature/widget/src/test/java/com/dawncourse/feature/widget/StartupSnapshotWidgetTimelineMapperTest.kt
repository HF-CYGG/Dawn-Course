package com.dawncourse.feature.widget

import com.dawncourse.core.domain.model.ActiveTimetableContext
import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseOccurrenceId
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.model.StartupSnapshot
import com.dawncourse.core.domain.model.StartupSnapshotRevision
import com.dawncourse.core.domain.model.StartupSnapshotValidity
import com.dawncourse.core.domain.model.TimetableProfile
import com.dawncourse.core.domain.model.contentIdentity
import com.dawncourse.core.domain.model.createStartupSnapshot
import com.dawncourse.core.domain.model.validateForStartup
import com.dawncourse.core.domain.usecase.ResolveCourseOccurrencesUseCase
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 启动快照到 Widget 时间线的纯投影契约。 */
class StartupSnapshotWidgetTimelineMapperTest {
    private val zoneId = ZoneId.of("Asia/Shanghai")
    private val sectionTimes = listOf(
        SectionTime("08:00", "08:45"),
        SectionTime("08:55", "09:40"),
        SectionTime("10:00", "10:45"),
        SectionTime("10:55", "11:40"),
        SectionTime("14:00", "14:45"),
    )

    @Test
    fun `快照使用真实课次保留同名不同课堂并共享简称与明日投影`() {
        val today = LocalDate.of(2026, 9, 2)
        val snapshot = snapshot(
            courses = listOf(
                course(id = 1L, name = "已结束", startSection = 1),
                course(id = 10L, name = "重复课程", startSection = 2, location = "实验楼 202"),
                course(id = 11L, name = "重复课程", startSection = 2, location = "实验楼 201", teacher = "王老师", color = "#ff0000"),
                course(id = 20L, name = "单周课程", startSection = 3, weekType = Course.WEEK_TYPE_ODD),
                course(id = 21L, name = "双周课程", startSection = 4, weekType = Course.WEEK_TYPE_EVEN),
                course(id = 22L, name = "明日课程", dayOfWeek = 4, startSection = 3),
                course(id = 23L, name = "后续周课程", startSection = 5, startWeek = 2, endWeek = 16),
            ),
        )

        val timeline = StartupSnapshotWidgetTimelineMapper().map(
            snapshot = snapshot,
            nowMillis = instantAt(today, "09:00"),
            courseShortNames = mapOf(11L to "实验课", 22L to "预习课"),
        )

        assertEquals(9L, timeline.profileId)
        assertEquals(1, timeline.currentWeek)
        assertEquals(listOf(10L, 11L, 20L), timeline.displayCourses.map(Course::id))
        assertEquals(17L, timeline.displayCourses.first().semesterId)
        assertEquals("王老师", timeline.displayCourses[1].teacher)
        assertEquals("#ff0000", timeline.displayCourses[1].color)
        assertEquals(Course.WEEK_TYPE_ODD, timeline.displayCourses.last().weekType)
        assertEquals(sectionTimes, timeline.sectionTimes)
        assertEquals(7, timeline.sourceCourseCount)
        assertEquals(instantAt(today, "09:10"), timeline.nextUpdateMillis)
        assertEquals("实验课", timeline.rows[1].displayName)
        assertEquals("实验课", timeline.displayItems[1].name)
        assertEquals("预习课", timeline.tomorrowItems.single().name)
        assertEquals(CourseLiveStatus.TOMORROW, timeline.tomorrowItems.single().status)
        assertEquals(4, timeline.todayCourseCount)
        assertEquals(1, timeline.tomorrowCourseCount)
        assertNull(timeline.emptyMessage)
    }

    @Test
    fun `工厂因旧课程备注保留的同教室同排课双身份在快照中仍各自上课`() {
        val base = course(31L, "实验课", startSection = 1)
        val annotated = base.copy(id = 32L, note = "保留学生自己的备注")
        val snapshot = snapshot(courses = listOf(base, annotated))
        val today = LocalDate.of(2026, 9, 2)
        val timeline = StartupSnapshotWidgetTimelineMapper().map(snapshot, instantAt(today, "08:20"))

        assertEquals(listOf(31L, 32L), snapshot.courses.map { it.id })
        assertEquals(listOf(31L, 32L), timeline.displayItems.map(WidgetCourseItem::courseId))
        assertEquals(2, timeline.todayCourseCount)
        assertTrue(timeline.displayItems.all {
            it.status == CourseLiveStatus.LIVE &&
                it.row.startAt?.toEpochMilli() == instantAt(today, "08:00") &&
                it.row.endAt?.toEpochMilli() == instantAt(today, "08:45")
        })
    }

    @Test
    fun `当前协议保留旧形状的全部课次身份且完整数据重建后与实时课次一致`() {
        val original = course(31L, "实验课", startSection = 1)
        val enriched = original.copy(id = 32L, teacher = "${original.teacher} 教学班:01 考核方式:考试")
        val rebuilt = snapshot(courses = listOf(original, enriched))
        val representative = rebuilt.courses.single()
        // 用当前协议模拟旧工厂保留不同教师原文的载荷，载荷无法还原备注、编辑等保护依据。
        val unsignedLegacyShape = rebuilt.copy(
            courses = listOf(representative, representative.copy(id = enriched.id, teacher = enriched.teacher)),
        )
        val legacyShape = unsignedLegacyShape.copy(revision = StartupSnapshotRevision.create(unsignedLegacyShape))
        val date = LocalDate.of(2026, 9, 2)
        val nowMillis = instantAt(date, "08:20")
        val mapper = StartupSnapshotWidgetTimelineMapper()
        val live = ResolveCourseOccurrencesUseCase()(
            checkNotNull(rebuilt.semester).toSemester(), listOf(original, enriched), date, date, zoneId, sectionTimes,
        )

        assertEquals(StartupSnapshotValidity.VALID, legacyShape.validateForStartup(legacyShape.profile.id, nowMillis, zoneId.id))
        assertEquals(
            listOf(CourseOccurrenceId(original.id, date), CourseOccurrenceId(enriched.id, date)),
            mapper.map(legacyShape, nowMillis).displayItems.map { item ->
                val row = item.row
                CourseOccurrenceId(item.courseId, row.originalDate, row.variant)
            },
        )

        // v2 在进入 mapper 前就是缓存未命中，完整数据重建出的快照才可用于投影。
        val oldProtocol = legacyShape.copy(protocolVersion = 2)
        assertEquals(StartupSnapshotValidity.UNKNOWN_PROTOCOL, oldProtocol.validateForStartup(rebuilt.profile.id, nowMillis, zoneId.id))
        assertEquals(StartupSnapshotValidity.VALID, rebuilt.validateForStartup(rebuilt.profile.id, nowMillis, zoneId.id))
        assertEquals(listOf(CourseOccurrenceId(original.id, date)), live.map { it.id })
        assertEquals(
            live.map { it.id },
            mapper.map(rebuilt, nowMillis).displayItems.map { item ->
                val row = item.row
                CourseOccurrenceId(item.courseId, row.originalDate, row.variant)
            },
        )
        assertNotEquals(legacyShape.contentIdentity(), rebuilt.contentIdentity())
    }

    @Test
    fun `双数周不会显示单周课程`() {
        val today = LocalDate.of(2026, 9, 9)
        val snapshot = snapshot(
            createdDate = today,
            courses = listOf(
                course(id = 1L, name = "单周课程", startSection = 2, weekType = Course.WEEK_TYPE_ODD),
                course(id = 2L, name = "双周课程", startSection = 3, weekType = Course.WEEK_TYPE_EVEN),
            ),
        )

        val timeline = StartupSnapshotWidgetTimelineMapper().map(
            snapshot = snapshot,
            nowMillis = instantAt(today, "07:00"),
        )

        assertEquals(2, timeline.currentWeek)
        assertEquals(listOf(2L), timeline.displayCourses.map(Course::id))
    }

    @Test
    fun `开学前与学期结束后返回不同的空态`() {
        val beforeToday = LocalDate.of(2026, 9, 2)
        val beforeSnapshot = snapshot(
            semesterStart = LocalDate.of(2026, 9, 7),
            courses = listOf(course(id = 1L, name = "课程", startSection = 2)),
        )
        val afterToday = LocalDate.of(2026, 9, 8)
        val afterSnapshot = snapshot(
            semesterStart = LocalDate.of(2026, 8, 31),
            weekCount = 1,
            courses = listOf(course(id = 1L, name = "课程", startSection = 2, endWeek = 1)),
        )

        val before = StartupSnapshotWidgetTimelineMapper().map(beforeSnapshot, instantAt(beforeToday, "08:00"))
        val after = StartupSnapshotWidgetTimelineMapper().map(afterSnapshot, instantAt(afterToday, "08:00"))

        assertTrue(before.isBeforeSemesterStart)
        assertEquals(0, before.currentWeek)
        assertEquals(WidgetEmptyMessage.DaysUntilSemesterStart(5), before.emptyMessage)
        assertNull(before.nextUpdateMillis)
        assertFalse(after.isBeforeSemesterStart)
        assertEquals(2, after.currentWeek)
        assertEquals(WidgetEmptyMessage.Label(R.string.widget_empty_semester_ended), after.emptyMessage)
        assertNull(after.nextUpdateMillis)
    }

    @Test
    fun `当天所有课程结束后显示结束空态且不保留边界`() {
        val today = LocalDate.of(2026, 9, 2)
        val snapshot = snapshot(courses = listOf(course(id = 1L, name = "早课", startSection = 1)))

        val timeline = StartupSnapshotWidgetTimelineMapper().map(
            snapshot = snapshot,
            nowMillis = instantAt(today, "09:00"),
        )

        assertEquals(emptyList<Course>(), timeline.displayCourses)
        assertEquals(WidgetEmptyMessage.Label(R.string.widget_empty_day_finished), timeline.emptyMessage)
        assertNull(timeline.nextUpdateMillis)
        assertTrue(timeline.isTodayFinished)
        assertEquals(1, timeline.todayCourseCount)
    }

    @Test
    fun `快照中的二十四点结束时间在深夜仍显示且边界为次日零点`() {
        val today = LocalDate.of(2026, 9, 2)
        val lateSectionTimes = listOf(SectionTime("23:00", "24:00"))
        val snapshot = snapshot(
            courses = listOf(course(id = 30L, name = "晚课", startSection = 1)),
            snapshotSectionTimes = lateSectionTimes,
        )

        val timeline = StartupSnapshotWidgetTimelineMapper().map(
            snapshot = snapshot,
            nowMillis = instantAt(today, "23:55"),
        )

        assertEquals(listOf(30L), timeline.displayCourses.map(Course::id))
        assertEquals(
            today.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli(),
            timeline.nextUpdateMillis,
        )
    }

    @Test
    fun `第十七周晚课在快照和实时 Widget 都保留至午夜`() {
        val start = LocalDate.of(2026, 8, 31)
        val date = start.plusWeeks(16).plusDays(2)
        val times = listOf(SectionTime("23:00", "24:00"))
        val course = course(id = 30L, name = "晚课", startSection = 1, startWeek = 17, endWeek = 17)
        val snapshot = snapshot(
            semesterStart = start, weekCount = 16, courses = listOf(course),
            snapshotSectionTimes = times, createdDate = date,
        )
        val now = Instant.ofEpochMilli(instantAt(date, "23:55"))
        val midnight = date.plusDays(1).atStartOfDay(zoneId).toInstant()
        val followingMidnight = date.plusDays(2).atStartOfDay(zoneId).toInstant()

        val cached = StartupSnapshotWidgetTimelineMapper().map(snapshot, now.toEpochMilli())
        val actual = ResolveCourseOccurrencesUseCase()(checkNotNull(snapshot.semester).toSemester(), listOf(course), date, date, zoneId, times)
        assertEquals(listOf(course.id), cached.displayCourses.map(Course::id))
        assertEquals(listOf(course.id), selectWidgetOccurrences(WidgetPurpose.CURRENT, actual, date, now, midnight).map { it.id.courseId })
        assertEquals(midnight.toEpochMilli(), cached.nextUpdateMillis)
        assertEquals(midnight.toEpochMilli(), nextOccurrenceBoundaryMillis(actual, now))
        assertTrue(selectWidgetOccurrences(WidgetPurpose.CURRENT, actual, date.plusDays(1), midnight, followingMidnight).isEmpty())
        assertNull(nextOccurrenceBoundaryMillis(actual, midnight))
    }

    @Test
    fun `缺失学期时保持静态无学期空态而不误报开学前`() {
        val snapshot = createStartupSnapshot(
            activeContext = ActiveTimetableContext(
                profile = TimetableProfile(id = 9L, uuid = "profile-9", name = "课表", activeSemesterId = null),
                semester = null,
            ),
            courses = listOf(course(id = 1L, name = "不应投影", startSection = 1)),
            settings = AppSettings(sectionTimes = sectionTimes),
            createdAtEpochMillis = instantAt(LocalDate.of(2026, 9, 2), "00:00"),
            zoneId = zoneId.id,
        )

        val timeline = StartupSnapshotWidgetTimelineMapper().map(
            snapshot = snapshot,
            nowMillis = instantAt(LocalDate.of(2026, 9, 2), "08:00"),
        )

        assertEquals(9L, timeline.profileId)
        assertEquals(0, timeline.currentWeek)
        assertFalse(timeline.isBeforeSemesterStart)
        assertEquals(WidgetEmptyMessage.Label(R.string.widget_empty_no_semester), timeline.emptyMessage)
        assertEquals(0, timeline.sourceCourseCount)
        assertNull(timeline.nextUpdateMillis)
    }

    @Test
    fun `本地午夜复用昨夜仍在上课的课次并在下课时结束`() {
        val date = LocalDate.of(2026, 9, 2)
        val nextDay = date.plusDays(1)
        val snapshot = snapshot(
            courses = listOf(course(30, "跨夜课", startSection = 1)),
            snapshotSectionTimes = listOf(SectionTime("23:30", "00:30")),
        )
        val mapper = StartupSnapshotWidgetTimelineMapper()

        val atMidnight = mapper.map(snapshot, instantAt(nextDay, "00:00"))
        assertEquals(date, atMidnight.todayItems.single().row.originalDate)
        assertEquals(50, atMidnight.todayItems.single().progressPercent)
        assertEquals(instantAt(nextDay, "00:10"), atMidnight.nextUpdateMillis)
        assertEquals(0, atMidnight.todayCourseCount)
        assertEquals(instantAt(nextDay, "00:30"), mapper.map(snapshot, instantAt(nextDay, "00:29")).nextUpdateMillis)
        assertTrue(mapper.map(snapshot, instantAt(nextDay, "00:30")).todayItems.isEmpty())
    }

    @Test
    fun `无效作息仅保留节次身份且过期时清空所有展示项`() {
        val today = LocalDate.of(2026, 9, 2)
        val lateSnapshot = snapshot(
            courses = listOf(
                course(1, "待配置的晚课", startSection = 1),
                course(2, "待配置的明日课", dayOfWeek = 4, startSection = 1),
            ),
            snapshotSectionTimes = listOf(SectionTime("23:00", "24:01")),
        )
        val mapper = StartupSnapshotWidgetTimelineMapper()
        val available = mapper.map(lateSnapshot, instantAt(today, "23:30"))

        assertEquals(1, available.todayItems.single().row.course.startSection)
        assertEquals("", available.todayItems.single().startTimeText)
        assertEquals("", available.todayItems.single().endTimeText)
        assertEquals(1, available.tomorrowItems.size)
        assertNull(available.nextUpdateMillis)

        val expired = mapper.map(lateSnapshot, lateSnapshot.createdAtEpochMillis + StartupSnapshot.TTL_MILLIS)
        assertNull(expired.profileId)
        assertTrue(expired.rows.isEmpty() && expired.displayCourses.isEmpty())
        assertTrue(expired.todayItems.isEmpty() && expired.tomorrowItems.isEmpty() && expired.displayItems.isEmpty())
        assertEquals(0, expired.todayCourseCount)
        assertEquals(0, expired.tomorrowCourseCount)
        assertNull(expired.nextUpdateMillis)
    }

    private fun snapshot(
        semesterStart: LocalDate = LocalDate.of(2026, 8, 31),
        weekCount: Int = 16,
        courses: List<Course>,
        snapshotSectionTimes: List<SectionTime> = sectionTimes,
        createdDate: LocalDate = LocalDate.of(2026, 9, 2),
    ) = createStartupSnapshot(
        activeContext = ActiveTimetableContext(
            profile = TimetableProfile(id = 9L, uuid = "profile-9", name = "课表", activeSemesterId = 17L),
            semester = Semester(
                id = 17L,
                profileId = 9L,
                name = "2026 秋",
                startDate = semesterStart.atStartOfDay(zoneId).toInstant().toEpochMilli(),
                weekCount = weekCount,
            ),
        ),
        courses = courses,
        settings = AppSettings(sectionTimes = snapshotSectionTimes),
        createdAtEpochMillis = instantAt(createdDate, "00:00"),
        zoneId = zoneId.id,
    )

    private fun course(
        id: Long,
        name: String,
        dayOfWeek: Int = 3,
        startSection: Int,
        startWeek: Int = 1,
        endWeek: Int = 16,
        weekType: Int = Course.WEEK_TYPE_ALL,
        location: String = "A101",
        teacher: String = "教师",
        color: String = "#123456",
    ) = Course(
        id = id,
        semesterId = 17L,
        name = name,
        teacher = teacher,
        location = location,
        dayOfWeek = dayOfWeek,
        startSection = startSection,
        duration = 1,
        startWeek = startWeek,
        endWeek = endWeek,
        weekType = weekType,
        color = color,
    )

    private fun instantAt(date: LocalDate, time: String): Long = date.atTime(LocalTime.parse(time))
        .atZone(zoneId)
        .toInstant()
        .toEpochMilli()
}
