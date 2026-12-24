package com.dawncourse.core.ui.components

import android.content.res.AssetFileDescriptor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import coil.ImageLoader
import coil.decode.BitmapFactoryDecoder
import coil.decode.DecodeResult
import coil.decode.Decoder
import coil.decode.ImageSource
import coil.fetch.SourceResult
import coil.request.Options
import coil.size.Scale
import coil.size.Size
import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.WallpaperFraming
import com.dawncourse.core.domain.model.WallpaperMode
import java.io.File
import java.io.FileDescriptor
import java.io.IOException
import java.util.Collections
import java.util.WeakHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

internal const val MAX_CROP_DECODE_EDGE = 4096
private const val MAX_CROP_DECODE_PIXELS = 5 * 1024 * 1024
// 柔化二次幂采样的清晰度台阶。中间帧单独设上限，缩回输出尺寸后立即释放。
private const val MAX_REGION_INTERMEDIATE_PIXELS = 8 * 1024 * 1024
private val wallpaperDecodePermit = Semaphore(1)
// Coil 命中缓存时会包装同一 Bitmap 为新的 Drawable。几何随位图存活，不额外持有解码内存。
private val wallpaperImageGeometries = Collections.synchronizedMap(WeakHashMap<Bitmap, WallpaperImageGeometry>())

internal fun Bitmap.wallpaperGeometry(): WallpaperImageGeometry =
    wallpaperImageGeometries[this] ?: WallpaperImageGeometry(IntSize(width, height))

/** 保留 CROP 在最小缩放下仍可见的原图区域，并按像素预算给出解码目标。 */
internal data class WallpaperCropDecodePlan(val region: IntRect, val targetSize: IntSize)

internal fun wallpaperCropDecodePlan(
    source: IntSize,
    viewport: IntSize,
    framing: WallpaperFraming = WallpaperFraming(),
): WallpaperCropDecodePlan {
    // 对齐分数固定时，尺度增大只会收缩原图上的可见区。向外取整保留最小尺度的边界像素。
    val bounds = wallpaperBounds(source, viewport, WallpaperMode.CROP, framing.copy(scale = AppSettings.MIN_WALLPAPER_SCALE))
    val factorX = source.width / bounds.width
    val factorY = source.height / bounds.height
    val left = floor(-bounds.left * factorX).toInt().coerceIn(0, source.width - 1)
    val top = floor(-bounds.top * factorY).toInt().coerceIn(0, source.height - 1)
    val right = ceil((viewport.width - bounds.left) * factorX).toInt().coerceIn(left + 1, source.width)
    val bottom = ceil((viewport.height - bounds.top) * factorY).toInt().coerceIn(top + 1, source.height)
    return WallpaperCropDecodePlan(
        region = IntRect(left, top, right, bottom),
        targetSize = wallpaperDecodeSize(source, viewport, IntSize(right - left, bottom - top)),
    )
}

/** 以任一轴所需的最大倍率预算图像细节，并约束输出单边和总像素数。 */
internal fun wallpaperDecodeSize(source: IntSize, viewport: IntSize, region: IntSize = source): IntSize {
    val cover = maxOf(viewport.width.toDouble() / source.width, viewport.height.toDouble() / source.height)
    val longest = maxOf(region.width, region.height)
    val area = region.width.toDouble() * region.height
    val scale = minOf(1.0, cover, MAX_CROP_DECODE_EDGE.toDouble() / longest, sqrt(MAX_CROP_DECODE_PIXELS / area))
    return IntSize((region.width * scale).toInt().coerceAtLeast(1), (region.height * scale).toInt().coerceAtLeast(1))
}

