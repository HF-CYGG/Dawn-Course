package com.dawncourse.feature.settings

import android.content.ClipData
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
import com.dawncourse.core.ui.components.DawnSyncTonalButton
import com.dawncourse.core.ui.feedback.rememberDawnFeedbackFocusReturn
import com.dawncourse.core.ui.theme.rememberDawnSyncBackupPalette
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.webkit.URLUtil
import android.widget.Toast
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
    data class UnbindConfirm(val provider: SyncProviderType) : SettingsDialogState()
}

/** 独立窗口沿用设置 ViewModel 的入口，当前学期编辑已由壳持有固定目标。 */
@Composable
internal fun SettingsDialogManager(
    dialogState: SettingsDialogState,
    settings: AppSettings,
    viewModel: SettingsViewModel,
    context: Context,
    onDismiss: () -> Unit,
) {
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
        SettingsDialogState.BindZf -> BindAccountDialog(
            title = stringResource(R.string.sheets_v2_bind_zf),
            onDismiss = onDismiss,
            onConfirm = { endpoint, username, password ->
                viewModel.bindZfCredentials(endpoint = endpoint, username = username, password = password)
                onDismiss()
            },
        )
        is SettingsDialogState.UnbindConfirm -> SettingsConfirmation(
            title = stringResource(R.string.sheets_v2_unbind_title),
            message = stringResource(R.string.sheets_v2_unbind_warning, dialogState.provider.name),
            confirmLabel = R.string.sheets_v2_unbind,
            destructive = true,
            onDismiss = onDismiss,
            onConfirm = {
                viewModel.clearSyncCredentials()
                onDismiss()
            },
        )
        SettingsDialogState.ClearAllData -> SettingsConfirmation(
            title = stringResource(R.string.sheets_v2_clear_title),
            message = stringResource(R.string.sheets_v2_clear_warning),
            confirmLabel = R.string.sheets_v2_clear,
            destructive = true,
            onDismiss = onDismiss,
            onConfirm = {
                viewModel.clearAllData()
                onDismiss()
                Toast.makeText(context, R.string.sheets_v2_cleared, Toast.LENGTH_SHORT).show()
            },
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
                    Toast.makeText(context, R.string.sheets_v2_open_settings_failed, Toast.LENGTH_SHORT).show()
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

/** 本地与云端备份共用的明确预览，确认窗口显示完整学期名。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BackupPreviewDetails(
    preview: LocalBackupPreview,
    formatter: SimpleDateFormat,
    cloud: Boolean,
    fullNames: Boolean,
) {
    val stamp = formatter.format(Date(preview.exportTime))
    val version = if (cloud) {
        stringResource(R.string.sheets_v2_format_version, preview.version)
    } else {
        val name = preview.appVersionName.ifBlank { stringResource(R.string.sheets_v2_unknown) }
        stringResource(R.string.settings_app_version, name)
    }
    val scheme = MaterialTheme.colorScheme
    Text(stringResource(R.string.sheets_v2_exported_at, stamp), style = MaterialTheme.typography.bodyMedium.tabularNumbers())
    Text(version, style = MaterialTheme.typography.bodyMedium.tabularNumbers(), color = scheme.onSurfaceVariant)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (cloud) {
            DawnStatusPill(stringResource(R.string.sheets_v2_profile_count, preview.profileCount), scheme.primaryContainer, scheme.onPrimaryContainer)
        }
        DawnStatusPill(stringResource(R.string.sheets_v2_semester_count, preview.semesterCount), scheme.secondaryContainer, scheme.onSecondaryContainer)
        DawnStatusPill(stringResource(R.string.sheets_v2_course_count, preview.courseCount), scheme.secondaryContainer, scheme.onSecondaryContainer)
    }
    if (cloud) {
        SettingsNote(stringResource(R.string.sheets_v2_rule_count, preview.calendarPolicyCount, preview.dateExceptionCount))
    }
    val names = preview.semesterNames
    if (fullNames && names.isNotEmpty()) {
        SettingsNote(names.joinToString(" · "))
    } else if (!fullNames && names.isNotEmpty()) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            names.take(3).forEach { name ->
                DawnStatusPill(name, scheme.surfaceContainerHigh, scheme.onSurface)
            }
        }
    } else if (!cloud && names.isEmpty()) {
        SettingsNote(stringResource(R.string.sheets_v2_no_semester_names))
    }
}

/** WebDAV 设置页复用现有服务契约，页面返回由设置壳统一消费。 */
@Composable
internal fun WebDavSyncSettingsPage(
    settings: AppSettings,
    credentials: WebDavCredentials?,
    remoteInfo: WebDavSyncResult?,
    actionResult: WebDavSyncResult?,
    source: WebDavBackupSource,
    archivedId: String?,
    busy: Boolean,
    isBusy: () -> Boolean,
    context: Context,
    onSave: (serverUrl: String, username: String, password: String, onSaved: () -> Unit) -> Unit,
    onClear: () -> Unit,
    onToggleAutoSync: (Boolean) -> Unit,
    onSetAutoSyncMode: (WebDavAutoSyncMode) -> Unit,
    onSetAutoSyncFixedAt: (Long) -> Unit,
    onSetAutoSyncIntervalValue: (Int) -> Unit,
    onSetAutoSyncIntervalUnit: (WebDavAutoSyncIntervalUnit) -> Unit,
    onSetAutoSyncWifiOnly: (Boolean) -> Unit,
    onRefreshRemote: () -> Unit,
    onUpload: (WebDavUploadRequest) -> Unit,
    onDismissUpload: (WebDavUploadRevision) -> Unit,
    onPreviewCurrent: () -> Unit,
    onPreviewHistory: (String) -> Unit,
    onPreviewVersion: (Int) -> Unit,
    onDownload: (WebDavSyncResult) -> Unit,
) {
    var showEditPanel by remember { mutableStateOf(false) }
    var clearingAccount by remember { mutableStateOf(false) }
    var restoreConfirmation by remember { mutableStateOf<WebDavSyncResult?>(null) }
    var handledUpload by remember { mutableStateOf<WebDavUploadRevision?>(null) }
    val latestRemote by rememberUpdatedState(remoteInfo)
    val latestResult by rememberUpdatedState(actionResult)
    val ownsPage = LocalSettingsPageInteraction.current
    val active = ownsPage()
    val usable = active && !busy
    val zoneId = ZoneId.systemDefault()
    val formatter = rememberBackupDateFormatter(zoneId)

    LaunchedEffect(active, credentials, clearingAccount) {
        if (!active || (clearingAccount && credentials == null)) {
            showEditPanel = false
            clearingAccount = false
        }
        if (!active) restoreConfirmation = null
    }
    // 切换编辑区时保留所选历史 ID，恢复与冲突确认也独立于连接卡片的生命周期。
    val historyId = (source as? WebDavBackupSource.History)?.id
    var historyText by remember(historyId) { mutableStateOf(historyId.orEmpty()) }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        val configured = credentials
        if (configured == null) {
            DawnSectionCard(title = stringResource(R.string.sheets_v2_webdav_setup), icon = Icons.Default.Link) {
                SettingsNote(stringResource(R.string.storage_webdav_setup_help))
                Button(
                    onClick = { if (ownsPage() && !isBusy()) showEditPanel = true },
                    enabled = usable,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.storage_webdav_add_account)) }
            }
        } else {
            WebDavConnectionCard(configured, remoteInfo, busy, usable) {
                if (ownsPage() && !isBusy()) showEditPanel = true
            }
            WebDavBackupCard(
                remoteInfo = remoteInfo,
                source = source,
                archivedId = archivedId,
                busy = !usable,
                formatter = formatter,
                historyText = historyText,
                onHistoryChange = { historyText = it.take(128) },
                onCopyId = { id ->
                    if (ownsPage()) {
                        context.getSystemService(ClipboardManager::class.java)?.let { clipboard ->
                            clipboard.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.sheets_v2_history_id), id))
                            Toast.makeText(context, R.string.sheets_v2_history_id_copied, Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                onRefreshRemote = { if (ownsPage() && !isBusy()) onRefreshRemote() },
                onUpload = { if (ownsPage() && !isBusy()) onUpload(WebDavUploadRequest.Manual) },
                onPreviewCurrent = { if (ownsPage() && !isBusy()) onPreviewCurrent() },
                onPreviewHistory = { if (ownsPage() && !isBusy()) onPreviewHistory(it) },
                onPreviewVersion = { if (ownsPage() && !isBusy()) onPreviewVersion(it) },
                onRestore = {
                    val snapshot = latestRemote
                    if (ownsPage() && !isBusy() && snapshot === remoteInfo && snapshot?.success == true &&
                        snapshot.restoreRevision != null && snapshot.preview != null
                    ) {
                        restoreConfirmation = snapshot
                    }
                },
            )
            WebDavScheduleCard(
                settings = settings,
                busy = !usable,
                formatter = formatter,
                zoneId = zoneId,
                onToggleAutoSync = { if (ownsPage() && !isBusy()) onToggleAutoSync(it) },
                onSetAutoSyncMode = { if (ownsPage() && !isBusy()) onSetAutoSyncMode(it) },
                onSetAutoSyncFixedAt = { if (ownsPage() && !isBusy()) onSetAutoSyncFixedAt(it) },
                onSetAutoSyncIntervalValue = { if (ownsPage() && !isBusy()) onSetAutoSyncIntervalValue(it) },
                onSetAutoSyncIntervalUnit = { if (ownsPage() && !isBusy()) onSetAutoSyncIntervalUnit(it) },
            onSetAutoSyncWifiOnly = { if (ownsPage() && !isBusy()) onSetAutoSyncWifiOnly(it) },
            )
        }
    }
    // 冲突确认从当前操作结果取得，而非由一次性副作用复制，弹层重开仍会核对同一个 revision。
    val uploadConflict = actionResult
    val uploadRevision = uploadConflict?.uploadRevision
    if (!active) return
    if (uploadConflict != null && uploadRevision != null && handledUpload != uploadRevision) {
        val dismiss: () -> Unit = {
            if (ownsPage() && !isBusy() && latestResult?.uploadRevision == uploadRevision && handledUpload != uploadRevision) {
                handledUpload = uploadRevision
                onDismissUpload(uploadRevision)
            }
        }
        DawnActionDialog(
            title = stringResource(R.string.sheets_v2_overwrite_title),
            icon = Icons.Default.Warning,
            onDismissRequest = dismiss,
            onClose = dismiss,
            isSaving = busy,
            footer = { enabled ->
                DawnDialogActions(
                    actions = listOf(
                        DawnDialogAction(
                            label = stringResource(R.string.sheets_v2_force_upload),
                            onClick = {
                                if (ownsPage() && !isBusy() && latestResult?.uploadRevision == uploadRevision &&
                                    handledUpload != uploadRevision
                                ) {
                                    handledUpload = uploadRevision
                                    onUpload(WebDavUploadRequest.Confirm(uploadRevision))
                                }
                            },
                            kind = DawnDialogActionKind.Destructive,
                        ),
                        // 取消须在点击时消费当前令牌，排在末尾可在纵排时沉底。
                        DawnDialogAction(
                            label = stringResource(CoreUiR.string.dawn_cancel),
                            onClick = dismiss,
                            kind = DawnDialogActionKind.Secondary,
                        ),
                    ),
                    actionsEnabled = enabled,
                )
            },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                uploadConflict.remoteLastModified?.let {
                    Text(
                        stringResource(R.string.sheets_v2_exported_at, formatter.format(Date(it))),
                        style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
                    )
                }
                SettingsNote(stringResource(R.string.sheets_v2_overwrite_warning), error = true)
            }
        }
    } else if (showEditPanel) {
        WebDavAccountForm(
            credentials = credentials,
            busy = busy,
            canSubmit = { ownsPage() && !isBusy() },
            onDismiss = { if (ownsPage() && !isBusy()) showEditPanel = false },
            onSave = { endpoint, name, secret ->
                onSave(endpoint, name, secret) { showEditPanel = false }
            },
            onClear = {
                clearingAccount = true
                onClear()
            },
        )
    } else {
        restoreConfirmation?.let { snapshot ->
            snapshot.preview?.let { preview ->
                val canRestore = !busy && snapshot === remoteInfo && snapshot.restoreRevision != null
                val dismiss = { restoreConfirmation = null }
                DawnActionDialog(
                    title = stringResource(R.string.sheets_v2_cloud_confirm),
                    icon = Icons.Default.Warning,
                    onDismissRequest = dismiss,
                    onClose = dismiss,
                    isSaving = busy,
                    footer = { enabled ->
                        SettingsConfirmationActions(
                            confirmLabel = R.string.sheets_v2_confirm_download,
                            onDismiss = dismiss,
                            actionsEnabled = enabled,
                            confirmEnabled = canRestore,
                            destructive = true,
                        ) {
                            // 再次检查最新预览的对象身份，仅提交展示过的快照和其中的 restoreRevision。
                            if (ownsPage() && !isBusy() && restoreConfirmation === snapshot &&
                                snapshot === latestRemote && snapshot.restoreRevision != null
                            ) {
                                restoreConfirmation = null
                                onDownload(snapshot)
                            }
                        }
                    },
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        snapshot.restoreRevision?.let {
                            Text(webDavSourceLabel(it.source), style = MaterialTheme.typography.titleSmall.tabularNumbers())
                        }
                        BackupPreviewDetails(preview, formatter, cloud = true, fullNames = true)
                        SettingsNote(stringResource(R.string.sheets_v2_cloud_restore_warning), error = true)
                        if (snapshot !== remoteInfo) SettingsNote(stringResource(R.string.sheets_v2_preview_changed), error = true)
                    }
                }
            }
        }
    }
}

