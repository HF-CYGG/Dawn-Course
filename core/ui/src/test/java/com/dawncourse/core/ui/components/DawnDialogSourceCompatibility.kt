package com.dawncourse.core.ui.components

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.dp

/** 由测试源码的 Compose 编译检查弹层重载的调用形式。 */
@OptIn(ExperimentalLayoutApi::class)
@Suppress("unused")
@Composable
private fun verifyDawnDialogCallShapes(
    dismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    DawnActionDialog(
        dismiss, "标题", null, null, dismiss, Modifier, false, true, true, 560.dp,
        true, null, null, null, content,
    )
    DawnActionDialog(dismiss) { content() }
    DawnActionDialog(dismiss, iconTint = Color.Red) { content() }

    DawnSheetHeader("标题", null, null, dismiss, Modifier, true)
    DawnSheetHeader("标题")
    DawnSheetHeader("标题", iconTint = Color.Red)

    AnimatedDropdownMenu(true, dismiss, Modifier, content)
    AnimatedDropdownMenu(true, dismiss) { content() }
    AnimatedDropdownMenu(true, dismiss, transformOrigin = TransformOrigin(0.92f, 0f)) { content() }
}
