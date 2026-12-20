package com.dawncourse.feature.import_module

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** 网页模式保留旧版默认请求和通用入口的隐私隔离。 */
class ImportBrowserModeTest {
    @Test
    fun explicitModesUseWebViewVersionAndMobileModeWorksOnTablets() {
        val tablet = "Mozilla/5.0 (Linux; Android 15; Example; wv) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Version/4.0 Chrome/140.0.0.0 Safari/537.36"
        assertEquals(ImportBrowserMode.AUTO, ImportBrowserMode.restore(null))
        assertEquals(ImportBrowserMode.AUTO, ImportBrowserMode.restore("removed_mode"))
        assertEquals(tablet.replace("wv", ""), ImportBrowserMode.AUTO.userAgent(tablet))
        assertEquals(
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36",
            ImportBrowserMode.restore("DESKTOP").userAgent(tablet),
        )
        assertEquals(
            "Mozilla/5.0 (Linux; Android 15; Example) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/140.0.0.0 Mobile Safari/537.36",
            ImportBrowserMode.restore("MOBILE").userAgent(tablet),
        )
    }

    @Test
    fun taishanFirstSchoolAndTypedEntriesDefaultToMobileAtTheOfficialOrigin() {
        val saved = mutableMapOf<String, String>()
        val visit = modePreferences(saved)
        val initial = visit.initialEntry(TAISHAN_SCHOOL_ID)
        assertEquals(ImportBrowserMode.AUTO, initial.mode)

        val school = visit.submitAddress(initial, TAISHAN_SCHOOL_ID, TAISHAN_ENTRY)
        assertEquals(ImportBrowserMode.MOBILE, school.mode)
        assertEquals(school, visit.submitAddress(school, TAISHAN_SCHOOL_ID, "https://sso.example.test/login"))
        assertEquals(school, modePreferences(saved).restore(school))

        val typed = visit.submitAddress(visit.initialEntry(null), null, "https://JW.TSKJXY.EDU.CN:443/jwglxt/")
        assertEquals(ImportBrowserMode.MOBILE, typed.mode)
        assertEquals(typed, modePreferences(saved).restore(typed))
        assertEquals(emptyMap<String, String>(), saved)
    }

    @Test
    fun taishanExplicitAutoBeforeTypingAndSavedModesTakePrecedence() {
        val saved = mutableMapOf<String, String>()
        val visit = modePreferences(saved)
        val unboundAuto = visit.select(visit.initialEntry(null), ImportBrowserMode.AUTO)
        val typed = visit.submitAddress(unboundAuto, null, TAISHAN_ENTRY)
        assertEquals(ImportBrowserMode.AUTO, typed.mode)

        val school = visit.initialEntry(TAISHAN_SCHOOL_ID)
        val reopened = modePreferences(saved)
        assertEquals(ImportBrowserMode.AUTO, reopened.submitAddress(reopened.initialEntry(null), null, TAISHAN_ENTRY).mode)
        assertEquals(ImportBrowserMode.MOBILE, reopened.submitAddress(school, TAISHAN_SCHOOL_ID, TAISHAN_ENTRY).mode)

        for (mode in ImportBrowserMode.entries) {
            visit.select(school, mode)
            visit.select(typed, mode)
            val next = modePreferences(saved)
            assertEquals(mode, next.submitAddress(next.initialEntry(TAISHAN_SCHOOL_ID), TAISHAN_SCHOOL_ID, TAISHAN_ENTRY).mode)
            assertEquals(mode, next.submitAddress(next.initialEntry(null), null, TAISHAN_ENTRY).mode)
        }
    }

