package com.dawncourse.core.data.repository

import com.dawncourse.core.data.local.entity.CourseCalendarEntity
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dawncourse.core.data.local.AppDatabase
import com.dawncourse.core.data.local.entity.SemesterEntity
import com.dawncourse.core.data.local.entity.TimetableProfileEntity
import com.dawncourse.core.data.local.entity.toEntity
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrenceOverride
import com.dawncourse.core.domain.model.DatedSectionTimes
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.StartupSnapshot
import com.dawncourse.core.domain.model.TeachingDayOverride
import com.dawncourse.core.domain.repository.StartupSnapshotReadResult
import com.dawncourse.core.domain.repository.StartupSnapshotRepository
import com.dawncourse.core.domain.usecase.DetectConflictUseCase
import com.dawncourse.core.domain.usecase.ResolveCourseOccurrencesUseCase
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Provider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 通过实际 Room 事务验证规则读改写和永久删除。 */
@RunWith(AndroidJUnit4::class)
class CourseCalendarRepositoryInstrumentedTest {
    private val date = LocalDate.parse("2026-09-07")
    private val zone = ZoneId.of("Asia/Shanghai")
    private val times = listOf(SectionTime("08:00", "09:00"))
    private val mutationGate = OperationalDataMutationGate()
    private lateinit var database: AppDatabase
    private lateinit var calendar: CourseCalendarRepositoryImpl
    private lateinit var courses: CourseRepositoryImpl
    private lateinit var course: Course

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val snapshotRuntime = scheduleMutationTestRuntime(ActiveProfileSelectionStore(context.settingsDataStore))
        calendar = CourseCalendarRepositoryImpl(database, mutationGate, ResolveCourseOccurrencesUseCase(),
            Provider { error("本组用例不读取活动范围") }, snapshotRuntime, Provider { error("本组用例不读取有效作息") })
        courses = CourseRepositoryImpl(database.courseDao(), database, Provider { error("本组用例不读取活动范围") },
            mutationGate, snapshotRuntime, Provider { error("本组用例不写入课程简称") }, DetectConflictUseCase())
        runBlocking {
            database.timetableProfileDao().insert(
                TimetableProfileEntity(id = 1L, uuid = "3fa85f64-5717-4562-b3fc-2c963f66afa6", name = "测试课表"),
            )
            course = insertCourse(insertSemester("秋季"), "数学")
        }
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun roomCalendarJsonReadsLegacyRuleAndPersistsItsNewNote() = runBlocking {
        val semesterId = course.semesterId
        val legacyJson = """
            {"datedSectionTimes":[],"teachingDayOverrides":[{"firstDate":"$date","lastDate":"$date","moveOriginal":false}],"occurrenceOverrides":[]}
        """.trimIndent()
        database.courseCalendarDao().save(CourseCalendarEntity(semesterId, legacyJson))
        val legacy = calendar.observePolicy(semesterId).first().teachingDayOverrides.single()
        assertEquals(TeachingDayOverride(date), legacy)

        val annotated = legacy.copy(note = "校运会\n全日停课")
        calendar.updatePolicy(semesterId) { it.copy(teachingDayOverrides = listOf(annotated)) }.getOrThrow()
        assertEquals(annotated, calendar.observePolicy(semesterId).first().teachingDayOverrides.single())
    }

    /** 两个入口都在上一笔写入持锁时提交，依次对同一文档的不同字段生效。 */
    @Test
    fun queuedSettingsAndDetailUpdatesBothUseLatestPolicy() = runBlocking {
        val semesterId = course.semesterId
        val closure = TeachingDayOverride(date.plusDays(2))
        val cancel = CourseOccurrenceOverride("cancel", course.id, date, cancelled = true)
        val calls = AtomicInteger()
        val (settings, detail) = mutationGate.withMutation {
            val settings = async(start = CoroutineStart.UNDISPATCHED) {
                calendar.updatePolicy(semesterId) { current ->
                    calls.incrementAndGet()
                    assertEquals(listOf(closure), current.teachingDayOverrides)
                    current.copy(defaultSectionTimes = times)
                }
            }
            val detail = async(start = CoroutineStart.UNDISPATCHED) {
                calendar.updatePolicy(semesterId) { current ->
                    calls.incrementAndGet()
                    assertEquals(times, current.defaultSectionTimes)
                    current.copy(occurrenceOverrides = current.occurrenceOverrides + cancel)
                }
            }
            assertEquals(0, calls.get())
            // 模拟先前持有同一门禁的写入，后续转换必须读取它提交的策略。
            database.courseCalendarDao().save(CourseCalendarPolicy(teachingDayOverrides = listOf(closure)).encodePolicy(semesterId))
            settings to detail
        }
        settings.await().getOrThrow()
        detail.await().getOrThrow()
        assertEquals(2, calls.get())
        assertEquals(CourseCalendarPolicy(times, teachingDayOverrides = listOf(closure), occurrenceOverrides = listOf(cancel)),
            calendar.observePolicy(semesterId).first())
    }

