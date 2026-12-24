package com.dawncourse.feature.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.sp
import com.dawncourse.core.domain.model.SyncProviderType
import com.dawncourse.core.ui.components.DawnSyncConnectionIndicator
import com.dawncourse.core.ui.components.DawnSyncConnectionState
import com.dawncourse.core.ui.components.DawnSyncListItem
import com.dawncourse.core.ui.components.DawnSyncSection
import com.dawncourse.core.ui.components.DawnSyncTonalButton
import com.dawncourse.core.ui.theme.rememberDawnSyncBackupPalette
import com.dawncourse.core.ui.theme.tabularNumbers

/** 聚合同步与备份的四组操作，凭据、预览和实际写入仍由各自入口管理。 */
@Composable
internal fun SettingsDataSyncSection(
    boundProvider: SyncProviderType?,
    webDavConnection: DawnSyncConnectionState,
    webDavLastSuccess: String?,
    eduPendingCount: Int?,
    clearDataFocus: FocusRequester,
    bindingFocus: FocusRequester,
    legacyUnbindTarget: EduUnbindTarget?,
    onOpenClearData: () -> Unit,
    onOpenLegacyUnbind: (EduUnbindTarget) -> Unit,
    onOpenBinding: () -> Unit,
    onOpenWebDav: () -> Unit,
    localBackupContent: @Composable () -> Unit,
    onExportCalendar: (() -> Unit)?,
    onOpenEduSync: (() -> Unit)?,
) {
    val palette = rememberDawnSyncBackupPalette()
    val eduProvider = when (boundProvider) {
        SyncProviderType.ZF -> stringResource(R.string.sync_home_provider_zf)
        SyncProviderType.QIDI -> stringResource(R.string.sync_home_provider_qidi)
        else -> null
    }
    val legacyProvider = boundProvider?.takeIf { eduProvider == null }
    val visibleUnbindTarget = legacyUnbindTarget?.takeIf { it.provider == legacyProvider }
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
    DawnSyncSection(title = stringResource(R.string.sync_home_local)) {
        localBackupContent()
        DawnSyncListItem(
            title = stringResource(R.string.sync_home_calendar),
            subtitle = stringResource(R.string.sync_home_calendar_details),
            onClick = onExportCalendar,
            enabled = onExportCalendar != null,
            showChevron = true,
        )
    }
    DawnSyncSection(title = stringResource(R.string.sync_home_edu)) {
        if (onOpenEduSync != null) {
            DawnSyncListItem(
                title = stringResource(R.string.next_edu_title),
                subtitle = if (eduProvider == null) stringResource(R.string.sync_home_edu_manual) else
                    stringResource(R.string.sync_home_edu_linked, eduProvider),
                icon = Icons.Outlined.Sync,
                onClick = onOpenEduSync,
                trailing = if (eduPendingCount != null && eduPendingCount > 0) {
                    {
                        Text(
                            stringResource(R.string.sync_home_edu_pending, eduPendingCount),
                            fontSize = 12.sp,
                            color = palette.accent,
                            style = MaterialTheme.typography.labelMedium.tabularNumbers(),
                        )
                    }
                } else null,
                showDivider = true,
                showChevron = true,
            )
        }
        DawnSyncListItem(
            title = stringResource(R.string.sync_home_edu_account),
            subtitle = when {
                eduProvider != null -> eduProvider
                legacyProvider != null -> stringResource(R.string.settings_account_bound, legacyProvider.name)
                else -> stringResource(R.string.sync_home_edu_unbound)
            },
            icon = Icons.Outlined.PersonOutline,
            trailing = {
                DawnSyncTonalButton(
                    label = stringResource(
                        when {
                            eduProvider != null -> R.string.sync_home_edu_edit
                            legacyProvider != null -> R.string.settings_unbind_action
                            else -> R.string.settings_bind_action
                        },
                    ),
                    onClick = {
                        if (legacyProvider != null) visibleUnbindTarget?.let(onOpenLegacyUnbind)
                        else onOpenBinding()
                    },
                    modifier = Modifier.focusRequester(bindingFocus),
                    enabled = legacyProvider == null || visibleUnbindTarget != null,
                )
            },
        )
    }
    DawnSyncSection(title = stringResource(R.string.sync_home_data)) {
        DawnSyncListItem(
            title = stringResource(R.string.settings_clear_all),
            onClick = onOpenClearData,
            danger = true,
            modifier = Modifier.focusRequester(clearDataFocus),
        )
    }
}
