package com.dawncourse.feature.transfer.transport.qr

import android.graphics.Bitmap
import android.graphics.Color
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BrightnessHigh
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.dawncourse.core.ui.components.DawnGlyphTone
import com.dawncourse.core.ui.components.DawnTopBarScaffold
import com.dawncourse.core.ui.components.DawnUnfold
import com.dawncourse.core.ui.components.dawnGlyphColors
import com.dawncourse.core.ui.theme.DawnDesignTokens
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.rememberDawnSettingsSurfacePalette
import com.dawncourse.core.ui.theme.tabularNumbers
import com.dawncourse.feature.transfer.R
import com.dawncourse.feature.transfer.TransferPayload
import com.dawncourse.feature.transfer.TransferTransportSession
import com.dawncourse.feature.transfer.transport.ui.TransferHeroGlyph
import com.dawncourse.feature.transfer.transport.ui.TransferHeroSpec
import com.dawncourse.feature.transfer.transport.ui.TransferHeroStage
import com.dawncourse.feature.transfer.transport.ui.TransferPillKind
import com.dawncourse.feature.transfer.transport.ui.TransferProgressBar
import com.dawncourse.feature.transfer.transport.ui.TransferStageMode
import com.dawncourse.feature.transfer.transport.ui.TransferTone
import com.google.zxing.WriterException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** 每帧停留时间，为相机对焦及多次采样留出窗口。 */
private const val FRAME_INTERVAL_MS = 900L
/** 帧点阵与位图矩阵切换至连续进度条的帧数阈值。 */
private const val COMPACT_MATRIX_LIMIT = 16
/** 接收端离线帧位图单行最多排列的格数。 */
private const val MATRIX_COLUMNS = 8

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
                    QrAction(R.string.transfer_qr_change_channel, onClick = ::close)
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
    val scanSession = remember { QrScanSession() }
    if (scanSession.isOpen) {
        DawnPairingQrScanner(scanSession, onText, onClose, modifier, acceptText)
    }
}

/** 配对页的退场画面与扫码会话独立，调用方可在返回事件中同步关闭本次扫码。 */
@Composable
internal fun DawnPairingQrScanner(
    scanSession: QrScanSession,
    onText: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    acceptText: (String) -> Boolean = { true },
) {
    var delivered by remember { mutableStateOf(false) }
    var hitTrigger by remember { mutableIntStateOf(0) }
    val reducedMotion = LocalReducedMotion.current
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AnimatedContent(
            targetState = delivered,
            transitionSpec = {
                DawnMotionTokens.cardStepTransform(
                    forward = targetState,
                    reducedMotion = reducedMotion,
                )
            },
            label = "pairingQrScannerStage",
        ) { scanned ->
            val stageModifier = if (scanned == delivered) Modifier
            else Modifier.clearAndSetSemantics { hideFromAccessibility() }
            Column(
                modifier = stageModifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (scanned) {
                    TransferHeroStage(
                        spec = TransferHeroSpec(
                            mode = TransferStageMode.SUCCESS,
                            glyph = TransferHeroGlyph.CHECK,
                            tone = TransferTone.TEAL,
                            pillKind = TransferPillKind.CHECK,
                            pillText = stringResource(R.string.transfer_qr_pairing_code),
                            title = stringResource(R.string.transfer_qr_pairing_scanned),
                            subtitle = "",
                            isSending = false,
                            progress = 1f,
                        ),
                    )
                } else {
                    QrCameraReader(
                        onText = { text ->
                            if (!scanSession.isOpen || delivered) {
                                true
                            } else if (text.isBlank() || text.length > QrSymbols.MAX_PAIRING_CHARS || !acceptText(text)) {
                                false
                            } else {
                                hitTrigger += 1
                                delivered = true
                                onText(text)
                                true
                            }
                        },
                        aimingHint = stringResource(R.string.transfer_qr_aim_pairing),
                        hitTrigger = hitTrigger,
                        scanSession = scanSession,
                    )
                }
            }
        }
        QrAction(R.string.transfer_qr_exit_scanner, enabled = scanSession.isOpen) {
            if (!scanSession.isOpen) return@QrAction
            scanSession.close()
            onClose()
        }
    }
}

