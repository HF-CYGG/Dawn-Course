package com.dawncourse.feature.update

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dawncourse.core.ui.components.AnimatedDropdownMenu
import com.dawncourse.core.ui.components.DawnActionDialog
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.DawnStatusPill
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.pressScale
import com.dawncourse.core.ui.theme.rememberDawnSurfacePalette
import com.dawncourse.core.ui.theme.tabularNumbers

private enum class UpdateDialogPhase { Available, Downloading, Details }

/**
 * 显示版本详情、更新入口或下载状态。
 *
 * @param onDismiss 根据当前状态关闭窗口或取消前台下载。
 * @param progressPercent 下载百分比。总长度未知时为 null。
 * @param onBackgroundDownload 可选的后台下载入口。
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun UpdateDialog(
    info: UpdateInfo,
    onUpdate: () -> Unit,
    onDismiss: () -> Unit,
    onIgnore: () -> Unit, // 新增：跳过此版本
    isUpdate: Boolean = true, // 新增：是否为更新弹窗（false 为版本详情）
    isDownloading: Boolean = false,
    progressPercent: Int? = null,
    onBackgroundDownload: (() -> Unit)? = null
) {
    val phase = when {
        !isUpdate -> UpdateDialogPhase.Details
        isDownloading -> UpdateDialogPhase.Downloading
        else -> UpdateDialogPhase.Available
    }
    val canDefer = !info.isForce
    val latestPhase by rememberUpdatedState(phase)
    val latestCanDefer by rememberUpdatedState(canDefer)
    val reducedMotion = LocalReducedMotion.current
    val buttonShape = RoundedCornerShape(DawnDesignTokens.RadiusMedium)
    val buttonPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
    // 更新转入下载时保持弹窗内的操作区过渡，直接进入下载时也保留入场。
    val footerState = remember {
        MutableTransitionState<UpdateDialogPhase?>(phase.takeUnless { it == UpdateDialogPhase.Downloading })
    }.apply { targetState = phase }
    val footerTransition = rememberTransition(footerState, label = "updateActions")

    DawnActionDialog(
        onDismissRequest = {
            if (canDefer) {
                if (isDownloading && onBackgroundDownload != null) onBackgroundDownload() else onDismiss()
            }
        },
        dismissOnBackPress = canDefer,
        dismissOnClickOutside = canDefer,
        footer = { actionsEnabled ->
            footerTransition.AnimatedContent(
                transitionSpec = {
                    val enterDuration = if (reducedMotion) DawnMotionTokens.DURATION_REDUCED_MS else DawnMotionTokens.DURATION_QUICK_MS
                    val exitDuration = if (reducedMotion) DawnMotionTokens.DURATION_REDUCED_MS else 120
                    (fadeIn(tween(enterDuration)) togetherWith fadeOut(tween(exitDuration))).using(null)
                },
                modifier = Modifier.fillMaxWidth(),
            ) { visiblePhase ->
                val enabled = actionsEnabled && visiblePhase == phase
                when (visiblePhase) {
                    UpdateDialogPhase.Available -> UpdateActionPair(
                        secondary = if (canDefer) { modifier ->
                            OutlinedButton(
                                onClick = { if (latestPhase == UpdateDialogPhase.Available && latestCanDefer) onDismiss() },
                                modifier = modifier,
                                enabled = enabled,
                                shape = buttonShape,
                                contentPadding = buttonPadding,
                            ) { Text(stringResource(R.string.update_later)) }
                        } else null,
                        primary = { modifier ->
                            val interaction = remember { MutableInteractionSource() }
                            Button(
                                onClick = { if (latestPhase == UpdateDialogPhase.Available) onUpdate() },
                                modifier = modifier.pressScale(interaction, enabled),
                                enabled = enabled,
                                shape = buttonShape,
                                contentPadding = buttonPadding,
                                interactionSource = interaction,
                            ) { Text(stringResource(R.string.update_download_and_install)) }
                        },
                    )
                    UpdateDialogPhase.Downloading -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        UpdateDownloadProgress(progressPercent)
                        if (canDefer) {
                            val cancelAction: @Composable (Modifier) -> Unit = { modifier ->
                                OutlinedButton(
                                    onClick = { if (latestPhase == UpdateDialogPhase.Downloading && latestCanDefer) onDismiss() },
                                    modifier = modifier,
                                    enabled = enabled,
                                    shape = buttonShape,
                                    contentPadding = buttonPadding,
                                ) { Text(stringResource(R.string.update_cancel_download)) }
                            }
                            if (onBackgroundDownload == null) {
                                UpdateActionPair(secondary = null, primary = cancelAction)
                            } else {
                                UpdateActionPair(secondary = cancelAction) { modifier ->
                                    FilledTonalButton(
                                        onClick = {
                                            if (latestPhase == UpdateDialogPhase.Downloading && latestCanDefer) onBackgroundDownload()
                                        },
                                        modifier = modifier,
                                        enabled = enabled,
                                        shape = buttonShape,
                                        contentPadding = buttonPadding,
                                    ) { Text(stringResource(R.string.update_background_download)) }
                                }
                            }
                        }
                    }
                    UpdateDialogPhase.Details -> Button(
                        onClick = { if (latestPhase == UpdateDialogPhase.Details) onDismiss() },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        enabled = enabled,
                        shape = buttonShape,
                        contentPadding = buttonPadding,
                    ) { Text(stringResource(R.string.update_acknowledge)) }
                    null -> Unit
                }
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            UpdateDialogHeader(
                info = info,
                isUpdate = isUpdate,
                onIgnore = if (phase == UpdateDialogPhase.Available && canDefer) {
                    { if (latestPhase == UpdateDialogPhase.Available && latestCanDefer) onIgnore() }
                } else null,
            )
            Text(
                text = stringResource(R.string.update_release_notes),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = info.content ?: stringResource(R.string.update_no_release_notes),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 小窗口和较大的系统字号下纵向排列，按钮保持足够触达面积。 */
