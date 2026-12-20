package com.dawncourse.feature.settings

import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.filled.Check
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import com.dawncourse.core.ui.components.DawnStepperControl
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.dawncourse.core.domain.model.ActiveTimetableContext
import com.dawncourse.core.ui.feedback.DawnConfirmDialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.content.ClipData
import androidx.compose.material.icons.outlined.PersonOutline
import com.dawncourse.core.domain.model.WebDavBackupCatalog
import com.dawncourse.core.domain.model.WebDavBackupEntry
import com.dawncourse.core.ui.components.DawnSyncAccountItem
import com.dawncourse.core.ui.components.DawnUnfold
import com.dawncourse.core.ui.feedback.FeedbackKind
import com.dawncourse.core.ui.feedback.LocalDawnFeedback
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import androidx.compose.animation.AnimatedContent
import androidx.compose.ui.semantics.selected
import androidx.compose.animation.animateColorAsState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.sp
import com.dawncourse.core.domain.model.BackupRestoreMode
import com.dawncourse.core.ui.components.DawnSyncConnectionIndicator
import com.dawncourse.core.ui.components.DawnSyncConnectionState
import com.dawncourse.core.ui.components.DawnSyncListItem
import com.dawncourse.core.ui.components.DawnSyncNeutralButton
import com.dawncourse.core.ui.components.DawnSyncSection
import com.dawncourse.core.ui.components.DawnSyncSheet
import com.dawncourse.core.ui.feedback.DawnSyncHoldConfirmSheet
import com.dawncourse.core.ui.components.DawnSyncTonalButton
import com.dawncourse.core.ui.feedback.rememberDawnFeedbackFocusReturn
import com.dawncourse.core.ui.theme.rememberDawnSyncBackupPalette
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.webkit.URLUtil
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.LocalBackupPreview
import com.dawncourse.core.domain.model.SyncErrorCode
import com.dawncourse.core.domain.model.SyncProviderType
import com.dawncourse.core.domain.model.WebDavAutoSyncIntervalUnit
import com.dawncourse.core.domain.model.WebDavAutoSyncMode
import com.dawncourse.core.domain.model.WebDavBackup
import com.dawncourse.core.domain.model.WebDavBackupSource
import com.dawncourse.core.domain.model.WebDavCredentials
import com.dawncourse.core.domain.model.WebDavSyncResult
import com.dawncourse.core.domain.model.WebDavUploadRequest
import com.dawncourse.core.domain.model.WebDavUploadRevision
import com.dawncourse.core.ui.R as CoreUiR
import com.dawncourse.core.ui.components.AnimatedDropdownMenu
import com.dawncourse.core.ui.components.DawnActionDialog
import com.dawncourse.core.ui.components.DawnDatePickerDialog
import com.dawncourse.core.ui.components.DawnDialogAction
import com.dawncourse.core.ui.components.DawnDialogActionKind
import com.dawncourse.core.ui.components.DawnDialogActions
import com.dawncourse.core.ui.components.DawnFormRow
import com.dawncourse.core.ui.components.DawnFormSheet
import com.dawncourse.core.ui.components.DawnSectionCard
import com.dawncourse.core.ui.components.OptimizedTimePickerDialog
import com.dawncourse.core.ui.theme.*
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Date
import java.util.TimeZone
import kotlinx.coroutines.delay

/** 设置壳持有唯一弹窗状态，二级页通过同一组入口请求弹层。 */
internal sealed class SettingsDialogState {
    data object None : SettingsDialogState()
    data object SectionTime : SettingsDialogState()
    data object BatchUpdateDuration : SettingsDialogState()
    data object BindZf : SettingsDialogState()
    data object ClearAllData : SettingsDialogState()
    data object Permission : SettingsDialogState()
    data class UnbindConfirm(val target: EduUnbindTarget) : SettingsDialogState()
}

/** 独立窗口沿用设置 ViewModel 的入口，当前学期编辑已由壳持有固定目标。 */
@Composable
internal fun SettingsDialogManager(
    dialogState: SettingsDialogState,
    settings: AppSettings,
    viewModel: SettingsViewModel,
    context: Context,
    clearDataBusy: Boolean,
    clearDataFocus: FocusRequester,
    bindingFocus: FocusRequester,
    onDismiss: () -> Unit,
) {
    val feedback = LocalDawnFeedback.current
    when (dialogState) {
        SettingsDialogState.None -> Unit
        SettingsDialogState.SectionTime -> SectionTimeSettingsDialog(
            settings = settings,
            onSaveTimes = viewModel::setSectionTimes,
            onDismissRequest = onDismiss,
        )
        SettingsDialogState.BatchUpdateDuration -> SettingsConfirmation(
            title = stringResource(R.string.sheets_v2_batch_title),
            message = stringResource(R.string.sheets_v2_batch_warning, settings.defaultCourseDuration),
            confirmLabel = CoreUiR.string.dawn_confirm,
            destructive = true,
            onDismiss = onDismiss,
            onConfirm = {
                viewModel.updateAllCoursesDuration(settings.defaultCourseDuration)
                onDismiss()
            },
        )
        SettingsDialogState.BindZf -> EduAccountBindingSheetContent(onDismiss, viewModel, forceZf = true)
        is SettingsDialogState.UnbindConfirm -> {
            val active by viewModel.activeTimetableContext.collectAsStateWithLifecycle()
            val bound by viewModel.boundProvider.collectAsStateWithLifecycle()
            val currentTarget by viewModel.eduUnbindTarget.collectAsStateWithLifecycle()
            val target = dialogState.target
            val returnFocus = rememberDawnFeedbackFocusReturn(bindingFocus)
            DawnConfirmDialog(
                title = stringResource(R.string.sheets_v2_unbind_title),
                message = stringResource(R.string.sheets_v2_unbind_warning, target.provider.name),
                confirmText = stringResource(R.string.sheets_v2_unbind),
                destructive = true,
                confirmEnabled = currentTarget == target && target.matches(active, bound),
                returnFocusRequester = bindingFocus,
                onDismissRequest = onDismiss,
                onConfirm = {
                    returnFocus()
                    viewModel.unbindEduCredentials(target) {}
                    onDismiss()
                },
            )
        }
        SettingsDialogState.ClearAllData -> DawnSyncHoldConfirmSheet(
            title = stringResource(R.string.sync_sheet_clear_title),
            message = stringResource(R.string.sync_sheet_clear_local_warning),
            holdLabel = stringResource(R.string.sheets_v2_clear_hold),
            targetKey = SettingsDialogState.ClearAllData,
            isBusy = clearDataBusy,
            onDismissRequest = onDismiss,
            onConfirm = viewModel::clearAllData,
            returnFocusRequester = clearDataFocus,
        )
        SettingsDialogState.Permission -> SettingsConfirmation(
            title = stringResource(R.string.sheets_v2_permission_title),
            message = stringResource(R.string.sheets_v2_permission_help),
            confirmLabel = R.string.sheets_v2_permission_grant,
            onDismiss = onDismiss,
            onConfirm = {
                onDismiss()
                val intent = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
                try {
                    context.startActivity(intent)
                } catch (_: Exception) {
                    feedback?.showToast(context.getString(R.string.sheets_v2_open_settings_failed), FeedbackKind.ERROR)
                }
            },
        )
    }
}

/** 对危险操作保留独立确认窗口和明确的主、次按钮。 */
@Composable
private fun SettingsConfirmation(
    title: String,
    message: String,
    confirmLabel: Int,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    destructive: Boolean = false,
) {
    var submitted by remember(title, confirmLabel) { mutableStateOf(false) }
    DawnActionDialog(
        title = title,
        icon = if (destructive) Icons.Default.Warning else null,
        onDismissRequest = onDismiss,
        onClose = onDismiss,
        footer = { enabled ->
            SettingsConfirmationActions(
                confirmLabel = confirmLabel,
                onDismiss = onDismiss,
                actionsEnabled = enabled,
                confirmEnabled = !submitted,
                destructive = destructive,
            ) {
                if (!submitted) {
                    submitted = true
                    onConfirm()
                }
            }
        },
    ) { Text(message, style = MaterialTheme.typography.bodyLarge.tabularNumbers()) }
}

