package com.dawncourse.feature.update

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dawncourse.core.ui.components.rememberDawnTintPressIndication
import com.dawncourse.core.ui.theme.DawnUpdatePalette

/** 两个更新抽屉共用把手和可选关闭触点。视觉图标置于 48dp 热区内部。 */
@Composable
internal fun UpdateSheetTop(
    palette: DawnUpdatePalette,
    enabled: Boolean,
    onClose: (() -> Unit)?,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(Modifier.fillMaxWidth()) {
        Box(
            Modifier.align(Alignment.TopCenter).size(36.dp, 4.dp)
                .background(palette.textPrimary.copy(alpha = 0.16f), CircleShape),
        )
        Box(Modifier.fillMaxWidth().padding(top = 22.dp), content = content)
        if (onClose != null) {
            Box(
                modifier = Modifier.align(Alignment.TopEnd).offset(x = 15.dp, y = (-5).dp)
                    .size(48.dp).clip(CircleShape)
                    .clickable(enabled = enabled, role = Role.Button, onClick = onClose),
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(30.dp).background(palette.surfaceL2, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.update_error_close),
                        modifier = Modifier.size(14.dp),
                        tint = palette.textSecondary,
                    )
                }
            }
        }
    }
}

/** 发布头图与正文之间的分隔线。 */
@Composable
internal fun UpdateSheetDivider(palette: DawnUpdatePalette) {
    Spacer(Modifier.height(18.dp))
    Spacer(Modifier.fillMaxWidth().height(1.dp).background(palette.hairline))
    Spacer(Modifier.height(16.dp))
}

internal data class UpdateTextAction(val text: String, val onClick: () -> Unit)

/** 次操作占用独立热区；相邻区域不重叠，字号较大时允许两行。 */
@Composable
internal fun UpdateSheetLinks(
    palette: DawnUpdatePalette,
    enabled: Boolean,
    first: UpdateTextAction?,
    second: UpdateTextAction? = null,
    reserveSpace: Boolean = false,
) {
    if (first == null && second == null && !reserveSpace) return
    // 给放大字号后的两行文案预留等高区域，切换阶段时主按钮保持同一位置。
    val actionHeight = with(LocalDensity.current) { maxOf(48.dp, 30.sp.toDp() + 8.dp) }
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp).heightIn(min = actionHeight),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        listOfNotNull(first, second).forEachIndexed { index, action ->
            if (index > 0) {
                Spacer(Modifier.width(1.dp).height(11.dp).background(palette.hairlineStrong))
            }
            Box(
                Modifier.weight(1f, fill = false).widthIn(min = 48.dp).heightIn(min = actionHeight)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(
                        enabled = enabled,
                        interactionSource = null,
                        indication = rememberDawnTintPressIndication(inScrollableContainer = false),
                        role = Role.Button,
                        onClick = action.onClick,
                    )
                    .padding(horizontal = 14.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    action.text,
                    color = palette.textSecondary,
                    fontSize = 12.5.sp,
                    lineHeight = 15.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}
