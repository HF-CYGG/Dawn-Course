package com.dawncourse.core.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.WallpaperFraming
import com.dawncourse.core.domain.model.WallpaperMode

/** 用定向后完整图片的像素坐标描述位图覆盖的区域，采样尺寸不影响取景。 */
internal data class WallpaperImageGeometry(
    val source: IntSize,
    val region: IntRect = IntRect(0, 0, source.width, source.height),
)

/** 保留双精度直到绘制或手势回传，避免区域取整反过来改变铺放比例。 */
internal data class WallpaperBounds(val left: Double, val top: Double, val width: Double, val height: Double) {
    fun forRegion(image: WallpaperImageGeometry): WallpaperBounds {
        val (source, region) = image
        if (region.width == source.width && region.height == source.height) return this
        val factorX = width / source.width
        val factorY = height / source.height
        return WallpaperBounds(
            left + region.left * factorX,
            top + region.top * factorY,
            region.width * factorX,
            region.height * factorY,
        )
    }
}

internal fun WallpaperFraming.normalizedForWallpaper(): WallpaperFraming = WallpaperFraming(
    scale.takeIf(Float::isFinite)?.coerceIn(AppSettings.MIN_WALLPAPER_SCALE, AppSettings.MAX_WALLPAPER_SCALE) ?: 1f,
    positionX.takeIf(Float::isFinite)?.coerceIn(0f, 1f) ?: 0.5f,
    positionY.takeIf(Float::isFinite)?.coerceIn(0f, 1f) ?: 0.5f,
)

/** 只在图像超出视口的轴使用保存的位置，留白轴始终居中。 */
internal fun wallpaperBounds(
    source: IntSize,
    viewport: IntSize,
    mode: WallpaperMode,
    framing: WallpaperFraming,
): WallpaperBounds {
    val cover = maxOf(viewport.width.toDouble() / source.width, viewport.height.toDouble() / source.height)
    val width = (if (mode == WallpaperMode.CROP) source.width * cover else viewport.width.toDouble()) * framing.scale
    val height = (if (mode == WallpaperMode.CROP) source.height * cover else viewport.height.toDouble()) * framing.scale
    return WallpaperBounds(
        wallpaperAxisStart(viewport.width - width, framing.positionX),
        wallpaperAxisStart(viewport.height - height, framing.positionY),
        width,
        height,
    )
}

private fun wallpaperAxisStart(availableSpace: Double, position: Float): Double =
    availableSpace * if (availableSpace < 0) position.toDouble() else 0.5

/** 尽量保持捏合前手指中心下的像素随手指移动，铺放边界优先于手势锚点。 */
internal fun transformWallpaperFraming(
    source: IntSize,
    viewport: IntSize,
    mode: WallpaperMode,
    framing: WallpaperFraming,
    centroid: Offset,
    pan: Offset,
    zoom: Float,
): WallpaperFraming {
    val scale = (framing.scale * zoom).coerceIn(AppSettings.MIN_WALLPAPER_SCALE, AppSettings.MAX_WALLPAPER_SCALE)
    val appliedZoom = scale.toDouble() / framing.scale
    val oldBounds = wallpaperBounds(source, viewport, mode, framing)
    val left = centroid.x + pan.x - (centroid.x - oldBounds.left) * appliedZoom
    val top = centroid.y + pan.y - (centroid.y - oldBounds.top) * appliedZoom
    return WallpaperFraming(
        scale,
        wallpaperAxisPosition(left, oldBounds.width * appliedZoom - viewport.width, framing.positionX),
        wallpaperAxisPosition(top, oldBounds.height * appliedZoom - viewport.height, framing.positionY),
    )
}

private fun wallpaperAxisPosition(start: Double, overflow: Double, previous: Float): Float =
    if (overflow > 0.00001) (-start / overflow).coerceIn(0.0, 1.0).toFloat() else previous
