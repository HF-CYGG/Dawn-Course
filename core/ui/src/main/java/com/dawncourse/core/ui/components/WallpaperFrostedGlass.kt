package com.dawncourse.core.ui.components

import android.graphics.Bitmap
import android.graphics.Canvas as BitmapCanvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.hypot

// 磨砂玻璃专用降采样长边上限：20dp 高斯模糊后无需全分辨率，约 230KB 内存即可保证顺滑无色带。
private const val FROSTED_BACKDROP_EDGE = 360
private val FROSTED_BLUR_RADIUS = 20.dp
private val FROSTED_RIM_WIDTH = 0.85.dp

/**
 * 磨砂玻璃前景与层叠材质配色。
 *
 * 顶部略亮、底部微收的纵向雾面渐变搭配内边缘反光描边，使玻璃在深色纯色区域与高反差壁纸上
 * 均能保持清晰的层次感与文字可读性。
 */
@Immutable
data class FrostedGlassPalette(
    /** 推荐放置在磨砂玻璃上的文字与图标颜色。 */
    val foreground: Color,
    /** 玻璃面层顶部染色。 */
    val tintTop: Color,
    /** 玻璃面层底部染色。 */
    val tintBottom: Color,
    /** 内边缘高光描边顶部色。 */
    val rimTop: Color,
    /** 内边缘高光描边中部色。 */
    val rimMiddle: Color,
    /** 内边缘高光描边底部色。 */
    val rimBottom: Color,
)

/**
 * 按壁纸保护前景色选择磨砂玻璃配色。
 *
 * 白字搭配深雾冷灰玻璃，黑字搭配清透浅白玻璃；两者在中段染色下即便面对最不利的纯白或纯黑
 * 壁纸像素，依然满足 WCAG AA >= 4.5:1 的文字对比度下限。
 */
fun resolveFrostedGlassPalette(foreground: Color): FrostedGlassPalette =
    if (foreground == Color.Black) {
        FrostedGlassPalette(
            foreground = Color.Black,
            tintTop = Color(0xFFFFFFFF).copy(alpha = 0.64f),
            tintBottom = Color(0xFFEEF2F8).copy(alpha = 0.56f),
            rimTop = Color.White.copy(alpha = 0.82f),
            rimMiddle = Color.White.copy(alpha = 0.36f),
            rimBottom = Color(0xFF1A202C).copy(alpha = 0.14f),
        )
    } else {
        FrostedGlassPalette(
            foreground = Color.White,
            tintTop = Color(0xFF1C2230).copy(alpha = 0.56f),
            tintBottom = Color(0xFF0E121B).copy(alpha = 0.64f),
            rimTop = Color.White.copy(alpha = 0.34f),
            rimMiddle = Color.White.copy(alpha = 0.14f),
            rimBottom = Color.White.copy(alpha = 0.07f),
        )
    }

/**
 * 记录与 [DrawTimetableWallpaper] 同一根容器的布局坐标，供子层级磨砂玻璃按实时坐标采样。
 *
 * 坐标变更仅写入内部字段，绝不在组合阶段读取，避免滚动或布局变化触发无关重组。
 */
@Stable
class WallpaperBackdropOrigin {
    internal var coordinates: LayoutCoordinates? = null
}

/** 绑定到承载 [DrawTimetableWallpaper] 的根容器上，以建立统一的磨砂背景坐标系。 */
fun Modifier.trackWallpaperBackdropRoot(origin: WallpaperBackdropOrigin): Modifier =
    onGloballyPositioned { origin.coordinates = it }

/**
 * 供覆盖在壁纸上的胶囊/按钮复用的共享磨砂玻璃背景快照。
 *
 * [frostedBitmap] 在后台基于当前壁纸帧单次预烘焙并缓存，静止与滚动时均零重模糊开销；
 * 尚未完成烘焙的极短过渡帧内可为 null，绘制侧自动回退为同色系磨砂着色与高光边。
 */
@Stable
class TimetableFrostedBackdrop internal constructor(
    internal val frostedBitmap: Bitmap?,
    internal val viewport: IntSize,
    internal val origin: WallpaperBackdropOrigin,
    /** 与磨砂底面成对的文字与图标颜色。 */
    val foreground: Color,
    /** 完整的磨砂玻璃渐变与高光配色。 */
    val palette: FrostedGlassPalette,
) {
    /** 将任意已附着子节点的局部坐标换算到共享壁纸根坐标系，供自定义 Canvas 磨砂绘制复用。 */
    fun offsetInWallpaperRoot(source: LayoutCoordinates?, localPoint: Offset = Offset.Zero): Offset {
        val root = origin.coordinates
        if (root == null || source == null || !root.isAttached || !source.isAttached) {
            return Offset.Unspecified
        }
        return root.localPositionOf(source, localPoint)
    }
}

/**
 * 基于已就绪的共享壁纸帧，在后台单次预烘焙磨砂玻璃专用模糊背景。
 *
 * 无壁纸或壁纸保护前景色尚未就绪时返回 null，调用方维持无壁纸或实底保护样式。
 */
