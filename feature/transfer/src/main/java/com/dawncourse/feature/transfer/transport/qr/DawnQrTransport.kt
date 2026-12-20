package com.dawncourse.feature.transfer.transport.qr

import android.graphics.Bitmap
import android.graphics.Color
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.dawncourse.core.ui.components.DawnTopBarScaffold
import com.dawncourse.core.ui.theme.tabularNumbers
import com.dawncourse.feature.transfer.R
import com.dawncourse.feature.transfer.TransferPayload
import com.dawncourse.feature.transfer.TransferTransportSession
import com.google.zxing.WriterException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** 每帧停留时间，为相机对焦及多次采样留出窗口。 */
private const val FRAME_INTERVAL_MS = 900L

/**
 * 显示或扫描 Dawn Transfer 无网数据二维码。已收齐且通过传输摘要校验的包交给现有导入流程。
 * 配对码改用 [DawnPairingQrCode] 或 [DawnPairingQrScanner]。
 *
 * @param session 当前路由会话。存在发送载荷时展示静态或循环二维码，否则打开收件界面。
 */
@Composable
fun DawnQrTransport(session: TransferTransportSession) {
    key(session) {
        var closed by remember { mutableStateOf(false) }
        fun close() {
            closed = true
            session.close()
        }
        DawnTopBarScaffold(
            title = stringResource(R.string.transfer_qr_title),
            onBack = ::close,
        ) {
            if (!closed) {
                Column(
                    modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val outgoing = session.outgoing
                    if (outgoing != null) SendQrPackage(outgoing) else ReceiveQrPackage(session) { closed }
                    QrAction(R.string.transfer_qr_change_channel, ::close)
                }
            }
        }
    }
}

/** 生成配对码时只保留界面渲染需要的结果。 */
private sealed interface PairingImage {
    /** 仍在生成二维码。 */
    data object Pending : PairingImage
    /** 空文本或文本超过符号容量。 */
    data object Unavailable : PairingImage
    /** 可显示的二维码。 */
    data class Ready(val image: ImageBitmap) : PairingImage
}

/**
 * 显示 BLE / LAN 配对二维码。二维码保留调用方提供的原文。
 *
 * @param text 调用方已准备的配对文本。空白或超出二维码容量时显示失败提示。
 */
@Composable
fun DawnPairingQrCode(text: String, modifier: Modifier = Modifier) {
    key(text) {
        val image by produceState<PairingImage>(PairingImage.Pending) {
            value = withContext(Dispatchers.Default) {
                val bitmap = if (text.isBlank() || text.length > QrSymbols.MAX_PAIRING_CHARS) null else renderQr(text)
                if (bitmap == null) PairingImage.Unavailable else PairingImage.Ready(bitmap)
            }
        }
        Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
            when (val result = image) {
                PairingImage.Pending -> QrStatus(stringResource(R.string.transfer_qr_preparing))
                PairingImage.Unavailable -> QrStatus(stringResource(R.string.transfer_qr_pairing_unavailable))
                is PairingImage.Ready -> QrImage(result.image, R.string.transfer_qr_pairing_code)
            }
        }
    }
}

/**
 * 使用前台相机扫描配对二维码。识别结果仅作为不可信文本在主线程交给调用方。
 *
 * @param onText 首个通过 [acceptText] 的文本到达后调用一次，随后停止扫描。
 * @param onClose 用户选择退出扫码时调用，调用方负责退回原配对界面。
 * @param acceptText 调用方可筛选当前通道识别的格式，返回 false 时继续扫码。
 */
@Composable
fun DawnPairingQrScanner(
    onText: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    acceptText: (String) -> Boolean = { true },
) {
    var delivered by remember { mutableStateOf(false) }
    var closed by remember { mutableStateOf(false) }
    if (closed) return
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (delivered) {
            QrStatus(stringResource(R.string.transfer_qr_pairing_scanned))
        } else {
            QrCameraReader(
                onText = { text ->
                    if (closed || delivered) {
                        true
                    } else if (text.isBlank() || text.length > QrSymbols.MAX_PAIRING_CHARS || !acceptText(text)) {
                        false
                    } else {
                        delivered = true
                        onText(text)
                        true
                    }
                },
                aimingHint = stringResource(R.string.transfer_qr_aim_pairing),
            )
        }
        QrAction(R.string.transfer_qr_exit_scanner) {
            closed = true
            onClose()
        }
    }
}

