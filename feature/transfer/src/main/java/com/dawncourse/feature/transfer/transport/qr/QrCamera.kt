package com.dawncourse.feature.transfer.transport.qr

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.util.Size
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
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
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.feature.transfer.R
import com.google.zxing.PlanarYUVLuminanceSource
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** 管理前台扫码的权限与预览。主线程回调返回 true 时立即停止本次分析。 */
@Composable
internal fun QrCameraReader(onText: (String) -> Boolean, aimingHint: String) {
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
        granted -> QrCameraPreview(onText, aimingHint, onUnavailable = { unavailable = true })
        denied -> QrStatus(stringResource(R.string.transfer_qr_camera_denied))
        else -> {
            QrStatus(stringResource(R.string.transfer_qr_camera_permission))
            TextButton(
                onClick = { permission.launch(Manifest.permission.CAMERA) },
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
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val decodeText by rememberUpdatedState(onText)
    val reportUnavailable by rememberUpdatedState(onUnavailable)
    val view = remember(context) {
        PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
    }
    var streaming by remember(view) { mutableStateOf(false) }

    LifecycleResumeEffect(view, lifecycleOwner = owner) {
        val binding = QrCameraBinding(
            view, owner, { decodeText(it) }, { streaming = it }, { reportUnavailable() },
        )
        binding.start()
        onPauseOrDispose {
            binding.close()
            streaming = false
        }
    }
    QrStatus(if (streaming) aimingHint else stringResource(R.string.transfer_qr_camera_starting))
    AndroidView(
        factory = { view },
        modifier = qrSquareModifier().clip(RoundedCornerShape(DawnDesignTokens.RadiusMedium)),
    )
}

private fun Context.hasCameraPermission() =
    ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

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
                ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER),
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
