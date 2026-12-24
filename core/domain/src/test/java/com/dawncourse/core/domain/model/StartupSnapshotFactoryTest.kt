package com.dawncourse.core.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class StartupSnapshotFactoryTest {

    @Test
    fun `creates minimal signed snapshot from stable live timetable`() {
        val snapshot = createStartupSnapshot(
            activeContext = ActiveTimetableContext(
                profile = TimetableProfile(
                    id = 9L,
                    uuid = "profile-nine",
                    name = "不应进入快照",
                    activeSemesterId = 17L,
                ),
                semester = Semester(
                    id = 17L,
                    profileId = 9L,
                    name = "2026 秋",
                    startDate = 1_780_000_000_000L,
                    weekCount = 18,
                ),
            ),
            courses = listOf(
                Course(
                    id = 2L,
                    semesterId = 17L,
                    name = "高等数学",
                    teacher = "张老师",
                    location = "A101",
                    dayOfWeek = 1,
                    startSection = 1,
                    duration = 2,
                    startWeek = 1,
                    endWeek = 18,
                    weekType = Course.WEEK_TYPE_ODD,
                    color = "#aabbcc",
                    note = "不应进入快照",
                    originId = 99L,
                    isModified = true,
                ),
            ),
            settings = AppSettings(
                dividerColor = "#112233",
                sectionTimes = listOf(SectionTime("08:00", "08:45")),
                enableWebDavAutoSync = true,
                lastImportUrl = "https://not-in-snapshot.example",
                backgroundBrightness = 1.5f,
                backgroundBlur = 24f,
                wallpaperScale = 1.75f,
                wallpaperBlurEffect = WallpaperBlurEffect.HORIZONTAL,
                wallpaperPositionX = 0.2f,
                wallpaperPositionY = 0.8f,
                wallpaperTextMode = WallpaperTextMode.BLACK,
            ),
            createdAtEpochMillis = 1_780_000_000_000L,
            zoneId = "Asia/Shanghai",
        )

        assertEquals(9L, snapshot.profile.id)
        assertEquals("profile-nine", snapshot.profile.uuid)
        assertEquals(17L, snapshot.semester?.id)
        assertEquals("高等数学", snapshot.courses.single().name)
        assertEquals(StartupSnapshotWeekType.ODD, snapshot.courses.single().weekType)
        assertEquals("#112233", snapshot.visualSettings.dividerColor)
        assertEquals(1.5f, snapshot.visualSettings.backgroundBrightness, 0f)
        assertEquals(24f, snapshot.visualSettings.backgroundBlur, 0f)
        assertEquals(1.75f, snapshot.visualSettings.wallpaperScale, 0f)
        assertEquals(StartupSnapshotWallpaperBlurEffect.HORIZONTAL, snapshot.visualSettings.wallpaperBlurEffect)
        assertEquals(0.2f, snapshot.visualSettings.wallpaperPositionX, 0f)
        assertEquals(0.8f, snapshot.visualSettings.wallpaperPositionY, 0f)
        assertEquals(StartupSnapshotWallpaperTextMode.BLACK, snapshot.visualSettings.wallpaperTextMode)
        assertEquals(StartupSnapshot.TTL_MILLIS, snapshot.expiresAtEpochMillis - snapshot.createdAtEpochMillis)
        assertEquals(StartupSnapshotRevision.create(snapshot), snapshot.revision)
    }

    @Test
    fun `live visual and course changes create independent snapshot revisions`() {
        val context = ActiveTimetableContext(
            profile = TimetableProfile(id = 9L, uuid = "profile-nine", name = "课表", activeSemesterId = 17L),
            semester = Semester(
                id = 17L,
                profileId = 9L,
                name = "2026 秋",
                startDate = 1_780_000_000_000L,
                weekCount = 18,
            ),
        )
        val course = Course(
            id = 2L,
            semesterId = 17L,
            name = "高等数学",
            dayOfWeek = 1,
            startSection = 1,
            duration = 2,
            startWeek = 1,
            endWeek = 18,
        )
        val baseline = createStartupSnapshot(context, listOf(course), AppSettings(), 1_000L, "Asia/Shanghai")
        val changedVisual = createStartupSnapshot(context, listOf(course), AppSettings(dividerColor = "#000000"), 1_000L, "Asia/Shanghai")
        val changedCourse = createStartupSnapshot(context, listOf(course.copy(name = "线性代数")), AppSettings(), 1_000L, "Asia/Shanghai")

        assertNotEquals(baseline.revision, changedVisual.revision)
        assertNotEquals(baseline.revision, changedCourse.revision)
    }

    @Test
    fun `cold snapshot projects aliases before omitting course protection fields`() {
        val context = ActiveTimetableContext(
            profile = TimetableProfile(id = 9L, uuid = "profile-nine", name = "课表", activeSemesterId = 17L),
            semester = Semester(id = 17L, profileId = 9L, name = "秋季", startDate = 1L, weekCount = 18),
        )
        val original = Course(id = 2L, semesterId = 17L, name = "合成课程", teacher = "甲", location = "本部 J3-413",
            dayOfWeek = 1, startSection = 1, duration = 2, startWeek = 1, endWeek = 16)
        val roomAlias = original.copy(id = 3L, location = "J3-413")
        val enrichedTeacher = roomAlias.copy(teacher = "甲 教学班:01 考核方式:考试")
        for (alias in listOf(roomAlias, enrichedTeacher)) {
            val projected = createStartupSnapshot(context, listOf(alias, original), AppSettings(), 1L, "Asia/Shanghai")
            assertEquals(listOf(2L), projected.courses.map { it.id })

            for (protected in listOf(alias.copy(locallyEdited = true), alias.copy(note = "我的备注"), alias.copy(originId = 2))) {
                val snapshot = createStartupSnapshot(context, listOf(original, protected), AppSettings(), 1L, "Asia/Shanghai")
                assertEquals(listOf(2L, 3L), snapshot.courses.map { it.id })
            }

            val settings = AppSettings(courseShortNames = mapOf(alias.id to "自定义简称"))
            val named = createStartupSnapshot(context, listOf(original, alias), settings, 1L, "Asia/Shanghai")
            assertEquals(listOf(2L, 3L), named.courses.map { it.id })
        }

        val otherClass = enrichedTeacher.copy(id = 4L, teacher = "甲 教学班:02 考核方式:考试")
        val conflicted = createStartupSnapshot(
            context, listOf(original, enrichedTeacher, otherClass), AppSettings(), 1L, "Asia/Shanghai",
        )
        assertEquals(listOf(2L, 3L, 4L), conflicted.courses.map { it.id })
    }

    @Test
    fun `unknown live week type is not silently rewritten into a snapshot`() {
        val context = ActiveTimetableContext(
            profile = TimetableProfile(id = 9L, uuid = "profile-nine", name = "课表", activeSemesterId = 17L),
            semester = Semester(id = 17L, profileId = 9L, name = "2026 秋", startDate = 1L, weekCount = 18),
        )
        val invalidCourse = Course(
            id = 2L,
            semesterId = 17L,
            name = "高等数学",
            dayOfWeek = 1,
            startSection = 1,
            duration = 2,
            startWeek = 1,
            endWeek = 18,
            weekType = 99,
        )

        assertThrows(IllegalArgumentException::class.java) {
            createStartupSnapshot(context, listOf(invalidCourse), AppSettings(), 1_000L, "Asia/Shanghai")
        }
    }
}
