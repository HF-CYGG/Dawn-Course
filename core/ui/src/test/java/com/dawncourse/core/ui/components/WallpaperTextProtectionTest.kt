package com.dawncourse.core.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import com.dawncourse.core.domain.model.WallpaperTextMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WallpaperTextProtectionTest {
    @Test
    fun `auto uses opaque card color and looks through translucent cards`() {
        val mode = WallpaperTextMode.AUTO
        assertEquals(Color.White, courseWallpaperTextColor(mode, Color.Black, Color.Black))
        assertEquals(Color.Black, courseWallpaperTextColor(mode, Color.White, Color.White))
        val translucentCard = Color.Gray.copy(alpha = 0.1f)
        assertEquals(Color.White, courseWallpaperTextColor(mode, translucentCard, Color.White))
        assertEquals(Color.Black, courseWallpaperTextColor(mode, translucentCard, Color.Black))
    }

    @Test
    fun `explicit text colors apply to opaque cards only when wallpaper is visible`() {
        assertEquals(Color.Black, courseWallpaperTextColor(WallpaperTextMode.BLACK, Color.Black, Color.White))
        assertEquals(Color.White, courseWallpaperTextColor(WallpaperTextMode.WHITE, Color.White, Color.Black))
        WallpaperTextMode.entries.forEach { mode ->
            assertNull(courseWallpaperTextColor(mode, Color.White, Color.Unspecified))
        }
    }

    @Test
    fun `wallpaper contrast stays on glyph edges without adding a text background`() {
        val style = TextStyle.Default
        val forBlack = style.withWallpaperTextEdge(Color.Black)
        val forWhite = style.withWallpaperTextEdge(Color.White)
        assertEquals(Color.Unspecified, forBlack.background)
        assertEquals(Color.Unspecified, forWhite.background)
        assertEquals(Color.White, forBlack.shadow?.color?.copy(alpha = 1f))
        assertEquals(Color.Black, forWhite.shadow?.color?.copy(alpha = 1f))
        assertEquals(style, style.withWallpaperTextEdge(Color.Unspecified))
    }
}
