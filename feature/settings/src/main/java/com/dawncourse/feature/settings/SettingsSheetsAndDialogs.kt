package com.dawncourse.feature.settings

import android.content.ClipData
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
