@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    kotlinx.coroutines.ExperimentalCoroutinesApi::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class
)
package com.dawncourse.feature.import_module

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipDescription
import android.content.res.Resources
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.URLUtil
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ReceiptLong
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.dawncourse.core.domain.model.Course
import com.dawncourse.core.domain.model.ImportApplyMode
import com.dawncourse.core.domain.model.ImportChangePreview
import com.dawncourse.core.domain.model.ImportChangeResult
import com.dawncourse.core.domain.model.ImportCommitRequest
import com.dawncourse.core.domain.model.ImportDestination
import com.dawncourse.core.domain.model.NewSemesterSpec
import com.dawncourse.core.domain.model.SyncCredentialType
import com.dawncourse.core.domain.model.SyncProviderType
import com.dawncourse.core.domain.repository.CourseRepository
import com.dawncourse.core.domain.repository.CredentialsRepository
import com.dawncourse.core.domain.repository.ImportCommitRepository
import com.dawncourse.core.domain.repository.ScriptSyncRepository
import com.dawncourse.core.domain.repository.SemesterRepository
import com.dawncourse.core.domain.repository.TimetableProfileRepository
import com.dawncourse.core.domain.util.runSuspendCatching
import com.dawncourse.core.ui.components.AnimatedDropdownMenu
import com.dawncourse.core.ui.components.DawnActionDialog
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.DawnStatusPill
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.dawnCardBorder
import com.dawncourse.core.ui.theme.pressScale
import com.dawncourse.core.ui.theme.rememberDawnSurfacePalette
import com.dawncourse.core.ui.theme.tabularNumbers
import com.dawncourse.feature.import_module.model.ParsedCourse
import com.dawncourse.feature.import_module.model.toDomainCourse
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** 外部脚本/仓库操作统一保证失败后释放 busy；取消和 Error 绝不能被吞掉。 */
internal suspend fun <T> runQidiUiAction(
    setBusy: (Boolean) -> Unit,
    block: suspend () -> T,
): Result<T> {
    setBusy(true)
    return try {
        Result.success(block())
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (failure: Exception) {
        Result.failure(failure)
    } finally {
        setBusy(false)
    }
}

/**
 * 正方教务“自动更新（实验）”页面
 *
 * 设计目标：
 * - 自动使用已绑定的“入口地址 + 用户名 + 密码”进行登录
 * - 注入现有适配脚本 (qidi_provider.js) 提取课程
 * - 直接覆盖当前学期的课程数据
 *
 * 安全原则：
 * - 不打印用户名/密码/页面敏感内容
 * - 仅在用户主动点击时进行登录与提取
 */

/**
 * 同步日志类型
 */
private enum class SyncLogType(val labelRes: Int) {
    INFO(R.string.qidi_log_info),
    SUCCESS(R.string.qidi_log_success),
    WARNING(R.string.qidi_log_warning),
    ERROR(R.string.qidi_log_error),
    ACTION(R.string.qidi_log_action),
}

/** 日志在显示和复制时共用格式。liveOnly 保留外部诊断原有的可见性。 */
private data class SyncLog(
    val id: Int,
    val time: String,
    private val message: (Resources) -> String,
    val type: SyncLogType,
    val liveOnly: Boolean,
) {
    fun displayText(resources: Resources) = "[$time] ${message(resources)}"
}

private enum class SyncStep {
    Login,
    SelectTerm,
    Compare,
    Done
}

private enum class StepState {
    IDLE,
    ACTIVE,
    COMPLETED
}

/** 同步提示保留诊断原文的显示边界，重试提示只使用应用资源。 */
private enum class QidiNoticeKind { ERROR, CLOUD_DIAGNOSTIC, CLOUD_RETRY }

/** 重试回到产生失败的入口及其原步骤。 */
private enum class QidiRetryEntry(val step: SyncStep) {
    /** 学期已应用时手动提取。 */
    ManualExtraction(SyncStep.Compare),

    /** 学期选项耗尽时尝试在本机解析当前页面。 */
    TermOptionsFallback(SyncStep.SelectTerm),
}

private data class QidiSyncNotice(
    val step: String,
    val kind: QidiNoticeKind,
    val reason: String = "",
    val document: QidiRetryDocument? = null,
    val retryEntry: QidiRetryEntry? = null,
)

/** 仅当前文档仍对应原学年学期时，才可重试。 */
private data class QidiRetryDocument(
    val browser: WebView,
    val epoch: Int,
    val url: String,
    val year: String,
    val term: String,
)

private class QidiExtraction(val document: QidiRetryDocument, val retryEntry: QidiRetryEntry) {
    val owner = QidiExtractionOwner()
    var job: kotlinx.coroutines.Job? = null
    var ownsProgress = false
}

private data class QidiScopedPreview(val extraction: QidiExtraction, val preview: ImportChangePreview)

/** 启迪优先读取云端终态的机器码，兼容其他失败沿用的旧文案。 */
internal fun ImportUiState.qidiCloudFailurePresentation(): CloudParseFailurePresentation? {
    if (parsePipelineStage != ParsePipelineStage.CLOUD_FAILED) return null
    val reason = if (parseFailureType == CLOUD_EMPTY_RESULT) CLOUD_EMPTY_RESULT else resultText.ifBlank { "云端解析失败" }
    return buildCloudParseFailurePresentation(reason)
}

@Composable
fun QidiAutoSyncScreen(
    onBackClick: () -> Unit,
    onFinish: () -> Unit,
    provider: SyncProviderType = SyncProviderType.ZF,
    viewModel: QidiSyncViewModel = hiltViewModel(),
    importViewModel: ImportViewModel = hiltViewModel()
){
    // WebView 的加载回调在后台仍用这份状态判断云端解析是否进行中。
    val importUiState by importViewModel.uiState.collectAsState()
    val surfaces = rememberDawnSurfacePalette()
    val reducedMotion = LocalReducedMotion.current
    val providerName = when (provider) {
        SyncProviderType.ZF -> "正方"
        else -> "教务"
    }
    val providerLabelRes = if (provider == SyncProviderType.ZF) R.string.qidi_provider_zf else R.string.qidi_provider_generic
    val providerLabel = stringResource(providerLabelRes)
    var pageTitle by remember { mutableStateOf("") }
    var subTitle by remember { mutableStateOf("仅支持新正方系统，功能为实验性质，有待进一步测试") }
    var loading by remember { mutableStateOf(false) }
    var webView: WebView? by remember { mutableStateOf(null) }
    var pageEpoch by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    fun ownsDocument(view: WebView, epoch: Int, url: String?): Boolean =
        url != null && webView === view && pageEpoch == epoch && view.tag != null && view.url == url

    /** 每次求值绑定当前主文档；调用方可继续限制多步提取所属的原文档。 */
    suspend fun suspendEvaluateJs(view: WebView, script: String, belongsToRequest: () -> Boolean = { true }): String {
        if (webView !== view || view.tag == null) throw CancellationException("网页文档已失效")
        val epoch = pageEpoch
        val url = view.url
        fun current() = ownsDocument(view, epoch, url) && belongsToRequest()
        if (!current()) throw CancellationException("网页文档已失效")
        val result = evaluateWebViewScript(view, script, isCurrent = ::current)
        // 失效回执直接结束旧流程，避免其空结果进入新页面的提取失败分支。
        if (!current()) throw CancellationException("网页文档已失效")
        return result
    }
    var credsForAutoFill by remember { mutableStateOf<com.dawncourse.core.domain.model.SyncCredentials?>(null) }
    var needManualLogin by remember { mutableStateOf(false) }
    var addressBar by remember { mutableStateOf("") }
    // 同步目标学年（用于正方查询参数）
    var targetYear by remember { mutableStateOf(LocalDate.now().year.toString()) }
    // 同步目标学期（用于正方查询参数）
    var targetTerm by remember { mutableStateOf("1") }
    // 已应用学年文本（用于完成态摘要展示）
    var appliedYearLabel by remember { mutableStateOf("") }
    // 已应用学期文本（用于完成态摘要展示）
    var appliedTermLabel by remember { mutableStateOf("") }
    var pendingLoadUrl by remember { mutableStateOf<String?>(null) }
    var showProgressDialog by remember { mutableStateOf(false) }
    var currentStep by remember { mutableStateOf("等待开始") }
    val logItems = remember { mutableStateListOf<SyncLog>() }
    // 回看独立于同步面板，复用页面内的日志列表。
    var showLogHistory by remember { mutableStateOf(false) }
    val timeFormatter = remember { DateTimeFormatter.ofPattern("HH:mm:ss") }
    var captchaUrl by remember { mutableStateOf("") }
    var captchaCode by remember { mutableStateOf("") }
    var webUserAgent by remember { mutableStateOf<String?>(null) }
    val sheetScrollState = rememberScrollState()
    val captchaBringRequester = remember { BringIntoViewRequester() }
    var lastAutoFillUrl by remember { mutableStateOf("") }
    var lastZfMenuJumpUrl by remember { mutableStateOf("") }
    var triedJwglxtFallback by remember { mutableStateOf(false) }
    var endpointCheckFailed by remember { mutableStateOf(false) }
    var termReadFallbackTriggered by remember { mutableStateOf(false) }
    val mainScrollState = rememberScrollState()
    var yearMenuExpanded by remember { mutableStateOf(false) }
    var termMenuExpanded by remember { mutableStateOf(false) }
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { value ->
            if (value == SheetValue.Hidden) {
                if (loading || needManualLogin) {
                    false
                } else {
                    showProgressDialog = false
                    true
                }
            } else {
                true
            }
        }
    )
    var syncStep by remember { mutableStateOf(SyncStep.Login) }
    // 入口地址编辑弹窗开关
    var showEndpointDialog by remember { mutableStateOf(false) }
    // 入口地址编辑文本
    var endpointInput by remember { mutableStateOf("") }
    var availableYears by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var availableTerms by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var selectedYear by remember { mutableStateOf("") }
    var selectedTerm by remember { mutableStateOf("") }
    var showNoDiffDialog by remember { mutableStateOf(false) }
    // 未设置当前学期提示弹窗开关
    var showNoSemesterDialog by remember { mutableStateOf(false) }
    var showNeedInitialImportDialog by remember { mutableStateOf(false) }
    var activeExtraction by remember(viewModel, provider) { mutableStateOf<QidiExtraction?>(null) }
    var syncPreview by remember { mutableStateOf<QidiScopedPreview?>(null) }
    var termApplication by remember { mutableStateOf<Any?>(null) }
    var appliedSync by remember { mutableStateOf<ImportChangeResult.Committed?>(null) }
    var pendingParsedCourses by remember { mutableStateOf<List<ParsedCourse>>(emptyList()) }
    var syncNotice by remember { mutableStateOf<QidiSyncNotice?>(null) }
    var undoFeedbackRes by remember { mutableStateOf<Int?>(null) }
    val clipboard = LocalClipboard.current
    val autoUpdateSupported = provider == SyncProviderType.ZF
    var pageStatePollingJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var selectableOptionsFetchJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    lateinit var triggerParseFailureFlow: () -> Unit

    var loginErrorMessage by remember { mutableStateOf<String?>(null) }

    fun captureExtractionDocument(): QidiRetryDocument? {
        val view = webView ?: return null
        val url = view.url ?: return null
        return QidiRetryDocument(view, pageEpoch, url, targetYear, targetTerm)
            .takeIf { ownsDocument(view, it.epoch, url) }
    }

    fun ownsExtractionDocument(document: QidiRetryDocument) =
        ownsDocument(document.browser, document.epoch, document.url) &&
            document.year == targetYear && document.term == targetTerm

    fun ownsExtraction(extraction: QidiExtraction) =
        activeExtraction === extraction && extraction.owner.isActive && ownsExtractionDocument(extraction.document)

    fun setExtractionProgress(extraction: QidiExtraction, busy: Boolean) {
        if (activeExtraction !== extraction) return
        extraction.ownsProgress = busy
        loading = busy
        showProgressDialog = busy
    }

    fun finishExtraction(extraction: QidiExtraction, cancelJob: Boolean = true) {
        if (activeExtraction !== extraction) return
        if (extraction.ownsProgress) setExtractionProgress(extraction, false)

        activeExtraction = null
        if (syncPreview?.extraction === extraction) syncPreview = null
        importViewModel.cancelQidiParse(extraction.owner)
        if (cancelJob) extraction.job?.cancel()
    }

    fun invalidateDocument() {
        activeExtraction?.let { finishExtraction(it) }
        termApplication = null
        showNoSemesterDialog = false
        showNeedInitialImportDialog = false
        pageEpoch++
    }

    fun loadSyncPage(view: WebView, url: String) {
        if (webView !== view || view.tag == null) return
        invalidateDocument()
        view.loadUrl(url)
    }

    DisposableEffect(viewModel, importViewModel, provider) {
        onDispose { activeExtraction?.let { finishExtraction(it) } }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        invalidateDocument()
    }
    fun appendLog(type: SyncLogType, liveOnly: Boolean = false, message: (Resources) -> String) {
        logItems.add(SyncLog(logItems.size, LocalTime.now().format(timeFormatter), message, type, liveOnly))
    }

    // 记录资源和参数，等到界面显示或复制时再按当前语言格式化。
    fun addLog(
        @StringRes messageRes: Int,
        type: SyncLogType = SyncLogType.INFO,
        vararg formatArgs: Any,
        liveOnly: Boolean = false,
    ) {
        appendLog(type, liveOnly) { resources -> resources.getString(messageRes, *formatArgs) }
    }

    fun presentCloudFailure(failure: CloudParseFailurePresentation) {
        subTitle = failure.userMessage
        loading = false
        currentStep = failure.currentStep
        val type = if (failure.shouldReportError) SyncLogType.ERROR else SyncLogType.WARNING
        // 可重试分支使用固定提示，其余分支可能透传云端诊断。
        if (failure.isRetryable) {
            addLog(R.string.qidi_log_cloud_retry, type)
            syncNotice = QidiSyncNotice(currentStep, QidiNoticeKind.CLOUD_RETRY)
        } else {
            appendLog(type, liveOnly = true) { failure.userMessage }
            if (failure.shouldReportError) {
                syncNotice = QidiSyncNotice(currentStep, QidiNoticeKind.CLOUD_DIAGNOSTIC, failure.userMessage)
            }
        }
    }

    fun reportError(
        reason: String,
        retryDocument: QidiRetryDocument? = null,
        retryEntry: QidiRetryEntry = QidiRetryEntry.ManualExtraction,
    ) {
        syncNotice = QidiSyncNotice(
            currentStep, QidiNoticeKind.ERROR, reason, retryDocument,
            retryEntry = retryEntry.takeIf { retryDocument != null },
        )
    }

    fun applyOptionSnapshot(raw: String) {
        val root = JSONObject(raw)
        val yearArray = root.optJSONArray("years") ?: JSONArray()
        val termArray = root.optJSONArray("terms") ?: JSONArray()
        val years = mutableListOf<Pair<String, String>>()
        val terms = mutableListOf<Pair<String, String>>()
        for (i in 0 until yearArray.length()) {
            val item = yearArray.optJSONObject(i) ?: continue
            val value = item.optString("value")
            val text = item.optString("text")
            if (value.isNotBlank()) {
                years.add(value to if (text.isNotBlank()) text else value)
            }
        }
        for (i in 0 until termArray.length()) {
            val item = termArray.optJSONObject(i) ?: continue
            val value = item.optString("value")
            val text = item.optString("text")
            if (value.isNotBlank()) {
                terms.add(value to if (text.isNotBlank()) text else value)
            }
        }
        availableYears = years
        availableTerms = terms
        val yearValue = root.optString("yearValue")
        val termValue = root.optString("termValue")
        if (years.isNotEmpty()) {
            selectedYear = years.firstOrNull { it.first == yearValue }?.first ?: years.first().first
        }
        if (terms.isNotEmpty()) {
            selectedTerm = terms.firstOrNull { it.first == termValue }?.first ?: terms.first().first
        }
    }

    fun applySelectedTermToPage(onApplied: () -> Unit = {}) {
        val document = captureExtractionDocument()
        if (document == null) {
            addLog(R.string.qidi_log_webview_not_ready, SyncLogType.WARNING)
            return
        }
        val year = selectedYear
        val term = selectedTerm
        if (year.isBlank() || term.isBlank()) {
            addLog(R.string.qidi_log_select_term_first, SyncLogType.WARNING)
            return
        }
        activeExtraction?.let { finishExtraction(it) }
        val request = Any()
        termApplication = request
        fun current() = termApplication === request &&
            ownsDocument(document.browser, document.epoch, document.url)
        // 学期显示值映射：修复部分教务系统学期值为 3/12 的显示问题
        fun mapTermDisplay(value: String, label: String): String {
            if (label.isNotBlank() && label != value) return label
            return when (value) {
                "3" -> "1"
                "12" -> "2"
                else -> label.ifBlank { value }
            }
        }
        scope.launch {
            try {
                if (!current()) return@launch
                val js = """
                (function(){
                  try{
                    // 修复：同时兼容 id 与 name 的学年学期下拉框
                    var y=document.querySelector('#xnm') || document.querySelector('select[name="xnm"]');
                    var t=document.querySelector('#xqm') || document.querySelector('select[name="xqm"]');
                    if(y){ y.value='${escapeJs(year)}'; }
                    if(t){ t.value='${escapeJs(term)}'; }
                    if(y){
                      var e=document.createEvent('HTMLEvents');
                      e.initEvent('change', true, false);
                      y.dispatchEvent(e);
                    }
                    if(t){
                      var e2=document.createEvent('HTMLEvents');
                      e2.initEvent('change', true, false);
                      t.dispatchEvent(e2);
                    }
                    return 'ok';
                  }catch(e){ return 'fail'; }
                })();
            """.trimIndent()
                val res = suspendEvaluateJs(document.browser, js, ::current)
                if (!current()) return@launch
                val txt = parseJsReturn(res)
                if (txt == "ok") {
                    targetYear = year
                    targetTerm = term
                    val yearLabel = availableYears.firstOrNull { it.first == year }?.second ?: year
                    val termLabel = availableTerms.firstOrNull { it.first == term }?.second ?: term
                    appliedYearLabel = yearLabel
                    appliedTermLabel = mapTermDisplay(term, termLabel)
                    addLog(R.string.qidi_log_term_applied, SyncLogType.SUCCESS)
                    onApplied()
                } else {
                    addLog(R.string.qidi_log_term_apply_failed, SyncLogType.WARNING)
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                if (current()) addLog(R.string.qidi_log_term_apply_failed, SyncLogType.WARNING)
            } finally {
                if (termApplication === request) termApplication = null
            }
        }
    }

    fun startSyncFlow() {
        if (loading) return
        activeExtraction?.let { finishExtraction(it) }
        scope.launch {
            try {
            viewModel.resetSyncTarget()
            showProgressDialog = true
            currentStep = "读取绑定凭据"
            addLog(R.string.qidi_log_credentials_start, SyncLogType.INFO)
            val creds = runQidiUiAction(
                setBusy = { busy -> loading = busy; if (!busy) showProgressDialog = false },
            ) { viewModel.loadQidiCredentials() }.getOrElse {
                currentStep = "自动更新未完成"
                subTitle = "自动更新未完成，请稍后重试"
                addLog(R.string.qidi_log_credentials_failed, SyncLogType.ERROR)
                reportError("自动更新未完成")
                return@launch
            }
            // 凭据读取完成后，后续 WebView 生命周期自行维持加载态。
            showProgressDialog = true
            val needProvider = provider
            if (creds == null || creds.provider != needProvider || creds.type != SyncCredentialType.PASSWORD) {
                loading = false
                showProgressDialog = false
                subTitle = "未绑定${providerName}凭据，请在设置中绑定"
                currentStep = "未绑定账号"
                appendLog(SyncLogType.WARNING) { resources ->
                    resources.getString(R.string.qidi_log_unlinked_provider, resources.getString(providerLabelRes))
                }
                reportError("未绑定${providerName}凭据")
                return@launch
            }
            val endpoint = creds.endpointUrl
            credsForAutoFill = creds
            addLog(R.string.qidi_log_credentials_loaded, SyncLogType.INFO)
            val wv = webView ?: run {
                loading = false
                showProgressDialog = false
                reportError("WebView 未初始化")
                return@launch
            }
            if (endpoint.isNullOrBlank()) {
                loading = false
                showProgressDialog = false
                currentStep = "等待输入入口"
                subTitle = "请设置${providerName}教务入口地址"
                showEndpointDialog = true
                addLog(R.string.qidi_log_endpoint_waiting_input, SyncLogType.WARNING)
                reportError("入口地址为空，无法自动更新")
                return@launch
            }
            loading = true
            subTitle = "正在打开${providerName}教务系统..."
            currentStep = "打开教务系统"
            addLog(R.string.qidi_log_endpoint_preparing, SyncLogType.INFO)
            val normalized = normalizeEndpointForLoad(endpoint)
            if (normalized.isNullOrBlank()) {
                loading = false
                showProgressDialog = false
                subTitle = "入口地址无效，请在设置中重新绑定"
                currentStep = "入口地址无效"
                addLog(R.string.qidi_progress_invalid_endpoint, SyncLogType.WARNING)
                reportError("入口地址无效")
                return@launch
            }
            triedJwglxtFallback = false
            endpointCheckFailed = false
            termReadFallbackTriggered = false
            selectableOptionsFetchJob?.cancel()
            pageStatePollingJob?.cancel()
            addressBar = normalized
            loadSyncPage(wv, normalized)
            addLog(R.string.qidi_log_endpoint_loading, SyncLogType.INFO)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                loading = false
                showProgressDialog = false
                currentStep = "自动更新未完成"
                subTitle = "自动更新未完成，请稍后重试"
                addLog(R.string.qidi_progress_not_finished, SyncLogType.ERROR)
                reportError("自动更新未完成")
            }
        }
    }

    fun fetchSelectableOptions() {
        val wv = webView
        if (wv == null) {
            addLog(R.string.qidi_log_webview_not_ready, SyncLogType.WARNING)
            return
        }
        val epoch = pageEpoch
        val url = wv.url
        fun current() = ownsDocument(wv, epoch, url)
        selectableOptionsFetchJob?.cancel()
        selectableOptionsFetchJob = scope.launch {
            try {
                val maxAttempts = 8
                repeat(maxAttempts) { attempt ->
                    val res = suspendEvaluateJs(
                    wv,
                    """
                    (function(){
                      try{
                        // 修复：同时兼容 id 与 name 的学年学期下拉框
                        var y=document.querySelector('#xnm') || document.querySelector('select[name="xnm"]');
                        var t=document.querySelector('#xqm') || document.querySelector('select[name="xqm"]');
                        var years=[];
                        var terms=[];
                        if(y && y.options){
                          for(var i=0;i<y.options.length;i++){
                            var o=y.options[i];
                            if(o && o.value){ years.push({value:o.value,text:o.text}); }
                          }
                        }
                        if(t && t.options){
                          for(var j=0;j<t.options.length;j++){
                            var o2=t.options[j];
                            if(o2 && o2.value){ terms.push({value:o2.value,text:o2.text}); }
                          }
                        }
                        var yv = y ? y.value : '';
                        var tv = t ? t.value : '';
                        return JSON.stringify({years:years,terms:terms,yearValue:yv,termValue:tv,url:location.href});
                      }catch(e){ return JSON.stringify({years:[],terms:[],yearValue:'',termValue:'',url:location.href||''}); }
                    })();
                    """.trimIndent(),
                    ::current,
                )
                    val txt = parseJsReturn(res)
                    if (txt.isNotBlank()) {
                        applyOptionSnapshot(txt)
                        if (availableYears.isNotEmpty() && availableTerms.isNotEmpty()) {
                            termReadFallbackTriggered = false
                            addLog(R.string.qidi_log_term_options_loaded, SyncLogType.SUCCESS)
                            if (showProgressDialog) {
                                runSuspendCatching { sheetState.hide() }
                                showProgressDialog = false
                            }
                            return@launch
                        }
                    }
                    if (attempt < maxAttempts - 1) {
                        currentStep = "等待学年学期加载"
                        subTitle = "系统选项仍在加载，正在重试..."
                        if (attempt == 0 || attempt == maxAttempts / 2) {
                            addLog(R.string.qidi_log_term_options_pending, SyncLogType.INFO)
                        }
                        kotlinx.coroutines.delay(600)
                    }
                }
                addLog(R.string.qidi_log_term_options_empty, SyncLogType.WARNING)
                triggerParseFailureFlow()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                currentStep = "读取学年学期失败"
                subTitle = "读取选项失败，请稍后重试"
                addLog(R.string.qidi_progress_options_failed, SyncLogType.ERROR)
            }
        }
    }

    fun pollPageStateIfNeeded() {
        if (syncStep != SyncStep.Login || needManualLogin || termReadFallbackTriggered) return
        val wv = webView ?: return
        val epoch = pageEpoch
        val url = wv.url
        fun current() = ownsDocument(wv, epoch, url)
        pageStatePollingJob?.cancel()
        pageStatePollingJob = scope.launch {
            try {
                repeat(30) {
                if (syncStep != SyncStep.Login || needManualLogin || termReadFallbackTriggered) return@launch
                val res = suspendEvaluateJs(
                    wv,
                    """
                    (function(){
                      try{
                        var y=document.querySelector('#xnm') || document.querySelector('select[name="xnm"]');
                        var t=document.querySelector('#xqm') || document.querySelector('select[name="xqm"]');
                        var hasSelect = !!(y || t);
                        var hasTable = !!document.querySelector('#ylkbTable')
                          || !!document.querySelector('#ajaxForm')
                          || !!document.querySelector('#kbtable')
                          || !!document.querySelector('#kblist')
                          || !!document.querySelector('#kblist_table')
                          || !!document.querySelector('#kbgrid_table_0');
                          
                        var tips=document.querySelector('#tips');
                        var tipTxt=tips? (tips.innerText||'') : '';
                        var hasWrong = tipTxt.indexOf('用户名或密码不正确')>=0 || tipTxt.indexOf('错误')>=0 || tipTxt.indexOf('不存在')>=0;
                        if(tips && tips.style.display !== 'none' && tipTxt.length > 0) {
                            hasWrong = true;
                        }
                        var bootbox = document.querySelector('.bootbox-body');
                        if(bootbox && bootbox.innerText.length > 0) {
                            hasWrong = true;
                            tipTxt = bootbox.innerText;
                        }
                        
                        var yzmDiv=document.querySelector('#yzmDiv');
                        var yzmVis=false;
                        if(yzmDiv){
                          var cs=getComputedStyle(yzmDiv);
                          yzmVis = !(cs.display==='none' || cs.visibility==='hidden');
                        }
                        var yzmInput = document.querySelector('#yzm') || document.querySelector('input[name="yzm"]') || document.querySelector('input[id*="yzm"]');
                        if(yzmInput){ 
                           var cs=getComputedStyle(yzmInput);
                           if(cs.display!=='none' && cs.visibility!=='hidden') yzmVis = true; 
                        }
                        var yzmImg = document.querySelector('#yzmPic') || document.querySelector('img[src*="yzm"]') || document.querySelector('img[src*="captcha"]') || document.querySelector('img[src*="validate"]');
                        var yzmSrc = '';
                        if(yzmImg && yzmVis){
                          var s = yzmImg.getAttribute('src') || '';
                          try{ yzmSrc = new URL(s, location.href).href; }catch(e){ yzmSrc = s; }
                        }
                        
                        var navLink = (function(){
                          try{
                            var r = document.evaluate('/html/body/div[3]/div/nav/ul/li[3]/ul/li[1]/a', document, null, XPathResult.FIRST_ORDERED_NODE_TYPE, null);
                            if(r && r.singleNodeValue){ return r.singleNodeValue; }
                          }catch(e){}
                          return document.querySelector('body > div:nth-of-type(3) > div > nav > ul > li:nth-child(3) > ul > li:nth-child(1) > a');
                        })();
                        var menuLink = Array.from(document.querySelectorAll('a')).find(a=>{
                          var href=(a.getAttribute('href')||'').toLowerCase();
                          var txt=(a.textContent||'').trim();
                          return href.indexOf('xskbcx')>=0 || href.indexOf('kbcx')>=0 || href.indexOf('grkb')>=0
                            || txt.indexOf('个人课表查询')>=0 || txt.indexOf('课表查询')>=0 || txt.indexOf('课表')>=0;
                        });
                        var hasMenu = !!(navLink || menuLink);

                        return JSON.stringify({
                            hasSelect:hasSelect, 
                            hasTable:hasTable,
                            wrong:hasWrong,
                            errorMsg:tipTxt,
                            yzm:yzmVis,
                            yzmSrc:yzmSrc,
                            hasMenu:hasMenu
                        });
                      }catch(e){ return JSON.stringify({hasSelect:false, hasTable:false, wrong:false, yzm:false, hasMenu:false}); }
                    })();
                    """.trimIndent(),
                    ::current,
                )
                val txt = parseJsReturn(res)
                val hasSelect = txt.contains("\"hasSelect\":true")
                val hasTable = txt.contains("\"hasTable\":true")
                val wrong = txt.contains("\"wrong\":true")
                val yzm = txt.contains("\"yzm\":true")
                val hasMenu = txt.contains("\"hasMenu\":true")
                
                if (wrong || yzm) {
                    needManualLogin = true
                    val yzmSrcMatch = Regex("\"yzmSrc\":\"(.*?)\"").find(txt)
                    val yzmSrc = yzmSrcMatch?.groups?.get(1)?.value?.replace("\\/", "/").orEmpty()
                    if (yzm && yzmSrc.isNotBlank()) {
                        captchaUrl = yzmSrc
                    }
                    val errorMsgMatch = Regex("\"errorMsg\":\"(.*?)\"").find(txt)
                    val errorMsg = errorMsgMatch?.groups?.get(1)?.value.orEmpty()
                    
                    subTitle = "登录异常，请手动处理${if(errorMsg.isNotBlank()) " ($errorMsg)" else ""}"
                    if (showProgressDialog) {
                        currentStep = "需要验证码或手动登录"
                        addLog(R.string.qidi_log_poll_sign_in_issue, SyncLogType.WARNING)
                    }
                    return@launch
                }

                if (hasSelect || hasTable) {
                    syncStep = SyncStep.SelectTerm
                    subTitle = "已进入课表页面，请选择学年与学期"
                    fetchSelectableOptions()
                    return@launch
                }
                
                if (hasMenu) {
                    val openMenuJs = viewModel.getScriptContent("zf_open_menu.js", "js")
                    suspendEvaluateJs(wv, openMenuJs, ::current)
                }

                    kotlinx.coroutines.delay(1000)
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                currentStep = "页面状态读取失败"
                subTitle = "页面状态读取失败，请稍后重试"
                addLog(R.string.qidi_progress_page_state_failed, SyncLogType.ERROR)
            }
        }
    }

    suspend fun captureCurrentPageHtml(): String {
        val wv = webView ?: return ""
        val result = suspendEvaluateJs(
            wv,
            """
            (function(){
              try{
                return document.documentElement ? document.documentElement.outerHTML : '';
              }catch(e){
                return '';
              }
            })();
            """.trimIndent()
        )
        return parseJsReturn(result)
    }

    suspend fun awaitParseResult(extraction: QidiExtraction): List<ParsedCourse> {
        currentStep = "本地解析中"
        val finished = withTimeoutOrNull(180_000) {
            importViewModel.uiState.first {
                !ownsExtraction(extraction) ||
                    importViewModel.qidiParseState(extraction.owner)?.isLoading == false
            }
        }
        if (!ownsExtraction(extraction)) return emptyList()
        if (finished != null && finished.parsedCourses.isNotEmpty()) return finished.parsedCourses
        loading = false
        currentStep = "解析失败"
        subTitle = if (finished == null) "本地解析超时，请重试" else "解析失败或未发现课程"
        addLog(R.string.qidi_error_parse_or_empty, SyncLogType.ERROR)
        reportError(subTitle, extraction.document, extraction.retryEntry)
        return emptyList()
    }

    suspend fun handleParsedCourses(extraction: QidiExtraction, parsed: List<ParsedCourse>) {
        if (!ownsExtraction(extraction)) return
        currentStep = "对比课表"
        addLog(R.string.qidi_log_parse_complete, SyncLogType.SUCCESS, parsed.size)
        addLog(R.string.qidi_log_compare_start, SyncLogType.INFO)
        pendingParsedCourses = parsed
        val semesterId = viewModel.getCurrentSemesterId()
        if (!ownsExtraction(extraction)) return
        if (semesterId == null) {
            loading = false
            currentStep = "操作中止：未设置本地学期"
            subTitle = "请先在设置中配置当前学期"
            addLog(R.string.qidi_log_missing_current_term, SyncLogType.ERROR)
            runSuspendCatching { sheetState.hide() }
            if (!ownsExtraction(extraction)) return
            setExtractionProgress(extraction, false)
            showNoSemesterDialog = true
            return
        }
        val currentSemesterId = semesterId
        val existing = viewModel.getCoursesBySemester(currentSemesterId)
        if (!ownsExtraction(extraction)) return
        if (existing.isEmpty()) {
            loading = false
            currentStep = "需要先导入课表"
            subTitle = "请先通过教务系统导入一次课表"
            addLog(R.string.qidi_log_initial_import_required, SyncLogType.WARNING)
            runSuspendCatching { sheetState.hide() }
            if (!ownsExtraction(extraction)) return
            setExtractionProgress(extraction, false)
            showNeedInitialImportDialog = true
            return
        }
        val preview = runSuspendCatching { viewModel.previewSyncChanges(parsed, provider) }.getOrElse {
            if (!ownsExtraction(extraction)) return
            loading = false
            currentStep = "同步未完成"
            subTitle = "无法准备同步差异，请检查课表后重试"
            addLog(R.string.qidi_log_preview_failed, SyncLogType.ERROR)
            runSuspendCatching { sheetState.hide() }
            return
        }
        if (!ownsExtraction(extraction)) return
        loading = false
        currentStep = if (preview.changes.isEmpty()) "课表无变动" else "等待确认同步"
        subTitle = currentStep
        runSuspendCatching { sheetState.hide() }
        if (!ownsExtraction(extraction)) return
        setExtractionProgress(extraction, false)
        syncStep = SyncStep.Done
        if (preview.changes.isEmpty()) showNoDiffDialog = true else syncPreview = QidiScopedPreview(extraction, preview)
    }

    fun canRetryExtraction(document: QidiRetryDocument, entry: QidiRetryEntry): Boolean {
        val live = importViewModel.uiState.value
        return ownsExtractionDocument(document) &&
            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
            autoUpdateSupported && syncStep == entry.step && !loading && !needManualLogin &&
            activeExtraction == null && termApplication == null && !live.isLoading
    }

    fun startExtractFlow(expected: QidiRetryDocument? = null) {
        val live = importViewModel.uiState.value
        if (loading || activeExtraction != null || termApplication != null || live.isLoading) return
        if (expected != null && !canRetryExtraction(expected, QidiRetryEntry.ManualExtraction)) return
        val document = expected ?: captureExtractionDocument()
        if (document == null) {
            reportError(if (webView == null) "WebView 未初始化" else "未提取到有效内容")
            return
        }
        val extraction = QidiExtraction(document, QidiRetryEntry.ManualExtraction)
        activeExtraction = extraction
        selectableOptionsFetchJob?.cancel()
        pageStatePollingJob?.cancel()
        syncNotice = null
        setExtractionProgress(extraction, true)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val wv = document.browser
            fun current() = ownsExtraction(extraction)
            try {
                if (!current()) return@launch
                currentStep = "注入脚本并提取课程"
                subTitle = "正在提取课程..."
                addLog(R.string.qidi_log_extract_start, SyncLogType.ACTION)
                val outputConsole = viewModel.getScriptContent("output_console.js", "js")
                val courseUtils = viewModel.getScriptContent("course_utils.js", "js")
                val qidiProvider = if (provider == SyncProviderType.QIDI) {
                    // 起迪：尝试使用 provider 脚本
                    runSuspendCatching {
                        viewModel.getScriptContent("qidi_provider.js", "js")
                    }.getOrNull()
                } else null
                addLog(R.string.qidi_log_parser_loaded, SyncLogType.INFO)
                val js = buildString {
                    append("(function(){try{\n")
                    append("window.__dawnResult=null;window.__dawnReady=false;\n")
                    append(outputConsole).append("\n;\n")
                    append(courseUtils).append("\n;\n")
                    if (qidiProvider != null) append(qidiProvider).append("\n;\n")
                    if (provider == SyncProviderType.ZF) {
                        val y = document.year.trim()
                        val q = document.term.trim()
                        val termCode = when (q) {
                            "1" -> "3"
                            "2" -> "12"
                            "3" -> "16"
                            "12", "16" -> q
                            else -> ""
                        }
                        val zfNavScript = viewModel.getScriptContent("zf_nav.js", "js")
                            .replace("{{YEAR}}", y)
                            .replace("{{TERM}}", termCode)
                        append(zfNavScript).append("\n;\n")
                    }
                    val autoSyncExtractor = viewModel.getScriptContent("auto_sync_extractor.js", "js")
                        .replace("{{IS_ZF}}", (provider == SyncProviderType.ZF).toString())
                    append(autoSyncExtractor)
                    append("\n}catch(e){window.__dawnResult=null;window.__dawnReady=true;}})();")
                }
                if (!current()) return@launch
                suspendEvaluateJs(wv, js, ::current)
                if (!current()) return@launch
                addLog(R.string.qidi_log_extract_script_started, SyncLogType.ACTION)
                var attempts = 0
                var raw = ""
                while (attempts < 40 && current()) {
                    val r = suspendEvaluateJs(wv, "window.__dawnReady?window.__dawnResult:null", ::current)
                    if (!current()) return@launch
                    val parsed = parseJsReturn(r)
                    if (parsed.isNotBlank()) {
                        raw = parsed
                        break
                    }
                    if (attempts % 10 == 0) {
                        addLog(R.string.qidi_log_page_data_wait, SyncLogType.INFO, attempts, 40)
                    }
                    attempts++
                    kotlinx.coroutines.delay(300)
                }
                if (!current()) return@launch
                if (raw.isBlank()) {
                    subTitle = "未能提取到有效内容，请确认已登录并处于课表页"
                    loading = false
                    currentStep = "未提取到有效内容"
                    addLog(R.string.qidi_progress_no_content, SyncLogType.ERROR)
                    reportError("未提取到有效内容", document)
                    return@launch
                }
                addLog(R.string.qidi_log_page_data_received, SyncLogType.SUCCESS)
                if (!importViewModel.parseResultFromWebView(
                        owner = extraction.owner,
                        sourceUrl = document.url,
                        raw = raw,
                    )
                ) return@launch
                addLog(R.string.qidi_log_parse_started, SyncLogType.INFO)
                val parsed = awaitParseResult(extraction)
                if (parsed.isNotEmpty() && current()) handleParsedCourses(extraction, parsed)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                if (!current()) return@launch
                subTitle = "提取失败：请重试或更换入口"
                currentStep = "提取失败"
                addLog(R.string.qidi_progress_extract_failed, SyncLogType.ERROR)
                reportError("提取失败", document)
            } finally {

                if (syncPreview?.extraction !== extraction) finishExtraction(extraction, cancelJob = false)
            }
        }
        extraction.job = job
        job.start()
    }

    fun startTermOptionsFallback(expected: QidiRetryDocument? = null) {
        val entry = QidiRetryEntry.TermOptionsFallback
        if (expected != null && !canRetryExtraction(expected, entry)) return
        val reason = "未能正确读取学年学期选项"
        val document = expected ?: captureExtractionDocument()
        if (document == null) {
            addLog(R.string.qidi_log_parse_recovery_webview_unavailable, SyncLogType.ERROR)
            reportError(reason)
        } else if ((expected == null && termReadFallbackTriggered) || activeExtraction != null || termApplication != null) {
            addLog(R.string.qidi_log_parse_recovery_running, SyncLogType.INFO)
        } else {
            termReadFallbackTriggered = true
            selectableOptionsFetchJob?.cancel()
            pageStatePollingJob?.cancel()
            val extraction = QidiExtraction(document, entry)
            activeExtraction = extraction
            setExtractionProgress(extraction, true)
            val job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    if (!ownsExtraction(extraction)) return@launch
                    currentStep = "采集页面内容"
                    subTitle = reason
                    addLog(R.string.qidi_log_parse_after_term_failure, SyncLogType.WARNING)
                    importViewModel.updateWebUrl(addressBar)
                    val rawHtml = captureCurrentPageHtml()
                    if (!ownsExtraction(extraction)) return@launch
                    if (rawHtml.isBlank()) {
                        loading = false
                        currentStep = "无法读取页面内容"
                        subTitle = "页面内容读取失败，请稍后重试"
                        addLog(R.string.qidi_error_page_content, SyncLogType.ERROR)
                        reportError("页面内容读取失败，无法触发解析失败流程", document, entry)
                        return@launch
                    }
                    if (!ownsExtraction(extraction)) return@launch
                    if (!importViewModel.parseResultFromWebView(
                            owner = extraction.owner,
                            sourceUrl = document.url,
                            raw = rawHtml,
                        )
                    ) return@launch
                    addLog(R.string.qidi_log_page_sent_to_parser, SyncLogType.INFO)
                    val parsed = awaitParseResult(extraction)
                    if (parsed.isNotEmpty() && ownsExtraction(extraction)) {
                        handleParsedCourses(extraction, parsed)
                    }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Exception) {
                    if (!ownsExtraction(extraction)) return@launch
                    loading = false
                    showProgressDialog = false
                    currentStep = "解析失败流程异常"
                    subTitle = "无法完成解析失败处理"
                    addLog(R.string.qidi_progress_parse_flow_failed, SyncLogType.ERROR)
                    reportError("解析失败流程异常", document, entry)
                } finally {
                    if (syncPreview?.extraction !== extraction) finishExtraction(extraction, cancelJob = false)
                }
            }
            extraction.job = job
            job.start()
        }
    }
    triggerParseFailureFlow = { startTermOptionsFallback() }

    LaunchedEffect(provider) {
        appendLog(SyncLogType.INFO) { resources ->
            resources.getString(R.string.qidi_log_provider_initialized, resources.getString(providerLabelRes))
        }
        if (!autoUpdateSupported) {
            subTitle = "仅支持新正方系统自动更新"
            return@LaunchedEffect
        }
        val creds = runQidiUiAction(
            setBusy = { busy -> loading = busy },
        ) { viewModel.loadQidiCredentials() }.getOrElse {
            subTitle = "自动更新未完成，请稍后重试"
            addLog(R.string.qidi_log_credentials_failed, SyncLogType.ERROR)
            reportError("自动更新未完成")
            return@LaunchedEffect
        }
        val needProvider = provider
        if (creds == null || creds.provider != needProvider || creds.type != SyncCredentialType.PASSWORD) {
            subTitle = "未绑定${providerName}凭据，请在设置中绑定"
            addLog(R.string.qidi_log_no_matching_credentials, SyncLogType.WARNING)
            reportError("未绑定${providerName}凭据")
            return@LaunchedEffect
        }
        credsForAutoFill = creds
        val endpoint = creds.endpointUrl
        if (!endpoint.isNullOrBlank()) {
            val normalized = normalizeEndpointForLoad(endpoint)
            if (normalized.isNullOrBlank()) {
                subTitle = "入口地址无效，请在设置中重新绑定"
                addLog(R.string.qidi_progress_invalid_endpoint, SyncLogType.WARNING)
                reportError("入口地址无效")
                return@LaunchedEffect
            }
            addressBar = normalized
            pendingLoadUrl = normalized
            subTitle = "点击“开始连接”后进入${providerName}教务系统"
            addLog(R.string.qidi_log_endpoint_ready, SyncLogType.INFO)
        } else {
            subTitle = "请在上方地址栏手动输入或通过门户进入${providerName}教务系统，系统将自动记录入口"
            addLog(R.string.qidi_log_endpoint_waiting_manual_input, SyncLogType.WARNING)
        }
    }

    Scaffold(
        containerColor = surfaces.pageBackground,
        topBar = {
            TopAppBar(
                title = { Text(pageTitle.ifBlank { stringResource(R.string.qidi_screen_title, providerLabel) }) },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.qidi_back))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = surfaces.pageBackground,
                )
            )
        }
    ) { paddingValues ->
        syncNotice?.takeIf { it.document?.let(::ownsExtractionDocument) != false }?.let { notice ->
            val dismiss = { if (syncNotice === notice) syncNotice = null }
            val retryEntry = notice.retryEntry
            val retryDocument = notice.document?.takeIf { retryEntry != null && canRetryExtraction(it, retryEntry) }
            val copyLabel = stringResource(R.string.qidi_error_copy)
            val retryable = notice.kind == QidiNoticeKind.CLOUD_RETRY
            val diagnosticOnly = notice.kind == QidiNoticeKind.CLOUD_DIAGNOSTIC
            val reason = when (notice.kind) {
                QidiNoticeKind.CLOUD_RETRY -> stringResource(R.string.qidi_log_cloud_retry)
                QidiNoticeKind.CLOUD_DIAGNOSTIC -> notice.reason
                QidiNoticeKind.ERROR -> qidiErrorReasonLabel(notice.reason, providerName, providerLabel)
            }
            val stepLine = stringResource(R.string.qidi_error_stage, qidiProgressLabel(notice.step))
            val shareableReason = if (diagnosticOnly) stringResource(R.string.qidi_progress_cloud_failed) else reason
            val summary = stringResource(R.string.qidi_error_reason, shareableReason) + "\n" + stepLine
            val scheme = MaterialTheme.colorScheme
            DawnActionDialog(
                onDismissRequest = dismiss,
                title = stringResource(if (retryable) R.string.qidi_cloud_retry_title else R.string.qidi_error_title),
                icon = if (retryable) null else Icons.Rounded.Warning,
                iconTint = scheme.error,
                actions = { enabled ->
                    TextButton(onClick = dismiss, enabled = enabled) {
                        Text(stringResource(R.string.qidi_panel_close))
                    }
                    if (retryDocument != null && retryEntry != null) {
                        TextButton(
                            enabled = enabled,
                            onClick = {
                                if (syncNotice === notice && canRetryExtraction(retryDocument, retryEntry)) {
                                    dismiss()
                                    when (retryEntry) {
                                        QidiRetryEntry.ManualExtraction -> startExtractFlow(retryDocument)
                                        QidiRetryEntry.TermOptionsFallback -> startTermOptionsFallback(retryDocument)
                                    }
                                }
                            },
                        ) { Text(stringResource(R.string.qidi_extract_start)) }
                    }
                    Button(
                        enabled = enabled,
                        onClick = {
                            scope.launch { clipboard.copyQidiSummary(copyLabel, summary) }
                            dismiss()
                        },
                    ) { Text(copyLabel) }
                },
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        stringResource(if (diagnosticOnly) R.string.qidi_error_copy_limited else R.string.qidi_error_copy_help),
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
                        color = surfaces.cardMutedBackground,
                    ) {
                        Column(
                            Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState()).padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                stringResource(R.string.qidi_error_reason, reason),
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = if (diagnosticOnly) FontFamily.Monospace else null,
                            )
                            Text(stepLine, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
        if (showEndpointDialog) {
            var invalidEndpoint by remember { mutableStateOf(false) }
            DawnActionDialog(
                onDismissRequest = { showEndpointDialog = false },
                title = stringResource(R.string.qidi_endpoint_title),
                actions = { enabled ->
                    TextButton(onClick = { showEndpointDialog = false }, enabled = enabled) {
                        Text(stringResource(R.string.qidi_cancel))
                    }
                    Button(
                        enabled = enabled,
                        onClick = {
                            val wv = webView
                            if (wv == null) {
                                addLog(R.string.qidi_progress_web_unavailable, SyncLogType.ERROR)
                                showEndpointDialog = false
                                return@Button
                            }
                            val url = normalizeEndpointForLoad(endpointInput)
                            if (url.isNullOrBlank()) {
                                subTitle = "请输入有效网址"
                                invalidEndpoint = true
                                addLog(R.string.qidi_log_endpoint_input_invalid, SyncLogType.WARNING)
                                return@Button
                            }
                            triedJwglxtFallback = false
                            endpointCheckFailed = false
                            termReadFallbackTriggered = false
                            selectableOptionsFetchJob?.cancel()
                            pageStatePollingJob?.cancel()
                            addressBar = url
                            loadSyncPage(wv, url)
                            addLog(R.string.qidi_log_endpoint_opened_manually, SyncLogType.ACTION)
                            showEndpointDialog = false
                        },
                    ) { Text(stringResource(R.string.qidi_endpoint_open)) }
                },
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        stringResource(R.string.qidi_endpoint_help, providerLabel),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = endpointInput,
                        onValueChange = {
                            endpointInput = it
                            invalidEndpoint = false
                        },
                        label = { Text(stringResource(R.string.qidi_endpoint_address)) },
                        supportingText = if (invalidEndpoint) {
                            { Text(stringResource(R.string.qidi_endpoint_invalid_input)) }
                        } else null,
                        isError = invalidEndpoint,
                        singleLine = true,
                        shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        syncPreview?.takeIf { ownsExtraction(it.extraction) }?.let { scopedPreview ->
            val (extraction, preview) = scopedPreview
            ImportChangesDialog(
                preview = preview,
                target = preview.request.semester.name,
                allowSelection = true,
                onDismiss = { if (syncPreview === scopedPreview) finishExtraction(extraction) },
                onConfirm = confirm@{ selected ->
                    if (syncPreview !== scopedPreview || !ownsExtraction(extraction) || loading) return@confirm
                    syncPreview = null
                    setExtractionProgress(extraction, true)
                    val job = scope.launch(start = CoroutineStart.LAZY) {
                        try {
                            if (!ownsExtraction(extraction)) return@launch
                            val action = runSuspendCatching { viewModel.commitSyncChanges(preview, selected, extraction.owner) }
                            if (!ownsExtraction(extraction)) return@launch
                            when (val result = action.getOrNull()) {
                                is ImportChangeResult.Committed -> {
                                    currentStep = "同步完成"
                                    subTitle = "已应用 ${result.changedCourseCount} 项变更"
                                    undoFeedbackRes = null
                                    appliedSync = result
                                }
                                ImportChangeResult.NoChanges -> showNoDiffDialog = true
                                else -> {
                                    currentStep = "同步未完成"
                                    subTitle = "写入失败，请重新获取并检查差异"
                                    addLog(R.string.qidi_log_sync_write_failed, SyncLogType.ERROR)
                                }
                            }
                        } finally {
                            finishExtraction(extraction, cancelJob = false)
                        }
                    }
                    extraction.job = job
                    job.start()
                },
            )
        }
        appliedSync?.let { result ->
            DawnActionDialog(
                onDismissRequest = { if (!loading) onFinish() },
                title = stringResource(R.string.qidi_progress_sync_complete),
                isSaving = loading,
                actions = { enabled ->
                    TextButton(enabled = enabled, onClick = {
                        scope.launch {
                            val action = runQidiUiAction(setBusy = { loading = it }) {
                                viewModel.undoSyncChanges(result.batchId)
                            }.getOrNull()
                            when (action) {
                                is ImportChangeResult.Committed -> {
                                    appliedSync = null
                                    currentStep = "已撤销同步"
                                    subTitle = currentStep
                                }
                                ImportChangeResult.NoChanges -> undoFeedbackRes = R.string.qidi_undo_unavailable
                                else -> undoFeedbackRes = R.string.qidi_undo_failed
                            }
                        }
                    }) { Text(stringResource(R.string.qidi_undo)) }
                    Button(onClick = onFinish, enabled = enabled) { Text(stringResource(R.string.qidi_done)) }
                },
            ) {
                val feedback = undoFeedbackRes
                val message = if (feedback != null) stringResource(feedback)
                else stringResource(R.string.qidi_changes_applied, result.changedCourseCount)
                Text(
                    message,
                    style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                if (loading) QidiProgressIndicator(reducedMotion)
            }
        }
        if (showNoDiffDialog) {
            DawnActionDialog(
                onDismissRequest = { showNoDiffDialog = false },
                title = stringResource(R.string.qidi_progress_no_changes),
                actions = { enabled ->
                    Button(onClick = { showNoDiffDialog = false }, enabled = enabled) {
                        Text(stringResource(R.string.qidi_acknowledge))
                    }
                },
            ) {
                Text(
                    stringResource(R.string.qidi_no_changes_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (showNoSemesterDialog) {
            DawnActionDialog(
                onDismissRequest = { showNoSemesterDialog = false },
                title = stringResource(R.string.qidi_no_semester_title),
                actions = { enabled ->
                    TextButton(onClick = { showNoSemesterDialog = false }, enabled = enabled) {
                        Text(stringResource(R.string.qidi_later))
                    }
                    Button(
                        enabled = enabled,
                        onClick = {
                            showNoSemesterDialog = false
                            onBackClick()
                        },
                    ) { Text(stringResource(R.string.qidi_open_settings)) }
                },
            ) {
                Text(
                    stringResource(R.string.qidi_no_semester_body, pendingParsedCourses.size),
                    style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
                )
            }
        }
        if (showNeedInitialImportDialog) {
            DawnActionDialog(
                onDismissRequest = { showNeedInitialImportDialog = false },
                title = stringResource(R.string.qidi_progress_initial_import),
                actions = { enabled ->
                    TextButton(onClick = { showNeedInitialImportDialog = false }, enabled = enabled) {
                        Text(stringResource(R.string.qidi_later))
                    }
                    Button(
                        enabled = enabled,
                        onClick = {
                            showNeedInitialImportDialog = false
                            onBackClick()
                        },
                    ) { Text(stringResource(R.string.qidi_open_import)) }
                },
            ) {
                Text(stringResource(R.string.qidi_initial_import_body), style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (showLogHistory && !showProgressDialog) {
            ModalBottomSheet(
                onDismissRequest = { showLogHistory = false },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                shape = RoundedCornerShape(
                    topStart = DawnDesignTokens.RadiusSheet,
                    topEnd = DawnDesignTokens.RadiusSheet,
                ),
                containerColor = surfaces.cardBackground,
            ) {
                Column(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .widthIn(max = 600.dp)
                        .fillMaxWidth()
                        .padding(horizontal = DawnDesignTokens.ScreenHorizontalPadding)
                        .padding(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    QidiLogPanel(
                        logs = logItems,
                        includeLiveDetails = false,
                        modifier = Modifier.weight(1f, fill = false),
                        listModifier = Modifier.heightIn(max = 460.dp),
                    )
                    OutlinedButton(
                        onClick = { showLogHistory = false },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
                    ) { Text(stringResource(R.string.qidi_panel_close)) }
                }
            }
        }
        if (showProgressDialog) {
            ModalBottomSheet(
                onDismissRequest = { if (!loading && !needManualLogin) showProgressDialog = false },
                sheetState = sheetState,
                dragHandle = { BottomSheetDefaults.DragHandle() },
                shape = RoundedCornerShape(
                    topStart = DawnDesignTokens.RadiusSheet,
                    topEnd = DawnDesignTokens.RadiusSheet,
                ),
                containerColor = surfaces.cardBackground,
            ) {
                Column(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .widthIn(max = 600.dp)
                        .fillMaxWidth()
                        .imePadding()
                        .verticalScroll(sheetScrollState)
                        .padding(horizontal = DawnDesignTokens.ScreenHorizontalPadding)
                        .padding(bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = stringResource(R.string.qidi_sync_status),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = qidiProgressLabel(currentStep),
                        style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                    )
                    if (loading) QidiProgressIndicator(reducedMotion)
                    AnimatedVisibility(
                        visible = needManualLogin,
                        enter = qidiPanelEnter(reducedMotion),
                        exit = qidiPanelExit(reducedMotion),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    surfaces.cardMutedBackground,
                                    RoundedCornerShape(DawnDesignTokens.RadiusMedium),
                                )
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.qidi_captcha_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.semantics { heading() },
                            )
                            loginErrorMessage?.let { rawMessage ->
                                Text(
                                    text = rawMessage.ifBlank { stringResource(R.string.qidi_login_fallback_error) },
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = stringResource(R.string.qidi_login_check_binding),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            if (captchaUrl.isNotBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(DawnDesignTokens.RadiusSmall),
                                    color = surfaces.cardBackground,
                                    border = dawnCardBorder(),
                                ) {
                                    CaptchaImage(
                                        url = captchaUrl,
                                        referer = addressBar,
                                        userAgent = webUserAgent,
                                    )
                                }
                            }
                            OutlinedTextField(
                                value = captchaCode,
                                onValueChange = { captchaCode = it },
                                label = { Text(stringResource(R.string.qidi_captcha_input)) },
                                singleLine = true,
                                shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
                                textStyle = MaterialTheme.typography.bodyLarge.tabularNumbers(),
                                keyboardOptions = KeyboardOptions(
                                    autoCorrectEnabled = false,
                                    imeAction = ImeAction.Done,
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .bringIntoViewRequester(captchaBringRequester)
                                    .onFocusEvent { event ->
                                        if (event.isFocused) {
                                            scope.launch { captchaBringRequester.bringIntoView() }
                                        }
                                    }
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
                                    onClick = {
                                        val wv = webView ?: return@OutlinedButton
                                        val epoch = pageEpoch
                                        val url = wv.url
                                        fun current() = ownsDocument(wv, epoch, url)
                                        scope.launch {
                                            try {
                                                val clickJs = viewModel.getScriptContent("zf_refresh_captcha_click.js", "js")
                                                suspendEvaluateJs(wv, clickJs, ::current)
                                                val srcJs = viewModel.getScriptContent("zf_refresh_captcha_src.js", "js")
                                                val res = suspendEvaluateJs(wv, srcJs, ::current)
                                                val src = parseJsReturn(res).replace("\\/", "/")
                                                if (src.isNotBlank()) {
                                                    captchaUrl = src
                                                    addLog(R.string.qidi_log_captcha_refreshed, SyncLogType.ACTION)
                                                }
                                            } catch (cancellation: CancellationException) {
                                                throw cancellation
                                            } catch (_: Exception) {
                                                addLog(R.string.qidi_log_captcha_refresh_failed, SyncLogType.ERROR)
                                            }
                                        }
                                    }
                                ) { Text(stringResource(R.string.qidi_captcha_refresh)) }
                                Button(
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
                                    onClick = {
                                        val code = captchaCode.trim()
                                        if (code.isBlank()) {
                                            addLog(R.string.qidi_log_captcha_empty, SyncLogType.WARNING)
                                            return@Button
                                        }
                                        val wv = webView ?: return@Button
                                        val safe = escapeJs(code)
                                        val epoch = pageEpoch
                                        val url = wv.url
                                        fun current() = ownsDocument(wv, epoch, url)
                                        scope.launch {
                                            try {
                                                val baseJs = viewModel.getScriptContent("zf_submit_captcha.js", "js")
                                                val js = baseJs.replace("{{CAPTCHA_CODE}}", safe)
                                                suspendEvaluateJs(wv, js, ::current)
                                                addLog(R.string.qidi_log_captcha_submitted, SyncLogType.ACTION)
                                            } catch (cancellation: CancellationException) {
                                                throw cancellation
                                            } catch (_: Exception) {
                                                addLog(R.string.qidi_log_captcha_submit_failed, SyncLogType.ERROR)
                                            }
                                        }
                                    }
                                ) { Text(stringResource(R.string.qidi_captcha_continue)) }
                            }
                        }
                    }
                    QidiLogPanel(logs = logItems, includeLiveDetails = true)
                    OutlinedButton(
                        onClick = { showProgressDialog = false },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
                    ) { Text(stringResource(R.string.qidi_panel_close)) }
                }
            }
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .consumeWindowInsets(paddingValues),
        ) {
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .widthIn(max = 600.dp)
                    .fillMaxSize()
                    .verticalScroll(mainScrollState)
                    .padding(horizontal = DawnDesignTokens.ScreenHorizontalPadding)
                    .padding(top = 12.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                QidiSyncOverview(
                    isZhengfang = provider == SyncProviderType.ZF,
                    address = addressBar,
                    onEditAddress = { endpointInput = addressBar; showEndpointDialog = true },
                    onViewLogs = { showLogHistory = true },
                )

                Column {
                    Text(
                        text = stringResource(R.string.qidi_wizard_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = stringResource(R.string.qidi_wizard_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
                    )

                    AnimatedStepCard(
                        stepNumber = 1,
                        title = stringResource(R.string.qidi_connect_title),
                        state = when {
                            syncStep == SyncStep.Login -> StepState.ACTIVE
                            syncStep > SyncStep.Login -> StepState.COMPLETED
                            else -> StepState.IDLE
                        },
                        summaryText = stringResource(R.string.qidi_connect_complete),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(
                                text = stringResource(R.string.qidi_connect_help),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Button(
                                onClick = { startSyncFlow() },
                                enabled = !loading,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium)
                            ) { Text(stringResource(R.string.qidi_connect_start)) }
                            if (loading) QidiProgressIndicator(reducedMotion)
                        }
                    }

                    AnimatedStepCard(
                        stepNumber = 2,
                        title = stringResource(R.string.qidi_term_title),
                        state = when {
                            syncStep < SyncStep.SelectTerm -> StepState.IDLE
                            syncStep == SyncStep.SelectTerm -> StepState.ACTIVE
                            else -> StepState.COMPLETED
                        },
                        summaryText = run {
                            val yearText = appliedYearLabel.ifBlank { stringResource(R.string.qidi_term_year_format, targetYear) }
                            val termText = appliedTermLabel.ifBlank { stringResource(R.string.qidi_term_number_format, targetTerm) }
                            stringResource(R.string.qidi_term_applied, yearText, termText)
                        }
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (availableYears.isEmpty() || availableTerms.isEmpty()) {
                                Text(stringResource(R.string.qidi_term_options_missing), style = MaterialTheme.typography.bodySmall)
                            } else {
                                QidiTermSelectors(
                                    years = availableYears,
                                    terms = availableTerms,
                                    selectedYear = selectedYear,
                                    selectedTerm = selectedTerm,
                                    yearExpanded = yearMenuExpanded,
                                    termExpanded = termMenuExpanded,
                                    onYearExpandedChange = { yearMenuExpanded = it },
                                    onTermExpandedChange = { termMenuExpanded = it },
                                    onSelectYear = { selectedYear = it },
                                    onSelectTerm = { selectedTerm = it },
                                )
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 4.dp)) {
                                OutlinedButton(
                                    onClick = { fetchSelectableOptions() },
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium)
                                ) { Text(stringResource(R.string.qidi_term_refresh)) }
                                Button(
                                    onClick = {
                                        applySelectedTermToPage {
                                            syncStep = SyncStep.Compare
                                            subTitle = "已选择学年学期，请进行课表获取与对比"
                                        }
                                    },
                                    enabled = availableYears.isNotEmpty() && availableTerms.isNotEmpty(),
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium)
                                ) { Text(stringResource(R.string.qidi_term_confirm)) }
                            }
                        }
                    }

                    AnimatedStepCard(
                        stepNumber = 3,
                        title = stringResource(R.string.qidi_extract_title),
                        state = when {
                            syncStep < SyncStep.Compare -> StepState.IDLE
                            syncStep == SyncStep.Compare -> StepState.ACTIVE
                            else -> StepState.COMPLETED
                        },
                        summaryText = stringResource(R.string.qidi_extract_complete),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(
                                text = stringResource(R.string.qidi_extract_help),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Button(
                                onClick = { startExtractFlow() },
                                enabled = !loading,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium)
                            ) { Text(stringResource(R.string.qidi_extract_start)) }
                            if (loading) QidiProgressIndicator(reducedMotion)
                        }
                    }
                }
            }
            WebViewBox(
                provider = provider,
                modifier = Modifier
                    .size(1.dp)
                    .alpha(0f),
                onWebViewReady = { wv ->
                    invalidateDocument()
                    webView = wv
                    webUserAgent = wv.settings.userAgentString
                    addLog(R.string.qidi_log_webview_ready, SyncLogType.INFO)
                },
                onDocumentInvalidated = { view -> if (webView === view) invalidateDocument() },
                onWebViewReleased = { view ->
                    if (webView === view) {
                        invalidateDocument()
                        webView = null
                    }
                },
                onPageStarted = { url ->
                    invalidateDocument()
                    val live = importViewModel.uiState.value
                    val fallbackFlowActive = termReadFallbackTriggered && live.isLoading
                    if (!fallbackFlowActive) {
                        loading = true
                    }
                    if (showProgressDialog && !fallbackFlowActive) {
                        currentStep = "页面加载中"
                        addLog(R.string.qidi_log_page_loading, SyncLogType.INFO)
                    }
                    if (url.isNotBlank()) {
                        addressBar = url
                        importViewModel.updateWebUrl(url)
                    }
                },
                onPageTitle = { t -> if (t.isNotBlank()) pageTitle = t },
                onPageFinished = { wv, callbackUrl ->
                    // WebView 回调 URL 是浏览器实际完成加载的地址；绝不能信任页面脚本
                    // 返回的 location.href 来决定是否注入密码或更新绑定入口。
                    val currentWebViewUrl = wv.url?.takeIf(String::isNotBlank) ?: callbackUrl
                    val finishedEpoch = pageEpoch
                    fun current() = ownsDocument(wv, finishedEpoch, currentWebViewUrl) &&
                        activeExtraction?.ownsProgress != true
                    if (!current()) return@WebViewBox
                    if (currentWebViewUrl.isNotBlank()) {
                        addressBar = currentWebViewUrl
                        importViewModel.updateWebUrl(currentWebViewUrl)
                    }
                    val fallbackFlowActive = termReadFallbackTriggered && importUiState.isLoading
                    if (!fallbackFlowActive && activeExtraction?.ownsProgress != true) {
                        loading = false
                    }
                    if (showProgressDialog && !fallbackFlowActive && activeExtraction?.ownsProgress != true) {
                        currentStep = "页面加载完成"
                        addLog(R.string.qidi_progress_page_loaded)
                    }
                    // 检测正方登录页的错误与验证码可见性，提示用户手动输入；并在首次进入登录页/课表页时自动记录入口
                    if (provider == SyncProviderType.ZF) {
                        scope.launch {
                            try {
                                val pageStateScript = viewModel.getScriptContent("zf_page_state.js", "js")
                                val res = suspendEvaluateJs(
                                    wv, pageStateScript, ::current,
                                )
                                if (!current()) return@launch
                                val txt = parseJsReturn(res)
                                val wrong = txt.contains("\"wrong\":true")
                                val yzm = txt.contains("\"yzm\":true")
                                val isLogin = txt.contains("\"isLogin\":true")
                                val isKebiao = txt.contains("\"isKebiao\":true")
                                val hasSelect = txt.contains("\"hasSelect\":true")
                                val hasMenu = txt.contains("\"hasMenu\":true")
                                val loggedIn = txt.contains("\"loggedIn\":true")
                                if (fallbackFlowActive) {
                                    return@launch
                                }
                                
                                val errorMsgMatch = Regex("\"errorMsg\":\"(.*?)\"").find(txt)
                                val errorMsg = errorMsgMatch?.groups?.get(1)?.value.orEmpty()
                                
                                needManualLogin = wrong || yzm
                                if (wrong) {
                                    loginErrorMessage = errorMsg
                                }
                                val yzmSrcMatch = Regex("\"yzmSrc\":\"(.*?)\"").find(txt)
                                val yzmSrc = yzmSrcMatch?.groups?.get(1)?.value?.replace("\\/", "/").orEmpty()
                                captchaUrl = if (yzm && yzmSrc.isNotBlank()) yzmSrc else ""
                                val shouldTryFallback = !needManualLogin && !isLogin && !isKebiao && !hasSelect && !hasMenu
                                if (shouldTryFallback && !triedJwglxtFallback) {
                                    val fallbackUrl = buildJwglxtFallbackUrl(currentWebViewUrl)
                                    if (!fallbackUrl.isNullOrBlank() && fallbackUrl != currentWebViewUrl) {
                                        triedJwglxtFallback = true
                                        endpointCheckFailed = false
                                        addressBar = fallbackUrl
                                        loadSyncPage(wv, fallbackUrl)
                                        if (showProgressDialog) {
                                            currentStep = "尝试 /jwglxt 入口"
                                            addLog(R.string.qidi_log_login_portal_try_path, SyncLogType.ACTION)
                                        }
                                        return@launch
                                    }
                                }
                                if (shouldTryFallback && triedJwglxtFallback && !endpointCheckFailed) {
                                    endpointCheckFailed = true
                                    subTitle = "未识别到登录入口，请检查网址是否正确"
                                    if (showProgressDialog) {
                                        currentStep = "入口地址可能不正确"
                                        addLog(R.string.qidi_log_login_portal_not_recognized, SyncLogType.WARNING)
                                    }
                                }
                                val creds = credsForAutoFill
                                if (isLogin && creds != null && creds.type == SyncCredentialType.PASSWORD) {
                                    val baseJs = viewModel.getScriptContent("zf_autofill.js", "js")
                                    // 脚本拉取期间页面可能继续跳转，因此注入前读取 WebView 当前 URL。
                                    val injectionUrl = wv.url?.takeIf(String::isNotBlank) ?: currentWebViewUrl
                                    if (
                                        WebViewCredentialAutofillPolicy.canAutoFill(
                                            savedEndpointUrl = creds.endpointUrl,
                                            currentWebViewUrl = injectionUrl,
                                        ) && injectionUrl.isNotBlank() && injectionUrl != lastAutoFillUrl
                                    ) {
                                        val credentialScript = baseJs.replace(
                                            "{{USERNAME}}",
                                            escapeJavaScriptSingleQuoted(creds.username ?: "")
                                        )
                                            .replace("{{PASSWORD}}", escapeJavaScriptSingleQuoted(creds.secret))
                                            .replace("{{CLICK_LOGIN}}", (!needManualLogin).toString())
                                        val guardedScript = WebViewCredentialAutofillPolicy
                                            .wrapCredentialScriptForVerifiedOrigin(
                                                savedEndpointUrl = creds.endpointUrl,
                                                credentialScript = credentialScript,
                                            )
                                        if (guardedScript == null) {
                                            if (showProgressDialog) {
                                                addLog(R.string.qidi_log_autofill_invalid_portal, SyncLogType.WARNING)
                                            }
                                        } else {
                                            val result = parseJsReturn(suspendEvaluateJs(wv, guardedScript, ::current))
                                            if (!current()) return@launch
                                            if (result == "autofill_origin_mismatch") {
                                                if (showProgressDialog) {
                                                    addLog(R.string.qidi_log_autofill_redirected, SyncLogType.INFO)
                                                }
                                            } else {
                                                lastAutoFillUrl = injectionUrl
                                                if (showProgressDialog) {
                                                    addLog(R.string.qidi_log_autofill_executed, SyncLogType.ACTION)
                                                }
                                            }
                                        }
                                    } else if (showProgressDialog) {
                                        addLog(R.string.qidi_log_autofill_unmatched_portal, SyncLogType.INFO)
                                    }
                                }
                                if (needManualLogin) {
                                    subTitle = "登录异常：请手动处理${loginErrorMessage?.ifBlank { "账号或密码错误" }?.let { " ($it)" }.orEmpty()}"
                                    if (showProgressDialog) {
                                        currentStep = "需要验证码或手动登录"
                                        addLog(R.string.qidi_log_sign_in_issue, SyncLogType.WARNING)
                                        if (yzm) addLog(R.string.qidi_log_captcha_visible, SyncLogType.ACTION)
                                        if (wrong) addLog(R.string.qidi_log_login_error_found, SyncLogType.WARNING)
                                        if (captchaUrl.isNotBlank()) addLog(R.string.qidi_log_captcha_address_read, SyncLogType.ACTION)
                                    }
                                }
                                if (!needManualLogin && !isKebiao && !hasSelect && (hasMenu || loggedIn)) {
                                    if (currentWebViewUrl.isNotBlank() && currentWebViewUrl != lastZfMenuJumpUrl) {
                                        val openMenuJs = viewModel.getScriptContent("zf_open_menu.js", "js")
                                        suspendEvaluateJs(wv, openMenuJs, ::current)
                                        lastZfMenuJumpUrl = currentWebViewUrl
                                        addLog(R.string.qidi_log_timetable_page_opening, SyncLogType.ACTION)
                                    }
                                }
                                if (currentWebViewUrl.isNotBlank()) {
                                    val updated = viewModel.updateEndpointIfNeeded(currentWebViewUrl, provider)
                                    if (updated) {
                                        subTitle = "已自动记录登录入口，后续可直接“开始同步（$providerName）”。"
                                        if (showProgressDialog) {
                                            addLog(R.string.qidi_log_endpoint_updated, SyncLogType.INFO)
                                        }
                                    }
                                    if (showProgressDialog) {
                                        addLog(R.string.qidi_log_portal_page_updated, SyncLogType.INFO)
                                    }
                                }
                                if (isKebiao) {
                                    needManualLogin = false
                                    syncStep = SyncStep.SelectTerm
                                    subTitle = "已进入课表页面，请选择学年与学期"
                                    fetchSelectableOptions()
                                } else if (!isKebiao && hasSelect) {
                                    needManualLogin = false
                                    syncStep = SyncStep.SelectTerm
                                    subTitle = "已进入课表页面，请选择学年与学期"
                                    fetchSelectableOptions()
                                } else if (!needManualLogin && !isKebiao && !hasSelect) {
                                    pollPageStateIfNeeded()
                                }
                            } catch (cancellation: CancellationException) {
                                throw cancellation
                            } catch (_: Exception) {
                                reportError("页面状态解析失败")
                            }
                        }
                    }
                    if (provider != SyncProviderType.ZF) {
                        scope.launch {
                            try {
                                val creds = credsForAutoFill
                                if (creds != null && creds.type == SyncCredentialType.PASSWORD) {
                                    val baseJs = viewModel.getScriptContent("zf_autofill.js", "js")
                                    // 脚本拉取期间页面可能继续跳转，因此注入前读取 WebView 当前 URL。
                                    val injectionUrl = wv.url?.takeIf(String::isNotBlank) ?: currentWebViewUrl
                                    if (
                                        WebViewCredentialAutofillPolicy.canAutoFill(
                                            savedEndpointUrl = creds.endpointUrl,
                                            currentWebViewUrl = injectionUrl,
                                        ) && injectionUrl.isNotBlank() && injectionUrl != lastAutoFillUrl
                                    ) {
                                        val credentialScript = baseJs.replace(
                                            "{{USERNAME}}",
                                            escapeJavaScriptSingleQuoted(creds.username ?: "")
                                        )
                                            .replace("{{PASSWORD}}", escapeJavaScriptSingleQuoted(creds.secret))
                                            .replace("{{CLICK_LOGIN}}", (!needManualLogin).toString())
                                        val guardedScript = WebViewCredentialAutofillPolicy
                                            .wrapCredentialScriptForVerifiedOrigin(
                                                savedEndpointUrl = creds.endpointUrl,
                                                credentialScript = credentialScript,
                                            )
                                        if (guardedScript == null) {
                                            if (showProgressDialog) {
                                                addLog(R.string.qidi_log_autofill_invalid_portal, SyncLogType.WARNING)
                                            }
                                        } else {
                                            val result = parseJsReturn(suspendEvaluateJs(wv, guardedScript, ::current))
                                            if (!current()) return@launch
                                            if (result == "autofill_origin_mismatch") {
                                                if (showProgressDialog) {
                                                    addLog(R.string.qidi_log_autofill_redirected, SyncLogType.INFO)
                                                }
                                            } else {
                                                lastAutoFillUrl = injectionUrl
                                                if (showProgressDialog) {
                                                    addLog(R.string.qidi_log_autofill_executed, SyncLogType.ACTION)
                                                }
                                            }
                                        }
                                    } else if (showProgressDialog) {
                                        addLog(R.string.qidi_log_autofill_unmatched_portal, SyncLogType.INFO)
                                    }
                                }
                                val stateJs = viewModel.getScriptContent("zf_check_table_state.js", "js")
                                val res = suspendEvaluateJs(wv, stateJs, ::current)
                                if (!current()) return@launch
                                val txt = parseJsReturn(res)
                                val hasSelect = txt.contains("\"hasSelect\":true")
                                val hasTable = txt.contains("\"hasTable\":true")
                                if (hasSelect || hasTable) {
                                    syncStep = SyncStep.SelectTerm
                                    subTitle = "已进入课表页面，请选择学年与学期"
                                    fetchSelectableOptions()
                                } else {
                                    pollPageStateIfNeeded()
                                }
                            } catch (cancellation: CancellationException) {
                                throw cancellation
                            } catch (_: Exception) {
                                reportError("页面状态解析失败")
                            }
                        }
                    }
                },
                onPageError = { desc ->
                    loading = false
                    if (desc.isNotBlank()) {
                        subTitle = "页面加载失败：$desc"
                        if (showProgressDialog) {
                            currentStep = "页面加载失败"
                            addLog(R.string.qidi_log_page_load_failed, SyncLogType.ERROR, desc, liveOnly = true)
                        }
                        reportError("页面加载失败")
                    }
                }
            )
        }
    }
}
@Composable
private fun CaptchaImage(
    url: String,
    referer: String,
    userAgent: String?
) {
    AndroidView(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 100.dp, max = 160.dp),
        factory = { context ->
            WebView(context).apply {
                setBackgroundColor(Color.Transparent.toArgb())
                settings.javaScriptEnabled = false
                settings.loadsImagesAutomatically = true
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                // 仅展示远程验证码图片，禁止访问 content:// 避免恶意页面链接读取本地内容。
                settings.setAllowContentAccess(false)
                if (!userAgent.isNullOrBlank()) {
                    settings.userAgentString = userAgent
                }
                val cookieManager = CookieManager.getInstance()
                cookieManager.setAcceptCookie(true)
                cookieManager.setAcceptThirdPartyCookies(this, true)
            }
        },
        update = { view ->
            if (url.isNotBlank()) {
                if (referer.isNotBlank()) {
                    view.loadUrl(url, mapOf("Referer" to referer))
                } else {
                    view.loadUrl(url)
                }
            }
        }
    )
}

/** 顶部摘要保有入口编辑，并为页面内日志提供独立入口。 */
@Composable
private fun QidiSyncOverview(
    isZhengfang: Boolean,
    address: String,
    onEditAddress: () -> Unit,
    onViewLogs: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val surfaces = rememberDawnSurfacePalette()
    val darkSurface = surfaces.pageBackground.luminance() < 0.5f
    val emphasis = if (darkSurface) 0.38f else 0.55f
    val logsInteraction = remember { MutableInteractionSource() }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(DawnDesignTokens.RadiusLarge),
        colors = CardDefaults.cardColors(
            containerColor = lerp(surfaces.cardBackground, scheme.primaryContainer, emphasis),
            contentColor = scheme.onSurface,
        ),
        border = dawnCardBorder(scheme.primary.copy(alpha = 0.22f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 8.dp)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    modifier = Modifier.size(40.dp),
                    shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
                    color = scheme.primaryContainer,
                    contentColor = scheme.onPrimaryContainer,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.School, contentDescription = null, modifier = Modifier.size(22.dp))
                    }
                }
                Text(
                    text = stringResource(
                        if (isZhengfang) R.string.qidi_overview_zhengfang else R.string.qidi_overview_title,
                    ),
                    style = MaterialTheme.typography.titleLarge.copy(letterSpacing = (-0.015).em),
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                IconButton(
                    onClick = onViewLogs,
                    interactionSource = logsInteraction,
                    modifier = Modifier.pressScale(logsInteraction),
                ) {
                    Icon(
                        Icons.Outlined.ReceiptLong,
                        contentDescription = stringResource(R.string.qidi_view_logs),
                        tint = scheme.onSurface,
                    )
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = address.ifBlank { stringResource(R.string.qidi_no_endpoint) },
                    style = MaterialTheme.typography.bodySmall.tabularNumbers(),
                    color = scheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onEditAddress) {
                    Text(stringResource(R.string.qidi_edit_endpoint))
                }
            }
        }
    }
}

/** 在窄屏与大字号下给学年和学期各留一行。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QidiTermSelectors(
    years: List<Pair<String, String>>,
    terms: List<Pair<String, String>>,
    selectedYear: String,
    selectedTerm: String,
    yearExpanded: Boolean,
    termExpanded: Boolean,
    onYearExpandedChange: (Boolean) -> Unit,
    onTermExpandedChange: (Boolean) -> Unit,
    onSelectYear: (String) -> Unit,
    onSelectTerm: (String) -> Unit,
) {
    BoxWithConstraints {
        val stacked = maxWidth < 260.dp || LocalDensity.current.fontScale > 1.25f
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            maxItemsInEachRow = if (stacked) 1 else 2,
        ) {
            QidiTermSelector(
                options = years,
                selectedValue = selectedYear,
                placeholder = stringResource(R.string.qidi_choose_year),
                expanded = yearExpanded,
                onExpandedChange = onYearExpandedChange,
                onSelect = onSelectYear,
                modifier = Modifier.weight(1f),
            )
            QidiTermSelector(
                options = terms,
                selectedValue = selectedTerm,
                placeholder = stringResource(R.string.qidi_choose_term),
                expanded = termExpanded,
                onExpandedChange = onTermExpandedChange,
                onSelect = onSelectTerm,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** 复用原有下拉菜单，选中后回传教务系统的选项值。 */
@Composable
private fun QidiTermSelector(
    options: List<Pair<String, String>>,
    selectedValue: String,
    placeholder: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val selectedLabel = options.firstOrNull { it.first == selectedValue }?.second ?: selectedValue
    Box(modifier = modifier) {
        OutlinedButton(
            onClick = { onExpandedChange(true) },
            shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) {
            Text(
                text = selectedLabel.ifBlank { placeholder },
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.labelLarge.tabularNumbers(),
            )
            Icon(Icons.Default.ArrowDropDown, contentDescription = null)
        }
        AnimatedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) },
            modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp),
        ) {
            options.forEach { (value, label) ->
                DropdownMenuItem(
                    text = { Text(label, style = MaterialTheme.typography.bodyLarge.tabularNumbers()) },
                    onClick = {
                        onSelect(value)
                        onExpandedChange(false)
                    },
                )
            }
        }
    }
}

