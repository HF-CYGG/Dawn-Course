package com.dawncourse.feature.settings

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.text.format.DateUtils
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ListAlt
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForwardIos
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.pm.PackageInfoCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.dawncourse.core.domain.edusync.EduSyncRun
import com.dawncourse.core.domain.edusync.EduSyncState
import com.dawncourse.core.domain.model.ActiveTimetableContext
import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.ScheduleScope
import com.dawncourse.core.domain.model.Semester
import com.dawncourse.core.domain.model.SyncProviderType
import com.dawncourse.core.ui.components.DawnInlineBanner
import com.dawncourse.core.ui.components.DawnSyncConnectionState
import com.dawncourse.core.ui.components.dawnSettingsClickable
import com.dawncourse.core.ui.feedback.FeedbackKind
import com.dawncourse.core.ui.feedback.DawnToastPlacement
import com.dawncourse.core.ui.feedback.LocalDawnFeedback
import com.dawncourse.core.ui.feedback.rememberDawnFeedbackFocusReturn
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.DawnStatusPill
import com.dawncourse.core.ui.theme.rememberDawnUpdatePalette
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.rememberDawnSettingsSurfacePalette
import com.dawncourse.core.ui.theme.rememberDawnSyncBackupPalette
import com.dawncourse.core.ui.theme.rememberListInsets
import com.dawncourse.core.ui.theme.tabularNumbers
import java.text.SimpleDateFormat
import java.text.DateFormat
import java.time.ZoneId
import java.util.Date
import java.util.Locale

internal enum class SettingsPage {
    Home, Timetable, SectionTimes, SemesterCalendar, TeachingDayRules,
    Appearance, CardAppearance, Notification, DataSync, WebDavSync, About,
}

private val settingsStackSaver = listSaver<List<SettingsPage>, String>(
    save = { pages -> pages.map { it.name } },
    restore = { names -> names.map { SettingsPage.valueOf(it) }.ifEmpty { listOf(SettingsPage.Home) } },
)

/**
 * 设置主页面
 *
 * 包含应用的所有配置项入口，如：
 * - 课表核心管理 (学期、时间表)
 * - 视觉定制 (主题、壁纸、卡片样式)
 * - 功能选项 (自动静音、导入导出等)
 *
 * @param onBackClick 返回回调
 * @param hasWidgetInstances 启动器当前是否已有实例，null 表示尚未查到系统状态
 * @param showWidgetManualAddHint 启动器不支持应用内添加时，显示手动添加步骤
 * @param onAddWidget 向系统请求添加桌面小组件
 * @param viewModel [SettingsViewModel] 实例
 */
@Composable
fun SettingsScreen(
    onBackClick: () -> Unit,
    onCheckUpdate: () -> Unit,
    onOpenProfileManager: () -> Unit,
    hasWidgetInstances: Boolean?,
    showWidgetManualAddHint: Boolean,
    onAddWidget: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
    onOpenReminderDiagnostics: (() -> Unit)? = null,
) = SettingsScreen(
    onBackClick = onBackClick,
    onCheckUpdate = onCheckUpdate,
    onOpenProfileManager = onOpenProfileManager,
    hasWidgetInstances = hasWidgetInstances,
    showWidgetManualAddHint = showWidgetManualAddHint,
    onAddWidget = onAddWidget,
    viewModel = viewModel,
    onOpenReminderDiagnostics = onOpenReminderDiagnostics,
    hasAvailableUpdate = false,
)

