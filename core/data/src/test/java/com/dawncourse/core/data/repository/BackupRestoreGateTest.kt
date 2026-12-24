package com.dawncourse.core.data.repository

import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.LocalBackupData
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.model.SyncProviderType
import com.dawncourse.core.domain.model.SyncSourceBinding
import com.dawncourse.core.domain.model.TeachingDayOverride
import com.dawncourse.core.domain.model.TimetableProfile
import com.dawncourse.core.domain.model.WallpaperBlurEffect
import com.dawncourse.core.domain.model.WallpaperMode
import com.dawncourse.core.domain.model.WallpaperTextMode
import com.dawncourse.core.domain.model.WebDavBackup
import com.google.gson.Gson
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 备份在任何破坏性 Room 操作前的共享 fail-closed 门禁。 */
class BackupRestoreGateTest {
    private val gson = Gson()

    @Test
    fun legacyLocalAndWebDavBackupsKeepWallpaperAndDefaultMissingFields() {
        val json = """
            {
              "version":2,
              "exportTime":1,
              "lastModified":1,
              "appVersionName":"test",
              "settings":{
                "wallpaperUri":"content://wallpaper/legacy",
                "blurredWallpaperUri":"file:///legacy-blur.jpg",
                "wallpaperMode":"FILL",
                "backgroundBlur":42,
                "backgroundBrightness":0.75,
                "wallpaperScale":1.75,
                "wallpaperBlurEffect":"HORIZONTAL"
              },
              "semesters":[{"id":1,"name":"学期","startDate":1,"weekCount":20}],
              "courses":[],
              "selectedSemesterId":0
            }
        """.trimIndent()
        val local = calendarGson.fromJson(json, LocalBackupData::class.java)
        val webDav = calendarGson.fromJson(json, WebDavBackup::class.java)
        val expected = AppSettings(
            wallpaperUri = "content://wallpaper/legacy",
            blurredWallpaperUri = "file:///legacy-blur.jpg",
            wallpaperMode = WallpaperMode.FILL,
            backgroundBlur = 42f,
            backgroundBrightness = 0.75f,
            wallpaperScale = 1.75f,
            wallpaperBlurEffect = WallpaperBlurEffect.HORIZONTAL,
            wallpaperPositionX = 0.5f,
            wallpaperPositionY = 0.5f,
            wallpaperTextMode = WallpaperTextMode.AUTO,
        )
        assertEquals(expected, BackupPayloadValidator.validate(local.toRestorePayload()).settings)
        assertEquals(expected, BackupPayloadValidator.validate(webDav.toRestorePayload()).settings)
    }

    @Test
    fun invalidWallpaperVisualSettingsFailBeforeCommit() = runBlocking {
        val settings = listOf(0.49f, 2.51f, Float.NaN, Float.POSITIVE_INFINITY).map {
            AppSettings(wallpaperScale = it)
        } + listOf(
            AppSettings(wallpaperPositionX = -0.01f),
            AppSettings(wallpaperPositionX = Float.NaN),
            AppSettings(wallpaperPositionY = 1.01f),
            AppSettings(wallpaperPositionY = Float.POSITIVE_INFINITY),
            calendarGson.fromJson("""{"wallpaperBlurEffect":"UNKNOWN"}""", AppSettings::class.java),
            calendarGson.fromJson("""{"wallpaperTextMode":"UNKNOWN"}""", AppSettings::class.java),
            calendarGson.fromJson("""{"wallpaperTextMode":null}""", AppSettings::class.java),
        )
        for (invalid in settings) {
            var commitCalled = false
            val result = BackupRestoreGate.validateThenCommit(validPayload(settings = invalid)) {
                commitCalled = true
            }
            assertTrue(result.isFailure)
            assertFalse(commitCalled)
        }
    }