    /** 撤销按规则 ID 精确匹配，保留同一课程同一原日期的补课及随后保存的作息。 */
    @Test
    fun removingOneOverrideKeepsLaterScheduleAndMakeup() = runBlocking {
        val semesterId = course.semesterId
        val cancel = CourseOccurrenceOverride("cancel", course.id, date, cancelled = true)
        val extra = CourseOccurrenceOverride("makeup", course.id, date, date.plusDays(1), additional = true)
        val dated = DatedSectionTimes(date, date, times)
        calendar.updatePolicy(semesterId) { it.copy(occurrenceOverrides = listOf(cancel, extra)) }.getOrThrow()
        calendar.updatePolicy(semesterId) { it.copy(datedSectionTimes = listOf(dated)) }.getOrThrow()
        calendar.updatePolicy(semesterId) { current ->
            current.copy(occurrenceOverrides = current.occurrenceOverrides.filterNot { it.id == cancel.id })
        }.getOrThrow()
        assertEquals(CourseCalendarPolicy(datedSectionTimes = listOf(dated), occurrenceOverrides = listOf(extra)),
            calendar.observePolicy(semesterId).first())
        val resolved = calendar.readOccurrences(semesterId, date, date.plusDays(1), zone, times).getOrThrow()
        assertEquals(listOf(null, "extra-makeup"), resolved.map { it.id.variant })
    }

    /** 目标学期检查先于转换，跨学期和不存在的课程都不能写入。 */
    @Test
    fun invalidReferencesAndFailedTransformLeaveStoredPolicyIntact() = runBlocking {
        val semesterId = course.semesterId
        val foreign = insertCourse(insertSemester("另一个学期"), "物理")
        val initial = CourseCalendarPolicy(defaultSectionTimes = times)
        calendar.savePolicy(semesterId, initial).getOrThrow()

        val missingSemester = calendar.updatePolicy(Long.MAX_VALUE) { error("目标不存在时不应执行转换") }
        assertTrue(missingSemester.exceptionOrNull() is IllegalArgumentException)
        for (invalidId in listOf(0L, Long.MAX_VALUE, foreign.id)) {
            val invalid = calendar.updatePolicy(semesterId) {
                it.copy(occurrenceOverrides = listOf(CourseOccurrenceOverride("invalid", invalidId, date)))
            }
            assertTrue(invalid.exceptionOrNull() is IllegalArgumentException)
        }

        val failed = IllegalStateException("转换失败")
        assertSame(failed, calendar.updatePolicy(semesterId) { throw failed }.exceptionOrNull())
        val cancelled = CancellationException("取消写入")
        try {
            calendar.updatePolicy(semesterId) { throw cancelled }
            error("取消必须向调用方传播")
        } catch (actual: CancellationException) {
            assertSame(cancelled, actual)
        }
        mutationGate.forceBlockPermanently()
        val blocked = calendar.updatePolicy(semesterId) { error("门禁关闭时不应执行转换") }
        assertTrue(blocked.exceptionOrNull() is OperationalDataMutationBlockedException)
        assertEquals(initial, calendar.observePolicy(semesterId).first())
    }

    /** 旧工作树可能已留下无主规则，普通作息保存仍可完成且保留有效规则。 */
    @Test
    fun updatingScheduleRemovesPreviouslyDanglingOverride() = runBlocking {
        val valid = CourseOccurrenceOverride("valid", course.id, date, cancelled = true)
        val orphan = valid.copy(id = "orphan", courseId = Long.MAX_VALUE)
        val oldPolicy = CourseCalendarPolicy(occurrenceOverrides = listOf(valid, orphan))
        database.courseCalendarDao().save(oldPolicy.encodePolicy(course.semesterId))
        calendar.updatePolicy(course.semesterId) { it.copy(defaultSectionTimes = times) }.getOrThrow()
        assertEquals(CourseCalendarPolicy(defaultSectionTimes = times, occurrenceOverrides = listOf(valid)),
            calendar.observePolicy(course.semesterId).first())
    }

