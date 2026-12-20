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
            assertEquals(WebImportPageHint.ZHENGFANG_PENDING, classify("128"))
            listOf(null, "0", "68", "96", "12", "256", "-1", "\"1\"", "1.0", "{\"url\":\"private\"}").forEach {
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
        val extract = screen.substringAfter("fun extractTimetable(request: ExtractionRequest)").substringBefore("val canOpenPersonal")
        val diagnostic = screen.substringAfter("diagnosticDocument?.takeIf").substringBefore("val pagePalette")
        val request = screen.substringAfter("fun requestExtraction(").substringBefore("fun acceptExtraction(")
        val dockAction = screen.substringAfter("visible = !dockHidden,", "")
            .substringBefore("private fun guardedSmartAction(", "")
            .substringBefore("\n            }", "")
            .substringAfter("\n                ImportBrowserDock(", "")
            .substringBefore("\n                )", "")
            .substringAfter("onExtract = {", "")
            .substringBefore("\n                    },", "")
        assertTrue("找不到浏览器 Dock 的提取回调", dockAction.isNotBlank())
        val retryGate = diagnostic.substringAfter("fun retryAction()").substringBefore("val retry = retryAction()")
        val manualAction = diagnostic.substringAfter("onRetry = if (retry != null)")
            .substringBefore("extraActions =")
        assertTrue(screen.contains("val canExtract = active && !capturingSchool && !isLoading && !uiState.isLoading"))
        assertTrue(screen.contains("val extractionEnabled = canExtract && extractionDocument != null && !pageLoadFailed && !extractionComplete"))
        assertTrue(dockAction.contains("extractionDocument?.let { requestExtraction(it) }"))
        assertFalse(dockAction.contains("dockStatus"))
        assertFalse(dockAction.contains("openDiagnostic"))
        assertFalse(request.contains("pageHint"))
        assertFalse(request.contains("timetableDetected"))
        assertTrue(request.contains("SchoolCapturePolicy.canCapture(schoolAdapter, document.url)"))
        assertTrue(screen.contains("val canAct = canUseDiagnostic(document)"))
        assertTrue(retryGate.contains("actionAllowed = canUseDiagnostic(document)"))
        assertTrue(retryGate.contains("pageLoadFailed = pageLoadFailed"))
        assertTrue(retryGate.contains("canReload = allowedHttpUrl("))
        assertTrue(retryGate.contains("canExtract = currentDocument(document)"))
        val recheck = manualAction.indexOf("if (requestedExtraction == null && retryAction() == retry)")
        assertTrue(recheck in 0 until manualAction.indexOf("reloadOrStop()"))
        assertTrue(recheck in 0 until manualAction.indexOf("requestExtraction(document, fromDiagnosticRetry = true)"))
        assertFalse(manualAction.contains("dockStatus"))
        assertFalse(manualAction.contains("pageHint"))
        assertTrue(extract.contains("if (!acceptExtraction(request)) return"))
        assertTrue(extract.contains("viewModel.parseSmartTimetable(captured, sameNavigation, check)"))
        assertTrue(extract.contains("viewModel.parseGenericTimetable(html, genericProvider, isCurrent = sameNavigation)"))
        assertFalse(extract.contains("pageHint"))
        assertFalse(extract.contains("hintSession"))
        assertFalse(extract.contains("openDiagnostic"))
        assertTrue(screen.contains("hintSession.commitVisible(url)"))
        val initialLoad = screen.substringAfter("if (ownsBrowser() && entryUrl != null)").substringBefore("} else if")
        assertTrue(initialLoad.indexOf("prepareMainFrameLoad(entryUrl)") in
            0 until initialLoad.indexOf("hintSession.submitAddress(entryUrl)"))
        assertTrue(initialLoad.indexOf("hintSession.submitAddress(entryUrl)") in 0 until initialLoad.indexOf("loadUrl(entryUrl)"))
        assertTrue(screen.contains("request.epoch == pageEpoch && request.browser.url == request.url"))
        assertTrue(screen.contains("hintSession.failNavigation(request.url.toString())"))

        val execution = root.resolve("WebViewScriptExecution.kt").readText()
        val hard = execution.substringAfter("internal suspend fun evaluateWebViewScript(")
            .substringBefore("internal suspend fun evaluateWebViewHintScript(")
        assertTrue(hard.contains("webView.webViewRenderProcess?.terminate()"))
        assertTrue(hard.contains("resetWebViewAfterRendererLoss(webView)"))
        assertTrue(hard.indexOf("currentCoroutineContext().ensureActive()") in 0 until hard.indexOf("terminate()"))
        assertTrue(hard.indexOf("if (isCurrent?.invoke() == true)") in 0 until hard.indexOf("terminate()"))
        val soft = execution.substringAfter("internal suspend fun evaluateWebViewHintScript(")
            .substringBefore("private suspend fun awaitWebViewJavascript")
        assertTrue(soft.contains("withTimeoutOrNull"))
        assertFalse(soft.contains("terminate"))
        assertFalse(soft.contains("resetWebViewAfterRendererLoss"))
    }

    @Test
    fun browserExtractDialogsOnlyConsumeTheCurrentRequest() {
        val path = "src/main/java/com/dawncourse/feature/import_module"
        val root = listOf(File(path), File("feature/import/$path")).first(File::isDirectory)
        val screen = root.resolve("ImportScreen.kt").readText()
        val request = screen.substringAfter("fun requestExtraction(").substringBefore("fun acceptExtraction(")
        val dismiss = screen.substringAfter("fun dismissExtraction(").substringBefore("fun captureReadOrigin(")
        val accept = screen.substringAfter("fun acceptExtraction(").substringBefore("val reviewRequest =")
        val document = screen.substringAfter("fun currentDocument(").substringBefore("fun currentDiagnostic(")
        val navigation = screen.substringAfter("fun invalidatePage()").substringBefore("fun launchBrowserCapture(")
        val school = screen.substringAfter("val extraction = requestedExtraction").substringBefore("if (active && showGenericFallback)")
        val generic = screen.substringAfter("fun extractTimetable(request: ExtractionRequest)").substringBefore("val canOpenPersonal")

        assertTrue(request.indexOf("!canReadDocument(document) || requestedExtraction != null") in
            0 until request.indexOf("requestedExtraction = ExtractionRequest("))
        assertTrue(dismiss.indexOf("if (requestedExtraction !== request) return") in
            0 until dismiss.indexOf("requestedExtraction = null"))
        val identityCheck = accept.indexOf("if (requestedExtraction !== request) return false")
        val consume = accept.indexOf("requestedExtraction = null")
        assertTrue(identityCheck in 0 until consume)
        assertTrue(consume in 0 until accept.indexOf("!canReadDocument(document)"))
        assertTrue(accept.contains("request.queryModern != canQueryModernOn(document.url)"))
        assertTrue(document.contains("document.view === webView && document.epoch == pageEpoch"))
        assertTrue(document.contains("document.view.url == document.url && !pageLoadFailed"))
        assertTrue(navigation.contains("requestedExtraction = null"))

        assertTrue(school.contains("DawnActionDialog("))
        assertFalse(school.contains("DawnConfirmDialog("))
        assertTrue(school.indexOf("if (!acceptExtraction(extraction)) return@read") in
            0 until school.indexOf("launchBrowserCapture(currentWebView)"))
        assertTrue(school.contains("queryModern = extraction.queryModern"))
        assertTrue(generic.indexOf("if (!acceptExtraction(request)) return") in
            0 until generic.indexOf("launchBrowserCapture(current)"))
        assertTrue(generic.contains("DawnConfirmDialog("))
        assertTrue(school.contains("onDismissRequest = { dismissExtraction(extraction) }"))
        assertTrue(generic.contains("onDismissRequest = { dismissExtraction(extraction) }"))
        assertTrue(generic.contains("onConfirm = { extractTimetable(extraction) }"))
        assertTrue(generic.contains("queryModern = request.queryModern"))
    }

    @Test
    fun browserExtractCancellationKeepsTheOriginalTriggerFocusable() {
        val path = "src/main/java/com/dawncourse/feature/import_module"
        val root = listOf(File(path), File("feature/import/$path")).first(File::isDirectory)
        val screen = root.resolve("ImportScreen.kt").readText()
        val dock = root.resolve("ImportBrowserChrome.kt").readText().substringAfter("internal fun ImportBrowserDock(")
        val dismiss = screen.substringAfter("fun dismissExtraction(").substringBefore("fun captureReadOrigin(")
        val back = screen.substringAfter("fun goBackInBrowser()").substringBefore("fun canExitBrowser()")
        val returnFocus = screen.substringAfter("val focusReturn = pendingExtractionFocus").substringBefore("diagnosticDocument?.takeIf")
        val navigation = screen.substringAfter("fun invalidatePage()").substringBefore("fun launchBrowserCapture(")
        val school = screen.substringAfter("val extraction = requestedExtraction").substringBefore("if (active && showGenericFallback)")
        val generic = screen.substringAfter("fun extractTimetable(request: ExtractionRequest)").substringBefore("val canOpenPersonal")
        val buttons = screen.substringAfter("visible = !dockHidden,", "")
            .substringBefore("private fun guardedSmartAction(", "")
            .substringBefore("\n            }", "")
            .substringAfter("\n                ImportBrowserDock(", "")
            .substringBefore("\n                )", "")
        assertTrue("找不到浏览器 Dock 调用", buttons.isNotBlank())
        val dockEnabled = screen.substringAfter("val extractionEnabled =").substringBefore("val extractFocusRequester")
        val diagnostic = screen.substringAfter("diagnosticDocument?.takeIf").substringBefore("val pagePalette")
        val retry = diagnostic.substringAfter("onRetry =").substringBefore("extraActions =")
        val accept = screen.substringAfter("fun acceptExtraction(").substringBefore("val reviewRequest =")

        assertTrue(school.contains("TextButton(onClick = { dismissExtraction(extraction) }"))
        assertTrue(school.contains("onDismissRequest = { dismissExtraction(extraction) }"))
        assertTrue(generic.contains("onDismissRequest = { dismissExtraction(extraction) }"))
        assertTrue(back.contains("dismissExtraction(it)"))
        assertTrue(dismiss.contains("!request.fromDiagnosticRetry && currentDocument(request.document) && !dockHidden"))
        assertFalse(dismiss.contains("launchBrowserCapture"))
        assertFalse(dismiss.contains("updateResultText"))
        assertFalse(dismiss.contains("diagnosticDocument ="))
        assertTrue(navigation.contains("pendingExtractionFocus = null"))
        assertFalse(dockEnabled.contains("requestedExtraction"))
        assertTrue(buttons.contains("enabled = extractionEnabled"))
        assertTrue(buttons.contains("extractFocusRequester = extractFocusRequester"))
        assertTrue(dock.contains("Modifier.focusRequester(extractFocusRequester)"))
        assertTrue(dock.contains("enabled = enabled && isExtractAction"))
        assertFalse(diagnostic.substringBefore("onRetry =").contains("requestedExtraction"))
        val retryExtract = retry.substringAfter("ImportDiagnosticRetry.Extract ->")
        assertTrue(retryExtract.contains("requestExtraction(document, fromDiagnosticRetry = true)"))
        assertFalse(retryExtract.contains("dismiss()"))
        assertTrue(accept.indexOf("request.fromDiagnosticRetry && diagnosticDocument !== document") in
            0 until accept.indexOf("if (request.fromDiagnosticRetry) diagnosticDocument = null"))

        val frame = returnFocus.indexOf("withFrameNanos { }")
        val focus = returnFocus.indexOf("extractFocusRequester.requestFocus(")
        assertTrue(returnFocus.indexOf("!extractionEnabled || dockHidden || !windowFocused") in 0 until frame)
        assertTrue(frame in 0 until returnFocus.indexOf("pendingExtractionFocus !== focusReturn || !hostWindow.isWindowFocused"))
        assertTrue(returnFocus.indexOf("!canReadDocument(focusReturn.document)") in frame until focus)
    }

    @Test
    fun qidiEvaluationRecoversOnlyTheCurrentMainDocument() {
        val path = "src/main/java/com/dawncourse/feature/import_module/QidiAutoSyncScreen.kt"
        val screen = listOf(File(path), File("feature/import/$path")).first(File::isFile).readText()
        val evaluate = screen.substringAfter("suspend fun suspendEvaluateJs(").substringBefore("suspend fun captureCloudPreview")
        val invalidate = screen.substringAfter("fun invalidateDocument()").substringBefore("fun loadSyncPage(")
        val navigate = screen.substringAfter("fun loadSyncPage(").substringBefore("DisposableEffect(viewModel, importViewModel")
        assertTrue(screen.contains("webView === view && pageEpoch == epoch && view.tag != null && view.url == url"))
        assertTrue(evaluate.contains("ownsDocument(view, epoch, url) && belongsToRequest()"))
        assertTrue(evaluate.contains("evaluateWebViewScript(view, script, isCurrent = ::current)"))
        assertTrue(invalidate.indexOf("finishExtraction(it)") in 0 until invalidate.indexOf("pageEpoch++"))
        assertTrue(navigate.indexOf("invalidateDocument()") in 0 until navigate.indexOf("view.loadUrl(url)"))
        assertTrue(screen.contains("if (view.tag != null && request.isForMainFrame) onDocumentInvalidated(view)"))
        assertTrue(screen.contains("suspendEvaluateJs(wv, js, ::current)"))
        assertTrue(screen.contains("suspendEvaluateJs(wv, \"window.__dawnReady?window.__dawnResult:null\", ::current)"))
    }

    private companion object {
        const val FIRST_URL = "https://fixture.edu.cn/timetable?term=a"
        const val SECOND_URL = "https://fixture.edu.cn/timetable?term=b"
    }
}
