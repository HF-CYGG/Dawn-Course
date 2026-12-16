package com.dawncourse.feature.import_module

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.dawncourse.core.ui.R as CoreUiR
import com.dawncourse.core.ui.components.DawnActionDialog
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.DawnStatusPill
import com.dawncourse.core.ui.theme.dawnCardBorder
import com.dawncourse.core.ui.theme.rememberDawnSurfacePalette
import com.dawncourse.core.ui.theme.tabularNumbers

/** 仅展示当前授权状态提供的脱敏预览和来源，不接触上传载荷。 */
@Composable
fun LlmConsentDialog(
    uiState: ImportUiState,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    onCheckedChange: (Boolean) -> Unit,
    onSchoolNameChange: (String) -> Unit
) {
    if (!uiState.showLlmConsentDialog) return

    val scheme = MaterialTheme.colorScheme
    val muted = rememberDawnSurfacePalette().cardMutedBackground
    DawnActionDialog(
        title = stringResource(R.string.review_v2_consent_title),
        icon = Icons.Rounded.CloudUpload,
        onDismissRequest = onDismiss,
        onClose = onDismiss,
        actions = {
            TextButton(onClick = onDismiss) { Text(stringResource(CoreUiR.string.dawn_cancel)) }
            Button(onClick = onConfirm, enabled = uiState.llmConsentChecked) {
                Text(stringResource(R.string.review_v2_upload))
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.review_v2_consent_scope), style = MaterialTheme.typography.bodyMedium)
            if (uiState.llmConsentSourceUrl.isNotBlank()) {
                Text(
                    stringResource(R.string.review_v2_consent_origin, uiState.llmConsentSourceUrl),
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                )
            }
            DawnStatusPill(
                stringResource(R.string.review_v2_consent_length, uiState.llmConsentLength),
                scheme.secondaryContainer, scheme.onSecondaryContainer,
            )
            // 预览独立限制高度，正文仍可滚动到学校名和授权复选框。
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = muted,
                border = dawnCardBorder(),
            ) {
                Column(
                    Modifier.heightIn(min = 96.dp, max = 220.dp)
                        .verticalScroll(rememberScrollState()).padding(12.dp),
                ) {
                    Text(
                        uiState.llmConsentPreview.ifBlank { stringResource(R.string.review_v2_consent_empty) },
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace).tabularNumbers(),
                        color = scheme.onSurface,
                    )
                }
            }
            OutlinedTextField(
                value = uiState.llmConsentSchoolName,
                onValueChange = onSchoolNameChange,
                label = { Text(stringResource(R.string.review_v2_consent_school)) },
                placeholder = { Text(stringResource(R.string.review_v2_consent_school_example)) },
                supportingText = { Text(stringResource(R.string.review_v2_consent_school_help)) },
                shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            val shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium)
            Surface(shape = shape, color = muted) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(uiState.llmConsentChecked, role = Role.Checkbox, onValueChange = onCheckedChange)
                        .padding(12.dp),
                ) {
                    Checkbox(checked = uiState.llmConsentChecked, onCheckedChange = null)
                    Text(
                        stringResource(R.string.review_v2_consent_checkbox),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}
