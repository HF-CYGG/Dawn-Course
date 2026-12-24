package com.dawncourse.feature.transfer.transport.qr

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.util.Size as AndroidSize
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraInfoUnavailableException
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.dawncourse.core.ui.components.DawnGlyphTone
import com.dawncourse.core.ui.components.dawnGlyphColors
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.rememberDawnSettingsSurfacePalette
import com.dawncourse.feature.transfer.R
import com.google.zxing.PlanarYUVLuminanceSource
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.cos
import kotlinx.coroutines.delay

private const val MAX_FRAME_DT_SEC = 0.05f
private const val SCAN_SWEEP_RAD_PER_SEC = (2.0 * PI / 2.6).toFloat()
private const val HIT_PULSE_DURATION_MS = 360
private const val HIT_PULSE_REDUCED_MS = 180L
private const val PREVIEW_FADE_MS = 220

/**
 * 管理前台扫码的权限与预览。主线程回调返回 true 时立即停止本次分析。
 *
 * @param onText 识别到二维码文本后的主线程回调，返回 `true` 表示已接收并立即停止分析。
 * @param aimingHint 取景流就绪后展示的对准引导文案。
 * @param hitTrigger 帧命中脉冲触发计数；每次递增且大于 `0` 时触发准星弹性微缩、青绿柔光与轻触觉。
 * @param scanSession 配对页的会话边界，允许在退场动画结束前立即解绑相机。
 */
@Composable
internal fun QrCameraReader(
    onText: (String) -> Boolean,
    aimingHint: String,
    hitTrigger: Int = 0,
    scanSession: QrScanSession? = null,
) {
    val context = LocalContext.current
    val hasCamera = remember(context) {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
    }
    var granted by remember(context) { mutableStateOf(context.hasCameraPermission()) }
    var denied by remember(context) { mutableStateOf(false) }
    var unavailable by remember(context) { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it
        denied = !it
    }
    LifecycleResumeEffect(context) {
        granted = context.hasCameraPermission()
        onPauseOrDispose {}
    }

    when {
        !hasCamera || unavailable -> QrStatus(stringResource(R.string.transfer_qr_camera_unavailable))
        granted -> QrCameraPreview(
            onText = onText,
            aimingHint = aimingHint,
            onUnavailable = { unavailable = true },
            hitTrigger = hitTrigger,
            scanSession = scanSession,
        )
        denied -> QrStatus(stringResource(R.string.transfer_qr_camera_denied))
        else -> {
            QrStatus(stringResource(R.string.transfer_qr_camera_permission))
            TextButton(
                onClick = {
                    if (scanSession?.isOpen != false) permission.launch(Manifest.permission.CAMERA)
                },
                enabled = scanSession?.isOpen != false,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.transfer_qr_allow_camera)) }
        }
    }
}