    /** 对象删除以持久化归属为准，课程批删保留该学期的作息和其他教学日规则。 */
    @Test
    fun permanentDeletesRemoveOnlyOverridesOfDeletedCourses() = runBlocking {
        val kept = insertCourse(course.semesterId, "物理")
        val foreign = insertCourse(insertSemester("另一个学期"), "化学")
        val rule = CourseOccurrenceOverride("remove", course.id, date, cancelled = true)
        val keptRule = rule.copy(id = "keep", courseId = kept.id)
        val foreignRule = rule.copy(id = "elsewhere", courseId = foreign.id)
        val schedule = CourseCalendarPolicy(times, teachingDayOverrides = listOf(TeachingDayOverride(date.plusDays(1))))
        calendar.savePolicy(course.semesterId, schedule.copy(occurrenceOverrides = listOf(rule, keptRule))).getOrThrow()
        calendar.savePolicy(foreign.semesterId, schedule.copy(occurrenceOverrides = listOf(foreignRule))).getOrThrow()

        courses.updateCourse(kept.copy(location = "新教室"))
        courses.deleteCourse(course.copy(semesterId = foreign.semesterId))
        assertNull(courses.getCourseById(course.id))
        assertEquals(listOf(keptRule), calendar.observePolicy(course.semesterId).first().occurrenceOverrides)
        calendar.updatePolicy(course.semesterId) { it.copy(datedSectionTimes = listOf(DatedSectionTimes(date, date, times))) }
            .getOrThrow()

        courses.deleteCoursesBySemester(course.semesterId)
        assertEquals(emptyList<Course>(), courses.getCoursesBySemester(course.semesterId).first())
        assertEquals(schedule.copy(datedSectionTimes = listOf(DatedSectionTimes(date, date, times))),
            calendar.observePolicy(course.semesterId).first())
        assertEquals(listOf(foreignRule), calendar.observePolicy(foreign.semesterId).first().occurrenceOverrides)

        courses.deleteAllCourses()
        assertEquals(emptyList<Course>(), courses.getAllCourses().first())
        assertEquals(schedule, calendar.observePolicy(foreign.semesterId).first())
    }

    /** 策略保存失败时，课程删除必须随同事务回滚。 */
    @Test
    fun failedRuleCleanupRollsBackCourseDelete() = runBlocking {
        val semesterId = course.semesterId
        val initial = CourseCalendarPolicy(occurrenceOverrides = listOf(CourseOccurrenceOverride("cancel", course.id, date)))
        calendar.savePolicy(semesterId, initial).getOrThrow()
        database.openHelper.writableDatabase.execSQL(
            """CREATE TRIGGER reject_calendar_update BEFORE UPDATE ON course_calendar_policies
                BEGIN SELECT RAISE(ABORT, 'test calendar failure'); END""",
        )

        assertTrue(runCatching { courses.deleteCourseById(course.id) }.isFailure)
        assertEquals(course, courses.getCourseById(course.id))
        assertEquals(initial, calendar.observePolicy(semesterId).first())
    }

    private suspend fun insertSemester(name: String): Long = database.semesterDao().insertSemester(
        SemesterEntity(profileId = 1L, name = name, startDate = date.atStartOfDay(zone).toInstant().toEpochMilli(), weekCount = 8),
    )

    private suspend fun insertCourse(semesterId: Long, name: String): Course {
        val newCourse = Course(semesterId = semesterId, name = name, dayOfWeek = 1, startSection = 1,
            duration = 1, startWeek = 1, endWeek = 8)
        return newCourse.copy(id = database.courseDao().insertCourse(newCourse.toEntity()))
    }
}

/** Room 用例复用生产失效边界，以无文件的存储替身组装原有测试场景。 */
internal fun scheduleMutationTestRuntime(activeStore: ActiveProfileSelectionStore): StartupSnapshotRuntime =
    StartupSnapshotRuntime(
        repository = object : StartupSnapshotRepository {
            override suspend fun read(expectedProfileId: Long?, nowEpochMillis: Long, expectedZoneId: String) =
                StartupSnapshotReadResult.Missing

            override suspend fun replace(snapshot: StartupSnapshot): Boolean = false

            override suspend fun invalidate() = Unit
        },
        activeProfileSelectionStore = activeStore,
        nowEpochMillis = System::currentTimeMillis,
        zoneId = { ZoneId.systemDefault().id },
    )
