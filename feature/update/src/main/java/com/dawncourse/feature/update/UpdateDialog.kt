package com.dawncourse.feature.update

import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dawncourse.core.ui.components.DawnUpdateBrandLogo
import com.dawncourse.core.ui.components.rememberDawnTintPressIndication
import com.dawncourse.core.ui.feedback.DawnUpdateSheet
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.DawnUpdatePalette
import com.dawncourse.core.ui.theme.DawnUpdateTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.dawnElasticPressScale
import com.dawncourse.core.ui.theme.dawnUpdateSpin
import com.dawncourse.core.ui.theme.rememberDawnUpdatePalette

private enum class UpdateDialogPhase {
    /** 当前版本说明。 */
    DETAILS,
    /** 新版本可下载。 */
    AVAILABLE,
    /** 正在接收安装包。 */
    DOWNLOADING,
    /** 已下载，正在校验安装包。 */
    VERIFYING,
    /** 已校验，等待用户安装。 */
    READY,
}

/**
 * 在同一个窗口中展示发布画报、下载进度和安装入口。
 * [onClosingChanged] 在接受关闭请求时同步通知底页。强制更新阻止返回、取消和推迟。
 * [onCloseAction] 应捕获当次发布对象，消费并移除窗口时返回 true；拒绝旧动作时返回 false。
 * [returnFocusRequester] 指向本次打开窗口的触发控件。
 * [progressPercent] 和 [downloadBytesPerSecond] 缺省时分别表示总长度和速率未知。
 */
@Composable
fun UpdateDialog(
    info: UpdateInfo,
    onUpdate: () -> Unit,
    onDismiss: () -> Unit,
    onIgnore: () -> Unit,
    isUpdate: Boolean = true,
    isDownloading: Boolean = false,
    progressPercent: Int? = null,
    onBackgroundDownload: (() -> Unit)? = null,
    isVerifying: Boolean = false,
    isReadyToInstall: Boolean = false,
    downloadBytesPerSecond: Long? = null,
    onInstallNow: (() -> Unit)? = null,
    onCancelDownload: (() -> Unit)? = null,
    onClosingChanged: ((Boolean) -> Unit)? = null,
    onCloseAction: ((UpdateSheetCloseAction) -> Boolean)? = null,
    returnFocusRequester: FocusRequester? = null,
) {
    val palette = rememberDawnUpdatePalette()
    val phase = when {
        !isUpdate -> UpdateDialogPhase.DETAILS
        isReadyToInstall -> UpdateDialogPhase.READY
        isVerifying -> UpdateDialogPhase.VERIFYING
        isDownloading -> UpdateDialogPhase.DOWNLOADING
        else -> UpdateDialogPhase.AVAILABLE
    }
    val canDefer = !isUpdate || !info.isForce
    val dismiss = when (phase) {
        UpdateDialogPhase.DOWNLOADING, UpdateDialogPhase.VERIFYING -> onBackgroundDownload ?: onDismiss
        else -> onDismiss
    }
    val closeDismiss = updateSheetCloseCallback(UpdateSheetCloseAction.Dismiss, onCloseAction, dismiss)
    val closeSkip = updateSheetCloseCallback(UpdateSheetCloseAction.Skip, onCloseAction, onIgnore)
    val version = remember(info.versionName) { formatUpdateShortVersion(info.versionName) }
    val packageBytes = remember(info) { info.updateDisplayPackageSize(Build.SUPPORTED_ABIS.orEmpty().toList()) }
    val packageSize = packageBytes?.let {
        stringResource(R.string.update_sheet_package_size, it / (1024.0 * 1024.0))
    }
    val notes = remember(info.content) { parseUpdateNotes(info.content) }
    val title = stringResource(if (isUpdate) R.string.update_available_title else R.string.update_version_details)
    DawnUpdateSheet(
        title = title,
        ambient = if (phase == UpdateDialogPhase.READY) palette.okSoft else palette.accentGlow,
        canDismiss = canDefer,
        onDismiss = closeDismiss,
        onClosingChanged = onClosingChanged,
        returnFocusRequester = returnFocusRequester,
        body = { enabled, wholeSheetScrolls, close, titleFocus ->
            Column {
                UpdateSheetTop(palette, enabled, if (canDefer) ({ close(closeDismiss) }) else null) {
                    UpdateReleaseHeader(info, version, packageSize, isUpdate, palette, titleFocus)
                }
                UpdateSheetDivider(palette)
                UpdateReleaseNotes(notes, palette, wholeSheetScrolls, enabled)
            }
        },
        footer = { enabled, close ->
            val primary = when (phase) {
                UpdateDialogPhase.DETAILS -> ({ close(closeDismiss) })
                UpdateDialogPhase.AVAILABLE -> onUpdate
                UpdateDialogPhase.READY -> onInstallNow
                else -> null
            }
            Spacer(Modifier.height(20.dp))
            UpdateReleaseCta(phase, palette, enabled, primary, version, packageSize, progressPercent, downloadBytesPerSecond)
            if (canDefer && isUpdate) {
                val first = when (phase) {
                    UpdateDialogPhase.AVAILABLE -> UpdateTextAction(stringResource(R.string.update_sheet_later)) { close(closeDismiss) }
                    UpdateDialogPhase.DOWNLOADING, UpdateDialogPhase.VERIFYING -> onBackgroundDownload?.let { background ->
                        val label = if (phase == UpdateDialogPhase.VERIFYING) R.string.update_sheet_verify_background
                        else R.string.update_sheet_download_background
                        UpdateTextAction(stringResource(label)) {
                            close(updateSheetCloseCallback(UpdateSheetCloseAction.Background, onCloseAction, background))
                        }
                    }
                    UpdateDialogPhase.READY -> UpdateTextAction(stringResource(R.string.update_sheet_install_later)) { close(closeDismiss) }
                    UpdateDialogPhase.DETAILS -> null
                }
                val second = when (phase) {
                    UpdateDialogPhase.AVAILABLE -> UpdateTextAction(stringResource(R.string.update_sheet_skip)) { close(closeSkip) }
                    UpdateDialogPhase.DOWNLOADING -> UpdateTextAction(stringResource(R.string.update_cancel_download)) {
                        // 取消由下载状态机抢占传输阶段，等待退场会错过进入校验前的取消窗口。
                        if (onCancelDownload != null) onCancelDownload()
                        else close(updateSheetCloseCallback(UpdateSheetCloseAction.Dismiss, onCloseAction, onDismiss))
                    }
                    else -> null
                }
                UpdateSheetLinks(palette, enabled, first, second, reserveSpace = true)
            }
        },
    )
}

