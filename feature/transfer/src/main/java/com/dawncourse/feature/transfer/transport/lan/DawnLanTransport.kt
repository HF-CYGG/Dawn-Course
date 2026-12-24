package com.dawncourse.feature.transfer.transport.lan

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.dawncourse.core.ui.components.DawnGroupCard
import com.dawncourse.core.ui.components.DawnTopBarScaffold
import com.dawncourse.core.ui.components.DawnUnfold
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.feature.transfer.R
import com.dawncourse.feature.transfer.TransferReceiptStage
import com.dawncourse.feature.transfer.TransferTransportSession
import com.dawncourse.feature.transfer.transport.qr.DawnPairingQrCode
import com.dawncourse.feature.transfer.transport.qr.DawnPairingQrScanner
import com.dawncourse.feature.transfer.transport.qr.QrScanSession
import com.dawncourse.feature.transfer.transport.ui.TransferHeroGlyph
import com.dawncourse.feature.transfer.transport.ui.TransferHeroSpec
import com.dawncourse.feature.transfer.transport.ui.TransferHeroStage
import com.dawncourse.feature.transfer.transport.ui.TransferPillKind
import com.dawncourse.feature.transfer.transport.ui.TransferProgressBar
import com.dawncourse.feature.transfer.transport.ui.TransferReceiptTimeline
import com.dawncourse.feature.transfer.transport.ui.TransferStageMode
import com.dawncourse.feature.transfer.transport.ui.TransferTone
import kotlin.math.roundToInt