    @Test
    fun jsonNullSettingsFailsBeforeCommit() = runBlocking {
        val backup = calendarGson.fromJson(
            """
                {
                  "version":2,
                  "exportTime":1,
                  "appVersionName":"test",
                  "settings":null,
                  "semesters":[{"id":1,"name":"学期","startDate":1,"weekCount":20}],
                  "courses":[],
                  "selectedSemesterId":0
                }
            """.trimIndent(),
            LocalBackupData::class.java
        )
        var commitCalled = false

        val result = BackupRestoreGate.validateThenCommit(backup.toRestorePayload()) {
            commitCalled = true
        }

        assertTrue(result.isFailure)
        assertFalse(commitCalled)
    }

    @Test
    fun futureVersionFailsBeforeCommit() = runBlocking {
        var commitCalled = false
        val result = BackupRestoreGate.validateThenCommit(validPayload(version = 5)) {
            commitCalled = true
        }

        assertTrue(result.isFailure)
        assertFalse(commitCalled)
    }

    @Test
    fun nullSettingsFailsBeforeCommit() = runBlocking {
        var commitCalled = false
        val result = BackupRestoreGate.validateThenCommit(validPayload(settings = null)) {
            commitCalled = true
        }

        assertTrue(result.isFailure)
        assertFalse(commitCalled)
    }

    @Test
    fun danglingCourseReferenceFailsBeforeCommit() = runBlocking {
        var commitCalled = false
        val result = BackupRestoreGate.validateThenCommit(
            validPayload(courses = listOf(course(id = 21L, semesterId = 404L)))
        ) {
            commitCalled = true
        }

        assertTrue(result.isFailure)
        assertFalse(commitCalled)
    }

    @Test
    fun legacyDuplicateCourseBusinessKeyKeepsLowestIdBeforeRestore() = runBlocking {
        var committedCourses: List<Course>? = null
        val result = BackupRestoreGate.validateThenCommit(
            validPayload(
                courses = listOf(
                    course(id = 22L, semesterId = 1L, name = "重复课程"),
                    course(id = 21L, semesterId = 1L, name = "重复课程"),
                ),
            ),
        ) { validated ->
            committedCourses = validated.courses
        }

        assertTrue(result.isSuccess)
        assertEquals(listOf(21L), committedCourses?.map(Course::id))
    }

    @Test
    fun v4BackupRetainsDifferentTeacherLocationAndTheOriginalSelfOrigin() = runBlocking {
        val profile = TimetableProfile(
            id = 7L,
            uuid = "d8b80996-3127-4a4f-a348-ae9110805f56",
            name = "主课表",
            activeSemesterId = 11L,
        )
        var committedCourses: List<Course>? = null

        val result = BackupRestoreGate.validateThenCommit(
            validPayload(
                version = 4,
                semesters = listOf(semester(id = 11L, profileId = 7L)),
                courses = listOf(
                    course(id = 42L, semesterId = 11L, originId = 42L, name = "重复课程"),
                    course(id = 40L, semesterId = 11L, originId = 40L, name = "重复课程"),
                    course(id = 41L, semesterId = 11L, originId = 41L, name = "重复课程")
                        .copy(teacher = "李老师", location = "B202", color = "#223344", note = "实验班"),
                ),
                selectedSemesterId = null,
                profiles = listOf(profile),
                sourceBindings = emptyList(),
                activeProfileId = 7L,
            ),
        ) { validated ->
            committedCourses = validated.courses
        }

        assertTrue(result.isSuccess)
        assertEquals(listOf(40L, 41L), committedCourses?.map(Course::id))
        assertEquals(listOf(40L, 41L), committedCourses?.map(Course::originId))
        assertEquals("实验班", committedCourses?.last()?.note)
    }

    @Test
    fun referencedSelfOriginAnchorKeepsAdjustmentFamily() = runBlocking {
        var committedCourses: List<Course>? = null
        val result = BackupRestoreGate.validateThenCommit(
            validPayload(
                courses = listOf(
                    course(id = 40L, semesterId = 1L, originId = 40L, name = "调课家族"),
                    course(
                        id = 41L,
                        semesterId = 1L,
                        originId = 40L,
                        isModified = true,
                        name = "调课家族",
                    ),
                ),
            ),
        ) { validated ->
            committedCourses = validated.courses
        }

        assertTrue(result.isSuccess)
        assertEquals(listOf(40L, 40L), committedCourses?.map(Course::originId))
    }