@Composable
internal fun UpdateActionPair(
    secondary: (@Composable (Modifier) -> Unit)?,
    primary: @Composable (Modifier) -> Unit,
) {
    val minimumHeight = Modifier.heightIn(min = 48.dp)
    if (secondary == null) {
        primary(minimumHeight.fillMaxWidth())
    } else {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val fontScale = LocalDensity.current.fontScale
            val buttonGap = 8.dp
            // 360dp 窗口扣除弹窗和正文边距后只剩 288dp，两个按钮需要为间距另留空间。
            val horizontalWidth = 280.dp * fontScale.coerceAtLeast(1f) + buttonGap
            if (maxWidth <= horizontalWidth || fontScale >= 1.4f) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    secondary(minimumHeight.fillMaxWidth())
                    primary(minimumHeight.fillMaxWidth())
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(buttonGap),
                ) {
                    secondary(minimumHeight.weight(1f).fillMaxHeight())
                    primary(minimumHeight.weight(1f).fillMaxHeight())
                }
            }
        }
    }
}

/** 下载进度优先显示在操作区上方。减弱动效时直接更新进度，未知长度显示静态轨道。 */
@Composable
private fun UpdateDownloadProgress(progressPercent: Int?) {
    val percent = progressPercent?.coerceIn(0, 100)
    val reducedMotion = LocalReducedMotion.current
    val surfaces = rememberDawnSurfacePalette()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = if (percent == null) stringResource(R.string.update_downloading)
                else stringResource(R.string.update_downloading_percent, percent),
            style = MaterialTheme.typography.labelLarge.tabularNumbers(),
        )
        if (percent != null) {
            val progress by animateFloatAsState(
                targetValue = percent / 100f,
                animationSpec = if (reducedMotion) snap() else tween(180, easing = DawnMotionTokens.EaseOutStrong),
                label = "updateDownloadProgress",
            )
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        } else if (reducedMotion) {
            Box(
                Modifier.fillMaxWidth().height(4.dp)
                    .background(surfaces.trackBackground, RoundedCornerShape(4.dp))
                    .progressSemantics(),
            )
        } else {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
    }
}

/** 版本、更新类型和安装包元信息使用当前语言及主题。 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun UpdateDialogHeader(info: UpdateInfo, isUpdate: Boolean, onIgnore: (() -> Unit)?) {
    val scheme = MaterialTheme.colorScheme
    val version = if (info.versionName.startsWith("v", ignoreCase = true)) info.versionName else "v${info.versionName}"
    val type = stringResource(
        when (info.type) {
            UpdateType.STANDARD -> R.string.update_type_standard
            UpdateType.BUG_FIX -> R.string.update_type_bugfix
            UpdateType.SECURITY -> R.string.update_type_security
            UpdateType.FEATURE -> R.string.update_type_feature
            UpdateType.MAJOR -> R.string.update_type_major
        },
    )
    val shape = RoundedCornerShape(DawnDesignTokens.RadiusCard)
    Column(
        modifier = Modifier.fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    listOf(
                        scheme.primaryContainer.copy(alpha = 0.42f),
                        scheme.surfaceContainerHigh,
                        scheme.surfaceContainerHigh,
                    ),
                ),
                shape,
            )
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.SystemUpdate, null, modifier = Modifier.size(24.dp), tint = scheme.primary)
            Text(
                text = info.title.orEmpty().ifBlank {
                    stringResource(if (isUpdate) R.string.update_available_title else R.string.update_version_details)
                },
                modifier = Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
            )
            if (onIgnore != null) UpdateIgnoreMenu(onIgnore)
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            DawnStatusPill(stringResource(R.string.update_version_type, type, version), scheme.primaryContainer, scheme.onPrimaryContainer)
            if (isUpdate && info.isForce) {
                DawnStatusPill(stringResource(R.string.update_required), scheme.tertiaryContainer, scheme.onTertiaryContainer)
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val releaseDate = info.releaseDate?.takeUnless { it.isBlank() }
                ?: stringResource(R.string.update_unknown_date)
            Text(
                text = stringResource(R.string.update_released_on, releaseDate),
                style = MaterialTheme.typography.labelMedium.tabularNumbers(),
                color = scheme.onSurfaceVariant,
            )
            if (info.fileSize > 0L) {
                Text(
                    text = stringResource(R.string.update_package_size_mb, info.fileSize / (1024.0 * 1024.0)),
                    style = MaterialTheme.typography.labelMedium.tabularNumbers(),
                    color = scheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** 忽略版本与稍后操作分离，菜单随可用状态移除。 */
@Composable
private fun UpdateIgnoreMenu(onIgnore: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(Icons.Rounded.MoreVert, stringResource(R.string.update_more_options))
        }
        AnimatedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            transformOrigin = TransformOrigin(0.92f, 0f),
        ) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.update_ignore_version)) },
                enabled = expanded,
                onClick = {
                    if (expanded) {
                        expanded = false
                        onIgnore()
                    }
                },
            )
        }
    }
}