/** 数据页内联备份入口；只处理预览和确认，SAF 与恢复状态由设置壳负责。 */
/** SAF、恢复权限及访问生命周期由设置壳持有。抽屉只提交当前已展示的预览与模式。 */
@Composable
internal fun LocalBackupSection(
    state: LocalBackupUiState,
    previewState: LocalBackupPreviewUiState,
    onExport: () -> Unit,
    onImport: () -> Unit,
    onConfirmImport: (BackupRestoreMode) -> Unit,
) {
    val ownsPage = LocalSettingsPageInteraction.current
    val active = ownsPage()
    val canOperate = !state.isProcessing && !previewState.isLoading && !state.recoveryRequired
    val latestPreview by rememberUpdatedState(previewState)
    val latestCanOperate by rememberUpdatedState(canOperate)
    val importFocus = remember { FocusRequester() }
    var displayed by remember { mutableStateOf<LocalBackupPreviewUiState?>(null) }
    LaunchedEffect(active, previewState) {
        displayed = previewState.takeIf {
            active && it.success == true && it.pendingUri != null && it.preview != null
        }
    }
    Column {
        // 补偿失败后启动流程会进入 Recovery；当前会话必须停止继续操作数据。
        if (state.recoveryRequired) {
            BackupRecoveryBanner()
        }
        DawnSyncListItem(
            stringResource(R.string.sync_sheet_local_export), stringResource(R.string.sheets_v2_export_help),
            onClick = { if (ownsPage() && latestCanOperate) onExport() },
            showChevron = true, enabled = active && canOperate,
            trailing = if (state.isProcessing) {
                { DawnSyncConnectionIndicator(DawnSyncConnectionState.Checking) }
            } else null,
        )
        DawnSyncListItem(
            stringResource(R.string.sheets_v2_import_title), stringResource(R.string.sheets_v2_import_help),
            onClick = { if (ownsPage() && latestCanOperate) onImport() },
            showChevron = true, showDivider = true, enabled = active && canOperate,
            modifier = Modifier.focusRequester(importFocus),
            trailing = if (previewState.isLoading) {
                { DawnSyncConnectionIndicator(DawnSyncConnectionState.Checking) }
            } else null,
        )
        if (previewState.success == false && previewState.message.isNotBlank()) {
            SyncSheetNote(previewState.message, Modifier.padding(16.dp), error = true)
        }
        if (state.message.isNotBlank()) {
            SyncSheetNote(state.message, Modifier.padding(16.dp), error = state.success == false)
        }
    }
    displayed?.takeIf { active && canOperate && it === previewState }?.let { snapshot ->
        val preview = snapshot.preview ?: return@let
        RestoreOptionsSheet(
            preview = preview,
            fileName = preview.fileName,
            returnFocusRequester = importFocus,
            onDismiss = { displayed = null },
            canRestore = { ownsPage() && latestCanOperate && latestPreview === snapshot },
            onRestore = { mode ->
                displayed = null
                onConfirmImport(mode)
            },
        )
    }
}

/** 数据库进入恢复保护后，将必须重启的提示保留在入口处。 */
@Composable
private fun BackupRecoveryBanner() {
    val scheme = MaterialTheme.colorScheme
    Surface(
        Modifier.fillMaxWidth().padding(12.dp).semantics { liveRegion = LiveRegionMode.Assertive },
        shape = RoundedCornerShape(DawnDesignTokens.RadiusCard),
        color = scheme.errorContainer,
        contentColor = scheme.onErrorContainer,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.sheets_v2_recovery_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.sheets_v2_recovery_help), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** 选模式后仍需单独确认；确认前继续显示触发恢复的同一份备份摘要。 */
@Composable
private fun RestoreOptionsSheet(
    preview: LocalBackupPreview,
    fileName: String?,
    onDismiss: () -> Unit,
    canRestore: () -> Boolean,
    onRestore: (BackupRestoreMode) -> Unit,
    returnFocusRequester: FocusRequester? = null,
) {
    var mode by remember(preview) { mutableStateOf<BackupRestoreMode?>(null) }
    val selected = mode
    val returnFocus = rememberDawnFeedbackFocusReturn(returnFocusRequester)
    val displayName = fileName?.takeIf {
        it.isNotBlank() && !it.startsWith("content:", ignoreCase = true) && '/' !in it && '\\' !in it
    }
        ?: stringResource(R.string.sync_sheet_backup_file)
    DawnSyncSheet(
        title = stringResource(if (selected == null) R.string.sync_sheet_restore else R.string.sync_sheet_confirm_restore),
        onDismissRequest = onDismiss,
        returnFocusRequester = returnFocusRequester,
    ) { enabled, _ ->
        RestoreOptionsContent(
            preview = preview,
            displayName = displayName,
            selected = selected,
            enabled = enabled,
            canRestore = canRestore,
            onSelectMode = { mode = it },
            onRestore = { chosen ->
                returnFocus()
                onRestore(chosen)
            },
        )
    }
}

/** 恢复模式选择与确认视图共用同一容器，切换时保持摘要可见并平滑过渡。 */
@Composable
private fun RestoreOptionsContent(
    preview: LocalBackupPreview,
    displayName: String,
    selected: BackupRestoreMode?,
    enabled: Boolean,
    canRestore: () -> Boolean,
    onSelectMode: (BackupRestoreMode?) -> Unit,
    onRestore: (BackupRestoreMode) -> Unit,
) {
    val reducedMotion = LocalReducedMotion.current
    SyncSheetNote(
        stringResource(R.string.sync_sheet_restore_summary, displayName, preview.semesterCount, preview.courseCount),
        Modifier.padding(horizontal = 6.dp),
    )
    AnimatedContent(
        targetState = selected,
        transitionSpec = { DawnMotionTokens.cardTabTransform(reducedMotion) },
        label = "RestoreOptionsMode",
    ) { currentMode ->
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (currentMode == null) {
                DawnSyncSection("") {
                    DawnSyncListItem(
                        stringResource(R.string.sync_sheet_courses_only),
                        stringResource(R.string.sync_sheet_courses_help),
                        onClick = { if (canRestore()) onSelectMode(BackupRestoreMode.CoursesOnly) },
                        enabled = enabled && canRestore(),
                    )
                    DawnSyncListItem(
                        stringResource(R.string.sync_sheet_all_data),
                        stringResource(R.string.sync_sheet_all_help),
                        onClick = { if (canRestore()) onSelectMode(BackupRestoreMode.AllData) },
                        showDivider = true, enabled = enabled && canRestore(),
                    )
                }
            } else {
                val formatter = rememberBackupDateFormatter()
                SyncSheetNote(
                    stringResource(R.string.sheets_v2_exported_at, formatter.format(Date(preview.exportTime))) +
                        " · " + stringResource(R.string.sheets_v2_format_version, preview.version),
                    Modifier.padding(horizontal = 6.dp),
                )
                SyncSheetNote(
                    stringResource(R.string.sheets_v2_profile_count, preview.profileCount) + " · " +
                        stringResource(R.string.sheets_v2_rule_count, preview.calendarPolicyCount, preview.dateExceptionCount),
                    Modifier.padding(horizontal = 6.dp),
                )
                if (preview.semesterNames.isNotEmpty()) {
                    SyncSheetNote(preview.semesterNames.joinToString(" · "), Modifier.padding(horizontal = 6.dp))
                }
                SyncSheetNote(
                    stringResource(
                        if (currentMode == BackupRestoreMode.CoursesOnly) R.string.sync_sheet_courses_warning
                        else R.string.sync_sheet_all_warning,
                    ),
                    Modifier.padding(horizontal = 6.dp),
                    error = true,
                )
                SyncSheetConfirmation(
                    enabled = enabled && canRestore(),
                    confirmLabel = stringResource(R.string.sheets_v2_continue_restore),
                    onCancel = { onSelectMode(null) },
                    onConfirm = {
                        if (canRestore()) onRestore(currentMode)
                    },
                )
            }
        }
    }
}

