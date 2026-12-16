package com.dawncourse.core.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerColors
import androidx.compose.material3.TimePickerDefaults
import androidx.compose.material3.TimePickerLayoutType
import androidx.compose.material3.TimePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.dawncourse.core.ui.R
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.tabularNumbers
import java.time.LocalTime

/** 保留原有三个位置参数、命名参数及尾随确认回调的调用形式。 */
@Composable
fun OptimizedTimePickerDialog(
    initialTime: LocalTime,
    onDismiss: () -> Unit,
    onConfirm: (LocalTime) -> Unit,
) {
    OptimizedTimePickerDialog(initialTime, onDismiss, is24Hour = true, onConfirm = onConfirm)
}

/** Material3 表盘与键盘共享同一份时分状态。12 小时仅改变呈现，确认仍返回 [LocalTime]。 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun OptimizedTimePickerDialog(
    initialTime: LocalTime,
    onDismiss: () -> Unit,
    is24Hour: Boolean = true,
    onConfirm: (LocalTime) -> Unit,
) {
    // 输入模式切换保留草稿；外部更换初值或呈现制式时创建新的选择会话。
    key(initialTime, is24Hour) {
        val state = rememberTimePickerState(initialTime.hour, initialTime.minute, is24Hour)
        var showInputMode by rememberSaveable { mutableStateOf(false) }
        DawnActionDialog(
            onDismissRequest = onDismiss,
            title = stringResource(
                if (showInputMode) R.string.dawn_time_input else R.string.dawn_time_select,
            ),
            maxWidth = 440.dp,
            actions = { enabled ->
                DawnTimePickerModeButton(showInputMode, enabled = enabled) { showInputMode = it }
                TextButton(onClick = onDismiss, enabled = enabled) {
                    Text(stringResource(R.string.dawn_cancel))
                }
                TextButton(
                    enabled = enabled,
                    onClick = { onConfirm(LocalTime.of(state.hour, state.minute)) },
                ) {
                    Text(stringResource(R.string.dawn_confirm))
                }
            },
        ) {
            DawnTimePickerContent(state, showInputMode)
        }
    }
}

/** 在当前窗口使用共享表盘和时间输入，取消和确认均由当前容器承接。 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DawnInlineTimePicker(
    initialTime: LocalTime,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    is24Hour: Boolean = true,
    onConfirm: (LocalTime) -> Unit,
) {
    key(initialTime, is24Hour) {
        val state = rememberTimePickerState(initialTime.hour, initialTime.minute, is24Hour)
        var showInputMode by rememberSaveable { mutableStateOf(false) }
        val mode: @Composable () -> Unit = {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(if (showInputMode) R.string.dawn_time_input else R.string.dawn_time_select),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                )
                DawnTimePickerModeButton(showInputMode) { showInputMode = it }
            }
        }
        val actions: @Composable () -> Unit = {
            DawnDialogActions(
                actions = listOf(
                    DawnDialogAction(stringResource(R.string.dawn_cancel), onDismiss, DawnDialogActionKind.Cancel),
                    DawnDialogAction(stringResource(R.string.dawn_confirm), {
                        onConfirm(LocalTime.of(state.hour, state.minute))
                    }),
                ),
            )
        }
        BoxWithConstraints(modifier.fillMaxWidth()) {
            if (constraints.hasBoundedHeight) {
                DawnDialogLayout(
                    header = mode,
                    actions = null,
                    horizontalInset = 0.dp,
                    footer = { actions() },
                ) { DawnTimePickerContent(state, showInputMode) }
            } else {
                // 上层已经负责纵向滚动时，时间控件和操作使用同一个滚动容器。
                Column {
                    mode()
                    DawnTimePickerContent(state, showInputMode)
                    actions()
                }
            }
        }
    }
}

/** 模式切换和无障碍文案由独立弹窗及页内选择器共用。 */
@Composable
private fun DawnTimePickerModeButton(
    showInputMode: Boolean,
    enabled: Boolean = true,
    onModeChange: (Boolean) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    IconButton(
        enabled = enabled,
        onClick = {
            if (showInputMode) {
                // 移除退出中的输入框焦点，防止表盘出现后 IME 仍遮挡正文。
                focusManager.clearFocus(force = true)
                keyboard?.hide()
            }
            onModeChange(!showInputMode)
        },
    ) {
        Icon(
            imageVector = if (showInputMode) Icons.Outlined.Schedule else Icons.Filled.Keyboard,
            contentDescription = stringResource(
                if (showInputMode) R.string.dawn_time_switch_dial else R.string.dawn_time_switch_input,
            ),
        )
    }
}

/** 两种模式共用时分状态；键盘可以填写表盘刻度之间的任意有效分钟。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DawnTimePickerContent(state: TimePickerState, showInputMode: Boolean) {
    val reducedMotion = LocalReducedMotion.current
    val colors = dawnTimePickerColors()
    val typography = MaterialTheme.typography
    val pickerTypography = typography.copy(
        bodyLarge = typography.bodyLarge.tabularNumbers(),
        displayLarge = typography.displayLarge.tabularNumbers(),
    )
    // AnimatedContent 仅负责错峰透明度，尺寸变化交给一个补间来源。
    val sizeMotion = if (reducedMotion) Modifier else {
        Modifier.animateContentSize(
            animationSpec = DawnMotionTokens.smoothSpring(),
            alignment = Alignment.TopCenter,
        )
    }
    AnimatedContent(
        targetState = showInputMode,
        modifier = Modifier.fillMaxWidth().then(sizeMotion),
        contentAlignment = Alignment.TopCenter,
        transitionSpec = {
            val duration = if (reducedMotion) DawnMotionTokens.DURATION_REDUCED_MS else 220
            val delay = if (reducedMotion) 0 else 50
            val exitDuration = if (reducedMotion) DawnMotionTokens.DURATION_REDUCED_MS else 130
            (
                fadeIn(tween(duration, delay, DawnMotionTokens.EaseOutStrong)) togetherWith
                    fadeOut(tween(exitDuration, easing = DawnMotionTokens.EaseOutStrong))
            ).using(null)
        },
        label = "DawnTimePickerMode",
    ) { inputMode ->
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            // 固定纵向表盘，窄弹窗和横屏通过正文滚动保留完整操作。
            MaterialTheme(typography = pickerTypography) {
                if (inputMode) {
                    TimeInput(state = state, colors = colors)
                } else {
                    TimePicker(state = state, colors = colors, layoutType = TimePickerLayoutType.Vertical)
                }
            }
        }
    }
}

/** 表盘与输入模式共享主题颜色。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun dawnTimePickerColors(): TimePickerColors {
    val scheme = MaterialTheme.colorScheme
    return TimePickerDefaults.colors(
        clockDialColor = scheme.surfaceContainerLow,
        timeSelectorSelectedContainerColor = scheme.primaryContainer,
        timeSelectorSelectedContentColor = scheme.onPrimaryContainer,
        timeSelectorUnselectedContainerColor = scheme.surfaceContainerHighest,
    )
}
