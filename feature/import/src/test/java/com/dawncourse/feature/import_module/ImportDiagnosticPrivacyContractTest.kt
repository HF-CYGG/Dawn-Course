package com.dawncourse.feature.import_module

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 导入入口保持文档作用域，导入失败和求助流程只处理本地内容。 */
class ImportDiagnosticPrivacyContractTest {
    /** 智能导入连接本地捕获与 APK 解析器，学校卡继续使用独立采集范围。 */
    @Test
    fun smartOptionReachesBundledParserPipelineFromGenericWebView() {
        val screen = sourceFile("ImportScreen.kt")
        val dialog = sourceFile("SchoolDirectoryDialog.kt")
        val viewModel = sourceFile("ImportViewModel.kt")
        val capture = screen.substringAfter("fun extractTimetable(request: ExtractionRequest)").substringBefore("val canOpenPersonal")
        val eligibility = screen.substringAfter("fun requestExtraction(").substringBefore("val reviewRequest =")
        val parser = viewModel.substringAfter("internal suspend fun parseSmartTimetable(")
            .substringBefore("private fun showLocalFileFailure(")
        val genericChoice = dialog.substringAfter("fun GenericTimetableDialog(").substringBefore("private fun SchoolAdapterChoice(")
        assertTrue(genericChoice.contains("onClick = onSmart"))
        assertTrue(screen.contains("onSmart = viewModel::openSmartTimetable"))
        assertTrue(eligibility.contains("SchoolCapturePolicy.canCapture(schoolAdapter, document.url)"))
        assertTrue(capture.contains("viewModel.parseSmartTimetable(captured, sameNavigation, check)"))
        assertTrue(capture.contains("viewModel.parseGenericTimetable(html, genericProvider, isCurrent = sameNavigation)"))
        val zhengfang = capture.substringAfter("val handledZhengfang = handleZhengfangWebExtract(")
            .substringBefore("val script = withContext")
        assertTrue(zhengfang.contains("readZhengfang(current, sameNavigation, queryModern = request.queryModern)"))
        assertTrue(zhengfang.contains("R.string.import_browser_zhengfang_week_view"))
        assertTrue(zhengfang.contains("ZhengfangReviewRequest(request.document, PendingZhengfangReview.Generic(it))"))
        assertTrue(zhengfang.contains("onLocalPreview = { previewZhengfang(current, it, sameNavigation) }"))
        assertTrue(zhengfang.contains("if (handledZhengfang) return@launchBrowserCapture"))
        assertTrue(capture.indexOf("if (handledZhengfang) return@launchBrowserCapture") <
            capture.indexOf("WebViewEduFingerprintProbe.withTimetableCapture(script)"))
        assertTrue(parser.contains("readGenericBuiltIn(capture.localHtml, provider, smartCapture = capture)"))
        assertTrue(parser.contains("isCurrent = stillCurrent"))
        assertTrue(parser.contains("smartFallbackProviders(ranked)"))
        assertFalse(parser.contains("getScriptWithInfo"))
    }

    @Test
    fun zhengfangConfirmationRechecksTheBrowserAndOnlyUsesTheMergeReview() {
        val screen = sourceFile("ImportScreen.kt")
        val model = sourceFile("ImportViewModel.kt")
        val confirmation = screen.substringAfter("val reviewRequest = pendingZhengfangReview")
            .substringBefore("val extraction = requestedExtraction")
        assertTrue(confirmation.contains("pendingZhengfangReview !== reviewRequest || !canReadDocument(reviewRequest.document)"))
        val recheck = confirmation.indexOf("recheckZhengfang(current, zhengfangReview.capture, sameNavigation)")
        assertTrue(recheck >= 0 && confirmation.indexOf("previewZhengfang(current, zhengfangReview.capture, sameNavigation)") > recheck)
        val schoolRecheck = confirmation.indexOf("recheckSchoolSchedule(current, zhengfangReview.capture")
        assertTrue(schoolRecheck >= 0 && confirmation.indexOf("previewSchoolSchedule(current, zhengfangReview.capture") > schoolRecheck)
        assertTrue(confirmation.contains("if (!matches)"))
        assertTrue(confirmation.contains("R.string.import_zhengfang_v9_mobile_review_body"))
        assertTrue(confirmation.contains("if (mobileReview) R.string.import_zhengfang_v9_mobile_review_action"))
        val schoolRead = screen.substringAfter("val extraction = requestedExtraction").substringBefore("if (active && showGenericFallback)")
        val verifyAdapter = schoolRead.indexOf("viewModel.verifySchoolCapture(schoolAdapter, stillOnPage)")
        assertTrue(verifyAdapter >= 0 && schoolRead.indexOf("captureSchoolSchedule(") > verifyAdapter)
        assertTrue(schoolRead.contains("extraction.document, PendingZhengfangReview.School(capture, confirmed)"))
        assertTrue(screen.contains("viewModel.parseSelectedSchool(capture, confirmedTerm, isCurrent)"))
        assertTrue(screen.contains("if (capture.requiresVisibleRecheck) recheckSchoolSchedule"))
        assertTrue(screen.contains("viewModel.parseZhengfangMobileTimetable(capture, isCurrent) { recheckZhengfang"))
        assertTrue(screen.contains("if (uiState.reviewAllowsReplace) FilterChip("))
        val zhengfang = model.substringAfter("internal suspend fun parseZhengfangMobileTimetable(")
            .substringBefore("private suspend fun parseVisibleWebTimetable(")
        assertTrue(zhengfang.contains("readGenericBuiltIn(capture.input, TimetableHtmlProvider.ZHENGFANG)"))
        assertTrue(zhengfang.contains("allowReplace = false"))
        assertTrue(model.contains("allowReplace = capture.kind != SchoolScheduleCapture.Kind.ZHENGFANG_V9"))
        assertTrue(model.contains("importCommitRepository.previewChanges(request, state.reviewApplyMode())"))
        val commit = model.substringAfter("fun confirmImportChanges(").substringBefore("fun undoLastImport(")
        assertTrue(commit.indexOf("!state.acceptsReviewChanges(preview)") in
            0 until commit.indexOf("batchAccess.commitChanges(importCommitRepository, preview"))
    }

