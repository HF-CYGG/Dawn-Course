package com.dawncourse.app

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.dawncourse.core.data.local.startup.DatabaseRecoveryActionFailure
import com.dawncourse.core.data.local.startup.DatabaseRecoveryActionResult
import com.dawncourse.core.data.local.startup.DatabaseRecoveryEntryMode
import com.dawncourse.core.data.local.startup.DatabaseRecoveryReason
import com.dawncourse.core.data.local.startup.DatabaseStartupRuntime
import com.dawncourse.core.domain.model.WebDavCredentials
import com.dawncourse.core.domain.util.runSuspendCatching
import com.dawncourse.core.ui.components.DawnActionDialog
import com.dawncourse.core.ui.components.DawnSectionCard
import com.dawncourse.core.ui.components.DawnSheetHeader
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.Typography
import com.dawncourse.core.ui.theme.dawnCardBorder
import com.dawncourse.core.ui.theme.rememberDawnSurfacePalette
import kotlinx.coroutines.launch

/** 可恢复模式下，结果跟随发起该操作的卡片。 */
private enum class RecoveryAction {
    LOCAL_BACKUP, WEB_DAV, ABANDON,
}

/** 跳板真正启动后才保持 busy 等待进程移交；失败必须立即恢复可操作状态。 */
internal fun recoveryBusyAfterRestartAttempt(restartStarted: Boolean): Boolean = restartStarted

/**
 * 不创建任何 Repository/ViewModel 的数据库恢复页。
 *
 * SAF 与 WebDAV 均调用不依赖原 AppDatabase 的 bootstrap 流程；放弃数据必须二次确认。
 */
