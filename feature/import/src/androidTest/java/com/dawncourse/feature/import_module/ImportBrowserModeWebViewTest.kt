package com.dawncourse.feature.import_module

import android.content.Context
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.math.roundToInt

/** 使用 360dp 的真实 WebView 测量 CSS 布局，夹具禁止网络访问。 */
@RunWith(AndroidJUnit4::class)
class ImportBrowserModeWebViewTest {
    @Test
    fun responsiveDocumentFollowsDesktopMobileAndAuto() = withBrowser { browser, defaultUa ->
        val desktopUa = ImportBrowserMode.DESKTOP.userAgent(defaultUa)
        load(browser, desktopUa, RESPONSIVE_VIEWPORT)
        // 页面忽略 UA 差异。仅切桌面 UA 的旧行为仍停在手机断点。
        expectLayout(browser, width = 360, ua = desktopUa, desktop = false)
        applyMode(browser, ImportBrowserMode.DESKTOP)
        expectLayout(browser, width = 980, ua = desktopUa, desktop = true)

        for (mode in listOf(ImportBrowserMode.MOBILE, ImportBrowserMode.AUTO)) {
            val ua = mode.userAgent(defaultUa)
            load(browser, ua, RESPONSIVE_VIEWPORT)
            applyMode(browser, mode)
            expectLayout(browser, width = 360, ua = ua, desktop = false)
        }
    }

    @Test
    fun staleAddressCannotChangeViewportAndReusedDocumentRestoresSiteMetadata() = withBrowser { browser, defaultUa ->
        load(browser, defaultUa, RESPONSIVE_VIEWPORT)
        suspend fun readAddress(script: String = "location.href"): String? {
            val raw = evaluateWebViewScript(browser, script)
            return if (raw.isBlank()) null else org.json.JSONTokener(raw).nextValue() as? String
        }

        val nextUrl = "https://viewport.example.test/next"
        assertEquals(
            "合成课表应切换到同一文档的新地址",
            nextUrl,
            readAddress(
                """
                    window.viewportFixtureDocument = document;
                    history.pushState({}, '', '/next');
                    location.href;
                """.trimIndent(),
            ),
        )
        // 模拟旧地址的迟到操作。路径不同即使来源相同，也不能修改当前页面。
        applyMode(browser, ImportBrowserMode.DESKTOP, FIXTURE)
        expectLayout(browser, width = 360, ua = defaultUa, desktop = false)

        applyMode(browser, ImportBrowserMode.DESKTOP, nextUrl)
        expectLayout(browser, width = 980, ua = defaultUa, desktop = true)

        // 夹具用文档级 History API 回转。原生返回可能跳过无用户手势创建的条目。
        assertEquals("应发起文档历史回转", "true", evaluateWebViewScript(browser, "history.back(); true"))
        val restoredAddress = kotlinx.coroutines.withTimeoutOrNull(5_000) {
            var address = readAddress()
            while (address != FIXTURE) {
                delay(20)
                address = readAddress()
            }
            address
        }
        assertEquals("文档历史应回到原课表地址", FIXTURE, restoredAddress)
        assertEquals(
            "回转后应保留原文档及桌面 viewport",
            JSONObject.quote("width=980"),
            evaluateWebViewScript(
                browser,
                "window.viewportFixtureDocument === document ? document.querySelector('meta[name=viewport]').content : null",
            ),
        )
        applyMode(browser, ImportBrowserMode.AUTO)
        expectLayout(browser, width = 360, ua = defaultUa, desktop = false)
        assertEquals(
            JSONObject.quote(RESPONSIVE_VIEWPORT),
            evaluateWebViewScript(browser, "document.querySelector('meta[name=viewport]').content"),
        )
    }

    @Test
    fun desktopExpandsNarrowNumericViewportAndMobileRestoresOriginalMetadata() = withBrowser { browser, defaultUa ->
        val narrow = "width=360, initial-scale=1"
        load(browser, defaultUa, narrow)
        expectLayout(browser, width = 360, ua = defaultUa, desktop = false)

        applyMode(browser, ImportBrowserMode.DESKTOP)
        expectLayout(browser, width = 980, ua = defaultUa, desktop = true)

        applyMode(browser, ImportBrowserMode.MOBILE)
        expectLayout(browser, width = 360, ua = defaultUa, desktop = false)
        assertEquals(
            JSONObject.quote(narrow),
            evaluateWebViewScript(browser, "document.querySelector('meta[name=viewport]').content"),
        )
    }

    @Test
    fun desktopPreservesFixedSiteViewport() = withBrowser { browser, defaultUa ->
        val ua = ImportBrowserMode.DESKTOP.userAgent(defaultUa)
        val fixed = "width=1200"
        load(browser, ua, fixed)
        applyMode(browser, ImportBrowserMode.DESKTOP)
        expectLayout(browser, width = 1200, ua = ua, desktop = true)
        assertEquals(JSONObject.quote(fixed), evaluateWebViewScript(browser, "document.querySelector('meta[name=viewport]').content"))
    }

    private fun withBrowser(check: suspend (WebView, String) -> Unit) = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        withContext(Dispatchers.Main) {
            val browser = WebView(context).apply {
                val density = resources.displayMetrics.density
                layout(0, 0, (360 * density).roundToInt(), (640 * density).roundToInt())
                settings.javaScriptEnabled = true
                settings.useWideViewPort = true
                settings.loadWithOverviewMode = true
                settings.blockNetworkLoads = true
            }
            try {
                check(browser, browser.settings.userAgentString)
            } finally {
                browser.destroy()
            }
        }
    }

    private suspend fun load(browser: WebView, ua: String, viewport: String) {
        val loaded = CompletableDeferred<Unit>()
        browser.settings.userAgentString = ua
        browser.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                if (url == FIXTURE) loaded.complete(Unit)
            }
        }
        val html = """
            <!doctype html>
            <meta name="viewport" content="$viewport">
            <script>window.fixturePageUa = navigator.userAgent;</script>
            <style>#desktop { display: none } @media (min-width: 800px) { #desktop { display: block } }</style>
            <div id="desktop">宽布局</div>
        """.trimIndent()
        browser.loadDataWithBaseURL(FIXTURE, html, "text/html", "UTF-8", FIXTURE)
        withTimeout(5_000) { loaded.await() }
    }

    private suspend fun applyMode(browser: WebView, mode: ImportBrowserMode, url: String = FIXTURE) {
        evaluateWebViewScript(browser, importBrowserViewportScript(url, mode) + "\ntrue;")
    }

    private suspend fun expectLayout(browser: WebView, width: Int, ua: String, desktop: Boolean) {
        val snapshot = """
            ({width: document.documentElement.clientWidth, ua: window.fixturePageUa,
              media: matchMedia('(min-width: 800px)').matches,
              visible: getComputedStyle(document.getElementById('desktop')).display === 'block'})
        """.trimIndent()
        val page = withTimeout(5_000) {
            var observed = JSONObject(evaluateWebViewScript(browser, snapshot))
            while (abs(observed.getInt("width") - width) > 4) {
                delay(20)
                observed = JSONObject(evaluateWebViewScript(browser, snapshot))
            }
            observed
        }
        assertEquals(ua, page.getString("ua"))
        assertEquals(desktop, page.getBoolean("media"))
        assertEquals(desktop, page.getBoolean("visible"))
    }

    private companion object {
        const val FIXTURE = "https://viewport.example.test/schedule"
        const val RESPONSIVE_VIEWPORT = "width=device-width, initial-scale=1"
    }
}
