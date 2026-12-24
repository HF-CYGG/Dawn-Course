package com.dawncourse.feature.import_module

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** 用 Android 的实际偏好验证重开网页后读回的模式及不同入口间的隔离。 */
@RunWith(AndroidJUnit4::class)
class ImportBrowserModePreferencesTest {
    @Test
    fun explicitAddressChangesScopeAndKeepsSchoolAndUnboundChoices() = withPreferences { visit, reopen ->
        val firstUrl = "https://edu-a.example.test/entry?ticket=sample"
        val secondUrl = "https://edu-b.example.test/timetable"
        val firstEntry = visit.submitAddress(visit.initialEntry(null), null, firstUrl)
        val secondEntry = visit.submitAddress(firstEntry, null, secondUrl)
        visit.select(firstEntry, ImportBrowserMode.DESKTOP)
        visit.select(secondEntry, ImportBrowserMode.MOBILE)

        var current = visit.submitAddress(visit.initialEntry(null), null, firstUrl)
        assertEquals(ImportBrowserMode.DESKTOP, current.mode)
        current = visit.submitAddress(current, null, secondUrl)
        assertEquals(ImportBrowserMode.MOBILE, current.mode)
        current = visit.select(current, ImportBrowserMode.AUTO)
        assertEquals(ImportBrowserMode.AUTO, reopen().read(current.key))
        assertEquals(ImportBrowserMode.DESKTOP, reopen().read(firstEntry.key))

        val unbound = visit.select(visit.initialEntry(null), ImportBrowserMode.MOBILE)
        val firstInput = visit.submitAddress(unbound, null, "https://first.example.test/login")
        assertEquals(ImportBrowserMode.MOBILE, reopen().read(firstInput.key))

        val school = visit.select(visit.initialEntry("fixture"), ImportBrowserMode.DESKTOP)
        assertEquals(school, visit.submitAddress(school, "fixture", "https://sso.example.test/login"))
        assertEquals(ImportBrowserMode.DESKTOP, reopen().initialEntry("fixture").mode)
    }

    @Test
    fun backToOriginalHistoryEntryChangesOnlyItsSavedMode() = withPreferences { visit, reopen ->
        val firstUrl = "https://edu-a.example.test/entry"
        val secondUrl = "https://edu-b.example.test/entry"
        val sharedLogin = "https://sso.example.test/login"
        val firstPage = ImportBrowserHistoryAddress(firstUrl, firstUrl)
        val loginPage = ImportBrowserHistoryAddress(sharedLogin, sharedLogin)
        val history = ImportBrowserModeHistory()

        val firstEntry = visit.select(
            visit.submitAddress(visit.initialEntry(null), null, firstUrl), ImportBrowserMode.DESKTOP,
        )
        history.record(listOf(firstPage), 0, firstEntry)
        history.record(listOf(firstPage, loginPage), 1, firstEntry)

        val secondEntry = visit.select(
            visit.submitAddress(firstEntry, null, secondUrl), ImportBrowserMode.MOBILE,
        )
        history.record(listOf(firstPage, loginPage, loginPage), 2, secondEntry)
        assertEquals(secondEntry, history.entryAt(2, loginPage))

        val returnedEntry = visit.restore(requireNotNull(history.entryAt(1, loginPage)))
        assertEquals(firstEntry, returnedEntry)
        val changed = visit.select(returnedEntry, ImportBrowserMode.AUTO)
        assertEquals(ImportBrowserMode.AUTO, reopen().read(firstEntry.key))
        assertEquals(ImportBrowserMode.MOBILE, visit.submitAddress(changed, null, secondUrl).mode)
    }

    @Test
    fun refusedFormReloadKeepsSavedModeAndAllowsRetry() = withPreferences { visit, reopen ->
        val entry = visit.select(visit.initialEntry("fixture"), ImportBrowserMode.MOBILE)
        val rejected = ImportBrowserModeReload(ImportBrowserMode.DESKTOP)
        // 拒绝重发没有新主文档的开始和可见回执。
        assertNull(rejected.visibleMode)
        assertEquals(ImportBrowserMode.MOBILE, reopen().initialEntry("fixture").mode)

        val retry = ImportBrowserModeReload(ImportBrowserMode.DESKTOP).copy(started = true)
        val applied = visit.select(entry, requireNotNull(retry.visibleMode))
        assertEquals(ImportBrowserMode.DESKTOP, applied.mode)
        assertEquals(ImportBrowserMode.DESKTOP, reopen().initialEntry("fixture").mode)
    }

    @Test
    fun reopenedBrowserRestoresModeForTheSameEntry() = withPreferences { visit, reopen ->
        val school = "school:fixture"
        val generic = requireNotNull(importBrowserOriginModeKey("https://edu.example.test/entry?ticket=sample"))
        val redirect = requireNotNull(importBrowserOriginModeKey("https://sso.example.test/login"))
        visit.write(school, ImportBrowserMode.DESKTOP)
        visit.write(generic, ImportBrowserMode.MOBILE)

        val nextVisit = reopen()
        assertEquals(ImportBrowserMode.DESKTOP, nextVisit.read(school))
        assertEquals(ImportBrowserMode.MOBILE, nextVisit.read(generic))
        assertEquals(ImportBrowserMode.MOBILE, nextVisit.read(redirect))

        nextVisit.write(school, ImportBrowserMode.AUTO)
        assertEquals(ImportBrowserMode.AUTO, reopen().read(school))
        assertEquals(ImportBrowserMode.MOBILE, reopen().read(generic))
    }

    private fun withPreferences(block: (ImportBrowserModePreferences, () -> ImportBrowserModePreferences) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "import_browser_mode_test_${UUID.randomUUID()}"
        fun reopen() = ImportBrowserModePreferences(context.getSharedPreferences(name, Context.MODE_PRIVATE))

        try {
            block(reopen(), ::reopen)
        } finally {
            context.deleteSharedPreferences(name)
        }
    }
}