    @Test
    fun legacyBackupRestoreCollapsesCampusPrefixAndEnrichedTeacherDuplicatesSafely() = runBlocking {
        val profile = TimetableProfile(
            id = 1L,
            uuid = "42687a1b-fcb3-46b0-b095-8d52ba548ef8",
            name = "默认课表",
            activeSemesterId = 5L,
        )
        val cleanLab = course(id = 134L, semesterId = 5L, name = "单片机应用技术★").copy(
            teacher = "刘敏",
            location = "本部 S1--301传感器与工程测试实验室",
            dayOfWeek = 2,
            startSection = 3,
            startWeek = 5,
            endWeek = 8,
        )
        val dirtyLab = cleanLab.copy(
            id = 120L, // 即便脏行 ID 更小，仍保留干净记录。
            teacher = "刘敏 教学班:单片机应用技术-0002 教学班组成:24-2 考核方式:未安排 课程学时组成:讲课:32",
            location = "S1--301传感器与工程测试实验室",
        )
        val otherCampus = course(id = 200L, semesterId = 5L, name = "信号与系统").copy(
            teacher = "赵老师",
            location = "望江校区 综合教学楼A201",
            dayOfWeek = 3,
            startSection = 1,
        )
        val otherCampusShort = otherCampus.copy(id = 201L, location = "综合教学楼A201")
        // 含自定义简称保护的记录不参与折叠。
        val protectedA = course(id = 300L, semesterId = 5L, name = "工程伦理").copy(
            teacher = "钱老师",
            location = "南校区 B101",
            dayOfWeek = 5,
            startSection = 1,
        )
        val protectedB = protectedA.copy(id = 301L, location = "B101")

        var committedCourses: List<Course>? = null
        val result = BackupRestoreGate.validateThenCommit(
            validPayload(
                version = 4,
                settings = AppSettings(courseShortNames = mapOf(301L to "伦理")),
                semesters = listOf(semester(id = 5L, profileId = 1L)),
                courses = listOf(dirtyLab, cleanLab, otherCampus, otherCampusShort, protectedA, protectedB),
                selectedSemesterId = null,
                profiles = listOf(profile),
                sourceBindings = emptyList(),
                activeProfileId = 1L,
            ),
        ) { validated ->
            committedCourses = validated.courses
        }

        assertTrue(result.isSuccess)
        assertEquals(setOf(134L, 200L, 300L, 301L), committedCourses?.map(Course::id)?.toSet())
    }