@Composable
private fun QrCameraPreview(
    onText: (String) -> Boolean,
    aimingHint: String,
    onUnavailable: () -> Unit,
    hitTrigger: Int = 0,
    scanSession: QrScanSession? = null,
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val reducedMotion = LocalReducedMotion.current
    val surfaces = rememberDawnSettingsSurfacePalette()
    val haptic = LocalHapticFeedback.current
    val decodeText by rememberUpdatedState(onText)
    val reportUnavailable by rememberUpdatedState(onUnavailable)
    val view = remember(context) {
        PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
    }
    var streaming by remember(view) { mutableStateOf(false) }

    val scanPhaseSec = remember { mutableFloatStateOf(0f) }
    val bracketAlpha = remember { Animatable(0f) }
    val hitPulse = remember { Animatable(0f) }

    LaunchedEffect(streaming, reducedMotion) {
        if (streaming) {
            if (reducedMotion) {
                bracketAlpha.snapTo(1f)
            } else {
                bracketAlpha.animateTo(1f, tween(PREVIEW_FADE_MS, easing = DawnMotionTokens.EaseOutStrong))
            }
        } else {
            bracketAlpha.snapTo(0f)
            scanPhaseSec.floatValue = 0f
        }
    }

    LaunchedEffect(streaming, reducedMotion) {
        if (!streaming || reducedMotion) return@LaunchedEffect
        var lastNanos = -1L
        while (true) {
            withFrameNanos { frameNanos ->
                val dt = if (lastNanos < 0L) 0f else {
                    ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0f, MAX_FRAME_DT_SEC)
                }
                lastNanos = frameNanos
                scanPhaseSec.floatValue += dt
            }
        }
    }

    LaunchedEffect(hitTrigger) {
        if (hitTrigger <= 0) {
            hitPulse.snapTo(0f)
            return@LaunchedEffect
        }
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        hitPulse.snapTo(1f)
        if (reducedMotion) {
            delay(HIT_PULSE_REDUCED_MS)
            hitPulse.snapTo(0f)
        } else {
            hitPulse.animateTo(
                targetValue = 0f,
                animationSpec = tween(HIT_PULSE_DURATION_MS, easing = DawnMotionTokens.EaseOutStrong),
            )
        }
    }

    LifecycleResumeEffect(view, scanSession, lifecycleOwner = owner) {
        val binding = QrCameraBinding(
            view, owner, { decodeText(it) }, { streaming = it }, { reportUnavailable() },
        )
        val stop = binding::close
        if (scanSession == null || scanSession.attach(stop)) binding.start() else stop()
        onPauseOrDispose {
            scanSession?.detach(stop)
            stop()
            streaming = false
        }
    }
    QrStatus(if (streaming) aimingHint else stringResource(R.string.transfer_qr_camera_starting))

    val baseAccent = MaterialTheme.colorScheme.primary
    val hitTeal = dawnGlyphColors(DawnGlyphTone.Teal).contentColor
    val cornerPath = remember { Path() }
    val previewShape = RoundedCornerShape(DawnDesignTokens.RadiusMedium)

    Box(
        modifier = qrSquareModifier().clip(previewShape),
        contentAlignment = Alignment.Center,
    ) {
        AndroidView(
            factory = { view },
            modifier = Modifier.fillMaxSize(),
        )

        // 仅作用于预览视觉覆盖层，不影响 PreviewView 纹理与 ImageAnalysis 解码数据。
        Canvas(modifier = Modifier.matchParentSize()) {
            val alpha = bracketAlpha.value
            if (alpha <= 0.005f) return@Canvas
            val pulse = hitPulse.value.coerceIn(0f, 1f)
            val insetBase = size.minDimension * 0.11f
            val squeezePx = if (reducedMotion) 0f else pulse * 8.dp.toPx()
            val inset = insetBase + squeezePx
            val frameSize = Size(
                width = (size.width - inset * 2f).coerceAtLeast(0f),
                height = (size.height - inset * 2f).coerceAtLeast(0f),
            )
            val topLeft = Offset(inset, inset)
            val cornerLen = (frameSize.minDimension * 0.16f).coerceIn(18.dp.toPx(), 34.dp.toPx())
            val arcRadius = 14.dp.toPx().coerceAtMost(cornerLen * 0.65f)
            val bracketColor = androidx.compose.ui.graphics.lerp(
                Color.White.copy(alpha = 0.88f * alpha),
                hitTeal.copy(alpha = alpha),
                pulse,
            )

            if (pulse > 0.01f) {
                drawRect(
                    color = hitTeal.copy(alpha = 0.16f * pulse * alpha),
                    topLeft = topLeft,
                    size = frameSize,
                )
                drawRect(
                    color = hitTeal.copy(alpha = 0.55f * pulse * alpha),
                    topLeft = topLeft,
                    size = frameSize,
                    style = Stroke(width = 2.dp.toPx()),
                )
            }

            // 仅在流已就绪且未开启减弱动态效果时绘制余弦往复扫描光带，端点无生硬折返。
            if (!reducedMotion && frameSize.height > arcRadius * 2f) {
                val bandMargin = 10.dp.toPx()
                val usableHeight = (frameSize.height - bandMargin * 2f).coerceAtLeast(0f)
                val travel = 0.5f - 0.5f * cos(scanPhaseSec.floatValue * SCAN_SWEEP_RAD_PER_SEC)
                val lineY = topLeft.y + bandMargin + usableHeight * travel
                val glowHalf = 22.dp.toPx()
                val sweepColor = androidx.compose.ui.graphics.lerp(baseAccent, hitTeal, pulse)

                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            sweepColor.copy(alpha = 0.16f * alpha),
                            Color.Transparent,
                        ),
                        startY = lineY - glowHalf,
                        endY = lineY + glowHalf,
                    ),
                    topLeft = Offset(topLeft.x + 6.dp.toPx(), (lineY - glowHalf).coerceAtLeast(topLeft.y)),
                    size = Size(
                        width = (frameSize.width - 12.dp.toPx()).coerceAtLeast(0f),
                        height = (glowHalf * 2f).coerceAtMost(frameSize.height),
                    ),
                )
                drawLine(
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            Color.Transparent,
                            sweepColor.copy(alpha = 0.72f * alpha),
                            Color.Transparent,
                        ),
                        startX = topLeft.x + 6.dp.toPx(),
                        endX = topLeft.x + frameSize.width - 6.dp.toPx(),
                    ),
                    start = Offset(topLeft.x + 6.dp.toPx(), lineY),
                    end = Offset(topLeft.x + frameSize.width - 6.dp.toPx(), lineY),
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }

            drawCornerBrackets(
                topLeft = topLeft,
                frameSize = frameSize,
                cornerLen = cornerLen,
                arcRadius = arcRadius,
                strokeWidth = (3.2f + pulse * 1.1f).dp.toPx(),
                color = bracketColor,
                path = cornerPath,
            )
        }

        AnimatedVisibility(
            visible = !streaming,
            modifier = Modifier.matchParentSize(),
            enter = fadeIn(DawnMotionTokens.quickFloatTween(reducedMotion)),
            exit = fadeOut(
                if (reducedMotion) DawnMotionTokens.quickFloatTween(true)
                else tween(PREVIEW_FADE_MS, easing = DawnMotionTokens.EaseOutStrong),
            ),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(surfaces.inset),
                contentAlignment = Alignment.Center,
            ) {
                if (reducedMotion) {
                    Icon(
                        imageVector = Icons.Rounded.QrCodeScanner,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(36.dp),
                    )
                } else {
                    CircularProgressIndicator(
                        modifier = Modifier.size(30.dp),
                        strokeWidth = 2.8.dp,
                        color = baseAccent,
                    )
                }
            }
        }
    }
}

