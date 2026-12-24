package com.dawncourse.core.ui.theme

import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp

/** 课表核心抽屉的固定表面与语义色，供课程详情及两种调课范围共用。 */
@Immutable
data class DawnCourseSheetPalette(
    /** 贴底抽屉的底壳。 */
    val sheet: Color,
    /** 信息分组、快捷按钮和分段轨道的底面。 */
    val card: Color,
    /** 分段滑块、次按钮和可选周次的抬升面。 */
    val control: Color,
    /** 不可选周次沉入底壳的表面。 */
    val disabledCell: Color,
    /** 分割线及快捷按钮的半透明细线。 */
    val hairline: Color,
    /** 正文与分段选中文字。 */
    val primaryText: Color,
    /** 副文、图标与分段未选文字。 */
    val secondaryText: Color,
    /** 不可用选项文字。 */
    val mutedText: Color,
    /** 主操作、选中周次与入口周标记。 */
    val accent: Color,
    /** 强调色底面上的文字及入口周标记。 */
    val onAccent: Color,
    /** 删除及停课操作的危险色。 */
    val danger: Color,
)

private val DarkCourseSheetPalette = DawnCourseSheetPalette(
    sheet = Color(0xFF16191F),
    card = Color(0xFF1E222A),
    control = Color(0xFF282D37),
    disabledCell = Color(0xFF191C22),
    hairline = Color(0x12FFFFFF),
    primaryText = Color(0xFFECEFF4),
    secondaryText = Color(0xFF8F97A6),
    mutedText = Color(0xFF565E6E),
    accent = Color(0xFF82A8FF),
    onAccent = Color(0xFF0C1322),
    danger = Color(0xFFE87078),
)

private val LightCourseSheetPalette = DawnCourseSheetPalette(
    sheet = Color.White,
    card = Color(0xFFE8EDF4),
    control = Color(0xFFF2F5F9),
    disabledCell = Color(0xFFFAFBFD),
    hairline = Color(0x1A182133),
    primaryText = Color(0xFF161D2B),
    secondaryText = Color(0xFF495568),
    mutedText = Color(0xFF636E80),
    accent = Color(0xFF2455AF),
    onAccent = Color.White,
    danger = Color(0xFFAB303D),
)

/** 跟随应用当前明暗模式，壁纸取色不参与这些控件的最终色值。 */
@Composable
fun rememberDawnCourseSheetPalette(): DawnCourseSheetPalette =
    if (MaterialTheme.colorScheme.background.luminance() < 0.5f) {
        DarkCourseSheetPalette
    } else {
        LightCourseSheetPalette
    }

/** 课表抽屉紧凑控件的局部圆角。 */
object DawnCourseSheetTokens {
    internal val SegmentRadius = 12.dp

    /** 周次快捷按钮圆角。 */
    val WeekFilterRadius = 8.dp

    /** 主操作按钮圆角。 */
    val ActionRadius = 13.dp
}

/** 用共用主按钮弹簧反馈按压，触控尺寸与抽屉内容的高度由布局保持。 */
fun Modifier.dawnCourseSheetActionPress(interactionSource: InteractionSource, enabled: Boolean): Modifier =
    dawnElasticPressScale(interactionSource, enabled)
