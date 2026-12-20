package com.dawncourse.feature.update

import android.content.ClipData
import android.content.ClipDescription
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import android.widget.Toast
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dawncourse.core.ui.components.DawnActionDialog
import com.dawncourse.core.ui.components.DawnUnfold
import com.dawncourse.core.ui.components.rememberDawnTintPressIndication
import com.dawncourse.core.ui.feedback.FeedbackKind
import com.dawncourse.core.ui.feedback.LocalDawnFeedback
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.DawnUpdatePalette
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.rememberDawnUpdatePalette
import kotlinx.coroutines.launch

/** 显示可滚动的更新诊断详情，并保留显式发起的安全下载入口。 */
@Composable
fun UpdateErrorDialog(
    message: String,
    onDismiss: () -> Unit,
    fallbackDownloadPageUrl: String? = null,
    onRetry: (() -> Unit)? = null,
    diagnosticLog: String? = null,
    isDownloadError: Boolean = false,
    onCloseAction: ((UpdateSheetCloseAction) -> Boolean)? = null,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val feedback = LocalDawnFeedback.current
    val palette = rememberDawnUpdatePalette()
    val scope = rememberCoroutineScope()
    val safeDownloadUrl = fallbackDownloadPageUrl?.trim()?.takeIf(::isValidUpdateDownloadUrl)
    val scheme = MaterialTheme.colorScheme
    val title = stringResource(R.string.update_error_title)
    val log = diagnosticLog?.takeIf(String::isNotBlank)
    val copiedMessage = stringResource(R.string.update_error_copied)
    val copyError = stringResource(R.string.update_sheet_copy_failed)
    val retryLabel = stringResource(if (isDownloadError) R.string.update_sheet_retry_download else R.string.update_sheet_retry_check)
    val closeDismiss = updateSheetCloseCallback(UpdateSheetCloseAction.Dismiss, onCloseAction, onDismiss)
    val closeRetry = onRetry?.let { updateSheetCloseCallback(UpdateSheetCloseAction.Retry, onCloseAction, it) }

    DawnActionDialog(
        onDismissRequest = { closeDismiss() },
        header = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Rounded.Error, null, tint = scheme.error)
                Text(
                    text = title,
                    modifier = Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall,
                )
                IconButton(onClick = { closeDismiss() }) {
                    Icon(Icons.Rounded.Close, stringResource(R.string.update_error_close))
                }
            }
        },
        footer = { enabled ->
            val retryAction: @Composable (Modifier) -> Unit = { modifier ->
                Button(onClick = { closeRetry?.invoke() }, modifier = modifier, enabled = enabled) {
                    Text(retryLabel)
                }
            }
            if (closeRetry != null && safeDownloadUrl == null) {
                UpdateActionPair(secondary = null, primary = retryAction)
            } else if (safeDownloadUrl != null) {
                UpdateActionPair(secondary = null) { modifier ->
                    Button(
                        enabled = enabled,
                        modifier = modifier,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(safeDownloadUrl)))
                            }.onFailure {
                                Toast.makeText(context, R.string.update_error_browser_unavailable, Toast.LENGTH_SHORT).show()
                            }
                        },
                    ) {
                        Icon(Icons.Rounded.OpenInBrowser, null, modifier = Modifier.size(18.dp))
                        Text(stringResource(R.string.update_sheet_browser_download), modifier = Modifier.padding(start = 4.dp))
                    }
                }
            }
            if (safeDownloadUrl != null && closeRetry != null) {
                TextButton(onClick = { closeRetry() }, enabled = enabled) { Text(retryLabel) }
            }
            if (closeRetry != null) {
                TextButton(onClick = { closeDismiss() }, enabled = enabled) {
                    Text(stringResource(R.string.update_sheet_try_later))
                }
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(
                    if (safeDownloadUrl != null) R.string.update_error_help_with_download else R.string.update_error_help,
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(text = message, style = MaterialTheme.typography.bodySmall, color = scheme.onSurface)
            if (log != null) {
                UpdateDiagnosticDetails(log, palette, enabled = true) {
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
    }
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
