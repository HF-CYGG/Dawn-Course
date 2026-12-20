package com.dawncourse.feature.organization

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dawncourse.core.domain.organization.OrganizationRole
import com.dawncourse.core.ui.components.DawnDatePickerDialog
import com.dawncourse.core.ui.components.DawnGlyphTone
import com.dawncourse.core.ui.components.DawnListRow
import com.dawncourse.core.ui.components.dawnGlyphColors
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.DawnStatusPill
import com.dawncourse.core.ui.theme.rememberDawnSettingsSurfacePalette
import com.dawncourse.core.ui.theme.tabularNumbers
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** 宽屏并排，窄屏让操作换行并保留自身触控高度。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OrganizationActions(content: @Composable () -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) { content() }
}

/** 成对的字段和按钮在可读宽度内等宽排列，放大字体时纵向排列。 */
@Composable
internal fun OrganizationPairedActions(
    first: @Composable (Modifier) -> Unit,
    second: @Composable (Modifier) -> Unit,
) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth / fontScale >= 300.dp) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                first(Modifier.weight(1f))
                second(Modifier.weight(1f))
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                first(Modifier.fillMaxWidth())
                second(Modifier.fillMaxWidth())
            }
        }
    }
}

/** 组织表单与班次卡中的块级表面。 */
@Composable
internal fun OrganizationBlock(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val surfaces = rememberDawnSettingsSurfacePalette()
    Surface(
        modifier = modifier,
        color = surfaces.block,
        contentColor = surfaces.onSurface,
        shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

/** 配对语义色保持文字和状态胶囊一致。 */
@Composable
internal fun OrganizationStatus(label: String, tone: DawnGlyphTone, modifier: Modifier = Modifier) {
    val colors = dawnGlyphColors(tone)
    DawnStatusPill(label, colors.containerColor, colors.contentColor, modifier)
}

/** 角色使用与权限等级一致的色调，文本始终显示实际角色。 */
@Composable
internal fun OrganizationRolePill(role: OrganizationRole) {
    val tone = when (role) {
        OrganizationRole.OWNER, OrganizationRole.ADMIN -> DawnGlyphTone.Primary
        OrganizationRole.SCHEDULER -> DawnGlyphTone.Teal
        OrganizationRole.MEMBER -> DawnGlyphTone.Secondary
        OrganizationRole.VIEWER -> DawnGlyphTone.Neutral
    }
    OrganizationStatus(stringResource(roleLabel(role)), tone)
}

/** 日期和时间块复用设置行的反馈，文字可在较窄列内换行。 */
@Composable
internal fun OrganizationPickerField(
    label: String,
    value: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val surfaces = rememberDawnSettingsSurfacePalette()
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
        color = surfaces.inset,
        contentColor = surfaces.onSurface,
    ) {
        DawnListRow(label, subtitle = value, showArrow = true, enabled = enabled, onClick = onClick)
    }
}

/** 日期选择器用 UTC 往返民用日历日期，实际班次时区留给 SlotDraft 校验。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OrganizationDateDialog(
    title: String,
    selected: LocalDate,
    onDismiss: () -> Unit,
    onSelected: (LocalDate) -> Unit,
) {
    val state = rememberDatePickerState(
        initialSelectedDateMillis = selected.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        yearRange = minOf(1900, selected.year)..maxOf(2100, selected.year),
    )
    DawnDatePickerDialog(state, onDismiss, title = title, onConfirm = {
        state.selectedDateMillis?.let {
            onSelected(Instant.ofEpochMilli(it).atOffset(ZoneOffset.UTC).toLocalDate())
        }
    })
}

/** 所有日期、时间和计数文本使用等宽数字。 */
@Composable
internal fun OrganizationDetail(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.bodyMedium.tabularNumbers())
}
