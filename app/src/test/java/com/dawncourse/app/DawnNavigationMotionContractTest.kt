package com.dawncourse.app

import androidx.compose.animation.EnterTransition
import androidx.compose.ui.unit.LayoutDirection
import com.dawncourse.core.domain.model.ActiveTimetableContext
import com.dawncourse.core.domain.model.TimetableProfile
import com.dawncourse.core.ui.theme.DawnPageTransitionType.MODAL_RISE
import com.dawncourse.core.ui.theme.DawnPageTransitionType.SPATIAL_PUSH
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 覆盖实际导航边的动效、模态路由及未知路由的回退。 */
class DawnNavigationMotionContractTest {
    @Test
    fun settingsRootReturnRevealsTimetableInPlace() {
        assertTrue(usesPagePopForPredictiveBack("settings", "timetable"))
        assertEquals(SPATIAL_PUSH, resolvePagePopTransitionType("settings", "timetable"))
        for (direction in LayoutDirection.entries) {
            for (reducedMotion in listOf(false, true)) {
                assertEquals(
                    EnterTransition.None,
                    resolvePagePopEnterTransition("settings", "timetable", reducedMotion, direction),
                )
            }
        }
    }

    @Test
    fun settingsToolReturnsReuseOrdinaryHorizontalMotion() {
        val routes = listOf(
            "transfer_hub",
            "transfer_hub?profileId={profileId}",
            "transfer_hub?profileId=12",
            "collaborate_hub",
        )
        for (route in routes) {
            assertTrue(route, usesPagePopForPredictiveBack(route, "settings"))
            assertEquals(route, SPATIAL_PUSH, resolvePagePopTransitionType(route, "settings"))
        }
    }

    @Test
    fun smartAlarmReusesOrdinaryMotionOnlyFromSettingsHome() {
        assertEquals("smart_alarm", SMART_ALARM_ROUTE)
        assertTrue(usesPagePopForPredictiveBack(SMART_ALARM_ROUTE, "settings", smartAlarmFromSettingsHome = true))
        assertFalse(usesPagePopForPredictiveBack(SMART_ALARM_ROUTE, "settings", smartAlarmFromSettingsHome = false))
        assertFalse(usesPagePopForPredictiveBack(SMART_ALARM_ROUTE, "settings"))
        assertFalse(usesPagePopForPredictiveBack(SMART_ALARM_ROUTE, "dawn_tools", smartAlarmFromSettingsHome = true))
        assertEquals(SPATIAL_PUSH, resolvePagePopTransitionType(SMART_ALARM_ROUTE, "settings"))
    }

    @Test
    fun settingsAlarmEntrypointsWireDifferentOriginSignals() {
        val settings = File(
            "../feature/settings/src/main/java/com/dawncourse/feature/settings/SettingsScreen.kt",
        ).readText()
        val home = settings.substringAfter("SettingsHome(").substringBefore("onOpenPage =")
        val notification = settings.substringAfter("SettingsNotificationSection(").substringBefore("onOpenExactAlarmSettings =")
        assertTrue(home.contains("onOpenSmartAlarm = onOpenSmartAlarmFromHome?.let { guard(it) }"))
        assertTrue(notification.contains("onOpenSmartAlarm = onOpenSmartAlarm?.let { guard(it) }"))

        val activity = File("src/main/java/com/dawncourse/app/MainActivity.kt").readText()
        assertTrue(activity.contains("onOpenSmartAlarm = { navController.navigate(SMART_ALARM_ROUTE) }"))
        assertTrue(activity.contains("onOpenSmartAlarmFromHome = { navController.openSmartAlarmFromSettingsHome() }"))

        val navigation = File("src/main/java/com/dawncourse/app/DawnFeatureNavigation.kt").readText()
        val homeNavigation = navigation.substringAfter("fun NavHostController.openSmartAlarmFromSettingsHome()")
            .substringBefore("/**")
        assertTrue(homeNavigation.contains("graph[SMART_ALARM_ROUTE].id"))
        assertTrue(homeNavigation.contains("putBoolean(SMART_ALARM_FROM_SETTINGS_HOME_ARG, true)"))
    }

    @Test
    fun unrelatedEdgesKeepDefaultPredictiveMotion() {
        val edges = listOf(
            "transfer_hub?profileId={profileId}" to "dawn_tools",
            "collaborate_hub" to "dawn_tools",
            "smart_alarm" to "dawn_tools",
            "transfer_hub?profileId=12" to "profile_manager",
            "profile_manager" to "settings",
            "reminder_diagnostics" to "settings",
            "edu_sync_center?fromSyncBackup={fromSyncBackup}" to "settings",
            "availability_send" to "collaborate_hub",
            "availability_receive" to "collaborate_hub",
            "transfer_preview/{requestId}" to "transfer_hub?profileId={profileId}",
        )
        for ((fromRoute, toRoute) in edges) {
            assertFalse("$fromRoute → $toRoute", usesPagePopForPredictiveBack(fromRoute, toRoute))
        }
    }

    @Test
    fun adjacentReturnsKeepTheirDestinationEntrance() {
        val edges = listOf(
            "settings" to "profile_manager",
            "profile_manager" to "settings",
            "profile_manager" to "timetable",
            "course_editor?courseId={courseId}" to "timetable",
            "timetable" to "settings",
            "settings?section=appearance" to "timetable",
        )

        for ((fromRoute, toRoute) in edges) {
            assertNotEquals(
                "$fromRoute → $toRoute",
                EnterTransition.None,
                resolvePagePopEnterTransition(fromRoute, toRoute, reducedMotion = false, direction = LayoutDirection.Ltr),
            )
        }
    }