@Composable
fun DatabaseRecoveryScreen(
    reason: DatabaseRecoveryReason,
    entryMode: DatabaseRecoveryEntryMode,
    runtime: DatabaseStartupRuntime,
    onRestartRequired: () -> Boolean
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var recoveryAction by rememberSaveable { mutableStateOf<RecoveryAction?>(null) }
    var serverUrl by rememberSaveable { mutableStateOf("") }
    var username by rememberSaveable { mutableStateOf("") }
    // 只在当前界面内存保留密码，避免明文进入可恢复的 Activity 状态。
    var password by remember { mutableStateOf("") }
    var confirmAbandon by rememberSaveable { mutableStateOf(false) }
    val markerRetryFailedMessage = stringResource(R.string.database_recovery_marker_retry_failed)
    val actionFailureMessage = stringResource(R.string.database_recovery_action_failed)

    /** 安全重启交接失败后，保留当前恢复页并重新开放原操作。 */
    fun restart() {
        val restartStarted = onRestartRequired()
        busy = recoveryBusyAfterRestartAttempt(restartStarted)
        if (!restartStarted) message = actionFailureMessage
    }

    /** 所有更改过恢复数据的操作沿用同一结果映射和忙碌锁。 */
    fun submit(source: RecoveryAction, action: suspend () -> DatabaseRecoveryActionResult) {
        if (busy) return
        recoveryAction = source
        busy = true
        message = null
        scope.launch {
            val result = runSuspendCatching { action() }.getOrElse {
                message = actionFailureMessage
                busy = false
                return@launch
            }
            when (result) {
                DatabaseRecoveryActionResult.RestartRequired -> restart()
                is DatabaseRecoveryActionResult.Failed -> {
                    message = recoveryFailureMessage(context, result.reason)
                    busy = false
                }
            }
        }
    }

    val localBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) submit(RecoveryAction.LOCAL_BACKUP) { runtime.restoreFromLocalBackup(uri) }
    }

    StaticStartupTheme {
        StartupSafeContent(centered = entryMode != DatabaseRecoveryEntryMode.ACTIONS_AVAILABLE) {
            DawnSheetHeader(
                title = stringResource(R.string.database_recovery_title),
                icon = Icons.Rounded.Security,
            )
            DawnSectionCard {
                Text(recoveryReasonMessage(reason), style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(R.string.database_recovery_explanation),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            when (entryMode) {
                DatabaseRecoveryEntryMode.RESTART_REQUIRED -> {
                    DawnSectionCard {
                        Text(stringResource(R.string.database_recovery_restart_required))
                        Button(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            enabled = !busy,
                            onClick = {
                                if (!busy) {
                                    message = null
                                    restart()
                                }
                            },
                        ) {
                            Text(stringResource(R.string.database_recovery_restart_action))
                        }
                        RecoveryActionFeedback(busy, message)
                    }
                }
                DatabaseRecoveryEntryMode.MARKER_RETRY_REQUIRED -> {
                    DawnSectionCard {
                        Text(stringResource(R.string.database_recovery_marker_retry_required))
                        Button(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            enabled = !busy,
                            onClick = {
                                if (!busy) {
                                    busy = true
                                    message = null
                                    scope.launch {
                                        val retried = runSuspendCatching { runtime.retryRecoveryMarker() }.getOrElse {
                                            message = markerRetryFailedMessage
                                            busy = false
                                            return@launch
                                        }
                                        if (!retried) message = markerRetryFailedMessage
                                        busy = false
                                    }
                                }
                            },
                        ) {
                            Text(stringResource(R.string.database_recovery_marker_retry_action))
                        }
                        RecoveryActionFeedback(busy, message)
                    }
                }
                DatabaseRecoveryEntryMode.ACTIONS_AVAILABLE -> {
                    DawnSectionCard(
                        title = stringResource(R.string.database_recovery_local_title),
                        icon = Icons.Rounded.FolderOpen,
                    ) {
                        Button(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            enabled = !busy,
                            onClick = {
                                localBackupLauncher.launch(
                                    arrayOf("application/json", "application/octet-stream")
                                )
                            },
                        ) {
                            Text(stringResource(R.string.database_recovery_local_backup))
                        }
                        if (recoveryAction == RecoveryAction.LOCAL_BACKUP) RecoveryActionFeedback(busy, message)
                    }
                    DawnSectionCard(
                        title = stringResource(R.string.database_recovery_webdav_title),
                        icon = Icons.Rounded.CloudDownload,
                    ) {
                        RecoveryInput(serverUrl, { serverUrl = it }, R.string.database_recovery_webdav_server, !busy, KeyboardType.Uri)
                        RecoveryInput(username, { username = it }, R.string.database_recovery_webdav_username, !busy, KeyboardType.Text)
                        RecoveryInput(password, { password = it }, R.string.database_recovery_webdav_password, !busy, KeyboardType.Password)
                        FilledTonalButton(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            enabled = !busy && serverUrl.isNotBlank(),
                            onClick = {
                                if (!busy) {
                                    // 提交后释放输入焦点，短屏也能为恢复反馈留出键盘占用的空间。
                                    focusManager.clearFocus()
                                    keyboard?.hide()
                                    submit(RecoveryAction.WEB_DAV) {
                                        runtime.restoreFromWebDav(
                                            WebDavCredentials(serverUrl.trim(), username, password)
                                        )
                                    }
                                }
                            },
                        ) {
                            Text(stringResource(R.string.database_recovery_webdav_restore))
                        }
                        if (recoveryAction == RecoveryAction.WEB_DAV) RecoveryActionFeedback(busy, message)
                    }
                    val scheme = MaterialTheme.colorScheme
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(DawnDesignTokens.RadiusCard),
                        color = rememberDawnSurfacePalette().cardBackground,
                        border = dawnCardBorder(scheme.error.copy(alpha = 0.35f)),
                    ) {
                        Column(
                            Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(Icons.Rounded.Warning, contentDescription = null, tint = scheme.error)
                                Text(
                                    stringResource(R.string.database_recovery_danger_title),
                                    modifier = Modifier.semantics { heading() },
                                    style = MaterialTheme.typography.titleMedium,
                                    color = scheme.error,
                                )
                            }
                            OutlinedButton(
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                enabled = !busy,
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = scheme.error),
                                border = dawnCardBorder(scheme.error.copy(alpha = 0.35f)),
                                onClick = { if (!busy) confirmAbandon = true },
                            ) {
                                Text(stringResource(R.string.database_recovery_abandon))
                            }
                            if (recoveryAction == RecoveryAction.ABANDON) RecoveryActionFeedback(busy, message)
                        }
                    }
                }
            }
        }

        // 二次确认复用同一个静态主题。只有可恢复模式且空闲时才向 Runtime 提交。
        if (confirmAbandon && entryMode == DatabaseRecoveryEntryMode.ACTIONS_AVAILABLE) {
            val scheme = MaterialTheme.colorScheme
            val dismiss: () -> Unit = { if (!busy) confirmAbandon = false }
            DawnActionDialog(
                onDismissRequest = dismiss,
                title = stringResource(R.string.database_recovery_abandon_confirm_title),
                icon = Icons.Rounded.Warning,
                iconTint = scheme.error,
                onClose = dismiss,
                isSaving = busy,
                actions = { enabled ->
                    TextButton(onClick = dismiss, enabled = enabled) {
                        Text(stringResource(R.string.database_recovery_cancel))
                    }
                    Button(
                        enabled = enabled,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = scheme.error,
                            contentColor = scheme.onError,
                        ),
                        onClick = {
                            if (confirmAbandon && !busy) {
                                confirmAbandon = false
                                submit(RecoveryAction.ABANDON) { runtime.abandonInaccessibleData() }
                            }
                        },
                    ) {
                        Text(stringResource(R.string.database_recovery_abandon_confirm))
                    }
                },
            ) {
                Text(
                    stringResource(R.string.database_recovery_abandon_confirm_message),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

/** 布局完成后将这次进度或脱敏失败滚到可见区域。 */
@Composable
private fun RecoveryActionFeedback(busy: Boolean, message: String?) {
    if (!busy && message == null) return

    key(busy, message) {
        val requester = remember { BringIntoViewRequester() }
        var placed by remember { mutableStateOf(false) }
        LaunchedEffect(placed) {
            if (placed) requester.bringIntoView()
        }
        Column(
            modifier = Modifier.fillMaxWidth()
                .bringIntoViewRequester(requester)
                .onGloballyPositioned { placed = true },
        ) {
            if (busy) {
                Row(
                    modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text(
                        stringResource(R.string.database_recovery_busy),
                        modifier = Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            message?.let {
                Text(
                    it,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}

/** 外层锁失败时只给出安全退出提示，不展示无法执行的恢复按钮。 */
@Composable
fun DatabaseStartupBlockedScreen() {
    StaticStartupTheme {
        StartupSafeContent(centered = true) {
            DawnSectionCard(
                title = stringResource(R.string.database_startup_blocked_title),
                icon = Icons.Rounded.Security,
            ) {
                Text(
                    stringResource(R.string.database_startup_blocked_message),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

/** 启动故障面共享纯静态颜色和排版，系统深浅模式不依赖应用数据。 */
@Composable
internal fun StaticStartupTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) startupDarkColors else startupLightColors,
        typography = Typography,
        content = content,
    )
}

private val startupDarkColors = darkColorScheme()
private val startupLightColors = lightColorScheme()

/** 先处理系统栏与键盘再分配滚动视口，宽屏内容保持居中。 */
@Composable
internal fun StartupSafeContent(centered: Boolean, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier = Modifier.fillMaxSize(), color = rememberDawnSurfacePalette().pageBackground) {
        Column(
            modifier = Modifier.fillMaxSize().systemBarsPadding().imePadding()
                .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = if (centered) Arrangement.Center else Arrangement.Top,
        ) {
            Column(
                modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                content = content,
            )
        }
    }
}

/** 恢复输入使用原有字段。密码启用掩码和密码键盘。 */
@Composable
private fun RecoveryInput(
    value: String,
    onChange: (String) -> Unit,
    label: Int,
    enabled: Boolean,
    keyboardType: KeyboardType,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(stringResource(label)) },
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, autoCorrectEnabled = false),
        visualTransformation = if (keyboardType == KeyboardType.Password) PasswordVisualTransformation()
            else VisualTransformation.None,
    )
}

/** 恢复原因不展示异常、路径或密钥细节。 */
@Composable
private fun recoveryReasonMessage(reason: DatabaseRecoveryReason): String = when (reason) {
    DatabaseRecoveryReason.KeyMissingOrInvalid,
    DatabaseRecoveryReason.ExistingEnvelopeCannotBeReplaced,
    DatabaseRecoveryReason.KeyProvisioningFailed -> stringResource(R.string.database_recovery_reason_key)
    DatabaseRecoveryReason.CorruptOrUnknown,
    DatabaseRecoveryReason.CrashRecoveryFailed,
    DatabaseRecoveryReason.MigrationFailed,
    DatabaseRecoveryReason.DatabaseOpenFailed,
    DatabaseRecoveryReason.RecoveryStateCorrupt,
    DatabaseRecoveryReason.RestoreFailed,
    DatabaseRecoveryReason.IntegrityVerificationFailed -> {
        stringResource(R.string.database_recovery_reason_data)
    }
}

/** 将稳定失败枚举转换为不会泄漏底层信息的前台提示。 */
private fun recoveryFailureMessage(context: Context, failure: DatabaseRecoveryActionFailure): String = when (failure) {
    DatabaseRecoveryActionFailure.NotInRecoveryMode -> context.getString(R.string.database_recovery_failure_state)
    DatabaseRecoveryActionFailure.BackupUnreadable -> context.getString(R.string.database_recovery_failure_unreadable)
    DatabaseRecoveryActionFailure.BackupTooLarge -> context.getString(R.string.database_recovery_failure_too_large)
    DatabaseRecoveryActionFailure.BackupInvalid -> context.getString(R.string.database_recovery_failure_invalid)
    DatabaseRecoveryActionFailure.WebDavAddressInvalid -> context.getString(R.string.database_recovery_failure_webdav_address)
    DatabaseRecoveryActionFailure.WebDavAuthenticationFailed -> context.getString(R.string.database_recovery_failure_webdav_auth)
    DatabaseRecoveryActionFailure.WebDavUnavailable -> context.getString(R.string.database_recovery_failure_webdav_unavailable)
    DatabaseRecoveryActionFailure.KeyResetFailed,
    DatabaseRecoveryActionFailure.DatabaseRestoreFailed,
    DatabaseRecoveryActionFailure.SettingsRestoreFailed,
    DatabaseRecoveryActionFailure.AbandonFailed -> context.getString(R.string.database_recovery_failure_internal)
}
