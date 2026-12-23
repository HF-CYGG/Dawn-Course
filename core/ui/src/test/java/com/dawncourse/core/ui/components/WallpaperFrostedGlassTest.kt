package com.dawncourse.core.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 校验壁纸磨砂玻璃配色在最不利高反差背景下的可读性与模糊半径合成。 */
class WallpaperFrostedGlassTest {

    @Test
    fun darkFrostedGlassMeetsWcagContrastOnWorstCaseWhiteWallpaper() {
        val palette = resolveFrostedGlassPalette(Color.White)
        assertEquals(Color.White, palette.foreground)

        val midTint = lerp(palette.tintTop, palette.tintBottom, 0.5f)
        val worstCaseSurface = midTint.compositeOver(Color.White)
        val contrast = contrastRatio(palette.foreground, worstCaseSurface)
        assertTrue("深色磨砂玻璃在纯白壁纸下对比度不足: $contrast", contrast >= 4.5f)
    }

    @Test
    fun lightFrostedGlassMeetsWcagContrastOnWorstCaseBlackWallpaper() {
        val palette = resolveFrostedGlassPalette(Color.Black)
        assertEquals(Color.Black, palette.foreground)

        val midTint = lerp(palette.tintTop, palette.tintBottom, 0.5f)
        val worstCaseSurface = midTint.compositeOver(Color.Black)
        val contrast = contrastRatio(palette.foreground, worstCaseSurface)
        assertTrue("浅色磨砂玻璃在纯黑壁纸下对比度不足: $contrast", contrast >= 4.5f)
    }

    @Test
    fun combinedBlurRadiusAddsVariancesAndClampsNegativeInputs() {
        assertEquals(5f, combinedFrostedBlurRadius(3f, 4f), 0.001f)
        assertEquals(20f, combinedFrostedBlurRadius(-6f, 20f), 0.001f)
        assertEquals(0f, combinedFrostedBlurRadius(-1f, -2f), 0.001f)
    }

    private fun contrastRatio(foreground: Color, background: Color): Float {
        val lighter = maxOf(foreground.luminance(), background.luminance())
        val darker = minOf(foreground.luminance(), background.luminance())
        return (lighter + 0.05f) / (darker + 0.05f)
    }
}