@Composable
fun rememberTimetableFrostedBackdrop(
    frame: TimetableWallpaperFrame,
    origin: WallpaperBackdropOrigin,
): TimetableFrostedBackdrop? {
    val foreground = frame.protectedForeground
    val image = frame.image
    val viewport = frame.viewport
    if (foreground == null || image == null || viewport.width <= 0 || viewport.height <= 0) {
        return null
    }

    val background = MaterialTheme.colorScheme.background
    val glassRadiusPx = with(LocalDensity.current) { FROSTED_BLUR_RADIUS.toPx() }
    val palette = remember(foreground) { resolveFrostedGlassPalette(foreground) }
    val requestKey = remember(image, viewport, background, glassRadiusPx) { Any() }
    var baked by remember(viewport) { mutableStateOf<Pair<Any, Bitmap>?>(null) }

    LaunchedEffect(requestKey) {
        val bitmap = renderFrostedBackdropBitmap(
            image = image,
            viewport = viewport,
            background = background,
            extraBlurRadiusPx = glassRadiusPx,
        )
        baked = requestKey to bitmap
    }

    // 参数微调期间沿用同视口上一帧模糊图，避免玻璃在几毫秒的重算间隙退回无纹理半透明底。
    val currentBitmap = baked?.second?.takeUnless { it.isRecycled }
    return remember(currentBitmap, viewport, origin, foreground, palette) {
        TimetableFrostedBackdrop(
            frostedBitmap = currentBitmap,
            viewport = viewport,
            origin = origin,
            foreground = foreground,
            palette = palette,
        )
    }
}

/**
 * 为覆盖在课表壁纸上的独立标签或按钮绘制实时对齐的磨砂玻璃底面。
 *
 * 通过 [onGloballyPositioned] 追踪在壁纸根坐标系中的偏移，并仅在 Draw 阶段读取位置与可选动画状态，
 * 在滚动与页面滑入滑出时保持 1:1 壁纸背景对齐且不触发 Recomposition。
 *
 * @param backdrop 共享磨砂背景；为 null 时不绘制任何底面。
 * @param shape 胶囊或圆角容器形状。
 * @param readDynamicInvalidation 可选的 Draw 阶段状态读取器（如转场动画 `translationY`），用于驱动逐帧重绘。
 */
fun Modifier.wallpaperFrostedGlass(
    backdrop: TimetableFrostedBackdrop?,
    shape: Shape,
    readDynamicInvalidation: (() -> Unit)? = null,
): Modifier {
    if (backdrop == null) return this
    return composed {
        val selfCoordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
        var placementOffset by remember { mutableStateOf(Offset.Unspecified) }
        val clipPath = remember { Path() }
        val drawRect = remember { RectF() }
        val bitmapPaint = remember { Paint(Paint.FILTER_BITMAP_FLAG) }

        this
            .onGloballyPositioned { coords ->
                selfCoordinates[0] = coords
                val root = backdrop.origin.coordinates
                if (root != null && root.isAttached && coords.isAttached) {
                    placementOffset = root.localPositionOf(coords, Offset.Zero)
                }
            }
            .drawBehind {
                // 仅在 Draw 阶段读取位置与动画状态，确保滚动和转场时只触发轻量重绘。
                val fallbackOffset = placementOffset
                readDynamicInvalidation?.invoke()
                val root = backdrop.origin.coordinates
                val self = selfCoordinates[0]
                val offsetInRoot = if (root != null && self != null && root.isAttached && self.isAttached) {
                    root.localPositionOf(self, Offset.Zero)
                } else {
                    fallbackOffset
                }
                if (size.width <= 0f || size.height <= 0f) return@drawBehind
                clipPath.reset()
                clipPath.addOutline(shape.createOutline(size, layoutDirection, this))
                drawWallpaperFrostedGlassPath(
                    backdrop = backdrop,
                    clipPath = clipPath,
                    boundsTopLeft = Offset.Zero,
                    boundsSize = size,
                    offsetInWallpaperRoot = offsetInRoot,
                    reusableRect = drawRect,
                    reusablePaint = bitmapPaint,
                )
            }
    }
}

/**
 * 在自定义 [DrawScope] 中绘制圆角矩形磨砂玻璃底面（适用于如周课表下拉提示等 Canvas 组件）。
 *
 * @param backdrop 共享磨砂背景。
 * @param topLeft 磨砂区域在当前画布中的左上角。
 * @param size 磨砂区域尺寸。
 * @param cornerRadius 圆角半径。
 * @param offsetInWallpaperRoot 该磨砂区域左上角在壁纸根坐标系中的绝对像素位置。
 */
