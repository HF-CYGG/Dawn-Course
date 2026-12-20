package com.dawncourse.feature.timetable

import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.CourseOccurrence
import com.dawncourse.core.domain.model.SectionTime
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.model.TeachingDayOverride
import com.dawncourse.core.domain.repository.CourseCalendarRepository
import com.dawncourse.core.domain.repository.SettingsRepository
import com.dawncourse.core.domain.repository.TimetableProfileRepository
import com.dawncourse.core.domain.usecase.ResolveCourseOccurrencesUseCase
import java.lang.reflect.Proxy
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScopedCourseDetailLoaderTest {
    @Test
    fun detailReopensTheNamedAliasOnTheCopiedTeachingDay() = runBlocking {
        val zone = ZoneId.systemDefault()
        val monday = LocalDate.of(2026, 9, 7)
        val copiedDay = monday.plusDays(2)
        val semester = Semester(5, 7, "合成学期", monday.atStartOfDay(zone).toInstant().toEpochMilli(), 16)
        val original = Course(
            id = 21, semesterId = semester.id, name = "合成课程", teacher = "甲", location = "本部 J3-413",
            dayOfWeek = 1, startSection = 1, duration = 1, startWeek = 1, endWeek = 16, color = "#112233",
        )
        val named = original.copy(id = 22, color = "#445566")
        val courses = listOf(original, named)
        val settings = AppSettings(
            courseShortNames = mapOf(named.id to "自定义简称"),
            sectionTimes = listOf(SectionTime("08:00", "09:00")),
        )
        val policy = CourseCalendarPolicy(
            teachingDayOverrides = listOf(TeachingDayOverride(copiedDay, teachingDate = monday)),
        )
        val resolve = ResolveCourseOccurrencesUseCase()
        val variant = "day-$copiedDay"
        val ordinary = resolve(semester, courses, copiedDay, copiedDay, zone, settings.sectionTimes, policy)
        assertEquals(original.id, ordinary.single().id.courseId)

        val profiles = readOnlyRepository<TimetableProfileRepository> { method, arguments ->
            check(method == "observeSemesters")
            flowOf(if (arguments.single() == semester.profileId) listOf(semester) else emptyList())
        }
        val preferences = readOnlyRepository<SettingsRepository> { method, _ ->
            check(method == "getSettings")
            flowOf(settings)
        }
        val calendar = object : CourseCalendarRepository by readOnlyRepository<CourseCalendarRepository>({ method, _ ->
            error("意外调用 $method")
        }) {
            override suspend fun readOccurrences(
                semesterId: Long,
                firstDate: LocalDate,
                lastDate: LocalDate,
                zoneId: ZoneId,
                sectionTimes: List<SectionTime>,
                protectedCourseIds: Set<Long>,
            ): Result<List<CourseOccurrence>> {
                assertEquals(semester.id, semesterId)
                return Result.success(
                    resolve(semester, courses, firstDate, lastDate, zoneId, sectionTimes, policy, protectedCourseIds),
                )
            }
        }
        val loader = ScopedCourseDetailLoader(profiles, preferences, calendar)

        val actual = loader.load(semester.profileId, semester.id, named.id, monday, copiedDay, variant)
        assertEquals(named.id, actual?.id?.courseId)
        assertEquals(copiedDay, actual?.actualDate)
        assertEquals(monday, actual?.id?.originalDate)
        assertEquals(variant, actual?.id?.variant)
        assertNull(loader.load(semester.profileId + 1, semester.id, named.id, monday, copiedDay, variant))
        assertNull(loader.load(semester.profileId, semester.id, named.id, monday, copiedDay, null))
        assertNull(loader.load(semester.profileId, semester.id, named.id, monday, copiedDay.plusDays(1), variant))
    }

    /** 其余接口没有调用方，意外调用时直接使回归失败。 */
    private inline fun <reified T : Any> readOnlyRepository(
        crossinline read: (String, Array<out Any?>) -> Any,
    ): T = T::class.java.cast(Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
        read(method.name, args.orEmpty())
    })
}