/** 同步抽屉保留内嵌日志视口，独立回看使用关闭按钮上方的可用高度。 */
@Composable
private fun QidiLogPanel(
    logs: List<SyncLog>,
    includeLiveDetails: Boolean,
    modifier: Modifier = Modifier,
    listModifier: Modifier = Modifier.height(200.dp),
) {
    val reducedMotion = LocalReducedMotion.current
    val surfaces = rememberDawnSurfacePalette()
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    val clipLabel = stringResource(R.string.qidi_log_title)
    val copyInteraction = remember { MutableInteractionSource() }
    val listState = rememberLazyListState()
    val visibleLogs by remember(logs, includeLiveDetails) {
        derivedStateOf { if (includeLiveDetails) logs.toList() else logs.filterNot { it.liveOnly } }
    }

    LaunchedEffect(visibleLogs.size, reducedMotion) {
        val lastIndex = visibleLogs.lastIndex
        if (lastIndex >= 0) {
            if (reducedMotion) listState.scrollToItem(lastIndex) else listState.animateScrollToItem(lastIndex)
        }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
        color = surfaces.cardMutedBackground,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = dawnCardBorder(),
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.qidi_log_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                val canCopy = visibleLogs.any { !it.liveOnly }
                TextButton(
                    enabled = canCopy,
                    interactionSource = copyInteraction,
                    onClick = {
                        // 只复制当前列表可见且允许回看的消息，排除外部诊断原文。
                        val text = visibleLogs.filterNot { it.liveOnly }.joinToString("\n") { it.displayText(resources) }
                        if (text.isNotEmpty()) scope.launch { clipboard.copyQidiSummary(clipLabel, text) }
                    },
                    modifier = Modifier.heightIn(min = 48.dp).pressScale(copyInteraction, enabled = canCopy),
                ) {
                    Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.qidi_log_copy), modifier = Modifier.padding(start = 8.dp))
                }
            }
            HorizontalDivider(color = surfaces.divider)
            if (visibleLogs.isEmpty()) {
                Text(
                    text = stringResource(R.string.qidi_log_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(12.dp),
                )
            } else {
                LazyColumn(
                    modifier = listModifier.fillMaxWidth(),
                    state = listState,
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(visibleLogs, key = { it.id }) { item ->
                        QidiLogEntry(
                            log = item,
                            modifier = if (reducedMotion) Modifier else Modifier.animateItem(
                                fadeInSpec = tween(DawnMotionTokens.DURATION_QUICK_MS, easing = DawnMotionTokens.EaseOutStrong),
                                placementSpec = DawnMotionTokens.smoothSpring(),
                                fadeOutSpec = tween(DawnMotionTokens.DURATION_PRESS_MS, easing = DawnMotionTokens.EaseOutStrong),
                            ),
                        )
                    }
                }
            }
        }
    }
}