    @Test
    fun v5JsonRoundTripPreservesCourseWithCalendarOverrideAndRejectsCrossSemesterReference() {
        val date = java.time.LocalDate.parse("2026-09-07")
        val profile = TimetableProfile(7L, "d8b80996-3127-4a4f-a348-ae9110805f56", "主课表", 11L)
        val policy = com.dawncourse.core.domain.model.CourseCalendarPolicy(
            teachingDayOverrides = listOf(
                TeachingDayOverride(date.plusDays(2), note = "运动会\n全日停课"),
                TeachingDayOverride(date.plusDays(3)),
            ),
            occurrenceOverrides = listOf(com.dawncourse.core.domain.model.CourseOccurrenceOverride(
                id = "change-room", courseId = 22L, originalDate = date, actualDate = date.plusDays(1),
                startTime = java.time.LocalTime.NOON, endTime = java.time.LocalTime.of(13, 0), location = "A101",
            )),
        )
        val backup = com.dawncourse.core.domain.model.LocalBackupData(
            exportTime = 1L, appVersionName = "2.0.0.00",
            settings = AppSettings(
                courseShortNames = mapOf(22L to "  数学:甲  ", 99L to "已删除课程"),
                wallpaperScale = 2.5f,
                wallpaperBlurEffect = WallpaperBlurEffect.VERTICAL,
                backgroundBrightness = 1.5f,
                wallpaperPositionX = 0.125f,
                wallpaperPositionY = 1f,
                wallpaperTextMode = WallpaperTextMode.BLACK,
            ),
            semesters = listOf(semester(11L, profileId = 7L), semester(12L, profileId = 7L)),
            courses = listOf(course(21L, 11L, name = "数学"), course(22L, 11L, name = "数学").copy(locallyEdited = true)),
            sourceBindings = emptyList(), profiles = listOf(profile), activeProfileId = 7L,
            calendarPolicies = listOf(com.dawncourse.core.domain.model.SemesterCalendarPolicy(11L, policy)),
        )
        val json = calendarGson.toJson(backup)
        val decoded = calendarGson.fromJson(json, com.dawncourse.core.domain.model.LocalBackupData::class.java)
        val validated = BackupPayloadValidator.validate(decoded.toRestorePayload())
        val expectedSettings = backup.settings.copy(courseShortNames = mapOf(22L to "数学:甲"))
        assertEquals(expectedSettings, validated.settings)
        assertEquals(backup.calendarPolicies, validated.calendarPolicies)
        val webDav = WebDavBackup(
            lastModified = 1L, settings = backup.settings, semesters = backup.semesters, courses = backup.courses,
            sourceBindings = backup.sourceBindings, profiles = backup.profiles, activeProfileId = backup.activeProfileId,
            calendarPolicies = backup.calendarPolicies,
        )
        val decodedWebDav = calendarGson.fromJson(calendarGson.toJson(webDav), WebDavBackup::class.java)
        val validatedWebDav = BackupPayloadValidator.validate(decodedWebDav.toRestorePayload())
        assertEquals(backup.calendarPolicies, validatedWebDav.calendarPolicies)
        assertEquals(expectedSettings, validatedWebDav.settings)
        assertEquals(listOf(21L, 22L), validated.courses.map { it.id })
        assertTrue(validated.courses.single { it.id == 22L }.locallyEdited)
        val wrongSemester = decoded.copy(
            calendarPolicies = listOf(com.dawncourse.core.domain.model.SemesterCalendarPolicy(12L, policy)),
        )
        assertTrue(runCatching { BackupPayloadValidator.validate(wrongSemester.toRestorePayload()) }.isFailure)
        val dangling = policy.occurrenceOverrides.single().copy(id = "orphan", courseId = 99L)
        val recoverable = decoded.copy(calendarPolicies = listOf(com.dawncourse.core.domain.model.SemesterCalendarPolicy(
            11L, policy.copy(occurrenceOverrides = policy.occurrenceOverrides + dangling),
        )))
        val cleaned = BackupPayloadValidator.validate(recoverable.toRestorePayload())
        assertEquals(1, cleaned.droppedOccurrenceOverrideCount)
        assertEquals(backup.calendarPolicies, cleaned.calendarPolicies)
        assertEquals(backup.courses, cleaned.courses)
    }

    @Test
    fun oldBackupSettingsWithoutShortNamesUsesOriginalCourseNames() {
        val settings = gson.fromJson("{}", AppSettings::class.java)
        assertEquals(emptyMap<Long, String>(), settings.courseShortNames)
    }

    @Test
    fun calendarJsonKeepsOriginalAndCopiedOccurrenceRulesIndependent() {
        val date = java.time.LocalDate.parse("2026-09-07")
        val original = com.dawncourse.core.domain.model.CourseOccurrenceOverride("original", 21L, date)
        val variant = "day-${date.plusDays(1)}"
        val copy = original.copy(id = "copy", actualDate = date.plusDays(1), sourceVariant = variant)
        val policy = com.dawncourse.core.domain.model.CourseCalendarPolicy(occurrenceOverrides = listOf(original, copy))
        val json = calendarGson.toJson(policy)
        assertTrue(!json.contains("\"sourceVariant\":null"))
        val decoded = calendarGson.fromJson(json, com.dawncourse.core.domain.model.CourseCalendarPolicy::class.java)
        assertEquals(listOf(null, variant), decoded.occurrenceOverrides.map { it.sourceVariant })
        validateCalendarPolicy(decoded) { it == 21L }
        val duplicate = decoded.copy(occurrenceOverrides = listOf(original, copy, copy.copy(id = "duplicate")))
        assertTrue(runCatching { validateCalendarPolicy(duplicate) { it == 21L } }.isFailure)
        val invalid = decoded.copy(occurrenceOverrides = listOf(copy.copy(additional = true)))
        assertTrue(runCatching { validateCalendarPolicy(invalid) { it == 21L } }.isFailure)
    }