private sealed interface QrSendUiState {
    data object Preparing : QrSendUiState
    data class Failed(@param:StringRes val messageRes: Int) : QrSendUiState
    data class Ready(val frames: List<ImageBitmap>) : QrSendUiState
}

@Composable
private fun SendQrPackage(payload: TransferPayload) {
    val reducedMotion = LocalReducedMotion.current
    val maxBytes = minOf(QrTransferFrames.MAX_BYTES, TransferPayload.MAX_BYTES)
    val uiState: QrSendUiState = if (payload.size !in 1..maxBytes) {
        QrSendUiState.Failed(
            if (payload.size == 0) R.string.transfer_qr_encode_failed else R.string.transfer_qr_too_large,
        )
    } else {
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
            frames == null -> QrSendUiState.Preparing
            frames.isEmpty() -> QrSendUiState.Failed(R.string.transfer_qr_encode_failed)
            else -> QrSendUiState.Ready(frames)
        }
    }

    AnimatedContent(
        targetState = uiState,
        contentKey = {
            when (it) {
                QrSendUiState.Preparing -> "preparing"
                is QrSendUiState.Failed -> "failed-${it.messageRes}"
                is QrSendUiState.Ready -> "ready-${it.frames.size}"
            }
        },
        transitionSpec = { DawnMotionTokens.cardTabTransform(reducedMotion) },
        label = "qrSendStage",
    ) { state ->
        val stageModifier = if (state == uiState) Modifier
        else Modifier.clearAndSetSemantics { hideFromAccessibility() }
        Column(
            modifier = stageModifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (state) {
                QrSendUiState.Preparing -> TransferHeroStage(
                    spec = TransferHeroSpec(
                        mode = TransferStageMode.CONNECTING,
                        glyph = TransferHeroGlyph.QR,
                        tone = TransferTone.AMBER,
                        pillKind = TransferPillKind.SPIN,
                        pillText = stringResource(R.string.transfer_qr_title),
                        title = stringResource(R.string.transfer_qr_preparing),
                        subtitle = "",
                        isSending = true,
                    ),
                )
                is QrSendUiState.Failed -> TransferHeroStage(
                    spec = TransferHeroSpec(
                        mode = TransferStageMode.ERROR,
                        glyph = TransferHeroGlyph.ERROR,
                        tone = TransferTone.ERROR,
                        pillKind = TransferPillKind.WARN,
                        pillText = stringResource(R.string.transfer_qr_title),
                        title = stringResource(state.messageRes),
                        subtitle = "",
                        isSending = true,
                    ),
                )
                is QrSendUiState.Ready -> ShowQrFrames(state.frames)
            }
        }
    }
}

