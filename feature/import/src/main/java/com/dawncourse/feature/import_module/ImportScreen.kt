@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.dawncourse.feature.import_module

import android.annotation.SuppressLint
import android.net.Uri
import android.content.Intent
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewOutlineProvider
import android.view.inputmethod.InputMethodManager
import android.webkit.WebChromeClient
import android.webkit.WebBackForwardList
import android.webkit.WebHistoryItem
import android.webkit.WebSettings
import android.webkit.URLUtil
import android.webkit.WebResourceError
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.FilledIconButton
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalConfiguration
import java.util.Locale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.res.stringResource
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.dawncourse.core.domain.model.ImportDestination
import com.dawncourse.core.domain.model.ImportUndoPreview
import com.dawncourse.core.domain.model.ImportApplyMode
import com.dawncourse.core.domain.model.MAX_WEEKS
import com.dawncourse.core.domain.model.CourseCalendarPolicy
import com.dawncourse.core.domain.model.SchoolCatalogUrls
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.util.runSuspendCatching
import androidx.compose.runtime.*
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import com.dawncourse.feature.import_module.model.ParsedCourse
import com.dawncourse.feature.import_module.model.TimetableHtmlProvider
import com.dawncourse.feature.import_module.model.findTimetableTerms
import com.dawncourse.feature.import_module.catalog.SchoolCapturePolicy
import com.dawncourse.feature.import_module.catalog.schoolCaptureError
import com.dawncourse.feature.import_module.catalog.SchoolNavigation
import com.dawncourse.feature.import_module.catalog.SchoolCatalogImportException
import com.dawncourse.feature.import_module.catalog.SchoolScheduleCapture
import com.dawncourse.feature.import_module.catalog.ZhengfangReviewKind
import com.dawncourse.feature.import_module.engine.WebViewEduFingerprintProbe
import com.dawncourse.feature.import_module.engine.SmartTimetableCapture
import com.dawncourse.core.ui.components.BatchGenerateTimeDialog
import com.dawncourse.core.ui.components.DawnDatePickerDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import org.json.JSONTokener
import java.time.format.DateTimeFormatter
import java.time.ZoneId
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.dawncourse.core.ui.components.DawnActionDialog
import com.dawncourse.core.ui.components.DawnInlineBanner
import com.dawncourse.core.ui.feedback.DawnConfirmDialog
import com.dawncourse.core.ui.feedback.DawnErrorDetailSheet
import com.dawncourse.core.ui.feedback.DawnFeedbackAction
import com.dawncourse.core.ui.feedback.FeedbackKind
import com.dawncourse.core.ui.feedback.LocalDawnFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import com.dawncourse.core.ui.components.DawnEasedBottomBar
import com.dawncourse.core.ui.components.DawnSectionCard
import com.dawncourse.core.ui.components.DawnUnfold
import com.dawncourse.core.ui.components.dawnModalDismissGesture
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.DawnStatusPill
import com.dawncourse.core.ui.theme.LocalAppSettings
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.dawnCardBorder
import com.dawncourse.core.ui.theme.pressScale
import com.dawncourse.core.ui.theme.rememberDawnSurfacePalette
import com.dawncourse.core.ui.theme.rememberDawnSettingsSurfacePalette
import com.dawncourse.core.ui.theme.tabularNumbers

