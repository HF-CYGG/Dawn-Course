package com.dawncourse.feature.import_module

import android.content.SharedPreferences
import java.io.File
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 网页模式默认使用手机版，并保留显式切换与通用入口的隐私隔离。 */
class ImportBrowserModeTest {
    @Test
    fun explicitModesUseWebViewVersionAndMobileModeWorksOnTablets() {
        val tablet = "Mozilla/5.0 (Linux; Android 15; Example; wv) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Version/4.0 Chrome/140.0.0.0 Safari/537.36"
        assertEquals(ImportBrowserMode.MOBILE, ImportBrowserMode.restore(null))
        assertEquals(ImportBrowserMode.MOBILE, ImportBrowserMode.restore("removed_mode"))
        assertEquals(ImportBrowserMode.AUTO, ImportBrowserMode.restore("AUTO"))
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
    fun allSchoolAndTypedEntriesDefaultToMobileWithoutWritingPreferences() {
        val saved = mutableMapOf<String, String>()
        val visit = modePreferences(saved)
        val initial = visit.initialEntry(TAISHAN_SCHOOL_ID)
        assertEquals(ImportBrowserMode.MOBILE, initial.mode)

        val school = visit.submitAddress(initial, TAISHAN_SCHOOL_ID, TAISHAN_ENTRY)
        assertEquals(ImportBrowserMode.MOBILE, school.mode)
        assertEquals(school, visit.submitAddress(school, TAISHAN_SCHOOL_ID, "https://sso.example.test/login"))
        assertEquals(school, modePreferences(saved).restore(school))

        val typed = visit.submitAddress(visit.initialEntry(null), null, "https://JW.TSKJXY.EDU.CN:443/jwglxt/")
        assertEquals(ImportBrowserMode.MOBILE, typed.mode)
        assertEquals(typed, modePreferences(saved).restore(typed))

        val otherSchool = visit.initialEntry("fixture")
        assertEquals(ImportBrowserMode.MOBILE, otherSchool.mode)
        assertEquals(otherSchool, visit.submitAddress(otherSchool, "fixture", "https://edu.example.test/login"))

        val generic = visit.submitAddress(visit.initialEntry(null), null, "https://edu.example.test/login")
        assertEquals(ImportBrowserMode.MOBILE, generic.mode)
        assertEquals(emptyMap<String, String>(), saved)
    }

    @Test
    fun explicitModeBeforeTypingAndSavedModesTakePrecedenceOverMobileDefault() {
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
    fun lookalikeOriginsAndOtherSchoolEntriesAlsoDefaultToMobile() {
        val visit = modePreferences(mutableMapOf())
        for (url in listOf(
            "http://jw.tskjxy.edu.cn/",
            "https://jw.tskjxy.edu.cn:444/",
            "https://jw.tskjxy.edu.cn.example.test/",
            "https://login.jw.tskjxy.edu.cn/",
            "https://jw.tskjxy.edu.cn@other.example.test/",
        )) {
            assertEquals(ImportBrowserMode.MOBILE, visit.submitAddress(visit.initialEntry(null), null, url).mode)
        }

        val sso = visit.submitAddress(
            visit.initialEntry(TAISHAN_SCHOOL_ID), TAISHAN_SCHOOL_ID, "https://sso.example.test/login",
        )
        assertEquals(ImportBrowserMode.MOBILE, sso.mode)
        assertEquals(sso, visit.submitAddress(sso, TAISHAN_SCHOOL_ID, TAISHAN_ENTRY))
        val otherSchool = visit.initialEntry("fixture")
        assertEquals(ImportBrowserMode.MOBILE, otherSchool.mode)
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

    @Test
    fun mobileModeReturnsOnlyFromKnownTaishanDesktopRoutes() {
        val key = importBrowserOriginModeKey(TAISHAN_ENTRY)
        fun mobileEntry(url: String, originKey: String? = key, acceptsZhengfang: Boolean = true) =
            importBrowserMobileModeEntry(ImportBrowserMode.MOBILE, url, originKey, null, acceptsZhengfang)
        assertEquals(TAISHAN_ZHENGFANG_MOBILE_OVERVIEW, mobileEntry(TAISHAN_DESKTOP))
        assertEquals(
            TAISHAN_ZHENGFANG_MOBILE_OVERVIEW,
            mobileEntry(TAISHAN_DESKTOP.replace("/jwglxt/", "/")),
        )
        assertNull(mobileEntry(TAISHAN_DESKTOP, acceptsZhengfang = false))
        assertNull(mobileEntry(TAISHAN_DESKTOP, importBrowserOriginModeKey("https://other.example.test")))
        assertNull(mobileEntry(TAISHAN_DESKTOP.replace("jw.tskjxy.edu.cn", "other.example.test")))
        assertNull(mobileEntry(TAISHAN_ZHENGFANG_MOBILE_OVERVIEW))
        assertNull(mobileEntry(TAISHAN_DESKTOP.replace("Index.html", "Index.html-extra")))
    }

    @Test
    fun restoredMobileOpensFixedMobilePageOnFirstAndRepeatedAddressSubmission() {
        val key = requireNotNull(importBrowserOriginModeKey(TAISHAN_ENTRY))
        val otherUrl = "https://other.example.test/login"
        val otherKey = requireNotNull(importBrowserOriginModeKey(otherUrl))
        val visit = modePreferences(mutableMapOf(
            key to ImportBrowserMode.MOBILE.name, otherKey to ImportBrowserMode.DESKTOP.name,
        ))
        val initial = visit.initialEntry(null)
        val first = visit.submitAddress(initial, null, TAISHAN_DESKTOP)
        val secondDesktop = TAISHAN_DESKTOP.replace("layout=default", "layout=other")
        val consecutive = visit.submitAddress(first, null, secondDesktop)
        val other = visit.submitAddress(consecutive, null, otherUrl)
        assertEquals(ImportBrowserMode.DESKTOP, other.mode)
        val resubmitted = visit.submitAddress(other, null, secondDesktop)

        val submissions = listOf(first to TAISHAN_DESKTOP, consecutive to secondDesktop, resubmitted to secondDesktop)
        for ((entry, url) in submissions) {
            assertEquals(ImportBrowserMode.MOBILE, entry.mode)
            val target = importBrowserMobileModeEntry(entry.mode, url, entry.key, null, true)
            assertEquals(TAISHAN_ZHENGFANG_MOBILE_OVERVIEW, target)
        }
    }

    @Test
    fun explicitDesktopAndMobileFallbackKeepTheDesktopNavigation() {
        val key = requireNotNull(importBrowserOriginModeKey(TAISHAN_ENTRY))
        val visit = modePreferences(mutableMapOf(key to ImportBrowserMode.MOBILE.name))
        val entry = visit.submitAddress(visit.initialEntry(null), null, TAISHAN_DESKTOP)
        assertEquals(ImportBrowserMode.MOBILE, entry.mode)
        fun target(mode: ImportBrowserMode, allowMobileEntry: Boolean = true) =
            importBrowserMobileModeEntry(mode, TAISHAN_DESKTOP, entry.key, null, true, allowMobileEntry) ?: TAISHAN_DESKTOP

        assertEquals(TAISHAN_DESKTOP, target(ImportBrowserMode.DESKTOP))
        assertEquals(TAISHAN_DESKTOP, target(ImportBrowserMode.AUTO))
        assertEquals(TAISHAN_ZHENGFANG_MOBILE_OVERVIEW, target(entry.mode))
        assertEquals(TAISHAN_DESKTOP, target(entry.mode, allowMobileEntry = false))
    }

    @Test
    fun mobileEntryLinkRequiresAnOrdinarySameOriginGet() {
        assertTrue(isTaishanMobileEntryLink("GET", hasGesture = true, isRedirect = false, currentUrl = TAISHAN_ENTRY))
        // 303 后的 GET 可能仍带手势标记，登录链必须继续原导航。
        assertFalse(isTaishanMobileEntryLink("GET", hasGesture = true, isRedirect = true, currentUrl = TAISHAN_ENTRY))
        assertFalse(isTaishanMobileEntryLink("GET", hasGesture = false, isRedirect = false, currentUrl = TAISHAN_ENTRY))
        assertFalse(isTaishanMobileEntryLink("POST", hasGesture = true, isRedirect = false, currentUrl = TAISHAN_ENTRY))
        assertFalse(isTaishanMobileEntryLink("GET", hasGesture = true, isRedirect = false, currentUrl = "https://sso.example.test/"))
        assertFalse(isTaishanMobileEntryLink("GET", hasGesture = true, isRedirect = false, currentUrl = null))
    }

    @Test
    fun mobileEntryFailuresOnlyOfferExplicitRecovery() {
        val screen = File("src/main/java/com/dawncourse/feature/import_module/ImportScreen.kt").readText()
        val redirect = screen.substringAfter("private fun blockZhengfangEntryRedirect(")
            .substringBefore("private fun prepareHintNavigation(")
        val failure = screen.substringAfter("override fun onReceivedError(")
            .substringBefore("override fun onPageStarted(")
        // 两个 PC 地址可映射同一个手机 URL，错误回执不能发起任何恢复导航。
        for (callbacks in listOf(redirect, failure)) {
            assertTrue(callbacks.contains("invalidatePageKeepingMobileFallback(fallback)"))
            assertFalse(callbacks.contains(".loadUrl("))
        }
        val action = screen.substringAfter("fun openOriginalDesktopEntry(").substringBefore("fun setBrowserMode(")
        val click = screen.substringAfter("if (active && pageLoadFailed && uiState.resultText.isNotBlank())")
            .substringBefore("Box(Modifier.weight")
        assertTrue(click.contains("R.string.import_zhengfang_v9_open_personal"))
        assertTrue(click.contains("openOriginalDesktopEntry(fallback)"))
        assertEquals(2, Regex("openOriginalDesktopEntry\\(").findAll(screen).count())
        val load = action.indexOf("browser.loadUrl(original)")
        val current = action.indexOf("currentMobileFallback(browser) !== fallback")
        val allowed = action.indexOf("allowedHttpUrl(fallback.originalUrl)")
        val consumed = action.indexOf("mobileFallback = null")
        assertTrue(current >= 0 && allowed in (current + 1) until consumed && consumed < load)
        assertTrue(action.indexOf("allowAutomaticMobileEntry = false") in (consumed + 1) until load)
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
        const val TAISHAN_DESKTOP =
            TAISHAN_ENTRY + "jwglxt/kbcx/xskbcx_cxXskbcxIndex.html?gnmkdm=N2151&layout=default#view"
    }
}