fun DrawScope.drawWallpaperFrostedGlassRoundRect(
    backdrop: TimetableFrostedBackdrop,
    topLeft: Offset,
    size: Size,
    cornerRadius: CornerRadius,
    offsetInWallpaperRoot: Offset,
    reusablePath: Path,
    reusableRect: RectF,
    reusablePaint: Paint,
) {
    if (size.width <= 0f || size.height <= 0f) return
    reusablePath.reset()
    reusablePath.addRoundRect(
        RoundRect(
            left = topLeft.x,
            top = topLeft.y,
            right = topLeft.x + size.width,
            bottom = topLeft.y + size.height,
            cornerRadius = cornerRadius,
        ),
    )
    drawWallpaperFrostedGlassPath(
        backdrop = backdrop,
        clipPath = reusablePath,
        boundsTopLeft = topLeft,
        boundsSize = size,
        offsetInWallpaperRoot = offsetInWallpaperRoot,
        reusableRect = reusableRect,
        reusablePaint = reusablePaint,
    )
}

private fun DrawScope.drawWallpaperFrostedGlassPath(
    backdrop: TimetableFrostedBackdrop,
    clipPath: Path,
    boundsTopLeft: Offset,
    boundsSize: Size,
    offsetInWallpaperRoot: Offset,
    reusableRect: RectF,
    reusablePaint: Paint,
) {
    val palette = backdrop.palette
    val bottomY = boundsTopLeft.y + boundsSize.height
    clipPath(clipPath) {
        val bitmap = backdrop.frostedBitmap
        if (bitmap != null && !bitmap.isRecycled && offsetInWallpaperRoot != Offset.Unspecified) {
            val left = boundsTopLeft.x - offsetInWallpaperRoot.x
            val top = boundsTopLeft.y - offsetInWallpaperRoot.y
            reusableRect.set(
                left,
                top,
                left + backdrop.viewport.width.toFloat(),
                top + backdrop.viewport.height.toFloat(),
            )
            drawIntoCanvas { canvas ->
                canvas.nativeCanvas.drawBitmap(bitmap, null, reusableRect, reusablePaint)
            }
        }
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(palette.tintTop, palette.tintBottom),
                startY = boundsTopLeft.y,
                endY = bottomY,
            ),
            topLeft = boundsTopLeft,
            size = boundsSize,
        )
        // 在裁剪区域内以 2 倍线宽绘制内描边，使可视高光精确留在玻璃内缘而不溢出边界。
        drawPath(
            path = clipPath,
            brush = Brush.verticalGradient(
                colorStops = arrayOf(
                    0f to palette.rimTop,
                    0.45f to palette.rimMiddle,
                    1f to palette.rimBottom,
                ),
                startY = boundsTopLeft.y,
                endY = bottomY,
            ),
            style = Stroke(width = FROSTED_RIM_WIDTH.toPx() * 2f),
        )
    }
}

/** 合并壁纸原有模糊半径与磨砂玻璃额外模糊半径（高斯卷积方差相加）。 */
internal fun combinedFrostedBlurRadius(existingRadiusPx: Float, extraRadiusPx: Float): Float =
    hypot(existingRadiusPx.coerceAtLeast(0f), extraRadiusPx.coerceAtLeast(0f))

/** 在降采样离屏画布上合成壁纸、遮罩与磨砂高斯模糊，供所有前景玻璃复用。 */
private suspend fun renderFrostedBackdropBitmap(
    image: WallpaperImageLayer,
    viewport: IntSize,
    background: Color,
    extraBlurRadiusPx: Float,
): Bitmap = withContext(Dispatchers.Default) {
    val sampleSize = viewport.limitWallpaperEdge(FROSTED_BACKDROP_EDGE)
    val totalRadiusX = combinedFrostedBlurRadius(image.pendingBlurX, extraBlurRadiusPx)
    val totalRadiusY = combinedFrostedBlurRadius(image.pendingBlurY, extraBlurRadiusPx)
    val blurSample = wallpaperBlurSample(viewport, sampleSize, totalRadiusX, totalRadiusY)
    val factorX = sampleSize.width.toFloat() / viewport.width
    val factorY = sampleSize.height.toFloat() / viewport.height

    val target = Bitmap.createBitmap(sampleSize.width, sampleSize.height, Bitmap.Config.ARGB_8888)
    BitmapCanvas(target).apply {
        drawColor(background.toArgb())
        save()
        scale(factorX, factorY)
        drawBitmap(image.bitmap, null, image.bounds, image.paint)
        restore()
        if (image.mask.alpha > 0f) {
            drawColor(image.mask.toArgb())
        }
    }

    if (blurSample.radiusX > 0 || blurSample.radiusY > 0) {
        val pixels = IntArray(sampleSize.width * sampleSize.height)
        target.getPixels(pixels, 0, sampleSize.width, 0, 0, sampleSize.width, sampleSize.height)
        blurWallpaperPixels(pixels, sampleSize.width, sampleSize.height, blurSample.radiusX, blurSample.radiusY) {
            ensureActive()
        }
        ensureActive()
        target.setPixels(pixels, 0, sampleSize.width, 0, 0, sampleSize.width, sampleSize.height)
    }
    target
}
