package com.dawncourse.feature.import_module.engine

import android.content.Context
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.dawncourse.feature.import_module.DiagnosticHtmlSanitizer
import com.dawncourse.feature.import_module.buildDiagnosticPageFingerprint
import com.dawncourse.feature.import_module.evaluateWebViewScript
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WebViewEduFingerprintProbeTest {
    @Test
    fun webVpnOnlyReturnsKnownEvidenceAndTermChangeInvalidatesCapture() = runBlocking {
        withWebPage(
            "https://webvpn.fixture.edu.cn/https/1234567890abcdef12345678/jwglxt/?session=fake-query-secret",
            """<!doctype html><title>fake-private-title</title>
               <form><input type="password" value="fake-form-secret"></form>
               <select id="term"><option>1</option><option>2</option></select>
               <table id="kbgrid_table_0"><tr><td>合成课表</td></tr></table>
               <script>window.xskbcx = "fake-global-secret";</script>""",
        ) { webView, script ->
            val reply = evaluateWebViewScript(webView, script)
            val first = requireNotNull(WebViewEduFingerprintProbe.decode(reply))
            assertEquals(true, first.cloudPreview.isWebVpn)
            assertEquals(setOf("zf.jwglxt", "zf.kbgrid", "zf.xskbcx"), first.probes.map { it.id }.toSet())
            for (secret in listOf("fake-query-secret", "1234567890abcdef12345678", "fake-private-title", "fake-form-secret", "fake-global-secret")) {
                assertFalse(reply.contains(secret))
            }
            evaluateWebViewScript(webView, "document.getElementById('term').dispatchEvent(new Event('change', {bubbles:true}))")
            val changed = requireNotNull(WebViewEduFingerprintProbe.decode(evaluateWebViewScript(webView, script)))
            assertEquals(first.localHtml, changed.localHtml)
            assertNotEquals(first, changed)
        }
    }

    /** 和普通网页一键提取走同一份组合脚本，计算样式只在活页中可判定。 */
    @Test
    fun smartCaptureKeepsLocalInputSeparateFromVisibleDiagnostics() = runBlocking {
        withWebPage(
            "https://fixture.edu.cn/jwglxt/kbcx?ticket=fake-query-secret",
            """<!doctype html><meta charset="utf-8"><title>fake-private-title</title>
               <style>.invisible-note { font-size: 0 }</style>
               <table id="kbgrid_table_0"><tr><th>节次</th><th>星期一</th></tr>
               <tr><th>第3节</th><td><span>合成可见课</span><br>1-3周（3节）<br>教师：合成甲
               <span class="invisible-note">login fake-hidden-secret</span></td></tr></table>""",
        ) { webView, script ->
            val captured = requireNotNull(WebViewEduFingerprintProbe.decode(evaluateWebViewScript(webView, script)))
            assertTrue(captured.localHtml.contains("fake-hidden-secret"))
            assertEquals(false, captured.cloudPreview.isWebVpn)
            assertFalse(captured.cloudPreview.html.contains("fake-hidden-secret"))
            val fingerprint = buildDiagnosticPageFingerprint(captured.cloudPreview.html, null, null)
            assertTrue(fingerprint.hasCourseKeyword)
            assertFalse(fingerprint.hasLoginKeyword)
            val authorized = DiagnosticHtmlSanitizer.sanitizeTimetable(captured.cloudPreview.html)
            assertTrue(authorized.content.contains("合成可见课"))
            assertFalse(authorized.content.contains("fake-hidden-secret"))
            assertFalse(authorized.content.contains("fake-private-title"))
            assertFalse(authorized.content.contains("fake-query-secret"))

            val syncPreview = WebViewEduFingerprintProbe.decodeCloudPreview(
                evaluateWebViewScript(webView, WebViewEduFingerprintProbe.cloudPreviewScript),
            )
            assertEquals(captured.cloudPreview, syncPreview)

            // 只改变样式时本机投影会相同，但智能入口用来确认授权的完整快照已失效。
            evaluateWebViewScript(webView, "document.querySelector('.invisible-note').style.fontSize = '14px'")
            val changed = requireNotNull(WebViewEduFingerprintProbe.decode(evaluateWebViewScript(webView, script)))
            assertEquals(captured.localHtml, changed.localHtml)
            assertNotEquals(captured, changed)
        }
    }

    private suspend fun withWebPage(url: String, document: String, check: suspend (WebView, String) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val genericScript = context.assets.open("school-catalog/generic-capture.js").bufferedReader().use { it.readText() }
        val script = WebViewEduFingerprintProbe.withTimetableCapture(genericScript)
        withContext(Dispatchers.Main) {
            val webView = WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.blockNetworkLoads = true
            }
            try {
                val loaded = CompletableDeferred<Unit>()
                webView.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        loaded.complete(Unit)
                    }
                }
                webView.loadDataWithBaseURL(url, document, "text/html", "UTF-8", null)
                withTimeout(5_000) { loaded.await() }
                check(webView, script)
            } finally {
                webView.destroy()
            }
        }
    }
}
