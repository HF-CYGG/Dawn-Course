package com.dawncourse.feature.import_module

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebImportPageHintTest {
    @Test
    fun classifyOnlyAcceptsFixedEvidence() {
        with(WebImportHintProbe) {
            assertNull(classify("65")) // 可读的课表可覆盖另一框架的不完整证据。
            assertEquals(WebImportPageHint.LOGIN, classify("2"))
            assertEquals(WebImportPageHint.HOME, classify("4"))
            assertEquals(WebImportPageHint.GRADES, classify("8"))
            assertEquals(WebImportPageHint.EXAMS, classify("16"))
            assertEquals(WebImportPageHint.EMPTY, classify("32"))
            listOf(null, "0", "68", "96", "12", "128", "-1", "\"1\"", "1.0", "{\"url\":\"private\"}").forEach {
                assertEquals(WebImportPageHint.UNKNOWN, classify(it))
            }
        }
    }

    @Test
    fun addressSubmissionActivatesOnlyTheVisibleCurrentDocument() {
        val session = WebImportHintSession()
        session.startNavigation(FIRST_URL)
        assertTrue(session.commitVisible(FIRST_URL))
        // 自动选校与初始入口的可见回调只登记文档，探针仍须由地址栏启动。
        assertNull(session.newRequest())
        session.submitAddress(SECOND_URL)
        assertFalse(session.commitVisible(FIRST_URL))
        assertNull(session.newRequest())
        session.startNavigation(SECOND_URL)
        assertTrue(session.commitVisible(SECOND_URL))
        assertFalse(session.commitVisible(SECOND_URL))
        assertTrue(session.finishNavigation(SECOND_URL))
        assertFalse(session.finishNavigation(SECOND_URL))
        val beforeReload = requireNotNull(session.newRequest())
        session.awaitNavigation(SECOND_URL)
        assertFalse(session.commitVisible(SECOND_URL))
        assertFalse(session.finishNavigation(SECOND_URL))
        session.startNavigation(SECOND_URL)
        assertFalse(session.isCurrent(beforeReload))
        assertNull(session.newRequest())
        assertTrue(session.commitVisible(SECOND_URL))
        val beforeBackground = requireNotNull(session.newRequest())
        session.cancel()
        val resumed = requireNotNull(session.newRequest())
        assertFalse(session.isCurrent(beforeBackground))
        assertTrue(session.isCurrent(resumed))
    }

    @Test
    fun fragmentSubmissionCanEnableHintsOnAnAlreadyVisibleDocument() {
        val session = WebImportHintSession()
        session.startNavigation(FIRST_URL)
        assertTrue(session.commitVisible(FIRST_URL))
        session.submitAddress("$FIRST_URL#details", sameDocument = true)
        val first = requireNotNull(session.newRequest())
        val afterHistoryChange = requireNotNull(session.newRequest())
        assertFalse(session.isCurrent(first))
        assertTrue(session.isCurrent(afterHistoryChange))
    }

    @Test
    fun lateMainFrameErrorAndFinishFromAStillLetBCommitAndFinish() {
        val session = WebImportHintSession()
        session.submitAddress(FIRST_URL)
        session.startNavigation(FIRST_URL)
        session.startNavigation(SECOND_URL)
        assertFalse(session.failNavigation(FIRST_URL))
        assertFalse(session.hasFailed)
        assertTrue(session.commitVisible(SECOND_URL))
        assertFalse(session.finishNavigation(FIRST_URL))
        assertTrue(session.finishNavigation(SECOND_URL))
        assertTrue(session.isCurrent(requireNotNull(session.newRequest())))
    }

    @Test
    fun errorForStartedBPreventsItsCommitAndProbe() {
        val session = WebImportHintSession()
        session.submitAddress(FIRST_URL)
        session.startNavigation(FIRST_URL)
        session.startNavigation(SECOND_URL)
        assertTrue(session.failNavigation(SECOND_URL))
        assertTrue(session.hasFailed)
        assertFalse(session.commitVisible(SECOND_URL))
        assertNull(session.newRequest())
    }

    @Test
    fun currentMainFrameErrorBeforeSyntheticStartStillPreventsVisibility() {
        val session = WebImportHintSession()
        session.submitAddress(FIRST_URL)
        session.startNavigation(FIRST_URL)
        // HTTP 错误可能先于 WebView 对错误页补发的开始事件。
        session.awaitNavigation(SECOND_URL)
        assertTrue(session.failNavigation(SECOND_URL))
        session.startNavigation(SECOND_URL)
        assertTrue(session.hasFailed)
        assertFalse(session.commitVisible(SECOND_URL))
        assertNull(session.newRequest())
        assertTrue(session.finishNavigation(SECOND_URL))
        session.awaitNavigation(SECOND_URL)
        session.startNavigation(SECOND_URL)
        assertFalse(session.hasFailed)
        assertTrue(session.commitVisible(SECOND_URL))
    }

    @Test
    fun acceptedRedirectUsesItsTargetForFailureAndIgnoresPreviousUrl() {
        val session = WebImportHintSession()
        session.submitAddress(FIRST_URL)
        session.startNavigation(FIRST_URL)
        session.redirectNavigation("https://redirect.fixture.edu.cn:443#login")
        assertFalse(session.failNavigation(FIRST_URL))
        assertTrue(session.failNavigation("https://redirect.fixture.edu.cn/"))
        assertFalse(session.commitVisible("https://redirect.fixture.edu.cn/#login"))

        session.awaitNavigation(FIRST_URL)
        session.startNavigation(FIRST_URL)
        session.redirectNavigation(SECOND_URL)
        assertTrue(session.commitVisible(SECOND_URL)) // 有些跳转在提交前没有新的开始事件。
    }

    @Test
    fun navigationWhileAResponseIsPendingDiscardsItAndSkipsRecheck() = runBlocking {
        val session = WebImportHintSession()
        session.submitAddress(FIRST_URL)
        session.startNavigation(FIRST_URL)
        session.commitVisible(FIRST_URL)
        val request = requireNotNull(session.newRequest())
        var samples = 0
        val published = mutableListOf<WebImportPageHint?>()
        WebImportHintProbe.check(
            current = { session.isCurrent(request) },
            sample = {
                samples++
                session.startNavigation(SECOND_URL)
                "2"
            },
            show = { published += it },
        )
        assertEquals(1, samples)
        assertTrue(published.isEmpty())
    }

    @Test
    fun keepsTimetableThroughBoundedRechecksAndSoftTimeout() = runBlocking {
        var samples = 0
        val published = mutableListOf<WebImportPageHint?>()
        WebImportHintProbe.check(
            current = { true },
            sample = {
                samples++
                if (samples == 2) null else "1"
            },
            show = { published += it },
        )
        assertEquals(4, samples)
        assertEquals(listOf<WebImportPageHint?>(null), published)
    }

    /** 提示状态只用于显示，提取动作沿用三种入口原有条件。 */
    @Test
    fun extractionDoesNotDependOnHintAndProbeHasSeparateTimeout() {
        val path = "src/main/java/com/dawncourse/feature/import_module"
        val root = listOf(File(path), File("feature/import/$path")).first(File::isDirectory)
        val screen = root.resolve("ImportScreen.kt").readText()
        val extract = screen.substringAfter("fun extractTimetable(document: ImportBrowserDocument)")
            .substringBefore("val extractionDocument =")
        assertTrue(screen.contains("enabled = extractionEnabled"))
        val eligibility = screen.substringAfter("fun requestExtraction(").substringBefore("fun acceptExtraction(")
        assertTrue(eligibility.contains("SchoolCapturePolicy.canCapture(schoolAdapter, document.url)"))
        assertTrue(extract.contains("viewModel.parseSmartTimetable(captured, startUrl, sameNavigation, check)"))
        assertTrue(extract.contains("viewModel.parseGenericTimetable(html, genericProvider, isCurrent = sameNavigation)"))
        assertFalse(extract.contains("pageHint"))
        assertFalse(extract.contains("hintSession"))
        assertTrue(screen.contains("hintSession.commitVisible(url)"))
        assertTrue(screen.contains("request.epoch == pageEpoch && request.browser.url == request.url"))
        assertTrue(screen.contains("hintSession.failNavigation(request.url.toString())"))

        val execution = root.resolve("WebViewScriptExecution.kt").readText()
        val hard = execution.substringAfter("internal suspend fun evaluateWebViewScript(")
            .substringBefore("internal suspend fun evaluateWebViewHintScript(")
        assertTrue(hard.contains("webView.webViewRenderProcess?.terminate()"))
        assertTrue(hard.contains("resetWebViewAfterRendererLoss(webView)"))
        val soft = execution.substringAfter("internal suspend fun evaluateWebViewHintScript(")
            .substringBefore("private suspend fun awaitWebViewJavascript")
        assertTrue(soft.contains("withTimeoutOrNull"))
        assertFalse(soft.contains("terminate"))
        assertFalse(soft.contains("resetWebViewAfterRendererLoss"))
    }

    @Test
    fun extractConfirmationConsumesOnlyTheCurrentDocumentAndCancelReturnsToItsTrigger() {
        val path = "src/main/java/com/dawncourse/feature/import_module"
        val root = listOf(File(path), File("feature/import/$path")).first(File::isDirectory)
        val screen = root.resolve("ImportScreen.kt").readText()
        val chrome = root.resolve("ImportBrowserChrome.kt").readText()
        val request = screen.substringAfter("fun requestExtraction(").substringBefore("fun acceptExtraction(")
        val accept = screen.substringAfter("fun acceptExtraction(").substringBefore("fun extractTimetable(")
        val cancel = screen.substringAfter("fun dismissExtraction(").substringBefore("fun requestExtraction(")
        val focus = screen.substringAfter("val focusReturn = pendingExtractionFocus").substringBefore("diagnosticDocument?.takeIf")
        val invalidate = screen.substringAfter("fun invalidatePage()").substringBefore("LaunchedEffect(active)")
        assertFalse(request.contains("extractTimetable("))
        assertTrue(accept.indexOf("requestedExtraction = null") in 0 until accept.indexOf("!canReadDocument(document)"))
        assertTrue(cancel.contains("if (requestedExtraction !== request) return"))
        assertTrue(cancel.contains("!request.fromDiagnosticRetry && currentDocument(request.document)"))
        assertTrue(invalidate.contains("requestedExtraction = null"))
        assertTrue(invalidate.contains("pendingExtractionFocus = null"))
        assertTrue(screen.contains("onConfirm = { if (acceptExtraction(extraction)) extractTimetable(extraction.document) }"))
        assertTrue(screen.contains("if (!acceptExtraction(extraction)) return@read"))
        assertTrue(screen.contains("requestExtraction(document, fromDiagnosticRetry = true)"))
        assertTrue(focus.indexOf("withFrameNanos") in 0 until focus.indexOf("extractFocusRequester.requestFocus("))
        assertTrue(focus.contains("!canReadDocument(focusReturn.document)"))
        assertTrue(chrome.contains("Modifier.focusRequester(extractFocusRequester)"))
    }

    private companion object {
        const val FIRST_URL = "https://fixture.edu.cn/timetable?term=a"
        const val SECOND_URL = "https://fixture.edu.cn/timetable?term=b"
    }
}
