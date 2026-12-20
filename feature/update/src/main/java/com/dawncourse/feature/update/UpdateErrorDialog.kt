package com.dawncourse.feature.update

import android.content.ClipData
import android.content.ClipDescription
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Text
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dawncourse.core.ui.components.DawnUnfold
import com.dawncourse.core.ui.components.rememberDawnTintPressIndication
import com.dawncourse.core.ui.feedback.DawnUpdateSheet
import com.dawncourse.core.ui.feedback.FeedbackKind
import com.dawncourse.core.ui.feedback.LocalDawnFeedback
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.DawnUpdatePalette
import com.dawncourse.core.ui.theme.DawnUpdateTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.rememberDawnUpdatePalette
import kotlinx.coroutines.launch

/**
 * 展示更新错误与可用恢复操作。
 * [message] 由调用方提供安全摘要，[diagnosticLog] 仅接受已脱敏日志，可显示并复制至系统剪贴板。
 * [onCloseAction] 应捕获当次错误，仅在消费了错误并将离开窗口时返回 true。
 */
@Composable
fun UpdateErrorDialog(
    message: String,
    onDismiss: () -> Unit,
    fallbackDownloadPageUrl: String? = null,
    onRetry: (() -> Unit)? = null,
    diagnosticLog: String? = null,
    isDownloadError: Boolean = false,
    onClosingChanged: ((Boolean) -> Unit)? = null,
    onCloseAction: ((UpdateSheetCloseAction) -> Boolean)? = null,
    returnFocusRequester: FocusRequester? = null,
    qqGroup: String? = null,
) {
    val palette = rememberDawnUpdatePalette()
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val feedback = LocalDawnFeedback.current
    val scope = rememberCoroutineScope()
    val safeDownloadUrl = fallbackDownloadPageUrl?.trim()?.takeIf(::isValidUpdateDownloadUrl)
    val log = diagnosticLog?.takeIf(String::isNotBlank)
    val title = stringResource(if (isDownloadError) R.string.update_sheet_download_error else R.string.update_sheet_check_error)
    val summary = message.ifBlank {
        stringResource(if (safeDownloadUrl == null) R.string.update_error_help else R.string.update_error_help_with_download)
    }
    val copiedMessage = stringResource(R.string.update_error_copied)
    val copyError = stringResource(R.string.update_sheet_copy_failed)
    val browserError = stringResource(R.string.update_error_browser_unavailable)
    val retryLabel = stringResource(if (isDownloadError) R.string.update_sheet_retry_download else R.string.update_sheet_retry_check)
    val later = stringResource(R.string.update_sheet_try_later)
    val closeDismiss = updateSheetCloseCallback(UpdateSheetCloseAction.Dismiss, onCloseAction, onDismiss)
    val closeRetry = onRetry?.let { updateSheetCloseCallback(UpdateSheetCloseAction.Retry, onCloseAction, it) }
    DawnUpdateSheet(
        title = title,
        ambient = palette.dangerSoft,
        canDismiss = true,
        onDismiss = closeDismiss,
        onClosingChanged = onClosingChanged,
        returnFocusRequester = returnFocusRequester,
        body = { enabled, _, close, titleFocus ->
            Column {
                UpdateSheetTop(palette, enabled, { close(closeDismiss) }) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(bottom = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            Modifier.size(52.dp).background(palette.dangerSoft, RoundedCornerShape(DawnUpdateTokens.ReleaseLogo)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Outlined.WarningAmber, null, Modifier.size(24.dp), tint = palette.danger)
                        }
                        Text(
                            title,
                            Modifier.padding(top = 14.dp).then(titleFocus).semantics { heading() },
                            color = palette.textPrimary,
                            fontSize = 20.sp,
                            lineHeight = 24.sp,
                            letterSpacing = (-0.6).sp,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            summary,
                            Modifier.padding(top = 6.dp),
                            color = palette.textSecondary,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                Text(
                    if (qqGroup == null) stringResource(R.string.update_qq_unconfigured)
                    else stringResource(R.string.update_qq_group, qqGroup),
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    color = palette.textSecondary,
                    textAlign = TextAlign.Center,
                )
                if (log != null) {
                    UpdateSheetDivider(palette)
                    UpdateDiagnosticDetails(log, palette, enabled) {
                        val clip = ClipData.newPlainText(title, log)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            // 系统剪贴板保留复制反馈并抑制诊断正文预览。
                            clip.description.extras = PersistableBundle().apply {
                                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                            }
                        }
                        scope.launch {
                            try {
                                clipboard.setClipEntry(ClipEntry(clip))
                                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                                    feedback?.showToast(copiedMessage, FeedbackKind.SUCCESS)
                                }
                            } catch (_: SecurityException) {
                                feedback?.showToast(copyError, FeedbackKind.ERROR)
                            }
                        }
                    }
                }
            }
        },
        footer = { enabled, close ->
            val primaryLabel = when {
                safeDownloadUrl != null -> stringResource(R.string.update_sheet_browser_download)
                closeRetry != null -> retryLabel
                else -> stringResource(R.string.update_error_close)
            }
            Spacer(Modifier.height(20.dp))
            UpdateErrorPrimary(primaryLabel, palette, enabled) {
                if (safeDownloadUrl != null) {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(safeDownloadUrl)))
                    }.onSuccess {
                        close(closeDismiss)
                    }.onFailure {
                        feedback?.showToast(browserError, FeedbackKind.ERROR)
                    }
                } else {
                    close(closeRetry ?: closeDismiss)
                }
            }
            if (safeDownloadUrl != null || closeRetry != null) {
                UpdateSheetLinks(
                    palette, enabled,
                    if (safeDownloadUrl != null && closeRetry != null) UpdateTextAction(retryLabel) { close(closeRetry) } else null,
                    UpdateTextAction(later) { close(closeDismiss) },
                )
            }
        },
    )
}