/**
 * @param onOpenSmartAlarmFromHome 设置首页的闹钟入口，默认沿用通知子页使用的共用回调。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBackClick: () -> Unit,
    onCheckUpdate: () -> Unit,
    onOpenProfileManager: () -> Unit,
    hasWidgetInstances: Boolean?,
    showWidgetManualAddHint: Boolean,
    onAddWidget: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
    onOpenReminderDiagnostics: (() -> Unit)? = null,
    hasAvailableUpdate: Boolean,
    onOpenTransfer: (() -> Unit)? = null,
    onOpenCollaboration: (() -> Unit)? = null,
    onOpenSmartAlarm: (() -> Unit)? = null,
    onOpenEduSync: (() -> Unit)? = null,
    onRefreshWidget: (() -> Unit)? = null,
    onConfigureWidget: (() -> Unit)? = null,
    isNavigationTop: () -> Boolean = { true },
    aboutUpdateState: SettingsAboutUpdateState = SettingsAboutUpdateState.Idle,
    onShowCurrentVersion: () -> Boolean = { false },
    updateCheckFocusRequester: FocusRequester? = null,
    updateVersionFocusRequester: FocusRequester? = null,
    eduPendingReview: EduSyncRun? = null,
    qqGroup: String? = null,
    onOpenSmartAlarmFromHome: (() -> Unit)? = onOpenSmartAlarm,
) {
    val settingsState = viewModel.settings.collectAsStateWithLifecycle()
    val settings by settingsState
    val currentSemester by viewModel.currentSemester.collectAsStateWithLifecycle()
    val activeTimetableContext by viewModel.activeTimetableContext.collectAsStateWithLifecycle()
    val activeCalendar by viewModel.activeCalendar.collectAsStateWithLifecycle()
    val teachingDayEditor by viewModel.teachingDayEditor.collectAsStateWithLifecycle()
    val teachingDaySaving by viewModel.teachingDaySaving.collectAsStateWithLifecycle()
    val teachingDayUndos by viewModel.teachingDayUndos.collectAsStateWithLifecycle()
    val clearDataState by viewModel.clearDataState.collectAsStateWithLifecycle()
    val boundProvider by viewModel.boundProvider.collectAsStateWithLifecycle()
    val eduUnbindTarget by viewModel.eduUnbindTarget.collectAsStateWithLifecycle()
    val lastSyncDesc by viewModel.lastSyncDescription.collectAsStateWithLifecycle()
    // WebDAV 同步状态
    val webDavCredentials by viewModel.webDavCredentials.collectAsStateWithLifecycle()
    val webDavPreview by viewModel.webDavPreview.collectAsStateWithLifecycle()
    val webDavActionResult by viewModel.webDavActionResult.collectAsStateWithLifecycle()
    val webDavArchiveId by viewModel.webDavLastArchivedId.collectAsStateWithLifecycle()
    val webDavBusy by viewModel.webDavBusy.collectAsStateWithLifecycle()
    val webDavConnectionState by viewModel.webDavConnectionState.collectAsStateWithLifecycle()
    val webDavConnection = when (webDavConnectionState) {
        SettingsWebDavConnectionState.Unconfigured -> DawnSyncConnectionState.Unconfigured
        SettingsWebDavConnectionState.Checking -> DawnSyncConnectionState.Checking
        SettingsWebDavConnectionState.Connected -> DawnSyncConnectionState.Connected
        SettingsWebDavConnectionState.Disconnected -> DawnSyncConnectionState.Disconnected
    }
    val webDavCatalog by viewModel.webDavBackupCatalog.collectAsStateWithLifecycle()
    // 本地备份弹窗状态
    val localBackupState by viewModel.localBackupState.collectAsStateWithLifecycle()
    val localBackupPreviewState by viewModel.localBackupPreviewState.collectAsStateWithLifecycle()
    // 日历导出状态
    val calendarExportState by viewModel.calendarExportState.collectAsStateWithLifecycle()
    val autoMuteDndCapability by viewModel.autoMuteDndCapability.collectAsStateWithLifecycle()
    val scheduleReliabilityAvailability by viewModel.scheduleReliabilityAvailability.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val resources = LocalResources.current
    val feedback = LocalDawnFeedback.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var pageStack by rememberSaveable(stateSaver = settingsStackSaver) {
        mutableStateOf(listOf(SettingsPage.Home))
    }
    val currentPage by remember { derivedStateOf { pageStack.last() } }
    val inSyncFlow = currentPage.isSyncPage && isNavigationTop()
    LaunchedEffect(inSyncFlow, webDavCredentials) {
        if (inSyncFlow && webDavCredentials != null) viewModel.refreshWebDavConnection()
    }
    var pageVisit by rememberSaveable { mutableLongStateOf(0L) }
    val pageStates = rememberSaveableStateHolder()
    val scope = rememberCoroutineScope()
    val pageMotion = remember(scope) { SettingsPageMotion(scope) }
    val reducedMotion = LocalReducedMotion.current
    SideEffect { pageMotion.updateMotionPreference(reducedMotion) }
    val pageScroll = remember { object : NestedScrollConnection {} }
    var screenPresent by remember { mutableStateOf(true) }
    var semesterDialogRequest by remember { mutableStateOf<Any?>(null) }
    var semesterEditor by rememberSaveable(stateSaver = settingsSemesterEditorSaver) {
        mutableStateOf<SettingsSemesterEditor?>(null)
    }
    var dialogState by remember { mutableStateOf<SettingsDialogState>(SettingsDialogState.None) }
    var showEduBindingSheet by remember { mutableStateOf(false) }
    val clearDataFocus = remember { FocusRequester() }
    val syncBindingFocus = remember { FocusRequester() }
    val clearDataDialogVisible = dialogState == SettingsDialogState.ClearAllData ||
        clearDataState != SettingsClearDataState.Idle
    val returnClearDataFocus = if (clearDataDialogVisible) rememberDawnFeedbackFocusReturn(clearDataFocus) else null
    var calendarTarget by remember { mutableStateOf<SettingsCalendarTarget?>(null) }
    var calendarKey by rememberSaveable { mutableStateOf<String?>(null) }
    var calendarVisit by rememberSaveable { mutableLongStateOf(0L) }
    var calendarSaving by remember { mutableStateOf(false) }
    var wallpaperPickerVisit by rememberSaveable { mutableStateOf<Long?>(null) }
    var calendarPickerVisit by rememberSaveable { mutableStateOf<Long?>(null) }
    var backupExportVisit by rememberSaveable { mutableStateOf<Long?>(null) }
    var backupImportVisit by rememberSaveable { mutableStateOf<Long?>(null) }
    var teachingDayError by remember { mutableStateOf<TeachingDayChangeReceipt?>(null) }
    val activeTeachingTarget = activeCalendar?.takeIf { it.matchesActiveScope(activeTimetableContext, currentSemester) }

    fun showError(message: Int) {
        feedback?.showToast(resources.getString(message), FeedbackKind.ERROR)
    }

    DisposableEffect(Unit) {
        onDispose { screenPresent = false }
    }

    fun ownsVisit(page: SettingsPage, visit: Long?): Boolean =
        screenPresent && visit != null && visit == pageVisit &&
            currentPage == page && pageMotion.layers == null

    fun navigateToPage(page: SettingsPage) {
        val origin = currentPage
        if (page in pageStack || pageMotion.layers != null) return
        semesterDialogRequest = null
        pageVisit++
        viewModel.trackTeachingDayVisit(pageVisit.takeIf { page == SettingsPage.TeachingDayRules })
        pageStack = pageStack + page
        pageMotion.push(origin, page)
    }

    fun localBackupBusy(): Boolean =
        viewModel.localBackupState.value.isProcessing || viewModel.localBackupPreviewState.value.isLoading

    fun canOperateLocalBackup(): Boolean = !localBackupBusy() && !viewModel.localBackupState.value.recoveryRequired &&
        viewModel.clearDataState.value == SettingsClearDataState.Idle

    fun canLeavePage(): Boolean = screenPresent && dialogState == SettingsDialogState.None && !showEduBindingSheet && semesterEditor == null &&
        viewModel.clearDataState.value != SettingsClearDataState.Clearing &&
        when (currentPage) {
            SettingsPage.SemesterCalendar -> !calendarSaving
            SettingsPage.TeachingDayRules -> !viewModel.teachingDaySaving.value
            SettingsPage.DataSync -> !localBackupBusy()
            SettingsPage.WebDavSync -> !viewModel.webDavBusy.value
            else -> true
        }

    fun commitPop() {
        semesterDialogRequest = null
        if (currentPage == SettingsPage.TeachingDayRules) viewModel.trackTeachingDayVisit(null)
        pageVisit++
        pageStack = pageStack.dropLast(1)
    }

    fun goBack() {
        if (!isNavigationTop() || !canLeavePage()) return
        val page = currentPage
        val parent = pageStack.getOrNull(pageStack.lastIndex - 1)
        if (parent == null) {
            if (pageMotion.layers == null) onBackClick()
        } else if (pageMotion.canPop(page)) {
            commitPop()
            pageMotion.pop(parent, page)
        }
    }

    fun navigateToCalendar(page: SettingsPage, target: SettingsCalendarTarget) {
        if (target != viewModel.activeCalendar.value ||
            !target.matchesActiveScope(viewModel.activeTimetableContext.value, viewModel.currentSemester.value)
        ) {
            showError(R.string.settings_navigation_calendar_target_changed)
            return
        }
        if (page == SettingsPage.SemesterCalendar) {
            calendarTarget = target
            calendarKey = target.restorationKey(page)
        }
        navigateToPage(page)
        calendarVisit = pageVisit
    }

    val restoredCalendar = remember(calendarKey, calendarTarget, activeCalendar, activeTimetableContext, currentSemester, currentPage) {
        val key = calendarKey
        if (calendarTarget != null || key == null || !currentPage.editsCalendar) null
        else activeCalendar?.takeIf { target ->
            target.matchesActiveScope(activeTimetableContext, currentSemester) && target.restorationKey(currentPage) == key
        }
    }
    LaunchedEffect(restoredCalendar, currentPage, pageMotion.layers) {
        if (restoredCalendar != null && calendarTarget == null) {
            calendarTarget = restoredCalendar
        } else if (!currentPage.editsCalendar && pageMotion.layers == null) {
            calendarTarget = null
            calendarKey = null
        }
    }

    suspend fun persistCalendarEditor(ownsPage: () -> Boolean, save: suspend () -> Result<Unit>): Result<Unit> {
        if (!ownsPage() || calendarSaving || viewModel.teachingDaySaving.value) return Result.failure(IllegalStateException())
        calendarSaving = true
        return try {
            save()
        } finally {
            calendarSaving = false
        }
    }

    fun teachingReceiptMatches(receipt: TeachingDayChangeReceipt): Boolean =
        ownsVisit(SettingsPage.TeachingDayRules, receipt.visit) &&
            viewModel.activeCalendar.value?.sameScope(receipt.target) == true &&
            viewModel.activeTimetableContext.value?.let {
                it.profile.id == receipt.target.profileId && it.profile.uuid == receipt.target.profileUuid &&
                    it.semester?.id == receipt.target.semester.id
            } == true

    LaunchedEffect(currentPage, pageVisit) {
        viewModel.trackTeachingDayVisit(pageVisit.takeIf { currentPage == SettingsPage.TeachingDayRules })
    }

    val targetForUndo = activeTeachingTarget
    if (feedback != null && targetForUndo != null && currentPage == SettingsPage.TeachingDayRules && pageMotion.layers == null) {
        for (undo in teachingDayUndos) key(undo.token) {
            val remaining = undo.remainingForVisit(pageVisit, targetForUndo, ZoneId.systemDefault(), SystemClock.elapsedRealtime())
            if (remaining > 0L) {
                LaunchedEffect(feedback, lifecycle, resources, undo) {
                    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                        val duration = undo.remainingMillis(SystemClock.elapsedRealtime())
                        if (duration == 0L) return@repeatOnLifecycle
                        val handle = feedback.showToast(
                            resources.getString(R.string.profile_v2_rules_removed),
                            kind = FeedbackKind.SUCCESS,
                            actionLabel = resources.getString(R.string.profile_v2_rules_undo),
                            onAction = {
                                if (ownsVisit(SettingsPage.TeachingDayRules, undo.visit)) {
                                    viewModel.restoreTeachingDay(undo)
                                }
                            },
                            durationMs = duration,
                            actionKey = undo.token,
                        )
                        try {
                            handle.awaitDismissed()
                        } finally {
                            handle.dismiss()
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(viewModel, feedback, resources) {
        viewModel.teachingDayReceipts.collect { receipt ->
            if (!teachingReceiptMatches(receipt)) return@collect
            teachingDayError = receipt.takeIf { it.error != null }
            if (receipt.error == null) {
                feedback?.showToast(resources.getString(R.string.profile_v2_rules_restored), FeedbackKind.SUCCESS)
            }
        }
    }
    LaunchedEffect(clearDataState, feedback) {
        when (clearDataState) {
            SettingsClearDataState.Succeeded, SettingsClearDataState.Failed -> {
                val success = clearDataState == SettingsClearDataState.Succeeded
                if (currentPage == SettingsPage.DataSync && isNavigationTop()) returnClearDataFocus?.invoke()
                if (dialogState == SettingsDialogState.ClearAllData) dialogState = SettingsDialogState.None
                feedback?.showToast(
                    resources.getString(if (success) R.string.sheets_v2_cleared else R.string.sheets_v2_clear_failed),
                    if (success) FeedbackKind.SUCCESS else FeedbackKind.ERROR,
                )
                viewModel.consumeClearDataResult(clearDataState)
            }
            else -> Unit
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.refreshAutoMuteDndAvailability()
        viewModel.refreshScheduleReliabilityAvailability()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        // 外层导航也可能保留设置页做退场动画，只有本次可见请求可以打开学期弹窗。
        semesterDialogRequest = null
    }

    val calendarExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/calendar")
    ) { uri: Uri? ->
        val visit = calendarPickerVisit
        calendarPickerVisit = null
        if (uri != null && ownsVisit(SettingsPage.DataSync, visit)) {
            viewModel.exportIcs(uri.toString())
        }
    }

    // 监听日历导出结果
    LaunchedEffect(calendarExportState) {
        if (calendarExportState.success != null) {
            feedback?.showToast(calendarExportState.message,
                if (calendarExportState.success == true) FeedbackKind.SUCCESS else FeedbackKind.ERROR)
            viewModel.resetCalendarExportState()
        }
    }

    LaunchedEffect(viewModel, resources, feedback) {
        viewModel.credentialBindingEvents.collect { event ->
            val message = when (event) {
                CredentialBindingUiEvent.Saved -> R.string.sync_credentials_saved
                CredentialBindingUiEvent.Cleared -> R.string.sync_credentials_cleared
                CredentialBindingUiEvent.Rejected -> R.string.sync_credentials_rejected
                CredentialBindingUiEvent.Inconsistent -> R.string.sync_credentials_inconsistent
            }
            val kind = when (event) {
                CredentialBindingUiEvent.Saved, CredentialBindingUiEvent.Cleared -> FeedbackKind.SUCCESS
                CredentialBindingUiEvent.Rejected, CredentialBindingUiEvent.Inconsistent -> FeedbackKind.ERROR
            }
            feedback?.showToast(resources.getString(message), kind)
        }
    }

    LaunchedEffect(viewModel, resources, feedback) {
        viewModel.uiEvents.collect {
            showError(R.string.settings_operation_failed)
        }
    }

    // 每次 WebDAV 操作都可以提示，相同结果仍保留独立的交付。
    var verifiedWebDavUploadTime by remember(webDavCredentials) { mutableStateOf<Long?>(null) }
    LaunchedEffect(viewModel, feedback, webDavCredentials) {
        viewModel.webDavMessages.collect { event ->
            val result = event.result
            if (event.uploadCompleted && result.success && result === viewModel.webDavActionResult.value) {
                verifiedWebDavUploadTime = result.remoteLastModified
            }
            feedback?.showToast(
                result.message,
                if (result.success) FeedbackKind.SUCCESS else FeedbackKind.ERROR,
                placement = if (event.uploadCompleted && result.success) DawnToastPlacement.Bottom else DawnToastPlacement.Top,
            )
        }
    }

    val wallpaperLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        val visit = wallpaperPickerVisit
        wallpaperPickerVisit = null
        if (uri != null && ownsVisit(SettingsPage.Appearance, visit)) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (e: Exception) {
                e.printStackTrace()
            }
            viewModel.setWallpaperUri(uri.toString())
        }
    }

    // 导出备份：通过 SAF 创建文件
    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        val visit = backupExportVisit
        backupExportVisit = null
        if (uri != null && ownsVisit(SettingsPage.DataSync, visit) && canOperateLocalBackup()) {
            viewModel.exportLocalBackup(uri.toString())
        }
    }

    // 导入备份：通过 SAF 选择文件
    val importBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        val visit = backupImportVisit
        backupImportVisit = null
        if (uri != null && ownsVisit(SettingsPage.DataSync, visit) && canOperateLocalBackup()) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {
            }
            viewModel.loadLocalBackupPreview(uri.toString())
        }
    }

    fun exportBackup() {
        if (!canOperateLocalBackup() || backupExportVisit != null || backupImportVisit != null) return
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.getDefault()).format(Date())
        backupExportVisit = pageVisit
        try {
            exportBackupLauncher.launch("DawnCourse_Backup_$timestamp.json")
        } catch (_: Exception) {
            backupExportVisit = null
            showError(R.string.settings_file_picker_failed)
        }
    }

    fun importBackup() {
        if (!canOperateLocalBackup() || backupExportVisit != null || backupImportVisit != null) return
        backupImportVisit = pageVisit
        try {
            importBackupLauncher.launch(arrayOf("application/json"))
        } catch (_: Exception) {
            backupImportVisit = null
            showError(R.string.settings_file_picker_failed)
        }
    }

    // 授权返回只处理发起请求的访问；同一访问可跨 Activity 重建恢复。
    var pendingNotificationAction by rememberSaveable { mutableStateOf<NotificationPermissionAction?>(null) }
    var pendingNotificationVisit by rememberSaveable { mutableStateOf<Long?>(null) }
    var blockedNotificationAction by rememberSaveable(pageVisit) { mutableStateOf<NotificationPermissionAction?>(null) }
    var dismissedNotificationIssue by rememberSaveable(pageVisit) { mutableStateOf<CourseStatusNotificationAvailability?>(null) }
    var notificationAvailability by remember(pageVisit) { mutableStateOf<CourseStatusNotificationAvailability?>(null) }
    val notificationIssue = notificationAvailability?.settingsBlockingReason(
        blockedNotificationAction, settings.enableClassReminder, settings.enablePersistentNotification,
    )?.takeUnless { it == dismissedNotificationIssue }

    fun updateNotificationAvailability(availability: CourseStatusNotificationAvailability) {
        if (notificationAvailability != null && notificationAvailability != availability) dismissedNotificationIssue = null
        notificationAvailability = availability
        blockedNotificationAction = blockedNotificationAction?.takeIf { availability.blockingReasonFor(it) != null }
    }

    LaunchedEffect(currentPage, pageVisit, context) {
        if (currentPage == SettingsPage.Notification) {
            updateNotificationAvailability(CourseStatusNotificationAvailabilityHelper.resolve(context))
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (currentPage == SettingsPage.Notification) {
            updateNotificationAvailability(CourseStatusNotificationAvailabilityHelper.resolve(context))
        }
    }

    fun applyNotificationPermission(action: NotificationPermissionAction) {
        val availability = CourseStatusNotificationAvailabilityHelper.resolve(context)
        val issue = availability.blockingReasonFor(action)
        updateNotificationAvailability(availability)
        blockedNotificationAction = action.takeIf { issue != null }
        when (action) {
            NotificationPermissionAction.ClassReminder -> if (issue == null) viewModel.setEnableClassReminder(true)
            NotificationPermissionAction.CourseStatus -> viewModel.setEnablePersistentNotification(issue == null)
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted: Boolean ->
        val action = pendingNotificationAction
        val visit = pendingNotificationVisit
        pendingNotificationAction = null
        pendingNotificationVisit = null
        if (action != null && ownsVisit(SettingsPage.Notification, visit)) {
            if (isGranted) applyNotificationPermission(action)
            else {
                updateNotificationAvailability(CourseStatusNotificationAvailability.APP_NOTIFICATIONS_DISABLED)
                blockedNotificationAction = action
            }
        }
    }

    fun checkAndRequestNotificationPermission(action: NotificationPermissionAction) {
        dismissedNotificationIssue = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            androidx.core.content.ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            if (pendingNotificationAction != null) return
            pendingNotificationAction = action
            pendingNotificationVisit = pageVisit
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            applyNotificationPermission(action)
        }
    }

    fun openSemesterDialog(ownsPage: () -> Boolean) {
        if (!ownsPage() || lifecycle.currentState != Lifecycle.State.RESUMED) return
        val semester = currentSemester
        if (semester == null) return
        val active = viewModel.activeTimetableContext.value
        if (active == null || active.semester != semester || viewModel.currentSemester.value != semester) return
        val request = Any()
        semesterDialogRequest = request
        viewModel.getMaxCourseWeek(semester) { result ->
            if (semesterDialogRequest !== request) return@getMaxCourseWeek
            semesterDialogRequest = null
            result.getOrNull()?.let { maxWeek ->
                val editor = SettingsSemesterEditor(semester, active.profile.uuid, maxWeek)
                if (ownsPage() && lifecycle.currentState == Lifecycle.State.RESUMED &&
                    editor.matches(viewModel.activeTimetableContext.value, viewModel.currentSemester.value)
                ) {
                    semesterEditor = editor
                }
            }
        }
    }

    fun openExternal(intent: Intent, failureMessage: Int) {
        runCatching { context.startActivity(intent) }
            .onFailure { showError(failureMessage) }
    }

    fun openRepository() = openExternal(
        Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/HF-CYGG/Dawn-Course")),
        R.string.settings_open_link_failed,
    )

    fun openLicense() = openExternal(
        Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/HF-CYGG/Dawn-Course/blob/main/LICENSE")),
        R.string.settings_open_link_failed,
    )

    fun setClassReminder(enabled: Boolean) {
        if (enabled) checkAndRequestNotificationPermission(NotificationPermissionAction.ClassReminder)
        else {
            if (blockedNotificationAction == NotificationPermissionAction.ClassReminder) blockedNotificationAction = null
            viewModel.setEnableClassReminder(false)
        }
    }

    fun setCourseStatusNotification(enabled: Boolean) {
        if (enabled) checkAndRequestNotificationPermission(NotificationPermissionAction.CourseStatus)
        else {
            if (blockedNotificationAction == NotificationPermissionAction.CourseStatus) blockedNotificationAction = null
            viewModel.setEnablePersistentNotification(false)
        }
    }

    fun pickWallpaper() {
        if (wallpaperPickerVisit != null) return
        wallpaperPickerVisit = pageVisit
        try {
            wallpaperLauncher.launch(arrayOf("image/*"))
        } catch (e: Exception) {
            wallpaperPickerVisit = null
            showError(R.string.settings_wallpaper_picker_failed)
        }
    }

    fun exportCalendar() {
        if (calendarPickerVisit != null) return
        val semester = currentSemester ?: return
        try {
            calendarPickerVisit = pageVisit
            calendarExportLauncher.launch("DawnCourse_${semester.name}.ics")
        } catch (e: Exception) {
            calendarPickerVisit = null
            showError(R.string.settings_file_picker_failed)
        }
    }

    val packageInfo = remember(context) {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0)
        }.getOrNull()
    }
    val versionName = packageInfo?.versionName.orEmpty()
    val versionCode = packageInfo?.let(PackageInfoCompat::getLongVersionCode) ?: 0L
    val firstInstallTimeMillis = packageInfo?.firstInstallTime ?: 0L
    val lastUpdateTimeMillis = packageInfo?.lastUpdateTime ?: 0L
    val surfaces = rememberDawnSettingsSurfacePalette()
    val aboutPalette = rememberDawnUpdatePalette()
    val syncPalette = rememberDawnSyncBackupPalette()
    val syncChrome = currentPage.isSyncPage
    val locale = LocalConfiguration.current.locales[0]
    // 文案引用验证过的当前备份时间，历史恢复及其他来源的同步时间不参与。
    val currentRemoteBackupTime = webDavPreview.verifiedLatestEntry()?.lastModifiedMillis
    val lastSuccess = (currentRemoteBackupTime ?: verifiedWebDavUploadTime)
        ?.takeIf { webDavCredentials != null && it > 0 }
    val successToday = lastSuccess != null && DateUtils.isToday(lastSuccess)
    val formattedSuccess = remember(lastSuccess, successToday, locale) {
        lastSuccess?.let {
            val formatter = if (successToday) DateFormat.getTimeInstance(DateFormat.SHORT, locale)
            else DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale)
            formatter.format(Date(it))
        }
    }
    val webDavLastSuccess = if (successToday && formattedSuccess != null) {
        stringResource(R.string.sync_home_webdav_today, formattedSuccess)
    } else formattedSuccess
    val layoutDirection = LocalLayoutDirection.current
    val layers = pageMotion.layers
    val haptic = LocalHapticFeedback.current
    // 根导航退场期间栈顶已改变，但其生命周期可能仍是 STARTED；仅在仍有子页时拦截返回，避免退出设置前的第二次返回被吞掉。
    val handlesBack = isNavigationTop() && pageStack.size > 1
    val predictiveBack = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
    val backBlockedForDisplay = when (currentPage) {
        SettingsPage.DataSync -> localBackupState.isProcessing || localBackupPreviewState.isLoading ||
            clearDataState == SettingsClearDataState.Clearing
        SettingsPage.TeachingDayRules -> teachingDaySaving
        SettingsPage.WebDavSync -> webDavBusy
        else -> false
    }
    BackHandler(enabled = handlesBack && !predictiveBack, onBack = ::goBack)
    PredictiveBackHandler(enabled = handlesBack && predictiveBack) { events ->
        val page = currentPage
        val parent = pageStack.getOrNull(pageStack.lastIndex - 1)
        val visit = pageVisit
        if (!isNavigationTop() || parent == null || !canLeavePage() || !pageMotion.canPop(page)) {
            // 忙碌时仍接收并结束系统手势，避免下游返回回调退出整个设置。
            events.collect {}
        } else {
            semesterDialogRequest = null
            val pair = pageMotion.beginBack(parent, page)
            var committed = false
            try {
                var thresholdReached = false
                events.collect {
                    pageMotion.followBack(pair, it.progress)
                    if (!thresholdReached && it.progress >= 0.5f) {
                        thresholdReached = true
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                }
                if (isNavigationTop() && canLeavePage() && pageVisit == visit && currentPage == page) {
                    commitPop()
                    committed = true
                }
            } finally {
                pageMotion.finishBack(pair, committed)
            }
        }
    }

    // 顶栏固定使用页面色并在子页转场时平滑插值，避免只有正文运动而顶栏 0ms 跳变。
    Scaffold(
        containerColor = if (syncChrome) syncPalette.surfaceL0 else surfaces.page,
        topBar = {
            SettingsTransitionTopAppBar(
                currentPage = currentPage,
                layers = layers,
                pageMotion = pageMotion,
                surfacesPage = surfaces.page,
                surfacesInk = surfaces.onSurface,
                aboutPage = aboutPalette.surfaceL0,
                aboutInk = aboutPalette.textPrimary,
                syncPage = syncPalette.surfaceL0,
                syncInk = syncPalette.textPrimary,
                layoutDirection = layoutDirection,
                navigationEnabled = !backBlockedForDisplay && canLeavePage() &&
                    (layers == null || pageMotion.canPop(currentPage)),
                onBack = ::goBack,
                actions = {
                    val target = activeTeachingTarget
                    val visit = pageVisit
                    val showAdd = currentPage == SettingsPage.TeachingDayRules && layers == null &&
                        target != null && target.policy.teachingDayOverrides.isNotEmpty()
                    // 仅做透明度淡入淡出，避免末帧按钮突然出现并挤压标题宽度。
                    AnimatedVisibility(
                        visible = showAdd,
                        enter = fadeIn(DawnMotionTokens.quickFloatTween(reducedMotion)),
                        exit = fadeOut(DawnMotionTokens.quickFloatTween(reducedMotion)),
                    ) {
                        if (target != null) {
                            FilledTonalButton(
                                onClick = {
                                    if (ownsVisit(SettingsPage.TeachingDayRules, visit)) viewModel.editTeachingDay(visit, target)
                                },
                                enabled = !teachingDaySaving,
                                modifier = Modifier.padding(end = 8.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp),
                            ) {
                                Icon(Icons.Default.Add, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.profile_v2_rules_add_short))
                            }
                        }
                    }
                },
            )
        },
    ) { insets ->
        Box(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets).imePadding().clipToBounds()) {
            val visiblePages = if (layers == null) listOf(currentPage) else listOf(layers.parent, layers.child)
            for (page in visiblePages) key(page) {
                val visit = pageVisit.takeIf { currentPage == page }
                val ownsPage = remember(page, visit) { { ownsVisit(page, visit) } }
                val visual = if (layers == null) Modifier
                    else pageMotion.movePage(page == layers.child, layoutDirection, layers)
                SettingsPageLayer(active = ownsPage(), visualModifier = visual) {
                    val pageColor = when {
                        page.isSyncPage -> syncPalette.surfaceL0
                        page == SettingsPage.About -> aboutPalette.surfaceL0
                        else -> surfaces.page
                    }
                    BoxWithConstraints(Modifier.fillMaxSize().background(pageColor)) {
                        val aboutMinHeight = (maxHeight - 26.dp).coerceAtLeast(0.dp)
                        fun guard(action: () -> Unit): () -> Unit = { if (ownsPage()) action() }
                        fun openTimetableDialog(action: () -> Unit) {
                            if (ownsPage()) {
                                semesterDialogRequest = null
                                action()
                            }
                        }

                        pageStates.SaveableStateProvider(page) {
                            CompositionLocalProvider(LocalSettingsPageInteraction provides ownsPage) {
                                val pageOwnsScrolling = page == SettingsPage.Appearance || page == SettingsPage.CardAppearance ||
                                    page == SettingsPage.SectionTimes || page.editsCalendar
                                SettingsPageLayout(
                                    scroll = !pageOwnsScrolling,
                                    pageScroll = pageScroll,
                                    about = page == SettingsPage.About,
                                    sync = page.isSyncPage,
                                ) {
                                    when (page) {
                                        SettingsPage.Home -> {
                                            SettingsHome(
                                                settings = settings,
                                                timetable = activeTimetableContext,
                                                currentSemester = currentSemester,
                                                boundProvider = boundProvider,
                                                lastSyncDesc = lastSyncDesc,
                                                autoMuteDndCapability = autoMuteDndCapability,
                                                scheduleReliabilityAvailability = scheduleReliabilityAvailability,
                                                versionName = versionName,
                                                hasAvailableUpdate = hasAvailableUpdate,
                                                onOpenProfileManager = guard(onOpenProfileManager),
                                                onOpenTransfer = onOpenTransfer?.let { guard(it) },
                                                onOpenCollaboration = onOpenCollaboration?.let { guard(it) },
                                                onOpenSmartAlarm = onOpenSmartAlarmFromHome?.let { guard(it) },
                                                onOpenPage = { if (ownsPage()) navigateToPage(it) },
                                            )
                                        }
                                        SettingsPage.Timetable -> {
                                            if (activeTimetableContext?.let { it.semester == null } == true) {
                                                SettingsNoSemesterBanner(guard(onOpenProfileManager))
                                            }
                                            SettingsTimetableSection(
                                                settings = settings,
                                                currentSemester = currentSemester,
                                                viewModel = viewModel,
                                                onOpenSemester = { openSemesterDialog(ownsPage) },
                                                onOpenSectionTime = guard { navigateToPage(SettingsPage.SectionTimes) },
                                                calendarTarget = activeCalendar?.takeIf { it.matchesActiveScope(activeTimetableContext, currentSemester) },
                                                onOpenCalendar = { target ->
                                                    if (ownsPage()) navigateToCalendar(SettingsPage.SemesterCalendar, target)
                                                },
                                                onOpenTeachingDays = { target ->
                                                    if (ownsPage()) navigateToCalendar(SettingsPage.TeachingDayRules, target)
                                                },
                                                onOpenBatchUpdate = { openTimetableDialog { dialogState = SettingsDialogState.BatchUpdateDuration } },
                                                hasWidgetInstances = hasWidgetInstances,
                                                showWidgetManualAddHint = showWidgetManualAddHint,
                                                onAddWidget = guard(onAddWidget),
                                                onRefreshWidget = onRefreshWidget?.let { guard(it) },
                                                onConfigureWidget = onConfigureWidget?.let { guard(it) },
                                            )
                                        }
                                        SettingsPage.SectionTimes -> SectionTimesSettingsPage(
                                            settings = settings,
                                            onSaveTimes = { times -> if (ownsPage()) viewModel.setSectionTimes(times) },
                                        )
                                        SettingsPage.SemesterCalendar -> {
                                            val target = calendarTarget ?: restoredCalendar
                                            if (target == null) {
                                                val restoring = calendarKey != null && activeCalendar == null &&
                                                    (activeTimetableContext == null || activeTimetableContext?.semester != null)
                                                CalendarEditorUnavailable(restoring)
                                            } else key(calendarVisit) {
                                                SemesterCalendarSettingsPage(
                                                    target = target,
                                                    settings = settings,
                                                    onDismiss = guard(::goBack),
                                                    onSave = { defaults, dated ->
                                                        persistCalendarEditor(ownsPage) { viewModel.saveCalendarTimes(target, defaults, dated) }
                                                    },
                                                )
                                            }
                                        }
                                        SettingsPage.TeachingDayRules -> {
                                            val target = activeTeachingTarget
                                            if (target == null) {
                                                if (activeTimetableContext?.let { it.semester == null } == true) {
                                                    SettingsNoSemesterBanner(guard(onOpenProfileManager))
                                                } else CalendarEditorUnavailable(restoring = true)
                                            } else {
                                                val error = teachingDayError?.takeIf { it.visit == visit && it.target.sameScope(target) }
                                                TeachingDayRulesSettingsPage(
                                                    target = target, saving = teachingDaySaving, error = error?.error,
                                                    onAdd = guard { viewModel.editTeachingDay(pageVisit, target) },
                                                    onEdit = { if (ownsPage()) viewModel.editTeachingDay(pageVisit, target, it) },
                                                    onRemove = { rule ->
                                                        if (ownsPage()) {
                                                            teachingDayError = null
                                                            viewModel.removeTeachingDay(pageVisit, target, rule, teachingDayUndoTimeout(context))
                                                        }
                                                    },
                                                    onDismissError = guard { teachingDayError = null },
                                                )
                                                val editor = teachingDayEditor?.takeIf {
                                                    it.visit == visit && it.target.sameScope(target)
                                                }
                                                if (editor != null && ownsPage()) {
                                                    key(editor.session) {
                                                        TeachingDayRuleEditor(
                                                            editor = editor, latest = target, saving = teachingDaySaving,
                                                            onChange = { if (ownsPage()) viewModel.updateTeachingDayFields(editor, it) },
                                                            onDismiss = { viewModel.closeTeachingDayEditor(editor) },
                                                            onConfirm = { if (ownsPage()) viewModel.saveTeachingDay(editor) },
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        SettingsPage.Appearance -> SettingsAppearanceSection(
                                            settingsState = settingsState,
                                            viewModel = viewModel,
                                            pageScroll = pageScroll,
                                            onPickWallpaper = guard(::pickWallpaper),
                                            onOpenCardAppearance = guard { navigateToPage(SettingsPage.CardAppearance) },
                                        )
                                        SettingsPage.CardAppearance -> SettingsCardAppearancePage(settingsState, viewModel)
                                        SettingsPage.Notification -> {
                                            notificationIssue?.let { issue ->
                                                DawnInlineBanner(
                                                    kind = FeedbackKind.WARNING,
                                                    title = stringResource(if (issue == CourseStatusNotificationAvailability.CHANNEL_DISABLED)
                                                        R.string.course_status_channel_disabled else R.string.notification_permission_denied),
                                                    actionLabel = stringResource(R.string.sheets_v2_permission_grant),
                                                    onAction = guard {
                                                        if (!CourseStatusNotificationAvailabilityHelper.openSettings(context, issue)) {
                                                            showError(R.string.sheets_v2_open_settings_failed)
                                                        }
                                                    },
                                                    onDismiss = guard { dismissedNotificationIssue = issue },
                                                )
                                            }
                                            SettingsNotificationSection(
                                                settings = settings,
                                                viewModel = viewModel,
                                                autoMuteDndCapability = autoMuteDndCapability,
                                                scheduleReliabilityAvailability = scheduleReliabilityAvailability,
                                                onSetClassReminder = { if (ownsPage()) setClassReminder(it) },
                                                onSetCourseStatusNotification = { if (ownsPage()) setCourseStatusNotification(it) },
                                                onRequestAutoMutePermission = guard { dialogState = SettingsDialogState.Permission },
                                                onOpenReminderDiagnostics = onOpenReminderDiagnostics?.let { guard(it) },
                                                onOpenSmartAlarm = onOpenSmartAlarm?.let { guard(it) },
                                                onOpenExactAlarmSettings = guard {
                                                    openExternal(
                                                        Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}")),
                                                        R.string.settings_exact_alarm_open_failed,
                                                    )
                                                },
                                                onOpenBatterySettings = guard {
                                                    openExternal(
                                                        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
                                                        R.string.settings_battery_open_failed,
                                                    )
                                                },
                                            )
                                        }
                                        SettingsPage.DataSync -> {
                                            val activeScope = activeTimetableContext?.let { active ->
                                                active.semester?.let { ScheduleScope(active.profile.uuid, it.id) }
                                            }
                                            SettingsDataSyncSection(
                                                boundProvider = boundProvider,
                                                webDavConnection = webDavConnection,
                                                webDavLastSuccess = webDavLastSuccess,
                                                eduPendingCount = eduPendingReview?.takeIf {
                                                    it.state == EduSyncState.CONFLICT_PENDING && it.invalidation == null &&
                                                        it.lease.target.scope == activeScope && it.lease.provider == boundProvider
                                                }?.reviewCount,
                                                clearDataFocus = clearDataFocus,
                                                bindingFocus = syncBindingFocus,
                                                legacyUnbindTarget = eduUnbindTarget?.takeIf {
                                                    it.matches(activeTimetableContext, boundProvider)
                                                },
                                                onOpenClearData = {
                                                    if (ownsPage() && canOperateLocalBackup()) {
                                                        dialogState = SettingsDialogState.ClearAllData
                                                    }
                                                },
                                                onOpenLegacyUnbind = { visibleTarget ->
                                                    if (ownsPage() && isNavigationTop() && canOperateLocalBackup() &&
                                                        dialogState == SettingsDialogState.None && !showEduBindingSheet &&
                                                        viewModel.canUnbindEduCredentials(visibleTarget)
                                                    ) {
                                                        dialogState = SettingsDialogState.UnbindConfirm(visibleTarget)
                                                    }
                                                },
                                                onOpenBinding = guard { if (canOperateLocalBackup()) showEduBindingSheet = true },
                                                onOpenWebDav = guard {
                                                    if (canOperateLocalBackup()) {
                                                        navigateToPage(SettingsPage.WebDavSync)
                                                        viewModel.refreshWebDavRemoteInfo()
                                                    }
                                                },
                                                localBackupContent = {
                                                    val visiblePreview = localBackupPreviewState
                                                    LocalBackupSection(
                                                        state = localBackupState,
                                                        previewState = visiblePreview,
                                                        onExport = guard(::exportBackup),
                                                        onImport = guard(::importBackup),
                                                        onConfirmImport = { mode ->
                                                            val uri = visiblePreview.pendingUri
                                                            if (ownsPage() && canOperateLocalBackup() &&
                                                                viewModel.localBackupPreviewState.value === visiblePreview &&
                                                                visiblePreview.success == true && uri != null
                                                            ) {
                                                                viewModel.importLocalBackup(uri, mode)
                                                            }
                                                        },
                                                    )
                                                },
                                                onExportCalendar = guard { if (canOperateLocalBackup()) exportCalendar() }.takeIf { currentSemester != null },
                                                onOpenEduSync = onOpenEduSync?.let { open ->
                                                    guard { if (canOperateLocalBackup()) open() }
                                                },
                                            )
                                        }
                                        SettingsPage.WebDavSync -> WebDavSyncSettingsPage(
                                            settings = settings,
                                            credentials = webDavCredentials,
                                            remotePreview = webDavPreview,
                                            actionResult = webDavActionResult,
                                            archivedId = webDavArchiveId,
                                            busy = webDavBusy,
                                            isBusy = { viewModel.webDavBusy.value },
                                            context = context,
                                            connectionState = webDavConnectionState,
                                            catalog = webDavCatalog,
                                            onSave = { server, username, password, onSaved ->
                                                if (ownsPage()) viewModel.saveWebDavCredentials(server, username, password, guard(onSaved))
                                            },
                                            onClear = guard { viewModel.clearWebDavCredentials() },
                                            onToggleAutoSync = { if (ownsPage()) viewModel.setEnableWebDavAutoSync(it) },
                                            onSetAutoSyncMode = { if (ownsPage()) viewModel.setWebDavAutoSyncMode(it) },
                                            onSetAutoSyncFixedAt = { if (ownsPage()) viewModel.setWebDavAutoSyncFixedAt(it) },
                                            onSetAutoSyncIntervalValue = { if (ownsPage()) viewModel.setWebDavAutoSyncIntervalValue(it) },
                                            onSetAutoSyncIntervalUnit = { if (ownsPage()) viewModel.setWebDavAutoSyncIntervalUnit(it) },
                                            onSetAutoSyncWifiOnly = { if (ownsPage()) viewModel.setWebDavAutoSyncWifiOnly(it) },
                                            onRefreshConnection = guard { viewModel.refreshWebDavConnection() },
                                            onLoadCatalog = guard { viewModel.loadWebDavBackupCatalog() },
                                            onPreviewBackup = { if (ownsPage()) viewModel.previewWebDavBackup(it) },
                                            onUpload = { if (ownsPage()) viewModel.uploadWebDavBackup(it) },
                                            onDismissUpload = { if (ownsPage()) viewModel.dismissWebDavUpload(it) },
                                            onDownload = { confirmed, mode ->
                                                if (ownsPage()) viewModel.downloadWebDavBackup(confirmed, mode)
                                            },
                                        )
                                        SettingsPage.About -> SettingsAboutPage(
                                            versionName = versionName,
                                            qqGroup = qqGroup,
                                            minHeight = aboutMinHeight,
                                            updateState = aboutUpdateState,
                                            onShowCurrentVersion = { ownsPage() && onShowCurrentVersion() },
                                            onCheckUpdate = guard(onCheckUpdate),
                                            onRepoClick = guard(::openRepository),
                                            onLicenseClick = guard(::openLicense),
                                            updateCheckFocusRequester = updateCheckFocusRequester,
                                            updateVersionFocusRequester = updateVersionFocusRequester,
                                            versionCode = versionCode,
                                            firstInstallTimeMillis = firstInstallTimeMillis,
                                            lastUpdateTimeMillis = lastUpdateTimeMillis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (!syncChrome) {
                val topEdgeColor = if (currentPage == SettingsPage.About) aboutPalette.surfaceL0 else surfaces.page
                Box(
                    Modifier.fillMaxWidth().height(16.dp).background(
                        Brush.verticalGradient(listOf(topEdgeColor, topEdgeColor.copy(alpha = 0f))),
                    ),
                )
            }
        }
    }

    SettingsDialogManager(
        dialogState = if (clearDataDialogVisible) SettingsDialogState.ClearAllData else dialogState,
        settings = settings,
        viewModel = viewModel,
        context = context,
        clearDataBusy = clearDataState == SettingsClearDataState.Clearing,
        clearDataFocus = clearDataFocus,
        bindingFocus = syncBindingFocus,
        onDismiss = { dialogState = SettingsDialogState.None },
    )

    if (showEduBindingSheet && isNavigationTop()) {
        EduAccountBindingSheet(
            onDismiss = { showEduBindingSheet = false },
            viewModel = viewModel,
            returnFocusRequester = syncBindingFocus,
        )
    }

    semesterEditor?.let { editor ->
        val visit = pageVisit
        SemesterSettingsDialog(
            initialName = editor.target.name,
            initialWeeks = editor.target.weekCount,
            initialStartDate = editor.target.startDate,
            maxCourseWeek = editor.maxCourseWeek,
            onDismissRequest = { if (semesterEditor === editor) semesterEditor = null },
            onSave = { name, weeks, startDate ->
                if (semesterEditor !== editor || !ownsVisit(SettingsPage.Timetable, visit) ||
                    !editor.matches(viewModel.activeTimetableContext.value, viewModel.currentSemester.value)
                ) {
                    Result.failure(IllegalStateException())
                } else {
                    viewModel.saveSemesterMetadata(editor.target, name, weeks, startDate)
                }
            },
        )
    }
}

/** 在窗口侧读取辅助技术时限。VM 按该时限为同一次删除固定截止时间。 */
private fun teachingDayUndoTimeout(context: Context): Long {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return TEACHING_DAY_UNDO_DURATION_MS
    val accessibility = context.getSystemService(AccessibilityManager::class.java) ?: return TEACHING_DAY_UNDO_DURATION_MS
    val flags = AccessibilityManager.FLAG_CONTENT_ICONS or AccessibilityManager.FLAG_CONTENT_TEXT or
        AccessibilityManager.FLAG_CONTENT_CONTROLS
    return accessibility.getRecommendedTimeoutMillis(TEACHING_DAY_UNDO_DURATION_MS.toInt(), flags)
        .toLong().coerceAtLeast(TEACHING_DAY_UNDO_DURATION_MS)
}

