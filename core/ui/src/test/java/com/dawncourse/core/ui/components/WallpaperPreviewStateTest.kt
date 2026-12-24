package com.dawncourse.core.ui.components

import androidx.compose.ui.unit.IntSize
import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.WallpaperTextMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WallpaperPreviewStateTest {
    @Test
    fun `等待超时后的纯色帧仅用于当前壁纸与视口`() {
        val settings = AppSettings(wallpaperUri = "content://fixtures/wallpaper")
        val viewport = IntSize(1080, 2400)
        val fallback = TimetableWallpaperFrame(settings.wallpaperAppearance(), viewport, true, null)

        assertTrue(fallback.unavailable)
        assertTrue(fallback.matches(settings.copy(reminderMinutes = 30), viewport))
        assertFalse(fallback.matches(settings.copy(wallpaperUri = "content://fixtures/new"), viewport))
        assertFalse(fallback.matches(settings.copy(wallpaperTextMode = WallpaperTextMode.WHITE), viewport))
        assertFalse(fallback.matches(settings, IntSize(2400, 1080)))
    }

    @Test
    fun `a pending request or an unmeasured viewport reports loading`() {
        assertEquals(WallpaperPreviewState.LOADING, wallpaperPreviewState(true, IntSize(1080, 2400), null))
        assertEquals(WallpaperPreviewState.LOADING, wallpaperPreviewState(true, IntSize(1080, 0), true))
        assertEquals(WallpaperPreviewState.LOADING, wallpaperPreviewState(true, IntSize(0, 2400), true))
    }

    @Test
    fun `only a valid current URI with a usable bitmap and measured viewport reports ready`() {
        val viewport = IntSize(1080, 2400)

        assertEquals(WallpaperPreviewState.READY, wallpaperPreviewState(true, viewport, true))
        assertEquals(WallpaperPreviewState.UNAVAILABLE, wallpaperPreviewState(true, viewport, false))
        assertEquals(WallpaperPreviewState.UNAVAILABLE, wallpaperPreviewState(false, viewport, true))
        assertEquals(WallpaperPreviewState.UNAVAILABLE, wallpaperPreviewState(false, IntSize.Zero, null))
    }
}
