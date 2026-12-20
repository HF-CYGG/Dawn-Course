package com.dawncourse.feature.import_module

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 导入 UI/ViewModel 不得绕过共享脱敏与显式原文授权边界。 */
class ImportDiagnosticPrivacyContractTest {
    @Test
    fun smartOptionUsesBundledParsersAndCurrentDocument() {
        val screen = sourceFile("ImportScreen.kt")
        val dialog = sourceFile("SchoolDirectoryDialog.kt")
        val viewModel = sourceFile("ImportViewModel.kt")
        val capture = screen.substringAfter("fun extractTimetable(document: ImportBrowserDocument, queryModern: Boolean)")
            .substringBefore("val extraction = requestedExtraction")
        val smart = viewModel.substringAfter("internal suspend fun parseSmartTimetable(")
            .substringBefore("private fun showLocalFileFailure(")
        assertTrue(dialog.contains("R.string.directory_smart"))
        assertTrue(screen.contains("document.view === webView && document.epoch == pageEpoch"))
        assertTrue(capture.contains("WebViewEduFingerprintProbe.withTimetableCapture(script)"))
        assertTrue(capture.contains(") == captured && sameNavigation()"))
        assertTrue(capture.contains("viewModel.parseSmartTimetable(captured, sameNavigation, check)"))
        assertTrue(smart.contains("parseVisibleWebTimetable(sameNavigation, sameCapture"))
        assertTrue(smart.contains("smartFallbackProviders(ranked)"))
        assertTrue(smart.contains("readGenericBuiltIn(capture.localHtml, provider)"))
        assertFalse(smart.contains("requestLlmConsent"))
        assertFalse(smart.contains("reportParseSessionFeedback"))
        assertFalse(smart.contains("prepareScriptCandidate"))
    }

    @Test
    fun manualAndSmartShareTheScopedQiangZhiBundledFallback() {
        val viewModel = sourceFile("ImportViewModel.kt")
        assertTrue(viewModel.contains("readGenericQiangZhiWebTimetable(html, qiangZhiApiEngine)"))
        assertTrue(viewModel.substringAfter("fun parseGenericTimetable(").substringBefore("private suspend fun parseVisibleWebTimetable(")
            .contains("readGenericBuiltIn(html, provider)"))
        assertTrue(viewModel.substringAfter("internal suspend fun parseSmartTimetable(").substringBefore("private fun showLocalFileFailure(")
            .contains("readGenericBuiltIn(capture.localHtml, provider)"))
    }

    @Test
    fun zhengfangReviewRechecksCurrentCaptureAndNeverRequestsReplacement() {
        val screen = sourceFile("ImportScreen.kt")
        val viewModel = sourceFile("ImportViewModel.kt")
        val review = screen.substringAfter("val reviewRequest = pendingZhengfangReview")
            .substringBefore("val extraction = requestedExtraction")
        val parser = viewModel.substringAfter("internal suspend fun parseZhengfangMobileTimetable(")
            .substringBefore("private suspend fun parseVisibleWebTimetable(")
        assertTrue(review.contains("pendingZhengfangReview !== reviewRequest || !canReadDocument(reviewRequest.document)"))
        assertTrue(screen.contains("isCurrent() && readZhengfang(current, isCurrent) == capture"))
        assertTrue(screen.contains("capture::matchesVisibleResult"))
        assertTrue(screen.contains("request.queryModern != canQueryModernOn(document.url)"))
        assertTrue(screen.contains("matchesZhengfangModernSnapshot(current, capture.contentTerm, capture.revision, isCurrent)"))
        assertTrue(screen.contains("matchesZhengfangModernSnapshot(current, confirmedTerm, revision, isCurrent)"))
        assertTrue(parser.contains("allowReplace = false"))
        assertTrue(parser.contains("isCurrent = stillCurrent"))
    }

    @Test
    fun browserDiagnosticSheetKeepsHelpAndCurrentDocumentRetryWithoutExport() {
        val source = sourceFile("ImportScreen.kt")
        val browser = source.substringAfter("private fun WebViewStep(")
            .substringBefore("private fun ImportAddressField(")
        val diagnostic = browser.substringAfter("diagnosticDocument?.takeIf").substringBefore("val qiangZhiBaseUrl")
        assertTrue(diagnostic.contains("R.string.import_browser_help_steps"))
        assertTrue(diagnostic.contains("if (requestedExtraction == null && retryAction() == retry)"))
        assertTrue(diagnostic.contains("requestExtraction(document, fromDiagnosticRetry = true)"))
        assertFalse(browser.contains("pendingHtmlForExport"))
        assertFalse(browser.contains("cloudVisibleTimetableScript"))
    }

