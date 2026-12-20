package com.dawncourse.core.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import com.dawncourse.core.ui.R
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.rememberDawnSyncBackupPalette

/** 同步与备份的静默分组。空标题表示抽屉中的无标题组卡。 */
@Composable
fun DawnSyncSection(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = rememberDawnSyncBackupPalette()
    Column(modifier.fillMaxWidth()) {
        if (title.isNotEmpty()) {
            Text(
                title, Modifier.padding(start = 12.dp, bottom = 8.dp).semantics { heading() },
                color = palette.textSecondary, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                letterSpacing = 0.12.sp,
            )
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = palette.surfaceL1,
            contentColor = palette.textPrimary,
        ) {
            Column(content = content)
        }
    }
}

/** 行主体点击与行尾独立动作分别保留语义；分割线绘制在行顶部。 */
@Composable
fun DawnSyncListItem(
    title: String,
    subtitle: String? = null,
    icon: ImageVector? = null,
    onClick: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    showChevron: Boolean = false,
    showDivider: Boolean = false,
    danger: Boolean = false,
    modifier: Modifier = Modifier,
    monoSubtitle: Boolean = false,
    enabled: Boolean = true,
) {
    DawnSyncListItemContent(
        title, subtitle, icon, onClick, trailing, showChevron, showDivider, danger, modifier,
        monoSubtitle, enabled, null,
    )
}

/** 账号行可在副标题后放置连通状态，行尾仍保留独立的编辑动作。 */
@Composable
fun DawnSyncAccountItem(
    title: String,
    subtitle: String,
    icon: ImageVector,
    state: DawnSyncConnectionState,
    onClick: (() -> Unit)?,
    trailing: @Composable () -> Unit,
    enabled: Boolean = true,
) {
    DawnSyncListItemContent(
        title, subtitle, icon, onClick, trailing, false, false, false, Modifier, false, enabled,
        subtitleEnd = { DawnSyncConnectionIndicator(state) },
    )
}

@Composable
private fun DawnSyncListItemContent(
    title: String,
    subtitle: String?,
    icon: ImageVector?,
    onClick: (() -> Unit)?,
    trailing: (@Composable () -> Unit)?,
    showChevron: Boolean,
    showDivider: Boolean,
    danger: Boolean,
    modifier: Modifier,
    monoSubtitle: Boolean,
    enabled: Boolean,
    subtitleEnd: (@Composable () -> Unit)?,
) {
    val palette = rememberDawnSyncBackupPalette()
    val titleColor = if (danger) palette.danger else palette.textPrimary
    val interaction = if (onClick == null) Modifier else Modifier.clickable(enabled = enabled, onClick = onClick)
    Box(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 54.dp).then(interaction)
                .padding(horizontal = 16.dp, vertical = if (trailing == null) 13.dp else 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (icon != null) {
                Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                    Icon(icon, null, Modifier.size(20.dp), tint = palette.textSecondary)
                }
            }
            Column(Modifier.weight(1f).padding(vertical = if (trailing == null) 0.dp else 10.dp)) {
                Text(title, color = titleColor, fontSize = 15.sp, lineHeight = 20.25.sp, fontWeight = FontWeight.Medium)
                if (subtitle != null) {
                    Row(
                        Modifier.padding(top = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            subtitle, Modifier.weight(1f, fill = false),
                            color = palette.textSecondary,
                            fontSize = if (monoSubtitle) 12.sp else 12.5.sp,
                            lineHeight = if (monoSubtitle) 16.8.sp else 17.5.sp,
                            fontFamily = if (monoSubtitle) FontFamily.Monospace else null,
                        )
                        subtitleEnd?.invoke()
                    }
                }
            }
            trailing?.invoke()
            if (showChevron) {
                val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                Canvas(Modifier.size(16.dp)) {
                    val inner = size.width * if (rtl) 0.63f else 0.37f
                    val tip = size.width * if (rtl) 0.37f else 0.63f
                    val middle = Offset(tip, center.y)
                    drawLine(palette.textTertiary, Offset(inner, size.height * 0.25f), middle, 1.35.dp.toPx(), StrokeCap.Round)
                    drawLine(palette.textTertiary, middle, Offset(inner, size.height * 0.75f), 1.35.dp.toPx(), StrokeCap.Round)
                }
            }
        }
        if (showDivider) {
            HorizontalDivider(
                Modifier.padding(start = if (icon == null) 16.dp else 50.dp, end = 16.dp),
                thickness = if (palette.surfaceL0.luminance() < 0.5f) 1.dp else 0.5.dp,
                color = palette.hairline,
            )
        }
    }
}

