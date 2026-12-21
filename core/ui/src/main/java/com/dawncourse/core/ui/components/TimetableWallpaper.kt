package com.dawncourse.core.ui.components

import android.graphics.Bitmap
import android.graphics.Canvas as BitmapCanvas
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Precision
import coil.size.Scale
import com.dawncourse.core.domain.model.AppSettings
import com.dawncourse.core.domain.model.WallpaperFraming
import com.dawncourse.core.domain.model.WallpaperMode
import com.dawncourse.core.domain.model.WallpaperTextMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlin.math.abs

private const val DRAWABLE_RASTER_EDGE = 480
private const val CONTRAST_SAMPLE_EDGE = 64
// 取景使用固定的整图解码目标，预览重排和手势只改变绘制几何。
private val framingDecodeViewport = IntSize(1600, 1600)

/** 当前 URI 在已测量视口里的壁纸可用性。 */
enum class WallpaperPreviewState {
    /** 等待视口尺寸或解码结果。 */
    LOADING,
    /** 当前视口已经有可用位图。 */
    READY,
    /** 当前 URI 无效或未能解码出可用位图。 */
    UNAVAILABLE,
}

/** 只有已完成的请求才有结果，空位图表示本次请求失败。 */
private data class WallpaperDecodeOutcome(val bitmap: Bitmap?)

internal fun wallpaperPreviewState(
    hasValidUri: Boolean,
    viewport: IntSize,
    hasDecodedBitmap: Boolean?,
): WallpaperPreviewState = when {
    !hasValidUri -> WallpaperPreviewState.UNAVAILABLE
    viewport.width <= 0 || viewport.height <= 0 || hasDecodedBitmap == null -> WallpaperPreviewState.LOADING
    hasDecodedBitmap -> WallpaperPreviewState.READY
    else -> WallpaperPreviewState.UNAVAILABLE
}

/**
 * 在调用者给定的区域绘制课表壁纸及黑色遮罩。适用于实时课表、启动占位和设置预览。
 *
 * 解码失败或壁纸为空时绘制主题底色。回调在组合协程中执行，图片或参数变更时会取消旧计算。
 *
 * @param modifier 背景占用的区域，位于 Box 中时可用 `matchParentSize()`。
 * @param onContentColorChanged 接收正常显示时的选定前景色，无图或编辑取景时使用主题前景色。
 * @param onFramingChange 非空时进入取景模式，在本控件内接收拖动及缩放后的草稿，由调用方决定何时保存。
 * @param onPreviewStateChanged 接收当前 URI 和实测视口的加载状态，切换视口时会重新报告可用性。
 */