    @Test
    fun smartLocalPreviewRechecksCapturedDataAndNavigation() {
        val screen = sourceFile("ImportScreen.kt")
        val model = sourceFile("ImportViewModel.kt")
        assertTrue(screen.contains("webView === current && pageEpoch == epoch && current.url == startUrl"))
        assertTrue(screen.contains("WebViewEduFingerprintProbe.withTimetableCapture(script)"))
        assertTrue(screen.contains(") == captured && sameNavigation()"))
        assertTrue(model.contains("readAndReview { current() && sameCapture() && current() }"))
        assertFalse(model.contains("capture.cloudPreview"))
    }

    @Test
    fun manualAndSmartShareTheScopedQiangZhiBundledFallback() {
        val viewModel = sourceFile("ImportViewModel.kt")
        assertTrue(viewModel.contains("html, qiangZhiApiEngine, smart = smartCapture != null"))
        assertTrue(viewModel.substringAfter("fun parseGenericTimetable(").substringBefore("internal suspend fun parseSmartTimetable(")
            .contains("readGenericBuiltIn(html, provider)"))
        assertTrue(viewModel.substringAfter("internal suspend fun parseSmartTimetable(").substringBefore("private fun showLocalFileFailure(")
            .contains("readGenericBuiltIn(capture.localHtml, provider, smartCapture = capture)"))
    }

    @Test
    fun onlyPreviewedSyntheticExampleCanBeCopiedOrShared() {
        val outlets = listOf(
            "onCopy =", "diagnosticLog =", "setClipEntry", "ClipboardManager",
            "ClipData", "Intent.createChooser", "Intent(Intent.ACTION_SEND",
            "ActivityResultContracts.CreateDocument", "openOutputStream(", "buildSanitizedDiagnosticExport",
        )
        for (name in listOf("ImportScreen.kt", "QidiAutoSyncScreen.kt")) {
            val screen = sourceFile(name)
            for (outlet in outlets) assertFalse("$name 包含失败信息导出入口 $outlet", screen.contains(outlet))
        }
        val panel = sourceFile("LlmConsentDialog.kt")
        assertTrue(panel.contains("mutableStateOf<ImportExampleFormat?>(null)"))
        assertTrue(panel.contains("format?.let(::syntheticImportExample)"))
        val preview = panel.substringAfter("if (preview != null) {", "")
        val rendered = preview.indexOf("Text(preview")
        assertTrue(rendered in 0 until preview.indexOf("ClipData.newPlainText(title, preview)"))
        assertTrue(rendered in 0 until preview.indexOf("putExtra(Intent.EXTRA_TEXT, preview)"))
        assertTrue(preview.contains("R.string.import_support_example_copy"))
        assertTrue(preview.contains("R.string.import_support_example_share"))
        assertFalse(panel.contains("evaluateWebViewScript"))
        assertFalse(panel.contains("ImportUiState"))
    }

