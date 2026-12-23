package com.dawncourse.feature.timetable

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupTimetableContentSourceContractTest {

    @Test
    fun `snapshot content has no live navigation or view model entry points`() {
        val source = File(
            "src/main/java/com/dawncourse/feature/timetable/StartupTimetableContent.kt"
        ).readText()

        listOf(
            "hiltViewModel",
            "ViewModelProvider",
            "NavHost",
            "TimetableRoute",
            "ReportDrawnWhen",
        ).forEach { forbidden ->
            assertFalse("snapshot content must not reference $forbidden", source.contains(forbidden))
        }
        assertTrue(source.contains("interactive = false"))
    }

    @Test
    fun `快照课表将启动壁纸和配套前景色用于同一次组合`() {
        val source = File(
            "src/main/java/com/dawncourse/feature/timetable/StartupTimetableContent.kt"
        ).readText()

        assertTrue(source.contains("TimetableBackground("))
        listOf(
            "settings = presentation.settings",
            "startupWallpaper = startupWallpaper",
            "startupWallpaper.foreground",
            "wallpaperForeground = textColor.takeUnless",
        ).forEach { required ->
            assertTrue("snapshot background must consume $required", source.contains(required))
        }
    }

    @Test
    fun `snapshot content has an explicit no semester presentation instead of a pre term holiday`() {
        val source = File(
            "src/main/java/com/dawncourse/feature/timetable/StartupTimetableContent.kt"
        ).readText()

        assertTrue(source.contains("StartupTimetablePresentationMode.NoSemester"))
        assertTrue(source.contains("StartupNoSemesterView("))
    }

    @Test
    fun `快照和实时的假期页同帧接入壁纸前景，缺图时沿用假期主题`() {
        val directory = File("src/main/java/com/dawncourse/feature/timetable")
        listOf("StartupTimetableContent.kt", "TimetableScreen.kt").forEach { fileName ->
            val holiday = directory.resolve(fileName).readText().substringAfter("HolidayView(").substringBefore("} else")
            assertTrue(fileName, holiday.contains("startupWallpaper.foreground ?: Color.Unspecified"))
        }
        val holidayView = directory.resolve("TimetableComponents.kt").readText().substringAfter("fun HolidayView(")
        assertTrue(holidayView.contains("wallpaperForeground: Color = Color.Unspecified"))
        assertTrue(holidayView.contains("val accent = foreground ?: MaterialTheme.colorScheme.primary"))
        assertTrue(holidayView.contains("foreground ?: MaterialTheme.colorScheme.onSurfaceVariant"))
        assertTrue(holidayView.contains("style = MaterialTheme.typography.bodyLarge.withWallpaperTextEdge(wallpaperForeground)"))
    }
}