/**
 * 导入功能主屏幕
 *
 * 管理导入流程的三个核心步骤：
 * 1. [ImportStep.Input]: 首页选择导入方式（支持网页抓取或 ICS 文件导入）
 * 2. [ImportStep.WebView]: 内置浏览器步骤，用于登录教务系统并执行抓取脚本
 * 3. [ImportStep.Review]: 数据预览与确认步骤，允许用户在入库前修改学期设置和课程信息
 *
 * @param onImportSuccess 导入成功后的回调函数，通常用于导航回主页
 * @param viewModel [ImportViewModel] 实例，由 Hilt 注入
 * @param onOrdinaryDocument 处理通用文件选择结果。挂起识别后须先检查页面是否仍拥有这次选择；
 * 返回 true 表示 App 已接管或页面已失去选择权，无需继续普通课程解析。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportScreen(
    onImportSuccess: () -> Unit,
    targetProfileId: Long? = null,
    viewModel: ImportViewModel = hiltViewModel(),
    sharedInput: Intent? = null,
    onSharedInputConsumed: () -> Unit = {},
    qqGroup: String? = null,
    onOrdinaryDocument: (suspend (Uri, isCurrent: () -> Boolean) -> Boolean)? = null,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var qiangZhiDialogStep by remember { mutableStateOf<ImportStep?>(null) }
    var qiangZhiDialogOrigin by remember { mutableStateOf<ImportBrowserReadOrigin?>(null) }
    var qiangZhiBaseUrl by remember { mutableStateOf("") }
    var qiangZhiStudentId by remember { mutableStateOf("") }
    var qiangZhiPassword by remember { mutableStateOf("") }
    var schoolFileId by rememberSaveable { mutableStateOf<String?>(null) }
    var filePickerPending by rememberSaveable { mutableStateOf(false) }
    var ordinaryDocument by rememberSaveable { mutableStateOf<Uri?>(null) }
    val handleOrdinaryDocument by rememberUpdatedState(onOrdinaryDocument)
    val importLifecycle = LocalLifecycleOwner.current.lifecycle
    val context = LocalContext.current
    val resources by rememberUpdatedState(LocalResources.current)
    val feedback = LocalDawnFeedback.current
    val latestBatchId by viewModel.latestBatchId.collectAsStateWithLifecycle()
    val undoPreview by viewModel.undoPreview.collectAsStateWithLifecycle()
    var undoTarget by remember { mutableStateOf<ImportUndoTarget?>(null) }
    var undoConfirmedTarget by remember { mutableStateOf<ImportUndoTarget?>(null) }
    var undoPending by rememberSaveable { mutableStateOf(false) }

    fun requestUndo(step: ImportStep, expectedBatchId: String) {
        val live = viewModel.uiState.value
        if (live.step == step && !live.isLoading && !undoPending && viewModel.latestBatchId.value == expectedBatchId) {
            undoTarget = ImportUndoTarget(step, expectedBatchId)
            undoConfirmedTarget = null
        }
    }

    LaunchedEffect(undoTarget, latestBatchId, uiState.step) {
        val target = undoTarget ?: return@LaunchedEffect
        if (undoPending) return@LaunchedEffect
        if (latestBatchId != target.batchId || uiState.step != target.step) {
            undoTarget = null
            undoConfirmedTarget = null
            return@LaunchedEffect
        }
        val preview = viewModel.readUndoPreview(target.batchId)
        if (undoTarget != target || viewModel.latestBatchId.value != target.batchId ||
            viewModel.uiState.value.step != target.step
        ) return@LaunchedEffect
        if (preview == null) {
            undoTarget = null
            viewModel.updateResultText(resources.getString(R.string.import_hub_undo_unavailable))
        } else {
            undoConfirmedTarget = target.copy(preview = preview)
        }
    }
    LaunchedEffect(uiState.isLoading, undoPending) {
        if (undoPending && !viewModel.uiState.value.isLoading) {
            undoPending = false
            undoTarget = null
            undoConfirmedTarget = null
        }
    }
    undoConfirmedTarget?.let { target ->
        val preview = target.preview
        if (preview != null && target.step == uiState.step && (undoPending || target.batchId == latestBatchId)) {
            ImportUndoSheet(
                preview = preview,
                pending = undoPending,
                onDismiss = {
                    undoTarget = null
                    undoConfirmedTarget = null
                },
                onConfirm = { undoPending = viewModel.undoLastImport(preview, target.step) },
            )
        }
    }
    var browserActions by remember { mutableStateOf<ImportBrowserActions?>(null) }
    val fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (!filePickerPending) return@rememberLauncherForActivityResult
        val selected = schoolFileId
        schoolFileId = null
        filePickerPending = false
        if (uri != null && viewModel.uiState.value.step == ImportStep.Input) {
            when {
                selected != null -> viewModel.importSchoolFile(uri, selected)
                handleOrdinaryDocument == null -> viewModel.importLocalFile(uri)
                ordinaryDocument == null -> ordinaryDocument = uri
            }
        }
    }

    LaunchedEffect(ordinaryDocument, importLifecycle) {
        val uri = ordinaryDocument ?: return@LaunchedEffect
        // 文件选择器可能在恢复前返回结果。只在来源页恢复后识别，离开时取消在途检查。
        importLifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            fun isCurrent(): Boolean {
                val live = viewModel.uiState.value
                return ordinaryDocument == uri && importLifecycle.currentState == Lifecycle.State.RESUMED &&
                    live.step == ImportStep.Input && !live.isLoading && live.htmlFileTerm == null &&
                    !undoPending && undoTarget == null && qiangZhiDialogStep == null && !live.showWakeUpShareConsent
            }
            try {
                if (isCurrent() && handleOrdinaryDocument?.invoke(uri, ::isCurrent) != true && isCurrent()) {
                    viewModel.importLocalFile(uri)
                }
            } finally {
                if (ordinaryDocument == uri) ordinaryDocument = null
            }
        }
    }

    fun openFile(selectedSchoolId: String?) {
        val current = viewModel.uiState.value
        if (current.step != ImportStep.Input || current.isLoading || filePickerPending || ordinaryDocument != null) return
        schoolFileId = selectedSchoolId
        filePickerPending = true
        try {
            fileLauncher.launch(arrayOf("*/*"))
        } catch (_: android.content.ActivityNotFoundException) {
            filePickerPending = false
            schoolFileId = null
            viewModel.updateResultText(resources.getString(R.string.import_v2_file_picker_error))
        }
    }

    fun openQiangZhiDialog(step: ImportStep, defaultUrl: String) {
        val current = viewModel.uiState.value
        if (current.step != step || current.isLoading) return
        qiangZhiDialogOrigin = if (step == ImportStep.WebView) {
            browserActions?.captureReadOrigin?.invoke() ?: return
        } else null
        if (defaultUrl.isNotBlank()) qiangZhiBaseUrl = defaultUrl
        qiangZhiDialogStep = step
    }

    // 导入页面一进入就捕获目标；解析期间用户切换课表也不会重新定向本次提交。
    LaunchedEffect(targetProfileId) {
        viewModel.refreshImportSources()
        viewModel.beginImport(targetProfileId)
    }

    LaunchedEffect(sharedInput) {
        val input = sharedInput ?: return@LaunchedEffect
        @Suppress("DEPRECATION")
        val file = when (input.action) {
            Intent.ACTION_VIEW -> input.data
            Intent.ACTION_SEND -> input.getParcelableExtra<android.os.Parcelable>(Intent.EXTRA_STREAM) as? Uri
            else -> null
        }
        val text = if (input.action == Intent.ACTION_SEND) input.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() else null
        when {
            file != null -> viewModel.importLocalFile(file)
            !text.isNullOrBlank() -> viewModel.importSharedText(text)
            else -> viewModel.updateResultText(resources.getString(R.string.import_v2_share_empty))
        }
        onSharedInputConsumed()
    }

    if (uiState.showWakeUpShareConsent) {
        DawnActionDialog(
            onDismissRequest = viewModel::dismissWakeUpShareConsent,
            title = stringResource(R.string.import_v2_wakeup_consent_title),
            actions = { enabled ->
                TextButton(onClick = viewModel::dismissWakeUpShareConsent, enabled = enabled) {
                    Text(stringResource(R.string.import_v2_cancel))
                }
                Button(onClick = viewModel::confirmWakeUpShare, enabled = enabled) {
                    Text(stringResource(R.string.import_v2_wakeup_agree))
                }
            },
        ) {
            Text(stringResource(R.string.import_v2_wakeup_consent_body))
        }
    }

    uiState.pendingChanges?.takeIf { uiState.step == ImportStep.Review }?.let { preview ->
        val destination = preview.request.destination as? ImportDestination.OverwriteSemester
        val profile = uiState.profileTargets.firstOrNull { it.profileId == destination?.profileId }
        val semester = profile?.semesters?.firstOrNull { it.semesterId == destination?.semesterId }
        var replacementIds by remember(preview) { mutableStateOf<Set<Int>?>(null) }
        val applyChanges: (Set<Int>) -> Unit = { ids ->
            val current = viewModel.uiState.value
            if (current.step == ImportStep.Review && current.pendingChanges === preview) {
                viewModel.confirmImportChanges(ids)
            }
        }
        ImportChangesDialog(
            preview = preview,
            target = listOfNotNull(profile?.profileName, semester?.semesterName).joinToString(" · "),
            onDismiss = {
                if (viewModel.uiState.value.pendingChanges === preview) viewModel.dismissImportChanges()
            },
            onConfirm = { ids ->
                if (preview.mode == ImportApplyMode.REPLACE) replacementIds = ids.toSet()
                else applyChanges(ids)
            },
        )
        replacementIds?.let { ids ->
            DawnConfirmDialog(
                onDismissRequest = { replacementIds = null },
                title = stringResource(R.string.review_v2_replace_title),
                message = stringResource(R.string.import_feedback_replace_consequence, ids.size),
                onConfirm = { applyChanges(ids) },
                confirmText = stringResource(R.string.review_v2_replace),
                cancelText = stringResource(R.string.review_v2_return),
                destructive = true,
            )
        }
    }

    // 提交和撤销等待同一笔事务返回，避免从仍在写入的导入流程退出。
    BackHandler(enabled = (uiState.step == ImportStep.Review && uiState.isLoading) || undoPending) {}
    // 网页根页也消费返回。即使转场中 WebView 尚未创建，返回也留在导入流程。
    BackHandler(enabled = uiState.step == ImportStep.WebView) {
        if (viewModel.uiState.value.step == ImportStep.WebView) {
            val actions = browserActions
            if (actions != null) actions.back()
            else feedback?.showToast(resources.getString(R.string.import_browser_back_at_root))
        }
    }

    val apiDialogStep = qiangZhiDialogStep
    val apiDialogOrigin = qiangZhiDialogOrigin
    if (apiDialogStep == uiState.step &&
        (apiDialogStep != ImportStep.WebView || apiDialogOrigin?.isCurrent() == true)
    ) {
        QiangZhiApiImportDialog(
            baseUrl = qiangZhiBaseUrl,
            studentId = qiangZhiStudentId,
            password = qiangZhiPassword,
            onBaseUrlChange = { qiangZhiBaseUrl = it },
            onStudentIdChange = { qiangZhiStudentId = it },
            onPasswordChange = { qiangZhiPassword = it },
            onDismiss = { qiangZhiDialogStep = null },
            onConfirm = {
                val current = viewModel.uiState.value
                if (current.step != apiDialogStep || current.isLoading) return@QiangZhiApiImportDialog
                if (apiDialogStep == ImportStep.WebView && apiDialogOrigin?.isCurrent() != true) {
                    return@QiangZhiApiImportDialog
                }
                val fallbackBaseUrl = deriveQiangZhiBaseUrl(uiState.webUrl)
                val baseUrl = if (qiangZhiBaseUrl.isBlank()) fallbackBaseUrl else qiangZhiBaseUrl
                qiangZhiDialogStep = null
                if (baseUrl.isBlank() || qiangZhiStudentId.isBlank() || qiangZhiPassword.isBlank()) {
                    viewModel.updateResultText(resources.getString(R.string.import_v2_qiangzhi_missing_fields))
                    return@QiangZhiApiImportDialog
                }
                viewModel.runQiangZhiApiImport(
                    baseUrl = baseUrl,
                    studentId = qiangZhiStudentId,
                    password = qiangZhiPassword,
                    totalWeeks = uiState.weekCount,
                    browserOrigin = apiDialogOrigin,
                )
            }
        )
    }

    val reducedMotion = LocalReducedMotion.current
    val leftToRight = LocalLayoutDirection.current == LayoutDirection.Ltr
    val surfaces = rememberDawnSurfacePalette()
    val currentState = uiState
    val windowInfo = LocalWindowInfo.current
    val hostView = LocalView.current
    val keyboard = LocalSoftwareKeyboardController.current
    val onTopBarBack = {
        if (viewModel.uiState.value.step == ImportStep.Input) onImportSuccess()
        else viewModel.setStep(ImportStep.Input)
    }
    // 标题下拉在松手时复查步骤、前窗和键盘，保留原生弹窗、网页和输入法的返回顺序。
    fun canDismissFromTitle(state: ImportUiState): Boolean =
        state.step != ImportStep.WebView && !state.isLoading && !undoPending && !filePickerPending &&
            ordinaryDocument == null && undoTarget == null && qiangZhiDialogStep == null && state.pendingChanges == null &&
            !state.showWakeUpShareConsent

    val settingsPalette = rememberDawnSettingsSurfacePalette()
    val targetTopBarColor = if (currentState.step == ImportStep.Input) settingsPalette.page else surfaces.pageBackground
    val targetContainerColor = if (currentState.step == ImportStep.Review) surfaces.pageBackground else settingsPalette.page
    val topBarContainerColor by animateColorAsState(
        targetValue = targetTopBarColor,
        animationSpec = DawnMotionTokens.quickColorTween(reducedMotion),
        label = "importTopBarColor",
    )
    val scaffoldContainerColor by animateColorAsState(
        targetValue = targetContainerColor,
        animationSpec = DawnMotionTokens.quickColorTween(reducedMotion),
        label = "importContainerColor",
    )
    val currentUndoBatch = undoPreview?.takeIf { it.canUndo && it.batchId == latestBatchId }
    var lastUndoBatch by remember { mutableStateOf(currentUndoBatch) }
    if (currentUndoBatch != null) SideEffect { lastUndoBatch = currentUndoBatch }
    val showUndoAction = currentState.step == ImportStep.Input && currentUndoBatch != null

    Scaffold(
        topBar = {
            if (currentState.step != ImportStep.WebView) TopAppBar(
                expandedHeight = if (currentState.step == ImportStep.Input) 56.dp else TopAppBarDefaults.TopAppBarExpandedHeight,
                title = {
                    Box(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .dawnModalDismissGesture(enabled = canDismissFromTitle(currentState)) {
                                if (!windowInfo.isWindowFocused || !canDismissFromTitle(viewModel.uiState.value)) {
                                    return@dawnModalDismissGesture
                                }
                                val imeVisible = ViewCompat.getRootWindowInsets(hostView)
                                    ?.isVisible(WindowInsetsCompat.Type.ime()) == true
                                if (imeVisible) keyboard?.hide() else onTopBarBack()
                            },
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            text = stringResource(currentState.step.importTitle()),
                            modifier = Modifier.semantics { heading() },
                            fontWeight = FontWeight.SemiBold,
                            style = if (currentState.step == ImportStep.Input) MaterialTheme.typography.titleMedium
                            else MaterialTheme.typography.titleLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(
                        enabled = (currentState.step == ImportStep.Input && !undoPending) || !currentState.isLoading,
                        onClick = onTopBarBack,
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.import_v2_back))
                    }
                },
                actions = {
                    AnimatedVisibility(
                        visible = showUndoAction,
                        enter = fadeIn(DawnMotionTokens.quickFloatTween(reducedMotion)),
                        exit = fadeOut(DawnMotionTokens.quickFloatTween(reducedMotion)),
                    ) {
                        val batch = currentUndoBatch ?: lastUndoBatch
                        if (batch != null) {
                            ImportPillButton(
                                label = stringResource(R.string.import_hub_undo_short),
                                onClick = { if (showUndoAction) requestUndo(ImportStep.Input, batch.batchId) },
                                enabled = showUndoAction && !currentState.isLoading,
                                modifier = Modifier.padding(end = 12.dp),
                                color = settingsPalette.card,
                                contentColor = settingsPalette.onSurface,
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = topBarContainerColor,
                ),
            )
        },
        contentWindowInsets = if (currentState.step == ImportStep.WebView) WindowInsets(0, 0, 0, 0)
        else ScaffoldDefaults.contentWindowInsets,
        containerColor = scaffoldContainerColor,
    ) { padding ->
        AnimatedContent(
            targetState = currentState.step,
            modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding),
            transitionSpec = {
                DawnMotionTokens.cardStepTransform(
                    forward = (targetState.ordinal > initialState.ordinal) == leftToRight,
                    reducedMotion = reducedMotion,
                )
            },
            label = "importStepContent",
        ) { step ->
            val active = currentState.step == step
            val latestActive by rememberUpdatedState(active)
            // 退场只用该步骤最后一次活跃快照，来源清空时不会重建旧浏览器。
            var lastActiveState by remember { mutableStateOf(currentState) }
            if (active) SideEffect { lastActiveState = currentState }
            val uiState = if (active) currentState else lastActiveState
            val ownsStep = { latestActive && viewModel.uiState.value.step == step }
            Box(modifier = Modifier.fillMaxSize().importStepInteraction(active)) {
                when (step) {
                    ImportStep.Input -> SelectionStep(
                        viewModel = viewModel,
                        uiState = uiState,
                        active = active,
                        ownsStep = ownsStep,
                        qqGroup = qqGroup,
                        onOpenFile = ::openFile,
                        onOpenQiangZhiDialog = { openQiangZhiDialog(ImportStep.Input, it) },
                    )
                    ImportStep.WebView -> key(uiState.webSchoolAdapter?.id, uiState.genericWebProvider, uiState.smartWebImport) {
                        // 动画反转时，同一来源也必须获得新的浏览器实例和授权。
                        var visit by remember { mutableIntStateOf(0) }
                        var wasActive by remember { mutableStateOf(active) }
                        val currentVisit = visit + if (active && !wasActive) 1 else 0
                        val latestVisit by rememberUpdatedState(currentVisit)
                        SideEffect {
                            visit = currentVisit
                            wasActive = active
                        }
                        key(currentVisit) {
                            WebViewStep(
                                viewModel = viewModel,
                                uiState = uiState,
                                active = active,
                                reachedReview = currentState.step == ImportStep.Review && currentState.parsedCourses.isNotEmpty(),
                                ownsStep = { ownsStep() && latestVisit == currentVisit },
                                registerActions = { actions ->
                                    browserActions?.takeIf { it.session !== actions.session }?.let {
                                        viewModel.cancelBrowserImportRead(it.session)
                                    }
                                    browserActions = actions
                                    val unregister: () -> Unit = { if (browserActions === actions) browserActions = null }
                                    unregister
                                },
                                qqGroup = qqGroup,
                                onOpenQiangZhiDialog = { openQiangZhiDialog(ImportStep.WebView, it) },
                            )
                        }
                    }
                    ImportStep.Review -> {
                        // 退场动画反转时，新一轮导入也须获得自己的检查快照与视图状态。
                        var reviewVisit by remember { mutableIntStateOf(0) }
                        var wasReviewActive by remember { mutableStateOf(active) }
                        val currentVisit = reviewVisit + if (active && !wasReviewActive) 1 else 0
                        val latestVisit by rememberUpdatedState(currentVisit)
                        SideEffect {
                            reviewVisit = currentVisit
                            wasReviewActive = active
                        }
                        key(currentVisit) {
                            ReviewStep(
                                viewModel = viewModel,
                                uiState = uiState,
                                active = active,
                                ownsStep = { ownsStep() && latestVisit == currentVisit },
                                onDone = onImportSuccess,
                                onRequestUndo = undoPreview?.takeIf {
                                    it.canUndo && it.batchId == latestBatchId && it.batchId == uiState.committedBatchId
                                }?.let { preview -> { requestUndo(ImportStep.Review, preview.batchId) } },
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun ImportStep.importTitle(): Int = when (this) {
    ImportStep.Input -> R.string.import_v2_title
    ImportStep.WebView -> R.string.import_v2_web_title
    ImportStep.Review -> R.string.import_v2_review_title
}

/** 过渡中的旧步骤退出触摸与无障碍导航，操作回调另核对当前步骤。 */
private fun Modifier.importStepInteraction(active: Boolean): Modifier = if (active) this else {
    semantics { hideFromAccessibility() }.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }
}


@Composable
private fun ParsedCourseList(
    courses: List<ParsedCourse>,
    onDelete: (Int) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.import_v2_course_details),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 16.dp)
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(end = 8.dp)
            ) {
                Text(
                    text = stringResource(if (expanded) R.string.import_v2_collapse else R.string.import_v2_show_all),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Icon(
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }

        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column {
                // 始终显示前 3 项
                courses.take(3).forEachIndexed { index, course ->
                    ParsedCourseItem(course = course, onDelete = { onDelete(index) })
                    if (index < courses.size - 1 && index < 2) {
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp), thickness = 0.5.dp)
                    }
                }

                // 展开后显示剩余项
                if (courses.size > 3) {
                    DawnUnfold(expanded = expanded) {
                        Column {
                            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp), thickness = 0.5.dp)
                            courses.drop(3).forEachIndexed { index, course ->
                                // index 从 0 开始，所以实际索引是 index + 3
                                ParsedCourseItem(course = course, onDelete = { onDelete(index + 3) })
                                if (index < courses.size - 3 - 1) {
                                    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp), thickness = 0.5.dp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ParsedCourseItem(
    course: ParsedCourse,
    onDelete: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = course.name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(2.dp))
            val locationText = if (course.location.isNotBlank() && course.teacher.isNotBlank()) {
                "${course.location} | ${course.teacher}"
            } else {
                "${course.location}${course.teacher}"
            }
            if (locationText.isNotBlank()) {
                Text(
                    text = locationText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = stringResource(
                    R.string.import_v2_course_span_format,
                    course.startWeek,
                    course.endWeek,
                    course.startSection,
                    course.endSection,
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
        IconButton(onClick = onDelete) {
            Icon(
                Icons.Default.Delete,
                contentDescription = stringResource(R.string.import_v2_delete_course),
                tint = MaterialTheme.colorScheme.error.copy(alpha = 0.6f),
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

/**
 * 强智 API 导入弹窗
 *
 * 提供教务系统地址、学号、密码输入，用于通过强智 API 拉取课表。
 */
@Composable
private fun QiangZhiApiImportDialog(
    baseUrl: String,
    studentId: String,
    password: String,
    onBaseUrlChange: (String) -> Unit,
    onStudentIdChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    DawnActionDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.import_v2_qiangzhi_title),
        actions = { enabled ->
            TextButton(onClick = onDismiss, enabled = enabled) { Text(stringResource(R.string.import_v2_cancel)) }
            Button(onClick = onConfirm, enabled = enabled) { Text(stringResource(R.string.import_v2_start)) }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                value = baseUrl,
                onValueChange = onBaseUrlChange,
                label = { Text(stringResource(R.string.import_v2_qiangzhi_url)) },
                placeholder = { Text(stringResource(R.string.import_v2_qiangzhi_url_example)) },
                shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = studentId,
                onValueChange = onStudentIdChange,
                label = { Text(stringResource(R.string.import_v2_student_id)) },
                placeholder = { Text(stringResource(R.string.import_v2_student_id_hint)) },
                shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = password,
                onValueChange = onPasswordChange,
                label = { Text(stringResource(R.string.import_v2_password)) },
                placeholder = { Text(stringResource(R.string.import_v2_password_hint)) },
                shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = stringResource(R.string.import_v2_qiangzhi_privacy),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * 步骤一：选择导入方式
 *
 * 提供三种入口：
 * 1. 网页导入：跳转到 WebViewStep
 * 2. 强智 API 导入：使用学号密码拉取课表
 * 3. 文件导入：调用系统文件选择器读取 .ics 文件
 */
/** 记录等待前一个弹层销毁后再打开的目标弹层。 */
private enum class SelectionSheetTarget { Directory, GenericWeb }

@Composable
private fun SelectionStep(
    viewModel: ImportViewModel,
    uiState: ImportUiState,
    active: Boolean,
    ownsStep: () -> Boolean,
    qqGroup: String?,
    onOpenFile: (String?) -> Unit,
    onOpenQiangZhiDialog: (String) -> Unit,
) {
    var showImportSupport by remember { mutableStateOf(false) }
    var showDirectory by remember { mutableStateOf(false) }
    var showGenericWeb by remember { mutableStateOf(false) }
    var pendingSheet by remember { mutableStateOf<SelectionSheetTarget?>(null) }
    var showWakeUp by remember { mutableStateOf(false) }
    val reducedMotion = LocalReducedMotion.current
    val enabled = active && !uiState.isLoading
    val canSelect = { ownsStep() && !viewModel.uiState.value.isLoading }

    LaunchedEffect(active, uiState.reopenSchoolDirectory) {
        if (active && uiState.reopenSchoolDirectory && ownsStep()) {
            pendingSheet = SelectionSheetTarget.Directory
            viewModel.consumeSchoolDirectoryReopen()
        }
    }

    // 两个原生 ModalBottomSheet 互切时延后挂载新弹层，避免同帧强拆旧窗口产生闪烁。
    LaunchedEffect(active, showDirectory, showGenericWeb, pendingSheet, reducedMotion) {
        if (!active) {
            pendingSheet = null
            return@LaunchedEffect
        }
        val target = pendingSheet ?: return@LaunchedEffect
        if (!showDirectory && !showGenericWeb) {
            if (!reducedMotion) delay(120L) else withFrameNanos {}
            if (pendingSheet == target) {
                pendingSheet = null
                when (target) {
                    SelectionSheetTarget.Directory -> showDirectory = true
                    SelectionSheetTarget.GenericWeb -> showGenericWeb = true
                }
            }
        }
    }

    uiState.htmlFileTerm?.takeIf { active }?.let { term ->
        var provider by remember(term, uiState.htmlFileProvider) { mutableStateOf(uiState.htmlFileProvider) }
        DawnActionDialog(
            onDismissRequest = { if (ownsStep()) viewModel.dismissHtmlFile() },
            title = stringResource(R.string.import_v2_file_title),
            actions = { available ->
                TextButton(
                    onClick = { if (ownsStep()) viewModel.dismissHtmlFile() },
                    enabled = available,
                ) { Text(stringResource(R.string.import_v2_cancel)) }
                Button(
                    enabled = available && provider != null,
                    onClick = { if (ownsStep()) provider?.let(viewModel::confirmHtmlFile) },
                ) { Text(stringResource(R.string.import_v2_preview_courses)) }
            },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                uiState.htmlFileSchoolLabel?.let { Text(it) }
                Text(stringResource(R.string.import_v2_file_term, term))
                if (uiState.htmlFileProvider == null) Text(stringResource(R.string.import_v2_file_provider))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TimetableHtmlProvider.entries.forEach { option ->
                        FilterChip(
                            selected = provider == option,
                            onClick = { provider = option },
                            enabled = !uiState.htmlFileProviderLocked || provider == option,
                            label = { Text(option.label) },
                        )
                    }
                }
            }
        }
    }
    if (active && showImportSupport) {
        ImportSupportDialog(qqGroup, onDismiss = { showImportSupport = false })
    }
    if (active && showDirectory) {
        SchoolDirectoryDialog(
            state = uiState,
            onDismiss = {
                pendingSheet = null
                showDirectory = false
            },
            onGenericWeb = {
                showDirectory = false
                pendingSheet = SelectionSheetTarget.GenericWeb
            },
            onRefresh = { if (canSelect()) viewModel.loadSchoolDirectory(refresh = true) },
            onOpen = { id ->
                pendingSheet = null
                showDirectory = false
                if (canSelect()) viewModel.openSchool(id, isCurrent = canSelect)
            },
            onFile = { id ->
                pendingSheet = null
                showDirectory = false
                onOpenFile(id)
            },
            onGenericFile = {
                pendingSheet = null
                showDirectory = false
                onOpenFile(null)
            },
        )
    }
    if (active && showGenericWeb) {
        GenericTimetableDialog(
            onDismiss = {
                showGenericWeb = false
                pendingSheet = SelectionSheetTarget.Directory
            },
            onChoose = { provider ->
                pendingSheet = null
                showGenericWeb = false
                if (canSelect()) viewModel.openGenericTimetable(provider)
            },
            onSmart = {
                pendingSheet = null
                showGenericWeb = false
                if (canSelect()) viewModel.openSmartTimetable()
            },
        )
    }
    if (active && showWakeUp) {
        var text by remember { mutableStateOf("") }
        DawnActionDialog(
            onDismissRequest = { showWakeUp = false },
            title = stringResource(R.string.import_v2_wakeup_title),
            actions = { available ->
                TextButton(onClick = { showWakeUp = false }, enabled = available) {
                    Text(stringResource(R.string.import_v2_cancel))
                }
                Button(
                    enabled = available && text.isNotBlank(),
                    onClick = {
                        showWakeUp = false
                        if (canSelect()) viewModel.importWakeUpText(text)
                    },
                ) { Text(stringResource(R.string.import_v2_preview_courses)) }
            },
        ) {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.take(16_384) },
                label = { Text(stringResource(R.string.import_v2_wakeup_paste)) },
                supportingText = { Text(stringResource(R.string.import_v2_wakeup_network)) },
                minLines = 2,
                shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier.widthIn(max = 632.dp).fillMaxSize()
                .verticalScroll(rememberScrollState()).navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.import_v2_choose_method),
                style = MaterialTheme.typography.headlineSmall,
                color = rememberDawnSettingsSurfacePalette().onSurface,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.import_v2_choose_description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            ImportHubGroup {
                ImportHubOption(
                    title = stringResource(R.string.import_v2_school_title),
                    description = stringResource(R.string.import_v2_school_desc),
                    icon = Icons.Outlined.Language,
                    enabled = enabled,
                    recommended = true,
                    onClick = {
                        if (canSelect()) {
                            viewModel.loadSchoolDirectory()
                            showDirectory = true
                        }
                    },
                )
            }
            Text(
                text = stringResource(R.string.import_hub_other_methods),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp, top = 6.dp).semantics { heading() },
            )
            ImportHubGroup {
                ImportHubOption(
                    title = stringResource(R.string.import_v2_local_title),
                    description = stringResource(R.string.import_v2_local_desc),
                    icon = Icons.Outlined.Description,
                    enabled = enabled,
                    onClick = { if (canSelect()) onOpenFile(null) },
                )
                ImportGroupDivider(start = 62.dp)
                ImportHubOption(
                    title = stringResource(R.string.import_v2_wakeup_method),
                    description = stringResource(R.string.import_v2_wakeup_paste),
                    icon = Icons.Outlined.Share,
                    enabled = enabled,
                    onClick = { if (canSelect()) showWakeUp = true },
                )
                ImportGroupDivider(start = 62.dp)
                ImportHubOption(
                    title = stringResource(R.string.import_v2_qiangzhi_title),
                    description = stringResource(R.string.import_v2_qiangzhi_desc),
                    icon = Icons.Outlined.Security,
                    enabled = enabled,
                    onClick = { if (canSelect()) onOpenQiangZhiDialog(deriveQiangZhiBaseUrl(uiState.webUrl)) },
                )
            }
            val showLoadingCard = rememberDebouncedLoading(uiState.isLoading)
            ImportVisibility(visible = showLoadingCard) {
                DawnSectionCard {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text(stringResource(R.string.import_v2_parsing))
                    }
                }
            }
            ImportResultVisibility(uiState.resultText) { message ->
                Column {
                    ImportResultBanner(message)
                    TextButton(onClick = { if (canSelect()) showImportSupport = true }, enabled = canSelect()) {
                        Text(stringResource(R.string.import_support_qq))
                    }
                }
            }
        }
    }
}

/** 延迟显示加载态并保证最短驻留时长，避免快速计算或请求造成闪烁。 */
@Composable
private fun rememberDebouncedLoading(
    loading: Boolean,
    delayMillis: Long = 150L,
    minDisplayMillis: Long = 400L,
): Boolean {
    var visible by remember { mutableStateOf(false) }
    var shownAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(loading) {
        if (loading) {
            if (!visible) {
                delay(delayMillis)
                shownAt = android.os.SystemClock.elapsedRealtime()
                visible = true
            }
        } else if (visible) {
            val remaining = minDisplayMillis - (android.os.SystemClock.elapsedRealtime() - shownAt)
            if (remaining > 0L) delay(remaining)
            visible = false
        }
    }
    return visible
}

/** 设置减弱动效时，条件信息只作短淡入淡出。 */
@Composable
private fun ImportVisibility(visible: Boolean, content: @Composable () -> Unit) {
    val reducedMotion = LocalReducedMotion.current
    AnimatedVisibility(
        visible = visible,
        enter = DawnMotionTokens.cardExpandEnter(reducedMotion),
        exit = DawnMotionTokens.cardExpandExit(reducedMotion),
    ) { content() }
}

/** 文案清空时保留最后一次内容完成退场，业务状态仍由调用方读取。 */
@Composable
private fun ImportResultVisibility(message: String, content: @Composable (String) -> Unit) {
    var lastMessage by remember { mutableStateOf("") }
    if (message.isNotBlank()) SideEffect { lastMessage = message }
    ImportVisibility(visible = message.isNotBlank()) { content(message.ifBlank { lastMessage }) }
}

/** 用现有结果文案呈现持续回执，提交成功状态由保存结果决定。 */
@Composable
private fun ImportResultBanner(message: String, successful: Boolean = false) {
    val kind = when {
        message.contains("失败") || message.contains("不一致") -> FeedbackKind.ERROR
        successful -> FeedbackKind.SUCCESS
        else -> FeedbackKind.INFO
    }
    DawnInlineBanner(kind = kind, title = message)
}

private data class WebAddressObservation(
    val browser: WebView,
    val navigation: Any,
    val url: String,
)

/** 已发出的原生 Back。确认实际的历史下标前，标题栏仍显示旧入口。 */
private data class WebImportPendingBack(val fromIndex: Int, val targetEntry: ImportBrowserModeEntry)

private fun WebHistoryItem.importBrowserHistoryAddress() = ImportBrowserHistoryAddress(url, originalUrl)

/** 系统返回只操作当前网页步骤登记的实例。 */
private class ImportBrowserActions(
    val back: () -> Unit,
    val session: Any,
    val captureReadOrigin: () -> ImportBrowserReadOrigin?,
)

/** 在主线程核对网络读取发起时的主文档。会话标识仅用于取消本浏览器的读取。 */
internal class ImportBrowserReadOrigin(val session: Any, val isCurrent: () -> Boolean)

private data class ImportUndoTarget(
    val step: ImportStep, val batchId: String, val preview: ImportUndoPreview? = null,
)

private data class ImportBrowserDocument(val view: WebView, val epoch: Int, val url: String)

/** 已获准的原始 PC GET，仅供手机入口未打开时由用户主动恢复。 */
private data class ImportBrowserMobileFallback(val originalUrl: String, val document: ImportBrowserDocument)

internal enum class ImportDiagnosticRetry { Reload, Extract }

/** 加载失败只允许重载，同一有效文档才能再次提取。 */
internal fun importDiagnosticRetry(
    actionAllowed: Boolean,
    pageLoadFailed: Boolean,
    canReload: Boolean,
    canExtract: Boolean,
): ImportDiagnosticRetry? = when {
    !actionAllowed -> null
    pageLoadFailed -> ImportDiagnosticRetry.Reload.takeIf { canReload }
    else -> ImportDiagnosticRetry.Extract.takeIf { canExtract }
}

private class ImportBrowserModeRequest(
    val document: ImportBrowserDocument,
    val mode: ImportBrowserMode,
    val openSchedule: Boolean,
)


/** 探针必须仍属于同一浏览器、导航和触发窗口。 */
private data class WebImportHintRequest(
    val browser: WebView,
    val epoch: Int,
    val url: String,
    val token: Any,
)

/** 共用正方确认界面，回执仍交给各自入口的来源校验与预览。 */
private sealed interface PendingZhengfangReview {
    val contentTerm: String
    val reviewKind: ZhengfangReviewKind

    data class Generic(val capture: ZhengfangMobilePageCapture.Ready) : PendingZhengfangReview {
        override val contentTerm: String get() = capture.contentTerm
        override val reviewKind: ZhengfangReviewKind get() = requireNotNull(capture.reviewKind)
    }

    data class School(val capture: SchoolScheduleCapture, override val contentTerm: String) : PendingZhengfangReview {
        override val reviewKind: ZhengfangReviewKind get() = requireNotNull(capture.reviewKind)
    }
}

// 比较 WebView 的实际地址，保留原始 origin、path 和 query。
private fun isWebAddressFragmentChange(previous: String, next: String): Boolean =
    previous != next && previous.substringBefore('#') == next.substringBefore('#')

/**
 * 步骤二：内置浏览器抓取
 *
 * 包含：
 * 1. URL 输入栏
 * 2. WebView 容器
 * 3. 底部操作栏（刷新、一键提取）
 */
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
private fun WebViewStep(
    viewModel: ImportViewModel,
    uiState: ImportUiState,
    active: Boolean,
    reachedReview: Boolean,
    ownsStep: () -> Boolean,
    registerActions: (ImportBrowserActions) -> (() -> Unit),
    onOpenQiangZhiDialog: (String) -> Unit,
    qqGroup: String?,
) {
    val schoolAdapter = uiState.webSchoolAdapter
    val genericProvider = uiState.genericWebProvider
    val smart = uiState.smartWebImport
    val latestOwnsStep by rememberUpdatedState(ownsStep)
    var disposed by remember { mutableStateOf(false) }
    var exiting by remember { mutableStateOf(false) }
    fun ownsBrowser(): Boolean {
        val live = viewModel.uiState.value
        return !disposed && !exiting && latestOwnsStep() && live.webSchoolAdapter == schoolAdapter &&
            live.genericWebProvider == genericProvider && live.smartWebImport == smart
    }
    DisposableEffect(Unit) { onDispose { disposed = true } }

    // 直接进入 WebView 步骤的旧调用也先明确选择通用脚本。
    if (uiState.needsGenericTimetableChoice()) {
        if (active && ownsBrowser()) {
            GenericTimetableDialog(
                onDismiss = { if (ownsBrowser()) viewModel.setStep(ImportStep.Input) },
                onChoose = { if (ownsBrowser()) viewModel.openGenericTimetable(it) },
                onSmart = guardedSmartAction(ownsBrowser = ::ownsBrowser, onSmart = viewModel::openSmartTimetable),
            )
        }
        return
    }
    val context = LocalContext.current
    val resources by rememberUpdatedState(LocalResources.current)
    val focusManager = LocalFocusManager.current
    val feedback = LocalDawnFeedback.current
    val keyboard = LocalSoftwareKeyboardController.current
    val hostView = LocalView.current
    val browserScope = rememberCoroutineScope()
    var webView: WebView? by remember { mutableStateOf(null) }
    var webViewGeneration by remember { mutableIntStateOf(0) }
    var browserAddress by remember { mutableStateOf(uiState.webUrl) }
    var addressDraft by remember { mutableStateOf<TextFieldValue?>(null) }
    var pageLoading by remember { mutableStateOf(false) }
    var pendingBack by remember { mutableStateOf<WebImportPendingBack?>(null) }
    val pageBusy by remember { derivedStateOf { pageLoading || pendingBack != null } }
    var requestedMode by remember { mutableStateOf<ImportBrowserModeRequest?>(null) }
    var modeProbeJob by remember { mutableStateOf<Job?>(null) }
    var zhengfangEntryOrigin by remember { mutableStateOf<String?>(null) }
    // 手机入口回落到桌面时保留本次页面，下一次主动导航才重新允许自动尝试。
    var allowAutomaticMobileEntry by remember { mutableStateOf(true) }
    var mobileFallback by remember { mutableStateOf<ImportBrowserMobileFallback?>(null) }
    var legacyMobileAttempt by remember { mutableStateOf(false) }
    var legacyMobileRecovery by remember { mutableStateOf(false) }
    val legacyMobileUnavailable by rememberUpdatedState(stringResource(R.string.import_zhengfang_v9_mobile_details_unavailable))
    val legacyMobileBlank by rememberUpdatedState(stringResource(R.string.import_zhengfang_v9_mobile_details_blank))
    val legacyMobileInstructions by rememberUpdatedState(stringResource(R.string.import_zhengfang_v9_mobile_details_instructions))
    val desktopEntryUnavailable by rememberUpdatedState(stringResource(R.string.import_zhengfang_v9_entry_unavailable))
    var modeReload by remember { mutableStateOf<ImportBrowserModeReload?>(null) }
    val isLoading by remember { derivedStateOf { pageBusy || requestedMode != null || modeReload != null } }
    var webProgress by remember { mutableIntStateOf(0) }
    val modePreferences = remember(context) {
        ImportBrowserModePreferences(context.getSharedPreferences("import_browser_modes", android.content.Context.MODE_PRIVATE))
    }
    val schoolId = schoolAdapter?.schoolId
    var modeEntry by remember { mutableStateOf(modePreferences.initialEntry(schoolId)) }
    val modeHistory = remember { ImportBrowserModeHistory() }
    var syncHistoryUserAgent by remember { mutableStateOf(false) }
    val browserMode = modeEntry.mode
    var showModePostRejection by remember { mutableStateOf(false) }
    var defaultUserAgent by remember { mutableStateOf("") }
    var showBrowserModeMenu by remember { mutableStateOf(false) }
    // 地址栏的提交证据独立于采集使用的 pageEpoch。
    var connectionNavigation by remember { mutableStateOf(Any()) }
    var committedAddress by remember { mutableStateOf<WebAddressObservation?>(null) }
    var finishedSecureAddress by remember { mutableStateOf<WebAddressObservation?>(null) }
    var pageLoadFailed by remember { mutableStateOf(false) }
    var diagnosticDocument by remember { mutableStateOf<ImportBrowserDocument?>(null) }
    var showImportSupport by remember { mutableStateOf(false) }
    var noTimetableFound by remember { mutableStateOf(false) }
    var dockCompact by remember { mutableStateOf(false) }
    var dockHidden by rememberSaveable { mutableStateOf(false) }
    val dockScroll = remember { ImportBrowserDockScroll() }
    val density = LocalDensity.current
    val collapseDistance by rememberUpdatedState(with(density) { 48.dp.toPx() })
    val expandDistance by rememberUpdatedState(with(density) { 24.dp.toPx() })
    var pageEpoch by remember { mutableIntStateOf(0) }
    var showGenericFallback by remember { mutableStateOf(false) }
    class ExtractionRequest(
        val document: ImportBrowserDocument,
        val queryModern: Boolean,
        val fromDiagnosticRetry: Boolean,
    )
    class ZhengfangReviewRequest(val document: ImportBrowserDocument, val review: PendingZhengfangReview)

    var requestedExtraction by remember { mutableStateOf<ExtractionRequest?>(null) }
    var pendingExtractionFocus by remember { mutableStateOf<ExtractionRequest?>(null) }
    var pendingZhengfangReview by remember { mutableStateOf<ZhengfangReviewRequest?>(null) }
    var capturingSchool by remember { mutableStateOf(false) }
    var captureToken by remember { mutableStateOf<Any?>(null) }
    var captureJob by remember { mutableStateOf<Job?>(null) }
    var recheckJob by remember { mutableStateOf<Job?>(null) }
    val browserSession = remember { Any() }
    fun currentDocument(document: ImportBrowserDocument): Boolean =
        ownsBrowser() && document.view === webView && document.epoch == pageEpoch &&
            document.view.url == document.url && !pageLoadFailed

    // 固定排查文案也可用于失败的导航，但该身份不能授权读取网页内容。
    fun currentDiagnostic(document: ImportBrowserDocument): Boolean =
        ownsBrowser() && document.view === webView && document.epoch == pageEpoch &&
            (document.view.url ?: browserAddress) == document.url

    fun dismissExtraction(request: ExtractionRequest) {
        if (requestedExtraction !== request) return
        requestedExtraction = null
        // 诊断重试保留底层窗口和原按钮，由系统恢复该窗口的焦点。
        if (!request.fromDiagnosticRetry && currentDocument(request.document) && !dockHidden) {
            pendingExtractionFocus = request
        }
    }

    fun captureReadOrigin(): ImportBrowserReadOrigin? {
        val browser = webView ?: return null
        val document = ImportBrowserDocument(browser, pageEpoch, browser.url ?: return null)
        if (!currentDocument(document)) return null
        return ImportBrowserReadOrigin(browserSession) { currentDocument(document) }
    }

    fun clearModeRequest() {
        requestedMode = null
        modeProbeJob?.cancel()
        modeProbeJob = null
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val hintSession = remember { WebImportHintSession() }
    var pageHint by remember { mutableStateOf<WebImportPageHint?>(null) }
    var timetableDetected by remember { mutableStateOf(false) }
    var hintRequest by remember { mutableStateOf<WebImportHintRequest?>(null) }
    var hintScript by remember { mutableStateOf<String?>(null) }

    fun clearPageHint() {
        hintSession.cancel()
        hintRequest = null
        pageHint = null
        timetableDetected = false
    }

    fun awaitHintNavigation(url: String? = null) {
        hintSession.awaitNavigation(url)
        pageLoadFailed = false
        clearPageHint()
    }

    fun requestHint(view: WebView, clear: Boolean = false) {
        if (!ownsBrowser() || view !== webView || pageLoadFailed || pendingBack != null || modeReload != null) return
        if (clear) clearPageHint()
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val url = view.url?.takeIf { URLUtil.isNetworkUrl(it) } ?: return
        val token = hintSession.newRequest() ?: return
        hintRequest = WebImportHintRequest(view, pageEpoch, url, token)
    }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    pendingExtractionFocus = null
                    clearPageHint()
                }
                Lifecycle.Event.ON_RESUME -> webView?.let { requestHint(it) }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            clearPageHint()
        }
    }

    LaunchedEffect(hintRequest, active) {
        val request = hintRequest ?: return@LaunchedEffect
        fun current() = active && ownsBrowser() && request.browser === webView &&
            request.epoch == pageEpoch && request.browser.url == request.url &&
            !pageLoadFailed && hintSession.isCurrent(request.token)
        try {
            if (!current()) return@LaunchedEffect
            val script = hintScript ?: withContext(Dispatchers.IO) {
                try {
                    context.assets.open(WebImportHintProbe.ASSET).bufferedReader().use {
                        WebImportHintProbe.script(it.readText())
                    }
                } catch (_: java.io.IOException) {
                    null
                }
            }?.also { hintScript = it }
            WebImportHintProbe.check(
                current = ::current,
                sample = { script?.let { evaluateWebViewHintScript(request.browser, it) } },
                show = { hint ->
                    pageHint = hint
                    // 只有探针明确发布 null 才表示命中课表，初始无结果不算命中。
                    timetableDetected = hint == null
                },
            )
        } finally {
            if (hintRequest === request) hintRequest = null
        }
    }

    fun clearConnectionIndicator() {
        connectionNavigation = Any()
        committedAddress = null
        finishedSecureAddress = null
    }

    fun verifiedAddress(view: WebView?): WebAddressObservation? {
        if (view == null || view !== webView || !ownsBrowser() || pageLoadFailed) return null
        val committed = committedAddress ?: return null
        return committed.takeIf {
            it.browser === view && it.navigation === connectionNavigation &&
                it == finishedSecureAddress && view.certificate != null
        }
    }

    fun resetConnectionForNavigation(view: WebView?, targetUrl: String, isRedirect: Boolean = false) {
        val previous = verifiedAddress(view)
        if (isRedirect || previous == null || view?.url != previous.url ||
            !isWebAddressFragmentChange(previous.url, targetUrl)
        ) {
            clearConnectionIndicator()
        }
    }

    fun adoptVerifiedFragment(view: WebView, url: String): Boolean {
        if (view.url != url) return false
        val previous = verifiedAddress(view) ?: return false
        if (!isWebAddressFragmentChange(previous.url, url)) return false
        val current = previous.copy(url = url)
        committedAddress = current
        finishedSecureAddress = current
        browserAddress = url
        return true
    }

    fun invalidatePage() {
        pageEpoch++
        mobileFallback = null
        viewModel.cancelBrowserImportRead(browserSession)
        clearModeRequest()
        dockScroll.reset()
        captureToken = null
        captureJob?.cancel()
        captureJob = null
        recheckJob?.cancel()
        recheckJob = null
        capturingSchool = false
        requestedExtraction = null
        pendingExtractionFocus = null
        pendingZhengfangReview = null
        diagnosticDocument = null
        showImportSupport = false
        noTimetableFound = false
    }

    fun invalidatePageKeepingMobileFallback(fallback: ImportBrowserMobileFallback?) {
        invalidatePage()
        if (fallback != null) {
            mobileFallback = fallback.copy(document = fallback.document.copy(epoch = pageEpoch))
        }
    }

    /** 捕获及后续应用结果都绑定真实浏览器、导航代数和本轮提取。 */
    fun launchBrowserCapture(current: WebView, work: suspend (isCurrent: () -> Boolean) -> Unit) {
        val startUrl = current.url ?: return
        val epoch = pageEpoch
        val token = Any()
        captureToken = token
        capturingSchool = true
        fun isCurrent() = ownsBrowser() && captureToken === token &&
            webView === current && pageEpoch == epoch && current.url == startUrl && !pageLoadFailed
        val job = browserScope.launch(start = CoroutineStart.LAZY) {
            try {
                if (isCurrent()) work(::isCurrent)
            } finally {
                if (captureToken === token) {
                    captureJob = null
                    capturingSchool = false
                }
            }
        }
        captureJob = job
        job.start()
    }

    /** ViewModel 提交预览前的重读也由网页持有，换页时取消旧文档上的 JS 等待。 */
    suspend fun recheckBrowserCapture(isCurrent: () -> Boolean, check: suspend () -> Boolean): Boolean = coroutineScope {
        if (!isCurrent()) return@coroutineScope false
        val job = async(start = CoroutineStart.LAZY) { runSuspendCatching { check() }.getOrDefault(false) }
        recheckJob = job
        try {
            job.await() && isCurrent()
        } catch (cancellation: CancellationException) {
            currentCoroutineContext().ensureActive()
            if (isCurrent()) throw cancellation
            false
        } finally {
            if (recheckJob === job) recheckJob = null
        }
    }

    suspend fun readZhengfang(current: WebView, isCurrent: () -> Boolean, queryModern: Boolean = false) = captureGenericZhengfangPage(
        current, modeEntry.key, genericProvider == TimetableHtmlProvider.ZHENGFANG || smart, isCurrent,
        queryModern = queryModern,
    )

    suspend fun recheckZhengfang(
        current: WebView,
        capture: ZhengfangMobilePageCapture.Ready,
        isCurrent: () -> Boolean,
    ): Boolean = recheckBrowserCapture(isCurrent) {
        if (capture.queriedModern) matchesZhengfangModernSnapshot(current, capture.contentTerm, capture.revision, isCurrent)
        else readZhengfang(current, isCurrent) == capture
    }

    suspend fun previewZhengfang(
        current: WebView,
        capture: ZhengfangMobilePageCapture.Ready,
        isCurrent: () -> Boolean,
    ) {
        viewModel.parseZhengfangMobileTimetable(capture, isCurrent) { recheckZhengfang(current, capture, isCurrent) }
    }

    suspend fun recheckSchoolSchedule(
        current: WebView,
        capture: SchoolScheduleCapture,
        confirmedTerm: String,
        isCurrent: () -> Boolean,
    ): Boolean = recheckBrowserCapture(isCurrent) {
        if (capture.queriedModern) {
            val revision = capture.revision ?: return@recheckBrowserCapture false
            matchesZhengfangModernSnapshot(current, confirmedTerm, revision, isCurrent)
        } else captureSchoolSchedule(
            current, capture.adapter, semesterConfirmed = true, confirmedTerm = confirmedTerm, sameNavigation = isCurrent,
            staticParser = capture.staticParser,
        ).getOrNull()?.let(capture::matchesVisibleResult) == true
    }

    suspend fun previewSchoolSchedule(
        current: WebView,
        capture: SchoolScheduleCapture,
        confirmedTerm: String,
        isCurrent: () -> Boolean,
    ) {
        viewModel.parseSelectedSchool(capture, confirmedTerm, isCurrent) {
            if (capture.requiresVisibleRecheck) recheckSchoolSchedule(current, capture, confirmedTerm, isCurrent)
            else isCurrent()
        }
    }

    /** 离开当前文档时同步清理旧页的临时导航状态及专用提示。 */
    fun clearLegacyMobileNavigation() {
        legacyMobileAttempt = false
        legacyMobileRecovery = false
        val message = viewModel.uiState.value.resultText
        if (ownsBrowser() &&
            (message == legacyMobileUnavailable || message == legacyMobileBlank || message == legacyMobileInstructions)
        ) {
            viewModel.updateResultText("")
        }
    }

    /** 显式导航可取消未完成的切档。POST 被拒绝时仍保留已显示的主文档。 */
    fun cancelBrowserModeChange(browser: WebView, stopReload: Boolean = true) {
        clearModeRequest()
        zhengfangEntryOrigin = null
        if (modeReload == null) return
        modeReload = null
        if (stopReload) browser.stopLoading()
        browser.settings.userAgentString = modeEntry.mode.userAgent(defaultUserAgent)
        pageLoading = false
    }

    fun historyModeEntry(history: WebBackForwardList, index: Int): ImportBrowserModeEntry? =
        history.getItemAtIndex(index)?.let { modeHistory.entryAt(index, it.importBrowserHistoryAddress()) }
            ?.let(modePreferences::restore)

    fun syncBrowserUserAgentWhenIdle(browser: WebView) {
        if (!syncHistoryUserAgent || pendingBack != null || modeReload != null || browser.progress != 100) return
        syncHistoryUserAgent = false
        val ua = modeEntry.mode.userAgent(defaultUserAgent)
        if (browser.settings.userAgentString != ua) browser.settings.userAgentString = ua
    }

    fun finishBrowserBack(browser: WebView, history: WebBackForwardList) {
        val back = pendingBack ?: return
        pendingBack = null
        if (schoolId != null) return
        val index = history.currentIndex
        if (index in 0 until back.fromIndex) {
            // 原生 Back 可能跳过条目。重定向后地址变化时使用已选中的历史槽位归属。
            modeEntry = historyModeEntry(history, index)
                ?: back.targetEntry.takeIf { index == back.fromIndex - 1 }
                ?: modePreferences.initialEntry(null)
            history.currentItem?.url?.let {
                browserAddress = it
                viewModel.updateWebUrl(it)
            }
        }
        // 拒绝重发表单时下标仍在原页，恢复原来的 UA。加载中的页面等到空闲才同步。
        syncHistoryUserAgent = true
        syncBrowserUserAgentWhenIdle(browser)
    }

    fun goBackInBrowser() {
        if (!ownsBrowser()) return
        if (showBrowserModeMenu) {
            showBrowserModeMenu = false
            return
        }
        if (addressDraft != null) {
            addressDraft = null
            focusManager.clearFocus()
            keyboard?.hide()
            return
        }
        val browser = webView
        if (ViewCompat.getRootWindowInsets(hostView)?.isVisible(WindowInsetsCompat.Type.ime()) == true) {
            context.getSystemService(InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(browser?.windowToken ?: hostView.windowToken, 0)
            return
        }
        requestedExtraction?.let {
            dismissExtraction(it)
            return
        }
        if (diagnosticDocument != null) {
            diagnosticDocument = null
            return
        }
        when (importBrowserBackAction(pendingBack != null) { browser?.canGoBack() == true }) {
            ImportBrowserBackAction.WAIT -> return
            ImportBrowserBackAction.ROOT_PROMPT -> {
                feedback?.showToast(resources.getString(R.string.import_browser_back_at_root))
                return
            }
            ImportBrowserBackAction.PAGE -> Unit
        }
        if (browser == null) return
        val history = browser.copyBackForwardList()
        val targetIndex = history.currentIndex - 1
        if (targetIndex < 0) return
        val target = history.getItemAtIndex(targetIndex) ?: return
        invalidatePage()
        clearPageHint()
        clearLegacyMobileNavigation()
        cancelBrowserModeChange(browser)
        showModePostRejection = false
        resetConnectionForNavigation(browser, target.url.orEmpty())
        val targetEntry = if (schoolId == null) {
            historyModeEntry(history, targetIndex) ?: modePreferences.initialEntry(null)
        } else modeEntry
        pendingBack = WebImportPendingBack(history.currentIndex, targetEntry)
        allowAutomaticMobileEntry = false
        syncHistoryUserAgent = false
        val ua = targetEntry.mode.userAgent(defaultUserAgent)
        if (browser.settings.userAgentString != ua) {
            if (browser.progress < 100) browser.stopLoading()
            browser.settings.userAgentString = ua
        }
        browser.goBack()
    }

    fun canExitBrowser(): Boolean {
        val live = viewModel.uiState.value
        return !exiting && (!live.isLoading || viewModel.isBrowserImportReading(browserSession) || captureJob?.isActive == true)
    }

    fun exitBrowser() {
        if (!ownsBrowser() || !canExitBrowser()) return
        val cancelledCapture = captureJob
        viewModel.cancelBrowserImportRead(browserSession)
        invalidatePage()
        clearPageHint()
        if (!viewModel.uiState.value.isLoading) {
            viewModel.setStep(ImportStep.Input)
            webView?.stopLoading()
        } else {
            // 等同一个浏览器任务取消完成，ViewModel 随后释放本轮解析状态。
            exiting = true
            webView?.stopLoading()
            browserScope.launch {
                cancelledCapture?.join()
                if (latestOwnsStep()) viewModel.setStep(ImportStep.Input)
                exiting = false
            }
        }
    }

    DisposableEffect(hostView, context, viewModel) {
        val unregister = registerActions(ImportBrowserActions(::goBackInBrowser, browserSession, ::captureReadOrigin))
        onDispose {
            viewModel.cancelBrowserImportRead(browserSession)
            unregister()
        }
    }

    // 退出动画不延长网页采集的有效期。
    LaunchedEffect(active) {
        if (!active) {
            browserScope.coroutineContext.cancelChildren()
            if (schoolAdapter?.requiredStaticParser != null) webView?.stopLoading()
            showBrowserModeMenu = false
        }
    }
    val noDataMessage = stringResource(R.string.import_v2_no_data)
    fun normalizeUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return null
        val cleaned = trimmed.trimStart { it == ';' || it == ' ' || it == '\u3000' }
        val guessed = URLUtil.guessUrl(cleaned)
        return if (URLUtil.isNetworkUrl(guessed)) guessed else null
    }

    LaunchedEffect(uiState.webUrl) {
        if (ownsBrowser() && uiState.webUrl.isNotBlank()) {
            val normalized = normalizeUrl(uiState.webUrl) ?: uiState.webUrl
            val browser = webView
            val displayed = verifiedAddress(browser)
            if (normalized != browserAddress && (displayed == null || displayed.url != browser?.url)) {
                browserAddress = normalized
            }
        }
    }

    fun normalizeHttpUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return null
        val withScheme = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "https://$trimmed"
        }
        val parsed = Uri.parse(withScheme)
        val scheme = parsed.scheme?.lowercase(Locale.ROOT).orEmpty()
        val host = parsed.host.orEmpty()
        return if ((scheme == "http" || scheme == "https") && host.isNotBlank()) withScheme else null
    }

    fun isSafeHttpUrl(url: String): Boolean {
        val parsed = Uri.parse(url)
        val scheme = parsed.scheme?.lowercase(Locale.ROOT).orEmpty()
        val host = parsed.host.orEmpty()
        return (scheme == "http" || scheme == "https") && host.isNotBlank()
    }

    fun isAllowedNavigation(url: String, mainFrame: Boolean = true): Boolean =
        schoolAdapter?.let { SchoolCapturePolicy.navigation(it, url, mainFrame) != SchoolNavigation.BLOCK }
            ?: isSafeHttpUrl(url)

    /** 地址栏与应用主动发起的重载共用当前浏览会话的入口校验。 */
    fun allowedHttpUrl(url: String?): String? = url?.takeIf(::isSafeHttpUrl)?.takeIf { isAllowedNavigation(it) }

    fun applyVisibleBrowserViewport(browser: WebView) {
        if (!ownsBrowser() || browser !== webView || pageLoadFailed || modeReload != null || pendingBack != null) return
        val url = allowedHttpUrl(browser.url) ?: return
        browser.evaluateJavascript(importBrowserViewportScript(url, modeEntry.mode), null)
    }

    // 无入口地址时只显示 Compose 输入。此状态属于当前浏览会话，网页跳转不会重建 WebView。
    var browserEntryUrl by remember { mutableStateOf(allowedHttpUrl(normalizeHttpUrl(uiState.webUrl))) }

    fun prepareMainFrameLoad(url: String) {
        pendingBack = null
        awaitHintNavigation(url)
        clearConnectionIndicator()
        invalidatePage()
        webProgress = 0
        pageLoading = true
    }

    fun markMobileEntryNavigation() {
        allowAutomaticMobileEntry = false
        zhengfangEntryOrigin = TAISHAN_ZHENGFANG_ORIGIN
    }

    fun openTaishanMobilePage(browser: WebView, target: String, legacy: Boolean) {
        clearLegacyMobileNavigation()
        legacyMobileAttempt = legacy
        markMobileEntryNavigation()
        modeReload = ImportBrowserModeReload(ImportBrowserMode.MOBILE)
        prepareMainFrameLoad(target)
        val ua = ImportBrowserMode.MOBILE.userAgent(defaultUserAgent)
        if (browser.settings.userAgentString != ua) browser.settings.userAgentString = ua
        if (legacy) viewModel.updateResultText(legacyMobileInstructions)
        browser.loadUrl(target)
    }

    fun allowsMobileControls() = allowsTaishanZhengfangMobileControls(
        schoolAdapter, modeEntry.key, genericProvider == TimetableHtmlProvider.ZHENGFANG || smart,
    )

    fun canQueryModernOn(url: String): Boolean =
        (schoolAdapter != null || genericProvider == TimetableHtmlProvider.ZHENGFANG || smart) &&
            allowsTaishanZhengfangModernQuery(schoolAdapter, modeEntry.key, url)

    val canQueryModern = canQueryModernOn(browserAddress)

    fun mobileModeEntry(
        mode: ImportBrowserMode,
        url: String,
        allowMobileEntry: Boolean = true,
    ): String? = importBrowserMobileModeEntry(
        mode, url, modeEntry.key, schoolAdapter, genericProvider == TimetableHtmlProvider.ZHENGFANG || smart, allowMobileEntry,
    )?.let(::allowedHttpUrl)

    fun automaticMobileModeEntry(url: String): String? =
        mobileModeEntry(modeEntry.mode, url, allowAutomaticMobileEntry)?.also { markMobileEntryNavigation() }

    fun rememberMobileFallback(browser: WebView, originalUrl: String?, target: String) {
        if (originalUrl != null && originalUrl != target) {
            mobileFallback = ImportBrowserMobileFallback(originalUrl, ImportBrowserDocument(browser, pageEpoch, target))
        }
    }

    fun currentMobileFallback(browser: WebView?) = mobileFallback?.takeIf {
        ownsBrowser() && browser != null && browser === webView && browser === it.document.view &&
            pageEpoch == it.document.epoch && pendingBack == null && requestedMode == null &&
            modeReload == null && modeEntry.mode == ImportBrowserMode.MOBILE
    }

    fun openOriginalDesktopEntry(fallback: ImportBrowserMobileFallback) {
        val browser = fallback.document.view
        if (!pageLoadFailed || isLoading || currentMobileFallback(browser) !== fallback) return
        val original = allowedHttpUrl(fallback.originalUrl) ?: return
        if (mobileModeEntry(modeEntry.mode, original) == null) return
        // 相同手机 URL 的迟到错误无法区分请求。只有当前错误提示的点击能消费原 GET。
        mobileFallback = null
        zhengfangEntryOrigin = null
        allowAutomaticMobileEntry = false
        clearLegacyMobileNavigation()
        viewModel.updateResultText("")
        prepareMainFrameLoad(original)
        browserAddress = original
        if (schoolAdapter == null) viewModel.updateWebUrl(original)
        browser.loadUrl(original)
    }

    fun setBrowserMode(mode: ImportBrowserMode, openSchedule: Boolean = false) {
        if (!ownsBrowser() || pendingBack != null || pageLoadFailed || modeReload != null || requestedMode != null) return
        showBrowserModeMenu = false
        val browser = webView
        // 历史返回可能在手机档位下打开固定桌面入口，此时再次选手机仍应恢复手机课表。
        if (mode == modeEntry.mode && !openSchedule &&
            browser?.url?.let { mobileModeEntry(mode, it) } == null
        ) {
            if (modeEntry.key == null) modeEntry = modePreferences.select(modeEntry, mode)
            return
        }
        clearLegacyMobileNavigation()
        showModePostRejection = false
        invalidatePage()
        clearPageHint()
        if (browser == null || !pageBusy && allowedHttpUrl(browser.url) == null) {
            modeEntry = modePreferences.select(modeEntry, mode)
            browser?.settings?.userAgentString = mode.userAgent(defaultUserAgent)
            return
        }
        val url = allowedHttpUrl(browser.url) ?: return
        requestedMode = ImportBrowserModeRequest(ImportBrowserDocument(browser, pageEpoch, url), mode, openSchedule)
    }

    // 当前文档完成加载后才读取快捷入口，重载同址也会取消原请求。
    LaunchedEffect(requestedMode, pageBusy, webProgress, active) {
        val request = requestedMode ?: return@LaunchedEffect
        val document = request.document
        val browser = document.view
        fun current() = requestedMode === request && currentDocument(document)
        if (!active || !current() || pageBusy || browser.progress != 100) return@LaunchedEffect
        val mode = request.mode
        val ua = mode.userAgent(defaultUserAgent)
        val reloadUrl = importBrowserModeReloadUrl(allowedHttpUrl(document.url), pageBusy, browser.progress)
        val explicit = request.openSchedule
        val entryReceipt = reloadUrl?.takeIf {
            mode == ImportBrowserMode.DESKTOP && allowsZhengfangV9Entry(schoolAdapter, modeEntry.key, it)
        }?.let {
            val probe = async(start = CoroutineStart.LAZY) { readZhengfangV9Entry(browser, it) }
            modeProbeJob = probe
            try {
                probe.await()
            } finally {
                if (modeProbeJob === probe) modeProbeJob = null
            }
        }
        if (!current() || pageBusy || browser.progress != 100) return@LaunchedEffect
        val desktopEntry = reloadUrl?.let { zhengfangV9DesktopEntry(it, entryReceipt, schoolAdapter) }
            ?.let(::allowedHttpUrl)
        // 泰山桌面个人课表是固定路径。手机档位经现有目录和路径校验回到新版手机课表。
        val mobileEntry = reloadUrl?.let { mobileModeEntry(mode, it) }
        val targetEntry = desktopEntry ?: mobileEntry
        requestedMode = null
        if (targetEntry != null) {
            if (mobileEntry != null) markMobileEntryNavigation()
            else zhengfangEntryOrigin = SchoolCatalogUrls.httpsOrigin(targetEntry)
            modeReload = ImportBrowserModeReload(mode)
            prepareMainFrameLoad(targetEntry)
            browser.settings.userAgentString = ua
            browser.loadUrl(targetEntry)
        } else if (explicit && (entryReceipt != "3" || browser.settings.userAgentString == ua)) {
            viewModel.updateResultText(desktopEntryUnavailable)
        } else if (browser.settings.userAgentString != ua && reloadUrl != null) {
            if (entryReceipt == "3") {
                zhengfangEntryOrigin = SchoolCatalogUrls.httpsOrigin(reloadUrl)
            }
            modeReload = ImportBrowserModeReload(mode)
            invalidatePage()
            clearPageHint()
            webProgress = 0
            // 原文档证书、提示和 UA 归属要等新主文档到来才更新。
            browser.settings.userAgentString = ua
            browser.reload()
        } else {
            modeEntry = modePreferences.select(modeEntry, mode)
            applyVisibleBrowserViewport(browser)
            requestHint(browser)
        }
    }

    fun loadUrlIfValid(raw: String) {
        if (!ownsBrowser()) return
        val safeUrl = allowedHttpUrl(normalizeHttpUrl(raw))
        if (safeUrl == null) {
            val error = if (schoolAdapter == null) R.string.import_browser_invalid_url else R.string.import_browser_school_https
            viewModel.updateResultText(resources.getString(error))
            feedback?.showToast(resources.getString(error), FeedbackKind.WARNING)
            return
        }
        focusManager.clearFocus()
        keyboard?.hide()
        viewModel.updateResultText("")
        val browser = webView
        if (browser == null && browserEntryUrl == null) {
            // 手动提交启用本会话的页面提示。工厂应用入口 UA 后统一发起首载。
            hintSession.submitAddress(safeUrl)
            browserAddress = safeUrl
            addressDraft = null
            if (schoolAdapter == null) viewModel.updateWebUrl(safeUrl)
            browserEntryUrl = safeUrl
            return
        }
        if (browser == null) return
        clearLegacyMobileNavigation()
        val previousLoadPending = isLoading
        invalidatePage()
        cancelBrowserModeChange(browser)
        showModePostRejection = false
        modeEntry = modePreferences.submitAddress(modeEntry, schoolId, safeUrl)
        allowAutomaticMobileEntry = true
        val target = automaticMobileModeEntry(safeUrl) ?: safeUrl
        browserAddress = target
        addressDraft = null
        resetConnectionForNavigation(browser, target)
        val sameDocument = browser.url?.let { isWebAddressFragmentChange(it, target) } == true
        hintSession.submitAddress(target, sameDocument)
        pageLoadFailed = hintSession.hasFailed
        clearPageHint()
        val ua = modeEntry.mode.userAgent(defaultUserAgent)
        if (browser.settings.userAgentString != ua) {
            // 地址栏导航已取代旧请求。先停止旧加载，避免修改 UA 时重启上一页请求。
            if (previousLoadPending || browser.progress < 100) browser.stopLoading()
            browser.settings.userAgentString = ua
        }
        pendingBack = null
        syncHistoryUserAgent = false
        if (!sameDocument) {
            webProgress = 0
            pageLoading = true
        }
        if (schoolAdapter == null) viewModel.updateWebUrl(target)
        if (!sameDocument) rememberMobileFallback(browser, safeUrl, target)
        browser.loadUrl(target)
    }

    fun parseJavascriptResult(raw: String?): String {
        return try {
            if (raw == null || raw == "null") ""
            else JSONTokener(raw).nextValue().toString()
        } catch (_: Exception) {
            ""
        }
    }

    fun openDiagnostic() {
        if (requestedExtraction != null) return
        val current = webView ?: return
        val document = ImportBrowserDocument(current, pageEpoch, current.url ?: browserAddress)
        if (currentDiagnostic(document)) {
            pendingExtractionFocus = null
            diagnosticDocument = document
        }
    }

    fun canUseDiagnostic(document: ImportBrowserDocument) =
        diagnosticDocument === document && currentDiagnostic(document) && pendingBack == null &&
            requestedMode == null && modeReload == null && !capturingSchool && !isLoading &&
            !viewModel.uiState.value.isLoading

    val qiangZhiBaseUrl = deriveQiangZhiBaseUrl(uiState.webUrl)
    val showQiangZhiHint = schoolAdapter == null && isQiangZhiHost(uiState.webUrl)
    fun canReadDocument(document: ImportBrowserDocument): Boolean =
        currentDocument(document) && !capturingSchool && !isLoading && !viewModel.uiState.value.isLoading

    fun requestExtraction(document: ImportBrowserDocument, fromDiagnosticRetry: Boolean = false): Boolean {
        if (!canReadDocument(document) || requestedExtraction != null || pendingZhengfangReview != null) return false
        if (schoolAdapter != null && !SchoolCapturePolicy.canCapture(schoolAdapter, document.url)) {
            viewModel.updateResultText(resources.getString(R.string.import_browser_extract_school_page_required))
            return false
        }
        if (allowedHttpUrl(document.url) == null || (schoolAdapter == null && genericProvider == null && !smart)) return false
        pendingExtractionFocus = null
        requestedExtraction = ExtractionRequest(
            document, queryModern = canQueryModernOn(document.url), fromDiagnosticRetry = fromDiagnosticRetry,
        )
        return true
    }

    // 消费当前确认后才启动读取。即使旧弹窗的回调还在队列中，也不能作用于新的请求。
    fun acceptExtraction(request: ExtractionRequest): Boolean {
        if (requestedExtraction !== request) return false
        requestedExtraction = null
        val document = request.document
        if (!canReadDocument(document) || pendingZhengfangReview != null ||
            (request.fromDiagnosticRetry && diagnosticDocument !== document) ||
            (schoolAdapter != null && !SchoolCapturePolicy.canCapture(schoolAdapter, document.url)) ||
            request.queryModern != canQueryModernOn(document.url)
        ) return false
        if (request.fromDiagnosticRetry) diagnosticDocument = null
        noTimetableFound = false
        return true
    }

    val reviewRequest = pendingZhengfangReview
    if (active && reviewRequest != null && currentDocument(reviewRequest.document)) {
        val zhengfangReview = reviewRequest.review
        val mobileReview = zhengfangReview.reviewKind == ZhengfangReviewKind.MOBILE
        val action = if (mobileReview) R.string.import_zhengfang_v9_mobile_review_action
            else R.string.import_zhengfang_v9_desktop_review_action
        val body = if (mobileReview) R.string.import_zhengfang_v9_mobile_review_body else R.string.import_zhengfang_v9_desktop_review_body
        DawnConfirmDialog(
            onDismissRequest = { if (pendingZhengfangReview === reviewRequest) pendingZhengfangReview = null },
            title = stringResource(
                if (mobileReview) R.string.import_zhengfang_v9_mobile_review_title else R.string.import_zhengfang_v9_desktop_review_title,
            ),
            message = stringResource(body, zhengfangReview.contentTerm),
            confirmText = stringResource(action),
            cancelText = stringResource(R.string.import_v2_cancel),
            closeOnAction = false,
            onConfirm = review@{
                if (pendingZhengfangReview !== reviewRequest || !canReadDocument(reviewRequest.document)) return@review
                val current = reviewRequest.document.view
                pendingZhengfangReview = null
                launchBrowserCapture(current) { sameNavigation ->
                    val matches = when (zhengfangReview) {
                        is PendingZhengfangReview.Generic ->
                            recheckZhengfang(current, zhengfangReview.capture, sameNavigation)
                        is PendingZhengfangReview.School ->
                            recheckSchoolSchedule(current, zhengfangReview.capture, zhengfangReview.contentTerm, sameNavigation)
                    }
                    if (!matches) {
                        if (sameNavigation()) {
                            viewModel.updateResultText(resources.getString(R.string.import_zhengfang_v9_changed))
                        }
                        return@launchBrowserCapture
                    }
                    when (zhengfangReview) {
                        is PendingZhengfangReview.Generic ->
                            previewZhengfang(current, zhengfangReview.capture, sameNavigation)
                        is PendingZhengfangReview.School ->
                            previewSchoolSchedule(current, zhengfangReview.capture, zhengfangReview.contentTerm, sameNavigation)
                    }
                }
            },
        )
    }
    val extraction = requestedExtraction
    if (active && extraction != null && currentDocument(extraction.document) && schoolAdapter != null) key(extraction) {
        var termInput by remember { mutableStateOf("") }
        val term = findTimetableTerms(termInput).singleOrNull()
        val mobileDetailsRequiredMessage = stringResource(R.string.import_zhengfang_v9_mobile_details_required)
        val mobileQueryFailedMessage = stringResource(R.string.import_zhengfang_v9_mobile_query_failed)
        val mobileGridMismatchMessage = stringResource(R.string.import_zhengfang_v9_mobile_grid_mismatch)
        DawnActionDialog(
            onDismissRequest = { dismissExtraction(extraction) },
            title = stringResource(R.string.import_v2_term_title),
            actions = { available ->
                TextButton(onClick = { dismissExtraction(extraction) }, enabled = available) {
                    Text(stringResource(R.string.import_v2_cancel))
                }
                Button(enabled = available && term != null, onClick = read@{
                    val confirmed = term ?: return@read
                    if (!acceptExtraction(extraction)) return@read
                    val currentWebView = extraction.document.view
                    launchBrowserCapture(currentWebView) { stillOnPage ->
                        val result = runSuspendCatching {
                            val parser = viewModel.verifySchoolCapture(schoolAdapter, stillOnPage)
                            if (!stillOnPage()) return@runSuspendCatching null
                            captureSchoolSchedule(
                                currentWebView, schoolAdapter, semesterConfirmed = true, confirmedTerm = confirmed,
                                queryModern = extraction.queryModern,
                                sameNavigation = stillOnPage,
                                staticParser = parser,
                            ).getOrThrow()
                        }
                        if (!stillOnPage()) return@launchBrowserCapture
                        result.fold(
                            onSuccess = { capture ->
                                if (capture != null) {
                                    if (capture.reviewKind != null) {
                                        pendingZhengfangReview = ZhengfangReviewRequest(
                                            extraction.document, PendingZhengfangReview.School(capture, confirmed),
                                        )
                                    } else previewSchoolSchedule(currentWebView, capture, confirmed, stillOnPage)
                                }
                            },
                            onFailure = { error ->
                                val catalogError = error as? SchoolCatalogImportException
                                val message = when (catalogError?.errorCode) {
                                    "week_scope_unverified" -> resources.getString(R.string.import_browser_zhengfang_week_view)
                                    "mobile_details_required" -> mobileDetailsRequiredMessage
                                    "mobile_query_failed" -> mobileQueryFailedMessage
                                    "mobile_grid_mismatch" -> mobileGridMismatchMessage
                                    else -> catalogError?.message ?: resources.getString(R.string.import_v2_school_capture_failed)
                                }
                                viewModel.updateResultText(message)
                            },
                        )
                    }
                }) {
                    Text(stringResource(
                        if (extraction.queryModern) R.string.import_zhengfang_v9_mobile_query else R.string.import_v2_read_schedule,
                    ))
                }
            },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.import_v2_term_instruction))
                if (extraction.queryModern) Text(stringResource(R.string.import_zhengfang_v9_mobile_query_instruction))
                OutlinedTextField(
                    value = termInput,
                    onValueChange = { termInput = it.take(32) },
                    label = { Text(stringResource(R.string.import_v2_term_label)) },
                    singleLine = true,
                    shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
    if (active && showGenericFallback) {
        GenericTimetableDialog(
            onDismiss = { showGenericFallback = false },
            onChoose = {
                if (ownsBrowser()) {
                    invalidatePage()
                    viewModel.openGenericTimetable(it)
                }
            },
            onSmart = guardedSmartAction(ownsBrowser = ::ownsBrowser, onSmart = {
                invalidatePage()
                viewModel.openSmartTimetable()
            }),
        )
    }
    fun extractTimetable(request: ExtractionRequest) {
        if (!acceptExtraction(request)) return
        val current = request.document.view
        launchBrowserCapture(current) { sameNavigation ->
            try {
                val handledZhengfang = handleZhengfangWebExtract(
                    read = { readZhengfang(current, sameNavigation, queryModern = request.queryModern) },
                    isCurrent = sameNavigation,
                    onBlocked = { blocked ->
                        val message = if (blocked.code == "week_scope_unverified") {
                            R.string.import_browser_zhengfang_week_view
                        } else blocked.message
                        viewModel.updateResultText(resources.getString(message))
                    },
                    onReview = {
                        pendingZhengfangReview = ZhengfangReviewRequest(request.document, PendingZhengfangReview.Generic(it))
                    },
                    onLocalPreview = { previewZhengfang(current, it, sameNavigation) },
                )
                if (handledZhengfang) return@launchBrowserCapture
                val script = withContext(Dispatchers.IO) {
                    context.assets.open("school-catalog/generic-capture.js").bufferedReader().use { it.readText() }
                }
                if (!sameNavigation()) return@launchBrowserCapture
                if (uiState.smartWebImport) {
                    val probeScript = WebViewEduFingerprintProbe.withTimetableCapture(script)
                    val captured = WebViewEduFingerprintProbe.decode(evaluateWebViewScript(current, probeScript, isCurrent = sameNavigation))
                    if (!sameNavigation()) return@launchBrowserCapture
                    if (captured == null || captured is SmartTimetableCapture && captured.localHtml.isBlank()) {
                        viewModel.updateResultText(noDataMessage)
                        noTimetableFound = true
                        return@launchBrowserCapture
                    }
                    val check: suspend () -> Boolean = {
                        recheckBrowserCapture(sameNavigation) {
                            WebViewEduFingerprintProbe.decode(
                                evaluateWebViewScript(current, probeScript, isCurrent = sameNavigation),
                            ) == captured && sameNavigation()
                        }
                    }
                    viewModel.parseSmartTimetable(captured, sameNavigation, check)
                } else if (genericProvider != null) {
                    val captureScript = "($script)()"
                    val html = parseJavascriptResult(evaluateWebViewScript(current, captureScript, isCurrent = sameNavigation))
                    if (!sameNavigation()) return@launchBrowserCapture
                    if (html.isBlank()) {
                        viewModel.updateResultText(noDataMessage)
                        noTimetableFound = true
                    } else {
                        viewModel.parseGenericTimetable(html, genericProvider, isCurrent = sameNavigation) {
                            recheckBrowserCapture(sameNavigation) {
                                parseJavascriptResult(evaluateWebViewScript(current, captureScript, isCurrent = sameNavigation)) == html
                            }
                        }
                    }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                if (sameNavigation()) viewModel.updateResultText(resources.getString(R.string.import_v2_extract_failed))
            }
        }
    }

    if (active && extraction != null && currentDocument(extraction.document) && schoolAdapter == null) {
        key(extraction) {
            DawnConfirmDialog(
                onDismissRequest = { dismissExtraction(extraction) },
                title = stringResource(R.string.import_browser_extract),
                message = stringResource(
                    if (extraction.queryModern) R.string.import_zhengfang_v9_mobile_query_instruction
                    else R.string.import_browser_extract_current_page,
                ),
                confirmText = stringResource(
                    if (extraction.queryModern) R.string.import_zhengfang_v9_mobile_query else R.string.import_v2_read_schedule,
                ),
                cancelText = stringResource(R.string.import_v2_cancel),
                closeOnAction = false,
                onConfirm = { extractTimetable(extraction) },
            )
        }
    }

    val canOpenPersonal = (schoolAdapter != null || genericProvider == TimetableHtmlProvider.ZHENGFANG ||
        pageHint == WebImportPageHint.ZHENGFANG_PENDING) &&
        allowsZhengfangV9Entry(schoolAdapter, modeEntry.key, browserAddress)
    val canOpenMobileDetails = allowsMobileControls() &&
        zhengfangV9MobileDetailsEntry(browserAddress, modeEntry.key, schoolAdapter) != null
    val canReturnModern = allowsMobileControls() && !canQueryModern &&
        (legacyMobileAttempt || legacyMobileRecovery ||
            allowsTaishanZhengfangMobileReview(schoolAdapter, modeEntry.key, browserAddress))
    fun openLegacyDetails() {
        val browser = webView ?: return
        if (!ownsBrowser() || !allowsMobileControls() ||
            pendingBack != null || modeReload != null || requestedMode != null ||
            pageBusy || pageLoadFailed
        ) return
        val target = browser.url?.let { zhengfangV9MobileDetailsEntry(it, modeEntry.key, schoolAdapter) }
            ?.let(::allowedHttpUrl)
        if (target == null || browser.progress != 100) {
            viewModel.updateResultText(legacyMobileUnavailable)
            return
        }
        openTaishanMobilePage(browser, target, legacy = true)
    }

    fun returnModernPage() {
        val browser = webView ?: return
        if (!ownsBrowser() || !allowsMobileControls() || (!legacyMobileAttempt && !legacyMobileRecovery &&
                !allowsTaishanZhengfangMobileReview(schoolAdapter, modeEntry.key, browser.url.orEmpty()))
        ) return
        val target = allowedHttpUrl(TAISHAN_ZHENGFANG_MOBILE_OVERVIEW) ?: return
        browser.stopLoading()
        openTaishanMobilePage(browser, target, legacy = false)
    }

    fun reloadOrStop() {
        val browser = webView ?: return
        if (!ownsBrowser() || pendingBack != null) return
        val currentUrl = browser.url
        val url = allowedHttpUrl(currentUrl ?: browserAddress) ?: return
        clearLegacyMobileNavigation()
        showModePostRejection = false
        if (isLoading) {
            if (requestedMode != null && modeReload == null && !pageBusy) {
                // 切档还在探测入口时，旧文档仍有效，只取消待执行的模式切换。
                cancelBrowserModeChange(browser)
                requestHint(browser)
                return
            }
            cancelBrowserModeChange(browser)
            browser.stopLoading()
            pageLoading = false
            webProgress = 100
            awaitHintNavigation(url)
            hintSession.failNavigation(url)
            pageLoadFailed = true
            clearConnectionIndicator()
            invalidatePage()
            viewModel.updateResultText(resources.getString(R.string.import_browser_stopped))
        } else {
            viewModel.updateResultText("")
            prepareMainFrameLoad(url)
            if (currentUrl != null) browser.reload() else browser.loadUrl(url)
        }
    }

    val browser = webView
    val secureAddress = if (active && !isLoading && addressDraft == null) verifiedAddress(browser) else null
    val showSecureConnection = secureAddress != null &&
        secureAddress.url == browser?.url && secureAddress.url == browserAddress
    val modeSwitching = requestedMode != null || modeReload != null
    val canExtract = active && !capturingSchool && !isLoading && !uiState.isLoading
    val extractionComplete = pendingZhengfangReview != null || (!active && reachedReview)
    val dockStatus = when {
        extractionComplete -> ImportBrowserDockStatus.Extracted
        capturingSchool || uiState.isLoading -> ImportBrowserDockStatus.Extracting
        timetableDetected -> ImportBrowserDockStatus.Detected
        else -> ImportBrowserDockStatus.Waiting
    }
    val addressHint = when {
        showModePostRejection -> R.string.import_browser_mode_post_rejected
        canQueryModern && !pageLoadFailed -> R.string.import_zhengfang_v9_mobile_query_instruction
        else -> pageHint?.message
    }
    val diagnosticMessage = listOfNotNull(
        uiState.resultText.takeIf { it.isNotBlank() && it != noDataMessage },
        addressHint?.let { stringResource(it) },
    ).distinct().joinToString("\n\n").takeIf(String::isNotBlank)
    val extractionDocument = browser?.let { view ->
        view.url?.let { ImportBrowserDocument(view, pageEpoch, it) }
    }
    // 保留实际触发按钮的可聚焦语义。等待确认时由 requestExtraction 拦截重复触发。
    val extractionEnabled = canExtract && extractionDocument != null && !pageLoadFailed && !extractionComplete
    val extractFocusRequester = remember { FocusRequester() }
    val focusReturn = pendingExtractionFocus
    if (focusReturn != null) {
        val hostWindow = LocalWindowInfo.current
        val windowFocused = hostWindow.isWindowFocused
        LaunchedEffect(focusReturn, extractionEnabled, dockHidden, windowFocused) {
            if (!extractionEnabled || dockHidden || !windowFocused) return@LaunchedEffect
            // 等宿主窗口退场交接后恢复键盘焦点。读屏焦点由系统处理。
            withFrameNanos { }
            if (pendingExtractionFocus !== focusReturn || !hostWindow.isWindowFocused) return@LaunchedEffect
            pendingExtractionFocus = null
            if (!canReadDocument(focusReturn.document) || dockHidden || requestedExtraction != null ||
                diagnosticDocument != null || pendingZhengfangReview != null ||
                !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            ) return@LaunchedEffect
            runCatching { extractFocusRequester.requestFocus(FocusDirection.Enter) }
        }
    }
    diagnosticDocument?.takeIf { active && currentDiagnostic(it) }?.let { document ->
        val title = stringResource(R.string.import_browser_help_title)
        val summary = when {
            pageLoadFailed -> stringResource(R.string.import_feedback_browser_reload_summary)
            noTimetableFound -> noDataMessage
            else -> stringResource(R.string.import_feedback_browser_check_summary)
        }
        val details = stringResource(R.string.import_browser_help_steps)
        val canAct = canUseDiagnostic(document)
        fun retryAction() = importDiagnosticRetry(
            actionAllowed = canUseDiagnostic(document),
            pageLoadFailed = pageLoadFailed,
            canReload = allowedHttpUrl(document.view.url ?: browserAddress) != null,
            // 保持原重试节点挂载，确认叠在现有抽屉窗口上。
            canExtract = currentDocument(document) && pendingZhengfangReview == null && canExtract,
        )
        val retry = retryAction()
        val dismiss = { if (diagnosticDocument === document) diagnosticDocument = null }
        DawnErrorDetailSheet(
            onDismissRequest = dismiss,
            title = title,
            summary = listOfNotNull(summary, diagnosticMessage, details).distinct().joinToString("\n\n"),
            onRetry = if (retry != null) {
                {
                    if (requestedExtraction == null && retryAction() == retry) {
                        when (retry) {
                            ImportDiagnosticRetry.Reload -> {
                                dismiss()
                                reloadOrStop()
                            }
                            ImportDiagnosticRetry.Extract -> requestExtraction(document, fromDiagnosticRetry = true)
                        }
                    }
                }
            } else null,
            extraActions = if (canAct) {
                listOf(DawnFeedbackAction(stringResource(R.string.import_support_qq)) {
                    if (requestedExtraction == null && canUseDiagnostic(document)) {
                        dismiss()
                        showImportSupport = true
                    }
                })
            } else emptyList(),
        )
    }
    if (active && ownsBrowser() && showImportSupport) {
        ImportSupportDialog(qqGroup, onDismiss = { showImportSupport = false })
    }
    val pagePalette = rememberDawnSettingsSurfacePalette()
    Column(Modifier.fillMaxSize().background(pagePalette.page).imePadding()
        .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))) {
        ImportBrowserToolbar(
            address = browserAddress,
            draft = addressDraft,
            secure = showSecureConnection,
            active = active,
            canExit = active && canExitBrowser(),
            canReload = active && browser != null && pendingBack == null && allowedHttpUrl(browser.url ?: browserAddress) != null,
            canStop = active && browser != null && isLoading && pendingBack == null &&
                allowedHttpUrl(browser.url ?: browserAddress) != null,
            progress = if (isLoading) webProgress / 100f else 1f,
            mode = browserMode,
            modeEnabled = active && !modeSwitching && pendingBack == null && !pageLoadFailed,
            menuExpanded = showBrowserModeMenu,
            onExit = ::exitBrowser,
            onEdit = {
                if (ownsBrowser()) {
                    addressDraft = TextFieldValue(browserAddress, selection = TextRange(0, browserAddress.length))
                }
            },
            onDraftChange = { if (ownsBrowser()) addressDraft = it },
            onEditEnd = { addressDraft = null },
            onGo = { addressDraft?.text?.let(::loadUrlIfValid) },
            onReloadOrStop = ::reloadOrStop,
            onMenuChange = { if (ownsBrowser()) showBrowserModeMenu = it },
            onMode = { setBrowserMode(it) },
        ) {
            DropdownMenuItem(
                text = { Text(stringResource(if (dockHidden) R.string.import_browser_show_dock else R.string.import_browser_hide_dock)) },
                onClick = {
                    if (ownsBrowser()) {
                        showBrowserModeMenu = false
                        diagnosticDocument = null
                        pendingExtractionFocus = null
                        dockHidden = !dockHidden
                    }
                },
            )
            if (schoolAdapter != null) DropdownMenuItem(
                text = { Text(stringResource(R.string.import_v2_generic_web)) },
                enabled = canExtract,
                onClick = {
                    if (ownsBrowser()) {
                        showBrowserModeMenu = false
                        showGenericFallback = true
                    }
                },
            )
            if (canOpenPersonal) DropdownMenuItem(
                text = { Text(stringResource(R.string.import_zhengfang_v9_open_personal)) },
                enabled = canExtract && !pageLoadFailed,
                onClick = { setBrowserMode(ImportBrowserMode.DESKTOP, openSchedule = true) },
            )
            if (canOpenMobileDetails) DropdownMenuItem(
                text = { Text(stringResource(R.string.import_zhengfang_v9_open_mobile_details)) },
                enabled = canExtract && !pageLoadFailed && webProgress == 100,
                onClick = {
                    showBrowserModeMenu = false
                    openLegacyDetails()
                },
            )
            if (canReturnModern) DropdownMenuItem(
                text = { Text(stringResource(R.string.import_zhengfang_v9_mobile_return_modern)) },
                enabled = canExtract,
                onClick = {
                    showBrowserModeMenu = false
                    returnModernPage()
                },
            )
            if (showQiangZhiHint) DropdownMenuItem(
                text = { Text(stringResource(R.string.import_v2_qiangzhi_switch)) },
                enabled = canExtract,
                onClick = {
                    if (ownsBrowser()) {
                        showBrowserModeMenu = false
                        onOpenQiangZhiDialog(qiangZhiBaseUrl)
                    }
                },
            )
            if (!dockHidden) DropdownMenuItem(
                text = { Text(stringResource(if (dockCompact) R.string.import_browser_expand_dock else R.string.import_browser_collapse_dock)) },
                onClick = {
                    if (ownsBrowser()) {
                        showBrowserModeMenu = false
                        diagnosticDocument = null
                        dockScroll.reset()
                        dockCompact = !dockCompact
                    }
                },
            )
        }
        if (active && pageLoadFailed && uiState.resultText.isNotBlank()) {
            val fallback = currentMobileFallback(browser)?.takeUnless { isLoading }
            DawnInlineBanner(
                kind = FeedbackKind.ERROR,
                title = uiState.resultText,
                actionLabel = stringResource(
                    if (fallback != null) R.string.import_zhengfang_v9_open_personal else R.string.import_browser_help_title,
                ).takeIf { browser != null },
                onAction = {
                    if (fallback == null) openDiagnostic() else openOriginalDesktopEntry(fallback)
                },
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth().navigationBarsPadding()) {
        // 只有已校验的入口地址才创建原生浏览器。
        key(webViewGeneration) {
            val launchUrl = browserEntryUrl
            if (launchUrl != null) AndroidView(
                factory = { ctx ->
                WebView(ctx).apply {
                    // 将原生绘制限制在网页视口，避免覆盖固定地址栏。
                    outlineProvider = ViewOutlineProvider.BOUNDS
                    clipToOutline = true
                    setOnScrollChangeListener { _, _, y, _, previousY ->
                        if (ownsBrowser() && this === webView && !pageBusy && addressDraft == null) {
                            dockCompact = dockScroll.update(y - previousY, dockCompact, collapseDistance, expandDistance)
                        } else {
                            dockScroll.reset()
                        }
                    }
                    // 活动页面仍由 WebView 处理触摸，退场页面只保留画面。
                    setOnTouchListener { _, event ->
                        val blocked = !ownsBrowser()
                        if (!blocked) {
                            if (event.actionMasked == MotionEvent.ACTION_DOWN && addressDraft != null) {
                                addressDraft = null
                                focusManager.clearFocus()
                                keyboard?.hide()
                            }
                            if (event.actionMasked == MotionEvent.ACTION_UP) requestHint(this)
                        }
                        blocked
                    }
                    setOnKeyListener { _, _, event ->
                        if (event.action == KeyEvent.ACTION_UP) requestHint(this)
                        false
                    }
                    tag = {
                        if (webView === this) {
                            viewModel.cancelBrowserImportRead(browserSession)
                            clearLegacyMobileNavigation()
                            pendingBack = null
                            pageLoading = false
                            modeHistory.clear()
                            syncHistoryUserAgent = false
                            clearModeRequest()
                            zhengfangEntryOrigin = null
                            modeReload = null
                            showModePostRejection = false
                            awaitHintNavigation()
                            clearConnectionIndicator()
                            invalidatePage()
                            webView = null
                            if (ownsBrowser()) webViewGeneration++
                        }
                    }
                    // 开启安全浏览（API 26+）
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                        settings.safeBrowsingEnabled = true
                    }
                    settings.setAllowFileAccess(false)
                    settings.setAllowContentAccess(false)
                    settings.setAllowFileAccessFromFileURLs(false)
                    settings.setAllowUniversalAccessFromFileURLs(false)
                    settings.javaScriptCanOpenWindowsAutomatically = false
                    settings.setSupportMultipleWindows(false)
                    settings.mixedContentMode = if (schoolAdapter == null) WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                        else WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.databaseEnabled = true
                    settings.cacheMode = WebSettings.LOAD_DEFAULT
                    settings.loadsImagesAutomatically = true
                    settings.blockNetworkImage = false
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    settings.setSupportZoom(true)
                    settings.builtInZoomControls = true
                    settings.displayZoomControls = false
                    // 允许 Cookie，确保登录态与跳转正常
                    android.webkit.CookieManager.getInstance().setAcceptCookie(true)
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.LOLLIPOP) {
                        android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    }
                    // 创建或恢复浏览器时，首个 loadUrl 之前先应用入口的 UA。
                    val requestedEntryUrl = if (webViewGeneration == 0) launchUrl
                        else allowedHttpUrl(normalizeHttpUrl(uiState.webUrl))
                    if (webViewGeneration == 0 && ownsBrowser()) {
                        modeEntry = modePreferences.submitAddress(modeEntry, schoolId, launchUrl)
                    }
                    defaultUserAgent = settings.userAgentString
                    settings.userAgentString = modeEntry.mode.userAgent(defaultUserAgent)
                    webChromeClient = object : WebChromeClient() {
                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                            if (!ownsBrowser() || view == null || view !== webView) return
                            webProgress = newProgress.coerceIn(0, 100)
                            if (webProgress == 100) syncBrowserUserAgentWhenIdle(view)
                        }
                    }

                    webViewClient = object : WebViewClient() {
                        private fun blockZhengfangEntryRedirect(
                            view: WebView?, url: String, offerOriginalEntry: Boolean = false,
                        ): Boolean {
                            val origin = zhengfangEntryOrigin ?: return false
                            if (view == null || view !== webView ||
                                SchoolCatalogUrls.httpsOrigin(url) == origin
                            ) return false
                            val fallback = currentMobileFallback(view)?.takeIf {
                                offerOriginalEntry && pageLoading && !pageLoadFailed
                            }
                            // 拒绝站外目标。自动尝试失败时，只为当前原 GET 保留明确的手动入口。
                            val mobileEntry = allowsMobileControls() &&
                                (legacyMobileAttempt || (modeReload?.mode ?: modeEntry.mode) == ImportBrowserMode.MOBILE)
                            legacyMobileRecovery = mobileEntry && legacyMobileAttempt
                            legacyMobileAttempt = false
                            zhengfangEntryOrigin = null
                            modeReload = null
                            pageLoading = false
                            syncHistoryUserAgent = true
                            syncBrowserUserAgentWhenIdle(view)
                            if (fallback != null) {
                                hintSession.failNavigation(fallback.document.url)
                                pageLoadFailed = true
                                clearPageHint()
                                clearConnectionIndicator()
                            }
                            invalidatePageKeepingMobileFallback(fallback)
                            viewModel.updateResultText(
                                when {
                                    fallback != null -> resources.getString(R.string.import_v2_page_load_failed)
                                    mobileEntry -> legacyMobileUnavailable
                                    else -> desktopEntryUnavailable
                                },
                            )
                            return true
                        }

                        private fun prepareHintNavigation(view: WebView?, targetUrl: String, redirect: Boolean = false) {
                            if (view !== webView) return
                            invalidatePage()
                            val previous = view?.url
                            if (!redirect && previous != null && isWebAddressFragmentChange(previous, targetUrl)) {
                                clearPageHint()
                            } else if (redirect) {
                                hintSession.redirectNavigation(targetUrl)
                                pageLoadFailed = false
                                clearPageHint()
                            } else {
                                awaitHintNavigation(targetUrl)
                            }
                        }

                        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                            if (!ownsBrowser()) return true
                            val url = request?.url?.toString().orEmpty()
                            if (request?.isForMainFrame == true &&
                                blockZhengfangEntryRedirect(view, url, request.isRedirect && request.method == "GET")
                            ) return true
                            if (url == "about:blank") {
                                if (schoolAdapter?.requiredStaticParser != null) return true
                                if (view === webView && request?.isForMainFrame == true) {
                                    invalidatePage()
                                    awaitHintNavigation(url)
                                    clearConnectionIndicator()
                                }
                                return false
                            }
                            val blocked = !isAllowedNavigation(url, request?.isForMainFrame == true)
                            if (!blocked && view != null && view === webView && request?.isForMainFrame == true) {
                                val ordinaryNavigation = pendingBack == null && requestedMode == null &&
                                    modeReload == null && zhengfangEntryOrigin == null && !syncHistoryUserAgent
                                if (request.hasGesture() && !request.isRedirect) {
                                    clearLegacyMobileNavigation()
                                    if (ordinaryNavigation) allowAutomaticMobileEntry = true
                                }
                                // 仅用户主动的站内 GET 可选择手机版。登录重定向和历史继续原导航。
                                if (ordinaryNavigation &&
                                    isTaishanMobileEntryLink(request.method, request.hasGesture(), request.isRedirect, view.url)
                                ) {
                                    automaticMobileModeEntry(url)?.let { target ->
                                        prepareMainFrameLoad(target)
                                        rememberMobileFallback(view, url, target)
                                        view.loadUrl(target)
                                        return true
                                    }
                                }
                                // 同源 GET 重定向可以继续这一尝试。站点已回落到获准 PC 页时保留原生导航。
                                val continuation = currentMobileFallback(view)?.takeIf {
                                    !pageLoadFailed && request.isRedirect && request.method == "GET" &&
                                        mobileModeEntry(modeEntry.mode, url) == null
                                }
                                prepareHintNavigation(view, url, request.isRedirect)
                                mobileFallback = continuation?.copy(document = ImportBrowserDocument(view, pageEpoch, url))
                                resetConnectionForNavigation(view, url, request.isRedirect)
                            }
                            return blocked
                        }

                        @Deprecated("Deprecated in Java")
                        override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                            if (!ownsBrowser()) return true
                            val targetUrl = url.orEmpty()
                            if (blockZhengfangEntryRedirect(view, targetUrl)) return true
                            if (targetUrl == "about:blank") {
                                if (schoolAdapter?.requiredStaticParser != null) return true
                                if (view === webView) {
                                    invalidatePage()
                                    awaitHintNavigation(targetUrl)
                                    clearConnectionIndicator()
                                }
                                return false
                            }
                            val blocked = !isAllowedNavigation(targetUrl)
                            if (!blocked && view === webView) {
                                prepareHintNavigation(view, targetUrl)
                                clearConnectionIndicator()
                            }
                            return blocked
                        }

                        override fun shouldInterceptRequest(
                            view: WebView?, request: WebResourceRequest?,
                        ): WebResourceResponse? {
                            if (schoolAdapter?.requiredStaticParser != null && request?.isForMainFrame == true &&
                                SchoolCapturePolicy.navigation(schoolAdapter, request.url.toString()) == SchoolNavigation.BLOCK
                            ) {
                                return WebResourceResponse(
                                    "text/plain", "UTF-8", 403, "Forbidden", emptyMap(), "".byteInputStream(),
                                )
                            }
                            return super.shouldInterceptRequest(view, request)
                        }

                        override fun onReceivedError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            error: WebResourceError?
                        ) {
                            // 仅明确的连接故障可以提供原入口按钮。认证和证书错误仍走原拒绝流程。
                            val offerOriginalEntry = when (error?.errorCode) {
                                ERROR_HOST_LOOKUP, ERROR_CONNECT, ERROR_TIMEOUT -> true
                                else -> false
                            }
                            reportMainFrameFailure(view, request, offerOriginalEntry)
                        }

                        override fun onReceivedHttpError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            errorResponse: android.webkit.WebResourceResponse?,
                        ) {
                            val status = errorResponse?.statusCode
                            reportMainFrameFailure(view, request, offerOriginalEntry = status == 404 || status == 410)
                        }

                        override fun onFormResubmission(
                            view: WebView?,
                            dontResend: android.os.Message?,
                            resend: android.os.Message?,
                        ) {
                            // 继续由平台拒绝重发登录等表单。取消可能没有后续的页面结束回调。
                            super.onFormResubmission(view, dontResend, resend)
                            if (ownsBrowser() && view != null && view === webView) {
                                mobileFallback = null
                                val switching = modeReload != null || requestedMode != null
                                if (switching) {
                                    if (legacyMobileAttempt && allowsMobileControls()) {
                                        legacyMobileAttempt = false
                                        legacyMobileRecovery = true
                                        viewModel.updateResultText(legacyMobileUnavailable)
                                    }
                                    cancelBrowserModeChange(view, stopReload = false)
                                    showModePostRejection = true
                                }
                                if (pendingBack != null) finishBrowserBack(view, view.copyBackForwardList())
                                pageLoading = false
                                if (switching) requestHint(view)
                            }
                        }

                        private fun reportMainFrameFailure(
                            view: WebView?, request: WebResourceRequest?, offerOriginalEntry: Boolean,
                        ) {
                            if (!ownsBrowser() || view == null || view !== webView ||
                                request == null || !request.isForMainFrame
                            ) return
                            // 加载期间 view.url 可能仍是上一页。用已收到的主帧开始或重定向地址核对错误回执。
                            if (!hintSession.failNavigation(request.url.toString())) return
                            val fallback = currentMobileFallback(view)?.takeIf {
                                offerOriginalEntry && request.method == "GET" && request.url.toString() == it.document.url
                            }
                            val failedLegacy = allowsMobileControls() && (legacyMobileAttempt ||
                                allowsTaishanZhengfangMobileReview(schoolAdapter, modeEntry.key, request.url.toString()))
                            legacyMobileRecovery = failedLegacy
                            legacyMobileAttempt = false
                            zhengfangEntryOrigin = null
                            if (modeReload != null) cancelBrowserModeChange(view)
                            pageLoadFailed = true
                            pageLoading = false
                            if (pendingBack != null) finishBrowserBack(view, view.copyBackForwardList())
                            invalidatePageKeepingMobileFallback(fallback)
                            clearPageHint()
                            clearConnectionIndicator()
                            viewModel.updateResultText(
                                if (failedLegacy) legacyMobileUnavailable
                                else resources.getString(R.string.import_v2_page_load_failed),
                            )
                        }

                        override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                            super.onPageStarted(view, url, favicon)
                            if (!ownsBrowser() || view !== webView) return
                            if (schoolAdapter?.requiredStaticParser != null && !isAllowedNavigation(url.orEmpty())) {
                                view?.stopLoading()
                                invalidatePage()
                                pageLoading = false
                                pageLoadFailed = true
                                clearPageHint()
                                clearConnectionIndicator()
                                viewModel.updateResultText(schoolCaptureError("entry_mismatch").message.orEmpty())
                                return
                            }
                            if (!legacyMobileAttempt && !hintSession.hasFailed) clearLegacyMobileNavigation()
                            showModePostRejection = false
                            modeReload = modeReload?.copy(started = true)
                            // 用户直接打开新版入口时也保留其可能的桌面回落。
                            if (url != null && (modeReload?.mode ?: modeEntry.mode) == ImportBrowserMode.MOBILE &&
                                canQueryModernOn(url)
                            ) allowAutomaticMobileEntry = false
                            hintSession.startNavigation(url)
                            pageLoadFailed = hintSession.hasFailed
                            val continuation = currentMobileFallback(view)?.takeIf { it.document.url == url }
                            clearPageHint()
                            clearConnectionIndicator()
                            invalidatePageKeepingMobileFallback(continuation)
                            if (!pageLoadFailed) {
                                webProgress = 0
                                pageLoading = true
                            }
                            url?.let {
                                browserAddress = it
                                if (schoolAdapter == null) viewModel.updateWebUrl(it)
                            }
                        }

                        override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                            super.doUpdateVisitedHistory(view, url, isReload)
                            if (ownsBrowser() && view != null && view === webView && view.url == url) {
                                if (schoolId == null || pendingBack != null) {
                                    val history = view.copyBackForwardList()
                                    val fromIndex = pendingBack?.fromIndex
                                    if (fromIndex != null && history.currentIndex in 0 until fromIndex) {
                                        finishBrowserBack(view, history)
                                    }
                                    if (schoolId == null && pendingBack == null && history.currentIndex >= 0) {
                                        val addresses = List(history.size) { history.getItemAtIndex(it)?.importBrowserHistoryAddress() }
                                        modeHistory.record(addresses, history.currentIndex, modeEntry)
                                    }
                                }
                                // 可见提交前也可能更新同一地址的历史。真正的历史返回在发起时清除恢复资格。
                                val fallback = currentMobileFallback(view)?.takeIf { it.document.url == url }
                                invalidatePageKeepingMobileFallback(fallback)
                                if (url == null || isReload || !adoptVerifiedFragment(view, url)) {
                                    if (committedAddress?.url != url) committedAddress = null
                                    if (finishedSecureAddress?.url != url) finishedSecureAddress = null
                                }
                                // 同文档的历史返回可能只有历史回执。在当前文档仍可见时同步其归属档位。
                                if (!pageLoading && !isReload) applyVisibleBrowserViewport(view)
                                requestHint(view, clear = true)
                            }
                        }

                        override fun onPageCommitVisible(view: WebView, url: String) {
                            super.onPageCommitVisible(view, url)
                            if (!ownsBrowser() || view !== webView || pageLoadFailed) return
                            val visibleUrl = view.url ?: return
                            if (visibleUrl != url && !isWebAddressFragmentChange(url, visibleUrl)) return
                            if (!hintSession.commitVisible(url)) return
                            mobileFallback = null
                            modeReload?.visibleMode?.let { mode ->
                                modeEntry = modePreferences.select(modeEntry, mode)
                                modeReload = null
                            }
                            if (visibleUrl == url) {
                                committedAddress = WebAddressObservation(view, connectionNavigation, url)
                            }
                            applyVisibleBrowserViewport(view)
                            requestHint(view)
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            super.onPageFinished(view, url)
                            if (!ownsBrowser() || view == null || view !== webView || url == null ||
                                !hintSession.finishNavigation(url)
                            ) return
                            val openedLegacy = legacyMobileAttempt
                            legacyMobileAttempt = false
                            if (!pageLoadFailed) mobileFallback = null
                            pageLoading = false
                            zhengfangEntryOrigin = null
                            pendingBack?.let { back ->
                                val history = view.copyBackForwardList()
                                if (history.currentIndex in 0 until back.fromIndex) finishBrowserBack(view, history)
                            }
                            syncBrowserUserAgentWhenIdle(view)
                            if (view.url == url) {
                                // 可见提交可能发生在页面补齐 viewport 元数据之前，结束回执再对齐一次。
                                applyVisibleBrowserViewport(view)
                                // 证书只取自当前 WebView 的主页面。地址文本本身不能证明连接状态。
                                if (!adoptVerifiedFragment(view, url)) {
                                    finishedSecureAddress = if (
                                        !pageLoadFailed && Uri.parse(url).scheme.equals("https", ignoreCase = true) &&
                                        view.certificate != null
                                    ) {
                                        WebAddressObservation(view, connectionNavigation, url)
                                    } else {
                                        null
                                    }
                                    browserAddress = url
                                }
                                // 加载结束若落在已有窗口中，复用后续采样。极慢主文档只额外触发一次。
                                if (hintRequest == null && pageHint == WebImportPageHint.UNKNOWN) requestHint(view)
                            }
                            if (schoolAdapter == null) viewModel.updateWebUrl(url)
                            val legacyPage = taishanZhengfangPage(url) == TAISHAN_ZHENGFANG_MOBILE_TERM &&
                                allowsTaishanZhengfangMobileReview(schoolAdapter, modeEntry.key, url)
                            if (allowsMobileControls() && (openedLegacy || legacyPage) && !pageLoadFailed && view.url == url) {
                                legacyMobileRecovery = !legacyPage
                                // 空文档可能没有可见提交回调，结束旧页切换后仍允许返回新版。
                                if (modeReload?.mode == ImportBrowserMode.MOBILE) {
                                    modeReload = null
                                    syncHistoryUserAgent = true
                                    syncBrowserUserAgentWhenIdle(view)
                                }
                                if (!legacyPage) {
                                    viewModel.updateResultText(legacyMobileUnavailable)
                                } else {
                                    val epoch = pageEpoch
                                    fun currentLegacy() = ownsBrowser() && view === webView && view.url == url &&
                                        epoch == pageEpoch && !pageLoadFailed && allowsMobileControls()
                                    browserScope.launch {
                                        // 给旧页的站内渲染一个短窗口。只观察可见正文，不读取表单和课程内容。
                                        delay(1_250)
                                        if (!currentLegacy()) return@launch
                                        val blank = isZhengfangLegacyDocumentBlank(view)
                                        if (currentLegacy() && blank) {
                                            viewModel.updateResultText(legacyMobileBlank)
                                        }
                                    }
                                }
                            }
                        }

                        override fun onRenderProcessGone(
                            view: WebView,
                            detail: android.webkit.RenderProcessGoneDetail
                        ): Boolean {
                            if (ownsBrowser() && view === webView) {
                                viewModel.updateResultText(resources.getString(R.string.import_v2_renderer_recreated))
                            }
                            return resetWebViewAfterRendererLoss(view)
                        }
                    }
                    webView = this
                    val entryUrl = requestedEntryUrl?.takeIf { ownsBrowser() }?.let {
                        if (webViewGeneration == 0) automaticMobileModeEntry(it) ?: it else it
                    }
                    if (ownsBrowser() && entryUrl != null) {
                        browserAddress = entryUrl
                        prepareMainFrameLoad(entryUrl)
                        // 已通过当前学校导航校验。提示仍须等待主文档可见，只发布固定分类信号。
                        if (schoolAdapter != null) hintSession.submitAddress(entryUrl)
                        rememberMobileFallback(this, requestedEntryUrl, entryUrl)
                        loadUrl(entryUrl)
                    } else if (ownsBrowser() && uiState.webUrl.isNotBlank()) {
                        viewModel.updateResultText(resources.getString(R.string.import_v2_invalid_url))
                    }
                }
                },
                update = { browser ->
                    if (!active) {
                        browser.clearFocus()
                        browser.importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    } else {
                        browser.importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                    }
                },
                modifier = Modifier.fillMaxSize().clipToBounds(),
                onRelease = { view ->
                    view.setOnScrollChangeListener(null)
                    if (webView === view) {
                        modeHistory.clear()
                        syncHistoryUserAgent = false
                        pendingBack = null
                        awaitHintNavigation()
                        clearConnectionIndicator()
                        invalidatePage()
                        webView = null
                    }
                    if (view.tag != null) {
                        view.tag = null
                        view.stopLoading()
                        view.destroy()
                    }
                },
            )
        }

            val reducedMotion = LocalReducedMotion.current
            androidx.compose.animation.AnimatedVisibility(
                visible = !dockHidden,
                modifier = Modifier.align(Alignment.BottomCenter).padding(horizontal = 12.dp, vertical = 12.dp),
                enter = if (reducedMotion) {
                    fadeIn(tween(DawnMotionTokens.DURATION_REDUCED_MS))
                } else {
                    slideInVertically(DawnMotionTokens.updateLivePillSpring()) { it } +
                        fadeIn(tween(DawnMotionTokens.DURATION_QUICK_MS))
                },
                exit = if (reducedMotion) {
                    fadeOut(tween(DawnMotionTokens.DURATION_REDUCED_MS))
                } else {
                    slideOutVertically(DawnMotionTokens.updateLivePillSpring()) { it } +
                        fadeOut(tween(DawnMotionTokens.DURATION_QUICK_MS))
                },
            ) {
                ImportBrowserDock(
                    status = dockStatus,
                    compact = dockCompact,
                    enabled = extractionEnabled,
                    notice = uiState.resultText.takeIf { it.isNotBlank() && canExtract && !pageLoadFailed }
                        ?: if (showModePostRejection) diagnosticMessage else null,
                    onDiagnostic = ::openDiagnostic,
                    onExtract = {
                        if (extractionEnabled) extractionDocument?.let { requestExtraction(it) }
                    },
                    extractFocusRequester = extractFocusRequester,
                )
            }
        }
    }
}