/** 仅响应用户复制操作，用敏感标记隐藏 Android 的系统剪贴板预览。 */
private suspend fun Clipboard.copyQidiSummary(label: String, text: String) {
    val clip = ClipData.newPlainText(label, text)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
    }
    setClipEntry(ClipEntry(clip))
}

/** 诊断仍使用原有步骤名称，界面在渲染时读取本地化资源。 */
@Composable
private fun qidiProgressLabel(step: String): String {
    val label = when (step) {
        "等待开始" -> R.string.qidi_progress_waiting
        "读取绑定凭据" -> R.string.qidi_progress_credentials
        "自动更新未完成" -> R.string.qidi_progress_not_finished
        "未绑定账号" -> R.string.qidi_progress_no_account
        "等待输入入口" -> R.string.qidi_progress_waiting_endpoint
        "打开教务系统" -> R.string.qidi_progress_open_portal
        "入口地址无效" -> R.string.qidi_progress_invalid_endpoint
        "注入脚本并提取课程" -> R.string.qidi_progress_extracting
        "WebView 未初始化" -> R.string.qidi_progress_web_unavailable
        "未提取到有效内容" -> R.string.qidi_progress_no_content
        "等待用户确认云端解析" -> R.string.qidi_progress_cloud_consent
        "云端解析中" -> R.string.qidi_progress_cloud_parsing
        "本地解析中" -> R.string.qidi_progress_local_parsing
        "解析中" -> R.string.qidi_progress_parsing
        "云端解析超时" -> R.string.qidi_progress_cloud_timeout
        "解析失败" -> R.string.qidi_progress_parse_failed
        "对比课表" -> R.string.qidi_progress_compare
        "操作中止：未设置本地学期" -> R.string.qidi_progress_missing_term
        "需要先导入课表" -> R.string.qidi_progress_initial_import
        "同步未完成" -> R.string.qidi_progress_sync_incomplete
        "课表无变动" -> R.string.qidi_progress_no_changes
        "等待确认同步" -> R.string.qidi_progress_confirm_sync
        "提取失败" -> R.string.qidi_progress_extract_failed
        "等待学年学期加载" -> R.string.qidi_progress_waiting_options
        "读取学年学期失败" -> R.string.qidi_progress_options_failed
        "需要验证码或手动登录" -> R.string.qidi_progress_manual_login
        "页面状态读取失败" -> R.string.qidi_progress_page_state_failed
        "采集页面内容" -> R.string.qidi_progress_capture_page
        "无法读取页面内容" -> R.string.qidi_progress_page_content_failed
        "解析失败流程异常" -> R.string.qidi_progress_parse_flow_failed
        "同步完成" -> R.string.qidi_progress_sync_complete
        "已撤销同步" -> R.string.qidi_progress_sync_undone
        "页面加载中" -> R.string.qidi_progress_page_loading
        "页面加载完成" -> R.string.qidi_progress_page_loaded
        "尝试 /jwglxt 入口" -> R.string.qidi_progress_alternate_endpoint
        "入口地址可能不正确" -> R.string.qidi_progress_possible_invalid_endpoint
        "页面加载失败" -> R.string.qidi_progress_page_failed
        "等待稍后重试" -> R.string.qidi_progress_cloud_retry
        "云端解析失败" -> R.string.qidi_progress_cloud_failed
        else -> return step
    }
    return stringResource(label)
}

