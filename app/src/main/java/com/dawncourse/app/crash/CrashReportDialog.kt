package com.dawncourse.app.crash

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.dawncourse.app.R
import com.dawncourse.core.ui.components.DawnActionDialog
import com.dawncourse.core.ui.theme.dawnCardBorder
import com.dawncourse.core.ui.theme.rememberDawnSurfacePalette

/**
 * 展示上次捕获的崩溃报告，由用户主动复制或忽略。
 *
 * 读取即清除仍由调用方负责，忽略只关闭本次弹窗。
 */
@Composable
fun CrashReportDialog(
    report: String,
    onDismiss: () -> Unit
) {
    val clipboardManager = LocalClipboardManager.current
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme

    DawnActionDialog(
        title = stringResource(R.string.crash_report_title),
        icon = Icons.Rounded.Warning,
        iconTint = scheme.error,
        onDismissRequest = onDismiss,
        onClose = onDismiss,
        actions = { enabled ->
            TextButton(onClick = onDismiss, enabled = enabled) {
                Text(stringResource(R.string.crash_report_ignore))
            }
            Button(
                enabled = enabled,
                onClick = {
                    clipboardManager.setText(AnnotatedString(report))
                    Toast.makeText(context, R.string.crash_report_copied, Toast.LENGTH_SHORT).show()
                },
            ) {
                Text(stringResource(R.string.crash_report_copy))
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.crash_report_explanation), style = MaterialTheme.typography.bodyMedium)
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = rememberDawnSurfacePalette().cardMutedBackground,
                border = dawnCardBorder(scheme.error.copy(alpha = 0.25f)),
            ) {
                Text(
                    text = report,
                    modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()).padding(12.dp),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = scheme.onSurface,
                )
            }
        }
    }
}
