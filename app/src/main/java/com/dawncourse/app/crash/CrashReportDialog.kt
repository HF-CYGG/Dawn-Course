package com.dawncourse.app.crash

import android.content.ClipData
import android.content.ClipDescription
import android.os.Build
import android.os.PersistableBundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import com.dawncourse.app.R
import com.dawncourse.core.ui.feedback.DawnErrorDetailSheet
import com.dawncourse.core.ui.feedback.FeedbackKind
import com.dawncourse.core.ui.feedback.LocalDawnFeedback
import kotlinx.coroutines.launch

/**
 * 展示上次捕获的崩溃报告，由用户主动复制或忽略。
 *
 * 读取即清除仍由调用方负责，关闭只结束本次展示。
 */
@Composable
fun CrashReportDialog(
    report: String,
    onDismiss: () -> Unit
) {
    val clipboard = LocalClipboard.current
    val feedback = LocalDawnFeedback.current
    val scope = rememberCoroutineScope()
    val diagnostic = remember(report) { crashDiagnostics(report).takeIf(String::isNotBlank) }
    val clipboardLabel = stringResource(R.string.crash_report_clipboard_label)
    val copiedMessage = stringResource(R.string.crash_report_copied)

    DawnErrorDetailSheet(
        title = stringResource(R.string.crash_report_title),
        summary = stringResource(R.string.crash_report_explanation),
        diagnosticLog = diagnostic,
        onDismissRequest = onDismiss,
        onCopy = diagnostic?.let { text ->
            {
                // 仅在用户点击后复制所见诊断，敏感标记用于隐藏系统剪贴板预览。
                val clip = ClipData.newPlainText(clipboardLabel, text)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    clip.description.extras = PersistableBundle().apply {
                        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                    }
                }
                scope.launch {
                    clipboard.setClipEntry(ClipEntry(clip))
                    feedback?.showToast(copiedMessage, FeedbackKind.SUCCESS)
                }
            }
        },
    )
}

private val crashVersionLine = Regex("""(?:App Version|Android Version): [\w.+-]+ \((?:API )?\d+\)""")
private val crashFrameLine = Regex("""at [\w.$/<>-]+\((?:[\w.$-]+:\d+|Unknown Source|Native Method)\)""")
private val crashExceptionType = Regex("""^(?:(?:Caused by|Suppressed): )?(?:[\w$]+\.)+[\w$]*(?:Exception|Error|Throwable)(?=:|$)""")

/** 只保留诊断所需的版本、异常类型和源码位置，排除可能带有业务数据的异常消息。 */
private fun crashDiagnostics(report: String): String {
    val separator = "====================================="
    val lines = report.lineSequence().map(String::trim)
    val versions = lines.takeWhile { it != separator }.filter(crashVersionLine::matches)
    val stack = lines.dropWhile { it != separator }.drop(1).mapNotNull { line ->
        if (crashFrameLine.matches(line)) line else crashExceptionType.find(line)?.value
    }
    return (versions + stack).joinToString("\n")
}
