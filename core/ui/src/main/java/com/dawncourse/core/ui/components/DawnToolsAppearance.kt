package com.dawncourse.core.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf

/** 仅由协作与智能工具目的地开启共享组件的新样式。 */
internal val LocalDawnToolsAppearance = staticCompositionLocalOf { false }

/** 将工具样式限定在当前目的地的组合子树内。 */
@Composable
fun DawnToolsAppearance(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalDawnToolsAppearance provides true, content = content)
}