@Composable
fun TimetableWallpaper(
    settings: AppSettings,
    modifier: Modifier = Modifier,
    onContentColorChanged: (Color) -> Unit = {},
    onFramingChange: ((WallpaperFraming) -> Unit)? = null,
    onPreviewStateChanged: ((WallpaperPreviewState) -> Unit)? = null,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val background = MaterialTheme.colorScheme.background
    val defaultForeground = MaterialTheme.colorScheme.onSurface
    val reportColor by rememberUpdatedState(onContentColorChanged)
    val uri = remember(settings.wallpaperUri) {
        settings.wallpaperUri?.takeIf { it.isNotBlank() }?.let(Uri::parse)?.takeIf {
            // 壁纸选择器提供本地 URI；保留旧的绝对路径形式，禁止恢复的数据触发网络请求。
            it.scheme in listOf("content", "file", "android.resource") ||
                (it.scheme == null && it.path?.startsWith("/") == true)
        }
    }
    var measuredViewport by remember { mutableStateOf(IntSize.Zero) }
    val viewport = measuredViewport
    val hasViewport = viewport.width > 0 && viewport.height > 0
    val mode = settings.wallpaperMode
    val editing = onFramingChange != null
    val framing = settings.wallpaperFraming.normalizedForWallpaper()
    val decodeViewport = if (editing) framingDecodeViewport else viewport
    val regionFraming = if (!editing && mode == WallpaperMode.CROP) framing.copy(scale = 1f) else null
    var outcome by remember(context, uri, decodeViewport, regionFraming, editing) {
        mutableStateOf<WallpaperDecodeOutcome?>(null)
    }
    LaunchedEffect(context, uri, decodeViewport, regionFraming, editing) {
        if (uri != null && decodeViewport.width > 0 && decodeViewport.height > 0) {
            val decodeSize = decodeViewport.limitWallpaperEdge(MAX_CROP_DECODE_EDGE)
            val request = ImageRequest.Builder(context)
                .data(uri)
                // 解码目标由专用工厂确定。FIT 的最小请求允许 Coil 复用按相同取景参数解码的窄图。
                .size(1)
                .scale(Scale.FIT)
                .precision(Precision.INEXACT)
                .allowHardware(false)
                .networkCachePolicy(CachePolicy.DISABLED)
                // 位置改变会选取新的原图区域，同一位置的所有尺度复用最小尺度区域。
                .setParameter("dawncourse.wallpaper.viewport", decodeViewport)
                .setParameter("dawncourse.wallpaper.editing", editing)
                .setParameter("dawncourse.wallpaper.region", regionFraming)
                .decoderFactory(WallpaperBitmapDecoder.Factory(uri, decodeViewport, regionFraming))
                .build()
            val drawable = (context.imageLoader.execute(request) as? SuccessResult)?.drawable
            currentCoroutineContext().ensureActive()
            val bitmap = when (drawable) {
                null -> null
                is BitmapDrawable -> drawable.bitmap
                else -> {
                    // 非位图 drawable 由当前请求持有，在主线程将其光栅化一次。
                    val size = IntSize(drawable.intrinsicWidth, drawable.intrinsicHeight)
                    val target = if (size.width > 0 && size.height > 0) {
                        size.limitWallpaperEdge(DRAWABLE_RASTER_EDGE)
                    } else decodeSize.limitWallpaperEdge(DRAWABLE_RASTER_EDGE)
                    try {
                        drawable.toBitmap(target.width, target.height, Bitmap.Config.ARGB_8888)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: RuntimeException) {
                        null
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            outcome = WallpaperDecodeOutcome(bitmap?.takeUnless { it.isRecycled })
        }
    }
    if (onPreviewStateChanged != null) {
        val reportPreviewState by rememberUpdatedState(onPreviewStateChanged)
        LaunchedEffect(context, settings.wallpaperUri, viewport, regionFraming, editing) {
            if (viewport != measuredViewport) return@LaunchedEffect
            reportPreviewState(wallpaperPreviewState(uri != null, viewport, null))
            if (uri != null && hasViewport) {
                // 编辑器跨视口复用整图。每个实测视口仍先刷新加载状态，再报告本次可用性。
                val state = snapshotFlow {
                    wallpaperPreviewState(true, viewport, outcome?.let { it.bitmap != null })
                }.first { it != WallpaperPreviewState.LOADING }
                currentCoroutineContext().ensureActive()
                if (viewport == measuredViewport) reportPreviewState(state)
            }
        }
    }

    val source = outcome?.bitmap
    if (source == null || !hasViewport) {
        LaunchedEffect(uri, defaultForeground) { reportColor(defaultForeground) }
        Box(modifier.onSizeChanged { measuredViewport = it }.background(background))
        return
    }

    val image = remember(source) { source.wallpaperGeometry() }
    val imageBounds = remember(image, viewport, mode, framing) {
        wallpaperBounds(image.source, viewport, mode, framing).forRegion(image).toRect()
    }
    val bitmapPaint = remember { wallpaperPaint(1f) }
    if (onFramingChange != null) {
        LaunchedEffect(defaultForeground) { reportColor(defaultForeground) }
        Box(modifier.onSizeChanged { measuredViewport = it }.clipToBounds().background(background)) {
            WallpaperFramingCanvas(
                source, image.source, viewport, mode, framing, imageBounds, bitmapPaint, onFramingChange,
                Modifier.matchParentSize(),
            )
        }
        return
    }

    val brightness = settings.backgroundBrightness.coerceIn(0f, AppSettings.MAX_BACKGROUND_BRIGHTNESS)
    val radius = with(density) { settings.backgroundBlur.coerceIn(0f, 100f).dp.toPx() }
    val radiusX = settings.wallpaperBlurEffect.horizontalRadius(radius)
    val radiusY = settings.wallpaperBlurEffect.verticalRadius(radius)
    val mask = Color.Black.copy(alpha = settings.transparency.coerceIn(0f, 1f))
    val hardwareBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && LocalView.current.isHardwareAccelerated
    val paint = remember(brightness) { wallpaperPaint(brightness) }
    val viewportBounds = remember(viewport) { viewport.toRect() }
    val softwareSample = remember(viewport, hardwareBlur, radiusX, radiusY) {
        if (hardwareBlur) null else wallpaperSoftwareBlurSample(viewport, radiusX, radiusY)
    }
    val frame = if (softwareSample != null) {
        var softwareFrame by remember(source, viewport, imageBounds, settings.wallpaperBlurEffect) {
            mutableStateOf<Bitmap?>(null)
        }
        LaunchedEffect(source, viewport, imageBounds, brightness, softwareSample) {
            // 滑块更新期间保留上次完成的帧，取消过期计算，避免每次调节闪回原图。
            softwareFrame = renderWallpaperSample(
                source, viewport, imageBounds, brightness, softwareSample,
            )
        }
        softwareFrame
    } else null
    val effect = remember(hardwareBlur, radiusX, radiusY) {
        if (hardwareBlur && radius > 0f) BlurEffect(radiusX, radiusY, TileMode.Clamp) else null
    }
    val explicitForeground = when (settings.wallpaperTextMode) {
        WallpaperTextMode.AUTO -> null
        WallpaperTextMode.WHITE -> Color.White
        WallpaperTextMode.BLACK -> Color.Black
    }
    if (explicitForeground != null) {
        LaunchedEffect(explicitForeground) { reportColor(explicitForeground) }
    } else {
        LaunchedEffect(source, viewport, imageBounds, brightness, radiusX, radiusY, hardwareBlur, frame, mask, background) {
            val sampleSize = viewport.limitWallpaperEdge(CONTRAST_SAMPLE_EDGE)
            val sample = if (frame != null) {
                renderWallpaperSample(
                    frame, viewport, viewportBounds, 1f, WallpaperBlurSample(sampleSize, 0, 0),
                )
            } else {
                renderWallpaperSample(
                    source, viewport, imageBounds, brightness,
                    wallpaperBlurSample(
                        viewport, sampleSize, if (hardwareBlur) radiusX else 0f, if (hardwareBlur) radiusY else 0f,
                    ),
                )
            }
            try {
                val foreground = withContext(Dispatchers.Default) {
                    recommendWallpaperForeground(sample, background, mask)
                }
                reportColor(foreground)
            } finally {
                sample.recycle()
            }
        }
    }

    Box(modifier.onSizeChanged { measuredViewport = it }.clipToBounds().background(background)) {
        Canvas(
            Modifier.matchParentSize().then(
                if (effect != null) Modifier.graphicsLayer { renderEffect = effect } else Modifier,
            ),
        ) {
            drawIntoCanvas { canvas ->
                if (frame != null) {
                    canvas.nativeCanvas.drawBitmap(frame, null, viewportBounds, bitmapPaint)
                } else {
                    canvas.nativeCanvas.drawBitmap(source, null, imageBounds, paint)
                }
            }
        }
        // 先对图片调亮并模糊，再独立叠遮罩。留白及透明区域由下方主题底色补足。
        if (mask.alpha > 0f) Box(Modifier.matchParentSize().background(mask))
    }
}

/** 已加载的编辑器画布在超过触摸阈值后接管手势，同一手势连续使用事件级草稿。 */
@Composable
private fun WallpaperFramingCanvas(
    bitmap: Bitmap,
    source: IntSize,
    viewport: IntSize,
    mode: WallpaperMode,
    framing: WallpaperFraming,
    bounds: RectF,
    paint: Paint,
    onFramingChange: (WallpaperFraming) -> Unit,
    modifier: Modifier,
) {
    val latestFraming by rememberUpdatedState(framing)
    val updateFraming by rememberUpdatedState(onFramingChange)
    Canvas(modifier.pointerInput(bitmap, source, viewport, mode) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            var draft = latestFraming
            var accumulatedPan = Offset.Zero
            var accumulatedZoom = 1f
            var passedSlop = false
            do {
                val event = awaitPointerEvent()
                if (event.changes.any { it.isConsumed }) break
                val pan = event.calculatePan()
                val zoom = event.calculateZoom()
                if (!passedSlop) {
                    accumulatedPan += pan
                    accumulatedZoom *= zoom
                    val zoomMotion = abs(1f - accumulatedZoom) * event.calculateCentroidSize(useCurrent = false)
                    passedSlop = accumulatedPan.getDistance() > viewConfiguration.touchSlop ||
                        zoomMotion > viewConfiguration.touchSlop
                }
                if (passedSlop) {
                    if (pan != Offset.Zero || zoom != 1f) {
                        val centroid = event.calculateCentroid(useCurrent = false)
                        val next = transformWallpaperFraming(source, viewport, mode, draft, centroid, pan, zoom)
                        // 同一帧可能收到多个事件，继续使用上一次手势结果，不等待重组。
                        if (next != draft) {
                            draft = next
                            updateFraming(draft)
                        }
                    }
                    event.changes.forEach { change ->
                        if (change.position != change.previousPosition) change.consume()
                    }
                }
            } while (event.changes.any { it.pressed })
        }
    }) {
        drawIntoCanvas { it.nativeCanvas.drawBitmap(bitmap, null, bounds, paint) }
    }
}

private fun WallpaperBounds.toRect(): RectF = RectF(left.toFloat(), top.toFloat(), (left + width).toFloat(), (top + height).toFloat())

/** 在给定的采样画布上绘制可见区域，并按各轴采样比例执行兼容模糊。 */
private suspend fun renderWallpaperSample(
    source: Bitmap,
    viewport: IntSize,
    bounds: RectF,
    brightness: Float,
    sample: WallpaperBlurSample,
): Bitmap = withContext(Dispatchers.Default) {
    val (size, radiusX, radiusY) = sample
    val factorX = size.width.toFloat() / viewport.width
    val factorY = size.height.toFloat() / viewport.height
    val target = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
    BitmapCanvas(target).apply {
        scale(factorX, factorY)
        drawBitmap(source, null, bounds, wallpaperPaint(brightness))
    }
    if (radiusX > 0 || radiusY > 0) {
        val pixels = IntArray(size.width * size.height)
        target.getPixels(pixels, 0, size.width, 0, 0, size.width, size.height)
        blurWallpaperPixels(pixels, size.width, size.height, radiusX, radiusY) { ensureActive() }
        ensureActive()
        target.setPixels(pixels, 0, size.width, 0, 0, size.width, size.height)
    }
    target
}

private fun wallpaperPaint(brightness: Float): Paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
    if (brightness != 1f) {
        // 平台矩阵逐通道截顶并保留 alpha，零亮度的半透明像素仍能透出主题底色。
        colorFilter = ColorMatrixColorFilter(floatArrayOf(
            brightness, 0f, 0f, 0f, 0f,
            0f, brightness, 0f, 0f, 0f,
            0f, 0f, brightness, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        ))
    }
}

private fun IntSize.toRect(): RectF = RectF(0f, 0f, width.toFloat(), height.toFloat())

/** 按最终合成后的相对亮度选择对比更高的前景色。 */
private fun recommendWallpaperForeground(sample: Bitmap, background: Color, mask: Color): Color {
    val pixels = IntArray(sample.width * sample.height)
    sample.getPixels(pixels, 0, sample.width, 0, 0, sample.width, sample.height)
    val luminance = pixels.sumOf { pixel ->
        mask.compositeOver(Color(pixel).compositeOver(background)).luminance().toDouble()
    } / pixels.size
    // 黑白文字与同一底色的 WCAG 对比度相等时，相对亮度约为 0.179。
    return if (luminance >= 0.179) Color.Black else Color.White
}
