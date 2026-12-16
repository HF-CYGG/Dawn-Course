package com.dawncourse.feature.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.dawncourse.core.domain.model.SyncProviderType

/** 数据设置的四组入口，共用设置壳滚动和返回。 */
@Composable
internal fun SettingsDataSyncSection(
    boundProvider: SyncProviderType?,
    lastSyncDesc: String,
    onShowDialog: (SettingsDialogState) -> Unit,
    onOpenWebDav: () -> Unit,
    localBackupContent: @Composable () -> Unit,
    onExportCalendar: () -> Unit
) {
    PreferenceCategory(title = stringResource(R.string.storage_cloud_group)) {
        SettingRow(
            title = stringResource(R.string.settings_webdav_sync),
            description = lastSyncDesc,
            icon = { Icon(Icons.Default.Cloud, null) },
            onClick = onOpenWebDav,
            showArrow = true,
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
                onShowDialog(
                    if (boundProvider != null) SettingsDialogState.UnbindConfirm(boundProvider)
                    else SettingsDialogState.BindZf,
                )
            },
            showArrow = true,
        )
    }
    PreferenceCategory(title = stringResource(R.string.settings_danger_zone)) {
        SettingsDangerRow(
            title = stringResource(R.string.settings_clear_all),
            icon = { Icon(Icons.Default.DeleteForever, null) },
            onClick = { onShowDialog(SettingsDialogState.ClearAllData) }
        )
    }
}

