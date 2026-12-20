package com.dawncourse.feature.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudQueue
import com.dawncourse.core.ui.components.DawnSyncConnectionIndicator
import com.dawncourse.core.ui.components.DawnSyncConnectionState
import com.dawncourse.core.ui.components.DawnSyncListItem
import com.dawncourse.core.ui.components.DawnSyncSection
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import com.dawncourse.core.domain.model.SyncProviderType

/** 数据设置的四组入口，共用设置壳滚动和返回。 */
@Composable
internal fun SettingsDataSyncSection(
    webDavConnection: DawnSyncConnectionState,
    webDavLastSuccess: String?,
    boundProvider: SyncProviderType?,
    legacyUnbindTarget: EduUnbindTarget?,
    lastSyncDesc: String,
    clearDataFocus: FocusRequester,
    onShowDialog: (SettingsDialogState) -> Unit,
    onOpenWebDav: () -> Unit,
    localBackupContent: @Composable () -> Unit,
    onExportCalendar: () -> Unit
) {
    val connectionDescription = stringResource(
        when (webDavConnection) {
            DawnSyncConnectionState.Unconfigured -> R.string.sync_home_webdav_unconfigured
            DawnSyncConnectionState.Checking -> R.string.sync_home_webdav_checking
            DawnSyncConnectionState.Connected -> R.string.sync_home_webdav_connected
            DawnSyncConnectionState.Disconnected -> R.string.sync_home_webdav_disconnected
        },
    )
    DawnSyncSection(title = stringResource(R.string.sync_home_cloud)) {
        DawnSyncListItem(
            title = stringResource(R.string.settings_webdav_sync),
            subtitle = if (webDavLastSuccess == null) connectionDescription else
                stringResource(R.string.sync_home_webdav_success, connectionDescription, webDavLastSuccess),
            icon = Icons.Outlined.CloudQueue,
            onClick = onOpenWebDav,
            trailing = { DawnSyncConnectionIndicator(webDavConnection) },
            showChevron = true,
        )
    }
    PreferenceCategory(title = stringResource(R.string.storage_local_group)) {
        localBackupContent()
        SettingRow(
            title = stringResource(R.string.settings_export_calendar),
            description = stringResource(R.string.settings_export_calendar_desc),
            icon = { Icon(Icons.Default.Event, null) },
            onClick = onExportCalendar,
            showArrow = true,
        )
    }
    PreferenceCategory(title = stringResource(R.string.storage_education_group)) {
        SettingRow(
            title = stringResource(R.string.settings_credential_binding),
            description = if (boundProvider != null) {
                stringResource(R.string.settings_account_bound, boundProvider.name)
            } else {
                stringResource(R.string.settings_account_unbound)
            },
            icon = { Icon(Icons.Default.CloudSync, null) },
            action = {
                Text(
                    text = stringResource(
                        if (boundProvider != null) R.string.settings_unbind_action else R.string.settings_bind_action,
                    ),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            },
            onClick = {
                if (boundProvider == null) {
                    onShowDialog(SettingsDialogState.BindZf)
                } else {
                    legacyUnbindTarget?.takeIf { it.provider == boundProvider }
                        ?.let { onShowDialog(SettingsDialogState.UnbindConfirm(it)) }
                }
            },
            showArrow = true,
        )
    }
    PreferenceCategory(title = stringResource(R.string.settings_danger_zone)) {
        Box(Modifier.focusRequester(clearDataFocus)) {
            SettingsDangerRow(
                title = stringResource(R.string.settings_clear_all),
                icon = { Icon(Icons.Default.DeleteForever, null) },
                onClick = { onShowDialog(SettingsDialogState.ClearAllData) },
            )
        }
    }
}