/** 课表互传路由的局域网入口。退出时取消配对或传输，已接管的独立回执由路由关闭。 */
@Composable
fun DawnLanTransport(session: TransferTransportSession) {
    val context = LocalContext.current.applicationContext
    val reducedMotion = LocalReducedMotion.current
    val outgoing = session.outgoing
    val isSending = outgoing != null
    val state = remember(session) { LanProgressState() }
    val status by state.status.collectAsState()
    var allowed by remember(session) { mutableStateOf(hasLanPermission(context)) }
    var generation by remember(session) { mutableStateOf(0) }
    var scanSession by remember(session) { mutableStateOf<QrScanSession?>(null) }
    var manual by remember(session) { mutableStateOf(false) }
    var typed by remember(session) { mutableStateOf("") }
    var request by remember(session) { mutableStateOf<String?>(null) }

    // 缓存最近一次非空状态值，确保 DawnUnfold 收起动画期间内容不闪空。
    var lastPairingText by remember(session) { mutableStateOf("") }
    var lastProgress by remember(session) { mutableFloatStateOf(0f) }
    var lastReceipt by remember(session) { mutableStateOf(LanStatus.Receipt(null, ended = false)) }

    val currentStatus = status
    if (currentStatus is LanStatus.Pairing) {
        lastPairingText = currentStatus.text
    }
    if (currentStatus is LanStatus.Moving) {
        lastProgress = currentStatus.progress.coerceIn(0f, 1f)
    }
    if (currentStatus is LanStatus.Receipt) {
        lastReceipt = currentStatus
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        allowed = granted || hasLanPermission(context)
    }

    LaunchedEffect(session, allowed, generation) {
        if (allowed && outgoing != null) {
            state.update(LanStatus.Starting)
            runLan(state::update) { sendLan(context, outgoing, state::update) }
        }
    }
    LaunchedEffect(session, allowed, request) {
        val code = request ?: return@LaunchedEffect
        if (!allowed || outgoing != null) return@LaunchedEffect
        state.update(LanStatus.Connecting)
        try {
            runLan(state::update) { receiveLan(context, code, session, state::update) }
        } finally {
            request = null
        }
    }

    fun stopScanning() {
        scanSession?.close()
        scanSession = null
    }

    DisposableEffect(session) {
        onDispose { stopScanning() }
    }

    fun connect(code: String) {
        if (request != null) return
        stopScanning()
        typed = ""
        request = code.trim()
    }

    val activeScanner = scanSession.takeIf { allowed }
    val networkHint = if (Build.VERSION.SDK_INT >= LAN_HOTSPOT_HOST_API) {
        R.string.transfer_lan_network_hint
    } else {
        R.string.transfer_lan_network_hint_legacy
    }
    val heroSpec = rememberLanHeroSpec(
        allowed = allowed,
        isSending = isSending,
        status = currentStatus,
        hasRequest = request != null,
        networkHintRes = networkHint,
    )

    BackHandler(enabled = activeScanner != null, onBack = ::stopScanning)
    DawnTopBarScaffold(
        title = stringResource(if (isSending) R.string.transfer_lan_send else R.string.transfer_lan_receive),
        onBack = { if (scanSession != null) stopScanning() else session.close() },
    ) {
        Column(
            Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            AnimatedContent(
                targetState = activeScanner,
                transitionSpec = {
                    DawnMotionTokens.cardStepTransform(forward = targetState != null, reducedMotion = reducedMotion)
                },
                label = "lanScannerTransition",
            ) { scanner ->
                // 离场阶段隐藏旧视图辅助语义，避免扫码页与连接卡片同时被读屏聚焦。
                val slotModifier = if (scanner !== activeScanner) {
                    Modifier.clearAndSetSemantics { hideFromAccessibility() }
                } else {
                    Modifier
                }
                Box(slotModifier) {
                    if (scanner != null) {
                        DawnPairingQrScanner(
                            scanSession = scanner,
                            onText = { text -> if (scanSession === scanner && allowed) connect(text) },
                            onClose = { if (scanSession === scanner) stopScanning() },
                        )
                    } else {
                        DawnGroupCard(title = stringResource(R.string.transfer_lan_connection)) {
                            Column(
                                Modifier.fillMaxWidth().padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                TransferHeroStage(spec = heroSpec)

                                // 发送配对二维码与手动配对串平滑折展。
                                val showPairing = allowed && isSending && currentStatus is LanStatus.Pairing
                                DawnUnfold(expanded = showPairing) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        if (lastPairingText.isNotEmpty()) {
                                            DawnPairingQrCode(lastPairingText, Modifier.fillMaxWidth())
                                        }
                                        TextButton(
                                            onClick = { manual = !manual },
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) {
                                            Text(
                                                stringResource(
                                                    if (manual) R.string.transfer_lan_hide_code else R.string.transfer_lan_show_code,
                                                ),
                                            )
                                        }
                                        DawnUnfold(expanded = manual && lastPairingText.isNotEmpty()) {
                                            SelectionContainer {
                                                Text(
                                                    text = lastPairingText,
                                                    style = MaterialTheme.typography.bodyMedium.copy(
                                                        fontFamily = FontFamily.Monospace,
                                                        textDirection = TextDirection.Ltr,
                                                    ),
                                                )
                                            }
                                        }
                                    }
                                }

                                // 共享传输进度条槽位：收发两端共用同一实例避免跳变。
                                val showProgress = allowed && currentStatus is LanStatus.Moving
                                DawnUnfold(expanded = showProgress) {
                                    val percent = (lastProgress * 100f).roundToInt()
                                    TransferProgressBar(
                                        progress = lastProgress,
                                        leftLabel = stringResource(R.string.transfer_lan_transferring),
                                        rightLabel = stringResource(R.string.transfer_motion_percent, percent),
                                        tone = TransferTone.PRIMARY,
                                        completed = lastProgress >= 1f,
                                    )
                                }

                                // 发送端四步回执时间线与连接结束提示。
                                val showReceipt = allowed && isSending && currentStatus is LanStatus.Receipt
                                DawnUnfold(expanded = showReceipt) {
                                    val receiptSnapshot = lastReceipt
                                    val receiptStage = receiptSnapshot.stage
                                    val (step, locked, rejected) = receiptTimelineState(receiptStage)
                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        TransferReceiptTimeline(
                                            activeStep = step,
                                            locked = locked,
                                            rejected = rejected,
                                        )
                                        if (receiptSnapshot.ended &&
                                            receiptStage != null &&
                                            !LanWire.terminal(receiptStage)
                                        ) {
                                            LanMessage(R.string.transfer_lan_receipt_ended)
                                        }
                                    }
                                }

                                // 接收端扫码与手动配对输入区，发起连接后平滑收起。
                                val showReceiveEntry = allowed && !isSending && request == null
                                DawnUnfold(expanded = showReceiveEntry) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        LanButton(R.string.transfer_lan_scan) {
                                            if (scanSession == null && request == null && allowed) {
                                                scanSession = QrScanSession()
                                            }
                                        }
                                        OutlinedTextField(
                                            value = typed,
                                            onValueChange = { if (it.length <= LanPairing.TEXT_LENGTH + 8) typed = it },
                                            modifier = Modifier.fillMaxWidth(),
                                            label = { Text(stringResource(R.string.transfer_lan_code)) },
                                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                                fontFamily = FontFamily.Monospace,
                                                textDirection = TextDirection.Ltr,
                                            ),
                                            keyboardOptions = KeyboardOptions(
                                                keyboardType = KeyboardType.Ascii,
                                                autoCorrectEnabled = false,
                                            ),
                                        )
                                        TextButton(
                                            onClick = { connect(typed) },
                                            enabled = typed.isNotBlank(),
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) {
                                            Text(stringResource(R.string.transfer_lan_connect))
                                        }
                                    }
                                }

                                // 权限授权与失败/回执结束后的重试主操作按钮。
                                val primaryAction = when {
                                    !allowed -> LanPrimaryAction.ALLOW
                                    isSending && currentStatus is LanStatus.Failed ->
                                        if (currentStatus.reason == LanFailure.NO_LINK) {
                                            LanPrimaryAction.RETRY_LINK
                                        } else {
                                            LanPrimaryAction.RETRY
                                        }
                                    isSending && currentStatus is LanStatus.Receipt &&
                                        currentStatus.ended &&
                                        currentStatus.stage != TransferReceiptStage.IMPORTED ->
                                        LanPrimaryAction.RETRY
                                    else -> LanPrimaryAction.NONE
                                }
                                AnimatedContent(
                                    targetState = primaryAction,
                                    transitionSpec = { DawnMotionTokens.cardMicroFadeTransform(reducedMotion) },
                                    label = "lanPrimaryAction",
                                ) { action ->
                                    when (action) {
                                        LanPrimaryAction.ALLOW -> LanButton(R.string.transfer_lan_allow) {
                                            permission.launch(LAN_PERMISSION)
                                        }
                                        LanPrimaryAction.RETRY_LINK -> LanButton(R.string.transfer_lan_retry_link) {
                                            manual = false
                                            generation += 1
                                        }
                                        LanPrimaryAction.RETRY -> LanButton(R.string.transfer_lan_retry) {
                                            manual = false
                                            generation += 1
                                        }
                                        LanPrimaryAction.NONE -> Unit
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private enum class LanPrimaryAction {
    NONE,
    ALLOW,
    RETRY_LINK,
    RETRY,
}

@Composable
private fun rememberLanHeroSpec(
    allowed: Boolean,
    isSending: Boolean,
    status: LanStatus,
    hasRequest: Boolean,
    @StringRes networkHintRes: Int,
): TransferHeroSpec {
    val networkHint = stringResource(networkHintRes)
    if (!allowed) {
        return TransferHeroSpec(
            mode = TransferStageMode.ERROR,
            glyph = TransferHeroGlyph.WIFI,
            tone = TransferTone.AMBER,
            pillKind = TransferPillKind.WARN,
            pillText = stringResource(R.string.transfer_lan_connection),
            title = stringResource(R.string.transfer_lan_permission),
            subtitle = networkHint,
            isSending = isSending,
        )
    }

    // 接收端未发起连接且无错误时保持待命态，避免误展示发送端的 Starting 文案。
    if (!isSending && !hasRequest && status !is LanStatus.Failed) {
        return TransferHeroSpec(
            mode = TransferStageMode.IDLE,
            glyph = TransferHeroGlyph.WIFI,
            tone = TransferTone.PRIMARY,
            pillKind = TransferPillKind.DOT,
            pillText = stringResource(R.string.transfer_lan_receive),
            title = stringResource(R.string.transfer_lan_receive_hint),
            subtitle = networkHint,
            isSending = false,
        )
    }

    return when (status) {
        LanStatus.Starting -> TransferHeroSpec(
            mode = TransferStageMode.CONNECTING,
            glyph = TransferHeroGlyph.WIFI,
            tone = TransferTone.PRIMARY,
            pillKind = TransferPillKind.SPIN,
            pillText = stringResource(if (isSending) R.string.transfer_lan_send else R.string.transfer_lan_receive),
            title = stringResource(R.string.transfer_lan_starting),
            subtitle = networkHint,
            isSending = isSending,
        )
        LanStatus.Connecting -> TransferHeroSpec(
            mode = TransferStageMode.CONNECTING,
            glyph = TransferHeroGlyph.WIFI,
            tone = TransferTone.PRIMARY,
            pillKind = TransferPillKind.SPIN,
            pillText = stringResource(R.string.transfer_lan_connection),
            title = stringResource(R.string.transfer_lan_connecting),
            subtitle = networkHint,
            isSending = isSending,
        )
        is LanStatus.Pairing -> TransferHeroSpec(
            mode = TransferStageMode.SONAR_OUT,
            glyph = TransferHeroGlyph.WIFI,
            tone = TransferTone.PRIMARY,
            pillKind = TransferPillKind.BREATHE,
            pillText = stringResource(R.string.transfer_lan_send),
            title = stringResource(R.string.transfer_lan_send_hint),
            subtitle = networkHint,
            isSending = true,
        )
        is LanStatus.Moving -> {
            val clamped = status.progress.coerceIn(0f, 1f)
            TransferHeroSpec(
                mode = TransferStageMode.PROGRESS,
                glyph = TransferHeroGlyph.WIFI,
                tone = TransferTone.PRIMARY,
                pillKind = TransferPillKind.BREATHE,
                pillText = stringResource(
                    if (isSending) R.string.transfer_motion_sending else R.string.transfer_motion_receiving,
                ),
                title = stringResource(R.string.transfer_lan_transferring),
                subtitle = networkHint,
                isSending = isSending,
                progress = clamped,
            )
        }
        is LanStatus.Receipt -> lanReceiptHeroSpec(status, isSending)
        is LanStatus.Failed -> TransferHeroSpec(
            mode = TransferStageMode.ERROR,
            glyph = TransferHeroGlyph.ERROR,
            tone = TransferTone.ERROR,
            pillKind = TransferPillKind.WARN,
            pillText = stringResource(R.string.transfer_lan_connection),
            title = stringResource(status.reason.messageRes()),
            subtitle = networkHint,
            isSending = isSending,
        )
    }
}

@Composable
private fun lanReceiptHeroSpec(status: LanStatus.Receipt, isSending: Boolean): TransferHeroSpec = when (status.stage) {
    TransferReceiptStage.IMPORTED -> TransferHeroSpec(
        mode = TransferStageMode.SUCCESS,
        glyph = TransferHeroGlyph.CHECK,
        tone = TransferTone.TEAL,
        pillKind = TransferPillKind.CHECK,
        pillText = stringResource(R.string.transfer_motion_step_imported),
        title = stringResource(R.string.transfer_lan_imported),
        subtitle = "",
        isSending = isSending,
        progress = 1f,
    )
    TransferReceiptStage.REJECTED -> TransferHeroSpec(
        mode = TransferStageMode.ERROR,
        glyph = TransferHeroGlyph.ERROR,
        tone = TransferTone.ERROR,
        pillKind = TransferPillKind.WARN,
        pillText = stringResource(R.string.transfer_motion_step_rejected),
        title = stringResource(R.string.transfer_lan_rejected),
        subtitle = "",
        isSending = isSending,
    )
    TransferReceiptStage.LOCKED -> TransferHeroSpec(
        mode = TransferStageMode.WARNING,
        glyph = TransferHeroGlyph.LOCK,
        tone = TransferTone.AMBER,
        pillKind = TransferPillKind.WARN,
        pillText = stringResource(R.string.transfer_motion_step_locked),
        title = stringResource(R.string.transfer_lan_locked),
        subtitle = if (status.ended) stringResource(R.string.transfer_lan_receipt_ended) else "",
        isSending = isSending,
    )
    null -> TransferHeroSpec(
        mode = if (status.ended) TransferStageMode.IDLE else TransferStageMode.CONNECTING,
        glyph = TransferHeroGlyph.SHIELD,
        tone = if (status.ended) TransferTone.AMBER else TransferTone.TEAL,
        pillKind = if (status.ended) TransferPillKind.DOT else TransferPillKind.SPIN,
        pillText = stringResource(R.string.transfer_motion_receipt_title),
        title = stringResource(if (status.ended) R.string.transfer_lan_unconfirmed else R.string.transfer_lan_wait_receipt),
        subtitle = "",
        isSending = isSending,
    )
    TransferReceiptStage.RECEIVED -> TransferHeroSpec(
        mode = if (status.ended) TransferStageMode.IDLE else TransferStageMode.CONNECTING,
        glyph = TransferHeroGlyph.SHIELD,
        tone = TransferTone.TEAL,
        pillKind = if (status.ended) TransferPillKind.DOT else TransferPillKind.SPIN,
        pillText = stringResource(R.string.transfer_motion_step_received),
        title = stringResource(R.string.transfer_lan_received),
        subtitle = if (status.ended) stringResource(R.string.transfer_lan_receipt_ended) else "",
        isSending = isSending,
    )
    TransferReceiptStage.VERIFIED -> TransferHeroSpec(
        mode = if (status.ended) TransferStageMode.IDLE else TransferStageMode.CONNECTING,
        glyph = TransferHeroGlyph.SHIELD,
        tone = TransferTone.TEAL,
        pillKind = if (status.ended) TransferPillKind.DOT else TransferPillKind.SPIN,
        pillText = stringResource(R.string.transfer_motion_step_verified),
        title = stringResource(R.string.transfer_lan_verified),
        subtitle = if (status.ended) stringResource(R.string.transfer_lan_receipt_ended) else "",
        isSending = isSending,
    )
}

/** 将回执阶段映射为四步时间线的 `(activeStep, locked, rejected)` 三元组。 */
private fun receiptTimelineState(stage: TransferReceiptStage?): Triple<Int, Boolean, Boolean> = when (stage) {
    null -> Triple(0, false, false)
    TransferReceiptStage.RECEIVED -> Triple(1, false, false)
    TransferReceiptStage.LOCKED -> Triple(2, true, false)
    TransferReceiptStage.VERIFIED -> Triple(2, false, false)
    TransferReceiptStage.IMPORTED -> Triple(3, false, false)
    TransferReceiptStage.REJECTED -> Triple(2, false, true)
}

@StringRes
private fun LanFailure.messageRes(): Int = when (this) {
    LanFailure.PERMISSION -> R.string.transfer_lan_permission
    LanFailure.NO_LINK -> R.string.transfer_lan_no_link
    LanFailure.INVALID_PAIRING -> R.string.transfer_lan_invalid_code
    LanFailure.WRONG_NETWORK -> R.string.transfer_lan_wrong_network
    LanFailure.CONNECTION -> R.string.transfer_lan_unreachable
    LanFailure.IDENTITY -> R.string.transfer_lan_identity
    LanFailure.EXPIRED -> R.string.transfer_lan_expired
    LanFailure.INVALID_PACKAGE -> R.string.transfer_lan_invalid_package
    LanFailure.BUSY -> R.string.transfer_lan_busy
}

@Composable
private fun LanMessage(@StringRes message: Int, error: Boolean = false) {
    Text(
        stringResource(message),
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
private fun LanButton(@StringRes label: Int, onClick: () -> Unit) {
    Button(onClick = onClick, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(label))
    }
}