    @Test
    fun importSurfacesDoNotOpenOrSubmitCloudConsent() {
        val screen = sourceFile("ImportScreen.kt")
        val model = sourceFile("ImportViewModel.kt")

        assertFalse(screen.contains("LlmConsentDialog("))
        assertFalse(model.contains("submitLlmParseTaskUseCase"))
        assertFalse(model.contains("reportParseResultUseCase"))
        assertFalse(model.contains("diagnosticSampleRepository.saveRaw("))
        assertFalse(model.contains("diagnosticSampleRepository.saveSanitized("))
        assertTrue(model.contains("diagnosticSampleRepository.cleanupExpired()"))
    }

    /** 多解析器尝试各自累计隔离执行结果的固定诊断数。 */
    @Test
    fun qidiAccumulatesDiagnosticsFromEveryIsolatedExecution() {
        val model = sourceFile("ImportViewModel.kt")
        val extraction = model.substringAfter("internal fun parseResultFromWebView(")
            .substringBefore("private fun readExportedCourses(")

        assertTrue(extraction.contains("var droppedCount = 0"))
        assertTrue(extraction.contains("droppedCount += execution.diagnostics.size"))
        assertFalse(extraction.contains("lastRunDiagnostics"))
    }

    /** 读取当前模块源码；兼容从仓库根或模块目录启动测试。 */
    @Test
    fun qidiDisplaysPublicFailureAndRetriesThroughTheLiveExtractionScope() {
        val source = sourceFile("QidiAutoSyncScreen.kt")
        val sheet = source.substringAfter("syncNotice?.takeIf {").substringBefore("if (showEndpointDialog)")
        assertTrue(sheet.contains("val reason = qidiErrorReasonLabel(notice.reason, providerName, providerLabel)"))
        assertTrue(sheet.contains("summary = \"\$reason\\n\$stepLine\""))
        assertTrue(sheet.contains("R.string.import_support_qq"))
        assertTrue(sheet.contains("ImportSupportDialog(qqGroup"))
        val retryGate = source.substringAfter("fun canRetryExtraction(").substringBefore("fun startExtractFlow(")
        assertTrue(retryGate.contains("ownsExtractionDocument(document)"))
        assertTrue(source.contains("ownsDocument(document.browser, document.epoch, document.url)"))
        assertTrue(source.contains("document.year == targetYear && document.term == targetTerm"))
        assertTrue(source.contains("ManualExtraction(SyncStep.Compare)"))
        assertTrue(source.contains("TermOptionsFallback(SyncStep.SelectTerm)"))
        assertTrue(retryGate.contains("syncStep == entry.step"))
        assertTrue(retryGate.contains("!live.isLoading"))
        val retry = sheet.substringAfter("onRetry =")
        val recheck = retry.indexOf("ownsNotice() && canRetryExtraction(retryDocument, retryEntry)")
        assertTrue(recheck in 0 until retry.indexOf("ManualExtraction -> startExtractFlow(retryDocument)"))
        assertTrue(recheck in 0 until retry.indexOf("TermOptionsFallback -> startTermOptionsFallback(retryDocument)"))
        assertFalse(retry.contains("confirmLlmConsent"))
        assertFalse(retry.contains("triggerParseFailureFlow"))
        val fallback = source.substringAfter("fun startTermOptionsFallback(").substringBefore("triggerParseFailureFlow =")
        assertTrue(fallback.indexOf("!canRetryExtraction(expected, entry)") in 0 until
            fallback.indexOf("captureCurrentPageHtml()"))
        assertTrue(fallback.contains("expected == null && termReadFallbackTriggered"))
        assertTrue(fallback.contains("owner = extraction.owner"))
    }

    @Test
    fun qidiFeedbackAndPageShareTheSamePersistedUndoTarget() {
        val source = sourceFile("QidiAutoSyncScreen.kt")
        val publication = source.substringAfter("DisposableEffect(completedBatch?.batchId").substringBefore("BackHandler(")
        assertTrue(publication.startsWith(", provider, feedback)"))
        assertTrue(publication.contains("publishedSuccessBatchId != batchId"))
        assertTrue(publication.contains("actionKey = batchId.takeIf { canUndo }"))
        assertTrue(publication.contains("undoAppliedSync(batchId)"))
        assertTrue(publication.contains("viewModel.latestSyncBatchId.first { it != batchId }"))
        assertTrue(source.contains("onAction = if (canUndo) ({ undoAppliedSync(completedBatch.batchId) })"))
        val handler = source.substringAfter("fun undoAppliedSync(").substringBefore("fun applyOptionSnapshot(")
        assertTrue(handler.indexOf("viewModel.latestSyncBatchId.value != expectedBatchId") in 0 until
            handler.indexOf("viewModel.undoSyncChanges(expectedBatchId)"))
        assertTrue(source.contains("undoLatest(importCommitRepository, batchId)"))
        assertTrue(publication.contains("handle?.dismiss()"))
    }

