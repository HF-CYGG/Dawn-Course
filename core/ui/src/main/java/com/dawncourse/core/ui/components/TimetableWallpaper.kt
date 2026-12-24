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
import androidx.compose.runtime.State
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
import com.dawncourse.core.domain.model.AppThemeMode
import com.dawncourse.core.domain.model.WallpaperBlurEffect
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
 * 课表背景同一帧的图片和前景色。由 [rememberTimetableWallpaperFrame] 准备，
 * 通过 [DrawTimetableWallpaper] 绘制。只在各自的窗口视口内复用。
 */
class TimetableWallpaperFrame internal constructor(
    internal val appearance: WallpaperAppearance,
    internal val viewport: IntSize,
    /** 当前视口可绘制完整壁纸或确定的主题回退时为 true。 */
    val ready: Boolean,
    /** 普通课表使用的字色，取色更新时可沿用上轮推荐，空值时由调用方使用主题字色。 */
    val foreground: Color?,
    internal val image: WallpaperImageLayer? = null,
    /** 已完成当前图像和前景准备时使用的字色，空值要求调用方保留实底。 */
    val protectedForeground: Color? = null,
) {
    /** 当前请求已确定只能显示主题底色。 */
    val unavailable: Boolean get() = ready && image == null

    /** 比较影响画面的设置与实测尺寸，允许快照和实时设置中其余字段不同。 */
    fun matches(settings: AppSettings, viewport: IntSize): Boolean =
        this.viewport == viewport && appearance == settings.wallpaperAppearance()
}

internal data class WallpaperAppearance(
    /** 本地图片来源，空白与 null 均表示未设置。 */
    val uri: String?,
    /** 图片铺放方式和归一化取景参数。 */
    val mode: WallpaperMode,
    val framing: WallpaperFraming,
    /** 亮度倍率和遮罩不透明度。 */
    val brightness: Float,
    val transparency: Float,
    /** 模糊半径（dp）和方向。 */
    val blur: Float,
    val blurEffect: WallpaperBlurEffect,
    /** 自动取色或显式文字颜色。 */
    val textMode: WallpaperTextMode,
    /** 前景选择时需要的主题出自这两个用户设置。 */
    val themeMode: AppThemeMode,
    val dynamicColor: Boolean,
)

internal fun AppSettings.wallpaperAppearance() = WallpaperAppearance(
    uri = wallpaperUri?.takeUnless(String::isBlank),
    mode = wallpaperMode,
    framing = wallpaperFraming.normalizedForWallpaper(),
    brightness = backgroundBrightness.coerceIn(0f, AppSettings.MAX_BACKGROUND_BRIGHTNESS),
    transparency = transparency.coerceIn(0f, 1f),
    blur = backgroundBlur.coerceIn(0f, 100f),
    blurEffect = wallpaperBlurEffect,
    textMode = wallpaperTextMode,
    themeMode = themeMode,
    dynamicColor = dynamicColor,
)

internal class WallpaperImageLayer(
    val bitmap: Bitmap,
    val bounds: RectF,
    val paint: Paint,
    val blur: BlurEffect?,
    val mask: Color,
    /** 仅硬件模糊路径尚未烘焙到位图中的壁纸模糊像素半径，供磨砂层叠加计算。 */
    val pendingBlurX: Float = 0f,
    val pendingBlurY: Float = 0f,
)

/**
 * 在调用者给定的区域绘制课表壁纸及黑色遮罩，适用于常规页面和设置预览。
 *
 * 解码失败或壁纸为空时绘制主题底色。回调在组合协程中执行，图片或参数变更时会取消旧计算。
 *
 * @param modifier 背景占用的区域，位于 Box 中时可用 `matchParentSize()`。
 * @param onContentColorChanged 接收选定前景色，无图或编辑取景时使用主题前景色。
 * @param onFramingChange 非空时进入取景模式，由调用方决定何时保存草稿。
 * @param onPreviewStateChanged 接收当前 URI 和实测视口的解码状态。
 */