    @Test
    fun duplicateCourseIdsStillFailBeforeDestructiveRestore() = runBlocking {
        var commitCalled = false
        val result = BackupRestoreGate.validateThenCommit(
            validPayload(
                courses = listOf(
                    course(id = 21L, semesterId = 1L, name = "课程 A"),
                    course(id = 21L, semesterId = 1L, name = "课程 B"),
                ),
            ),
        ) { commitCalled = true }

        assertTrue(result.isFailure)
        assertFalse(commitCalled)
    }

    @Test
    fun v2NullAndInvalidPositiveSelectionFailBeforeCommit() = runBlocking {
        var commitCount = 0

        val missing = BackupRestoreGate.validateThenCommit(validPayload(selectedSemesterId = null)) {
            commitCount += 1
        }
        val invalid = BackupRestoreGate.validateThenCommit(validPayload(selectedSemesterId = 99L)) {
            commitCount += 1
        }

        assertTrue(missing.isFailure)
        assertTrue(invalid.isFailure)
        assertEquals(0, commitCount)
    }

    @Test
    fun v1LegacySelectionIsResolvedBeforeCommit() = runBlocking {
        var selectedDuringCommit: Long? = null
        val payload = validPayload(
            version = 1,
            selectedSemesterId = null,
            semesters = listOf(
                semester(id = 8L, isCurrent = true),
                semester(id = 2L, isCurrent = true)
            ),
            courses = listOf(course(id = 21L, semesterId = 2L))
        )

        val result = BackupRestoreGate.validateThenCommit(payload) { validated ->
            selectedDuringCommit = validated.selectedSemesterId
        }

        assertTrue(result.isSuccess)
        assertEquals(2L, selectedDuringCommit)
    }

    @Test
    fun v2ExplicitZeroCommitsAsNoSelection() = runBlocking {
        var committed = false
        val result = BackupRestoreGate.validateThenCommit(validPayload(selectedSemesterId = 0L)) { validated ->
            committed = true
            assertNull(validated.selectedSemesterId)
        }

        assertTrue(result.isSuccess)
        assertTrue(committed)
    }

    @Test
    fun canonicalV4PreservesProfileSelectionAndSourceBinding() = runBlocking {
        val profile = TimetableProfile(
            id = 7L,
            uuid = "d8b80996-3127-4a4f-a348-ae9110805f56",
            name = "主课表",
            activeSemesterId = 11L,
        )
        val binding = SyncSourceBinding(
            sourceBindingId = "source-1",
            profileId = 7L,
            semesterId = 11L,
            provider = SyncProviderType.ZF,
            createdAt = 1L,
            updatedAt = 2L,
        )

        val result = BackupRestoreGate.validateThenCommit(
            validPayload(
                version = 4,
                semesters = listOf(semester(id = 11L, profileId = 7L)),
                courses = listOf(course(id = 21L, semesterId = 11L)),
                selectedSemesterId = null,
                profiles = listOf(profile),
                sourceBindings = listOf(binding),
                activeProfileId = 7L,
            ),
        ) { validated ->
            assertEquals(7L, validated.activeProfileId)
            assertEquals(11L, validated.selectedSemesterId)
            assertEquals(listOf(profile), validated.profiles)
            assertEquals(listOf(binding), validated.sourceBindings)
        }

        assertTrue(result.isSuccess)
    }

