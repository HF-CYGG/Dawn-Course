package com.dawncourse.feature.update

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.dawncourse.core.ui.components.DawnActionDialog
import com.dawncourse.core.ui.theme.dawnCardBorder
import com.dawncourse.core.ui.theme.rememberDawnSurfacePalette
import kotlinx.coroutines.launch

/** 显示可滚动的更新诊断详情，并保留显式发起的安全下载入口。 */
@Composable
fun UpdateErrorDialog(
    message: String,
    onDismiss: () -> Unit,
    fallbackDownloadPageUrl: String? = null,
    onRetry: (() -> Unit)? = null,
    isDownloadError: Boolean = false,
    onCloseAction: ((UpdateSheetCloseAction) -> Boolean)? = null,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val safeDownloadUrl = fallbackDownloadPageUrl?.trim()?.takeIf(::isValidUpdateDownloadUrl)
    val scheme = MaterialTheme.colorScheme
    val surfaces = rememberDawnSurfacePalette()
    val title = stringResource(R.string.update_error_title)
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
            val copyAction: @Composable (Modifier) -> Unit = { modifier ->
                TextButton(
                    enabled = enabled,
                    modifier = modifier,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    onClick = {
                        scope.launch {
                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(title, message)))
                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                                Toast.makeText(context, R.string.update_error_copied, Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                ) {
                    Icon(Icons.Rounded.ContentCopy, null, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.update_error_copy), modifier = Modifier.padding(start = 4.dp))
                }
            }
            val retryAction: @Composable (Modifier) -> Unit = { modifier ->
                Button(onClick = { closeRetry?.invoke() }, modifier = modifier, enabled = enabled) {
                    Text(retryLabel)
                }
            }
            if (closeRetry != null && safeDownloadUrl == null) {
                UpdateActionPair(secondary = copyAction, primary = retryAction)
            } else if (safeDownloadUrl == null) {
                UpdateActionPair(secondary = null, primary = copyAction)
            } else {
                UpdateActionPair(secondary = copyAction) { modifier ->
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
            Surface(
                modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp),
                shape = RoundedCornerShape(12.dp),
                color = surfaces.cardMutedBackground,
                border = dawnCardBorder(scheme.error.copy(alpha = 0.25f)),
            ) {
                Text(
                    text = message,
                    modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(12.dp),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = scheme.onSurface,
                )
            }
        }
    }
}