/** 记录点击时所见的预览，防止目录切换后复用先前的恢复凭证。 */
private data class CloudPreviewRequest(
    val source: WebDavBackupSource,
    val fileName: String?,
    val previous: WebDavSyncResult?,
)

/** 最新请求可以解析到常规版本文件；指定历史和具体版本按原请求精确匹配。 */
internal fun WebDavBackupSource.acceptsResolvedSource(resolved: WebDavBackupSource): Boolean = when (this) {
    WebDavBackupSource.Latest -> resolved is WebDavBackupSource.Version &&
        resolved.version in 1..WebDavBackup.CURRENT_VERSION
    else -> this == resolved
}

/** 最新一行的版本、名称和日期全部取自同一次通过验证的 Latest 预览。 */
internal fun SettingsWebDavPreview.verifiedLatestEntry(): WebDavBackupEntry? {
    val verified = result?.takeIf { source == WebDavBackupSource.Latest && it.success } ?: return null
    val resolved = verified.restoreRevision?.source?.takeIf(source::acceptsResolvedSource) ?: return null
    val preview = verified.preview ?: return null
    val fileName = preview.fileName?.takeIf(String::isNotBlank) ?: return null
    return WebDavBackupEntry(resolved, fileName, preview.exportTime)
}

/** 目录里的候选仍按具体来源打开，已由最新一行显示的文件无需再列一次。 */
internal fun WebDavBackupCatalog?.explicitCandidates(verifiedLatest: WebDavBackupEntry?): List<WebDavBackupEntry> =
    this?.entries.orEmpty().filter { it.source != verifiedLatest?.source && it.source != WebDavBackupSource.Latest }

/** 编辑期间绑定配置版本，旧窗口不能覆盖另一个作用域刚保存的新配置。 */
private class WebDavEditTarget(val credentials: WebDavCredentials?)