@Composable
fun TimetableWallpaper(
    settings: AppSettings,
    modifier: Modifier = Modifier,
    onContentColorChanged: (Color) -> Unit = {},
    onFramingChange: ((WallpaperFraming) -> Unit)? = null,
    onPreviewStateChanged: ((WallpaperPreviewState) -> Unit)? = null,
) {
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val measuredModifier = modifier.onSizeChanged { viewport = it }
    val defaultForeground = MaterialTheme.colorScheme.onSurface
    val reportColor by rememberUpdatedState(onContentColorChanged)
    val editing = onFramingChange != null
    val appearance = remember(settings) { settings.wallpaperAppearance() }
    val uri = rememberWallpaperUri(appearance.uri)
    val decode = rememberWallpaperDecode(uri, appearance, viewport, editing)
    val outcome by decode
    val actualViewport = viewport
    if (onPreviewStateChanged != null) {
        val reportPreviewState by rememberUpdatedState(onPreviewStateChanged)
        LaunchedEffect(appearance.uri, actualViewport, decode) {
            if (actualViewport != viewport) return@LaunchedEffect
            reportPreviewState(wallpaperPreviewState(uri != null, actualViewport, null))
            if (uri != null && actualViewport.hasArea()) {
                // 编辑器跨视口复用整图。实测视口更新后重新报告当前取景能力。
                val state = snapshotFlow {
                    wallpaperPreviewState(true, actualViewport, decode.value?.let { it.bitmap != null })
                }.first { it != WallpaperPreviewState.LOADING }
                currentCoroutineContext().ensureActive()
                if (actualViewport == viewport) reportPreviewState(state)
            }
        }
    }

    if (onFramingChange == null) {
        val frame = rememberWallpaperFrame(appearance, uri, actualViewport, outcome, waitForProtection = false)
        LaunchedEffect(frame.foreground, defaultForeground) {
            reportColor(frame.foreground ?: defaultForeground)
        }
        DrawTimetableWallpaper(frame, measuredModifier)
        return
    }

    LaunchedEffect(defaultForeground) { reportColor(defaultForeground) }
    Box(measuredModifier.clipToBounds().background(MaterialTheme.colorScheme.background)) {
        val source = outcome?.bitmap
        if (source != null && actualViewport.hasArea()) {
            val image = remember(source) { source.wallpaperGeometry() }
            val bounds = remember(image, actualViewport, appearance.mode, appearance.framing) {
                wallpaperBounds(image.source, actualViewport, appearance.mode, appearance.framing).forRegion(image).toRect()
            }
            val paint = remember { wallpaperPaint(1f) }
            WallpaperFramingCanvas(
                source, image.source, actualViewport, appearance.mode, appearance.framing, bounds, paint,
                onFramingChange, Modifier.matchParentSize(),
            )
        }
    }
}

/**
 * 准备当前视口的课表壁纸。启动调用方用 `waitForProtection` 同时等待软件模糊与前景色。
 *
 * `fallback` 终止本次组合中的解码与取色，固定使用主题底色。
 * 适用于实测全屏视口。设置取景请使用 [TimetableWallpaper]。
 */
@Composable
fun rememberTimetableWallpaperFrame(
    settings: AppSettings,
    viewport: IntSize,
    waitForProtection: Boolean = false,
    fallback: Boolean = false,
): TimetableWallpaperFrame {
    val appearance = remember(settings) { settings.wallpaperAppearance() }
    if (fallback || appearance.uri == null) {
        return remember(appearance, viewport) { TimetableWallpaperFrame(appearance, viewport, true, null) }
    }
    val uri = rememberWallpaperUri(appearance.uri)
    val outcome by rememberWallpaperDecode(uri, appearance, viewport, editing = false)
    return rememberWallpaperFrame(appearance, uri, viewport, outcome, waitForProtection)
}

