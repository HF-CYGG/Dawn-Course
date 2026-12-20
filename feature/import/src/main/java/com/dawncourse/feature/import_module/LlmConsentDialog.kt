package com.dawncourse.feature.import_module

import android.content.ClipData
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dawncourse.core.ui.components.DawnActionDialog
import com.dawncourse.core.ui.feedback.FeedbackKind
import com.dawncourse.core.ui.feedback.LocalDawnFeedback
import kotlinx.coroutines.launch

/** 求助只接收官方群号。样例预览和分享均从 APK 的固定模板生成。 */
@Composable
internal fun ImportSupportDialog(qqGroup: String?, onDismiss: () -> Unit) {
    var format by rememberSaveable { mutableStateOf<ImportExampleFormat?>(null) }
    val preview = format?.let(::syntheticImportExample)
    val title = stringResource(R.string.import_support_qq)
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val coroutineScope = rememberCoroutineScope()
    val feedback = LocalDawnFeedback.current
    DawnActionDialog(
        onDismissRequest = onDismiss,
        title = title,
        actions = { enabled ->
            TextButton(onClick = onDismiss, enabled = enabled) { Text(stringResource(R.string.import_support_close)) }
        },
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (qqGroup == null) stringResource(R.string.import_support_qq_unconfigured)
                else stringResource(R.string.import_support_qq_group, qqGroup))
            Text(stringResource(R.string.import_support_example_explanation), style = MaterialTheme.typography.bodyMedium)
            Row {
                TextButton(onClick = { format = ImportExampleFormat.TABLE }) {
                    Text(stringResource(R.string.import_support_example_table))
                }
                TextButton(onClick = { format = ImportExampleFormat.JSON }) {
                    Text(stringResource(R.string.import_support_example_json))
                }
            }
            if (preview != null) {
                val copySuccessMessage = stringResource(R.string.import_feedback_copied)
                val copyFailureMessage = stringResource(R.string.import_feedback_copy_failed)
                val shareFailureMessage = stringResource(R.string.import_support_share_failed)
                Text(preview, style = MaterialTheme.typography.bodySmall, modifier = Modifier.heightIn(min = 48.dp))
                TextButton(onClick = {
                    coroutineScope.launch {
                        val copied = runCatching { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(title, preview))) }.isSuccess
                        val message = if (copied) copySuccessMessage else copyFailureMessage
                        feedback?.showToast(message, if (copied) FeedbackKind.SUCCESS else FeedbackKind.ERROR)
                    }
                }) { Text(stringResource(R.string.import_support_example_copy)) }
                TextButton(onClick = {
                    val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, preview)
                    runCatching { context.startActivity(Intent.createChooser(intent, title)) }.onFailure {
                        feedback?.showToast(shareFailureMessage, FeedbackKind.ERROR)
                    }
                }) { Text(stringResource(R.string.import_support_example_share)) }
            }
        }
    }
}
