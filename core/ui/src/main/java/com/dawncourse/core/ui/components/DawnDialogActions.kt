package com.dawncourse.core.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** 根据语义选择按钮样式，并让取消按钮在垂直布局中沉底。 */
enum class DawnDialogActionKind { Primary, Secondary, Destructive, Cancel }

/** 对话框或 Sheet 固定操作区中的一个文本操作。 */
data class DawnDialogAction(
    val label: String,
    val onClick: () -> Unit,
    val kind: DawnDialogActionKind = DawnDialogActionKind.Primary,
    val enabled: Boolean = true,
)

/** 共享对话框提供关闭调度，内嵌表单可直接执行自己的返回操作。 */
internal val LocalDawnDialogExit = staticCompositionLocalOf<((() -> Unit) -> Unit)?> { null }

/** 在 footer 和 FormSheet 的 actions 槽使用；自定义 footer 可继续按原布局渲染。 */
@Composable
fun DawnDialogActions(
    actions: List<DawnDialogAction>,
    modifier: Modifier = Modifier,
    actionsEnabled: Boolean = true,
) {
    if (actions.isEmpty()) return
    val measurer = rememberTextMeasurer()
    val textStyle = MaterialTheme.typography.labelLarge
    val gap = 8.dp
    val horizontalPadding = 16.dp
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val labelSpace = with(LocalDensity.current) {
            ((maxWidth - gap) / 2 - horizontalPadding * 2).coerceAtLeast(0.dp).roundToPx()
        }
        val canShareRow = actions.size == 2 && actions.all {
            measurer.measure(it.label, style = textStyle, maxLines = 1, softWrap = false).size.width <= labelSpace
        }
        val (cancel, other) = actions.partition { it.kind == DawnDialogActionKind.Cancel }
        if (canShareRow) {
            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                (cancel + other).forEach { action ->
                    DawnActionButton(action, actionsEnabled, horizontalPadding, Modifier.weight(1f))
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                (other + cancel).forEach { action ->
                    DawnActionButton(action, actionsEnabled, horizontalPadding, Modifier.fillMaxWidth())
                }
            }
        }
    }
}

/** 胶囊保持最小触控高度，超长文案可自然换行。 */
@Composable
private fun DawnActionButton(
    action: DawnDialogAction,
    actionsEnabled: Boolean,
    horizontalPadding: Dp,
    modifier: Modifier,
) {
    val exit = LocalDawnDialogExit.current
    val onClick: () -> Unit = {
        if (action.kind == DawnDialogActionKind.Cancel && exit != null) exit(action.onClick) else action.onClick()
    }
    val enabled = actionsEnabled && action.enabled
    val size = modifier.heightIn(min = 48.dp)
    val padding = PaddingValues(horizontal = horizontalPadding, vertical = 8.dp)
    val label: @Composable () -> Unit = { Text(action.label, textAlign = TextAlign.Center) }
    when (action.kind) {
        DawnDialogActionKind.Primary, DawnDialogActionKind.Destructive -> {
            val colors = if (action.kind == DawnDialogActionKind.Destructive) {
                ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                )
            } else {
                ButtonDefaults.buttonColors()
            }
            Button(onClick, size, enabled, shape = CircleShape, colors = colors, contentPadding = padding) { label() }
        }
        DawnDialogActionKind.Secondary, DawnDialogActionKind.Cancel -> {
            TextButton(onClick, size, enabled, shape = CircleShape, contentPadding = padding) { label() }
        }
    }
}