/** 复用 [path] 绘制圆弧四角准星，避免 120Hz Draw 阶段每帧产生对象分配。 */
private fun DrawScope.drawCornerBrackets(
    topLeft: Offset,
    frameSize: Size,
    cornerLen: Float,
    arcRadius: Float,
    strokeWidth: Float,
    color: Color,
    path: Path,
) {
    val left = topLeft.x
    val top = topLeft.y
    val right = left + frameSize.width
    val bottom = top + frameSize.height
    val style = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)

    path.reset()
    // 左上
    path.moveTo(left, top + cornerLen)
    path.lineTo(left, top + arcRadius)
    path.quadraticTo(left, top, left + arcRadius, top)
    path.lineTo(left + cornerLen, top)
    // 右上
    path.moveTo(right - cornerLen, top)
    path.lineTo(right - arcRadius, top)
    path.quadraticTo(right, top, right, top + arcRadius)
    path.lineTo(right, top + cornerLen)
    // 右下
    path.moveTo(right, bottom - cornerLen)
    path.lineTo(right, bottom - arcRadius)
    path.quadraticTo(right, bottom, right - arcRadius, bottom)
    path.lineTo(right - cornerLen, bottom)
    // 左下
    path.moveTo(left + cornerLen, bottom)
    path.lineTo(left + arcRadius, bottom)
    path.quadraticTo(left, bottom, left, bottom - arcRadius)
    path.lineTo(left, bottom - cornerLen)

    drawPath(path = path, color = color, style = style)
}

private fun Context.hasCameraPermission() =
    ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

/** 主线程拥有的一次配对扫码会话。退出立即停止当前绑定，退场画面无法重新绑定相机。 */
internal class QrScanSession {
    var isOpen by mutableStateOf(true)
        private set
    private var stopCamera: (() -> Unit)? = null

    fun attach(stop: () -> Unit): Boolean {
        if (!isOpen) return false
        stopCamera = stop
        return true
    }

    fun detach(stop: () -> Unit) {
        if (stopCamera === stop) stopCamera = null
    }

    fun close() {
        isOpen = false
        val stop = stopCamera
        stopCamera = null
        stop?.invoke()
    }
}

/**
 * 每次前台驻留独立持有两个 CameraX use case。启动、解绑和分发在主线程执行，
 * 图像读取只在单线程执行器运行；后台返回时创建新的绑定。
 */