/** 本应用生成的错误使用本地化文案，门户和云端的原文由调用方直接显示。 */
@Composable
private fun qidiErrorReasonLabel(reason: String, providerName: String, providerLabel: String): String {
    val label = when (reason) {
        "未绑定${providerName}凭据" -> return stringResource(R.string.qidi_error_unlinked_provider, providerLabel)
        "自动更新未完成" -> R.string.qidi_progress_not_finished
        "WebView 未初始化" -> R.string.qidi_progress_web_unavailable
        "入口地址无效" -> R.string.qidi_progress_invalid_endpoint
        "未提取到有效内容" -> R.string.qidi_progress_no_content
        "云端解析等待超时" -> R.string.qidi_progress_cloud_timeout
        "提取失败" -> R.string.qidi_progress_extract_failed
        "解析失败流程异常" -> R.string.qidi_progress_parse_flow_failed
        "页面加载失败" -> R.string.qidi_progress_page_failed
        "入口地址为空，无法自动更新" -> R.string.qidi_error_empty_endpoint
        "解析失败或未发现课程" -> R.string.qidi_error_parse_or_empty
        "未能正确读取学年学期选项" -> R.string.qidi_error_term_options
        "页面内容读取失败，无法触发解析失败流程" -> R.string.qidi_error_page_content
        "页面状态解析失败" -> R.string.qidi_error_page_state
        else -> return reason
    }
    return stringResource(label)
}