/** 按方向标签将显示坐标逆映射到原始像素边界，区域右边和下边均为开区间。 */
internal fun wallpaperRawRegion(region: IntRect, raw: IntSize, orientation: Int): IntRect = with(region) {
    when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> IntRect(raw.width - right, top, raw.width - left, bottom)
        ExifInterface.ORIENTATION_ROTATE_180 -> IntRect(raw.width - right, raw.height - bottom, raw.width - left, raw.height - top)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> IntRect(left, raw.height - bottom, right, raw.height - top)
        ExifInterface.ORIENTATION_TRANSPOSE -> IntRect(top, left, bottom, right)
        ExifInterface.ORIENTATION_ROTATE_90 -> IntRect(top, raw.height - right, bottom, raw.height - left)
        ExifInterface.ORIENTATION_TRANSVERSE -> IntRect(raw.width - bottom, raw.height - right, raw.width - top, raw.height - left)
        ExifInterface.ORIENTATION_ROTATE_270 -> IntRect(raw.width - bottom, left, raw.width - top, right)
        else -> this
    }
}

private fun IntSize.withWallpaperOrientation(orientation: Int): IntSize =
    if (orientation in ExifInterface.ORIENTATION_TRANSPOSE..ExifInterface.ORIENTATION_ROTATE_270) IntSize(height, width) else this

/**
 * 复用 Coil 的本地来源和缓存。CROP 在可寻址输入上解码最小缩放仍可见的区域，
 * FILL 保留整图并按最终铺放所需的像素数解码。
 */