/** 旧窗口回调可能已入队，调用前再检查它是否仍拥有浏览器。 */
private fun guardedSmartAction(ownsBrowser: () -> Boolean, onSmart: () -> Unit): () -> Unit = {
    if (ownsBrowser()) onSmart()
}

/**
 * 步骤三：确认导入与配置
 *
 * 此界面展示解析成功的课程概览，并允许用户自定义学期和作息时间配置。
 * 包含以下功能模块：
 * 1. 解析结果概览：显示成功解析的课程数量。
 * 2. 学期设置：配置开学日期和学期总周数。
 * 3. 作息时间设置：配置单节课时长、课间时长以及大课间规则。
 * 4. 预览与确认：最后确认并执行入库操作。
 *
 * @param viewModel 导入功能的 ViewModel，用于获取状态和更新配置
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReviewStep(
    viewModel: ImportViewModel,
    uiState: ImportUiState,
    active: Boolean,
    ownsStep: () -> Boolean,
    onDone: () -> Unit,
    onRequestUndo: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    // 预览与操作使用同一份状态，脱离当前快照的旧操作不能提交。
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val canUseReview = { ownsStep() && viewModel.uiState.value === uiState && !uiState.isLoading }
    val canEditReview = { canUseReview() && !uiState.commitFinished }
    fun canEditNewProfileName(): Boolean {
        if (!ownsStep() || lifecycle.currentState != Lifecycle.State.RESUMED ||
            uiState.destination != ImportDestination.NewProfile
        ) return false
        val current = viewModel.uiState.value
        // 连续输入只会改变名称。候选身份、落点和其余预览状态仍须与所显示的内容一致。
        return !current.isLoading && !current.commitFinished &&
            current.destination == ImportDestination.NewProfile &&
            current.parsedCourses === uiState.parsedCourses &&
            (current === uiState || current.copy(newProfileName = uiState.newProfileName) == uiState)
    }
    val isDraftDestination = uiState.destination !is ImportDestination.OverwriteSemester
    var showDatePicker by remember(uiState.destination) { mutableStateOf(false) }
    var showTimeSettingDialog by remember(uiState.destination) { mutableStateOf(false) }
    val zone = ZoneId.systemDefault()

    if (active && isDraftDestination && showDatePicker) {
        // 每次打开按当前配置初始化，取消的选择随本次弹窗丢弃。
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = uiState.reviewStartDate(zone)?.toImportDatePickerMillis(),
        )
        DawnDatePickerDialog(
            state = datePickerState,
            onDismissRequest = { showDatePicker = false },
            onConfirm = {
                datePickerState.selectedDateMillis?.takeIf { canEditReview() }?.let { timestamp ->
                    viewModel.updateSemesterSettings(
                        timestamp.toImportSemesterStartMillis(zone), uiState.weekCount, confirmedDate = true,
                    )
                }
                showDatePicker = false
            }
        )
    }

    if (active && isDraftDestination && showTimeSettingDialog) {
        BatchGenerateTimeDialog(
            maxDailySections = uiState.reviewSectionCount(),
            initialDuration = uiState.courseDuration,
            initialBreakDuration = uiState.breakDuration,
            initialAmStart = uiState.amStartTime,
            initialPmStartSec = uiState.pmStartSection,
            initialPmStart = uiState.pmStartTime,
            initialEveStartSec = uiState.eveStartSection,
            initialEveStart = uiState.eveStartTime,
            onDismissRequest = { showTimeSettingDialog = false },
            onConfirm = { times ->
                if (!canEditReview()) return@BatchGenerateTimeDialog
                viewModel.updateSectionTimes(times)
                // 同时更新最大节次，保持一致
                viewModel.updateTimeSettings(
                    maxSection = times.size,
                    duration = uiState.courseDuration,
                    breakDuration = uiState.breakDuration,
                    bigBreakDuration = uiState.bigBreakDuration,
                    sectionsPerBigSection = uiState.sectionsPerBigSection
                )
                showTimeSettingDialog = false
            }
        )
    }

    RefinedReviewScreen(
        uiState = uiState,
        active = active,
        modifier = modifier,
        onDeleteCourse = { index -> if (canEditReview()) viewModel.deleteParsedCourse(index) },
        onEditCourse = { index, course -> if (canEditReview()) viewModel.updateParsedCourse(index, course) },
        onDone = { if (canUseReview() && uiState.commitFinished) onDone() },
        onUndo = onRequestUndo?.let { request -> { if (canUseReview()) request() } },
        onConfirm = { if (canEditReview()) viewModel.requestImportConfirmation() },
        onUpdateWeekCount = { if (isDraftDestination && canEditReview()) viewModel.updateReviewWeekCount(it) },
        onOpenDatePicker = { if (isDraftDestination && canEditReview()) showDatePicker = true },
        onOpenTimeSettings = { if (isDraftDestination && canEditReview()) showTimeSettingDialog = true },
        onSelectNewSemester = { id -> if (canEditReview()) viewModel.selectNewSemesterDestination(id) },
        onSelectNewProfile = { if (canEditReview()) viewModel.selectNewProfileDestination() },
        onNewProfileNameChange = { name -> if (canEditNewProfileName()) viewModel.updateNewProfileName(name) },
        onSelectExisting = { profile, semester, mode ->
            if (canEditReview()) viewModel.selectExistingDestination(profile, semester, mode)
        },
    )
}

/** 所有影响校验和课次的输入同属一个投影，候选顺序决定课次索引。 */
internal data class ImportReviewProjectionInput(
    val destination: ImportDestination?,
    val calendar: ImportReviewCalendar,
    val courses: List<ParsedCourse>,
    val sections: Int,
)