/** 动画关闭时也展示并播报同步状态，常规进度条保留原生进度语义。 */
@Composable
private fun QidiProgressIndicator(reducedMotion: Boolean) {
    val label = stringResource(R.string.qidi_sync_in_progress)
    if (reducedMotion) {
        val scheme = MaterialTheme.colorScheme
        DawnStatusPill(
            label, scheme.primaryContainer, scheme.onPrimaryContainer,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    } else {
        LinearProgressIndicator(
            modifier = Modifier.fillMaxWidth().semantics {
                contentDescription = label
                liveRegion = LiveRegionMode.Polite
            },
        )
    }
}

/** 状态用文字和主题柔色共同区分，日志正文保有统一的阅读对比度。 */
@Composable
private fun QidiLogEntry(log: SyncLog, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val (background, foreground) = when (log.type) {
        SyncLogType.INFO -> scheme.surfaceContainerHighest to scheme.onSurfaceVariant
        SyncLogType.SUCCESS -> scheme.tertiaryContainer to scheme.onTertiaryContainer
        SyncLogType.WARNING -> scheme.secondaryContainer to scheme.onSecondaryContainer
        SyncLogType.ERROR -> scheme.errorContainer to scheme.onErrorContainer
        SyncLogType.ACTION -> scheme.primaryContainer to scheme.onPrimaryContainer
    }
    Column(
        modifier = modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(DawnDesignTokens.RadiusSmall),
            color = background,
            contentColor = foreground,
        ) {
            Text(
                text = stringResource(log.type.labelRes),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
        Text(
            text = log.displayText(LocalResources.current),
            style = MaterialTheme.typography.bodySmall.tabularNumbers(),
            color = scheme.onSurface,
            fontFamily = FontFamily.Monospace,
        )
    }
}

/** 验证面板展开时遵循系统减弱动效偏好。 */
private fun qidiPanelEnter(reducedMotion: Boolean): EnterTransition =
    if (reducedMotion) {
        fadeIn(tween(DawnMotionTokens.DURATION_REDUCED_MS))
    } else {
        expandVertically(DawnMotionTokens.smoothSpring()) +
            fadeIn(tween(DawnMotionTokens.DURATION_QUICK_MS, delayMillis = 40, easing = DawnMotionTokens.EaseOutStrong))
    }

/** 验证面板以较短的退场释放空间。 */
private fun qidiPanelExit(reducedMotion: Boolean): ExitTransition =
    if (reducedMotion) {
        fadeOut(tween(DawnMotionTokens.DURATION_REDUCED_MS))
    } else {
        shrinkVertically(DawnMotionTokens.snappySpring()) +
            fadeOut(tween(DawnMotionTokens.DURATION_PRESS_MS, easing = DawnMotionTokens.EaseOutStrong))
    }

/** 保留步骤控件的状态驱动入口，用外侧连接线呈现三步进度。 */
@OptIn(ExperimentalAnimationApi::class)
@Composable
private fun AnimatedStepCard(
    stepNumber: Int,
    title: String,
    state: StepState,
    summaryText: String,
    content: @Composable () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val surfaces = rememberDawnSurfacePalette()
    val reducedMotion = LocalReducedMotion.current
    val stateLabel = stringResource(
        when (state) {
            StepState.IDLE -> R.string.qidi_step_idle
            StepState.ACTIVE -> R.string.qidi_step_active
            StepState.COMPLETED -> R.string.qidi_step_completed
        },
    )
    val containerColor by animateColorAsState(
        targetValue = when (state) {
            StepState.IDLE -> surfaces.cardMutedBackground
            StepState.ACTIVE -> lerp(surfaces.cardBackground, scheme.primaryContainer, 0.18f)
            StepState.COMPLETED -> surfaces.cardBackground
        },
        animationSpec = DawnMotionTokens.quickColorTween(reducedMotion),
        label = "qidiStepSurface",
    )
    val borderColor by animateColorAsState(
        targetValue = if (state == StepState.ACTIVE) scheme.primary.copy(alpha = 0.45f) else surfaces.cardBorder,
        animationSpec = DawnMotionTokens.quickColorTween(reducedMotion),
        label = "qidiStepBorder",
    )

    Box(modifier = Modifier.fillMaxWidth()) {
        // 连接线跟随自然测量后的卡片高度，也跨过相邻卡片之间的间距。
        val nodeTop = 14.dp
        val nodeSize = 28.dp
        Canvas(Modifier.matchParentSize()) {
            val inset = (nodeSize / 2).toPx()
            val x = if (layoutDirection == LayoutDirection.Ltr) inset else size.width - inset
            val activeLine = scheme.primary.copy(alpha = 0.65f)
            if (stepNumber > 1) {
                drawLine(
                    color = if (state == StepState.IDLE) scheme.outlineVariant else activeLine,
                    start = Offset(x, 0f),
                    end = Offset(x, nodeTop.toPx()),
                    strokeWidth = 1.5.dp.toPx(),
                )
            }
            if (stepNumber < 3) {
                drawLine(
                    color = if (state == StepState.COMPLETED) activeLine else scheme.outlineVariant,
                    start = Offset(x, (nodeTop + nodeSize).toPx()),
                    end = Offset(x, size.height),
                    strokeWidth = 1.5.dp.toPx(),
                )
            }
        }
        AnimatedContent(
            targetState = state,
            modifier = Modifier.align(Alignment.TopStart).padding(top = nodeTop).clearAndSetSemantics {},
            transitionSpec = { DawnMotionTokens.cardMicroFadeTransform(reducedMotion) },
            label = "qidiTimelineNode",
        ) { nodeState ->
            val (background, foreground) = when (nodeState) {
                StepState.IDLE -> surfaces.cardMutedBackground to scheme.onSurfaceVariant
                StepState.ACTIVE -> scheme.primaryContainer to scheme.onPrimaryContainer
                StepState.COMPLETED -> scheme.tertiaryContainer to scheme.onTertiaryContainer
            }
            Surface(
                modifier = Modifier.size(nodeSize),
                shape = CircleShape,
                color = background,
                contentColor = foreground,
                border = dawnCardBorder(),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (nodeState == StepState.COMPLETED) {
                        Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                    } else {
                        Text(
                            text = stepNumber.toString(),
                            style = MaterialTheme.typography.labelMedium.tabularNumbers(),
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }

        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 40.dp, bottom = if (stepNumber < 3) 12.dp else 0.dp),
            shape = RoundedCornerShape(DawnDesignTokens.RadiusCard),
            colors = CardDefaults.cardColors(
                containerColor = containerColor,
                contentColor = scheme.onSurface,
            ),
            border = BorderStroke(1.2.dp, borderColor),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = title,
                    color = if (state == StepState.IDLE) scheme.onSurfaceVariant else scheme.onSurface,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics {
                        heading()
                        stateDescription = stateLabel
                    },
                )
                AnimatedContent(
                    targetState = state,
                    transitionSpec = {
                        DawnMotionTokens.cardTabTransform(reducedMotion).using(
                            SizeTransform { _, _ -> DawnMotionTokens.cardSizeSpec(reducedMotion) },
                        )
                    },
                    label = "qidiStepContent",
                ) { bodyState ->
                    when (bodyState) {
                        StepState.IDLE -> Unit
                        StepState.ACTIVE -> Column(modifier = Modifier.padding(top = 12.dp)) { content() }
                        StepState.COMPLETED -> Text(
                            text = summaryText,
                            color = scheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

private fun escapeJs(raw: String): String {
    return escapeJavaScriptSingleQuoted(raw)
}

private fun normalizeEndpointForLoad(raw: String?): String? {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isBlank()) return null
    val withScheme = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
        trimmed
    } else {
        "https://$trimmed"
    }
    val candidate = when {
        URLUtil.isNetworkUrl(withScheme) -> withScheme
        else -> URLUtil.guessUrl(withScheme)
    }
    if (!URLUtil.isNetworkUrl(candidate)) return null
    return candidate
}

private fun buildJwglxtFallbackUrl(raw: String?): String? {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isBlank()) return null
    return try {
        val uri = Uri.parse(trimmed)
        val host = uri.host.orEmpty()
        if (host.isBlank()) return null
        val scheme = uri.scheme ?: "https"
        val port = if (uri.port in 1..65535) ":${uri.port}" else ""
        "$scheme://$host$port/jwglxt"
    } catch (_: Exception) {
        null
    }
}

/**
 * WebView 容器
 *
 * 开启 JS、允许存储、启用 Cookie，注入基础登录辅助逻辑：
 * - 当检测到常见登录表单时，尝试自动填充用户名与密码并提交
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun WebViewBox(
    provider: SyncProviderType,
    modifier: Modifier = Modifier,
    onWebViewReady: (WebView) -> Unit,
    onDocumentInvalidated: (WebView) -> Unit,
    onWebViewReleased: (WebView) -> Unit,
    onPageStarted: (String) -> Unit = {},
    onPageTitle: (String) -> Unit,
    onPageFinished: (WebView, String) -> Unit = {_, _ -> },
    onPageError: (String) -> Unit = {}
) {
    var webViewGeneration by remember { mutableIntStateOf(0) }
    key(webViewGeneration) {
        AndroidView(
            modifier = modifier.padding(top = 8.dp),
            factory = { context ->
            val wv = WebView(context)
            wv.tag = {
                onWebViewReleased(wv)
                onPageError("网页脚本进程已重建")
                webViewGeneration++
            }
            val settings = wv.settings
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.setSupportZoom(true)
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            // 教务登录依赖页面 JavaScript，但不需要本地文件、content URI 或脚本弹窗能力。
            settings.allowFileAccess = false
            settings.setAllowContentAccess(false)
            settings.setAllowFileAccessFromFileURLs(false)
            settings.setAllowUniversalAccessFromFileURLs(false)
            settings.javaScriptCanOpenWindowsAutomatically = false
            settings.setSupportMultipleWindows(false)
            if (provider == SyncProviderType.ZF) {
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                settings.userAgentString = settings.userAgentString.replace("wv", "")
            }
            CookieManager.getInstance().setAcceptCookie(true)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.LOLLIPOP) {
                CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
            }
            wv.webChromeClient = WebChromeClient()
            wv.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: android.webkit.WebResourceRequest): Boolean {
                    if (view.tag != null && request.isForMainFrame) onDocumentInvalidated(view)
                    return false
                }

                override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                    super.doUpdateVisitedHistory(view, url, isReload)
                    if (view.tag != null && url == view.url) onDocumentInvalidated(view)
                }

                override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    if (view.tag != null) onPageStarted(url)
                }

                override fun onPageFinished(view: WebView, url: String) {
                    super.onPageFinished(view, url)
                    if (view.tag != null && view.url == url) {
                        onPageTitle(view.title ?: "")
                        onPageFinished(view, url)
                    }
                }

                override fun onReceivedError(
                    view: WebView,
                    request: android.webkit.WebResourceRequest,
                    error: android.webkit.WebResourceError
                ) {
                    super.onReceivedError(view, request, error)
                    if (view.tag != null && request.isForMainFrame && request.url.toString() == view.url) {
                        onDocumentInvalidated(view)
                        onPageError(error.description?.toString().orEmpty())
                    }
                }

                override fun onReceivedHttpError(
                    view: WebView,
                    request: android.webkit.WebResourceRequest,
                    errorResponse: android.webkit.WebResourceResponse
                ) {
                    super.onReceivedHttpError(view, request, errorResponse)
                    if (view.tag != null && request.isForMainFrame && request.url.toString() == view.url) {
                        onDocumentInvalidated(view)
                        onPageError("HTTP ${errorResponse.statusCode}")
                    }
                }

                override fun onRenderProcessGone(
                    view: WebView,
                    detail: android.webkit.RenderProcessGoneDetail
                ): Boolean {
                    return view.tag == null || resetWebViewAfterRendererLoss(view)
                }
            }
            onWebViewReady(wv)
            wv
            },
            onRelease = { view ->
                onWebViewReleased(view)
                if (view.tag != null) {
                    view.tag = null
                    view.destroy()
                }
            },
        )
    }
}

/**
 * 解析 evaluateJavascript 返回的字符串（去除引号与转义）
 */
private fun parseJsReturn(value: String?): String {
    return try {
        if (value == null || value == "null") ""
        else JSONTokener(value).nextValue().toString()
    } catch (_: Exception) {
        if (value == null) return ""
        var v = value
        if (v.startsWith("\"") && v.endsWith("\"")) {
            v = v.substring(1, v.length - 1)
            v = v.replace("\\n", "\n").replace("\\\"", "\"")
        }
        v
    }
}


/**
 * 起迪同步 ViewModel
 *
 * 负责：
 * - 读取已绑定的起迪凭据
 * - 将解析结果覆盖写入当前学期
 */
@HiltViewModel
class QidiSyncViewModel @Inject constructor(
    private val application: android.app.Application,
    private val credentialsRepository: CredentialsRepository,
    private val courseRepository: CourseRepository,
    private val importCommitRepository: ImportCommitRepository,
    private val scriptSyncRepository: ScriptSyncRepository,
    private val timetableProfileRepository: TimetableProfileRepository,
    private val semesterRepository: SemesterRepository,
    private val syncSourceBindingRepository: com.dawncourse.core.domain.repository.SyncSourceBindingRepository,
) : androidx.lifecycle.ViewModel() {
    /** 首次使用时捕获固定写入目标，切换课表后不改写新 Profile。 */
    private var capturedTarget: QidiSyncTarget? = null

    fun resetSyncTarget() {
        capturedTarget = null
    }

    /** 登录及导航脚本与 APK 版本绑定。 */
    suspend fun getScriptContent(scriptName: String, category: String = "js"): String =
        scriptSyncRepository.getScript(scriptName, category)

    /**
     * 读取起迪凭据
     */
    suspend fun loadQidiCredentials(): com.dawncourse.core.domain.model.SyncCredentials? {
        val target = resolveCapturedTargetOrNull() ?: return null
        val credentials = credentialsRepository.getCredentials(target.profileId) ?: return null
        captureBindingForTarget(target, credentials.provider) ?: return null
        return credentials
    }

    /**
     * 若当前绑定与 provider 一致，且尚未记录入口或入口不同，则更新入口。
     *
     * @return 是否发生更新
     */
    suspend fun updateEndpointIfNeeded(currentWebViewUrl: String, provider: SyncProviderType): Boolean {
        val target = resolveCapturedTargetOrNull() ?: return false
        val creds = credentialsRepository.getCredentials(target.profileId) ?: return false
        if (creds.provider != provider) return false
        captureBindingForTarget(target, provider) ?: return false
        if (!WebViewCredentialAutofillPolicy.canUpdateSavedEndpoint(creds.endpointUrl, currentWebViewUrl)) {
            return false
        }
        val normalized = normalizeEndpoint(currentWebViewUrl)
        if (normalized.isBlank()) return false
        if (creds.endpointUrl == normalized) return false
        credentialsRepository.saveCredentials(
            target.profileId,
            creds.copy(endpointUrl = normalized),
        )
        return true
    }

    /**
     * 规范化入口地址：
     * - 优先截断至 /jwglxt 根（若存在）
     * - 否则保留 scheme://host[:port]
     */
    private fun normalizeEndpoint(href: String): String {
        return try {
            val uri = java.net.URI(href)
            val base = "${uri.scheme}://${uri.host}" + (if (uri.port in 1..65535) ":${uri.port}" else "")
            val path = uri.path ?: ""
            if (path.contains("/jwglxt")) {
                val idx = path.indexOf("/jwglxt")
                base + path.substring(0, idx + "/jwglxt".length)
            } else {
                base
            }
        } catch (_: Exception) {
            ""
        }
    }

    /** 固定教务来源与目标，交由仓库给出本次可应用的真实差异。 */
    suspend fun previewSyncChanges(parsed: List<ParsedCourse>, provider: SyncProviderType): ImportChangePreview {
        val target = requireNotNull(requireCapturedBinding(provider)) { "原同步来源已失效" }
        val semester = requireNotNull(semesterRepository.getSemesterById(target.semesterId)
            ?.takeIf { it.profileId == target.profileId }) { "原目标学期已失效" }
        val binding = requireNotNull(target.sourceBindingId) { "原同步来源已失效" }
        require(parsed.isNotEmpty()) { "没有可提交的课程" }
        return importCommitRepository.previewChanges(
            ImportCommitRequest(
                destination = ImportDestination.OverwriteSemester(target.profileId, semester.id),
                semester = NewSemesterSpec(semester.name, semester.startDate, semester.weekCount),
                courses = parsed.map { it.toDomainCourse() },
                expectedSourceBindingId = binding,
            ),
            ImportApplyMode.REPLACE,
        ).getOrThrow()
    }

    suspend fun getCurrentSemesterId(): Long? = resolveCapturedTargetOrNull()?.semesterId

    suspend fun getCoursesBySemester(semesterId: Long): List<Course> =
        courseRepository.getCoursesBySemester(semesterId).first()

    /** 按用户看到的同一预览提交勾选的 ID。 */
    internal suspend fun commitSyncChanges(
        preview: ImportChangePreview,
        selected: Set<Int>,
        owner: QidiExtractionOwner,
    ): ImportChangeResult =
        importCommitRepository.commitChanges(preview, selected, isCurrent = { owner.isActive }).also { result ->
            if (result is ImportChangeResult.Committed) {
                saveLastImportBatch(application, result.batchId)
                broadcastImportChange(application)
            }
        }

    suspend fun undoSyncChanges(batchId: String): ImportChangeResult =
        importCommitRepository.undo(batchId).also { result ->
            if (result !is ImportChangeResult.Rejected) clearLastImportBatch(application, batchId)
            if (result is ImportChangeResult.Committed) broadcastImportChange(application)
        }

    /** 读取一次活动上下文并固定本次同步的 Profile/学期范围。 */
    private suspend fun resolveCapturedTarget(): QidiSyncTarget {
        capturedTarget?.let { return it }
        val context = timetableProfileRepository.getActiveContext()
            ?: throw IllegalStateException("未选择活动课表")
        val semester = context.semester ?: throw IllegalStateException("活动课表尚未选择学期")
        return QidiSyncTarget(context.profile.id, semester.id).also { capturedTarget = it }
    }

    /** 网络开始时捕获一次 binding；提交阶段不得重新创建，否则会放过已经失效的旧任务。 */
    private suspend fun captureBindingForTarget(
        target: QidiSyncTarget,
        provider: SyncProviderType,
    ): QidiSyncTarget? {
        if (target.sourceBindingId != null) {
            return target.takeIf { it.provider == provider }
        }
        val bindingId = syncSourceBindingRepository.ensureIfStillActive(
            profileId = target.profileId,
            semesterId = target.semesterId,
            provider = provider,
        ) ?: return null
        return target.copy(provider = provider, sourceBindingId = bindingId).also { capturedTarget = it }
    }

    /** 解析完成后只接受网络开始时冻结的 provider + binding。 */
    private suspend fun requireCapturedBinding(provider: SyncProviderType): QidiSyncTarget? =
        resolveCapturedTargetOrNull()?.takeIf {
            it.provider == provider && !it.sourceBindingId.isNullOrBlank()
        }

    /** 起迪与正方页面同步的不可变写入范围。 */
    private data class QidiSyncTarget(
        val profileId: Long,
        val semesterId: Long,
        val provider: SyncProviderType? = null,
        val sourceBindingId: String? = null,
    )

    /** 空 Profile 或读取选择失败时交给 UI 展示“尚未选择学期”，不让协程异常退出。 */
    private suspend fun resolveCapturedTargetOrNull(): QidiSyncTarget? = try {
        resolveCapturedTarget()
    } catch (cancellation: kotlinx.coroutines.CancellationException) {
        throw cancellation
    } catch (_: IllegalStateException) {
        null
    }
}