@Composable
private fun ShowQrFrames(frames: List<ImageBitmap>) {
    val reducedMotion = LocalReducedMotion.current
    val surfaces = rememberDawnSettingsSurfacePalette()
    val amberColors = dawnGlyphColors(DawnGlyphTone.Amber)
    val scheme = MaterialTheme.colorScheme
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    var index by remember(frames) { mutableIntStateOf(0) }
    var paused by remember(frames) { mutableStateOf(false) }
    var resetTick by remember(frames) { mutableIntStateOf(0) }
    val dwellProgress = remember(frames) { Animatable(0f) }

    if (frames.size > 1) {
        val dwellGeneration = resetTick
        LaunchedEffect(frames, lifecycle, paused, dwellGeneration) {
            if (paused) return@LaunchedEffect
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    // 给相机留出稳定的对焦和采样窗口，按真实时长切帧。
                    delay(FRAME_INTERVAL_MS)
                    // 用户操作可能已改变状态，而旧计时协程还未因重组取消。
                    if (paused || dwellGeneration != resetTick) return@repeatOnLifecycle
                    index = (index + 1) % frames.size
                }
            }
        }
        LaunchedEffect(frames, lifecycle, paused, resetTick, index, reducedMotion) {
            dwellProgress.snapTo(0f)
            if (paused || reducedMotion) return@LaunchedEffect
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                dwellProgress.snapTo(0f)
                dwellProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(FRAME_INTERVAL_MS.toInt(), easing = LinearEasing),
                )
            }
        }
    }

    // 柔和亮度提示胶囊
    Surface(
        shape = CircleShape,
        color = surfaces.block,
        contentColor = surfaces.onSurface,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.BrightnessHigh,
                contentDescription = null,
                tint = amberColors.contentColor,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = stringResource(R.string.transfer_motion_qr_brightness_hint),
                style = MaterialTheme.typography.labelMedium,
                color = scheme.onSurfaceVariant,
            )
        }
    }

    Text(
        text = stringResource(if (frames.size == 1) R.string.transfer_qr_show_static else R.string.transfer_qr_show_loop),
        style = MaterialTheme.typography.bodyMedium,
        color = scheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(horizontal = 8.dp),
    )

    // 仅美化二维码外围哑光卡片托底，QR 本体严禁加任何遮罩、渐变、圆角裁切或缩放动画。
    Surface(
        modifier = Modifier.widthIn(max = 352.dp).fillMaxWidth(),
        shape = RoundedCornerShape(DawnDesignTokens.RadiusCard),
        color = surfaces.block,
        contentColor = surfaces.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (frames.size > 1) {
                Surface(
                    shape = CircleShape,
                    color = surfaces.inset,
                    contentColor = surfaces.onSurface,
                ) {
                    Text(
                        text = stringResource(R.string.transfer_qr_frame_position, index + 1, frames.size),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                        style = MaterialTheme.typography.labelMedium.tabularNumbers(),
                        fontWeight = FontWeight.SemiBold,
                        color = surfaces.onSurface,
                    )
                }
            }

            QrImage(frames[index], R.string.transfer_qr_package_code)

            if (frames.size > 1) {
                // 900ms 帧停留微进度条，仅通过 Draw 阶段 scaleX 驱动，不触碰二维码像素。
                Box(
                    modifier = Modifier
                        .widthIn(max = 320.dp)
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(surfaces.inset),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = if (paused || reducedMotion) 0f else dwellProgress.value.coerceIn(0f, 1f)
                                transformOrigin = TransformOrigin(0f, 0.5f)
                            }
                            .background(scheme.primary, CircleShape),
                    )
                }

                if (frames.size <= COMPACT_MATRIX_LIMIT) {
                    QrFrameTrack(
                        count = frames.size,
                        activeIndex = index,
                        onSelect = { target ->
                            index = target
                            resetTick += 1
                        },
                    )
                } else {
                    TransferProgressBar(
                        progress = (index + 1f) / frames.size.toFloat(),
                        leftLabel = stringResource(R.string.transfer_qr_frame_position, index + 1, frames.size),
                        rightLabel = stringResource(R.string.transfer_motion_qr_matrix_count, index + 1, frames.size),
                        tone = TransferTone.PRIMARY,
                        completed = paused,
                    )
                }
            }
        }
    }

    if (frames.size > 1) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(
                onClick = {
                    paused = !paused
                    resetTick += 1
                },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Icon(
                    imageVector = if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    stringResource(
                        if (paused) R.string.transfer_motion_qr_resume else R.string.transfer_motion_qr_pause,
                    ),
                )
            }
            TextButton(
                onClick = {
                    index = (index + 1) % frames.size
                    resetTick += 1
                },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.SkipNext,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.transfer_motion_qr_next_frame))
            }
        }
    }
}

