package com.dawncourse.core.ui.components

import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Test

class WallpaperPreviewStateTest {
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