    @Test
    fun crossProfileOriginReferenceFailsBeforeCommit() = runBlocking {
        var commitCalled = false
        val result = BackupRestoreGate.validateThenCommit(
            validPayload(
                version = 4,
                semesters = listOf(
                    semester(id = 11L, profileId = 7L),
                    semester(id = 22L, profileId = 8L),
                ),
                courses = listOf(
                    course(id = 100L, semesterId = 11L),
                    course(id = 200L, semesterId = 22L, originId = 100L),
                ),
                selectedSemesterId = null,
                profiles = listOf(
                    TimetableProfile(7L, "d8b80996-3127-4a4f-a348-ae9110805f56", "A", 11L),
                    TimetableProfile(8L, "c8335904-33f5-4754-90a5-e289cb74b04b", "B", 22L),
                ),
                sourceBindings = emptyList(),
                activeProfileId = 7L,
            )
        ) { commitCalled = true }

        assertTrue(result.isFailure)
        assertFalse(commitCalled)
    }

    @Test
    fun sameOriginFamilyAcrossSemestersFailsBeforeCommitEvenWhenAnchorIsDangling() = runBlocking {
        var commitCalled = false
        val result = BackupRestoreGate.validateThenCommit(
            validPayload(
                version = 4,
                semesters = listOf(
                    semester(id = 11L, profileId = 7L),
                    semester(id = 12L, profileId = 7L),
                ),
                courses = listOf(
                    course(id = 201L, semesterId = 11L, originId = 999L),
                    course(id = 202L, semesterId = 12L, originId = 999L),
                ),
                selectedSemesterId = null,
                profiles = listOf(
                    TimetableProfile(7L, "d8b80996-3127-4a4f-a348-ae9110805f56", "A", 11L),
                ),
                sourceBindings = emptyList(),
                activeProfileId = 7L,
            )
        ) { commitCalled = true }

        assertTrue(result.isFailure)
        assertFalse(commitCalled)
    }

    @Test
    fun danglingOriginFamilyInsideOneSemesterRemainsCompatible() = runBlocking {
        val result = BackupRestoreGate.validateThenCommit(
            validPayload(
                version = 4,
                semesters = listOf(semester(id = 11L, profileId = 7L)),
                courses = listOf(
                    course(id = 201L, semesterId = 11L, originId = 999L),
                    course(id = 202L, semesterId = 11L, originId = 999L),
                ),
                selectedSemesterId = null,
                profiles = listOf(
                    TimetableProfile(7L, "d8b80996-3127-4a4f-a348-ae9110805f56", "A", 11L),
                ),
                sourceBindings = emptyList(),
                activeProfileId = 7L,
            )
        ) { }

        assertTrue(result.isSuccess)
    }

    private fun validPayload(
        version: Int = 2,
        settings: AppSettings? = AppSettings(),
        semesters: List<Semester>? = listOf(semester(id = 1L)),
        courses: List<Course>? = listOf(course(id = 21L, semesterId = 1L)),
        selectedSemesterId: Long? = 1L,
        profiles: List<TimetableProfile>? = null,
        sourceBindings: List<SyncSourceBinding>? = null,
        activeProfileId: Long? = null,
    ): BackupRestorePayload = BackupRestorePayload(
        version = version,
        timestamp = 1L,
        settings = settings,
        semesters = semesters,
        courses = courses,
        selectedSemesterId = selectedSemesterId,
        profiles = profiles,
        sourceBindings = sourceBindings,
        activeProfileId = activeProfileId,
    )

    private fun semester(
        id: Long,
        isCurrent: Boolean = false,
        profileId: Long = 1L,
    ) = Semester(
        id = id,
        profileId = profileId,
        name = "学期$id",
        startDate = 1L,
        weekCount = 20,
        isCurrent = isCurrent
    )

    private fun course(
        id: Long,
        semesterId: Long,
        originId: Long = 0L,
        isModified: Boolean = false,
        name: String = "课程$id",
    ) = Course(
        id = id,
        semesterId = semesterId,
        name = name,
        dayOfWeek = 1,
        startSection = 1,
        duration = 2,
        startWeek = 1,
        endWeek = 16,
        isModified = isModified,
        originId = originId,
    )
}