@Composable
internal fun WebDavSyncSettingsPage(
    settings: AppSettings,
    credentials: WebDavCredentials?,
    remotePreview: SettingsWebDavPreview,
    actionResult: WebDavSyncResult?,
    archivedId: String?,
    busy: Boolean,
    isBusy: () -> Boolean,
    context: Context,
    connectionState: SettingsWebDavConnectionState,
    catalog: WebDavBackupCatalog?,
    onSave: (serverUrl: String, username: String, password: String, onSaved: () -> Unit) -> Unit,
    onClear: () -> Unit,
    onToggleAutoSync: (Boolean) -> Unit,
    onSetAutoSyncMode: (WebDavAutoSyncMode) -> Unit,
    onSetAutoSyncFixedAt: (Long) -> Unit,
    onSetAutoSyncIntervalValue: (Int) -> Unit,
    onSetAutoSyncIntervalUnit: (WebDavAutoSyncIntervalUnit) -> Unit,
    onSetAutoSyncWifiOnly: (Boolean) -> Unit,
    onRefreshConnection: () -> Unit,
    onLoadCatalog: () -> Unit,
    onPreviewBackup: (WebDavBackupSource) -> Unit,
    onUpload: (WebDavUploadRequest) -> Unit,
    onDismissUpload: (WebDavUploadRevision) -> Unit,
    onDownload: (WebDavSyncResult, BackupRestoreMode) -> Unit,
) {
    val ownsPage = LocalSettingsPageInteraction.current
    val active = ownsPage()
    val recoveryRequired = actionResult?.code == SyncErrorCode.RECOVERY_REQUIRED
    val latestRecoveryRequired by rememberUpdatedState(recoveryRequired)
    val usable = active && !busy && !recoveryRequired
    val canSubmit = { ownsPage() && !isBusy() && !latestRecoveryRequired }
    val latestRemotePreview by rememberUpdatedState(remotePreview)
    val latestAction by rememberUpdatedState(actionResult)
    val currentCredentials by rememberUpdatedState(credentials)
    val formatter = rememberBackupDateFormatter()
    val feedback = LocalDawnFeedback.current
    val editFocus = remember { FocusRequester() }
    val restoreFocus = remember { FocusRequester() }
    var editor by remember { mutableStateOf<WebDavEditTarget?>(null) }
    var catalogOpen by remember(credentials) { mutableStateOf(false) }
    var pending by remember(credentials) { mutableStateOf<CloudPreviewRequest?>(null) }
    var handledUpload by remember { mutableStateOf<WebDavUploadRevision?>(null) }
    var uploading by remember { mutableStateOf(false) }
    var lastUploadedAt by remember(credentials) { mutableStateOf<Long?>(null) }
    LaunchedEffect(active) {
        if (!active) {
            editor = null
            catalogOpen = false
            pending = null
        }
    }
    LaunchedEffect(credentials, editor) {
        if (editor?.let { it.credentials != credentials } == true) editor = null
    }
    LaunchedEffect(busy, actionResult, uploading) {
        if (uploading && !busy && !isBusy()) {
            if (actionResult?.success == true) lastUploadedAt = actionResult.remoteLastModified ?: actionResult.localLastModified
            uploading = false
        }
    }
    val startUpload: (WebDavUploadRequest) -> Unit = { request ->
        if (canSubmit()) {
            uploading = true
            onUpload(request)
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        if (recoveryRequired) BackupRecoveryBanner()
        DawnSyncSection(stringResource(R.string.sync_sheet_remote)) {
            val openEditor = { if (canSubmit()) editor = WebDavEditTarget(credentials) }
            DawnSyncAccountItem(
                title = credentials?.username ?: stringResource(R.string.sync_sheet_unconfigured),
                subtitle = stringResource(R.string.sync_sheet_connectivity),
                icon = Icons.Outlined.PersonOutline,
                state = connectionState.toSyncIndicator(),
                onClick = credentials?.let { { if (canSubmit()) onRefreshConnection() } },
                trailing = {
                    if (credentials == null) {
                        DawnSyncTonalButton(
                            stringResource(R.string.storage_webdav_add_account), openEditor,
                            Modifier.focusRequester(editFocus), enabled = usable,
                        )
                    } else {
                        DawnSyncNeutralButton(
                            stringResource(R.string.sheets_v2_edit), openEditor,
                            Modifier.focusRequester(editFocus), enabled = usable,
                        )
                    }
                },
                enabled = usable && connectionState != SettingsWebDavConnectionState.Checking,
            )
            DawnSyncListItem(
                title = stringResource(R.string.sync_sheet_backup_file),
                // 只显示本应用的远端文件名。地址可含私有目录、查询参数或凭据信息。
                subtitle = if (credentials == null) null else "backup_v${WebDavBackup.CURRENT_VERSION}.json",
                showDivider = true, monoSubtitle = true,
            )
            DawnSyncListItem(
                title = stringResource(R.string.sync_sheet_backup),
                subtitle = lastUploadedAt?.let { stringResource(R.string.sync_sheet_uploaded_at, formatter.format(Date(it))) }
                    ?: stringResource(R.string.sync_sheet_upload_help),
                onClick = { startUpload(WebDavUploadRequest.Manual) },
                trailing = if (uploading && busy) {
                    { DawnSyncConnectionIndicator(DawnSyncConnectionState.Checking) }
                } else null,
                showDivider = true, enabled = usable && credentials != null,
            )
            DawnSyncListItem(
                title = stringResource(R.string.sync_sheet_restore),
                subtitle = stringResource(R.string.sync_sheet_cloud_restore_help),
                onClick = {
                    if (canSubmit()) {
                        pending = null
                        catalogOpen = true
                        onLoadCatalog()
                    }
                },
                showChevron = true, showDivider = true, enabled = usable && credentials != null,
                modifier = Modifier.focusRequester(restoreFocus),
            )
        }
        WebDavScheduleCard(
            settings, busy = !usable || credentials == null, formatter,
            onToggleAutoSync = { if (canSubmit()) onToggleAutoSync(it) },
            onSetAutoSyncMode = { if (canSubmit()) onSetAutoSyncMode(it) },
            onSetAutoSyncFixedAt = { if (canSubmit()) onSetAutoSyncFixedAt(it) },
            onSetAutoSyncIntervalValue = { if (canSubmit()) onSetAutoSyncIntervalValue(it) },
            onSetAutoSyncIntervalUnit = { if (canSubmit()) onSetAutoSyncIntervalUnit(it) },
            onSetAutoSyncWifiOnly = { if (canSubmit()) onSetAutoSyncWifiOnly(it) },
        )
    }

    if (!active || recoveryRequired) return
    val uploadRevision = actionResult?.uploadRevision
    if (actionResult != null && uploadRevision != null && uploadRevision != handledUpload) {
        val dismissConflict = {
            if (canSubmit() && latestAction?.uploadRevision == uploadRevision && handledUpload != uploadRevision) {
                handledUpload = uploadRevision
                onDismissUpload(uploadRevision)
            }
        }
        DawnSyncSheet(stringResource(R.string.sheets_v2_overwrite_title), dismissConflict, isBusy = busy) { enabled, dismiss ->
            actionResult.remoteLastModified?.let { stamp ->
                SyncSheetNote(stringResource(R.string.sheets_v2_exported_at, formatter.format(Date(stamp))))
            }
            SyncSheetNote(stringResource(R.string.sheets_v2_overwrite_warning), error = true)
            SyncSheetConfirmation(enabled, stringResource(R.string.sheets_v2_force_upload), dismiss) {
                if (canSubmit() && latestAction?.uploadRevision == uploadRevision && handledUpload != uploadRevision) {
                    handledUpload = uploadRevision
                    startUpload(WebDavUploadRequest.Confirm(uploadRevision))
                }
            }
        }
    } else if (editor != null) {
        val target = requireNotNull(editor)
        key(target) {
            WebDavAccountForm(
                credentials = target.credentials,
                busy = busy,
                canSubmit = { canSubmit() && editor === target && currentCredentials == target.credentials },
                onDismiss = { if (editor === target) editor = null },
                onSave = { endpoint, username, password ->
                    onSave(endpoint, username, password) { if (editor === target) editor = null }
                },
                onClear = onClear,
                returnFocusRequester = editFocus,
            )
        }
    } else if (catalogOpen && credentials != null) {
        val request = pending
        val snapshot = remotePreview.result?.takeIf { result ->
            val revision = result.restoreRevision
            !busy && request != null && remotePreview.source == request.source && currentCredentials == credentials &&
                result !== request.previous && result.success && revision != null &&
                request.source.acceptsResolvedSource(revision.source) && result.preview != null
        }
        val returnFocus = rememberDawnFeedbackFocusReturn(restoreFocus)
        var restoreMode by remember(snapshot) { mutableStateOf<BackupRestoreMode?>(null) }
        val reducedMotion = LocalReducedMotion.current
        val verifiedLatest = remotePreview.verifiedLatestEntry()
        // 目录与恢复选项复用同一个 DawnSyncSheet 窗口，避免前一个抽屉无退场直接消失。
        DawnSyncSheet(
            title = stringResource(
                when {
                    snapshot == null -> R.string.sync_sheet_cloud_catalog
                    restoreMode == null -> R.string.sync_sheet_restore
                    else -> R.string.sync_sheet_confirm_restore
                },
            ),
            onDismissRequest = { pending = null; catalogOpen = false },
            returnFocusRequester = restoreFocus,
        ) { enabled, _ ->
            AnimatedContent(
                targetState = snapshot,
                transitionSpec = {
                    DawnMotionTokens.cardStepTransform(
                        forward = targetState != null,
                        reducedMotion = reducedMotion,
                    )
                },
                contentKey = { it != null },
                label = "WebDavCatalogToRestore",
            ) { currentSnapshot ->
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (currentSnapshot != null) {
                        val preview = requireNotNull(currentSnapshot.preview)
                        val displayName = (preview.fileName ?: request?.fileName)?.takeIf {
                            it.isNotBlank() && !it.startsWith("content:", ignoreCase = true) && '/' !in it && '\\' !in it
                        } ?: stringResource(R.string.sync_sheet_backup_file)
                        RestoreOptionsContent(
                            preview = preview,
                            displayName = displayName,
                            selected = restoreMode,
                            enabled = enabled,
                            canRestore = {
                                canSubmit() && latestRemotePreview.result === currentSnapshot && pending === request &&
                                    latestRemotePreview.source == request?.source && currentCredentials == credentials &&
                                    currentSnapshot.restoreRevision != null
                            },
                            onSelectMode = { restoreMode = it },
                            onRestore = { mode ->
                                returnFocus()
                                pending = null
                                catalogOpen = false
                                onDownload(currentSnapshot, mode)
                            },
                        )
                    } else {
                        WebDavCatalogContent(
                            catalog = catalog,
                            verifiedLatest = verifiedLatest,
                            busy = busy,
                            previewFailed = request != null && !busy,
                            enabled = enabled,
                            formatter = formatter,
                            archivedId = archivedId,
                            onRetryCatalog = {
                                if (canSubmit() && currentCredentials == credentials) {
                                    pending = null
                                    onLoadCatalog()
                                }
                            },
                            onCopy = { id ->
                                if (ownsPage()) {
                                    context.getSystemService(ClipboardManager::class.java)?.let { clipboard ->
                                        clipboard.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.sheets_v2_history_id), id))
                                        feedback?.showToast(context.getString(R.string.sheets_v2_history_id_copied), FeedbackKind.SUCCESS)
                                    }
                                }
                            },
                            onPickVerifiedLatest = {
                                if (canSubmit() && currentCredentials == credentials && latestRemotePreview === remotePreview) {
                                    // 沿用刚展示的文件和修订。实际恢复仍由仓库复核目标与摘要。
                                    pending = CloudPreviewRequest(WebDavBackupSource.Latest, verifiedLatest?.fileName, null)
                                }
                            },
                            onPick = { source, fileName ->
                                if (canSubmit() && currentCredentials == credentials) {
                                    pending = CloudPreviewRequest(source, fileName, latestRemotePreview.result)
                                    onPreviewBackup(source)
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

private fun SettingsWebDavConnectionState.toSyncIndicator(): DawnSyncConnectionState = when (this) {
    SettingsWebDavConnectionState.Unconfigured -> DawnSyncConnectionState.Unconfigured
    SettingsWebDavConnectionState.Checking -> DawnSyncConnectionState.Checking
    SettingsWebDavConnectionState.Connected -> DawnSyncConnectionState.Connected
    SettingsWebDavConnectionState.Disconnected -> DawnSyncConnectionState.Disconnected
}

@Composable
private fun WebDavCatalogContent(
    catalog: WebDavBackupCatalog?,
    verifiedLatest: WebDavBackupEntry?,
    busy: Boolean,
    previewFailed: Boolean,
    enabled: Boolean,
    formatter: SimpleDateFormat,
    archivedId: String?,
    onRetryCatalog: () -> Unit,
    onCopy: (String) -> Unit,
    onPickVerifiedLatest: () -> Unit,
    onPick: (WebDavBackupSource, String?) -> Unit,
) {
    var historyId by remember { mutableStateOf("") }
    val entries = catalog?.entries.orEmpty()
    val failureReason = catalog?.message?.takeIf { it.isNotBlank() }
    val catalogProblem = failureReason != null || catalog?.success != true
    val canPick = enabled && !busy
    if (busy) {
        Row(
            Modifier.padding(horizontal = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DawnSyncConnectionIndicator(DawnSyncConnectionState.Checking)
            SyncSheetNote(stringResource(R.string.sheets_v2_cloud_busy))
        }
    } else if (previewFailed) {
        SyncSheetNote(stringResource(R.string.sync_sheet_preview_unavailable), error = true)
    }
    if (!busy && catalogProblem) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SyncSheetNote(
                failureReason ?: stringResource(R.string.sync_sheet_catalog_unavailable),
                Modifier.weight(1f), error = catalog?.success != true,
            )
            DawnSyncTonalButton(stringResource(R.string.sync_sheet_catalog_retry), onRetryCatalog, enabled = canPick)
        }
    }
    DawnSyncSection("") {
        DawnSyncListItem(
            stringResource(
                if (verifiedLatest == null) R.string.sync_sheet_preview_latest else R.string.sheets_v2_latest_backup,
            ),
            verifiedLatest?.summary(formatter),
            onClick = if (verifiedLatest == null) ({ onPick(WebDavBackupSource.Latest, null) })
            else onPickVerifiedLatest,
            trailing = { SyncSheetNote(stringResource(R.string.sync_sheet_restore), accent = true) },
            enabled = canPick,
        )
        catalog.explicitCandidates(verifiedLatest).forEach { entry ->
            DawnSyncListItem(
                title = when (val source = entry.source) {
                    is WebDavBackupSource.Version -> stringResource(R.string.sheets_v2_version_file, source.version)
                    else -> stringResource(R.string.sync_sheet_history)
                },
                subtitle = entry.summary(formatter),
                onClick = { onPick(entry.source, entry.fileName) },
                trailing = { SyncSheetNote(stringResource(R.string.sync_sheet_restore)) },
                showDivider = true, enabled = canPick,
            )
        }
    }
    // 老服务可能没有目录能力。仍由既有预览接口判定这些手工来源是否存在。
    if (!busy && (catalogProblem || entries.none { WebDavBackupSource.Latest.acceptsResolvedSource(it.source) })) {
        var manualVersions by remember { mutableStateOf(false) }
        DawnSyncSection("") {
            DawnSyncListItem(
                stringResource(R.string.sheets_v2_old_version),
                onClick = { manualVersions = !manualVersions },
                showChevron = true, enabled = canPick,
            )
            DawnUnfold(expanded = manualVersions) {
                Column {
                    for (version in WebDavBackup.CURRENT_VERSION downTo 1) {
                        DawnSyncListItem(
                            stringResource(R.string.sheets_v2_version_file, version),
                            onClick = { onPick(WebDavBackupSource.Version(version), "backup_v$version.json") },
                            showDivider = true, enabled = canPick,
                        )
                    }
                }
            }
        }
    }
    DawnSyncSection("") {
        SyncFormRow(
            stringResource(R.string.sheets_v2_history_id), historyId,
            { if (it.length <= 64) historyId = it },
            enabled = canPick, monospace = true,
        )
        DawnSyncListItem(
            stringResource(R.string.sheets_v2_history),
            onClick = {
                val id = historyId.trim().lowercase()
                if (id.matches(HistoryBackupId)) onPick(WebDavBackupSource.History(id), "history_$id.json")
            },
            showDivider = true, enabled = canPick && historyId.trim().lowercase().matches(HistoryBackupId),
        )
        if (archivedId != null && archivedId.matches(HistoryBackupId)) {
            DawnSyncListItem(
                stringResource(R.string.sheets_v2_archived_id), archivedId,
                onClick = { onCopy(archivedId) },
                monoSubtitle = true, showDivider = true, enabled = canPick,
            )
        }
    }
}

private fun WebDavBackupEntry.summary(formatter: SimpleDateFormat): String =
    lastModifiedMillis?.let { "$fileName · ${formatter.format(Date(it))}" } ?: fileName

private val HistoryBackupId = Regex("[0-9a-f]{64}")


/** 密码草稿只存在内存；已有密码不会进入编辑字段。 */
@Composable
private fun WebDavAccountForm(
    credentials: WebDavCredentials?,
    busy: Boolean,
    canSubmit: () -> Boolean,
    onDismiss: () -> Unit,
    onSave: (String, String, String) -> Unit,
    onClear: () -> Unit,
    returnFocusRequester: FocusRequester,
) {
    var endpoint by remember { mutableStateOf(credentials?.serverUrl.orEmpty()) }
    var username by remember { mutableStateOf(credentials?.username.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var attempted by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    val issue = storageRequiredField(endpoint, username, password)
    val error = if (attempted) issue ?: R.string.storage_webdav_save_failed.takeIf { saveFailed } else null
    LaunchedEffect(busy, saving) {
        if (saving && !busy && canSubmit()) {
            saving = false
            saveFailed = true
        }
    }
    DawnSyncSheet(
        title = stringResource(R.string.sync_sheet_dav_edit),
        onDismissRequest = onDismiss,
        isBusy = busy || saving,
        securePolicy = SecureFlagPolicy.SecureOn,
        returnFocusRequester = returnFocusRequester,
        headerAction = { enabled ->
            DawnSyncTonalButton(
                stringResource(R.string.sync_sheet_save),
                onClick = {
                    if (canSubmit() && !saving && !removing) {
                        attempted = true
                        saveFailed = false
                        if (issue == null) {
                            saving = true
                            onSave(endpoint, username, password)
                        }
                    }
                },
                enabled = enabled && !removing,
            )
        },
    ) { enabled, _ ->
        val reducedMotion = LocalReducedMotion.current
        AnimatedContent(
            targetState = removing,
            transitionSpec = { DawnMotionTokens.cardTabTransform(reducedMotion) },
            label = "WebDavAccountConfirm",
        ) { isRemoving ->
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (isRemoving) {
                    SyncSheetNote(stringResource(R.string.sync_sheet_remove_config_warning), error = true)
                    SyncSheetConfirmation(enabled, stringResource(R.string.sync_sheet_remove_config), { removing = false }) {
                        if (canSubmit()) {
                            removing = false
                            onClear()
                        }
                    }
                } else {
                    DawnSyncSection("") {
                        SyncFormRow(
                            stringResource(R.string.sync_sheet_address), endpoint, { endpoint = it; saveFailed = false },
                            enabled, keyboardType = KeyboardType.Uri,
                            placeholder = stringResource(R.string.sheets_v2_server_example),
                        )
                        SyncFormRow(
                            stringResource(R.string.sheets_v2_username), username, { username = it; saveFailed = false },
                            enabled, showDivider = true,
                        )
                        SyncFormRow(
                            stringResource(R.string.sheets_v2_password), password, { password = it; saveFailed = false },
                            enabled, showDivider = true, keyboardType = KeyboardType.Password,
                            secret = true, placeholder = if (credentials == null) null
                                else stringResource(R.string.sync_sheet_reenter_password),
                        )
                    }
                    error?.let { SyncSheetNote(stringResource(it), Modifier.padding(horizontal = 6.dp), error = true) }
                    if (credentials != null) {
                        DawnSyncSection("") {
                            DawnSyncListItem(
                                stringResource(R.string.sync_sheet_remove_config),
                                onClick = { if (canSubmit()) removing = true },
                                danger = true, enabled = enabled,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun storageRequiredField(endpoint: String, username: String, password: String): Int? = when {
    endpoint.isBlank() -> R.string.storage_address_required
    username.isBlank() -> R.string.storage_username_required
    password.isBlank() -> R.string.storage_password_required
    else -> null
}

/** 标签和编辑值分别对齐。使用系统密码输入语义和单行滚动。 */
@Composable
private fun SyncFormRow(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean,
    showDivider: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    secret: Boolean = false,
    monospace: Boolean = false,
    placeholder: String? = null,
) {
    val palette = rememberDawnSyncBackupPalette()
    val labelWidth = if (LocalDensity.current.fontScale < 1.4f) 72.dp else 104.dp
    val style = TextStyle(
        color = palette.textPrimary, fontSize = 14.sp, lineHeight = 20.sp, textAlign = TextAlign.End,
        fontFamily = if (monospace) FontFamily.Monospace else null,
    )
    Box(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 50.dp).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                label, Modifier.width(labelWidth).semantics { hideFromAccessibility() },
                color = palette.textPrimary, fontSize = 14.sp,
                lineHeight = 20.sp,
            )
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics { contentDescription = label },
                enabled = enabled,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
                visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
                cursorBrush = SolidColor(palette.accent),
                textStyle = style,
                decorationBox = { field ->
                    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.CenterEnd) {
                        if (value.isEmpty() && placeholder != null) {
                            Text(placeholder, style = style.copy(color = palette.textSecondary), maxLines = 1)
                        }
                        field()
                    }
                },
            )
        }
        if (showDivider) {
            HorizontalDivider(Modifier.padding(horizontal = 16.dp), thickness = 0.5.dp, color = palette.hairline)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WebDavScheduleCard(
    settings: AppSettings,
    busy: Boolean,
    formatter: SimpleDateFormat,
    onToggleAutoSync: (Boolean) -> Unit,
    onSetAutoSyncMode: (WebDavAutoSyncMode) -> Unit,
    onSetAutoSyncFixedAt: (Long) -> Unit,
    onSetAutoSyncIntervalValue: (Int) -> Unit,
    onSetAutoSyncIntervalUnit: (WebDavAutoSyncIntervalUnit) -> Unit,
    onSetAutoSyncWifiOnly: (Boolean) -> Unit,
) {
    val ownsPage = LocalSettingsPageInteraction.current
    val latestBusy by rememberUpdatedState(busy)
    val zone = ZoneId.systemDefault()
    val fixedAt = settings.webDavAutoSyncFixedAt.takeIf { it > 0 }
    val fixedLocal = fixedAt?.let { Instant.ofEpochMilli(it).atZone(zone) }
    val fixed = settings.webDavAutoSyncMode == WebDavAutoSyncMode.FIXED_TIME
    val autoSync = settings.enableWebDavAutoSync
    val enabled = !busy && autoSync
    val interval = stringResource(
        R.string.sync_sheet_interval_summary, settings.webDavAutoSyncIntervalValue,
        stringResource(intervalUnitLabel(settings.webDavAutoSyncIntervalUnit)),
    )
    val schedule = if (fixed) fixedAt?.let { formatter.format(Date(it)) }
        ?: stringResource(R.string.sheets_v2_not_set) else interval
    val wifiLabel = stringResource(R.string.sync_sheet_wifi)
    val autoLabel = stringResource(R.string.sync_sheet_automatic)
    val canEdit = { ownsPage() && !latestBusy }
    var showMode by remember { mutableStateOf(false) }
    var showInterval by remember { mutableStateOf(false) }
    val modeFocus = remember { FocusRequester() }
    val scheduleFocus = remember { FocusRequester() }
    var showDate by remember { mutableStateOf(false) }
    var pendingDate by remember { mutableStateOf<LocalDate?>(null) }

    DawnSyncSection(stringResource(R.string.sync_sheet_options)) {
        DawnSyncListItem(
            autoLabel,
            if (!autoSync) stringResource(R.string.sync_sheet_automatic_off)
            else if (settings.webDavAutoSyncWifiOnly) "$schedule · $wifiLabel" else schedule,
            trailing = { SyncSwitch(autoLabel, autoSync, !busy, onToggleAutoSync) },
        )
        DawnUnfold(expanded = autoSync) {
            Column {
                DawnSyncListItem(
                    stringResource(R.string.sync_sheet_trigger),
                    onClick = { if (canEdit()) showMode = true },
                    trailing = {
                        SyncSheetNote(
                            stringResource(if (fixed) R.string.sync_sheet_fixed else R.string.sync_sheet_interval),
                            Modifier.widthIn(max = 112.dp),
                        )
                    },
                    showChevron = true, showDivider = true, enabled = enabled,
                    modifier = Modifier.focusRequester(modeFocus),
                )
                DawnSyncListItem(
                    stringResource(if (fixed) R.string.sync_sheet_time else R.string.sync_sheet_interval_time),
                    onClick = { if (canEdit()) if (fixed) showDate = true else showInterval = true },
                    trailing = { SyncSheetNote(if (fixed) schedule else interval, Modifier.widthIn(max = 112.dp)) },
                    showChevron = true, showDivider = true, enabled = enabled,
                    modifier = Modifier.focusRequester(scheduleFocus),
                )
                DawnSyncListItem(
                    wifiLabel,
                    trailing = { SyncSwitch(wifiLabel, settings.webDavAutoSyncWifiOnly, enabled, onSetAutoSyncWifiOnly) },
                    showDivider = true,
                )
            }
        }
    }

    if (!ownsPage() || !autoSync) return
    if (showMode) {
        DawnSyncSheet(
            stringResource(R.string.sync_sheet_trigger), { showMode = false },
            returnFocusRequester = modeFocus,
        ) { interactive, dismiss ->
            DawnSyncSection("") {
                DawnSyncListItem(
                    stringResource(R.string.sync_sheet_fixed),
                    onClick = { if (canEdit()) { onSetAutoSyncMode(WebDavAutoSyncMode.FIXED_TIME); dismiss() } },
                    enabled = interactive && enabled,
                )
                DawnSyncListItem(
                    stringResource(R.string.sync_sheet_interval),
                    onClick = { if (canEdit()) { onSetAutoSyncMode(WebDavAutoSyncMode.INTERVAL); dismiss() } },
                    showDivider = true, enabled = interactive && enabled,
                )
            }
        }
    }
    if (showInterval) {
        val returnFocus = rememberDawnFeedbackFocusReturn(scheduleFocus)
        var value by remember { mutableStateOf(settings.webDavAutoSyncIntervalValue.toString()) }
        var unit by remember { mutableStateOf(settings.webDavAutoSyncIntervalUnit) }
        val amount = value.toIntOrNull()
        DawnSyncSheet(
            stringResource(R.string.sync_sheet_interval_time), { showInterval = false },
            returnFocusRequester = scheduleFocus,
            headerAction = { interactive ->
                DawnSyncTonalButton(
                    stringResource(R.string.sync_sheet_save),
                    onClick = {
                        if (canEdit()) value.toIntOrNull()?.takeIf { it > 0 }?.let {
                            onSetAutoSyncIntervalValue(it)
                            onSetAutoSyncIntervalUnit(unit)
                            returnFocus()
                            showInterval = false
                        }
                    },
                    enabled = enabled && interactive && amount != null && amount > 0,
                )
            },
        ) { interactive, _ ->
            DawnSyncSection("") {
                SyncFormRow(
                    stringResource(R.string.sheets_v2_interval_amount), value,
                    { if (it.length <= 4 && it.all(Char::isDigit)) value = it },
                    enabled && interactive, keyboardType = KeyboardType.Number,
                )
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    DawnStepperControl(
                        valueText = amount?.toString() ?: "–",
                        canDecrement = amount != null && amount > 1,
                        canIncrement = amount == null || amount < 9999,
                        onDecrement = { amount?.takeIf { it > 1 }?.let { value = (it - 1).toString() } },
                        onIncrement = { value = ((amount ?: 0) + 1).coerceAtMost(9999).toString() },
                        enabled = enabled && interactive,
                    )
                }
                WebDavAutoSyncIntervalUnit.entries.forEach { option ->
                    DawnSyncListItem(
                        stringResource(intervalUnitLabel(option)),
                        onClick = { unit = option },
                        trailing = if (option == unit) {
                            { Icon(Icons.Default.Check, null, Modifier.size(16.dp), tint = rememberDawnSyncBackupPalette().accent) }
                        } else null,
                        modifier = Modifier.semantics { selected = option == unit },
                        showDivider = true, enabled = enabled && interactive,
                    )
                }
            }
        }
    }
    if (showDate || pendingDate != null) {
        // 日期确认直接转交时间窗口，整段流程只在最后一个窗口关闭时返焦。
        val returnFocus = rememberDawnFeedbackFocusReturn(scheduleFocus)
        val finish = {
            returnFocus()
            showDate = false
            pendingDate = null
        }
        if (showDate) {
            val initialDate = fixedLocal?.toLocalDate() ?: LocalDate.now(zone)
            val dateState = rememberDatePickerState(
                initialSelectedDateMillis = initialDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            )
            DawnDatePickerDialog(
                state = dateState,
                onDismissRequest = finish,
                onConfirm = {
                    val selectedDate = dateState.selectedDateMillis?.takeIf { canEdit() && fixed }
                    if (selectedDate == null) finish()
                    else {
                        pendingDate = Instant.ofEpochMilli(selectedDate).atOffset(ZoneOffset.UTC).toLocalDate()
                        showDate = false
                    }
                },
                title = stringResource(R.string.sheets_v2_pick_sync_date),
            )
        } else pendingDate?.let { date ->
            OptimizedTimePickerDialog(
                initialTime = fixedLocal?.toLocalTime() ?: LocalTime.of(8, 0),
                onDismiss = finish,
                onConfirm = { time ->
                    if (pendingDate == date) {
                        finish()
                        if (canEdit() && fixed) {
                            onSetAutoSyncFixedAt(date.atTime(time).atZone(zone).toInstant().toEpochMilli())
                        }
                    }
                },
            )
        }
    }
}

private fun intervalUnitLabel(unit: WebDavAutoSyncIntervalUnit): Int = when (unit) {
    WebDavAutoSyncIntervalUnit.MINUTES -> R.string.sheets_v2_minutes
    WebDavAutoSyncIntervalUnit.HOURS -> R.string.sheets_v2_hours
    WebDavAutoSyncIntervalUnit.DAYS -> R.string.sheets_v2_days
}

/** 44×25 的开关保留系统可访问开关语义、键盘操作和 48dp 热区。 */
@Composable
private fun SyncSwitch(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    val palette = rememberDawnSyncBackupPalette()
    val reduced = LocalReducedMotion.current
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1f else -1f
    val thumbOffset by animateDpAsState(
        if (checked) 19.dp else 0.dp,
        if (reduced) snap() else DawnMotionTokens.syncControlSpring(), label = "syncSwitchThumb",
    )
    val trackColor by animateColorAsState(
        if (checked) palette.accent else palette.surfaceL3,
        if (reduced) snap() else DawnMotionTokens.syncControlSpring(), label = "syncSwitchTrack",
    )
    Box(
        Modifier.size(48.dp)
            .semantics { contentDescription = label }
            .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(width = 44.dp, height = 25.dp)
                .drawBehind {
                    drawRoundRect(
                        trackColor.copy(alpha = if (enabled) 1f else 0.60f),
                        cornerRadius = CornerRadius(size.height / 2f),
                    )
                }
                .padding(3.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                Modifier.size(19.dp).graphicsLayer { translationX = direction * thumbOffset.toPx() }
                    .background(Color.White, CircleShape),
            )
        }
    }
}

/** App 与设置共享同一敏感窗口，持久化始终走设置 ViewModel 和活动档案约束。 */
@Composable
fun EduAccountBindingSheet(
    onDismiss: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
    returnFocusRequester: FocusRequester? = null,
) {
    EduAccountBindingSheetContent(onDismiss, viewModel, forceZf = false, returnFocusRequester = returnFocusRequester)
}

/** 打开的绑定表单只归属当时的档案和活动学期。 */
private data class EduBindingScope(
    val profileId: Long,
    val profileUuid: String,
    val semesterId: Long?,
)

private fun ActiveTimetableContext?.bindingScope(): EduBindingScope? =
    this?.let { EduBindingScope(it.profile.id, it.profile.uuid, it.semester?.id) }

@Composable
private fun EduAccountBindingSheetContent(
    onDismiss: () -> Unit,
    viewModel: SettingsViewModel,
    forceZf: Boolean,
    returnFocusRequester: FocusRequester? = null,
) {
    val activeContext by viewModel.activeTimetableContext.collectAsStateWithLifecycle()
    val bound by viewModel.boundProvider.collectAsStateWithLifecycle()
    val observedUnbind by viewModel.eduUnbindTarget.collectAsStateWithLifecycle()
    val currentScope = activeContext.bindingScope()
    var targetScope by remember { mutableStateOf(currentScope) }
    var provider by remember { mutableStateOf<SyncProviderType?>(null) }
    val selectedProvider = provider ?: if (!forceZf && bound == SyncProviderType.QIDI) SyncProviderType.QIDI
        else SyncProviderType.ZF
    var endpoint by remember(selectedProvider) { mutableStateOf("") }
    var account by remember(selectedProvider) { mutableStateOf("") }
    var password by remember(selectedProvider) { mutableStateOf("") }
    var submitting by remember { mutableStateOf(false) }
    var unbindTarget by remember { mutableStateOf<EduUnbindTarget?>(null) }
    var attempted by remember(selectedProvider) { mutableStateOf(false) }
    var failed by remember(selectedProvider) { mutableStateOf(false) }
    val editing = bound == selectedProvider && (bound == SyncProviderType.ZF || bound == SyncProviderType.QIDI)
    val visibleUnbind = observedUnbind?.takeIf { it.matches(activeContext, bound) }
    val unbinding = unbindTarget
    val issue = storageRequiredField(endpoint, account, password) ?: when (selectedProvider) {
        SyncProviderType.ZF -> R.string.sync_sheet_zf_invalid.takeUnless { isZfEndpoint(endpoint) }
        else -> R.string.sync_sheet_edu_invalid.takeUnless { isEduNetworkEndpoint(endpoint) }
    }
    val latestDismiss by rememberUpdatedState(onDismiss)
    val returnFocus = rememberDawnFeedbackFocusReturn(returnFocusRequester)
    fun closeSheet() {
        returnFocus()
        latestDismiss()
    }
    LaunchedEffect(currentScope) {
        if (targetScope == null) targetScope = currentScope
        else if (currentScope != targetScope) closeSheet()
    }
    fun ownsScope(): Boolean =
        targetScope != null && targetScope == viewModel.activeTimetableContext.value.bindingScope()

    val mounted = remember { mutableStateOf(true) }
    DisposableEffect(Unit) {
        mounted.value = true
        onDispose { mounted.value = false }
    }
    DawnSyncSheet(
        title = stringResource(if (unbinding == null) R.string.sync_sheet_bind_account else R.string.sheets_v2_unbind_title),
        onDismissRequest = onDismiss,
        isBusy = submitting,
        securePolicy = SecureFlagPolicy.SecureOn,
        returnFocusRequester = returnFocusRequester,
        headerAction = if (unbinding == null) { interactive ->
            DawnSyncTonalButton(
                stringResource(R.string.sheets_v2_bind),
                onClick = {
                    val scope = targetScope
                    if (!submitting && scope != null && ownsScope()) {
                        attempted = true
                        failed = false
                        if (issue == null) {
                            submitting = true
                            provider = selectedProvider
                            viewModel.bindEduCredentials(selectedProvider, endpoint, account, password, scope.profileId) { result ->
                                if (mounted.value && ownsScope()) {
                                    submitting = false
                                    if (result == CredentialBindingUiEvent.Saved) {
                                        password = ""
                                        closeSheet()
                                    } else {
                                        failed = true
                                    }
                                }
                            }
                        }
                    }
                },
                enabled = interactive && targetScope != null && currentScope == targetScope,
            )
        } else null,
    ) { enabled, _ ->
        val reducedMotion = LocalReducedMotion.current
        AnimatedContent(
            targetState = unbinding,
            transitionSpec = { DawnMotionTokens.cardTabTransform(reducedMotion) },
            contentKey = { it != null },
            label = "EduAccountUnbindConfirm",
        ) { targetUnbind ->
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (targetUnbind != null) {
                    val currentTarget = currentScope == targetScope && visibleUnbind == targetUnbind
                    val providerLabel = stringResource(
                        if (targetUnbind.provider == SyncProviderType.ZF) R.string.sync_sheet_zf else R.string.sync_sheet_qidi,
                    )
                    SyncSheetNote(
                        stringResource(R.string.sheets_v2_unbind_warning, providerLabel),
                        Modifier.padding(horizontal = 6.dp), error = true,
                    )
                    if (!currentTarget || failed) {
                        SyncSheetNote(stringResource(R.string.sync_sheet_unbind_failed), error = true)
                    }
                    SyncSheetConfirmation(
                        enabled && currentTarget, stringResource(R.string.sheets_v2_unbind),
                        onCancel = { if (!submitting) { unbindTarget = null; failed = false } },
                        onConfirm = {
                            if (!submitting && unbindTarget === targetUnbind && ownsScope() &&
                                viewModel.canUnbindEduCredentials(targetUnbind)) {
                                submitting = true
                                failed = false
                                viewModel.unbindEduCredentials(targetUnbind) { result ->
                                    if (mounted.value && ownsScope()) {
                                        submitting = false
                                        if (result == CredentialBindingUiEvent.Cleared) {
                                            closeSheet()
                                        } else failed = true
                                    }
                                }
                            }
                        },
                    )
                } else {
                    SyncProviderSegment(selectedProvider, enabled) { provider = it }
                    DawnSyncSection("") {
                        SyncFormRow(
                            stringResource(R.string.sheets_v2_zf_endpoint), endpoint, { endpoint = it; failed = false },
                            enabled, keyboardType = KeyboardType.Uri,
                        )
                        SyncFormRow(
                            stringResource(R.string.sheets_v2_student_number), account, { account = it; failed = false },
                            enabled, showDivider = true,
                        )
                        SyncFormRow(
                            stringResource(R.string.sheets_v2_password), password, { password = it; failed = false },
                            enabled, showDivider = true, keyboardType = KeyboardType.Password, secret = true,
                        )
                    }
                    if (attempted && (issue != null || failed)) {
                        SyncSheetNote(
                            stringResource(issue ?: R.string.sync_sheet_bind_failed),
                            Modifier.padding(horizontal = 6.dp), error = true,
                        )
                    }
                    SyncSheetNote(stringResource(R.string.sync_sheet_bind_hint), Modifier.padding(horizontal = 6.dp))
                    if (editing && !forceZf) {
                        DawnSyncSection("") {
                            DawnSyncListItem(
                                stringResource(R.string.sync_sheet_unbind),
                                onClick = {
                                    if (!submitting && visibleUnbind != null && ownsScope() &&
                                        viewModel.canUnbindEduCredentials(visibleUnbind)) {
                                        failed = false
                                        unbindTarget = visibleUnbind
                                    }
                                },
                                danger = true, enabled = enabled && currentScope == targetScope && visibleUnbind != null,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SyncProviderSegment(selected: SyncProviderType, enabled: Boolean, onSelect: (SyncProviderType) -> Unit) {
    val palette = rememberDawnSyncBackupPalette()
    val reduced = LocalReducedMotion.current
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1f else -1f
    BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup(), contentAlignment = Alignment.CenterStart) {
        val choiceWidth = maxWidth / 2
        val offset by animateDpAsState(
            if (selected == SyncProviderType.ZF) 0.dp else choiceWidth,
            if (reduced) snap() else DawnMotionTokens.syncControlSpring(), label = "syncProviderThumb",
        )
        Box(Modifier.fillMaxWidth().height(37.dp).background(palette.surfaceL2, RoundedCornerShape(12.dp)))
        Box(
            Modifier.width(choiceWidth - 6.dp).height(31.dp)
                .graphicsLayer { translationX = direction * (offset + 3.dp).toPx() }
                .background(palette.surfaceL1, RoundedCornerShape(9.dp)),
        )
        Row(Modifier.fillMaxWidth()) {
            for (provider in listOf(SyncProviderType.ZF, SyncProviderType.QIDI)) {
                Box(
                    Modifier.weight(1f).heightIn(min = 48.dp).selectable(
                        selected = provider == selected, enabled = enabled, role = Role.RadioButton,
                        onClick = { onSelect(provider) },
                    ).padding(horizontal = 6.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(if (provider == SyncProviderType.ZF) R.string.sync_sheet_zf else R.string.sync_sheet_qidi),
                        color = if (provider == selected) palette.textPrimary else palette.textSecondary,
                        fontSize = 13.sp, textAlign = TextAlign.Center, lineHeight = 18.sp,
                    )
                }
            }
        }
    }
}

private fun isEduNetworkEndpoint(raw: String): Boolean {
    val value = raw.trim()
    val url = if ("://" in value) value else "https://$value"
    val uri = Uri.parse(url)
    return URLUtil.isNetworkUrl(url) && !uri.host.isNullOrBlank() && uri.userInfo == null
}

/**
 * 判断入口地址是否符合正方教务系统特征
 *
 * 规则：
 * - 允许用户省略 scheme（自动补全为 https）
 * - 必须是合法的网络 URL
 * - host/path 中包含 “jwgl” 关键字（覆盖常见正方入口）
 */
internal fun isZfEndpoint(raw: String): Boolean {
    val trimmed = raw.trim().trimEnd('/')
    if (trimmed.isBlank()) return false
    val withScheme = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
        trimmed
    } else {
        "https://$trimmed"
    }
    val candidate = if (URLUtil.isNetworkUrl(withScheme)) withScheme else URLUtil.guessUrl(withScheme)
    if (!URLUtil.isNetworkUrl(candidate)) return false
    return runCatching {
        val uri = Uri.parse(candidate)
        val host = uri.host.orEmpty()
        val path = uri.path.orEmpty()
        (host + path).lowercase().contains("jwgl")
    }.getOrDefault(false)
}

/** LocalConfiguration 会随界面语言更新，键中包含 locale 以同步刷新格式化结果。 */
@Composable
private fun rememberBackupDateFormatter(zoneId: ZoneId = ZoneId.systemDefault()): SimpleDateFormat {
    val locale = LocalConfiguration.current.locales[0]
    return remember(locale, zoneId) {
        SimpleDateFormat("yyyy-MM-dd HH:mm", locale).apply { timeZone = TimeZone.getTimeZone(zoneId) }
    }
}

/** 错误和状态文案保持可读，并让读屏播报错误变化。 */
@Composable
private fun SettingsNote(message: String, error: Boolean = false) {
    Text(
        message,
        style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = if (error) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
    )
}

/** 设置确认共用智能底栏，提交条件与对话框整体忙碌态分别由调用方提供。 */
@Composable
private fun SettingsConfirmationActions(
    confirmLabel: Int,
    onDismiss: () -> Unit,
    actionsEnabled: Boolean,
    confirmEnabled: Boolean,
    destructive: Boolean,
    onConfirm: () -> Unit,
) {
    DawnDialogActions(
        actions = listOf(
            DawnDialogAction(stringResource(CoreUiR.string.dawn_cancel), onDismiss, DawnDialogActionKind.Cancel),
            DawnDialogAction(
                label = stringResource(confirmLabel),
                onClick = onConfirm,
                kind = if (destructive) DawnDialogActionKind.Destructive else DawnDialogActionKind.Primary,
                enabled = confirmEnabled,
            ),
        ),
        actionsEnabled = actionsEnabled,
    )
}

@Composable
private fun SyncSheetNote(
    message: String,
    modifier: Modifier = Modifier,
    error: Boolean = false,
    accent: Boolean = false,
) {
    val palette = rememberDawnSyncBackupPalette()
    Text(
        message,
        if (error) modifier.semantics { liveRegion = LiveRegionMode.Polite } else modifier,
        color = when {
            error -> palette.danger
            accent -> palette.accent
            else -> palette.textSecondary
        },
        fontSize = 12.5.sp, lineHeight = 18.sp,
    )
}

@Composable
private fun SyncSheetConfirmation(
    enabled: Boolean,
    confirmLabel: String,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DawnSyncNeutralButton(
            stringResource(CoreUiR.string.dawn_cancel), onCancel, Modifier.weight(1f), actionRow = true,
        )
        DawnSyncTonalButton(confirmLabel, onConfirm, Modifier.weight(1f), enabled = enabled, danger = true)
    }
}
