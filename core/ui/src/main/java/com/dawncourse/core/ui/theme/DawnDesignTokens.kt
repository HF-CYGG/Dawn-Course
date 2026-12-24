package com.dawncourse.core.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Dawn Course 统一视觉设计令牌（Surface Ladder、圆角阶梯、间距标尺）
 *
 * 确保课表、设置、多课表管理、导入等页面共用同一套表面层次与圆角比例，避免跨屏视觉漂移。
 */
object DawnDesignTokens {
    /** 小元素圆角（状态徽章、微型胶囊） */
    val RadiusSmall = 10.dp

    /** 常规控件圆角（输入框、分段选择轨道、按钮） */
    val RadiusMedium = 14.dp

    /** 标准分组卡片与列表卡片圆角 */
    val RadiusCard = 18.dp

    /** 设置分组卡片由外层统一裁切，行内不再各自描边。 */
    val RadiusListGroup = 26.dp

    /** 设置行之间的细分割线。 */
    val ListHairline = 0.5.dp

    /** 重点卡片与弹层内部大容器圆角 */
    val RadiusLarge = 22.dp

    /** 对话框与底部抽屉外框圆角 */
    val RadiusSheet = 24.dp

    /** 页面水平标准边距 */
    val ScreenHorizontalPadding = 16.dp

    /** 同心圆角计算：内圆角 = 外圆角 - 内边距，并限定最小下限 */
    fun concentricRadius(outerRadius: Dp, inset: Dp, minRadius: Dp = 4.dp): Dp {
        return (outerRadius - inset).coerceAtLeast(minRadius)
    }
}

/**
 * 基于当前 ColorScheme 推导的统一表面层级色彩
 *
 * 浅色模式用柔和浅灰页面底衬托纯亮分组卡片 + 极细低透明描边；
 * 深色模式用纯暗页面底衬托提亮一级表面卡片 + 极细微白内高光描边。
 */
data class DawnSurfacePalette(
    val pageBackground: Color,
    val cardBackground: Color,
    val cardMutedBackground: Color,
    val cardBorder: Color,
    val divider: Color,
    val trackBackground: Color,
)

/**
 * 解析当前主题对应的统一表面色彩阶梯
 */
@Composable
fun rememberDawnSurfacePalette(): DawnSurfacePalette {
    if (LocalDawnSettingsSheetSurface.current) {
        // 批量生成等既有共享组件嵌入新 Sheet 时，也跟随当前叠层的色阶。
        val sheet = rememberDawnSettingsSurfacePalette()
        return remember(sheet) {
            DawnSurfacePalette(
                pageBackground = sheet.page,
                cardBackground = sheet.card,
                cardMutedBackground = sheet.card,
                cardBorder = Color.Transparent,
                divider = sheet.divider,
                trackBackground = sheet.block,
            )
        }
    }
    val scheme = MaterialTheme.colorScheme
    // 以当前 ColorScheme 自身背景亮度判定深浅模式，确保手动切换主题时也与系统解耦准确生效
    val isDark = scheme.background.luminance() < 0.5f
    return remember(scheme, isDark) {
        if (isDark) {
            DawnSurfacePalette(
                pageBackground = scheme.surface,
                cardBackground = scheme.surfaceContainer,
                cardMutedBackground = scheme.surfaceContainerLow,
                cardBorder = Color.White.copy(alpha = 0.08f),
                divider = scheme.outlineVariant.copy(alpha = 0.35f),
                trackBackground = scheme.surfaceContainerHighest.copy(alpha = 0.72f),
            )
        } else {
            DawnSurfacePalette(
                pageBackground = scheme.surfaceContainerLow,
                cardBackground = scheme.surfaceContainerLowest,
                cardMutedBackground = scheme.surfaceContainerLow,
                cardBorder = scheme.outlineVariant.copy(alpha = 0.42f),
                divider = scheme.outlineVariant.copy(alpha = 0.45f),
                trackBackground = scheme.surfaceContainerHigh.copy(alpha = 0.75f),
            )
        }
    }
}

/**
 * 构建统一的卡片极细描边
 */
@Composable
fun dawnCardBorder(color: Color = rememberDawnSurfacePalette().cardBorder): BorderStroke {
    return BorderStroke(width = 0.75.dp, color = color)
}

/**
 * 紧凑语义状态徽章
 *
 * 用于设置页权限/同步状态、导入页新增/重复/冲突计数、正在上课标识等。
 */
@Composable
fun DawnStatusPill(
    text: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(DawnDesignTokens.RadiusSmall),
        color = containerColor,
        contentColor = contentColor,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.tabularNumbers(),
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

/**
 * 共享滑动指示胶囊的分段选择控件
 *
 * 切换选项时，指示胶囊在轨道内平滑滑向目标项并附带轻微触觉反馈；
 * 减弱动态效果下，指示位置与文字颜色直接切换到当前选项。
 *
 * @param options 可选项列表
 * @param selectedIndex 当前选中索引
 * @param labelOf 选项显示文案映射
 * @param onSelect 选中回调
 * @param modifier 外部修饰符
 * @param enabled 是否允许切换选项
 */
@Composable
fun <T> DawnSegmentedControl(
    options: List<T>,
    selectedIndex: Int,
    labelOf: (T) -> String,
    onSelect: (Int, T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    if (options.isEmpty()) return
    val safeSelected = selectedIndex.coerceIn(0, options.lastIndex)
    DawnSegmentedTrack(options, safeSelected, labelOf, onSelect, modifier, enabled)
}