internal class WallpaperBitmapDecoder private constructor(
    private val source: ImageSource,
    private val options: Options,
    private val uri: Uri,
    private val viewport: IntSize,
    private val regionFraming: WallpaperFraming?,
) : Decoder {
    override suspend fun decode(): DecodeResult? = wallpaperDecodePermit.withPermit {
        val bounds = runInterruptible(Dispatchers.IO) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            source.source().peek().inputStream().use { BitmapFactory.decodeStream(it, null, bounds) }
            bounds
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withPermit null

        val rawSize = IntSize(bounds.outWidth, bounds.outHeight)
        val direct = when (val mimeType = bounds.outMimeType) {
            "image/jpeg", "image/png", "image/webp" -> runInterruptible(Dispatchers.IO) {
                decodeFromCompleteFile(rawSize, mimeType)
            }
            // 容器格式可能已由平台调整尺寸或方向，交给 Coil 的整图路径。
            else -> null
        }
        direct ?: decodeWholeFallback(rawSize)
    }

    private fun decodeFromCompleteFile(rawSize: IntSize, mimeType: String): DecodeResult? {
        val localUri = if (uri.scheme == null) Uri.fromFile(File(uri.path ?: return null)) else uri
        return try {
            // 单独持有描述符。直接路径提前退出时，Coil 的备选流仍保留在起始处。
            options.context.contentResolver.openAssetFileDescriptor(localUri, "r")?.use { asset ->
                val descriptor = asset.parcelFileDescriptor
                val completeFile = isCompleteWallpaperFile(descriptor.statSize, asset.startOffset, asset.declaredLength)
                if (!completeFile) return@use null
                val fd = descriptor.fileDescriptor
                Os.lseek(fd, 0L, OsConstants.SEEK_SET)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFileDescriptor(fd, null, bounds)
                if (bounds.outWidth != rawSize.width || bounds.outHeight != rawSize.height || bounds.outMimeType != mimeType) {
                    return@use null
                }
                val orientation = readOrientation(fd) ?: return@use null
                // EXIF 的内部副本可推进同一文件偏移。区域与整图的直接解码均从文件头开始。
                Os.lseek(fd, 0L, OsConstants.SEEK_SET)
                decodeOrientedBitmap(descriptor, rawSize, orientation)
            }
        } catch (_: IOException) {
            null
        } catch (_: ErrnoException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }

    private fun decodeOrientedBitmap(
        descriptor: ParcelFileDescriptor,
        rawSize: IntSize,
        orientation: Int,
    ): DecodeResult? {
        val orientedSize = rawSize.withWallpaperOrientation(orientation)
        if (regionFraming != null) {
            val (rect, target) = wallpaperCropDecodePlan(orientedSize, viewport, regionFraming)
            if (rect.width < orientedSize.width || rect.height < orientedSize.height) {
                val rawRect = wallpaperRawRegion(rect, rawSize, orientation)
                val rawRegion = Rect(rawRect.left, rawRect.top, rawRect.right, rawRect.bottom)
                val rawTarget = target.withWallpaperOrientation(orientation)
                val bitmap = decodeWallpaperRegion(descriptor, rawSize, rawRegion, rawTarget)
                if (bitmap != null) {
                    return bitmap.fitWallpaperRegion(rawTarget).orientWallpaper(orientation)
                        .withWallpaperGeometry(WallpaperImageGeometry(orientedSize, rect))
                }
                Os.lseek(descriptor.fileDescriptor, 0L, OsConstants.SEEK_SET)
            }
        }
        val rawTarget = wallpaperDecodeSize(orientedSize, viewport).withWallpaperOrientation(orientation)
        val bitmap = BitmapFactory.decodeFileDescriptor(
            descriptor.fileDescriptor, null, wallpaperBitmapOptions(rawSize, rawTarget),
        ) ?: return null
        return bitmap.fitWallpaperRegion(rawTarget).orientWallpaper(orientation)
            .withWallpaperGeometry(WallpaperImageGeometry(orientedSize))
    }

    private suspend fun decodeWholeFallback(rawSize: IntSize): DecodeResult {
        val edge = wallpaperFallbackDecodeEdge(rawSize, viewport)
        val decoded = BitmapFactoryDecoder(source, options.copy(size = Size(edge, edge), scale = Scale.FIT)).decode()
        val bitmap = (decoded.drawable as BitmapDrawable).bitmap
        return runInterruptible(Dispatchers.IO) {
            val orientedSize = wallpaperFallbackSourceSize(rawSize, IntSize(bitmap.width, bitmap.height))
            val target = wallpaperDecodeSize(orientedSize, viewport)
            bitmap.fitWallpaperRegion(target).withWallpaperGeometry(WallpaperImageGeometry(orientedSize))
        }
    }

    private fun Bitmap.withWallpaperGeometry(geometry: WallpaperImageGeometry): DecodeResult {
        wallpaperImageGeometries[this] = geometry
        return DecodeResult(BitmapDrawable(options.context.resources, this), isSampled = true)
    }

    class Factory(
        private val uri: Uri,
        private val viewport: IntSize,
        private val regionFraming: WallpaperFraming?,
    ) : Decoder.Factory {
        override fun create(result: SourceResult, options: Options, imageLoader: ImageLoader): Decoder =
            WallpaperBitmapDecoder(result.source, options, uri, viewport, regionFraming)
    }
}

/** stat 长度可用且资源覆盖整个文件时，才允许以原始文件坐标读取方向和像素。 */
internal fun isCompleteWallpaperFile(statSize: Long, startOffset: Long, declaredLength: Long): Boolean =
    statSize > 0L && startOffset == 0L &&
        (declaredLength == AssetFileDescriptor.UNKNOWN_LENGTH || declaredLength == statSize)

/** 平台可能吞掉解析错误并填入未定义方向，只有明确的八种方向可以用于裁剪。 */
internal fun wallpaperExifOrientationOrNull(read: () -> Int): Int? = try {
    read().takeIf { it in ExifInterface.ORIENTATION_NORMAL..ExifInterface.ORIENTATION_ROTATE_270 }
} catch (_: IOException) {
    null
} catch (_: NegativeArraySizeException) {
    // 部分 SDK 会用 PNG 或 WebP 的损坏 EXIF 块长度分配数组。
    null
}

private fun readOrientation(fd: FileDescriptor): Int? = wallpaperExifOrientationOrNull {
    ExifInterface(fd).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)
}

/** 正方形请求与 EXIF 轴互换无关，Coil 的 FIT 采样只需考虑原图长边。 */
internal fun wallpaperFallbackDecodeEdge(source: IntSize, viewport: IntSize): Int {
    val target = wallpaperDecodeSize(source, viewport)
    val rotatedTarget = wallpaperDecodeSize(IntSize(source.height, source.width), viewport)
    val desiredEdge = maxOf(target.width, target.height, rotatedTarget.width, rotatedTarget.height)
    val sample = wallpaperRegionSampleSize(source, source)
    return minOf(desiredEdge, maxOf(source.width, source.height) / sample)
}