/** 旧课次只能显示，提交和索引交互必须使用当前输入对应的投影。 */
internal data class ImportReviewSnapshot(val input: ImportReviewProjectionInput, val projection: ImportReviewProjection) {
    fun currentFor(currentInput: ImportReviewProjectionInput?): ImportReviewProjection? =
        projection.takeIf { input == currentInput }
}

/** 显式建模审核投影展示态，避免退场动画期间因外部布尔翻转导致文案瞬断。 */
private sealed interface ImportReviewProjectionDisplay {
    data object Idle : ImportReviewProjectionDisplay
    data object Calculating : ImportReviewProjectionDisplay
    data class Ready(val snapshot: ImportReviewSnapshot) : ImportReviewProjectionDisplay
}

/** 编辑弹窗绑定打开时的列表和落点，列表被替换后旧索引失效。 */
private data class ImportDraftEdit(val courses: List<ParsedCourse>, val destination: ImportDestination?, val index: Int)

@Composable
private fun RefinedReviewScreen(
    uiState: ImportUiState,
    active: Boolean,
    modifier: Modifier,
    onDeleteCourse: (Int) -> Unit,
    onEditCourse: (Int, ParsedCourse) -> Unit,
    onDone: () -> Unit,
    onUndo: (() -> Unit)?,
    onConfirm: () -> Unit,
    onUpdateWeekCount: (Int) -> Unit,
    onOpenDatePicker: () -> Unit,
    onOpenTimeSettings: () -> Unit,
    onSelectNewSemester: (Long) -> Unit,
    onSelectNewProfile: () -> Unit,
    onNewProfileNameChange: (String) -> Unit,
    onSelectExisting: (Long, Long, ImportApplyMode) -> Unit,
) {
    var isListExpanded by remember { mutableStateOf(false) }
    var isConfigExpanded by remember { mutableStateOf(false) }
    var draftEdit by remember { mutableStateOf<ImportDraftEdit?>(null) }
    val editable = active && !uiState.isLoading && !uiState.commitFinished
    val draftConfig = uiState.takeUnless { it.destination is ImportDestination.OverwriteSemester }
    var lastDraftConfig by remember { mutableStateOf(draftConfig) }
    if (draftConfig != null) SideEffect { lastDraftConfig = draftConfig }
    val showDateNotice = draftConfig != null && uiState.sourceAcademicTerm != null &&
        !uiState.sourceStartDateConfirmed && !uiState.commitFinished
    val reducedMotion = LocalReducedMotion.current
    val weeks = uiState.reviewWeekCount()
    val sections = uiState.reviewSectionCount()
    val zone = ZoneId.systemDefault()
    val calendar = if (uiState.destination is ImportDestination.OverwriteSemester) {
        val protectedCourseIds = LocalAppSettings.current.courseIdsWithShortNames()
        uiState.targetSemester?.let {
            ImportReviewCalendar(
                it, uiState.targetCourses, uiState.targetPolicy, uiState.targetSectionTimes, zone, protectedCourseIds,
            )
        }
    } else {
        val draft = Semester(
            profileId = uiState.capturedProfileId ?: 0L,
            name = "导入预览", startDate = uiState.semesterStartDate, weekCount = weeks,
        )
        ImportReviewCalendar(draft, emptyList(), CourseCalendarPolicy(), uiState.sectionTimes, zone)
    }
    val input = calendar?.let { ImportReviewProjectionInput(uiState.destination, it, uiState.parsedCourses, sections) }
    val snapshot by produceState<ImportReviewSnapshot?>(null, input) {
        if (input != null) {
            val projection = withContext(Dispatchers.Default) {
                inspectImportCourses(input.courses, input.calendar, input.sections)
            }
            value = ImportReviewSnapshot(input, projection)
        }
    }
    val currentProjection = snapshot?.currentFor(input)
    // 重算时沿用同一落点的旧课次，节次与周数也从这份投影的输入读取。
    val displayedSnapshot = snapshot?.takeIf { it.input.destination == uiState.destination }
    val calculatingProjection = displayedSnapshot == null && uiState.targetReady
    val showCalculatingProjection = rememberDebouncedLoading(calculatingProjection)
    // 显示“计算中”后至少保持 400ms 再切到结果；显式建模状态，确保退场动画期内文案不会提前瞬失。
    val projectionDisplayState: ImportReviewProjectionDisplay = when {
        showCalculatingProjection && uiState.targetReady -> ImportReviewProjectionDisplay.Calculating
        displayedSnapshot != null -> ImportReviewProjectionDisplay.Ready(displayedSnapshot)
        else -> ImportReviewProjectionDisplay.Idle
    }
    val storedEdit = draftEdit
    val currentEdit = storedEdit?.takeIf { it.courses === uiState.parsedCourses && it.destination == uiState.destination }
    fun openEditor(index: Int) {
        if (editable && index in uiState.parsedCourses.indices) {
            draftEdit = ImportDraftEdit(uiState.parsedCourses, uiState.destination, index)
        }
    }
    LaunchedEffect(storedEdit, currentEdit) {
        if (currentEdit == null && draftEdit === storedEdit) draftEdit = null
    }
    if (editable && currentEdit != null) {
        ImportCourseEditor(currentEdit.courses[currentEdit.index], onDismiss = { draftEdit = null }, onSave = {
            if (draftEdit === currentEdit) onEditCourse(currentEdit.index, it)
            draftEdit = null
        })
    }

    val surfaces = rememberDawnSurfacePalette()
    Box(
        modifier = modifier.background(surfaces.pageBackground).imePadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier.widthIn(max = 600.dp).fillMaxSize()
                .verticalScroll(rememberScrollState()).navigationBarsPadding()
                .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 112.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            ImportHeader(courseCount = uiState.parsedCourses.size)
            ImportResultVisibility(uiState.resultText) { message ->
                ImportResultBanner(message, successful = uiState.commitFinished)
            }
            if (uiState.commitFinished) {
                if (onUndo != null) OutlinedButton(onClick = onUndo, enabled = active && !uiState.isLoading) {
                    Text(stringResource(R.string.import_v2_undo_current))
                }
            } else {
                ImportVisibility(visible = showDateNotice) {
                    ImportStartDateNotice(enabled = showDateNotice && editable, onOpenDatePicker = onOpenDatePicker)
                }
                AnimatedContent(
                    targetState = projectionDisplayState,
                    // 同一落点的重算更新卡内数据，保持预览的周选项和横向滚动位置。
                    contentKey = { shown ->
                        when (shown) {
                            is ImportReviewProjectionDisplay.Ready -> shown.snapshot.input.destination
                            ImportReviewProjectionDisplay.Calculating -> "calculating"
                            ImportReviewProjectionDisplay.Idle -> "idle"
                        }
                    },
                    transitionSpec = {
                        DawnMotionTokens.cardTabTransform(reducedMotion).using(
                            if (reducedMotion) null else SizeTransform { _, _ -> DawnMotionTokens.cardSizeSpec(false) },
                        )
                    },
                    label = "importReviewProjection",
                ) { shown ->
                    val current = shown == projectionDisplayState && active
                    when (shown) {
                        is ImportReviewProjectionDisplay.Ready -> {
                            val readySnapshot = shown.snapshot
                            val displayedStatuses = readySnapshot.projection.statuses
                            val duplicate = displayedStatuses.count { it.duplicate }
                            val conflict = displayedStatuses.count { it.conflict }
                            val incomplete = displayedStatuses.count { it.missing.isNotEmpty() }
                            val added = displayedStatuses.size - displayedStatuses.count {
                                it.duplicate || it.conflict || it.missing.isNotEmpty()
                            }
                            Column(
                                modifier = Modifier.semantics { if (!current) hideFromAccessibility() },
                                verticalArrangement = Arrangement.spacedBy(20.dp),
                            ) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    ImportCountPill(R.string.import_v2_added, added, ImportPillTone.Positive)
                                    ImportCountPill(R.string.import_v2_duplicate, duplicate, ImportPillTone.Neutral)
                                    ImportCountPill(R.string.import_v2_conflict, conflict, if (conflict > 0) ImportPillTone.Error else ImportPillTone.Neutral)
                                    ImportCountPill(R.string.import_v2_incomplete, incomplete, if (incomplete > 0) ImportPillTone.Warning else ImportPillTone.Neutral)
                                }
                                val canEditGrid = current && editable && currentProjection != null
                                ImportWeekGrid(
                                    projection = readySnapshot.projection,
                                    weeks = readySnapshot.input.calendar.semester.weekCount.coerceIn(1, MAX_WEEKS),
                                    sectionCount = readySnapshot.input.sections,
                                    zoneId = readySnapshot.input.calendar.zoneId,
                                    active = current,
                                    editable = canEditGrid,
                                    onEdit = { if (canEditGrid) openEditor(it) },
                                )
                            }
                        }
                        ImportReviewProjectionDisplay.Calculating -> {
                            Text(
                                stringResource(R.string.import_v2_calculating),
                                modifier = Modifier.semantics { if (!current) hideFromAccessibility() },
                            )
                        }
                        ImportReviewProjectionDisplay.Idle -> Unit
                    }
                }
                CourseSection(
                    courses = uiState.parsedCourses,
                    statuses = currentProjection?.statuses.orEmpty(),
                    isExpanded = isListExpanded,
                    editable = editable,
                    onToggle = { isListExpanded = !isListExpanded },
                    onEdit = ::openEditor,
                    onDelete = { if (editable) onDeleteCourse(it) },
                )
                ImportVisibility(visible = draftConfig != null) {
                    // 退场时保留新建草稿的显示值，既有学期的数据只进入当前预览。
                    (draftConfig ?: lastDraftConfig)?.let { config ->
                        ConfigSection(
                            uiState = config,
                            isExpanded = isConfigExpanded,
                            visible = draftConfig != null,
                            editable = draftConfig != null && editable,
                            onToggle = { isConfigExpanded = !isConfigExpanded },
                            onOpenDatePicker = onOpenDatePicker,
                            onOpenTimeSettings = onOpenTimeSettings,
                            onUpdateWeekCount = onUpdateWeekCount,
                        )
                    }
                }
                ImportDestinationSection(
                    uiState = uiState,
                    editable = editable,
                    onSelectNewSemester = { if (editable) onSelectNewSemester(it) },
                    onSelectNewProfile = { if (editable) onSelectNewProfile() },
                    onNewProfileNameChange = { if (editable) onNewProfileNameChange(it) },
                    onSelectExisting = { profile, semester, mode ->
                        if (editable) onSelectExisting(profile, semester, mode)
                    },
                )
            }
        }
        DawnEasedBottomBar(modifier = Modifier.align(Alignment.BottomCenter)) {
            val canCommit = active && !uiState.isLoading && (uiState.commitFinished ||
                (uiState.targetReady && uiState.destination != null && uiState.parsedCourses.isNotEmpty() &&
                    currentProjection != null && currentProjection.statuses.none { it.missing.isNotEmpty() }))
            val interaction = remember { MutableInteractionSource() }
            Button(
                onClick = {
                    if (canCommit) {
                        if (uiState.commitFinished) onDone() else onConfirm()
                    }
                },
                enabled = canCommit,
                interactionSource = interaction,
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).pressScale(interaction, canCommit, 0.98f),
                shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
            ) {
                Icon(Icons.Default.Check, null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(
                        when {
                            uiState.isLoading -> R.string.import_v2_working
                            uiState.commitFinished -> R.string.import_v2_done
                            uiState.destination is ImportDestination.OverwriteSemester -> R.string.import_v2_preview_changes
                            else -> R.string.import_v2_review_title
                        },
                    ),
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        }
    }
}

