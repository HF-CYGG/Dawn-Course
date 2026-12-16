package com.dawncourse.core.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// 设置专用暗色中性表面，明度约为 Tone 6、15、21、27。动态主色仍由主题提供。
internal val DawnDarkPage = Color(0xFF131416)
internal val DawnDarkCard = Color(0xFF25272A)
internal val DawnDarkBlock = Color(0xFF323437)
internal val DawnDarkInset = Color(0xFF404246)
internal val DawnDarkTitle = Color(0xFFF6F7FA)

/** 设置页分组、内部控件与叠层共享的四级表面。 */
@Immutable
data class DawnSettingsSurfacePalette(
    val page: Color,
    val card: Color,
    val block: Color,
    val inset: Color,
    val onSurface: Color,
    val divider: Color,
)

/** 原生 Sheet 已提供独立窗口，暗色设置组件在其内容内统一升一阶。 */
internal val LocalDawnSettingsSheetSurface = staticCompositionLocalOf { false }

/** 解析当前主题及 Sheet 作用域中的表面。升阶在最亮的内嵌级封顶。 */
@Composable
fun rememberDawnSettingsSurfacePalette(): DawnSettingsSurfacePalette {
    val scheme = MaterialTheme.colorScheme
    val insideSheet = LocalDawnSettingsSheetSurface.current
    return remember(scheme, insideSheet) {
        val dark = scheme.background.luminance() < 0.5f
        val title = if (dark) DawnDarkTitle else scheme.onSurface
        val divider = title.copy(alpha = 0.14f)
        when {
            dark && insideSheet -> DawnSettingsSurfacePalette(
                DawnDarkCard, DawnDarkBlock, DawnDarkInset, DawnDarkInset, title, divider,
            )
            dark -> DawnSettingsSurfacePalette(
                DawnDarkPage, DawnDarkCard, DawnDarkBlock, DawnDarkInset, title, divider,
            )
            else -> DawnSettingsSurfacePalette(
                scheme.surfaceContainer, scheme.surfaceBright, scheme.surfaceContainer,
                scheme.surfaceContainerHighest, title, divider,
            )
        }
    }
}

/** 根据当前窗口宽度选择设置列表的水平留白。 */
@Composable
fun rememberListInsets(): Dp =
    if (LocalConfiguration.current.screenWidthDp >= 400) 20.dp else 16.dp
