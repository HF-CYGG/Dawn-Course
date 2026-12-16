package com.dawncourse.feature.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.DawnStatusPill
import com.dawncourse.core.ui.theme.rememberDawnSettingsSurfacePalette

@Composable
internal fun SettingsAboutPage(
    versionName: String,
    hasAvailableUpdate: Boolean,
    onCheckUpdate: () -> Unit,
    onRepoClick: () -> Unit,
    onLicenseClick: () -> Unit,
) {
    val context = LocalContext.current
    val appIcon = remember(context) {
        runCatching { context.packageManager.getApplicationIcon(context.packageName) }.getOrNull()
    }
    val surfaces = rememberDawnSettingsSurfacePalette()
    val scheme = MaterialTheme.colorScheme
    val canInteract = LocalSettingsPageInteraction.current
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(
            modifier = Modifier.size(88.dp),
            shape = RoundedCornerShape(DawnDesignTokens.RadiusListGroup),
            color = surfaces.card,
            contentColor = scheme.primary,
        ) {
            Box(contentAlignment = Alignment.Center) {
                if (appIcon != null) {
                    AsyncImage(
                        model = appIcon,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize().padding(10.dp),
                        contentScale = ContentScale.Fit,
                    )
                } else {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(38.dp))
                }
            }
        }
        Text(
            text = stringResource(R.string.settings_navigation_app_name),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        if (versionName.isNotBlank()) {
            DawnStatusPill(
                text = stringResource(R.string.settings_app_version, versionName),
                containerColor = scheme.primaryContainer,
                contentColor = scheme.onPrimaryContainer,
            )
        }
        if (hasAvailableUpdate) SettingsAvailableUpdatePill()
        Text(
            text = stringResource(R.string.sheets_v2_brand_note),
            style = MaterialTheme.typography.bodyMedium,
            color = scheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        FilledTonalButton(
            enabled = canInteract(),
            onClick = onCheckUpdate,
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Icon(Icons.Outlined.SystemUpdate, null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.settings_check_update))
        }
    }
    PreferenceCategory(title = stringResource(R.string.settings_navigation_project_group)) {
        SettingRow(
            title = stringResource(R.string.sheets_v2_repository),
            icon = { Icon(Icons.Default.Code, null) },
            onClick = onRepoClick,
            showArrow = true,
            showDivider = true,
        )
        SettingRow(
            title = stringResource(R.string.sheets_v2_license),
            icon = { Icon(Icons.Default.Description, null) },
            onClick = onLicenseClick,
            showArrow = true,
        )
    }
}

@Composable
internal fun SettingsAvailableUpdatePill() {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    DawnStatusPill(
        text = stringResource(R.string.settings_navigation_update_available),
        containerColor = if (dark) Color(0xFF59302D) else Color(0xFFFFDFDA),
        contentColor = if (dark) Color(0xFFFFBCB1) else Color(0xFF7D261B),
    )
}