private enum class ImportPillTone { Positive, Neutral, Error, Warning }

/** 徽章同时以颜色和文本表示预览状态。 */
@Composable
private fun ImportTonePill(text: String, tone: ImportPillTone) {
    val scheme = MaterialTheme.colorScheme
    val (container, foreground) = when (tone) {
        ImportPillTone.Positive -> scheme.primaryContainer to scheme.onPrimaryContainer
        ImportPillTone.Neutral -> scheme.surfaceContainerHighest to scheme.onSurfaceVariant
        ImportPillTone.Error -> scheme.errorContainer to scheme.onErrorContainer
        ImportPillTone.Warning -> importWarningColors()
    }
    DawnStatusPill(text, container, foreground)
}

@Composable
private fun importWarningColors(): Pair<Color, Color> =
    if (MaterialTheme.colorScheme.background.luminance() < 0.5f) {
        Color(0xFF4C3608) to Color(0xFFFFDEA0)
    } else {
        Color(0xFFFFE5AA) to Color(0xFF523800)
    }

@Composable
private fun ImportCountPill(label: Int, count: Int, tone: ImportPillTone) {
    ImportTonePill(stringResource(label, count), tone)
}

@Composable
private fun ImportStartDateNotice(enabled: Boolean, onOpenDatePicker: () -> Unit) {
    val (container, foreground) = importWarningColors()
    Surface(
        color = container,
        contentColor = foreground,
        shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
        modifier = Modifier.fillMaxWidth().semantics { if (!enabled) hideFromAccessibility() },
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.DateRange, null)
            Text(
                stringResource(R.string.import_v2_date_needed),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
            )
            TextButton(
                onClick = onOpenDatePicker,
                enabled = enabled,
                colors = ButtonDefaults.textButtonColors(contentColor = foreground),
            ) {
                Text(stringResource(R.string.import_v2_choose_date))
            }
        }
    }
}