/** 品牌画报的数字与真实安装包元数据允许在窄屏换行。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UpdateReleaseHeader(
    info: UpdateInfo,
    version: String,
    packageSize: String?,
    isUpdate: Boolean,
    palette: DawnUpdatePalette,
    titleFocus: Modifier,
) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(bottom = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val shape = RoundedCornerShape(DawnUpdateTokens.ReleaseLogo)
        Box(Modifier.size(56.dp)) {
            DawnUpdateBrandLogo(
                Modifier.size(56.dp).shadow(8.dp, shape).clip(shape)
                    .border(1.dp, Color.White.copy(alpha = 0.14f), shape),
            )
            if (isUpdate) {
                Box(
                    Modifier.align(Alignment.BottomEnd).offset(4.dp, 4.dp).size(22.dp)
                        .shadow(3.dp, CircleShape)
                        .background(palette.accent, CircleShape)
                        .border(2.5.dp, palette.surfaceL1, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.ArrowUpward, null, Modifier.size(12.dp), tint = palette.accentOn)
                }
            }
        }
        Text(
            version,
            modifier = Modifier.padding(top = 14.dp).then(titleFocus).semantics { heading() },
            style = TextStyle(
                color = palette.textPrimary,
                fontSize = 24.sp,
                lineHeight = 29.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.72).sp,
                fontFeatureSettings = "tnum",
                textAlign = TextAlign.Center,
            ),
        )
        val rawVersion = info.versionName.trim().let { if (it.startsWith("v", true)) it else "v$it" }
        val date = info.releaseDate?.trim()?.takeIf(String::isNotEmpty)
        val meta = listOfNotNull(rawVersion, packageSize, date)
        FlowRow(
            modifier = Modifier.padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            meta.forEachIndexed { index, value ->
                // 分隔点和后面的值一同换行，避免分隔点单独留在上一行。
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (index > 0) Spacer(Modifier.size(2.5.dp).background(palette.textMuted, CircleShape))
                    Text(
                        value,
                        color = if (index == 0) palette.textPrimary.copy(alpha = 0.78f) else palette.textSecondary,
                        fontSize = if (index == 0) 11.5.sp else 12.sp,
                        fontFamily = if (index == 0) FontFamily.Monospace else null,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                    )
                }
            }
        }
        if (isUpdate && info.isForce) {
            Text(stringResource(R.string.update_required), Modifier.padding(top = 6.dp), color = palette.textSecondary, fontSize = 12.sp)
        }
    }
}

private val noteEmphasis = Regex("""\*\*(.+?)\*\*""")

/** 日志自己控制常规高度，短窗口中的滚动全部交给窗口壳。 */
@Composable
private fun UpdateReleaseNotes(
    notes: List<UpdateNote>,
    palette: DawnUpdatePalette,
    wholeSheetScrolls: Boolean,
    enabled: Boolean,
) {
    val notesScroll = if (wholeSheetScrolls) Modifier else
        Modifier.heightIn(max = 196.dp).verticalScroll(rememberScrollState(), enabled)
    Column(Modifier.fillMaxWidth().then(notesScroll), verticalArrangement = Arrangement.spacedBy(11.dp)) {
        if (notes.isEmpty()) Text(stringResource(R.string.update_no_release_notes), color = palette.textSecondary, fontSize = 13.sp)
        notes.forEach { note ->
            val (label, ink, fill) = when (note.kind) {
                UpdateNoteKind.FEATURE -> Triple(R.string.update_note_feature, palette.accent, palette.accentSoft)
                UpdateNoteKind.IMPROVEMENT -> Triple(R.string.update_note_improvement, palette.ok, palette.okSoft)
                UpdateNoteKind.FIX -> Triple(R.string.update_note_fix, palette.warn, palette.warnSoft)
                UpdateNoteKind.UPDATE -> Triple(R.string.update_note_general, palette.textSecondary, palette.surfaceL2)
            }
            val body = remember(note.text, palette) {
                buildAnnotatedString {
                    var start = 0
                    noteEmphasis.findAll(note.text).forEach { match ->
                        append(note.text.substring(start, match.range.first))
                        withStyle(SpanStyle(color = palette.textPrimary, fontWeight = FontWeight.SemiBold)) {
                            append(match.groupValues[1])
                        }
                        start = match.range.last + 1
                    }
                    append(note.text.substring(start))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
                Box(
                    Modifier.padding(top = 1.dp).widthIn(min = 38.dp).heightIn(min = 20.dp)
                        .background(fill, RoundedCornerShape(DawnUpdateTokens.ChangelogTag))
                        .padding(horizontal = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(stringResource(label), color = ink, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold)
                }
                Text(body, Modifier.weight(1f), color = palette.textSecondary, fontSize = 13.sp, lineHeight = 19.5.sp)
            }
        }
    }
}

/** 主操作的外框从发现更新到安装始终保留，仅重绘填充并原位替换内容。 */
@Composable
private fun UpdateReleaseCta(
    phase: UpdateDialogPhase,
    palette: DawnUpdatePalette,
    enabled: Boolean,
    onClick: (() -> Unit)?,
    version: String,
    packageSize: String?,
    progressPercent: Int?,
    bytesPerSecond: Long?,
) {
    val reducedMotion = LocalReducedMotion.current
    val percent = progressPercent?.coerceIn(0, 100)
    val tracking = phase == UpdateDialogPhase.DOWNLOADING || phase == UpdateDialogPhase.VERIFYING
    val targetProgress = when (phase) {
        UpdateDialogPhase.VERIFYING -> 1f
        UpdateDialogPhase.DOWNLOADING -> (percent ?: 0) / 100f
        else -> 0f
    }
    val visualProgress by animateFloatAsState(
        targetValue = targetProgress,
        animationSpec = if (reducedMotion) snap() else
            tween(DawnMotionTokens.DURATION_MENU_MS, easing = DawnMotionTokens.EaseOutStrong),
        label = "updateFill",
    )
    val background by animateColorAsState(
        targetValue = when {
            tracking -> palette.surfaceL2
            phase == UpdateDialogPhase.READY -> palette.ok
            else -> palette.accent
        },
        animationSpec = if (reducedMotion) snap() else tween(DawnMotionTokens.DURATION_UPDATE_CTA_COLOR_MS),
        label = "updateButtonColor",
    )
    val pressScaleModifier: Modifier
    val input = when {
        onClick != null -> {
            val interaction = remember { MutableInteractionSource() }
            val indication = if (reducedMotion) {
                rememberDawnTintPressIndication(inScrollableContainer = false)
            } else {
                null
            }
            pressScaleModifier = Modifier.dawnElasticPressScale(interaction, enabled = enabled)
            Modifier.clickable(
                interactionSource = interaction,
                indication = indication,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
        }
        phase == UpdateDialogPhase.DOWNLOADING && percent != null -> {
            pressScaleModifier = Modifier
            Modifier.progressSemantics(percent / 100f)
        }
        tracking -> {
            pressScaleModifier = Modifier
            Modifier.progressSemantics()
        }
        else -> {
            pressScaleModifier = Modifier
            Modifier
        }
    }
    val shape = RoundedCornerShape(DawnUpdateTokens.PrimaryCta)
    val dark = palette.surfaceL1.luminance() < 0.5f
    val tint = Brush.horizontalGradient(
        listOf(
            palette.accent.copy(alpha = if (dark) 0.28f else 0.16f),
            palette.accent.copy(alpha = if (dark) 0.42f else 0.28f),
        ),
    )
    Box(
        pressScaleModifier
            .fillMaxWidth()
            .heightIn(min = with(LocalDensity.current) { maxOf(48.dp, 34.sp.toDp()) })
            .clip(shape).then(input)
            .drawBehind {
                drawRect(background)
                if (tracking) {
                    val width = size.width * visualProgress.coerceIn(0f, 1f)
                    if (width > 0f) {
                        val edge = minOf(2.dp.toPx(), width)
                        val left = if (layoutDirection == LayoutDirection.Ltr) 0f else size.width - width
                        val tip = if (layoutDirection == LayoutDirection.Ltr) left + width - edge else left
                        drawRect(tint, topLeft = Offset(left, 0f), size = Size(width, size.height))
                        drawRect(palette.accent, topLeft = Offset(tip, 0f), size = Size(edge, size.height), alpha = 0.85f)
                    }
                }
            }
            .then(if (tracking) Modifier.border(1.dp, palette.hairlineStrong, shape) else Modifier)
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (reducedMotion) {
            UpdateReleaseCtaLabel(phase, palette, version, packageSize, percent, bytesPerSecond)
        } else {
            AnimatedContent(
                targetState = phase,
                transitionSpec = {
                    fadeIn(tween(DawnMotionTokens.DURATION_QUICK_MS))
                        .togetherWith(fadeOut(tween(DawnMotionTokens.DURATION_QUICK_MS)))
                        .using(null)
                },
                contentAlignment = Alignment.Center,
                label = "updateActionLabel",
            ) { visiblePhase ->
                UpdateReleaseCtaLabel(visiblePhase, palette, version, packageSize, percent, bytesPerSecond)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UpdateReleaseCtaLabel(
    phase: UpdateDialogPhase,
    palette: DawnUpdatePalette,
    version: String,
    packageSize: String?,
    percent: Int?,
    bytesPerSecond: Long?,
) {
    if (phase == UpdateDialogPhase.DOWNLOADING) {
        val speed = bytesPerSecond?.takeIf { it > 0L }?.let {
            if (it >= 1024L * 1024) stringResource(R.string.update_speed_mb, it / (1024.0 * 1024.0))
            else stringResource(R.string.update_speed_kb, it / 1024.0)
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FlowRow(
                Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.update_sheet_downloading), color = palette.textPrimary, fontSize = 13.sp, lineHeight = 15.sp)
                if (speed != null) Text(
                    speed,
                    color = palette.textPrimary,
                    fontSize = 11.5.sp,
                    lineHeight = 13.sp,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                )
            }
            if (percent != null) {
                Text(
                    stringResource(R.string.update_sheet_percent, percent),
                    color = palette.textPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        return
    }
    val label = when (phase) {
        UpdateDialogPhase.DETAILS -> stringResource(R.string.update_acknowledge)
        UpdateDialogPhase.AVAILABLE -> if (packageSize == null) stringResource(R.string.update_sheet_now)
            else stringResource(R.string.update_sheet_now_size, packageSize)
        UpdateDialogPhase.VERIFYING -> stringResource(R.string.update_sheet_verifying)
        UpdateDialogPhase.READY -> stringResource(R.string.update_sheet_install, version)
        UpdateDialogPhase.DOWNLOADING -> error("下载态使用带速度和百分比的排版")
    }
    val color = when (phase) {
        UpdateDialogPhase.READY -> Color(0xFF052013)
        UpdateDialogPhase.VERIFYING -> palette.textPrimary
        else -> palette.accentOn
    }
    Row(
        Modifier.padding(horizontal = 14.dp).semantics {
            if (phase == UpdateDialogPhase.VERIFYING) liveRegion = LiveRegionMode.Polite
        },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (phase == UpdateDialogPhase.READY) {
            Icon(Icons.Rounded.Check, null, Modifier.size(16.dp), tint = color)
        }
        if (phase == UpdateDialogPhase.VERIFYING) {
            Canvas(Modifier.size(15.dp).dawnUpdateSpin()) {
                val stroke = 1.4.dp.toPx()
                drawArc(
                    color = color,
                    startAngle = -42f,
                    sweepAngle = 292f,
                    useCenter = false,
                    topLeft = Offset(stroke / 2f, stroke / 2f),
                    size = Size(size.width - stroke, size.height - stroke),
                    style = Stroke(stroke, cap = StrokeCap.Round),
                )
            }
        }
        Text(
            label,
            color = color,
            fontSize = 14.5.sp,
            lineHeight = 17.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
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