/** 可点击定位的多帧循环胶囊点阵，每个触控区域至少为 48dp × 48dp。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QrFrameTrack(
    count: Int,
    activeIndex: Int,
    onSelect: (Int) -> Unit,
) {
    val reducedMotion = LocalReducedMotion.current
    val surfaces = rememberDawnSettingsSurfacePalette()
    val primary = MaterialTheme.colorScheme.primary
    val sizeSpec = if (reducedMotion) snap() else DawnMotionTokens.smoothSpring<androidx.compose.ui.unit.Dp>()

    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        for (frameIdx in 0 until count) {
            val isActive = frameIdx == activeIndex
            val pillWidth by animateDpAsState(
                targetValue = if (isActive) 22.dp else 10.dp,
                animationSpec = sizeSpec,
                label = "qrTrackPillW$frameIdx",
            )
            val pillColor by animateColorAsState(
                targetValue = if (isActive) primary else surfaces.inset,
                animationSpec = DawnMotionTokens.quickColorTween(reducedMotion),
                label = "qrTrackPillC$frameIdx",
            )
            val itemDescription = stringResource(R.string.transfer_qr_frame_position, frameIdx + 1, count)
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(DawnDesignTokens.RadiusSmall))
                    .semantics {
                        contentDescription = itemDescription
                        selected = isActive
                    }
                    .clickable(role = Role.Button) { onSelect(frameIdx) },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .width(pillWidth)
                        .height(8.dp)
                        .background(pillColor, CircleShape),
                )
            }
        }
    }
}

@Composable
private fun ReceiveQrPackage(session: TransferTransportSession, isClosed: () -> Boolean) {
    val reducedMotion = LocalReducedMotion.current
    val assembler = remember(session) { QrTransferFrames.Assembler(TransferPayload.MAX_BYTES) }
    var progress by remember(session) { mutableStateOf<QrTransferFrames.Scan.Progress?>(null) }
    var lastProgress by remember(session) { mutableStateOf<QrTransferFrames.Scan.Progress?>(null) }
    var receivedIndices by remember(session) { mutableStateOf<Set<Int>>(emptySet()) }
    var lastHitIndex by remember(session) { mutableStateOf<Int?>(null) }
    var hitTrigger by remember(session) { mutableIntStateOf(0) }
    var finalMessage by remember(session) { mutableStateOf<Int?>(null) }
    DisposableEffect(assembler) { onDispose { assembler.reset() } }

    SideEffect {
        if (progress != null) lastProgress = progress
    }

    val result = finalMessage
    AnimatedContent(
        targetState = result,
        transitionSpec = {
            DawnMotionTokens.cardStepTransform(
                forward = targetState != null,
                reducedMotion = reducedMotion,
            )
        },
        label = "qrReceiveStage",
    ) { displayedResult ->
        val stageModifier = if (displayedResult == result) Modifier
        else Modifier.clearAndSetSemantics { hideFromAccessibility() }
        Column(
            modifier = stageModifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (displayedResult == null) {
                QrCameraReader(
                    onText = { text ->
                        if (isClosed() || finalMessage != null) {
                            true
                        } else {
                            when (val scan = assembler.add(text)) {
                                QrTransferFrames.Scan.Ignored -> false
                                is QrTransferFrames.Scan.Progress -> {
                                    progress = scan
                                    receivedIndices = assembler.receivedFrameIndices()
                                    lastHitIndex = assembler.lastReceivedFrameIndex()
                                    hitTrigger += 1
                                    false
                                }
                                QrTransferFrames.Scan.Corrupt -> {
                                    finalMessage = R.string.transfer_qr_corrupt
                                    true
                                }
                                is QrTransferFrames.Scan.Complete -> {
                                    // Complete 后 Assembler 已清空 active，补齐满格记录供完成瞬间保持一致。
                                    val total = progress?.total ?: 1
                                    receivedIndices = (0 until total).toSet()
                                    lastHitIndex = assembler.lastReceivedFrameIndex()
                                    hitTrigger += 1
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
                    hitTrigger = hitTrigger,
                )
                DawnUnfold(expanded = progress != null) {
                    val snapshot = progress ?: lastProgress
                    if (snapshot != null) {
                        val a11yProgress = stringResource(R.string.transfer_qr_progress, snapshot.received, snapshot.total)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics {
                                    liveRegion = LiveRegionMode.Polite
                                    contentDescription = a11yProgress
                                },
                        ) {
                            if (snapshot.total <= COMPACT_MATRIX_LIMIT) {
                                QrChunkMatrixCard(
                                    total = snapshot.total,
                                    received = snapshot.received,
                                    receivedIndices = receivedIndices,
                                    lastHitIndex = lastHitIndex,
                                    hitTrigger = hitTrigger,
                                )
                            } else {
                                TransferProgressBar(
                                    progress = snapshot.received.toFloat() / snapshot.total.toFloat(),
                                    leftLabel = stringResource(R.string.transfer_motion_qr_matrix_title),
                                    rightLabel = a11yProgress,
                                    tone = TransferTone.TEAL,
                                    completed = snapshot.received >= snapshot.total,
                                )
                            }
                        }
                    }
                }
            } else {
                val isSuccess = displayedResult == R.string.transfer_qr_received
                TransferHeroStage(
                    spec = TransferHeroSpec(
                        mode = if (isSuccess) TransferStageMode.SUCCESS else TransferStageMode.ERROR,
                        glyph = if (isSuccess) TransferHeroGlyph.CHECK else TransferHeroGlyph.ERROR,
                        tone = if (isSuccess) TransferTone.TEAL else TransferTone.ERROR,
                        pillKind = if (isSuccess) TransferPillKind.CHECK else TransferPillKind.WARN,
                        pillText = stringResource(R.string.transfer_qr_title),
                        title = stringResource(displayedResult),
                        subtitle = "",
                        isSending = false,
                        progress = if (isSuccess) 1f else 0f,
                    ),
                )
            }
        }
    }

    if (result != R.string.transfer_qr_received && (progress != null || result != null)) {
        QrAction(R.string.transfer_qr_restart) {
            assembler.reset()
            progress = null
            lastProgress = null
            receivedIndices = emptySet()
            lastHitIndex = null
            hitTrigger = 0
            finalMessage = null
        }
    }
}

/** 离线帧收齐位图矩阵（最多 16 帧，每行最多 8 格），最新命中格触发短促弹性微弹。 */
@Composable
private fun QrChunkMatrixCard(
    total: Int,
    received: Int,
    receivedIndices: Set<Int>,
    lastHitIndex: Int?,
    hitTrigger: Int,
) {
    val reducedMotion = LocalReducedMotion.current
    val surfaces = rememberDawnSettingsSurfacePalette()
    val tealColor = dawnGlyphColors(DawnGlyphTone.Teal).contentColor
    val hitScale = remember { Animatable(1f) }

    LaunchedEffect(hitTrigger, lastHitIndex) {
        if (reducedMotion || hitTrigger <= 0 || lastHitIndex == null) {
            hitScale.snapTo(1f)
            return@LaunchedEffect
        }
        hitScale.snapTo(1f)
        hitScale.animateTo(
            targetValue = 1f,
            animationSpec = keyframes {
                durationMillis = 260
                1f at 0
                1.18f at 80
                0.96f at 165
                1f at 260
            },
        )
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(DawnDesignTokens.RadiusCard),
        color = surfaces.block,
        contentColor = surfaces.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.transfer_motion_qr_matrix_title),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = surfaces.onSurface,
                )
                Text(
                    text = stringResource(R.string.transfer_motion_qr_matrix_count, received, total),
                    style = MaterialTheme.typography.labelLarge.tabularNumbers(),
                    fontWeight = FontWeight.SemiBold,
                    color = tealColor,
                )
            }

            val rows = (0 until total).chunked(MATRIX_COLUMNS)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                rows.forEach { rowIndices ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        rowIndices.forEach { frameIdx ->
                            val isReceived = frameIdx in receivedIndices
                            val isLastHit = isReceived && frameIdx == lastHitIndex
                            val cellColor by animateColorAsState(
                                targetValue = if (isReceived) tealColor else surfaces.inset,
                                animationSpec = DawnMotionTokens.quickColorTween(reducedMotion),
                                label = "qrMatrixCellColor$frameIdx",
                            )
                            val checkTint = if (tealColor.luminance() > 0.5f) surfaces.page else ComposeColor.White
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(34.dp)
                                    .graphicsLayer {
                                        if (isLastHit) {
                                            scaleX = hitScale.value
                                            scaleY = hitScale.value
                                        }
                                    }
                                    .background(cellColor, RoundedCornerShape(DawnDesignTokens.RadiusSmall)),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (isReceived) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = checkTint,
                                        modifier = Modifier.size(16.dp),
                                    )
                                } else {
                                    Text(
                                        text = "${frameIdx + 1}",
                                        style = MaterialTheme.typography.labelSmall.tabularNumbers(),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        repeat(MATRIX_COLUMNS - rowIndices.size) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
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
private fun QrAction(@StringRes label: Int, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick = onClick, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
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