/** 落点只传递课表、学期 ID 和选择的语义，归属与写入由原事务路径校验。 */
@Composable
private fun ImportDestinationSection(
    uiState: ImportUiState,
    editable: Boolean,
    onSelectNewSemester: (Long) -> Unit,
    onSelectNewProfile: () -> Unit,
    onNewProfileNameChange: (String) -> Unit,
    onSelectExisting: (Long, Long, ImportApplyMode) -> Unit,
) {
    val selected = uiState.destination
    val surfaces = rememberDawnSurfacePalette()
    val profileNameCounts = remember(uiState.profileTargets) {
        uiState.profileTargets.groupingBy { it.profileName }.eachCount()
    }
    val hint = if (uiState.reviewAllowsReplace) R.string.import_destination_hint else R.string.import_zhengfang_v9_merge_only
    DawnSectionCard(title = stringResource(R.string.import_destination_title)) {
        Text(
            stringResource(hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        uiState.profileTargets.forEachIndexed { profileIndex, profile ->
            val profileLabel = if (profileNameCounts.getValue(profile.profileName) > 1) {
                stringResource(R.string.import_destination_numbered_target, profile.profileName, profileIndex + 1)
            } else profile.profileName
            HorizontalDivider(color = surfaces.divider)
            Text(
                profile.profileName,
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.semantics { heading() },
            )
            ImportDestinationRadio(
                text = stringResource(R.string.import_v2_new_semester),
                accessibilityLabel = stringResource(R.string.import_destination_new_semester, profileLabel),
                selected = (selected as? ImportDestination.NewSemester)?.profileId == profile.profileId,
                enabled = editable,
                onClick = { onSelectNewSemester(profile.profileId) },
            )
            val semesterNameCounts = remember(profile.semesters) {
                profile.semesters.groupingBy { it.semesterName }.eachCount()
            }
            profile.semesters.forEachIndexed { semesterIndex, semester ->
                val semesterLabel = if (semesterNameCounts.getValue(semester.semesterName) > 1) {
                    stringResource(R.string.import_destination_numbered_target, semester.semesterName, semesterIndex + 1)
                } else semester.semesterName
                val merge = stringResource(R.string.import_v2_merge)
                val replace = stringResource(R.string.import_v2_replace)
                val mergeLabel = stringResource(R.string.import_destination_choice_description, merge, profileLabel, semesterLabel)
                val replaceLabel = stringResource(R.string.import_destination_choice_description, replace, profileLabel, semesterLabel)
                val selectedSemester = (selected as? ImportDestination.OverwriteSemester)?.let {
                    it.profileId == profile.profileId && it.semesterId == semester.semesterId
                } ?: false
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = semester.semesterName,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = selectedSemester && uiState.applyMode == ImportApplyMode.MERGE,
                            onClick = { onSelectExisting(profile.profileId, semester.semesterId, ImportApplyMode.MERGE) },
                            label = { Text(merge, modifier = Modifier.clearAndSetSemantics {}) },
                            modifier = Modifier.semantics { contentDescription = mergeLabel },
                            enabled = editable,
                        )
                        if (uiState.reviewAllowsReplace) FilterChip(
                            selected = selectedSemester && uiState.applyMode == ImportApplyMode.REPLACE,
                            onClick = { onSelectExisting(profile.profileId, semester.semesterId, ImportApplyMode.REPLACE) },
                            label = { Text(replace, modifier = Modifier.clearAndSetSemantics {}) },
                            modifier = Modifier.semantics { contentDescription = replaceLabel },
                            enabled = editable,
                        )
                    }
                }
            }
        }
        HorizontalDivider(color = surfaces.divider)
        ImportDestinationRadio(
            text = stringResource(R.string.import_destination_new_profile),
            selected = selected is ImportDestination.NewProfile,
            enabled = editable,
            onClick = onSelectNewProfile,
        )
        ImportVisibility(visible = selected is ImportDestination.NewProfile) {
            val isNameCurrent = selected is ImportDestination.NewProfile
            OutlinedTextField(
                value = uiState.newProfileName,
                onValueChange = onNewProfileNameChange,
                label = { Text(stringResource(R.string.import_destination_new_profile_name)) },
                enabled = editable && isNameCurrent,
                singleLine = true,
                shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
                modifier = Modifier.fillMaxWidth().semantics { if (!isNameCurrent) hideFromAccessibility() },
            )
        }
    }
}