    @Test
    fun modalReturnUsesHorizontalMotionOnlyWhenTheAnimatedTargetIsTimetable() {
        val profileImport = "profile_import?targetProfileId={targetProfileId}"
        val modalRoutes = listOf(
            "import?targetProfileId={targetProfileId}",
            "course_editor?courseId={courseId}&slotDay={slotDay}&slotWeek={slotWeek}&slotSection={slotSection}",
            profileImport,
        )
        for (route in modalRoutes) {
            assertTrue(route, usesPagePopForPredictiveBack(route, "timetable"))
            val returnType = resolvePagePopTransitionType(route, "timetable")
            assertEquals(route, SPATIAL_PUSH, returnType)
            assertEquals(route, LivePageVeil(0.28f, 280), livePageVeil(returnType, popping = true))
        }

        val importToProfiles = resolvePagePopTransitionType(profileImport, "profile_manager")
        val profilesToTimetable = resolvePagePopTransitionType("profile_manager", "timetable")
        assertEquals(MODAL_RISE, importToProfiles)
        assertEquals(LivePageVeil(0.34f, 260), livePageVeil(importToProfiles, popping = true))
        assertEquals(LivePageVeil(0.28f, 280), livePageVeil(profilesToTimetable, popping = true))
        assertEquals(LivePageVeil(0.34f, 300), livePageVeil(resolvePageTransitionType(profileImport), popping = false))
        assertEquals(LivePageVeil(0.28f, 280), livePageVeil(resolvePageTransitionType("profile_manager"), popping = false))
    }

    @Test
    fun modalTasksRiseForTemplatesAndConcreteRoutes() {
        val destinations = listOf(
            "import",
            "import?targetProfileId=12",
            "timetable_share?profileId={profileId}&profileUuid={profileUuid}&semesterId={semesterId}",
            "timetable_share?profileId=12&profileUuid=123&semesterId=24",
            "timetable_receive?desktop={desktop}",
            TIMETABLE_RECEIVE_ROUTE,
            DESKTOP_NFC_RECEIVE_ROUTE,
            "profile_import",
            "profile_import?targetProfileId={targetProfileId}",
            "profile_import?targetProfileId=12",
            "shared_timetable/{requestId}",
            "shared_timetable/12",
            "transfer_preview/{requestId}",
            "transfer_preview/12",
            "course_editor",
            "course_editor?courseId={courseId}&slotDay={slotDay}&slotWeek={slotWeek}&slotSection={slotSection}",
            "course_editor?slotDay=1&slotWeek=2&slotSection=3",
        )
        for (route in destinations) {
            assertEquals(route, MODAL_RISE, resolvePageTransitionType(route))
        }
    }

    @Test
    fun timetableShortcutsKeepTheClickedProfileEvenWithoutAnActiveSemester() {
        val timetable = ActiveTimetableContext(TimetableProfile(id = 12, uuid = "profile-12", name = "个人课表"))

        assertEquals("import?targetProfileId=12", timetableImportRoute(timetable))
        assertEquals("timetable_share?profileId=12", timetableShareRoute(timetable))
        assertEquals("import", timetableImportRoute(null))
        assertEquals(TIMETABLE_SEND_ROUTE, timetableShareRoute(null))
    }

    @Test
    fun documentMetadataSelectsTheSharePreviewWithoutInspectingContents() {
        assertTrue(isDawnShareDocument(mime = "Application/Vnd.Dawncourse.Dawnshare; charset=UTF-8"))
        assertTrue(isDawnShareDocument("application/octet-stream", "同学的课表.DAWNSHARE"))
        assertTrue(isDawnShareDocument(displayName = "课表.dawnshare"))
        assertFalse(isDawnShareDocument("application/json", "普通课表.json"))
        assertFalse(isDawnShareDocument("text/calendar", "普通课表.ics"))
        assertFalse(isDawnShareDocument(displayName = "课表.dawnshare.xlsx"))
        assertFalse(isDawnShareDocument())
    }

    @Test
    fun ordinaryPagesPushIncludingEveryToolDestination() {
        val destinations = listOf(
            "timetable",
            "settings",
            "profile_manager",
            "reminder_diagnostics",
            "zf_sync?provider={provider}",
            "dawn_tools",
            "smart_alarm",
            "transfer_hub?profileId={profileId}",
            "collaborate_hub",
            "availability_send",
            "availability_receive",
            "edu_sync_center",
            "edu_notification/{runId}",
            "edu_course/{profile}/{semester}/{course}",
        )

        for (route in destinations) {
            assertEquals(route, SPATIAL_PUSH, resolvePageTransitionType(route))
        }
    }

    @Test
    fun incompleteInvalidAndUnknownPathsPush() {
        val destinations = listOf(
            null, "", " ", "import_legacy", "import/12", "course_editor/12", "unknown",
            "shared_timetable", "shared_timetable/", "shared_timetable/abc", "shared_timetable/-1",
            "shared_timetable/0", "shared_timetable/12/extra", "shared_timetable/{unregistered}",
            "shared_timetable/9223372036854775808",
            "transfer_preview", "transfer_preview/", "transfer_preview/abc", "transfer_preview/-1",
            "transfer_preview/0", "transfer_preview/12/extra", "transfer_preview/{unregistered}",
            "transfer_preview/9223372036854775808",
        )

        for (route in destinations) {
            assertEquals(route, SPATIAL_PUSH, resolvePageTransitionType(route))
        }
    }
}
