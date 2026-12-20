package com.dawncourse.feature.import_module

import android.content.Context
import android.os.Build
import android.webkit.ValueCallback
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebViewRenderProcess
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WebImportPageHintWebViewTest {
    /** 当前主文档的超时仍会触发宿主的重建回调。拦住真实 renderer，避免干扰同进程其他用例。 */
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.Q)
    @Test
    fun currentJavascriptTimeoutRequestsOneBrowserRebuild() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        withContext(Dispatchers.Main) {
            var destroys = 0
            var rebuilds = 0
            val browser = object : WebView(context) {
                override fun evaluateJavascript(script: String, resultCallback: ValueCallback<String>?) = Unit

                override fun getWebViewRenderProcess(): WebViewRenderProcess? = null

                override fun destroy() {
                    destroys++
                    super.destroy()
                }
            }
            val rebuild: () -> Unit = { rebuilds++ }
            browser.tag = rebuild
            try {
                assertEquals("", evaluateWebViewScript(browser, "true", timeoutMillis = 80L, isCurrent = { true }))
                assertEquals(1, destroys)
                assertEquals(1, rebuilds)
            } finally {
                if (destroys == 0) browser.destroy()
            }
        }
    }

    @Test
    fun lateJavascriptTimeoutDoesNotDestroyTheReplacementDocument() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        withContext(Dispatchers.Main) {
            var submitted = false
            var destroyed = false
            var callback: ValueCallback<String>? = null
            val browser = object : WebView(context) {
                override fun evaluateJavascript(script: String, resultCallback: ValueCallback<String>?) {
                    submitted = true
                    callback = resultCallback
                }

                override fun destroy() {
                    destroyed = true
                    super.destroy()
                }
            }
            try {
                var navigationEpoch = 0
                val launchEpoch = navigationEpoch
                val reply = async(start = CoroutineStart.UNDISPATCHED) {
                    evaluateWebViewScript(browser, "true", timeoutMillis = 80L, isCurrent = { navigationEpoch == launchEpoch })
                }
                assertTrue(submitted)
                // 同址重载保留视图和 URL，但旧回执的导航代数必须失效。
                navigationEpoch++
                assertEquals("", reply.await())
                callback?.onReceiveValue("true")
                assertFalse(destroyed)
            } finally {
                if (!destroyed) browser.destroy()
            }
        }
    }

    @Test
    fun recognizesVisibleZhengfangQiangzhiAndKingosoftTimetables() = runBlocking {
        expect("/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html", grid("kbgrid_table_0", course("timetable_con")), null)
        expect("/jsxsd/xskb/xskb_list.do", grid("kbtable", course("kbcontent")), null)
        expect("/jwglxt/", """<table><tr><td id="1-3">${course("timetable_con")}</td></tr></table>""", null)
        expect("/jsxsd/", """<table><tr><td><div id="td13" class="kbcontent">合成课程<br>1-3周[3-4节]</div></td></tr></table>""", null)
        expect(
            "/jwweb/kbfb_classsel.aspx",
            """<div id="PageRept"><table>
                <tr><th>课程名称</th><th>星期</th><th>周次</th><th>节次</th></tr>
                <tr><td>合成课程</td><td>星期一</td><td>1-16周</td><td>1-2节</td></tr>
                </table></div>""",
            null,
        )
    }

    @Test
    fun loginHomeGradesAndExamsRequireVisibleEvidence() = runBlocking {
        expect("/cas/login", LOGIN, WebImportPageHint.LOGIN)
        expect(
            "/jwglxt/xtgl/login_slogin.html",
            """<form><input id="yhm" type="text"><input id="mm" type="password"></form>""",
            WebImportPageHint.LOGIN,
        )
        expect("/jwglxt/xtgl/index_initMenu.html", "<h1>教务系统首页</h1>", WebImportPageHint.HOME)
        expect("/jwglxt/cjcx/xscjcx_cxDgXsxkcj.html", "<h1>成绩查询</h1>", WebImportPageHint.GRADES)
        expect("/jsxsd/xsks/xsksap_list.do", "<h1>考试安排</h1>", WebImportPageHint.EXAMS)
        expect("/jwglxt/", "<div>成绩查询 考试安排 教务首页</div>", WebImportPageHint.UNKNOWN)
        expect("/cas/login", "<div hidden>$LOGIN</div><p>请稍候</p>", WebImportPageHint.UNKNOWN)
        expect("/jwglxt/", "<div style='opacity:0'><h1>成绩查询</h1></div>", WebImportPageHint.UNKNOWN)
        expect("/unrelated", "<h1>成绩查询</h1>", WebImportPageHint.UNKNOWN)
    }

    @Test
    fun onlyExplicitEmptyTimetableGetsEmptyHint() = runBlocking {
        val path = "/jsxsd/xskb/xskb_list.do"
        expect(path, grid("kbtable", ""), WebImportPageHint.UNKNOWN)
        expect(path, "<p>本学期暂无课程</p>" + grid("kbtable", ""), WebImportPageHint.EMPTY)
        expect(path, "<p>本学期暂无课程</p>" + grid("kbtable", course("kbcontent")), null)
        expect(path, "<main aria-busy='true'><p>本学期暂无课程</p>" + grid("kbtable", "") + "</main>", WebImportPageHint.UNKNOWN)
        expect(path, "<p>本学期暂无课程</p>" + grid("kbtable", "未核实的单元格内容"), WebImportPageHint.UNKNOWN)
        expect(
            "/jwweb/kbfb_classsel.aspx",
            """<table><tr><th>课程名称</th><th>星期</th><th>周次</th><th>节次</th></tr>
                <tr><td colspan="4">本学期暂无课程</td></tr></table>""",
            WebImportPageHint.EMPTY,
        )
    }

    @Test
    fun onlyVisibleReadableFramesCanSupplyEvidence() = runBlocking {
        val timetable = grid("kbtable", course("kbcontent"))
        expect("/jwglxt/", frame(timetable), null)
        expect("/jwglxt/", frame(timetable, "hidden"), WebImportPageHint.UNKNOWN)
        expect("/jwglxt/", frame(timetable, "sandbox"), WebImportPageHint.UNKNOWN)
        expect("/jwglxt/", "<h1>教务系统首页</h1>" + frame(timetable, "sandbox"), WebImportPageHint.UNKNOWN)
        val laterFrame = (1..8).joinToString("") { frame("<p>无可识别内容</p>") } + frame(timetable)
        expect("/jwglxt/", laterFrame, WebImportPageHint.UNKNOWN)
    }

    @Test
    fun clippedAncestorsHideCoursesButScrollingAndSameOriginStillWork() = runBlocking {
        val timetable = grid("kbtable", course("kbcontent"))
        val path = "/jsxsd/xskb/xskb_list.do"
        expect(path, """<div style="height:0;overflow:hidden">$timetable</div>""", WebImportPageHint.UNKNOWN)
        expect(path, """<div style="width:0;overflow:hidden;overflow:clip">$timetable</div>""", WebImportPageHint.UNKNOWN)
        expect(
            "/jwglxt/",
            "<h1>教务系统首页</h1>" + """<div style="height:0;overflow:hidden">${frame(timetable)}</div>""",
            WebImportPageHint.HOME,
        )
        val belowFold = "<div style='height:320px'></div>"
        expect(path, """<div style="height:24px;overflow:auto">$belowFold$timetable</div>""", null)
        expect("/jwglxt/", """<div style="height:24px;overflow:auto">$belowFold${frame(timetable)}</div>""", null)
        expect(
            "/jwglxt/",
            """<div style="height:24px;overflow:auto">$belowFold${frame(timetable, "sandbox")}</div>""",
            WebImportPageHint.UNKNOWN,
        )
    }

    @Test
    fun clearsEmptyHintWhenSameUrlFillsAfterThreeSeconds() = runBlocking {
        val empty = "<p>本学期暂无课程</p>" + grid("kbtable", "")
        expectDelayedHintChange(
            before = empty,
            after = grid("kbtable", course("kbcontent")),
            delayMillis = 3_000,
            initial = WebImportPageHint.EMPTY,
            updated = null,
        )
    }

    @Test
    fun showsEmptyHintWhenSameUrlAjaxReplacesOldCourses() = runBlocking {
        expectDelayedHintChange(
            before = grid("kbtable", course("kbcontent")),
            after = "<p>本周暂无课程</p>" + grid("kbtable", ""),
            delayMillis = 800,
            initial = null,
            updated = WebImportPageHint.EMPTY,
        )
    }

    private suspend fun expectDelayedHintChange(
        before: String,
        after: String,
        delayMillis: Int,
        initial: WebImportPageHint?,
        updated: WebImportPageHint?,
    ) {
        withPage("/jsxsd/xskb/xskb_list.do", before) { view, script ->
            val url = view.url
            val replacement = JSONObject.quote(after)
            val displayed = mutableListOf<WebImportPageHint?>()
            var samples = 0
            withTimeout(9_000) {
                WebImportHintProbe.check(
                    current = { view.url == url },
                    sample = {
                        val reply = requireNotNull(evaluateWebViewHintScript(view, script))
                        if (++samples == 1) {
                            assertEquals(initial, WebImportHintProbe.classify(reply))
                            // 先记录旧页面的首样本，再模拟同网址异步替换，不借助导航触发新一轮。
                            val schedule = "setTimeout(() => { document.body.innerHTML = $replacement; }, $delayMillis); true"
                            assertEquals("true", evaluateWebViewHintScript(view, schedule))
                        }
                        reply
                    },
                    show = { displayed += it },
                )
            }
            assertEquals(url, view.url)
            assertEquals(listOf(initial, updated), displayed)
            assertEquals(4, samples)
        }
    }

    @Test
    fun manualClickFixturesShowRecognizedAndUnknownStates() = runBlocking {
        expect("/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html", QA_ZHENGFANG, null)
        expect("/jsxsd/xskb/xskb_list.do", QA_QIANGZHI, WebImportPageHint.UNKNOWN)
    }

    @Test
    fun sameUrlRechecksWithinWindowAndReturnsOnlyFixedEvidence() = runBlocking {
        withPage("/cas/login?ticket=private-url-ticket#private-fragment", LOGIN) { view, script ->
            val replies = mutableListOf<String>()
            val displayed = mutableListOf<WebImportPageHint?>()
            val url = view.url
            WebImportHintProbe.check(
                current = { view.url == url },
                sample = {
                    val reply = requireNotNull(evaluateWebViewHintScript(view, script))
                    replies += reply
                    if (replies.size == 1) {
                        val replacement = "<h1>个人课表</h1>" + grid("kbtable", course("kbcontent"))
                        val html = JSONObject.quote(replacement)
                        evaluateWebViewHintScript(view, "document.body.innerHTML = $html; true")
                    }
                    reply
                },
                show = { displayed += it },
            )
            assertEquals(listOf(WebImportPageHint.LOGIN, null), displayed)
            assertEquals(url, view.url)
            assertEquals(listOf("2", "1", "1", "1"), replies)
            assertTrue(replies.none { reply -> reply.contains("private-") })
            assertFalse(script.contains("fetch("))
            assertFalse(script.contains("XMLHttpRequest"))
            assertFalse(script.contains("sendBeacon"))
        }
    }

    private suspend fun expect(path: String, markup: String, expected: WebImportPageHint?) =
        withPage(path, markup) { view, script ->
            val raw = requireNotNull(evaluateWebViewHintScript(view, script))
            assertTrue("只允许固定数字证据：$path", raw.toIntOrNull()?.let { it in 0..127 } == true)
            assertEquals(path, expected, WebImportHintProbe.classify(raw))
        }

    private fun course(css: String) =
        """<div class="$css">合成课程 private-course-name<br>1-16周<br>教师：合成甲</div>"""

    private fun grid(id: String, content: String) =
        """<table id='$id'><tr><th>节次</th><th>星期一</th><th>星期二</th><th>星期三</th></tr>
            <tr><th>第1节</th><td>$content</td><td></td><td></td></tr></table>"""

    private fun frame(body: String, attributes: String = "") =
        """<iframe $attributes width="420" height="240" srcdoc="${body.replace("\"", "&quot;")}"></iframe>"""

    private suspend fun withPage(path: String, markup: String, check: suspend (WebView, String) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val source = context.assets.open(WebImportHintProbe.ASSET).bufferedReader().use { it.readText() }
        val script = WebImportHintProbe.script(source)
        withContext(Dispatchers.Main) {
            val loaded = CompletableDeferred<Unit>()
            val webView = WebView(context).apply {
                layout(0, 0, 900, 700)
                settings.javaScriptEnabled = true
                settings.blockNetworkLoads = true
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        loaded.complete(Unit)
                    }
                }
            }
            try {
                val html = if (markup.startsWith("<!doctype html>")) {
                    markup
                } else {
                    "<!doctype html><meta charset='utf-8'><title>private-title</title><body>$markup</body>"
                }
                webView.loadDataWithBaseURL("https://fixture.edu.cn$path", html, "text/html", "UTF-8", null)
                withTimeout(5_000) { loaded.await() }
                check(webView, script)
            } finally {
                webView.destroy()
            }
        }
    }

    private companion object {
        const val LOGIN = """<h1>统一身份认证</h1>
            <form><input name="username" value="private-student-id">
            <input type="password" value="private-password"></form>"""

        // 供统一 QA 通过实际地址栏打开。正方应隐藏提示，强智单星期课表应保留「暂未识别」。
        const val QA_ZHENGFANG = """<!doctype html><meta charset="utf-8"><h1>个人课表</h1>
            <table id="kbgrid_table_0">
              <tr><th>节次</th><th>星期一</th><th>星期二</th></tr>
              <tr><th>第3节</th><td id="1-3"><div class="timetable_con">
                <u class="title">正方合成课</u><br>
                <span title="节/周">(3-4节) 1-3周</span><br>
                <span title="教师">教师：测试</span><br>
                <span title="教室">教室：Z101</span>
              </div></td><td></td></tr>
            </table>"""

        const val QA_QIANGZHI = """<!doctype html><meta charset="utf-8"><h1>个人课表</h1>
            <table id="kbtable">
              <tr><th>节次</th><th>星期一</th></tr>
              <tr><td>第3节</td><td><div class="kbcontent">强智合成课<br>
                <font title="老师">测试教师</font><br>
                <font title="周次(节次)">1-3周[03-04节]</font><br>
                <font title="教室">Q101</font>
              </div></td></tr>
            </table>"""
    }
}
