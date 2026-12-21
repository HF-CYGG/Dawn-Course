package com.dawncourse.core.ui.components

import androidx.compose.ui.unit.IntSize
import com.dawncourse.core.domain.model.WallpaperBlurEffect
import kotlin.math.roundToInt

private const val SOFTWARE_BLUR_EDGE = 480
private const val SOFTWARE_BLUR_PIXEL_BUDGET = SOFTWARE_BLUR_EDGE * SOFTWARE_BLUR_EDGE
private const val MAX_SOFTWARE_FRAME_EDGE = 4096

/** 指定采样画布及其像素半径。显示帧按两轴各自的比例还原到可见窗口。 */
internal data class WallpaperBlurSample(val size: IntSize, val radiusX: Int, val radiusY: Int)

/** 为已有尺寸的视口安排采样，单轴模糊时让未滤轴保持逐像素绘制。 */
internal fun wallpaperSoftwareBlurSample(viewport: IntSize, radiusX: Float, radiusY: Float): WallpaperBlurSample? {
    if (radiusX == 0f && radiusY == 0f) return null
    val size = when {
        radiusY == 0f -> {
            if (viewport.height > MAX_SOFTWARE_FRAME_EDGE) return null
            val width = minOf(viewport.width, MAX_SOFTWARE_FRAME_EDGE, SOFTWARE_BLUR_PIXEL_BUDGET / viewport.height)
            IntSize(width, viewport.height)
        }
        radiusX == 0f -> {
            if (viewport.width > MAX_SOFTWARE_FRAME_EDGE) return null
            val height = minOf(viewport.height, MAX_SOFTWARE_FRAME_EDGE, SOFTWARE_BLUR_PIXEL_BUDGET / viewport.width)
            IntSize(viewport.width, height)
        }
        else -> viewport.limitWallpaperEdge(SOFTWARE_BLUR_EDGE)
    }
    val sample = wallpaperBlurSample(viewport, size, radiusX, radiusY)
    // 小半径无需支付缩采样成本，也不能把未卷积的低清帧替换到画面里。
    return sample.takeUnless { it.radiusX == 0 && it.radiusY == 0 }
}

internal fun wallpaperBlurSample(viewport: IntSize, size: IntSize, radiusX: Float, radiusY: Float): WallpaperBlurSample =
    WallpaperBlurSample(
        size = size,
        radiusX = (radiusX * size.width / viewport.width).roundToInt(),
        radiusY = (radiusY * size.height / viewport.height).roundToInt(),
    )

internal fun IntSize.limitWallpaperEdge(edge: Int): IntSize {
    val ratio = minOf(1f, edge.toFloat() / maxOf(width, height, 1))
    return IntSize((width * ratio).roundToInt().coerceAtLeast(1), (height * ratio).roundToInt().coerceAtLeast(1))
}

/** 两轴半径共用同一规则，零半径的轴保持原样。 */
internal fun WallpaperBlurEffect.horizontalRadius(radius: Float): Float =
    if (this == WallpaperBlurEffect.VERTICAL) 0f else radius

internal fun WallpaperBlurEffect.verticalRadius(radius: Float): Float =
    if (this == WallpaperBlurEffect.HORIZONTAL) 0f else radius

/**
 * 用三轮分离式方框卷积近似高斯，边缘重复采样。输入和输出均为普通 ARGB。
 *
 * @param checkCancellation 每条扫描线调用一次，便于滑动滑块或更换图片时及时中止。
 */
internal fun blurWallpaperPixels(
    pixels: IntArray,
    width: Int,
    height: Int,
    radiusX: Int,
    radiusY: Int,
    checkCancellation: () -> Unit,
) {
    if (radiusX == 0 && radiusY == 0) return
    // 以预乘色值卷积，透明像素的隐藏 RGB 不会污染柔焦边缘。
    for (index in pixels.indices) {
        val pixel = pixels[index]
        val alpha = pixel ushr 24
        pixels[index] = argb(
            alpha,
            (pixel.red * alpha + 127) / 255,
            (pixel.green * alpha + 127) / 255,
            (pixel.blue * alpha + 127) / 255,
        )
    }

    val scratch = IntArray(pixels.size)
    var source = pixels
    var destination = scratch
    repeat(3) {
        if (radiusX > 0) {
            boxBlurLines(source, destination, width, height, 1, width, radiusX, checkCancellation)
            val previousSource = source
            source = destination
            destination = previousSource
        }
        if (radiusY > 0) {
            boxBlurLines(source, destination, height, width, width, 1, radiusY, checkCancellation)
            val previousSource = source
            source = destination
            destination = previousSource
        }
    }

    for (index in source.indices) {
        val pixel = source[index]
        val alpha = pixel ushr 24
        pixels[index] = if (alpha == 0) 0 else argb(
            alpha,
            (pixel.red * 255 + alpha / 2) / alpha,
            (pixel.green * 255 + alpha / 2) / alpha,
            (pixel.blue * 255 + alpha / 2) / alpha,
        )
    }
}

/** 以滑动窗口累加，像素处理成本不随模糊半径线性增长。 */
private fun boxBlurLines(
    source: IntArray,
    destination: IntArray,
    lineLength: Int,
    lineCount: Int,
    pixelStride: Int,
    lineStride: Int,
    radius: Int,
    checkCancellation: () -> Unit,
) {
    val last = lineLength - 1
    val diameter = 2 * radius + 1
    for (line in 0 until lineCount) {
        checkCancellation()
        val start = line * lineStride
        var alpha = 0
        var red = 0
        var green = 0
        var blue = 0
        for (offset in -radius..radius) {
            val pixel = source[start + offset.coerceIn(0, last) * pixelStride]
            alpha += pixel ushr 24
            red += pixel.red
            green += pixel.green
            blue += pixel.blue
        }
        for (position in 0..last) {
            destination[start + position * pixelStride] = argb(
                (alpha + radius) / diameter,
                (red + radius) / diameter,
                (green + radius) / diameter,
                (blue + radius) / diameter,
            )
            val leaving = source[start + (position - radius).coerceAtLeast(0) * pixelStride]
            val entering = source[start + (position + radius + 1).coerceAtMost(last) * pixelStride]
            alpha += (entering ushr 24) - (leaving ushr 24)
            red += entering.red - leaving.red
            green += entering.green - leaving.green
            blue += entering.blue - leaving.blue
        }
    }
}

private val Int.red: Int get() = (this ushr 16) and 0xff
private val Int.green: Int get() = (this ushr 8) and 0xff
private val Int.blue: Int get() = this and 0xff

private fun argb(alpha: Int, red: Int, green: Int, blue: Int): Int =
    (alpha shl 24) or (red shl 16) or (green shl 8) or blue