/** 整图路径只需要知道是否交换了轴。正方形采样结果沿用原始比例。 */
internal fun wallpaperFallbackSourceSize(source: IntSize, decoded: IntSize): IntSize {
    val transposed = (source.width > source.height && decoded.width < decoded.height) ||
        (source.width < source.height && decoded.width > decoded.height)
    return if (transposed) IntSize(source.height, source.width) else source
}

/** 区域解码以离散采样率落在中间帧预算内，输出在缩放后遵循原有预算。 */
internal fun wallpaperRegionSampleSize(size: IntSize, target: IntSize): Int {
    val reduction = minOf(size.width / target.width, size.height / target.height)
    var sample = Integer.highestOneBit(reduction.coerceAtLeast(1))
    while (true) {
        val sampledWidth = (size.width - 1) / sample + 1
        val sampledHeight = (size.height - 1) / sample + 1
        if (maxOf(sampledWidth, sampledHeight) <= MAX_CROP_DECODE_EDGE &&
            sampledWidth.toLong() * sampledHeight <= MAX_REGION_INTERMEDIATE_PIXELS
        ) return sample
        sample *= 2
    }
}

/** 保留已有的采样精度，输出尺寸至多等于计划尺寸。 */
internal fun wallpaperRegionOutputSize(decoded: IntSize, target: IntSize): IntSize =
    IntSize(minOf(decoded.width, target.width), minOf(decoded.height, target.height))

private fun wallpaperBitmapOptions(size: IntSize, target: IntSize): BitmapFactory.Options = BitmapFactory.Options().apply {
    inSampleSize = wallpaperRegionSampleSize(size, target)
    inPreferredConfig = Bitmap.Config.ARGB_8888
    inScaled = false
}

@Suppress("DEPRECATION") // API 26–30 使用带 isShareable 参数的构造方式。
private fun decodeWallpaperRegion(
    descriptor: ParcelFileDescriptor,
    expectedSize: IntSize,
    region: Rect,
    target: IntSize,
): Bitmap? {
    val decoder = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            BitmapRegionDecoder.newInstance(descriptor)
        } else {
            BitmapRegionDecoder.newInstance(descriptor.fileDescriptor, false)
        }
    } catch (_: IOException) {
        return null
    } ?: return null
    try {
        if (decoder.width != expectedSize.width || decoder.height != expectedSize.height) return null
        return decoder.decodeRegion(region, wallpaperBitmapOptions(IntSize(region.width(), region.height()), target))
    } finally {
        decoder.recycle()
    }
}

private fun Bitmap.fitWallpaperRegion(target: IntSize): Bitmap {
    val decoded = IntSize(width, height)
    val output = wallpaperRegionOutputSize(decoded, target)
    if (decoded == output) return this
    return try {
        Bitmap.createScaledBitmap(this, output.width, output.height, true)
    } finally {
        recycle()
    }
}

private fun Bitmap.orientWallpaper(orientation: Int): Bitmap {
    val rotation = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_180, ExifInterface.ORIENTATION_FLIP_VERTICAL -> 180f
        ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSVERSE -> 90f
        ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSPOSE -> 270f
        else -> 0f
    }
    val mirror = when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL, ExifInterface.ORIENTATION_FLIP_VERTICAL,
        ExifInterface.ORIENTATION_TRANSPOSE, ExifInterface.ORIENTATION_TRANSVERSE -> true
        else -> false
    }
    if (rotation == 0f && !mirror) return this
    val matrix = Matrix().apply {
        setRotate(rotation)
        if (mirror) preScale(-1f, 1f)
    }
    return Bitmap.createBitmap(this, 0, 0, width, height, matrix, true).also {
        if (it !== this) recycle()
    }
}