@Composable
private fun ImportDestinationRadio(
    text: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    accessibilityLabel: String = text,
) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = accessibilityLabel },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Text(text, modifier = Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.bodyMedium)
    }
}

/** 解析结果总览。 */
@Composable
fun ImportHeader(courseCount: Int) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        color = rememberDawnSurfacePalette().cardBackground,
        border = dawnCardBorder(),
        shape = RoundedCornerShape(DawnDesignTokens.RadiusLarge),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.size(44.dp).background(scheme.primaryContainer, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Default.Check, null, tint = scheme.onPrimaryContainer)
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(R.string.import_v2_parse_success),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    stringResource(R.string.import_v2_count_courses, courseCount),
                    style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
                    color = scheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** 分页仅改变可见范围，编辑与删除继续使用原草稿索引。 */
@Composable
private fun CourseSection(
    courses: List<ParsedCourse>,
    statuses: List<ImportReviewStatus>,
    isExpanded: Boolean,
    editable: Boolean,
    onToggle: () -> Unit,
    onEdit: (Int) -> Unit,
    onDelete: (Int) -> Unit,
) {
    val pageSize = 25
    var page by remember { mutableIntStateOf(0) }
    val lastPage = ((courses.size - 1) / pageSize).coerceAtLeast(0)
    val visiblePage = page.coerceIn(0, lastPage)
    val controls: (@Composable () -> Unit)? = if (courses.size > 3) {
        {
            TextButton(onClick = onToggle) {
                Text(stringResource(if (isExpanded) R.string.import_v2_collapse else R.string.import_v2_show_all))
            }
        }
    } else null

    val reducedMotion = LocalReducedMotion.current
    val shownPage = if (isExpanded) visiblePage else 0
    val shownStart = shownPage * pageSize
    val pagedList = courses.drop(shownStart).take(pageSize)
    val baseList = pagedList.take(3)
    val extraList = pagedList.drop(3).mapIndexed { offset, course -> (shownStart + 3 + offset) to course }
    var lastExtraList by remember(courses) { mutableStateOf(emptyList<Pair<Int, ParsedCourse>>()) }
    if (isExpanded) SideEffect { lastExtraList = extraList }
    val animatingExtraList = if (isExpanded) extraList else lastExtraList
    val dividerColor = rememberDawnSurfacePalette().divider

    DawnSectionCard(title = stringResource(R.string.import_v2_course_list), trailing = controls) {
        // 切换页码时原位过渡；第 1 页展开/收起时固定前 3 项，其余项通过 DawnUnfold 平滑伸缩。
        AnimatedContent(
            targetState = shownPage,
            transitionSpec = { DawnMotionTokens.cardTabTransform(reducedMotion) },
            label = "importCourseBasePage",
        ) { targetPage ->
            val targetStart = targetPage * pageSize
            val pageBase = if (targetPage == shownPage) baseList else courses.drop(targetStart).take(3)
            val isCurrentPage = targetPage == shownPage
            Column(
                modifier = if (isCurrentPage) Modifier else Modifier.semantics { hideFromAccessibility() },
            ) {
                pageBase.forEachIndexed { index, course ->
                    val draftIndex = targetStart + index
                    ReviewCourseItem(
                        course = course,
                        status = statuses.getOrNull(draftIndex),
                        editable = editable && isCurrentPage,
                        onEdit = { if (isCurrentPage) onEdit(draftIndex) },
                        onDelete = { if (isCurrentPage) onDelete(draftIndex) },
                    )
                    if (index < pageBase.lastIndex) HorizontalDivider(color = dividerColor)
                }
            }
        }
        if (courses.size > 3) {
            DawnUnfold(expanded = isExpanded && extraList.isNotEmpty()) {
                val extraEditable = editable && isExpanded
                Column(
                    modifier = if (isExpanded) Modifier else Modifier.semantics { hideFromAccessibility() },
                ) {
                    animatingExtraList.forEach { (draftIndex, course) ->
                        HorizontalDivider(color = dividerColor)
                        ReviewCourseItem(
                            course = course,
                            status = statuses.getOrNull(draftIndex),
                            editable = extraEditable,
                            onEdit = { if (extraEditable) onEdit(draftIndex) },
                            onDelete = { if (extraEditable) onDelete(draftIndex) },
                        )
                    }
                }
            }
        }
        ImportVisibility(visible = isExpanded && lastPage > 0) {
            val scheme = MaterialTheme.colorScheme
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
                color = scheme.surfaceContainerLow,
            ) {
                Row(
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { page = visiblePage - 1 }, enabled = visiblePage > 0) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.import_v2_previous_page))
                    }
                    Text(
                        stringResource(R.string.import_v2_page_count, visiblePage + 1, lastPage + 1),
                        style = MaterialTheme.typography.labelLarge.tabularNumbers(),
                    )
                    IconButton(onClick = { page = visiblePage + 1 }, enabled = visiblePage < lastPage) {
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, stringResource(R.string.import_v2_next_page))
                    }
                }
            }
        }
    }
}