/** 仅在已读到活动课表且确实没有学期时显示可恢复入口。 */
@Composable
private fun SettingsNoSemesterBanner(onOpenProfileManager: () -> Unit) {
    DawnInlineBanner(
        kind = FeedbackKind.WARNING,
        title = stringResource(R.string.settings_no_semester_hint),
        actionLabel = stringResource(R.string.profile_management_title),
        onAction = onOpenProfileManager,
    )
}

@Composable
private fun CalendarEditorUnavailable(restoring: Boolean) {
    if (restoring) {
        Text(stringResource(R.string.profile_management_loading))
    } else {
        Text(stringResource(R.string.settings_navigation_calendar_target_changed))
    }
}

/** 仅在顶栏作用域内读取转场进度，让背景色、前景色与高度平滑过渡且不触发正文重组。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsTransitionTopAppBar(
    currentPage: SettingsPage,
    layers: SettingsPageMotion.Layers?,
    pageMotion: SettingsPageMotion,
    surfacesPage: Color,
    surfacesInk: Color,
    aboutPage: Color,
    aboutInk: Color,
    syncPage: Color,
    syncInk: Color,
    layoutDirection: androidx.compose.ui.unit.LayoutDirection,
    navigationEnabled: Boolean,
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit,
) {
    fun pageColor(page: SettingsPage): Color = when {
        page.isSyncPage -> syncPage
        page == SettingsPage.About -> aboutPage
        else -> surfacesPage
    }
    fun pageInk(page: SettingsPage): Color = when {
        page.isSyncPage -> syncInk
        page == SettingsPage.About -> aboutInk
        else -> surfacesInk
    }
    // 统一所有设置页顶栏高度，消除 Home 与 DataSync 等页面切换时的首帧高度跳变。
    val expandedHeight = TopAppBarDefaults.TopAppBarExpandedHeight
    val contentColor = pageInk(currentPage)

    TopAppBar(
        modifier = Modifier.drawBehind {
            // 底色插值下沉到绘制阶段读取 progress，避免 120Hz 转场帧引发顶栏与 Scaffold 重组。
            val bg = if (layers == null) {
                pageColor(currentPage)
            } else {
                lerpColor(pageColor(layers.parent), pageColor(layers.child), pageMotion.progress.coerceIn(0f, 1f))
            }
            drawRect(bg)
        },
        title = {
            // 固定最小高度并垂直居中，避免不同字号标题在 layers 切换时上下跳动。
            Box(
                Modifier.fillMaxWidth().heightIn(min = 32.dp).clipToBounds(),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (layers == null) {
                    SettingsPageTitle(currentPage, active = true)
                } else {
                    SettingsPageTitle(layers.parent, active = false, modifier = pageMotion.moveTitle(false, layoutDirection))
                    SettingsPageTitle(layers.child, active = false, modifier = pageMotion.moveTitle(true, layoutDirection))
                }
            }
        },
        navigationIcon = {
            IconButton(enabled = navigationEnabled, onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.settings_back))
            }
        },
        actions = actions,
        expandedHeight = expandedHeight,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = Color.Transparent,
            scrolledContainerColor = Color.Transparent,
            titleContentColor = contentColor,
            navigationIconContentColor = contentColor,
        ),
    )
}

@Composable
private fun SettingsPageTitle(page: SettingsPage, active: Boolean, modifier: Modifier = Modifier) {
    Text(
        text = stringResource(page.titleRes()),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        fontWeight = FontWeight.SemiBold,
        fontSize = when {
            page == SettingsPage.Home -> 24.sp
            page.isSyncPage -> 18.sp
            else -> 17.sp
        },
        modifier = Modifier.fillMaxWidth().then(modifier).then(
            if (active) Modifier.semantics { heading() }
            else Modifier.clearAndSetSemantics { hideFromAccessibility() },
        ),
    )
}

/** 页栈状态容器按页保存滚动位置，宽屏收拢表单阅读宽度。 */
@Composable
private fun SettingsPageLayout(
    scroll: Boolean,
    pageScroll: NestedScrollConnection,
    about: Boolean = false,
    sync: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val inset = if (about || sync) 16.dp else rememberListInsets()
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val page = Modifier.widthIn(max = 632.dp).fillMaxSize()
        val arrangement = Arrangement.spacedBy(when {
            about -> 0.dp
            sync -> 18.dp
            else -> 26.dp
        })
        if (scroll) {
            val padding = when {
                sync -> PaddingValues(start = inset, top = 6.dp, end = inset, bottom = 28.dp)
                about -> PaddingValues(start = inset, top = 10.dp, end = inset, bottom = 16.dp)
                else -> PaddingValues(inset)
            }
            SettingsScrollableColumn(pageScroll, page, padding, arrangement, content)
        } else {
            Column(
                modifier = page.padding(start = inset, end = inset, top = inset),
                verticalArrangement = arrangement,
                content = content,
            )
        }
    }
}