    @Test
    fun lookalikeOriginsAndOtherSchoolEntriesKeepTheirOwnDefaults() {
        val visit = modePreferences(mutableMapOf())
        for (url in listOf(
            "http://jw.tskjxy.edu.cn/",
            "https://jw.tskjxy.edu.cn:444/",
            "https://jw.tskjxy.edu.cn.example.test/",
            "https://login.jw.tskjxy.edu.cn/",
            "https://jw.tskjxy.edu.cn@other.example.test/",
        )) {
            assertEquals(ImportBrowserMode.AUTO, visit.submitAddress(visit.initialEntry(null), null, url).mode)
        }

        val sso = visit.submitAddress(
            visit.initialEntry(TAISHAN_SCHOOL_ID), TAISHAN_SCHOOL_ID, "https://sso.example.test/login",
        )
        assertEquals(ImportBrowserMode.AUTO, sso.mode)
        assertEquals(sso, visit.submitAddress(sso, TAISHAN_SCHOOL_ID, TAISHAN_ENTRY))
        val otherSchool = visit.initialEntry("fixture")
        assertEquals(otherSchool, visit.submitAddress(otherSchool, "fixture", TAISHAN_ENTRY))
    }

    @Test
    fun originKeyDoesNotRetainPathsOrCredentialsAndSeparatesHostsAndPorts() {
        val entry = importBrowserOriginModeKey("https://EDU.example.test:443/login?ticket=sample#section")
        assertNotNull(entry)
        assertEquals(entry, importBrowserOriginModeKey("https://edu.example.test/other"))
        assertNotEquals(entry, importBrowserOriginModeKey("https://login.edu.example.test"))
        assertNotEquals(entry, importBrowserOriginModeKey("https://edu.example.test:444"))
        assertNotEquals(entry, importBrowserOriginModeKey("http://edu.example.test"))
        assertFalse(entry.orEmpty().contains("edu.example.test"))
        assertNull(importBrowserOriginModeKey("https://user:pass@edu.example.test/"))
        assertNull(importBrowserOriginModeKey("file:///example"))
    }

    @Test
    fun rapidBackWaitsForBrowserHistoryBeforeCheckingRoot() {
        var historyReads = 0
        val hasHistory = {
            historyReads++
            historyReads == 1
        }
        assertEquals(ImportBrowserBackAction.PAGE, importBrowserBackAction(pending = false, canGoBack = hasHistory))
        repeat(2) {
            assertEquals(ImportBrowserBackAction.WAIT, importBrowserBackAction(pending = true, canGoBack = hasHistory))
        }
        assertEquals(1, historyReads)
        assertEquals(ImportBrowserBackAction.ROOT_PROMPT, importBrowserBackAction(pending = false, canGoBack = hasHistory))
    }

    @Test
    fun modeChangeReloadsOnlyTheAllowedSettledPage() {
        val page = "https://edu.example.test/timetable"
        assertNull(importBrowserModeReloadUrl(page, loading = true, progress = 100))
        assertNull(importBrowserModeReloadUrl(page, loading = false, progress = 30))
        assertNull(importBrowserModeReloadUrl(null, loading = false, progress = 100))
        assertEquals(page, importBrowserModeReloadUrl(page, loading = false, progress = 100))
    }

    /** 仅替换 Android 偏好存储，档位解析、入口绑定和回退均走生产实现。 */
    private fun modePreferences(saved: MutableMap<String, String>): ImportBrowserModePreferences {
        val preferences = Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader, arrayOf(SharedPreferences::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getString" -> {
                    val values = requireNotNull(args)
                    saved[values[0] as String] ?: values[1]
                }
                "edit" -> editingPreferences(saved)
                else -> error("未使用的偏好操作 ${method.name}")
            }
        } as SharedPreferences
        return ImportBrowserModePreferences(preferences)
    }

    private fun editingPreferences(saved: MutableMap<String, String>): SharedPreferences.Editor {
        val pending = mutableMapOf<String, String>()
        return Proxy.newProxyInstance(
            SharedPreferences.Editor::class.java.classLoader, arrayOf(SharedPreferences.Editor::class.java),
        ) { self, method, args ->
            when (method.name) {
                "putString" -> {
                    val values = requireNotNull(args)
                    pending[values[0] as String] = values[1] as String
                    self
                }
                "apply" -> {
                    saved.putAll(pending)
                    null
                }
                else -> error("未使用的偏好写入 ${method.name}")
            }
        } as SharedPreferences.Editor
    }

    private companion object {
        const val TAISHAN_SCHOOL_ID = "taishan-university-of-science-and-technology"
        const val TAISHAN_ENTRY = "https://jw.tskjxy.edu.cn/"
    }
}