@Composable
private fun SendQrPackage(payload: TransferPayload) {
    if (payload.size !in 1..minOf(QrTransferFrames.MAX_BYTES, TransferPayload.MAX_BYTES)) {
        QrStatus(stringResource(
            if (payload.size == 0) R.string.transfer_qr_encode_failed else R.string.transfer_qr_too_large,
        ))
        return
    }

    val images by produceState<List<ImageBitmap>?>(null, payload) {
        value = withContext(Dispatchers.Default) {
            val bytes = payload.copyBytes()
            try {
                val frames = QrTransferFrames.encode(bytes)
                val result = ArrayList<ImageBitmap>(frames.size)
                for (text in frames) {
                    currentCoroutineContext().ensureActive()
                    val image = renderQr(text) ?: return@withContext emptyList()
                    result.add(image)
                }
                result
            } finally {
                bytes.fill(0)
            }
        }
    }

    val frames = images
    when {
        frames == null -> QrStatus(stringResource(R.string.transfer_qr_preparing))
        frames.isEmpty() -> QrStatus(stringResource(R.string.transfer_qr_encode_failed))
        else -> ShowQrFrames(frames)
    }
}

@Composable
private fun ShowQrFrames(frames: List<ImageBitmap>) {
    var index by remember(frames) { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    if (frames.size > 1) {
        LaunchedEffect(frames, lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    delay(FRAME_INTERVAL_MS)
                    index = (index + 1) % frames.size
                }
            }
        }
    }
    Text(
        stringResource(if (frames.size == 1) R.string.transfer_qr_show_static else R.string.transfer_qr_show_loop),
        style = MaterialTheme.typography.bodyLarge,
    )
    QrImage(frames[index], R.string.transfer_qr_package_code)
    if (frames.size > 1) {
        Text(
            stringResource(R.string.transfer_qr_frame_position, index + 1, frames.size),
            style = MaterialTheme.typography.bodyMedium.tabularNumbers(),
        )
    }
}

@Composable
private fun ReceiveQrPackage(session: TransferTransportSession, isClosed: () -> Boolean) {
    val assembler = remember(session) { QrTransferFrames.Assembler(TransferPayload.MAX_BYTES) }
    var progress by remember(session) { mutableStateOf<QrTransferFrames.Scan.Progress?>(null) }
    var finalMessage by remember(session) { mutableStateOf<Int?>(null) }
    DisposableEffect(assembler) { onDispose { assembler.reset() } }

    val result = finalMessage
    if (result == null) {
        QrCameraReader(
            onText = { text ->
                if (isClosed() || finalMessage != null) {
                    true
                } else {
                    when (val scan = assembler.add(text)) {
                        QrTransferFrames.Scan.Ignored -> false
                        is QrTransferFrames.Scan.Progress -> {
                            progress = scan
                            false
                        }
                        QrTransferFrames.Scan.Corrupt -> {
                            finalMessage = R.string.transfer_qr_corrupt
                            true
                        }
                        is QrTransferFrames.Scan.Complete -> {
                            try {
                                finalMessage = if (session.submitReceivedPackage(scan.bytes)) {
                                    R.string.transfer_qr_received
                                } else {
                                    R.string.transfer_qr_receive_rejected
                                }
                            } finally {
                                // 路由在接管时同步复制包字节。
                                scan.bytes.fill(0)
                            }
                            true
                        }
                    }
                }
            },
            aimingHint = stringResource(R.string.transfer_qr_aim_package),
        )
        progress?.let {
            QrStatus(stringResource(R.string.transfer_qr_progress, it.received, it.total))
        }
    } else {
        QrStatus(stringResource(result))
    }
    if (result != R.string.transfer_qr_received && (progress != null || result != null)) {
        QrAction(R.string.transfer_qr_restart) {
            assembler.reset()
            progress = null
            finalMessage = null
        }
    }
}

@Composable
internal fun qrSquareModifier(): Modifier = Modifier
    .widthIn(max = minOf(320.dp, (LocalConfiguration.current.screenHeightDp / 2).dp))
    .fillMaxWidth()
    .aspectRatio(1f)

@Composable
internal fun QrStatus(message: String) {
    Text(
        text = message,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyLarge.tabularNumbers(),
    )
}

@Composable
private fun QrAction(@StringRes label: Int, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(stringResource(label))
    }
}

@Composable
private fun QrImage(image: ImageBitmap, @StringRes description: Int) {
    Image(
        painter = remember(image) { BitmapPainter(image, filterQuality = FilterQuality.None) },
        contentDescription = stringResource(description),
        modifier = qrSquareModifier(),
        contentScale = ContentScale.FillBounds,
    )
}

private fun renderQr(text: String): ImageBitmap? {
    val matrix = try {
        QrSymbols.encode(text)
    } catch (_: WriterException) {
        return null
    }
    // 保留 ZXing 的四模块静区及黑白对比，避免夜间主题、壁纸或插值改变符号本身。
    val pixels = IntArray(matrix.width * matrix.height) { index ->
        if (matrix[index % matrix.width, index / matrix.width]) Color.BLACK else Color.WHITE
    }
    return Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888).asImageBitmap()
}