private val SettingsPage.isSyncPage: Boolean
    get() = this == SettingsPage.DataSync || this == SettingsPage.WebDavSync

@Composable
internal fun SettingsScrollableColumn(
    pageScroll: NestedScrollConnection,
    modifier: Modifier,
    padding: PaddingValues,
    verticalArrangement: Arrangement.Vertical,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scrollState = rememberScrollState()
    val interactive = LocalSettingsPageInteraction.current()
    LaunchedEffect(interactive) {
        if (!interactive) scrollState.stopScroll(MutatePriority.PreventUserInput)
    }
    Column(
        modifier = modifier.nestedScroll(pageScroll).verticalScroll(scrollState, enabled = interactive).padding(padding),
        verticalArrangement = verticalArrangement,
        content = content,
    )
}

private fun SettingsPage.titleRes(): Int = when (this) {
    SettingsPage.Home -> R.string.settings_title
    SettingsPage.Timetable -> R.string.settings_page_timetable
    SettingsPage.SectionTimes -> R.string.settings_global_times
    SettingsPage.SemesterCalendar -> R.string.profile_v2_calendar_title
    SettingsPage.TeachingDayRules -> R.string.profile_v2_rules_title
    SettingsPage.Appearance -> R.string.settings_navigation_appearance
    SettingsPage.CardAppearance -> R.string.settings_appearance_details
    SettingsPage.Notification -> R.string.settings_page_notification
    SettingsPage.DataSync -> R.string.settings_navigation_sync
    SettingsPage.WebDavSync -> R.string.settings_webdav_sync
    SettingsPage.About -> R.string.settings_page_about
}