/** 表单草稿只放在内存中，错误文案不回显地址和凭据。 */
@Composable
private fun WebDavAccountForm(
    credentials: WebDavCredentials?,
    busy: Boolean,
    canSubmit: () -> Boolean,
    onDismiss: () -> Unit,
    onSave: (String, String, String) -> Unit,
    onClear: () -> Unit,
) {
    var endpoint by remember { mutableStateOf(credentials?.serverUrl.orEmpty()) }
    var username by remember { mutableStateOf(credentials?.username.orEmpty()) }
    var password by remember { mutableStateOf(credentials?.password.orEmpty()) }
    var attempted by remember { mutableStateOf(false) }
    var awaitingSave by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val issue = storageRequiredField(endpoint, username, password)
    val error = if (attempted) issue ?: R.string.storage_webdav_save_failed.takeIf { failed } else null
    val editingEnabled = !busy && !awaitingSave
    LaunchedEffect(awaitingSave, busy) {
        if (!awaitingSave || busy) return@LaunchedEffect
        // 保存回执只有成功分支。复查实时忙碌位，避免快速失败时合并的状态变化卡住表单。
        while (!canSubmit()) delay(60)
        awaitingSave = false
        failed = true
    }
    DawnFormSheet(
        title = stringResource(R.string.sheets_v2_webdav_setup),
        onDismissRequest = onDismiss,
        error = error?.let { stringResource(it) },
        isSaving = !editingEnabled,
        actions = { enabled ->
            DawnDialogActions(
                actions = listOf(
                    DawnDialogAction(stringResource(CoreUiR.string.dawn_cancel), onDismiss, DawnDialogActionKind.Cancel),
                    DawnDialogAction(stringResource(R.string.sheets_v2_connect), {
                        if (!awaitingSave && canSubmit()) {
                            attempted = true
                            failed = false
                            if (issue == null) {
                                awaitingSave = true
                                onSave(endpoint, username, password)
                            }
                        }
                    }),
                ),
                actionsEnabled = enabled,
            )
        },
    ) {
        StorageAccountField(
            endpoint, { endpoint = it; failed = false }, R.string.sheets_v2_server_url,
            editingEnabled, keyboardType = KeyboardType.Uri,
            placeholder = stringResource(R.string.sheets_v2_server_example),
        )
        StorageAccountField(username, { username = it; failed = false }, R.string.sheets_v2_username, editingEnabled)
        StorageAccountField(
            password, { password = it; failed = false }, R.string.sheets_v2_app_password,
            editingEnabled, keyboardType = KeyboardType.Password, secret = true,
        )
        if (credentials != null) {
            TextButton(onClick = { if (!awaitingSave && canSubmit()) onClear() }, enabled = editingEnabled) {
                Text(stringResource(R.string.sheets_v2_clear_account), color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

/** 空值可在提交后定位，其余地址规则由既有绑定或保存入口执行。 */
private fun storageRequiredField(endpoint: String, username: String, password: String): Int? = when {
    endpoint.isBlank() -> R.string.storage_address_required
    username.isBlank() -> R.string.storage_username_required
    password.isBlank() -> R.string.storage_password_required
    else -> null
}

/** 表单行提供可访问标签。敏感值通过密码键盘和掩码在本窗口内编辑。 */
@Composable
private fun StorageAccountField(
    value: String,
    onChange: (String) -> Unit,
    label: Int,
    enabled: Boolean,
    keyboardType: KeyboardType = KeyboardType.Text,
    placeholder: String? = null,
    secret: Boolean = false,
) {
    val name = stringResource(label)
    val scheme = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.bodyLarge.copy(
        color = if (enabled) scheme.onSurface else scheme.onSurfaceVariant,
        textAlign = TextAlign.End,
    )
    DawnFormRow(label = name) {
        BasicTextField(
            value = value,
            onValueChange = onChange,
            textStyle = style,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = name },
            enabled = enabled,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            cursorBrush = SolidColor(scheme.primary),
            decorationBox = { field ->
                Box(Modifier.fillMaxWidth().heightIn(min = 36.dp), contentAlignment = Alignment.CenterEnd) {
                    if (value.isEmpty() && placeholder != null) {
                        Text(placeholder, style = style, color = scheme.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth(), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    field()
                }
            },
        )
    }
}

/** 连接状态使用真实预览结果；未检查或找不到历史对象时不冒称已连接。 */
@Composable
private fun WebDavConnectionCard(
    credentials: WebDavCredentials,
    remoteInfo: WebDavSyncResult?,
    busy: Boolean,
    canEdit: Boolean,
    onEdit: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val (status, tint) = when {
        busy -> R.string.storage_webdav_checking to scheme.primary
        remoteInfo?.success == true -> R.string.storage_webdav_reachable to
            if (scheme.surface.luminance() < 0.5f) Color(0xFF88D0A5) else Color(0xFF246842)
        remoteInfo?.code == SyncErrorCode.AUTH_FAILED -> R.string.storage_webdav_auth_failed to scheme.error
        remoteInfo?.code == SyncErrorCode.NETWORK_ERROR -> R.string.storage_webdav_unreachable to scheme.error
        remoteInfo?.success == false -> R.string.storage_webdav_check_failed to scheme.error
        else -> R.string.storage_webdav_configured to scheme.onSurfaceVariant
    }
    DawnSectionCard(title = stringResource(R.string.storage_webdav_account)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(shape = RoundedCornerShape(DawnDesignTokens.RadiusSmall), color = scheme.secondaryContainer) {
                Icon(
                    Icons.Default.Cloud, contentDescription = null,
                    tint = scheme.onSecondaryContainer, modifier = Modifier.padding(8.dp).size(20.dp),
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(credentials.username, style = MaterialTheme.typography.bodyMedium)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                ) {
                    Box(Modifier.size(8.dp).background(tint, CircleShape))
                    Text(stringResource(status), color = tint, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        FilledTonalButton(onClick = onEdit, enabled = canEdit, modifier = Modifier.align(Alignment.End)) {
            Text(stringResource(R.string.sheets_v2_edit))
        }
    }
}

/** 云端版本、历史 ID 和备份/恢复入口属于同一张卡。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WebDavBackupCard(
    remoteInfo: WebDavSyncResult?,
    source: WebDavBackupSource,
    archivedId: String?,
    busy: Boolean,
    formatter: SimpleDateFormat,
    historyText: String,
    onHistoryChange: (String) -> Unit,
    onCopyId: (String) -> Unit,
    onRefreshRemote: () -> Unit,
    onUpload: () -> Unit,
    onPreviewCurrent: () -> Unit,
    onPreviewHistory: (String) -> Unit,
    onPreviewVersion: (Int) -> Unit,
    onRestore: () -> Unit,
) {
    var showLegacyVersions by remember { mutableStateOf(false) }
    val latestBusy by rememberUpdatedState(busy)
    val scheme = MaterialTheme.colorScheme
    DawnSectionCard(title = stringResource(R.string.sheets_v2_cloud_title), icon = Icons.Default.Cloud) {
        val backupSource = remoteInfo?.restoreRevision?.source ?: source
        DawnStatusPill(webDavSourceLabel(backupSource), scheme.secondaryContainer, scheme.onSecondaryContainer)
        val remoteTimestamp = remoteInfo?.remoteLastModified
        val status = when {
            busy -> stringResource(R.string.sheets_v2_cloud_busy)
            remoteInfo == null -> stringResource(R.string.sheets_v2_cloud_preview_hint)
            !remoteInfo.success -> remoteInfo.message
            remoteTimestamp == null -> stringResource(R.string.sheets_v2_cloud_empty)
            else -> stringResource(R.string.sheets_v2_exported_at, formatter.format(Date(remoteTimestamp)))
        }
        SettingsNote(status, error = !busy && remoteInfo?.success == false)

        archivedId?.let { id ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.sheets_v2_archived_id), style = MaterialTheme.typography.labelMedium)
                Text(id, style = MaterialTheme.typography.bodyMedium.tabularNumbers())
                TextButton(onClick = { onCopyId(id) }) { Text(stringResource(R.string.sheets_v2_copy_id)) }
            }
        }
        OutlinedTextField(
            value = historyText,
            onValueChange = onHistoryChange,
            label = { Text(stringResource(R.string.sheets_v2_history_id)) },
            singleLine = true,
            enabled = !busy,
            shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
            textStyle = MaterialTheme.typography.bodyLarge.tabularNumbers(),
            modifier = Modifier.fillMaxWidth(),
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FilterChip(
                selected = source == WebDavBackupSource.Latest, onClick = onPreviewCurrent, enabled = !busy,
                label = { Text(stringResource(R.string.sheets_v2_latest)) },
            )
            FilterChip(
                selected = source is WebDavBackupSource.History, onClick = { onPreviewHistory(historyText) },
                enabled = !busy && historyText.isNotBlank(),
                label = { Text(stringResource(R.string.sheets_v2_history)) },
            )
            Box {
                FilterChip(
                    selected = source is WebDavBackupSource.Version,
                    onClick = { showLegacyVersions = true }, enabled = !busy,
                    label = { Text(stringResource(R.string.sheets_v2_old_version)) },
                    trailingIcon = { Icon(Icons.Default.ArrowDropDown, contentDescription = null) },
                )
                AnimatedDropdownMenu(
                    expanded = showLegacyVersions && !busy,
                    onDismissRequest = { showLegacyVersions = false },
                    transformOrigin = TransformOrigin(0.8f, 0f),
                ) {
                    for (version in WebDavBackup.CURRENT_VERSION - 1 downTo 1) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    stringResource(R.string.sheets_v2_version_file, version),
                                    style = MaterialTheme.typography.bodyLarge.tabularNumbers(),
                                )
                            },
                            enabled = showLegacyVersions && !busy,
                            onClick = {
                                if (showLegacyVersions && !latestBusy) {
                                    showLegacyVersions = false
                                    onPreviewVersion(version)
                                }
                            },
                        )
                    }
                }
            }
        }
        if (source != WebDavBackupSource.Latest) {
            TextButton(onClick = onRefreshRemote, enabled = !busy) { Text(stringResource(R.string.sheets_v2_refresh_source)) }
        }
        DawnDialogActions(
            listOf(
                DawnDialogAction(stringResource(R.string.sheets_v2_backup_now), onUpload),
                DawnDialogAction(
                    label = stringResource(R.string.sheets_v2_review_restore),
                    onClick = onRestore,
                    kind = DawnDialogActionKind.Secondary,
                    enabled = remoteInfo?.success == true && remoteInfo.restoreRevision != null && remoteInfo.preview != null,
                ),
            ),
            actionsEnabled = !busy,
        )
    }
}

/** 显示本次预览命中的实际文件或历史 ID。 */
@Composable
private fun webDavSourceLabel(source: WebDavBackupSource): String = when (source) {
    WebDavBackupSource.Latest -> stringResource(R.string.sheets_v2_latest_backup)
    is WebDavBackupSource.Version -> stringResource(R.string.sheets_v2_version_file, source.version)
    is WebDavBackupSource.History -> stringResource(R.string.sheets_v2_named_history, source.id)
}

/** 固定时刻和间隔设置均沿用现有回调；选中的日期只在 UI 边界使用 UTC 表示。 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun WebDavScheduleCard(
    settings: AppSettings,
    busy: Boolean,
    formatter: SimpleDateFormat,
    zoneId: ZoneId,
    onToggleAutoSync: (Boolean) -> Unit,
    onSetAutoSyncMode: (WebDavAutoSyncMode) -> Unit,
    onSetAutoSyncFixedAt: (Long) -> Unit,
    onSetAutoSyncIntervalValue: (Int) -> Unit,
    onSetAutoSyncIntervalUnit: (WebDavAutoSyncIntervalUnit) -> Unit,
    onSetAutoSyncWifiOnly: (Boolean) -> Unit,
) {
    val reduced = LocalReducedMotion.current
    val pageActive = LocalSettingsPageInteraction.current()
    val latestBusy by rememberUpdatedState(busy)
    val mode = settings.webDavAutoSyncMode
    val autoSync = settings.enableWebDavAutoSync
    val autoSyncLabel = stringResource(R.string.sheets_v2_autosync)
    val fixedAt = settings.webDavAutoSyncFixedAt.takeIf { it > 0 }
    val fixedLocal = fixedAt?.let { Instant.ofEpochMilli(it).atZone(zoneId) }
    var showDatePicker by remember { mutableStateOf(false) }
    var pendingDate by remember { mutableStateOf<LocalDate?>(null) }
    // 输入中的空串保留为草稿；外部更新时同步，并只提交有效的间隔。
    var intervalValueText by remember { mutableStateOf(settings.webDavAutoSyncIntervalValue.toString()) }
    LaunchedEffect(settings.webDavAutoSyncIntervalValue) {
        intervalValueText = settings.webDavAutoSyncIntervalValue.toString()
    }
    val modeLabels = listOf(
        stringResource(R.string.sheets_v2_fixed_mode),
        stringResource(R.string.sheets_v2_interval_mode),
    )
    val modes = listOf(WebDavAutoSyncMode.FIXED_TIME, WebDavAutoSyncMode.INTERVAL)

    DawnSectionCard(title = stringResource(R.string.sheets_v2_autosync), icon = Icons.Default.Schedule) {
        Row(
            Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.sheets_v2_autosync_help), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Switch(
                checked = autoSync,
                onCheckedChange = onToggleAutoSync,
                enabled = !busy,
                modifier = Modifier.semantics {
                    // 开关与标题关联，避免读屏只提示开关状态。
                    contentDescription = autoSyncLabel
                },
            )
        }
        androidx.compose.animation.AnimatedVisibility(
            visible = autoSync,
            modifier = if (autoSync) Modifier else Modifier.semantics { hideFromAccessibility() },
            enter = if (reduced) fadeIn(tween(DawnMotionTokens.DURATION_REDUCED_MS)) else
                expandVertically(DawnMotionTokens.smoothSpring()) + fadeIn(tween(200, delayMillis = 40)),
            exit = if (reduced) fadeOut(tween(DawnMotionTokens.DURATION_REDUCED_MS)) else
                shrinkVertically(DawnMotionTokens.snappySpring()) + fadeOut(tween(120)),
        ) {
            val enabled = autoSync && !busy
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val wifiLabel = stringResource(R.string.sync_sheet_wifi)
                Row(
                    Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(wifiLabel, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    Switch(
                        checked = settings.webDavAutoSyncWifiOnly,
                        onCheckedChange = { if (pageActive && !latestBusy) onSetAutoSyncWifiOnly(it) },
                        enabled = enabled && pageActive,
                        modifier = Modifier.semantics { contentDescription = wifiLabel },
                    )
                }
                DawnSegmentedControl(
                    options = modes,
                    selectedIndex = modes.indexOf(mode),
                    labelOf = { item -> modeLabels[modes.indexOf(item)] },
                    onSelect = { _, item -> if (enabled && !latestBusy) onSetAutoSyncMode(item) },
                    modifier = if (enabled) Modifier else Modifier.semantics { disabled() },
                )
                if (mode == WebDavAutoSyncMode.FIXED_TIME) {
                    val stamp = fixedAt?.let { formatter.format(Date(it)) }
                        ?: stringResource(R.string.sheets_v2_not_set)
                    Text(
                        stringResource(R.string.sheets_v2_sync_at, stamp),
                        style = MaterialTheme.typography.bodyLarge.tabularNumbers(),
                    )
                    OutlinedButton(
                        onClick = { showDatePicker = true }, enabled = enabled,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.sheets_v2_pick_sync_date)) }
                } else {
                    OutlinedTextField(
                        value = intervalValueText,
                        onValueChange = { value ->
                            if (enabled && !latestBusy && value.length <= 4 && value.all(Char::isDigit)) {
                                intervalValueText = value
                                value.toIntOrNull()?.takeIf { it > 0 }?.let(onSetAutoSyncIntervalValue)
                            }
                        },
                        label = { Text(stringResource(R.string.sheets_v2_interval_amount)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        enabled = enabled,
                        singleLine = true,
                        shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
                        textStyle = MaterialTheme.typography.bodyLarge.tabularNumbers(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        WebDavAutoSyncIntervalUnit.entries.forEach { unit ->
                            val label = when (unit) {
                                WebDavAutoSyncIntervalUnit.MINUTES -> R.string.sheets_v2_minutes
                                WebDavAutoSyncIntervalUnit.HOURS -> R.string.sheets_v2_hours
                                WebDavAutoSyncIntervalUnit.DAYS -> R.string.sheets_v2_days
                            }
                            FilterChip(
                                selected = settings.webDavAutoSyncIntervalUnit == unit,
                                onClick = { if (enabled && !latestBusy) onSetAutoSyncIntervalUnit(unit) },
                                enabled = enabled,
                                label = { Text(stringResource(label)) },
                            )
                        }
                    }
                }
            }
        }
    }

    // 固定日期选择：先选日期，再选时间，组合为最终时间戳。
    if (pageActive && showDatePicker) {
        val initialDate = fixedLocal?.toLocalDate() ?: LocalDate.now(zoneId)
        val dateState = rememberDatePickerState(
            initialSelectedDateMillis = initialDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        )
        DawnDatePickerDialog(
            state = dateState,
            onDismissRequest = { showDatePicker = false },
            onConfirm = {
                showDatePicker = false
                if (!latestBusy) {
                    pendingDate = dateState.selectedDateMillis?.let { millis ->
                        Instant.ofEpochMilli(millis).atOffset(ZoneOffset.UTC).toLocalDate()
                    }
                }
            },
            title = stringResource(R.string.sheets_v2_pick_sync_date),
        )
    }

    pendingDate?.takeIf { pageActive }?.let { date ->
        OptimizedTimePickerDialog(
            initialTime = fixedLocal?.toLocalTime() ?: LocalTime.of(8, 0),
            onDismiss = { pendingDate = null },
            onConfirm = { time ->
                if (pendingDate == date && !latestBusy) {
                    // 以本地时区组装完整时间戳，并切换为固定日期模式。
                    val timestamp = date.atTime(time).atZone(zoneId).toInstant().toEpochMilli()
                    pendingDate = null
                    onSetAutoSyncMode(WebDavAutoSyncMode.FIXED_TIME)
                    onSetAutoSyncFixedAt(timestamp)
                }
            },
        )
    }
}

/**
 * 绑定教务账号对话框。
 *
 * 负责收集入口地址、学号与密码，并在提交时进行正方入口校验。
 *
 * @param title 对话框标题
 * @param onDismiss 关闭回调
 * @param onConfirm 校验通过后的提交回调
 */
@Composable
internal fun BindAccountDialog(
    title: String,
    onDismiss: () -> Unit,
    onConfirm: (endpoint: String, username: String, password: String) -> Unit
) {
    var endpoint by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var attempted by remember { mutableStateOf(false) }
    var submitted by remember { mutableStateOf(false) }
    val issue = storageRequiredField(endpoint, username, password)
        ?: R.string.sheets_v2_zf_address_error.takeUnless { isZfEndpoint(endpoint) }
    DawnFormSheet(
        title = title,
        onDismissRequest = onDismiss,
        error = if (attempted) issue?.let { stringResource(it) } else null,
        actions = { enabled ->
            DawnDialogActions(
                listOf(
                    DawnDialogAction(stringResource(CoreUiR.string.dawn_cancel), onDismiss, DawnDialogActionKind.Cancel),
                    DawnDialogAction(stringResource(R.string.sheets_v2_bind), {
                        // 保留原正方入口判定，仍提交原始输入给现有绑定流程。
                        attempted = true
                        if (issue == null && !submitted) {
                            submitted = true
                            onConfirm(endpoint, username, password)
                        }
                    }),
                ),
                actionsEnabled = enabled && !submitted,
            )
        },
    ) {
        StorageAccountField(
            endpoint, { endpoint = it }, R.string.sheets_v2_zf_endpoint, enabled = true,
            keyboardType = KeyboardType.Uri, placeholder = stringResource(R.string.sheets_v2_zf_example),
        )
        StorageAccountField(username, { username = it }, R.string.sheets_v2_student_number, enabled = true)
        StorageAccountField(
            password, { password = it }, R.string.sheets_v2_password, enabled = true,
            keyboardType = KeyboardType.Password, secret = true,
        )
    }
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
