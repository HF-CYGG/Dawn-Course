package com.dawncourse.core.ui.feedback

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import com.dawncourse.core.ui.R
import com.dawncourse.core.ui.components.DawnActionDialog
import com.dawncourse.core.ui.components.LocalDawnDialogExit
import com.dawncourse.core.ui.theme.DawnFeedbackTokens
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.rememberDawnSettingsSurfacePalette

/**
 * 显示常规二选一决策。空按钮文案取当前语言资源。
 * 调用方处理确认结果并移除弹窗，高危不可逆操作使用 [DawnHoldConfirmSheet]。
 *
 * [onCancel] 为空时，取消按钮与系统退场调用同一回调。设置 [closeOnAction] 为 `false`
 * 时，两个按钮立即执行各自回调，由调用方更新显示与 [isBusy]，允许失败后再次操作。
 * [confirmEnabled] 只控制确认，取消与系统退场仍遵循各自的设置。
 * [returnFocusRequester] 可绑定仍在原窗口中的触发控件，取消后请求恢复输入焦点。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DawnConfirmDialog(
    onDismissRequest: () -> Unit,
    title: String,
    message: String,
    onConfirm: () -> Unit,
    confirmText: String? = null,
    cancelText: String? = null,
    destructive: Boolean = false,
    isBusy: Boolean = false,
    securePolicy: SecureFlagPolicy = SecureFlagPolicy.Inherit,
    onCancel: (() -> Unit)? = null,
    dismissOnBackPress: Boolean = true,
    dismissOnClickOutside: Boolean = true,
    closeOnAction: Boolean = true,
    confirmEnabled: Boolean = true,
    returnFocusRequester: FocusRequester? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val palette = rememberDawnSettingsSurfacePalette()
    var delivered by remember { mutableStateOf(false) }
    val latestConfirmEnabled by rememberUpdatedState(confirmEnabled)
    val returnFocus = rememberDawnFeedbackFocusReturn(returnFocusRequester)
    val dismiss = {
        if (!delivered) {
            delivered = true
            returnFocus()
            onDismissRequest()
        }
    }
    DawnActionDialog(
        onDismissRequest = dismiss,
        isSaving = isBusy,
        dismissOnBackPress = dismissOnBackPress,
        dismissOnClickOutside = dismissOnClickOutside,
        securePolicy = securePolicy,
        modifier = Modifier.semantics { paneTitle = title },
        header = {
            DawnFeedbackTitle(title)
        },
        footer = { actionsEnabled ->
            val exit = LocalDawnDialogExit.current
            fun runAction(action: () -> Unit, permitted: () -> Boolean = { true }) {
                if (actionsEnabled && !delivered && permitted()) {
                    if (!closeOnAction) {
                        action()
                    } else {
                        val deliver = {
                            if (!delivered && permitted()) {
                                delivered = true
                                action()
                            }
                        }
                        if (exit != null) exit(deliver) else deliver()
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        runAction({
                            returnFocus()
                            (onCancel ?: onDismissRequest)()
                        })
                    },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    enabled = actionsEnabled && !delivered,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = palette.inset, contentColor = palette.onSurface),
                ) {
                    Text(cancelText ?: stringResource(R.string.dawn_feedback_cancel), textAlign = TextAlign.Center)
                }
                Button(
                    onClick = { runAction(onConfirm) { latestConfirmEnabled } },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    enabled = actionsEnabled && !delivered && confirmEnabled,
                    shape = CircleShape,
                    colors = if (destructive) {
                        ButtonDefaults.buttonColors(containerColor = scheme.error, contentColor = scheme.onError)
                    } else {
                        ButtonDefaults.buttonColors()
                    },
                ) {
                    Text(confirmText ?: stringResource(R.string.dawn_feedback_confirm), textAlign = TextAlign.Center)
                }
            }
        },
    ) {
        Text(message, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
    }
}

/**
 * 展示摘要、按需展开的诊断文本以及调用方提供的操作。
 *
 * **安全前置条件**：[diagnosticLog] 由调用方脱敏后传入。[onCopy] 由调用方独立构造可复制数据，
 * 抽屉不会读取原始异常或自动把展示文本写入剪贴板。
 * [returnFocusRequester] 可为手动打开的诊断绑定关闭后的输入焦点。
 */
@Composable
fun DawnErrorDetailSheet(
    onDismissRequest: () -> Unit,
    title: String,
    summary: String,
    diagnosticLog: String? = null,
    onCopy: (() -> Unit)? = null,
    onRetry: (() -> Unit)? = null,
    extraActions: List<DawnFeedbackAction> = emptyList(),
    securePolicy: SecureFlagPolicy = SecureFlagPolicy.Inherit,
    returnFocusRequester: FocusRequester? = null,
) {
    val reduced = LocalReducedMotion.current
    val returnFocus = rememberDawnFeedbackFocusReturn(returnFocusRequester)
    var detailsExpanded by remember(title, diagnosticLog) { mutableStateOf(false) }
    val footer: (@Composable () -> Unit)? = if (onCopy != null || onRetry != null) {
        {
            val interactive = LocalSnapSheetInteractive.current
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (onCopy != null) {
                    TextButton(
                        onClick = onCopy,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        enabled = interactive,
                    ) {
                        Text(stringResource(R.string.dawn_feedback_copy_diagnostics), textAlign = TextAlign.Center)
                    }
                }
                if (onRetry != null) {
                    Button(
                        onClick = onRetry,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        enabled = interactive,
                        shape = CircleShape,
                    ) {
                        Text(stringResource(R.string.dawn_feedback_retry), textAlign = TextAlign.Center)
                    }
                }
            }
        }
    } else {
        null
    }
    DawnSnapSheet(
        onDismissRequest = {
            returnFocus()
            onDismissRequest()
        },
        title = title,
        securePolicy = securePolicy,
        footer = footer,
    ) {
        val interactive = LocalSnapSheetInteractive.current
        Text(summary, style = MaterialTheme.typography.bodyMedium)
        if (!diagnosticLog.isNullOrBlank()) {
            TextButton(
                onClick = { detailsExpanded = !detailsExpanded },
                modifier = Modifier.heightIn(min = 48.dp),
                enabled = interactive,
            ) {
                Text(stringResource(if (detailsExpanded) R.string.dawn_feedback_hide_details else R.string.dawn_feedback_show_details))
            }
            AnimatedVisibility(
                visible = detailsExpanded,
                enter = if (reduced) fadeIn(tween(DawnMotionTokens.DURATION_REDUCED_MS)) else {
                    expandVertically(animationSpec = DawnMotionTokens.unfoldSpring())
                },
                exit = if (reduced) fadeOut(tween(DawnMotionTokens.DURATION_REDUCED_MS)) else {
                    shrinkVertically(animationSpec = DawnMotionTokens.unfoldSpring())
                },
            ) {
                val palette = rememberDawnSettingsSurfacePalette()
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(DawnFeedbackTokens.InlineRadius),
                    color = palette.inset,
                    contentColor = palette.onSurface,
                ) {
                    Text(
                        diagnosticLog, Modifier.padding(12.dp),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    )
                }
            }
        }
        extraActions.forEach { action ->
            TextButton(onClick = action.onClick, modifier = Modifier.heightIn(min = 48.dp), enabled = interactive) {
                Text(action.label)
            }
        }
    }
}