/** 30dp 胶囊的视觉高度与 48dp 实际交互高度解耦。 */
@Composable
fun DawnSyncTonalButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    danger: Boolean = false,
) {
    val palette = rememberDawnSyncBackupPalette()
    SyncTonalButton(
        label, onClick, modifier, enabled,
        if (danger) palette.danger else palette.accent,
        if (danger) palette.dangerSoft else palette.accentSoft,
    )
}

/** 已配置账号的编辑和高危操作的取消使用中性底色。 */
@Composable
fun DawnSyncNeutralButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    actionRow: Boolean = false,
) {
    val palette = rememberDawnSyncBackupPalette()
    SyncTonalButton(label, onClick, modifier, enabled, palette.textPrimary, palette.surfaceL2, actionRow)
}

@Composable
private fun SyncTonalButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier,
    enabled: Boolean,
    foreground: Color,
    background: Color,
    actionRow: Boolean = false,
) {
    val shape = if (actionRow) RoundedCornerShape(12.dp) else CircleShape
    Box(
        modifier.widthIn(min = 48.dp).heightIn(min = 48.dp)
            .clip(shape).clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
        propagateMinConstraints = false,
    ) {
        Box(
            (if (actionRow) Modifier.fillMaxWidth() else Modifier)
                .heightIn(min = if (actionRow) 42.dp else 30.dp)
                .background(background, shape).padding(horizontal = 14.dp, vertical = 5.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                label, color = foreground.copy(alpha = if (enabled) 1f else 0.60f),
                fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

/** 连通性圆点的四个可访问状态。 */
enum class DawnSyncConnectionState {
    /** 尚未绑定远程配置。 */
    Unconfigured,
    /** 正在探测当前配置。 */
    Checking,
    /** 探测成功。 */
    Connected,
    /** 探测失败。 */
    Disconnected,
}

/** 状态描述独立于颜色及动画，缩放设置不会隐藏检测状态。 */
@Composable
fun DawnSyncConnectionIndicator(state: DawnSyncConnectionState, modifier: Modifier = Modifier) {
    val description = stringResource(when (state) {
        DawnSyncConnectionState.Unconfigured -> R.string.dawn_sync_unconfigured
        DawnSyncConnectionState.Checking -> R.string.dawn_sync_checking
        DawnSyncConnectionState.Connected -> R.string.dawn_sync_connected
        DawnSyncConnectionState.Disconnected -> R.string.dawn_sync_disconnected
    })
    val palette = rememberDawnSyncBackupPalette()
    val reduced = LocalReducedMotion.current
    AnimatedContent(
        state,
        modifier.size(13.dp).semantics {
            contentDescription = description
            liveRegion = LiveRegionMode.Polite
        },
        transitionSpec = { DawnMotionTokens.cardMicroFadeTransform(reduced) },
        contentAlignment = Alignment.Center,
        label = "syncConnection",
    ) { current ->
        when (current) {
            DawnSyncConnectionState.Checking -> SyncProgressRing()
            DawnSyncConnectionState.Unconfigured -> Box(Modifier.size(9.dp).background(palette.textTertiary, CircleShape))
            DawnSyncConnectionState.Connected -> Box(Modifier.size(9.dp).background(palette.success, CircleShape))
            DawnSyncConnectionState.Disconnected -> Box(Modifier.size(9.dp).background(palette.danger, CircleShape))
        }
    }
}

@Composable
private fun SyncProgressRing() {
    val palette = rememberDawnSyncBackupPalette()
    val rotation = if (LocalReducedMotion.current) null else {
        rememberInfiniteTransition(label = "syncProgress").animateFloat(
            0f, 360f, infiniteRepeatable(tween(750, easing = LinearEasing)), label = "ringRotation",
        )
    }
    Canvas(Modifier.size(13.dp)) {
        val stroke = 1.8.dp.toPx()
        drawCircle(palette.surfaceL3, radius = (size.minDimension - stroke) / 2f, style = Stroke(stroke))
        drawArc(
            palette.accent, (rotation?.value ?: 0f) - 90f, 90f, false,
            topLeft = Offset(stroke / 2, stroke / 2),
            size = Size(size.width - stroke, size.height - stroke),
            style = Stroke(stroke),
        )
    }
}