@Composable
private fun rememberWallpaperUri(value: String?): Uri? = remember(value) {
    value?.let(Uri::parse)?.takeIf {
        // 壁纸选择器提供本地 URI；保留旧的绝对路径形式，禁止恢复的数据触发网络请求。
        it.scheme in listOf("content", "file", "android.resource") ||
            (it.scheme == null && it.path?.startsWith("/") == true)
    }
}

@Composable
private fun rememberWallpaperDecode(
    uri: Uri?,
    appearance: WallpaperAppearance,
    viewport: IntSize,
    editing: Boolean,
): State<WallpaperDecodeOutcome?> {
    val context = LocalContext.current
    val decodeViewport = if (editing) framingDecodeViewport else viewport
    val regionFraming = if (!editing && appearance.mode == WallpaperMode.CROP) {
        appearance.framing.copy(scale = 1f)
    } else null
    val outcome = remember(context, uri, decodeViewport, regionFraming, editing) {
        mutableStateOf<WallpaperDecodeOutcome?>(null)
    }
    LaunchedEffect(outcome) {
        if (uri != null && decodeViewport.hasArea()) {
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
                    // 非位图 Drawable 在当前请求中光栅化，限制主线程绘制的像素开销。
                    val size = IntSize(drawable.intrinsicWidth, drawable.intrinsicHeight)
                    val target = if (size.hasArea()) {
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
            outcome.value = WallpaperDecodeOutcome(bitmap?.takeUnless { it.isRecycled })
        }
    }
    return outcome
}

@Composable
private fun rememberWallpaperFrame(
    appearance: WallpaperAppearance,
    uri: Uri?,
    viewport: IntSize,
    outcome: WallpaperDecodeOutcome?,
    waitForProtection: Boolean,
): TimetableWallpaperFrame {
    val source = outcome?.bitmap
    if (source == null || !viewport.hasArea()) {
        val ready = uri == null || outcome != null
        return remember(appearance, viewport, ready) { TimetableWallpaperFrame(appearance, viewport, ready, null) }
    }

    val image = remember(source) { source.wallpaperGeometry() }
    val imageBounds = remember(image, viewport, appearance.mode, appearance.framing) {
        wallpaperBounds(image.source, viewport, appearance.mode, appearance.framing).forRegion(image).toRect()
    }
    val radius = with(LocalDensity.current) { appearance.blur.dp.toPx() }
    val radiusX = appearance.blurEffect.horizontalRadius(radius)
    val radiusY = appearance.blurEffect.verticalRadius(radius)
    val mask = Color.Black.copy(alpha = appearance.transparency)
    val background = MaterialTheme.colorScheme.background
    val hardwareBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && LocalView.current.isHardwareAccelerated
    val paint = remember(appearance.brightness) { wallpaperPaint(appearance.brightness) }
    val viewportBounds = remember(viewport) { viewport.toRect() }
    val softwareSample = remember(viewport, hardwareBlur, radiusX, radiusY) {
        if (hardwareBlur) null else wallpaperSoftwareBlurSample(viewport, radiusX, radiusY)
    }
    val softwareRequest = remember(source, viewport, imageBounds, appearance.brightness, softwareSample) { Any() }
    val prepared = if (softwareSample != null) {
        var frame by remember(source, viewport, imageBounds, appearance.blurEffect) {
            mutableStateOf<Pair<Any, Bitmap>?>(null)
        }
        LaunchedEffect(softwareRequest) {
            // 滑块更新期间保留上次完成的帧，取消过期计算，避免每次调节闪回原图。
            val bitmap = renderWallpaperSample(source, viewport, imageBounds, appearance.brightness, softwareSample)
            frame = softwareRequest to bitmap
        }
        frame
    } else null
    val frame = prepared?.second
    val blurReady = softwareSample == null || prepared?.first === softwareRequest
    val effect = remember(hardwareBlur, radiusX, radiusY) {
        if (hardwareBlur && radius > 0f) BlurEffect(radiusX, radiusY, TileMode.Clamp) else null
    }
    val (foreground, currentForeground) = when (appearance.textMode) {
        WallpaperTextMode.WHITE -> Color.White to Color.White
        WallpaperTextMode.BLACK -> Color.Black to Color.Black
        WallpaperTextMode.AUTO -> {
            val contrastRequest = remember(
                source, viewport, imageBounds, appearance.brightness, radiusX, radiusY, hardwareBlur, frame, mask, background,
            ) { Any() }
            var recommendation by remember(source, viewport) { mutableStateOf<Pair<Any, Color>?>(null) }
            if (!waitForProtection || blurReady) {
                LaunchedEffect(contrastRequest) {
                    val sampleSize = viewport.limitWallpaperEdge(CONTRAST_SAMPLE_EDGE)
                    val sample = if (frame != null) {
                        renderWallpaperSample(frame, viewport, viewportBounds, 1f, WallpaperBlurSample(sampleSize, 0, 0))
                    } else {
                        renderWallpaperSample(
                            source, viewport, imageBounds, appearance.brightness,
                            wallpaperBlurSample(
                                viewport, sampleSize, if (hardwareBlur) radiusX else 0f, if (hardwareBlur) radiusY else 0f,
                            ),
                        )
                    }
                    try {
                        val color = withContext(Dispatchers.Default) {
                            recommendWallpaperForeground(sample, background, mask)
                        }
                        recommendation = contrastRequest to color
                    } finally {
                        sample.recycle()
                    }
                }
            }
            val current = recommendation?.takeIf { it.first === contrastRequest }?.second
            // 普通渲染的色调回调沿用上次推荐。覆盖在壁纸上的内容需要本次图像对应的前景色。
            (if (waitForProtection) current else recommendation?.second) to current
        }
    }
    val ready = blurReady && foreground != null
    val protectedForeground = currentForeground.takeIf { blurReady }
    return remember(appearance, viewport, ready, foreground, protectedForeground, source, imageBounds, paint, frame, effect, mask, radiusX, radiusY, hardwareBlur) {
        val layer = if (frame != null) {
            WallpaperImageLayer(frame, viewportBounds, wallpaperPaint(1f), effect, mask)
        } else {
            WallpaperImageLayer(
                bitmap = source,
                bounds = imageBounds,
                paint = paint,
                blur = effect,
                mask = mask,
                pendingBlurX = if (hardwareBlur) radiusX else 0f,
                pendingBlurY = if (hardwareBlur) radiusY else 0f,
            )
        }
        TimetableWallpaperFrame(appearance, viewport, ready, foreground, layer, protectedForeground)
    }
}

/** 绘制已准备的壁纸及独立遮罩，透明区域使用调用位置的主题底色。 */
@Composable
fun DrawTimetableWallpaper(frame: TimetableWallpaperFrame, modifier: Modifier = Modifier) {
    Box(modifier.clipToBounds().background(MaterialTheme.colorScheme.background)) {
        val image = frame.image
        if (image != null) {
            Canvas(
                Modifier.matchParentSize().then(
                    if (image.blur != null) Modifier.graphicsLayer { renderEffect = image.blur } else Modifier,
                ),
            ) {
                drawIntoCanvas { it.nativeCanvas.drawBitmap(image.bitmap, null, image.bounds, image.paint) }
            }
            // 先对图片调亮并模糊，再独立叠遮罩。留白及透明区域由下方主题底色补足。
            if (image.mask.alpha > 0f) Box(Modifier.matchParentSize().background(image.mask))
        }
    }
}

private fun IntSize.hasArea(): Boolean = width > 0 && height > 0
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

internal fun wallpaperPaint(brightness: Float): Paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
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
