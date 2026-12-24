package com.dawncourse.core.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import com.dawncourse.core.domain.model.WallpaperTextMode

/** 反色只沿字形绘制，给高反差壁纸上的文字边缘补充对比。 */
fun TextStyle.withWallpaperTextEdge(foreground: Color): TextStyle = when (foreground) {
    Color.Black -> copy(shadow = Shadow(Color.White.copy(alpha = 0.85f), blurRadius = 1.5f))
    Color.White -> copy(shadow = Shadow(Color.Black.copy(alpha = 0.85f), blurRadius = 1.5f))
    else -> this
}

/** 卡片的自动字色采用卡底合成后更稳妥的对比度；缺少已解码壁纸时交由主题配色。 */
internal fun courseWallpaperTextColor(
    mode: WallpaperTextMode,
    cardColor: Color,
    wallpaperForeground: Color,
): Color? {
    if (wallpaperForeground != Color.White && wallpaperForeground != Color.Black) return null
    return when (mode) {
        WallpaperTextMode.WHITE -> Color.White
        WallpaperTextMode.BLACK -> Color.Black
        WallpaperTextMode.AUTO -> {
            // 共享采样只提供明暗区间。以黑白字对比度相等的中灰为分界，比较各自最不利的卡底。
            val boundary = Color(0xFF757575)
            val darkEnd = if (wallpaperForeground == Color.White) Color.Black else boundary
            val lightEnd = if (wallpaperForeground == Color.White) boundary else Color.White
            val blackContrast = (cardColor.compositeOver(darkEnd).luminance() + 0.05f) / 0.05f
            val whiteContrast = 1.05f / (cardColor.compositeOver(lightEnd).luminance() + 0.05f)
            if (blackContrast >= whiteContrast) Color.Black else Color.White
        }
    }
}