/** 展开区允许长日志独立滚动，复制内容使用同一份已脱敏文本。 */
@Composable
private fun UpdateDiagnosticDetails(log: String, palette: DawnUpdatePalette, enabled: Boolean, onCopy: () -> Unit) {
    var expanded by remember(log) { mutableStateOf(false) }
    val reducedMotion = LocalReducedMotion.current
    val scroll = rememberScrollState()
    val arrowAngle by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = if (reducedMotion) snap() else
            tween(DawnMotionTokens.DURATION_MENU_MS, easing = DawnMotionTokens.EaseOutStrong),
        label = "updateDiagnosticArrow",
    )
    val shape = RoundedCornerShape(12.dp)
    val status = stringResource(if (expanded) R.string.update_sheet_diag_expanded else R.string.update_sheet_diag_collapsed)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(shape)
            .background(palette.surfaceL2).border(1.dp, palette.hairline, shape)
            .clickable(
                enabled = enabled,
                interactionSource = null,
                indication = rememberDawnTintPressIndication(),
                role = Role.Button,
            ) { expanded = !expanded }
            .semantics { stateDescription = status }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.update_sheet_diagnostics), Modifier.weight(1f), fontSize = 12.5.sp, color = palette.textSecondary, fontWeight = FontWeight.Medium)
        Icon(
            Icons.Rounded.KeyboardArrowDown, null,
            Modifier.size(15.dp).graphicsLayer { rotationZ = arrowAngle },
            tint = palette.textSecondary,
        )
    }
    DawnUnfold(expanded = expanded, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth()) {
            val logShape = RoundedCornerShape(11.dp)
            Box(
                Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(max = 144.dp)
                    .clip(logShape).background(palette.surfaceL0).border(1.dp, palette.hairline, logShape)
                    .verticalScroll(scroll, enabled).padding(horizontal = 11.dp, vertical = 10.dp),
            ) {
                Text(log, color = palette.textSecondary, fontSize = 10.5.sp, lineHeight = 16.sp, fontFamily = FontFamily.Monospace)
            }
            Box(
                Modifier.align(Alignment.End).widthIn(min = 48.dp).heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = enabled, role = Role.Button, onClick = onCopy)
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.update_sheet_copy_log), color = palette.accent, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun UpdateErrorPrimary(label: String, palette: DawnUpdatePalette, enabled: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(DawnUpdateTokens.PrimaryCta)
    Box(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(shape).background(palette.accent)
            .clickable(
                enabled = enabled,
                interactionSource = null,
                indication = rememberDawnTintPressIndication(inScrollableContainer = false),
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = palette.accentOn, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    }
}
