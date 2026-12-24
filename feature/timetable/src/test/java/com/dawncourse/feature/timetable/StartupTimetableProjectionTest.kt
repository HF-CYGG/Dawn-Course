package com.dawncourse.feature.timetable

import com.dawncourse.core.domain.model.StartupSnapshot
import com.dawncourse.core.domain.model.StartupSnapshotCourse
import com.dawncourse.core.domain.model.StartupSnapshotDividerType
import com.dawncourse.core.domain.model.StartupSnapshotFontStyle
import com.dawncourse.core.domain.model.StartupSnapshotProfile
import com.dawncourse.core.domain.model.StartupSnapshotRevision
import com.dawncourse.core.domain.model.StartupSnapshotSemester
import com.dawncourse.core.domain.model.StartupSnapshotThemeMode
import com.dawncourse.core.domain.model.StartupSnapshotVisualSettings
import com.dawncourse.core.domain.model.StartupSnapshotWallpaperBlurEffect
import com.dawncourse.core.domain.model.StartupSnapshotWallpaperMode
import com.dawncourse.core.domain.model.StartupSnapshotWeekType
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.WallpaperBlurEffect
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class StartupTimetableProjectionTest {

    @Test
    fun `projects snapshot courses settings and current week using snapshot zone`() {
        val snapshot = snapshot(
            startDate = LocalDate.of(2026, 9, 7)
                .atStartOfDay(ZoneId.of("Asia/Shanghai"))
                .toInstant()
                .toEpochMilli(),
        )

        val presentation = snapshot.toStartupTimetablePresentation(LocalDate.of(2026, 9, 15))

        assertEquals(2, presentation.currentWeek)
        assertEquals(16, presentation.totalWeeks)
        assertEquals("线性代数", presentation.courses.single().name)
        assertEquals("#123456", presentation.settings.dividerColor)
        assertEquals(16, presentation.settings.cardCornerRadius)
        assertEquals(64, presentation.settings.courseItemHeightDp)
        assertEquals(1.25f, presentation.settings.wallpaperScale, 0f)
        assertEquals(1.35f, presentation.settings.backgroundBrightness, 0f)
        assertEquals(WallpaperBlurEffect.VERTICAL, presentation.settings.wallpaperBlurEffect)
        assertEquals(Course.WEEK_TYPE_ODD, presentation.courses.single().weekType)
        assertEquals(42L, presentation.items.single().course.id)
        assertEquals(false, presentation.items.single().isCurrentWeek)
        assertEquals(2, presentation.items.single().safeDayOfWeek)
        assertEquals(3, presentation.items.single().safeStartSection)
    }

    @Test
    fun `returns pre term state before snapshot semester begins`() {
        val snapshot = snapshot(
            startDate = LocalDate.of(2026, 9, 7)
                .atStartOfDay(ZoneId.of("Asia/Shanghai"))
                .toInstant()
                .toEpochMilli(),
        )

        val presentation = snapshot.toStartupTimetablePresentation(LocalDate.of(2026, 9, 6))

        assertEquals(0, presentation.currentWeek)
        assertEquals(emptyList<TimetableLayoutItem>(), presentation.items)
    }

    @Test
    fun `missing semester projects to an explicit neutral no semester state`() {
        val snapshot = snapshot(
            startDate = LocalDate.of(2026, 9, 7)
                .atStartOfDay(ZoneId.of("Asia/Shanghai"))
                .toInstant()
                .toEpochMilli(),
        ).copy(semester = null, courses = emptyList())

        val presentation = snapshot.toStartupTimetablePresentation(LocalDate.of(2026, 9, 6))

        assertEquals(-1, presentation.currentWeek)
        assertEquals(StartupTimetablePresentationMode.NoSemester, presentation.mode)
    }

    private fun snapshot(startDate: Long): StartupSnapshot = StartupSnapshot(
        protocolVersion = StartupSnapshot.CURRENT_PROTOCOL_VERSION,
        profile = StartupSnapshotProfile(id = 7L, uuid = "profile-7"),
        semester = StartupSnapshotSemester(
            id = 13L,
            profileId = 7L,
            name = "2026 秋",
            startDateEpochMillis = startDate,
            weekCount = 16,
        ),
        courses = listOf(
            StartupSnapshotCourse(
                id = 42L,
                name = "线性代数",
                teacher = "王老师",
                location = "A101",
                dayOfWeek = 2,
                startSection = 3,
                duration = 2,
                startWeek = 1,
                endWeek = 16,
                weekType = StartupSnapshotWeekType.ODD,
                color = "#8ab4f8",
            ),
        ),
        visualSettings = StartupSnapshotVisualSettings(
            dynamicColor = false,
            wallpaperUri = null,
            transparency = 0.1f,
            fontStyle = StartupSnapshotFontStyle.MONOSPACE,
            dividerType = StartupSnapshotDividerType.DASHED,
            dividerWidthDp = 1.5f,
            dividerColor = "#123456",
            dividerAlpha = 0.8f,
            courseItemHeightDp = 64,
            maxDailySections = 12,
            sectionTimes = emptyList(),
            cardCornerRadius = 16,
            cardAlpha = 0.9f,
            showCourseIcons = true,
            wallpaperMode = StartupSnapshotWallpaperMode.CROP,
            themeMode = StartupSnapshotThemeMode.SYSTEM,
            showWeekend = true,
            showSidebarTime = true,
            showSidebarIndex = true,
            hideNonThisWeek = false,
            showDateInHeader = false,
            backgroundBlur = 0f,
            backgroundBrightness = 1.35f,
            wallpaperScale = 1.25f,
            wallpaperBlurEffect = StartupSnapshotWallpaperBlurEffect.VERTICAL,
        ),
        createdAtEpochMillis = 0L,
        expiresAtEpochMillis = StartupSnapshot.TTL_MILLIS,
        zoneId = "Asia/Shanghai",
        revision = StartupSnapshotRevision("test"),
    )
}
