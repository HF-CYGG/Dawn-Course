package com.dawncourse.core.ui.components

import android.content.res.AssetFileDescriptor
import android.media.ExifInterface
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import com.dawncourse.core.domain.model.WallpaperFraming
import com.dawncourse.core.domain.model.WallpaperMode
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WallpaperCropDecoderTest {
    @Test
    fun `panorama crop keeps screen height detail and retains the region visible at half scale`() {
        val plan = wallpaperCropDecodePlan(source = IntSize(12000, 4800), viewport = IntSize(1080, 2400))

        assertEquals(IntRect(3840, 0, 8160, 4800), plan.region)
        assertEquals(IntSize(2160, 2400), plan.targetSize)
        assertEquals(2, wallpaperRegionSampleSize(IntSize(plan.region.width, plan.region.height), plan.targetSize))
    }

    @Test
    fun `ordinary four by three crop reduces a bounded intermediate to the exact target`() {
        val plan = wallpaperCropDecodePlan(source = IntSize(4000, 3000), viewport = IntSize(1080, 2400))
        val region = IntSize(plan.region.width, plan.region.height)

        assertEquals(IntRect(650, 0, 3350, 3000), plan.region)
        assertEquals(1, wallpaperRegionSampleSize(region, plan.targetSize))
        assertEquals(IntSize(2160, 2400), wallpaperRegionOutputSize(region, plan.targetSize))
    }

    @Test
    fun `fill in a wide preview keeps enough source width without discarding portrait content`() {
        val source = IntSize(1200, 2400)
        val viewport = IntSize(1080, 480)

        assertEquals(IntSize(1080, 2160), wallpaperDecodeSize(source, viewport))
    }

    @Test
    fun `power of two region sampling respects both intermediate and output pixel budgets`() {
        val plan = wallpaperCropDecodePlan(source = IntSize(20000, 10000), viewport = IntSize(1440, 3200))
        val size = IntSize(plan.region.width, plan.region.height)
        val sample = wallpaperRegionSampleSize(size, plan.targetSize)
        val decodedWidth = (size.width - 1) / sample + 1
        val decodedHeight = (size.height - 1) / sample + 1
        val output = wallpaperRegionOutputSize(IntSize(decodedWidth, decodedHeight), plan.targetSize)

        assertTrue(maxOf(decodedWidth, decodedHeight) <= MAX_CROP_DECODE_EDGE)
        assertTrue(decodedWidth.toLong() * decodedHeight <= 8 * 1024 * 1024)
        assertTrue(output.width.toLong() * output.height <= 5 * 1024 * 1024)
    }

    @Test
    fun `crop starts at the requested edge and centers any axis with room to spare`() {
        val source = IntSize(12000, 4800)
        val viewport = IntSize(1080, 2400)

        assertEquals(IntRect(0, 0, 4320, 4800), wallpaperCropDecodePlan(source, viewport, WallpaperFraming(positionX = 0f)).region)
        assertEquals(IntRect(7680, 0, 12000, 4800), wallpaperCropDecodePlan(source, viewport, WallpaperFraming(positionX = 1f)).region)
        assertEquals(WallpaperBounds(-2460.0, 0.0, 6000.0, 2400.0), wallpaperBounds(source, viewport, WallpaperMode.CROP, WallpaperFraming()))

        val left = wallpaperBounds(source, viewport, WallpaperMode.CROP, WallpaperFraming(0.5f, 0f, 0f))
        val right = wallpaperBounds(source, viewport, WallpaperMode.CROP, WallpaperFraming(0.5f, 1f, 1f))
        assertEquals(0.0, left.left, 0.001)
        assertEquals(-1920.0, right.left, 0.001)
        assertEquals(600.0, left.top, 0.001)
        assertEquals(left.top, right.top, 0.001)
    }

    @Test
    fun `same position shares one decode region and maps every visible point like the whole image`() {
        val source = IntSize(4793, 8201)
        val viewport = IntSize(923, 417)
        for (position in listOf(0f, 0.23f, 0.71f, 1f)) {
            for (scale in listOf(0.5f, 1f, 1.38f, 2.5f)) {
                val framing = WallpaperFraming(scale, 1f - position, position)
                val plan = wallpaperCropDecodePlan(source, viewport, framing)
                assertEquals(wallpaperCropDecodePlan(source, viewport, framing.copy(scale = 1f)), plan)
                val full = wallpaperBounds(source, viewport, WallpaperMode.CROP, framing)
                val region = plan.region
                val crop = full.forRegion(WallpaperImageGeometry(source, region))
                for (x in listOf(maxOf(0.0, full.left), viewport.width / 2.0, minOf(viewport.width.toDouble(), full.left + full.width))) {
                    val sourceX = (x - full.left) * source.width / full.width
                    val cachedSourceX = region.left + (x - crop.left) * region.width / crop.width
                    assertEquals(sourceX, cachedSourceX, 0.001)
                    assertTrue(sourceX in (region.left - 0.001)..(region.right + 0.001))
                }
                for (y in listOf(maxOf(0.0, full.top), viewport.height / 2.0, minOf(viewport.height.toDouble(), full.top + full.height))) {
                    val sourceY = (y - full.top) * source.height / full.height
                    val cachedSourceY = region.top + (y - crop.top) * region.height / crop.height
                    assertEquals(sourceY, cachedSourceY, 0.001)
                    assertTrue(sourceY in (region.top - 0.001)..(region.bottom + 0.001))
                }
            }
        }
    }

    @Test
    fun `fill zoom keeps the previous centroid pixel under the moving fingers`() {
        val source = IntSize(3000, 2000)
        val viewport = IntSize(400, 200)
        val framing = WallpaperFraming()
        val centroid = Offset(180f, 75f)
        val pan = Offset(10f, 5f)
        val result = transformWallpaperFraming(source, viewport, WallpaperMode.FILL, framing, centroid, pan, 2f)
        val bounds = wallpaperBounds(source, viewport, WallpaperMode.FILL, result)

        assertEquals(2f, result.scale, 0f)
        assertEquals(centroid.x / viewport.width.toDouble(), (190 - bounds.left) / bounds.width, 0.00001)
        assertEquals(centroid.y / viewport.height.toDouble(), (80 - bounds.top) / bounds.height, 0.00001)
    }

    @Test
    fun `gestures clamp scale and offset while preserving saved position on fitting axes`() {
        val source = IntSize(400, 200)
        val viewport = IntSize(400, 200)
        val framing = WallpaperFraming(2.5f, 0.5f, 0.3f)
        val zoomIn = transformWallpaperFraming(source, viewport, WallpaperMode.FILL, framing, Offset.Zero, Offset(4000f, 0f), 4f)
        val zoomOut = transformWallpaperFraming(source, viewport, WallpaperMode.FILL, zoomIn, Offset.Zero, Offset(-4000f, 0f), 0.01f)

        assertEquals(WallpaperFraming(2.5f, 0f, 0.3f), zoomIn)
        assertEquals(WallpaperFraming(0.5f, 0f, 0.3f), zoomOut)
        assertEquals(WallpaperBounds(100.0, 50.0, 200.0, 100.0), wallpaperBounds(source, viewport, WallpaperMode.FILL, zoomOut))
        assertEquals(WallpaperFraming(1f, 0.5f, 1f), WallpaperFraming(Float.NaN, Float.POSITIVE_INFINITY, 5f).normalizedForWallpaper())
    }

    @Test
    fun `off center crop maps to original pixels for each EXIF direction`() {
        val raw = IntSize(13, 11)
        val region = IntRect(1, 3, 6, 9)
        val expected = mapOf(
            ExifInterface.ORIENTATION_NORMAL to IntRect(1, 3, 6, 9),
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL to IntRect(7, 3, 12, 9),
            ExifInterface.ORIENTATION_ROTATE_180 to IntRect(7, 2, 12, 8),
            ExifInterface.ORIENTATION_FLIP_VERTICAL to IntRect(1, 2, 6, 8),
            ExifInterface.ORIENTATION_TRANSPOSE to IntRect(3, 1, 9, 6),
            ExifInterface.ORIENTATION_ROTATE_90 to IntRect(3, 5, 9, 10),
            ExifInterface.ORIENTATION_TRANSVERSE to IntRect(4, 5, 10, 10),
            ExifInterface.ORIENTATION_ROTATE_270 to IntRect(4, 1, 10, 6),
        )
        for ((orientation, rawRegion) in expected) {
            assertEquals("EXIF $orientation", rawRegion, wallpaperRawRegion(region, raw, orientation))
        }
    }

    @Test
    fun `region decode distinguishes explicit normal from missing and invalid orientation`() {
        val directions = ExifInterface.ORIENTATION_NORMAL..ExifInterface.ORIENTATION_ROTATE_270
        for (direction in directions) {
            assertEquals(direction, wallpaperExifOrientationOrNull { direction })
        }
        assertNull(wallpaperExifOrientationOrNull { ExifInterface.ORIENTATION_UNDEFINED })
        assertNull(wallpaperExifOrientationOrNull { -1 })
        assertNull(wallpaperExifOrientationOrNull { 9 })
    }

    @Test
    fun `EXIF read and corrupt chunk failures both select the whole image path`() {
        assertNull(wallpaperExifOrientationOrNull { throw IOException() })
        assertNull(wallpaperExifOrientationOrNull { throw NegativeArraySizeException() })
    }

    @Test
    fun `complete file check rejects pipes and asset slices before reading orientation`() {
        val unknown = AssetFileDescriptor.UNKNOWN_LENGTH
        assertTrue(isCompleteWallpaperFile(statSize = 9000L, startOffset = 0L, declaredLength = 9000L))
        assertTrue(isCompleteWallpaperFile(statSize = 9000L, startOffset = 0L, declaredLength = unknown))
        assertFalse(isCompleteWallpaperFile(statSize = unknown, startOffset = 0L, declaredLength = 9000L))
        assertFalse(isCompleteWallpaperFile(statSize = 0L, startOffset = 0L, declaredLength = unknown))
        assertFalse(isCompleteWallpaperFile(statSize = 9000L, startOffset = 40L, declaredLength = 8960L))
        assertFalse(isCompleteWallpaperFile(statSize = 9000L, startOffset = 0L, declaredLength = 8960L))
    }

    @Test
    fun `whole image fallback stays bounded at extreme aspect ratios and either orientation`() {
        val viewport = IntSize(1440, 3200)
        for (source in listOf(IntSize(80001, 3), IntSize(3, 80001), IntSize(20000, 20000))) {
            val edge = wallpaperFallbackDecodeEdge(source, viewport)
            val sample = Integer.highestOneBit(maxOf(source.width, source.height) / edge)
            val width = (source.width - 1) / sample + 1
            val height = (source.height - 1) / sample + 1
            assertTrue(maxOf(width, height) <= MAX_CROP_DECODE_EDGE)
            assertTrue(width.toLong() * height <= 8 * 1024 * 1024)
            val target = wallpaperDecodeSize(source, viewport)
            assertTrue(target.width.toLong() * target.height <= 5 * 1024 * 1024)
        }
        assertEquals(IntSize(9, 13), wallpaperFallbackSourceSize(IntSize(13, 9), IntSize(7, 10)))
    }
}
