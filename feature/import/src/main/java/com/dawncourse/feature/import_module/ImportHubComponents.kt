package com.dawncourse.feature.import_module

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dawncourse.core.domain.model.ImportUndoPreview
import com.dawncourse.core.ui.components.dawnSettingsClickable
import com.dawncourse.core.ui.feedback.DawnFeedbackWindowSlot
import com.dawncourse.core.ui.theme.pressScale
import com.dawncourse.core.ui.theme.rememberDawnSettingsSurfacePalette

/** 导入入口与抽屉复用的短行动标签，字号随系统设置缩放。 */
@Composable
internal fun ImportPillButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
    contentColor: Color = MaterialTheme.colorScheme.primary,
) {
    val interaction = remember { MutableInteractionSource() }
    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interaction,
        modifier = modifier.minimumInteractiveComponentSize().pressScale(interaction, enabled = enabled),
        color = color,
        contentColor = contentColor,
        shape = CircleShape,
    ) {
        Text(
            label,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            maxLines = 1,
            softWrap = false,
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

@Composable
internal fun ImportRecommendation(label: String = stringResource(R.string.import_v2_recommended)) {
    val primary = MaterialTheme.colorScheme.primary
    Text(
        label,
        modifier = Modifier.background(primary.copy(alpha = 0.14f), CircleShape)
            .padding(horizontal = 7.dp, vertical = 2.dp),
        style = MaterialTheme.typography.labelSmall,
        color = primary,
        maxLines = 1,
        softWrap = false,
    )
}

@Composable
internal fun ImportGroupDivider(start: Dp = 0.dp) {
    HorizontalDivider(Modifier.padding(start = start), 0.5.dp, rememberDawnSettingsSurfacePalette().divider)
}

/** 入口行共用中性图标槽，推荐入口仅给图标和推荐标签使用主题主色。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ImportHubOption(
    title: String,
    description: String,
    icon: ImageVector,
    enabled: Boolean,
    recommended: Boolean = false,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val surfaces = rememberDawnSettingsSurfacePalette()
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp)
            .dawnSettingsClickable(onClick, enabled = enabled, role = Role.Button)
            .padding(horizontal = if (recommended) 16.dp else 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(if (recommended) 40.dp else 36.dp).background(
                if (recommended) scheme.primary.copy(alpha = 0.14f) else surfaces.block,
                RoundedCornerShape(if (recommended) 12.dp else 11.dp),
            ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, Modifier.size(20.dp), tint = if (recommended) scheme.primary else scheme.onSurfaceVariant)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = surfaces.onSurface,
                    fontWeight = FontWeight.SemiBold,
                )
                if (recommended) ImportRecommendation()
            }
            Text(description, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
        Icon(
            Icons.AutoMirrored.Filled.ArrowForward, null, Modifier.size(18.dp),
            tint = scheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun ImportHubGroup(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp))
            .background(rememberDawnSettingsSurfacePalette().card),
        content = content,
    )
}

/** 按钮只确认调用时展示的批次，等待仓库的修订校验和事务结果。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ImportUndoSheet(
    preview: ImportUndoPreview,
    pending: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val saving by rememberUpdatedState(pending)
    val canChangeSheet = remember { { value: SheetValue -> value != SheetValue.Hidden || !saving } }
    ModalBottomSheet(
        onDismissRequest = { if (!pending) onDismiss() },
        sheetState = rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
            confirmValueChange = canChangeSheet,
        ),
        sheetGesturesEnabled = !pending,
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = !pending),
        containerColor = rememberDawnSettingsSurfacePalette().block,
        tonalElevation = 0.dp,
    ) {
        DawnFeedbackWindowSlot()
        Column(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.import_v2_undo_last), style = MaterialTheme.typography.titleLarge)
            Text(
                stringResource(R.string.import_hub_undo_target, preview.profileName, preview.semesterName),
                style = MaterialTheme.typography.titleSmall,
            )
            Text(stringResource(R.string.import_hub_undo_body), style = MaterialTheme.typography.bodyMedium)
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (pending) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                TextButton(onClick = onDismiss, enabled = !pending) {
                    Text(stringResource(R.string.import_v2_cancel), maxLines = 1, softWrap = false)
                }
                ImportPillButton(
                    stringResource(if (pending) R.string.import_hub_undo_pending else R.string.import_hub_undo_confirm),
                    onConfirm,
                    enabled = !pending,
                )
            }
        }
    }
}