    @Test
    fun browserFeedbackDisplaysHelpAndRetriesOnlyInTheCurrentDocument() {
        val source = sourceFile("ImportScreen.kt")
        val gate = source.substringAfter("fun canUseDiagnostic(").substringBefore("val qiangZhiBaseUrl")
        val sheet = source.substringAfter("diagnosticDocument?.takeIf").substringBefore("val pagePalette")
        assertTrue(gate.contains("diagnosticDocument === document && currentDiagnostic(document)"))
        assertTrue(gate.contains("!viewModel.uiState.value.isLoading"))
        assertTrue(sheet.contains("DawnErrorDetailSheet("))
        assertTrue(sheet.contains("val details = stringResource(R.string.import_browser_help_steps)"))
        assertTrue(sheet.contains("summary = listOfNotNull(summary, diagnosticMessage, details)"))
        val retry = sheet.substringAfter("onRetry =").substringBefore("extraActions =")
        val recheck = retry.indexOf("requestedExtraction == null && retryAction() == retry")
        assertTrue(recheck in 0 until retry.indexOf("requestExtraction(document, fromDiagnosticRetry = true)"))
        assertTrue(recheck in 0 until retry.indexOf("reloadOrStop()"))
        val support = sheet.substringAfter("extraActions =")
        assertTrue(support.indexOf("requestedExtraction == null && canUseDiagnostic(document)") in
            0 until support.indexOf("showImportSupport = true"))
        assertTrue(support.contains("ImportSupportDialog(qqGroup"))
    }

    @Test
    fun failedOrStoppedBrowserAllowsOnlyTheValidReload() {
        assertEquals(ImportDiagnosticRetry.Reload, importDiagnosticRetry(true, true, true, false))
        assertNull(importDiagnosticRetry(true, true, false, true))
        assertNull(importDiagnosticRetry(false, true, true, false))
        assertEquals(ImportDiagnosticRetry.Extract, importDiagnosticRetry(true, false, true, true))
    }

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
    fun newNavigationCancelsTheExactDesktopProbeAndClosesHelp() {
        val source = sourceFile("ImportScreen.kt")
        val invalidation = source.substringAfter("fun invalidatePage()").substringBefore("fun launchBrowserCapture")
        val desktop = source.substringAfter("LaunchedEffect(requestedMode, pageBusy").substringBefore("fun loadUrlIfValid")
        assertTrue(invalidation.contains("clearModeRequest()"))
        assertTrue(invalidation.contains("showImportSupport = false"))
        assertTrue(invalidation.contains("diagnosticDocument = null"))
        assertTrue(source.contains("modeProbeJob?.cancel()"))
        assertTrue(desktop.contains("requestedMode === request && currentDocument(document)"))
        val probeAwait = desktop.indexOf("probe.await()")
        val finalGuard = desktop.lastIndexOf("if (!current() || pageBusy || browser.progress != 100) return@LaunchedEffect")
        val navigation = desktop.indexOf("browser.loadUrl(targetEntry)")
        assertTrue(probeAwait >= 0 && finalGuard in (probeAwait + 1) until navigation)
        assertTrue(source.contains("visible = !dockHidden") && source.contains("ImportBrowserDock("))
    }

    @Test
    fun leavingBrowserCancelsOnlyItsReadAndDoesNotReleaseAnotherOperation() {
        val viewModel = sourceFile("ImportViewModel.kt")
        val screen = sourceFile("ImportScreen.kt")
        val cancelling = viewModel.substringAfter("fun cancelBrowserImportRead(").substringBefore("private fun launchImportRead(")
        assertTrue(cancelling.contains("it.origin.session === session"))
        assertTrue(cancelling.indexOf("browserImportRead = null") in 0 until cancelling.indexOf("read.job?.cancel()"))
        assertTrue(cancelling.contains("if (read.busy && _uiState.value.step == ImportStep.WebView)"))
        assertTrue(screen.contains("viewModel.isBrowserImportReading(browserSession)"))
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
    fun importSurfacesHaveNoDiagnosticUploadOrScriptTelemetry() {
        val sources = listOf("ImportViewModel.kt", "ImportScreen.kt", "QidiAutoSyncScreen.kt", "catalog/SchoolCatalogParser.kt")
        val blocked = listOf(
            "submitLlmParseTask", "reportParseResult", "reportScriptParseFeedback", "reportScriptExecution",
            "prepareSchoolRepairCandidate", "prepareCatalogScriptCandidate", "saveSanitized(", "saveRaw(",
        )
        for (source in sources) {
            val code = sourceFile(source)
            for (entry in blocked) assertFalse("$source 引用了 $entry", code.contains(entry))
        }
    }

    /** 多解析器尝试必须累计隔离运行时返回的固定诊断短码，不能依赖共享可变状态。 */
    @Test
    fun viewModel_accumulatesDiagnosticsFromEveryIsolatedExecution() {
        val source = sourceFile("ImportViewModel.kt")

        assertTrue(source.contains("var droppedCount = 0"))
        assertTrue(source.contains("droppedCount += execution.diagnostics.size"))
        assertFalse(source.contains("lastRunDiagnostics"))
    }

    /** 读取当前模块源码；兼容从仓库根或模块目录启动测试。 */
    private fun sourceFile(name: String): String {
        val candidates = listOf(
            File("src/main/java/com/dawncourse/feature/import_module/$name"),
            File("feature/import/src/main/java/com/dawncourse/feature/import_module/$name")
        )
        return candidates.firstOrNull(File::isFile)?.readText()
            ?: error("找不到源码：$name")
    }
}