/** 检查页用结构化状态拼接可见副标与读屏说明。 */
@Composable
private fun importReviewStatusCaption(status: ImportReviewStatus): String = buildList {
    if (status.missing.isNotEmpty()) {
        val fields = status.missing.map { importProblemLabel(it) }.joinToString(" · ")
        add(stringResource(R.string.import_v2_course_missing_fields, fields))
    }
    if (status.duplicate) add(stringResource(R.string.import_v2_course_duplicate))
    if (status.conflict) add(stringResource(R.string.import_v2_course_conflict))
    if (isEmpty()) add(stringResource(R.string.import_v2_course_added))
    if (status.timeUnconfigured) add(stringResource(R.string.review_v2_time_pending))
}.joinToString(" · ")

@Composable
private fun ReviewCourseItem(
    course: ParsedCourse,
    status: ImportReviewStatus?,
    editable: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val caption = if (status != null) importReviewStatusCaption(status) else null
    val tone = when {
        status == null -> ImportPillTone.Neutral
        status.missing.isNotEmpty() -> ImportPillTone.Warning
        status.conflict -> ImportPillTone.Error
        status.duplicate -> ImportPillTone.Neutral
        else -> ImportPillTone.Positive
    }
    val accent = when (tone) {
        ImportPillTone.Warning -> importWarningColors().second
        ImportPillTone.Error -> scheme.error
        ImportPillTone.Neutral -> scheme.outline
        ImportPillTone.Positive -> scheme.primary
    }
    val badge = when (tone) {
        ImportPillTone.Warning -> R.string.import_v2_course_incomplete
        ImportPillTone.Error -> R.string.import_v2_course_conflict
        ImportPillTone.Neutral -> R.string.import_v2_course_duplicate
        ImportPillTone.Positive -> R.string.import_v2_course_added
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(4.dp).height(38.dp).clip(CircleShape).background(accent))
        Column(
            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                .clickable(enabled = editable, onClick = onEdit)
                .then(if (caption != null) Modifier.semantics { stateDescription = caption } else Modifier)
                .padding(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = course.name.ifBlank { stringResource(R.string.import_v2_missing_course_name) },
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val locationTeacher = listOf(course.location, course.teacher).filter { it.isNotBlank() }.joinToString(" · ")
            if (locationTeacher.isNotBlank()) {
                Text(locationTeacher, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
            }
            if (status != null && caption != null &&
                (status.conflict || status.missing.isNotEmpty() || status.duplicate || status.timeUnconfigured)
            ) {
                Text(caption, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (status != null) ImportTonePill(stringResource(badge), tone)
                InfoPill(stringResource(R.string.import_v2_week_span, course.startWeek, course.endWeek))
                InfoPill(stringResource(R.string.import_v2_start_period, course.startSection))
            }
        }
        IconButton(onClick = onDelete, enabled = editable) {
            Icon(Icons.Outlined.Delete, stringResource(R.string.import_v2_delete_course))
        }
    }
}

@Composable
fun InfoPill(text: String) {
    ImportTonePill(text, ImportPillTone.Neutral)
}

/** 配置和作息预览共用一张卡片，保留日期与节次的确认入口。 */
@Composable
private fun ConfigSection(
    uiState: ImportUiState,
    isExpanded: Boolean,
    visible: Boolean,
    editable: Boolean,
    onToggle: () -> Unit,
    onOpenDatePicker: () -> Unit,
    onOpenTimeSettings: () -> Unit,
    onUpdateWeekCount: (Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val surfaces = rememberDawnSurfacePalette()
    val reducedMotion = LocalReducedMotion.current
    val rotation by animateFloatAsState(
        targetValue = if (isExpanded) 180f else 0f,
        animationSpec = if (reducedMotion) snap() else DawnMotionTokens.unfoldSpring(),
        label = "importConfigExpand",
    )
    val locale = LocalConfiguration.current.locales[0]
    val formatter = remember(locale) {
        DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM).withLocale(locale)
    }
    val date = uiState.reviewStartDate(ZoneId.systemDefault())?.format(formatter)
        ?: stringResource(R.string.import_review_start_date_unset)
    val dateLabel = stringResource(R.string.import_review_start_date, date)
    val count = if (uiState.sectionTimes.isNotEmpty()) uiState.sectionTimes.size else uiState.detectedMaxSection
    val expandedLabel = stringResource(R.string.import_v2_expanded)
    val collapsedLabel = stringResource(R.string.import_v2_collapsed)
    val canEditDetails = editable && isExpanded
    DawnSectionCard(modifier = Modifier.semantics { if (!visible) hideFromAccessibility() }) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .clickable(enabled = editable, onClick = onToggle)
                .semantics {
                    stateDescription = if (isExpanded) expandedLabel else collapsedLabel
                },
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.Tune, null, tint = scheme.primary)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(R.string.import_v2_configuration),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = dateLabel,
                    style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
                )
                Text(
                    stringResource(R.string.import_v2_config_summary, uiState.weekCount, count),
                    style = MaterialTheme.typography.bodySmall.tabularNumbers(),
                    color = scheme.onSurfaceVariant,
                )
                Text(
                    stringResource(
                        when {
                            uiState.sectionTimes.isEmpty() -> R.string.import_v2_times_unset
                            uiState.generatedSectionTimes -> R.string.import_v2_times_suggested
                            else -> R.string.import_v2_times_editable
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            }
            Icon(Icons.Default.ExpandMore, null, modifier = Modifier.graphicsLayer { rotationZ = rotation })
        }
        DawnUnfold(expanded = isExpanded) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                HorizontalDivider(color = surfaces.divider)
                OutlinedButton(
                    onClick = onOpenDatePicker,
                    enabled = canEditDetails,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.DateRange, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(dateLabel, style = MaterialTheme.typography.labelLarge.tabularNumbers())
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.import_v2_week_count), modifier = Modifier.weight(1f))
                    FilledIconButton(
                        onClick = { onUpdateWeekCount(uiState.weekCount - 1) },
                        enabled = canEditDetails && uiState.weekCount > 1,
                    ) { Icon(Icons.Default.Remove, stringResource(R.string.import_v2_less_weeks)) }
                    Text(
                        stringResource(R.string.import_v2_week_number, uiState.weekCount),
                        modifier = Modifier.widthIn(min = 50.dp),
                        style = MaterialTheme.typography.bodyLarge.tabularNumbers(),
                        textAlign = TextAlign.Center,
                    )
                    FilledIconButton(
                        onClick = { onUpdateWeekCount(uiState.weekCount + 1) },
                        enabled = canEditDetails && uiState.weekCount < MAX_WEEKS,
                    ) { Icon(Icons.Default.Add, stringResource(R.string.import_v2_more_weeks)) }
                }
                HorizontalDivider(color = surfaces.divider)
                Column(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .clickable(enabled = canEditDetails, onClick = onOpenTimeSettings).padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.import_v2_time_table),
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, null, modifier = Modifier.size(18.dp))
                    }
                    val previewCount = 4
                    if (uiState.sectionTimes.isEmpty()) {
                        Text(stringResource(R.string.import_v2_edit_times_hint), style = MaterialTheme.typography.bodySmall)
                    } else {
                        uiState.sectionTimes.take(previewCount).forEachIndexed { index, time ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(
                                    stringResource(R.string.import_v2_period_number, index + 1),
                                    style = MaterialTheme.typography.bodySmall.tabularNumbers(),
                                )
                                Text(
                                    stringResource(R.string.import_v2_time_range, time.startTime, time.endTime),
                                    style = MaterialTheme.typography.bodySmall.tabularNumbers(),
                                )
                            }
                        }
                        if (uiState.sectionTimes.size > previewCount) {
                            Text(
                                stringResource(R.string.import_v2_time_total, uiState.sectionTimes.size),
                                style = MaterialTheme.typography.labelSmall.tabularNumbers(),
                                color = scheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 推导强智 API 使用的基础地址
 *
 * 只保留协议、域名、端口三部分，避免把路径误当成接口地址。
 */
private fun deriveQiangZhiBaseUrl(url: String): String {
    return try {
        if (url.isBlank()) return ""
        val parsed = Uri.parse(url)
        val host = parsed.host.orEmpty()
        if (host.isBlank()) return ""
        val scheme = parsed.scheme ?: "https"
        val port = if (parsed.port > 0) ":${parsed.port}" else ""
        "$scheme://$host$port"
    } catch (_: Exception) {
        ""
    }
}

/**
 * 判断当前地址是否可能为强智教务系统
 */
private fun isQiangZhiHost(url: String): Boolean {
    return try {
        val parsed = Uri.parse(url)
        val host = parsed.host?.lowercase().orEmpty()
        host.contains("qzdatasoft") || url.contains("app.do?method=", ignoreCase = true)
    } catch (_: Exception) {
        false
    }
}
