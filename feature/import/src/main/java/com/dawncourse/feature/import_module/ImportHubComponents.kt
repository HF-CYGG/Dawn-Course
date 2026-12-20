package com.dawncourse.feature.import_module

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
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