/** 首页汇总当前课表、提醒可用性与各分类入口。 */
@Composable
private fun SettingsHome(
    settings: AppSettings,
    timetable: ActiveTimetableContext?,
    currentSemester: Semester?,
    boundProvider: SyncProviderType?,
    lastSyncDesc: String,
    autoMuteDndCapability: AutoMuteDndCapability,
    scheduleReliabilityAvailability: ScheduleReliabilityAvailability,
    versionName: String,
    hasAvailableUpdate: Boolean,
    onOpenProfileManager: () -> Unit,
    onOpenPage: (SettingsPage) -> Unit,
    onOpenTransfer: (() -> Unit)?,
    onOpenCollaboration: (() -> Unit)?,
    onOpenSmartAlarm: (() -> Unit)?,
) {
    val needsNotificationCheck = !scheduleReliabilityAvailability.exactAlarmAvailable ||
        (settings.enableAutoMute && autoMuteDndCapability.shouldRequestPolicyAccess)
    CurrentTimetableCard(
        title = stringResource(R.string.profile_management_current_profile),
        timetable = timetable,
        onClick = onOpenProfileManager,
    )
    PreferenceCategory(title = stringResource(R.string.settings_navigation_timetable_group)) {
        SettingsCategoryEntryRow(
            title = stringResource(SettingsPage.Timetable.titleRes()),
            value = currentSemester?.name ?: stringResource(R.string.profile_management_no_semester),
            icon = { Icon(Icons.Default.DateRange, null) },
            tone = SettingsIconTone.Timetable,
            onClick = { onOpenPage(SettingsPage.Timetable) },
            showDivider = true,
        )
        SettingsCategoryEntryRow(
            title = stringResource(SettingsPage.Appearance.titleRes()),
            value = settingsThemeLabel(settings.themeMode),
            icon = { Icon(Icons.Default.Palette, null) },
            tone = SettingsIconTone.Appearance,
            onClick = { onOpenPage(SettingsPage.Appearance) },
            showDivider = true,
        )
        SettingsCategoryEntryRow(
            title = stringResource(SettingsPage.Notification.titleRes()),
            icon = { Icon(Icons.Default.Notifications, null) },
            tone = SettingsIconTone.Notification,
            onClick = { onOpenPage(SettingsPage.Notification) },
            status = if (needsNotificationCheck) {
                { SettingsHealthPill(available = false, checkLabel = true) }
            } else null,
        )
    }
    if (onOpenTransfer != null || onOpenCollaboration != null || onOpenSmartAlarm != null) {
        PreferenceCategory(title = stringResource(R.string.next_tools_group)) {
            if (onOpenTransfer != null) SettingsCategoryEntryRow(
                title = stringResource(R.string.next_transfer_title),
                icon = { Icon(Icons.Default.Share, null) },
                tone = SettingsIconTone.Data,
                onClick = onOpenTransfer,
                showDivider = onOpenCollaboration != null || onOpenSmartAlarm != null,
            )
            if (onOpenCollaboration != null) SettingsCategoryEntryRow(
                title = stringResource(R.string.next_availability_title),
                icon = { Icon(Icons.Default.Groups, null) },
                tone = SettingsIconTone.Appearance,
                onClick = onOpenCollaboration,
                showDivider = onOpenSmartAlarm != null,
            )
            if (onOpenSmartAlarm != null) SettingsCategoryEntryRow(
                title = stringResource(R.string.next_alarm_title),
                icon = { Icon(Icons.Default.Alarm, null) },
                tone = SettingsIconTone.Notification,
                onClick = onOpenSmartAlarm,
            )
        }
    }
    PreferenceCategory(title = stringResource(R.string.settings_home_data_group)) {
        SettingsCategoryEntryRow(
            title = stringResource(SettingsPage.DataSync.titleRes()),
            value = lastSyncDesc.ifBlank {
                if (boundProvider != null) stringResource(R.string.settings_account_bound, boundProvider.name)
                else stringResource(R.string.settings_account_unbound)
            },
            icon = { Icon(Icons.Default.CloudSync, null) },
            tone = SettingsIconTone.Data,
            onClick = { onOpenPage(SettingsPage.DataSync) },
            showDivider = true,
        )
        SettingsCategoryEntryRow(
            title = stringResource(SettingsPage.About.titleRes()),
            value = versionName,
            icon = { Icon(Icons.Default.Info, null) },
            tone = SettingsIconTone.About,
            onClick = { onOpenPage(SettingsPage.About) },
            status = if (hasAvailableUpdate) { { SettingsAvailableUpdatePill() } } else null,
        )
    }
}

