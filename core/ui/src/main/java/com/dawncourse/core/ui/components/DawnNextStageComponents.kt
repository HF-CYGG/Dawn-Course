package com.dawncourse.core.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dawncourse.core.ui.R
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.DawnStatusPill
import com.dawncourse.core.ui.theme.rememberDawnSettingsSurfacePalette
import com.dawncourse.core.ui.theme.rememberListInsets
import com.dawncourse.core.ui.theme.tabularNumbers

/** 共享工具页沿用设置页面表面，在宽窗口居中，内容自行决定列表或自适应分栏。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DawnTopBarScaffold(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    maxContentWidth: Dp = 632.dp,
    applyHorizontalPadding: Boolean = true,
    actions: @Composable RowScope.() -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    val surfaces = rememberDawnSettingsSurfacePalette()
    val inset = if (applyHorizontalPadding) rememberListInsets() else 0.dp
    val scheme = MaterialTheme.colorScheme
    Scaffold(
        modifier = modifier.semantics { paneTitle = title },
        containerColor = surfaces.page,
        contentColor = surfaces.onSurface,
        bottomBar = bottomBar,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            title, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        if (subtitle != null) {
                            Text(
                                subtitle, style = MaterialTheme.typography.labelMedium.tabularNumbers(),
                                color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.dawn_tool_back))
                    }
                },
                actions = actions,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = surfaces.page,
                    scrolledContainerColor = surfaces.page,
                    titleContentColor = surfaces.onSurface,
                    navigationIconContentColor = surfaces.onSurface,
                    actionIconContentColor = scheme.primary,
                ),
            )
        },
    ) { padding ->
        Box(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding),
            contentAlignment = Alignment.TopCenter,
        ) {
            Box(Modifier.widthIn(max = maxContentWidth).fillMaxWidth().padding(horizontal = inset)) {
                content()
            }
            // 渐变层只绘制，不接管滚动或点击。
            Box(
                Modifier.fillMaxWidth().height(16.dp)
                    .background(Brush.verticalGradient(listOf(surfaces.page, surfaces.page.copy(alpha = 0f)))),
            )
        }
    }
}

/** 显示当前步骤及总步数，窄屏让步骤自然换行。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DawnStepperBar(
    steps: List<String>,
    activeIndex: Int,
    modifier: Modifier = Modifier,
) {
    if (activeIndex !in steps.indices) return
    val surfaces = rememberDawnSettingsSurfacePalette()
    val progress = stringResource(R.string.dawn_step_progress, activeIndex + 1, steps.size)
    val labelStyle = MaterialTheme.typography.labelMedium.tabularNumbers()
    Surface(
        modifier = modifier.fillMaxWidth().semantics { stateDescription = progress },
        shape = RoundedCornerShape(DawnDesignTokens.RadiusMedium),
        color = surfaces.card,
        contentColor = surfaces.onSurface,
    ) {
        FlowRow(
            modifier = Modifier.padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            steps.forEachIndexed { index, step ->
                val complete = index < activeIndex
                val colors = when {
                    complete -> dawnGlyphColors(DawnGlyphTone.Teal)
                    index == activeIndex -> dawnGlyphColors(DawnGlyphTone.Primary)
                    else -> dawnGlyphColors(DawnGlyphTone.Neutral)
                }
                Surface(
                    shape = RoundedCornerShape(DawnDesignTokens.RadiusSmall),
                    color = colors.containerColor,
                    contentColor = colors.contentColor,
                ) {
                    Row(
                        Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = colors.contentColor.copy(alpha = 0.12f),
                            contentColor = colors.contentColor,
                        ) {
                            Box(Modifier.padding(3.dp), contentAlignment = Alignment.Center) {
                                if (complete) {
                                    Icon(
                                        Icons.Rounded.Check, stringResource(R.string.dawn_step_complete),
                                        modifier = Modifier.size(14.dp),
                                    )
                                } else {
                                    Text(stringResource(R.string.dawn_step_number, index + 1), style = labelStyle)
                                }
                            }
                        }
                        Text(step, style = labelStyle, overflow = TextOverflow.Ellipsis, maxLines = 2)
                    }
                }
            }
        }
    }
}

/** 原值和新值都带可读标签，颜色仅补充区分信息。 */
@Composable
fun DawnDiffValueRow(
    label: String,
    before: String,
    after: String,
    modifier: Modifier = Modifier,
) {
    val surfaces = rememberDawnSettingsSurfacePalette()
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DiffCell(stringResource(R.string.dawn_diff_before), before, surfaces.block, surfaces.onSurface, Modifier.weight(1f))
            DiffCell(
                stringResource(R.string.dawn_diff_after), after,
                MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer,
                Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun DiffCell(
    caption: String,
    value: String,
    color: Color,
    contentColor: Color,
    modifier: Modifier,
) {
    Surface(modifier, shape = RoundedCornerShape(DawnDesignTokens.RadiusSmall), color = color, contentColor = contentColor) {
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(caption, style = MaterialTheme.typography.labelSmall)
            Text(value, style = MaterialTheme.typography.bodyMedium.tabularNumbers())
        }
    }
}

enum class DawnHealthTone { READY, ATTENTION, BLOCKED }

/** 状态图标与状态文本配合，避免只用颜色传达结果。 */
internal val DawnHealthTone.icon
    get() = when (this) {
        DawnHealthTone.READY -> Icons.Rounded.CheckCircle
        DawnHealthTone.ATTENTION -> Icons.Rounded.WarningAmber
        DawnHealthTone.BLOCKED -> Icons.Rounded.ErrorOutline
    }

/** 保留独立检查卡片的原签名，包括作为尾随 lambda 传入的操作。 */
@Composable
fun DawnHealthCheckRow(
    title: String,
    status: String,
    tone: DawnHealthTone,
    modifier: Modifier = Modifier,
    detail: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    DawnHealthCheckRow(title, status, tone, modifier, detail, actionLabel, onAction, grouped = false)
}

/** 权限和设备检查统一使用文本状态；工具页可选择并入外层分组卡片。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DawnHealthCheckRow(
    title: String,
    status: String,
    tone: DawnHealthTone,
    modifier: Modifier = Modifier,
    detail: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    grouped: Boolean = false,
    showDivider: Boolean = false,
) {
    val palette = rememberDawnSettingsSurfacePalette()
    val colors = dawnHealthColors(tone)
    if (grouped && LocalDawnToolsAppearance.current) {
        val ready = tone == DawnHealthTone.READY
        val canAct = !ready && actionLabel != null && onAction != null
        val source = rememberDawnGroupPressSource(canAct)
        DawnRowLayout(
            title = title,
            subtitle = if (canAct) status else null,
            icon = tone.icon,
            iconTone = tone.glyphTone,
            showDivider = showDivider,
            destructive = false,
            enabled = true,
            modifier = modifier,
            interaction = Modifier,
            pressSource = source,
            titleWeight = FontWeight.Medium,
            supportingContent = {
                if (detail != null) {
                    DawnUnfold(expanded = !ready) {
                        Text(
                            detail, style = MaterialTheme.typography.bodySmall.tabularNumbers(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
        ) {
            if (!ready && actionLabel != null && onAction != null) {
                val feedback = LocalHapticFeedback.current
                Box(
                    Modifier.padding(start = 8.dp)
                        .minimumInteractiveComponentSize().heightIn(min = 48.dp).clip(CircleShape)
                        .clickable(
                            interactionSource = source,
                            indication = rememberDawnTintPressIndication(),
                            role = Role.Button,
                        ) {
                            feedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onAction()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        modifier = Modifier.heightIn(min = 34.dp),
                        shape = CircleShape,
                        color = colors.containerColor,
                        contentColor = colors.contentColor,
                    ) {
                        Box(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
                            Text(actionLabel, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            } else {
                DawnStatusPill(status, colors.containerColor, colors.contentColor, Modifier.padding(start = 8.dp))
            }
        }
        return
    }
    Surface(
        modifier.fillMaxWidth(), shape = RoundedCornerShape(DawnDesignTokens.RadiusSmall),
        color = palette.block, contentColor = palette.onSurface,
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(tone.icon, contentDescription = null, modifier = Modifier.size(18.dp), tint = colors.contentColor)
                FlowRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(title, style = MaterialTheme.typography.bodyMedium)
                    DawnStatusPill(status, colors.containerColor, colors.contentColor)
                }
            }
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall.tabularNumbers())
            if (actionLabel != null && onAction != null) {
                DawnCompactTonalAction(actionLabel, onAction, Modifier.align(Alignment.End))
            }
        }
    }
}

/** 紧凑操作按钮保留 Material 触控留白和可换行文字。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DawnCompactTonalAction(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val source = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(DawnDesignTokens.RadiusSmall)
    CompositionLocalProvider(LocalRippleConfiguration provides null) {
        FilledTonalButton(
            onClick = onClick,
            modifier = modifier.minimumInteractiveComponentSize().clip(shape)
                .indication(source, rememberDawnTintPressIndication()),
            interactionSource = source,
            shape = shape,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        ) { Text(label, style = MaterialTheme.typography.labelMedium) }
    }
}
