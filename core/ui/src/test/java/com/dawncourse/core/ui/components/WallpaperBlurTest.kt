package com.dawncourse.core.ui.components

import androidx.compose.ui.unit.IntSize
import com.dawncourse.core.domain.model.WallpaperBlurEffect
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WallpaperBlurTest {
    @Test
    fun `each effect spreads a highlight only along its intended axes`() {
        val width = 9
        val center = 4 * width + 4
        val source = IntArray(width * width) { 0xff000000.toInt() }
        source[center] = 0xffffffff.toInt()

        fun diffuse(effect: WallpaperBlurEffect): IntArray = source.copyOf().also {
            blurWallpaperPixels(
                it, width, width, effect.horizontalRadius(1f).toInt(), effect.verticalRadius(1f).toInt(),
            ) {}
        }

        val horizontal = diffuse(WallpaperBlurEffect.HORIZONTAL)
        val vertical = diffuse(WallpaperBlurEffect.VERTICAL)
        val gaussian = diffuse(WallpaperBlurEffect.GAUSSIAN)
        assertTrue(horizontal[center + 1] and 0xff > 0)
        assertEquals(source[center + width], horizontal[center + width])
        assertTrue(vertical[center + width] and 0xff > 0)
        assertEquals(source[center + 1], vertical[center + 1])
        assertTrue(gaussian[center + width + 1] and 0xff > 0)
    }

    @Test
    fun `blur preserves transparent borders without bleeding their hidden colors`() {
        val pixels = intArrayOf(0x000000ff, 0x80ff0000.toInt(), 0x000000ff)
        val original = pixels.copyOf()
        blurWallpaperPixels(pixels, 3, 1, 0, 0) { error("零半径无需卷积") }
        assertArrayEquals(original, pixels)

        blurWallpaperPixels(pixels, 3, 1, 1, 0) {}

        pixels.forEach { pixel ->
            assertTrue(pixel ushr 24 in 1..127)
            assertEquals(0x00ff0000, pixel and 0x00ffffff)
        }
    }

    @Test
    fun `software sample and convolution preserve every stripe on the unfiltered axis`() {
        val horizontalViewport = IntSize(720, 960)
        val verticalViewport = IntSize(960, 720)
        val horizontal = requireNotNull(wallpaperSoftwareBlurSample(horizontalViewport, 24f, 0f))
        val vertical = requireNotNull(wallpaperSoftwareBlurSample(verticalViewport, 0f, 24f))

        assertEquals(horizontalViewport.height, horizontal.size.height)
        assertTrue(horizontal.size.width < horizontalViewport.width)
        assertEquals(verticalViewport.width, vertical.size.width)
        assertTrue(vertical.size.height < verticalViewport.height)

        fun assertStripePixels(sample: WallpaperBlurSample, stripeIndex: (Int) -> Int) {
            val size = sample.size
            val pixels = IntArray(size.width * size.height) { index ->
                if (stripeIndex(index) % 2 == 0) 0xff000000.toInt() else 0xffffffff.toInt()
            }
            val expected = pixels.copyOf()
            blurWallpaperPixels(pixels, size.width, size.height, sample.radiusX, sample.radiusY) {}
            assertArrayEquals(expected, pixels)
        }
        assertStripePixels(horizontal) { it / horizontal.size.width }
        assertStripePixels(vertical) { it % vertical.size.width }
    }

    @Test
    fun `software blur skips the replacement frame when its sampled radius rounds to zero`() {
        val viewport = IntSize(1080, 2400)
        assertNull(wallpaperSoftwareBlurSample(viewport, radiusX = 1f, radiusY = 0f))
        assertNull(wallpaperSoftwareBlurSample(viewport, radiusX = 1f, radiusY = 1f))
    }
}
