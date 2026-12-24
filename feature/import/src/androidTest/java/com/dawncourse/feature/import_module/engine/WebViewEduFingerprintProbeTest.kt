package com.dawncourse.feature.import_module.engine

import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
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
            val first = ready(reply)
            assertEquals(true, first.isWebVpn)
            assertEquals(setOf("zf.jwglxt", "zf.kbgrid", "zf.xskbcx"), first.probes.map { it.id }.toSet())
            for (secret in listOf("fake-query-secret", "1234567890abcdef12345678", "fake-private-title", "fake-form-secret", "fake-global-secret")) {
                assertFalse(reply.contains(secret))
            }
            evaluateWebViewScript(webView, "document.getElementById('term').dispatchEvent(new Event('change', {bubbles:true}))")
            val changed = ready(evaluateWebViewScript(webView, script))
            assertEquals(first.localHtml, changed.localHtml)
            assertNotEquals(first, changed)
        }
    }

    /** 智能导入只回传本机解析需要的课表和有限探针。 */
    @Test
    fun smartCaptureContainsOnlyLocalInputAndProbeMetadata() = runBlocking {
        withWebPage(
            "https://fixture.edu.cn/jwglxt/kbcx?ticket=fake-query-secret",
            """<!doctype html><meta charset="utf-8"><title>fake-private-title</title>
               <style>.invisible-note { font-size: 0 }</style>
               <table id="kbgrid_table_0"><tr><th>节次</th><th>星期一</th></tr>
               <tr><th>第3节</th><td><span>合成可见课</span><br>1-3周（3节）<br>教师：合成甲
               <span class="invisible-note">login fake-hidden-secret</span></td></tr></table>""",
        ) { webView, script ->
            val reply = evaluateWebViewScript(webView, script)
            val captured = ready(reply)
            assertTrue(captured.localHtml.contains("合成可见课"))
            assertEquals(false, captured.isWebVpn)
            assertFalse(reply.contains("visibleHtml"))
            assertFalse(reply.contains("fake-private-title"))
            assertFalse(reply.contains("fake-query-secret"))
        }
    }

    @Test
    fun `隐藏框架和隐藏表格不参与智能识别`() = runBlocking {
        withWebPage(
            "https://fixture.edu.cn/jsxsd/xskb/xskb_list.do",
            """<!doctype html><meta charset="utf-8">
               <table id="kbgrid_table_0" hidden><tr><td>隐藏正方课</td></tr></table>
               <iframe id="hiddenFrame" style="display:none" srcdoc="<table id='PageRept'><tr><td>隐藏青果课</td></tr></table>"></iframe>
               <div style="height:50px;overflow:auto"><div style="height:200px"></div>
               <table id="kbtable"><tr><td>滚动后可见的强智课</td></tr></table></div>""",
        ) { webView, script ->
            suspend fun capture() = ready(evaluateWebViewScript(webView, script))
            val initial = capture()
            assertEquals(setOf("qiangzhi.jsxsd", "qiangzhi.xskb_list_do", "qiangzhi.kbtable"), initial.probes.map { it.id }.toSet())
            assertEquals(1, initial.tableCount)
            assertEquals(listOf(0), initial.pageChanges)
            assertTrue(initial.localHtml.contains("滚动后可见的强智课"))
            assertFalse(initial.localHtml.contains("隐藏"))

            evaluateWebViewScript(webView, """
                const frame = document.getElementById('hiddenFrame');
                frame.contentDocument.body.dispatchEvent(new Event('change', {bubbles: true}));
            """.trimIndent())
            assertEquals(initial, capture())

            evaluateWebViewScript(webView, "document.getElementById('hiddenFrame').style.display = 'block'")
            val revealed = capture()
            assertEquals(2, revealed.tableCount)
            assertEquals(listOf(0, 0), revealed.pageChanges)
            assertTrue(revealed.localHtml.contains("隐藏青果课"))
        }
    }

    @Test
    fun `只有子框架提供课表时不借用父页的正方身份`() = runBlocking {
        withWebPage(
            "https://fixture.edu.cn/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html",
            """<!doctype html><meta charset="utf-8">
               <script>window.xskbcx = true</script>
               <iframe srcdoc="<table id='kbtable'><tr><td>子框架课程</td></tr></table>"></iframe>""",
        ) { webView, script ->
            val captured = ready(evaluateWebViewScript(webView, script))
            assertTrue(captured.localHtml.contains("子框架课程"))
            assertTrue(captured.probes.isEmpty())
            assertEquals(listOf(0, 0), captured.pageChanges)
        }
    }

    @Test
    fun `仅有可见正方个人课表子页时回传固定阻断分类`() = runBlocking {
        val mobile = "https://fixture.edu.cn/jwglxt/kbcx/xskbcxMobile_cxTimeTableIndex.html?ticket=synthetic"
        val desktop = "https://fixture.edu.cn/kbcx/xskbcx_cxXskbcxIndex.html"
        val oldLayout = "https://fixture.edu.cn/xskbcx.aspx"
        withWebPage(
            "https://fixture.edu.cn/portal/",
            """<!doctype html><meta charset="utf-8">
               <iframe id="mobile" hidden src="$mobile"></iframe>
               <iframe src="$desktop"></iframe><iframe src="$oldLayout"></iframe>""",
            framePages = mapOf(
                mobile to table("合成正方新课表"),
                desktop to "<p>合成无课表子页</p>",
                oldLayout to table("合成旧正方课", "Table1"),
            ),
        ) { webView, script ->
            val before = ready(evaluateWebViewScript(webView, script))
            assertEquals(1, before.tableCount)
            assertTrue(before.localHtml.contains("合成旧正方课"))
            evaluateWebViewScript(webView, "document.getElementById('mobile').hidden = false")
            val reply = evaluateWebViewScript(webView, script)
            assertEquals(SmartTimetableCaptureBlock.ZHENGFANG_FRAME, WebViewEduFingerprintProbe.decode(reply))
            assertEquals("""{"block":"zhengfang_frame"}""", reply)
        }
    }

    @Test
    fun hiddenAndZeroAreaFramesDoNotCountAndScrollableFramesAreCaptured() = runBlocking {
        val hidden = frame(table("隐藏课"), "hidden")
        val zeroWidth = frame(table("零宽课"), "style=\"width:0;border:0\"")
        val zeroHeight = frame(table("零高课"), "style=\"height:0;border:0\"")
        val collapsed = frame(table("缩放为零的课"), "style=\"transform:scale(0)\"")
        val opaqueOrigin = frame(table("不透明来源课"), "sandbox")
        val scrolling = """<div style="height:50px;overflow:auto"><div style="height:500px"></div>
            ${frame(table("滚动后可见的框架课"))}</div>"""
        val visible = (1..7).joinToString("") { frame(table("合成框架课$it")) }
        val extra = frame(table("超额课"), """id="extra" hidden""")
        withWebPage(
            "https://fixture.edu.cn/timetable",
            "<!doctype html>$hidden$zeroWidth$zeroHeight$collapsed$opaqueOrigin$visible$scrolling$extra",
        ) { webView, script ->
            val before = ready(evaluateWebViewScript(webView, script))
            assertEquals(8, before.tableCount)
            assertEquals(9, before.pageChanges.size)
            assertTrue(before.localHtml.contains("滚动后可见的框架课"))
            for (excluded in listOf("隐藏课", "零宽课", "零高课", "缩放为零的课", "不透明来源课", "超额课")) {
                assertFalse(before.localHtml.contains(excluded))
            }
            evaluateWebViewScript(webView, "document.getElementById('extra').hidden = false")
            assertEquals(SmartTimetableCaptureBlock.FRAME_LIMIT, WebViewEduFingerprintProbe.decode(evaluateWebViewScript(webView, script)))
        }
    }

    @Test
    fun `实际框架深度及跨分支文档数超限时拒绝局部课表`() = runBlocking {
        val deep = frame(frame(frame(table("深层课"))))
        val broad = frame(frame(table("深度内课"))) + (1..7).joinToString("") { frame(table("平级课$it")) }
        for (frames in listOf(deep, broad)) {
            withWebPage(
                "https://fixture.edu.cn/timetable",
                "<!doctype html>${table("主文档课程")}$frames",
            ) { webView, script ->
                val reply = evaluateWebViewScript(webView, script)
                assertEquals(SmartTimetableCaptureBlock.FRAME_LIMIT, WebViewEduFingerprintProbe.decode(reply))
                assertEquals("""{"block":"frame_limit"}""", reply)
            }
        }
    }

    private fun table(text: String, id: String = "") = """<table id="$id"><tr><td>$text</td></tr></table>"""

    private fun frame(body: String, attributes: String = "") =
        """<iframe width="320" height="120" $attributes srcdoc="${body.replace("&", "&amp;").replace("\"", "&quot;")}"></iframe>"""

    private fun ready(reply: String): SmartTimetableCapture =
        requireNotNull(WebViewEduFingerprintProbe.decode(reply) as? SmartTimetableCapture)

    private suspend fun withWebPage(
        url: String,
        document: String,
        framePages: Map<String, String> = emptyMap(),
        check: suspend (WebView, String) -> Unit,
    ) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val genericScript = context.assets.open("school-catalog/generic-capture.js").bufferedReader().use { it.readText() }
        val script = WebViewEduFingerprintProbe.withTimetableCapture(genericScript)
        withContext(Dispatchers.Main) {
            val webView = WebView(context).apply {
                layout(0, 0, 900, 700)
                settings.javaScriptEnabled = true
                settings.blockNetworkLoads = true
            }
            try {
                val loaded = CompletableDeferred<Unit>()
                webView.webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                        // 子框架夹具在 WebView 内回放，未提供的请求由禁止网络加载的设置拦截。
                        val body = framePages[request?.url.toString()] ?: return null
                        val html = """<!doctype html><meta charset="utf-8">$body"""
                        return WebResourceResponse("text/html", "UTF-8", html.byteInputStream())
                    }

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
