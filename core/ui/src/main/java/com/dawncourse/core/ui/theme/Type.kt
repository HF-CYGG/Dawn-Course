package com.dawncourse.core.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.sp
import com.dawncourse.core.domain.model.AppFontStyle

/**
 * 为文本样式启用等宽数字（Tabular Figures）
 *
 * 用于周次、日期、课节时间与滑杆数值，避免数字变动时产生横向跳动。
 */
fun TextStyle.tabularNumbers(): TextStyle = copy(fontFeatureSettings = "tnum")

/**
 * 应用默认排版体系
 *
 * 完整覆盖 Material 3 核心字阶，统一关闭冗余字体内边距并按字号设置光学字距：
 * - 大标题微收紧字距（-0.02em），提升紧凑精致感
 * - 正文保持自然字距与舒适行高
 * - 小标签适当放宽字距，保证小字清晰易读
 */
val Typography: Typography = getTypography(AppFontStyle.SYSTEM)

/**
 * 按应用字体偏好构建完整的 Material 3 排版系统
 *
 * 字距按各角色的字号和原有光学比例换算为 sp，供 Material 3 浮动标签等组件插值。
 *
 * @param style 用户选择的字体风格（系统默认、衬线、等宽）
 */
fun getTypography(style: AppFontStyle): Typography {
    val fontFamily = when (style) {
        AppFontStyle.SYSTEM -> FontFamily.Default
        AppFontStyle.SERIF -> FontFamily.Serif
        AppFontStyle.MONOSPACE -> FontFamily.Monospace
    }
    val platformStyle = PlatformTextStyle(includeFontPadding = false)
    val lineHeightStyle = LineHeightStyle(
        alignment = LineHeightStyle.Alignment.Center,
        trim = LineHeightStyle.Trim.None,
    )

    return Typography(
        displayLarge = TextStyle(
            fontFamily = fontFamily,
            fontWeight = FontWeight.Normal,
            fontSize = 57.sp,
            lineHeight = 64.sp,
            letterSpacing = (-1.14).sp,
            platformStyle = platformStyle,
            lineHeightStyle = lineHeightStyle,
        ),
        displayMedium = TextStyle(
            fontFamily = fontFamily,
            fontWeight = FontWeight.Normal,
            fontSize = 45.sp,
            lineHeight = 52.sp,
            letterSpacing = (-0.9).sp,
            platformStyle = platformStyle,
            lineHeightStyle = lineHeightStyle,
        ),
        displaySmall = TextStyle(
            fontFamily = fontFamily,
            fontWeight = FontWeight.Normal,
            fontSize = 36.sp,
            lineHeight = 44.sp,
            letterSpacing = (-0.72).sp,
            platformStyle = platformStyle,
            lineHeightStyle = lineHeightStyle,
        ),
        headlineLarge = TextStyle(
            fontFamily = fontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 32.sp,
            lineHeight = 40.sp,
            letterSpacing = (-0.64).sp,
            platformStyle = platformStyle,
            lineHeightStyle = lineHeightStyle,
        ),
        headlineMedium = TextStyle(
            fontFamily = fontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 26.sp,
            lineHeight = 32.sp,
            letterSpacing = (-0.52).sp,
            platformStyle = platformStyle,
            lineHeightStyle = lineHeightStyle,
        ),
        headlineSmall = TextStyle(
            fontFamily = fontFamily,
            fontWeight = FontWeight.Bold,
            fontSize = 22.sp,
            lineHeight = 28.sp,
            letterSpacing = (-0.33).sp,
            platformStyle = platformStyle,
            lineHeightStyle = lineHeightStyle,
        ),
        titleLarge = TextStyle(
            fontFamily = fontFamily,
            fontWeight = FontWeight.SemiBold,
            fontSize = 20.sp,
            lineHeight = 26.sp,
            letterSpacing = (-0.2).sp,
            platformStyle = platformStyle,
            lineHeightStyle = lineHeightStyle,
        ),
        titleMedium = TextStyle(
            fontFamily = fontFamily,
            fontWeight = FontWeight.SemiBold,
            fontSize = 16.sp,
            lineHeight = 22.sp,
            letterSpacing = 0.sp,
            platformStyle = platformStyle,
            lineHeightStyle = lineHeightStyle,
        ),
        titleSmall = TextStyle(
            fontFamily = fontFamily,
            fontWeight = FontWeight.SemiBold,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            letterSpacing = 0.14.sp,
            platformStyle = platformStyle,
            lineHeightStyle = lineHeightStyle,
        ),
        bodyLarge = TextStyle(
            fontFamily = fontFamily,
            fontWeight = FontWeight.Normal,
            fontSize = 15.sp,
            lineHeight = 22.sp,
            letterSpacing = 0.sp,
            platformStyle = platformStyle,
            lineHeightStyle = lineHeightStyle,
        ),
        bodyMedium = TextStyle(
            fontFamily = fontFamily,
            fontWeight = FontWeight.Normal,
            fontSize = 13.5.sp,
            lineHeight = 20.sp,
            letterSpacing = 0.0675.sp,
            platformStyle = platformStyle,
            lineHeightStyle = lineHeightStyle,
        ),
        bodySmall = TextStyle(
            fontFamily = fontFamily,
            fontWeight = FontWeight.Normal,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            letterSpacing = 0.18.sp,
            platformStyle = platformStyle,
            lineHeightStyle = lineHeightStyle,
        ),
        labelLarge = TextStyle(
            fontFamily = fontFamily,
            fontWeight = FontWeight.Medium,
            fontSize = 14.sp,
            lineHeight = 18.sp,
            letterSpacing = 0.14.sp,
            platformStyle = platformStyle,
            lineHeightStyle = lineHeightStyle,
        ),
        labelMedium = TextStyle(
            fontFamily = fontFamily,
            fontWeight = FontWeight.Medium,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            letterSpacing = 0.24.sp,
            platformStyle = platformStyle,
            lineHeightStyle = lineHeightStyle,
        ),
        labelSmall = TextStyle(
            fontFamily = fontFamily,
            fontWeight = FontWeight.Medium,
            fontSize = 11.sp,
            lineHeight = 15.sp,
            letterSpacing = 0.275.sp,
            platformStyle = platformStyle,
            lineHeightStyle = lineHeightStyle,
        ),
    )
}