private class QrCameraBinding(
    private val view: PreviewView,
    private val owner: LifecycleOwner,
    private val onText: (String) -> Boolean,
    onStreaming: (Boolean) -> Unit,
    private val onUnavailable: () -> Unit,
) {
    private val active = AtomicBoolean(true)
    private val deliveryPending = AtomicBoolean(false)
    private val mainExecutor = ContextCompat.getMainExecutor(view.context)
    private val analyzerExecutor = Executors.newSingleThreadExecutor()
    private val decoder = CameraQrDecoder()
    private val preview = Preview.Builder().build()
    private val analysis = ImageAnalysis.Builder()
        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
        .setResolutionSelector(
            ResolutionSelector.Builder().setResolutionStrategy(
                ResolutionStrategy(AndroidSize(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER),
            ).build(),
        )
        .build()
    private val streamObserver = Observer<PreviewView.StreamState> {
        onStreaming(it == PreviewView.StreamState.STREAMING)
    }
    private val errorObserver = Observer<CameraState> { if (it.error != null) unavailable() }
    private var cameraState: LiveData<CameraState>? = null
    private var provider: ProcessCameraProvider? = null

    fun start() {
        val future = try {
            ProcessCameraProvider.getInstance(view.context.applicationContext)
        } catch (_: IllegalStateException) {
            unavailable()
            return
        }
        future.addListener({
            // 初始化可能跨越退后台或退出页面，旧绑定在回调到达时不得重新打开相机。
            if (!canUseCamera()) return@addListener
            try {
                if (view.context.hasCameraPermission()) bind(future.get()) else unavailable()
            } catch (_: ExecutionException) {
                unavailable()
            } catch (_: CameraInfoUnavailableException) {
                unavailable()
            } catch (_: RuntimeException) {
                unavailable()
            }
        }, mainExecutor)
    }

    private fun bind(cameraProvider: ProcessCameraProvider) {
        val selector = listOf(
            CameraSelector.DEFAULT_BACK_CAMERA,
            CameraSelector.DEFAULT_FRONT_CAMERA,
            CameraSelector.Builder().build(),
        ).firstOrNull { cameraProvider.hasCamera(it) }
        if (selector == null) {
            unavailable()
            return
        }
        provider = cameraProvider
        preview.setSurfaceProvider(view.surfaceProvider)
        view.previewStreamState.observe(owner, streamObserver)
        analysis.setAnalyzer(analyzerExecutor, ::analyze)
        val camera = cameraProvider.bindToLifecycle(owner, selector, preview, analysis)
        cameraState = camera.cameraInfo.cameraState
        camera.cameraInfo.cameraState.observe(owner, errorObserver)
    }

    private fun analyze(image: ImageProxy) {
        val text = try {
            if (active.get() && !deliveryPending.get()) decoder.decode(image) else null
        } finally {
            image.close()
        } ?: return
        if (active.get() && deliveryPending.compareAndSet(false, true)) {
            mainExecutor.execute {
                try {
                    if (canUseCamera() && onText(text)) close()
                } finally {
                    deliveryPending.set(false)
                }
            }
        }
    }

    private fun canUseCamera(): Boolean =
        active.get() && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

    private fun unavailable() {
        close()
        onUnavailable()
    }

    fun close() {
        if (!active.getAndSet(false)) return
        view.previewStreamState.removeObserver(streamObserver)
        cameraState?.removeObserver(errorObserver)
        analysis.clearAnalyzer()
        try {
            provider?.unbind(preview, analysis)
        } finally {
            preview.setSurfaceProvider(null)
            // 允许已派发的分析任务收尾并关闭它持有的 ImageProxy。
            analyzerExecutor.shutdown()
        }
    }
}

/** 只读取 YUV 的居中亮度区域，复用缓冲区并跳过每行的相机对齐字节。 */
private class CameraQrDecoder {
    private var luminance = ByteArray(0)

    fun decode(image: ImageProxy): String? {
        if (image.format != ImageFormat.YUV_420_888) return null
        val plane = image.planes.firstOrNull() ?: return null
        if (plane.pixelStride != 1) return null
        val crop = image.cropRect
        val size = minOf(crop.width(), crop.height())
        if (size <= 0) return null
        val left = crop.left + (crop.width() - size) / 2
        val top = crop.top + (crop.height() - size) / 2
        val buffer = plane.buffer.duplicate()
        val start = buffer.position() + top * plane.rowStride + left
        if (start + (size - 1) * plane.rowStride + size > buffer.limit()) return null
        if (luminance.size != size * size) luminance = ByteArray(size * size)
        repeat(size) { row ->
            buffer.position(start + row * plane.rowStride)
            buffer.get(luminance, row * size, size)
        }
        return QrSymbols.decode(PlanarYUVLuminanceSource(luminance, size, size, 0, 0, size, size, false))
    }
}