/** 当前课表主卡连接已有多课表管理入口。 */
@Composable
private fun CurrentTimetableCard(title: String, timetable: ActiveTimetableContext?, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val surfaces = rememberDawnSettingsSurfacePalette()
    val shape = RoundedCornerShape(DawnDesignTokens.RadiusListGroup)
    val canInteract = LocalSettingsPageInteraction.current
    Surface(
        modifier = Modifier.fillMaxWidth().clip(shape).semantics { stateDescription = title }
            .dawnSettingsClickable(enabled = canInteract(), onClick = { if (canInteract()) onClick() }),
        shape = shape,
        color = surfaces.card,
        contentColor = surfaces.onSurface,
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                modifier = Modifier.size(40.dp),
                shape = RoundedCornerShape(12.dp),
                color = scheme.primaryContainer,
                contentColor = scheme.onPrimaryContainer,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.AutoMirrored.Filled.ListAlt, null, modifier = Modifier.size(22.dp))
                }
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = timetable?.profile?.name ?: stringResource(R.string.profile_management_loading),
                    style = MaterialTheme.typography.titleMedium.tabularNumbers(),
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (timetable != null) {
                    Text(
                        text = timetable.semester?.name ?: stringResource(R.string.profile_management_no_semester),
                        style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            DawnStatusPill(
                text = stringResource(R.string.settings_navigation_manage),
                containerColor = surfaces.inset,
                contentColor = scheme.onSurfaceVariant,
            )
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowForwardIos,
                contentDescription = null,
                tint = scheme.onSurfaceVariant,
                modifier = Modifier.size(12.dp),
            )
        }
    }
}