    @Test
    fun qidiParsingAndPreviewAreScopedToTheSameExtraction() {
        val source = sourceFile("QidiAutoSyncScreen.kt")
        val model = sourceFile("ImportViewModel.kt")
        val preview = source.substringAfter("syncPreview?.takeIf").substringBefore("if (showNoSemesterDialog)")
        val submit = preview.indexOf("commitSyncChanges(preview, selected, extraction.owner)")
        assertTrue(preview.indexOf("!ownsExtraction(extraction)") in 0 until submit)
        assertTrue(source.contains("importViewModel.qidiParseState(extraction.owner)?.isLoading == false"))
        val cancellation = model.substringAfter("fun cancelQidiParse(").substringBefore("private fun launchQidiImportRead(")
        assertTrue(cancellation.indexOf("it.owner === owner") in 0 until cancellation.indexOf("read.job?.cancel()"))
    }

    @Test
    fun qidiDiscardsWebViewErrorBodiesBeforeRenderingOrLogging() {
        val source = sourceFile("QidiAutoSyncScreen.kt")
        val callback = source.substringAfter("onPageError = {", "").substringBefore("private fun CaptchaImage(")
        assertTrue(callback.contains("subTitle = resources.getString(R.string.qidi_progress_page_failed)"))
        assertTrue(callback.contains("addLog(R.string.qidi_progress_page_failed, SyncLogType.ERROR)"))
        assertTrue(source.contains("onPageError: () -> Unit"))
        for (raw in listOf("error.description", "errorMsg:", "errorMsgMatch", "loginErrorMessage")) {
            assertFalse(source.contains(raw))
        }
        val logs = source.substringAfter("private fun QidiLogPanel(", "").substringBefore("private fun qidiProgressLabel(")
        assertTrue(logs.contains("QidiLogEntry("))
        assertFalse(logs.contains("TextButton("))
    }

    @Test
    fun qidiKnownFailuresKeepSpecificPublicMessages() {
        assertEquals(R.string.qidi_progress_page_failed, qidiErrorReasonResource("页面加载失败", "正方"))
        assertEquals(R.string.qidi_local_parse_timeout, qidiErrorReasonResource("本地解析超时，请重试", "正方"))
        assertEquals(R.string.qidi_error_unlinked_provider, qidiErrorReasonResource("未绑定正方凭据", "正方"))
    }

    @Test
    fun qidiUnknownFailureTextUsesGenericResource() {
        val externalReasons = listOf(
            "",
            "页面加载失败 https://school.test/?session=synthetic",
            "<span>合成账号</span>",
            "Cookie: synthetic",
        )
        for (reason in externalReasons) {
            assertEquals(R.string.qidi_progress_not_finished, qidiErrorReasonResource(reason, "正方"))
        }
    }

    @Test
    fun leavingBrowserCancelsOnlyItsReadAndDoesNotReleaseAnotherOperation() {
        val viewModel = sourceFile("ImportViewModel.kt")
        val screen = sourceFile("ImportScreen.kt")
        val cancelling = viewModel.substringAfter("fun cancelBrowserImportRead(").substringBefore("private fun launchImportRead(")
        assertTrue(cancelling.contains("it.origin.session === session"))
        assertTrue(cancelling.indexOf("browserImportRead = null") in 0 until cancelling.indexOf("read.job?.cancel()"))
        assertTrue(cancelling.contains("if (read.busy && _uiState.value.step == ImportStep.WebView)"))
        assertTrue(screen.contains("onDispose { viewModel.cancelBrowserImportRead(browserSession) }"))
        assertTrue(screen.contains("browserOrigin = apiDialogOrigin"))
    }

    @Test
    fun sameUrlNavigationInvalidatesBrowserReadBeforeItCanPublish() {
        val model = sourceFile("ImportViewModel.kt")
        val screen = sourceFile("ImportScreen.kt")
        val invalidation = screen.substringAfter("fun invalidatePage()").substringBefore("fun launchBrowserCapture")
        val api = model.substringAfter("internal fun runQiangZhiApiImport(")
        assertTrue(screen.contains("document.view === webView && document.epoch == pageEpoch"))
        assertTrue(screen.contains("ImportBrowserReadOrigin(browserSession) { currentDocument(document) }"))
        assertTrue(invalidation.indexOf("pageEpoch++") in 0 until invalidation.indexOf("cancelBrowserImportRead(browserSession)"))
        assertTrue(model.contains("read.origin.isCurrent()"))
        assertTrue(model.contains("totalWeeks, browserOrigin = null"))
        assertTrue(api.contains("isCurrent = { current() }"))
        assertTrue(api.contains("if (current()) _uiState.update"))
    }

    private fun sourceFile(name: String): String {
        val candidates = listOf(
            File("src/main/java/com/dawncourse/feature/import_module/$name"),
            File("feature/import/src/main/java/com/dawncourse/feature/import_module/$name")
        )
        return candidates.firstOrNull(File::isFile)?.readText()
            ?: error("找不到源码：$name")
    }
}
