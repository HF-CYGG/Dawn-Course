package com.dawncourse.feature.import_module

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 导入 UI/ViewModel 不得绕过共享脱敏与显式原文授权边界。 */
class ImportDiagnosticPrivacyContractTest {
    /** 独立智能按钮连接实际捕获及候选路径，学校卡仍先进入签名适配器分支。 */
    @Test
    fun smartOptionReachesScopedCandidatePipelineFromGenericWebView() {
        val screen = sourceFile("ImportScreen.kt")
        val dialog = sourceFile("SchoolDirectoryDialog.kt")
        val viewModel = sourceFile("ImportViewModel.kt")
        val capture = screen.substringAfter("fun extractTimetable(document: ImportBrowserDocument)")
            .substringBefore("val extractionDocument =")
        val parser = viewModel.substringAfter("private suspend fun trySmartParsers(")
            .substringBefore("internal fun invalidateSmartTimetableConsent")
        assertTrue(dialog.contains("R.string.directory_smart"))
        assertTrue(screen.contains("onSmart = viewModel::openSmartTimetable"))
        val eligibility = screen.substringAfter("fun requestExtraction(").substringBefore("fun acceptExtraction(")
        assertTrue(eligibility.contains("SchoolCapturePolicy.canCapture(schoolAdapter, document.url)"))
        assertFalse(eligibility.contains("evaluateWebViewScript"))
        assertTrue(capture.contains("viewModel.parseSmartTimetable(captured, startUrl, sameNavigation, check)"))
        assertTrue(capture.contains("viewModel.parseGenericTimetable(html, genericProvider, isCurrent = sameNavigation)"))
        assertTrue(parser.contains("scriptSyncRepository.listParserCandidates(system.name)"))
        assertTrue(parser.contains("scriptSyncRepository.prepareScriptCandidate(candidate)"))
        assertTrue(parser.contains("it.scopeKind == \"system\" && it.scopeId == system.name"))
        assertTrue(parser.contains("smartFallbackProviders(ranked)"))
        assertFalse(parser.contains("getScriptWithInfo"))
    }

    @Test
    fun smartAuthorizationAndReportUseOnlyTheVisibleCaptureFromTheActivePage() {
        val screen = sourceFile("ImportScreen.kt")
        val viewModel = sourceFile("ImportViewModel.kt")
        val smart = viewModel.substringAfter("internal suspend fun parseSmartTimetable(")
            .substringBefore("private suspend fun trySmartParsers(")
        assertTrue(screen.contains("document.view === webView && document.epoch == pageEpoch"))
        assertTrue(screen.contains("WebViewEduFingerprintProbe.withTimetableCapture(script)"))
        assertTrue(screen.contains(") == captured && sameNavigation()"))
        assertTrue(smart.contains("val visibleHtml = capture.cloudPreview.html"))
        assertTrue(smart.contains("trySmartParsers(capture.localHtml"))
        assertTrue(smart.contains("requestLlmConsent(") && smart.substringAfter("requestLlmConsent(").trimStart().startsWith("visibleHtml,"))
        assertTrue(Regex("raw = visibleHtml,").findAll(smart).count() == 2)
        assertFalse(smart.contains("raw = capture.localHtml"))
    }

    @Test
    fun manualAndSmartShareTheScopedQiangZhiBundledFallback() {
        val viewModel = sourceFile("ImportViewModel.kt")
        assertTrue(viewModel.contains("readGenericQiangZhiWebTimetable(html, qiangZhiApiEngine)"))
        assertTrue(viewModel.substringAfter("fun parseGenericTimetable(").substringBefore("private data class SmartParsedTimetable")
            .contains("readGenericBuiltIn(html, provider)"))
        assertTrue(viewModel.substringAfter("private suspend fun trySmartParsers(").substringBefore("internal fun invalidateSmartTimetableConsent")
            .contains("readGenericBuiltIn(html, provider)"))
    }

    /** 手动诊断导出必须先调用共享脱敏器，不能把 WebView 原文直接交给 SAF。 */
    @Test
    fun manualExport_usesSanitizedCopy() {
        val source = sourceFile("ImportScreen.kt")

        assertTrue(source.contains("buildSanitizedDiagnosticExport(html)"))
        assertTrue(source.contains("pendingHtmlForExport = sanitized"))
        assertFalse(source.contains("pendingHtmlForExport = html"))
    }

    /** 默认诊断落盘与 LLM 上传只接受 typed 脱敏样本。 */
    @Test
    fun viewModel_usesTypedSanitizedSampleAndHasNoRawSaveCaller() {
        val source = sourceFile("ImportViewModel.kt")

        assertTrue(source.contains("DiagnosticHtmlSanitizer.sanitizeTimetable(visibleHtml)"))
        assertTrue(source.contains("diagnosticSampleRepository.saveSanitized(localDiagnosticSample)"))
        assertTrue(source.contains("sample = SanitizedDiagnosticSample("))
        assertFalse(source.contains("diagnosticSampleRepository.saveRaw("))
        val automatic = source.substringAfter("private fun reportParseSessionFeedback(")
            .substringBefore("private suspend fun reportSanitizedParseSample(")
        assertTrue(automatic.contains("sanitizedSample = null"))
        val confirmation = source.substringAfter("fun confirmLlmConsent()")
        val consentCheck = confirmation.indexOf("if (!_uiState.value.llmConsentChecked)")
        assertTrue(consentCheck >= 0 && confirmation.indexOf("reportSanitizedParseSample(") > consentCheck)
    }

    /** 多解析器尝试必须累计隔离运行时返回的固定诊断短码，不能依赖共享可变状态。 */
    @Test
    fun viewModel_accumulatesDiagnosticsFromEveryIsolatedExecution() {
        val source = sourceFile("ImportViewModel.kt")

        assertTrue(source.contains("val allDiagnostics = mutableListOf<String>()"))
        assertTrue(source.contains("allDiagnostics.addAll(execution.diagnostics)"))
        assertTrue(source.contains("val droppedCount = allDiagnostics.size"))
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
