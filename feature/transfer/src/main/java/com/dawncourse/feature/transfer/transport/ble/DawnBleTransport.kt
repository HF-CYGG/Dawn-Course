package com.dawncourse.feature.transfer.transport.ble

import android.bluetooth.BluetoothAdapter
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.dawncourse.core.ui.components.DawnActionDialog
import com.dawncourse.core.ui.components.DawnGlyphTone
import com.dawncourse.core.ui.components.DawnGroupCard
import com.dawncourse.core.ui.components.DawnTopBarScaffold
import com.dawncourse.core.ui.components.DawnUnfold
import com.dawncourse.core.ui.components.dawnGlyphColors
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.core.ui.theme.rememberDawnSettingsSurfacePalette
import com.dawncourse.core.ui.theme.tabularNumbers
import com.dawncourse.feature.transfer.R
import com.dawncourse.feature.transfer.TransferTransportSession
import com.dawncourse.feature.transfer.transport.qr.DawnPairingQrCode
import com.dawncourse.feature.transfer.transport.qr.DawnPairingQrScanner
import com.dawncourse.feature.transfer.transport.qr.QrScanSession
import com.dawncourse.feature.transfer.transport.ui.TransferBlePeerRing
import com.dawncourse.feature.transfer.transport.ui.TransferHeroGlyph
import com.dawncourse.feature.transfer.transport.ui.TransferHeroSpec
import com.dawncourse.feature.transfer.transport.ui.TransferHeroStage
import com.dawncourse.feature.transfer.transport.ui.TransferInvalidShakeBox
import com.dawncourse.feature.transfer.transport.ui.TransferPillKind
import com.dawncourse.feature.transfer.transport.ui.TransferProgressBar
import com.dawncourse.feature.transfer.transport.ui.TransferStageMode
import com.dawncourse.feature.transfer.transport.ui.TransferTone
import kotlin.math.roundToInt

/** 挂载原生 BLE 发送或接收页。路由接管的收件回执由自身截止时间与前台生命周期约束。 */
@Composable
fun DawnBleTransport(session: TransferTransportSession) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val reducedMotion = LocalReducedMotion.current
    val outgoing = session.outgoing
    val isSending = outgoing != null
    val permissions = remember(outgoing) { blePermissions(isSending) }
    var sender by remember(session) { mutableStateOf<BleSendService?>(null) }
    var receiver by remember(session) { mutableStateOf<BleReceiveService?>(null) }
    var displayTicket by remember(session) { mutableStateOf(false) }
    var scanSession by remember(session) { mutableStateOf<QrScanSession?>(null) }
    var enterTicket by remember(session) { mutableStateOf(false) }
    var environmentRevision by remember(session) { mutableIntStateOf(0) }

    // 缓存最近有效进度与接收设备列表，避免 DawnUnfold 收起动画期间闪烁空白。
    var lastDownloadProgress by remember(session) { mutableFloatStateOf(0f) }
    var lastPeers by remember(session) { mutableStateOf<List<BlePeerStatus>>(emptyList()) }
    var lastTotal by remember(session) { mutableIntStateOf(0) }

    val requestPermissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        environmentRevision++
    }
    val blocker = remember(context, permissions, environmentRevision) {
        when {
            !context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) || bleAdapter(context) == null ->
                R.string.transfer_ble_unsupported
            !bleGranted(context, permissions) ->
                if (!isSending && android.os.Build.VERSION.SDK_INT < 31) R.string.transfer_ble_location_permission
                else R.string.transfer_ble_nearby_permission
            !bleEnabled(bleAdapter(context)) -> R.string.transfer_ble_bluetooth_off
            !isSending && !bleLocationReady(context) -> R.string.transfer_ble_location_off
            isSending && !supportsAdvertising(context) -> R.string.transfer_ble_no_advertiser
            else -> null
        }
    }

    fun stopScanning() {
        scanSession?.close()
        scanSession = null
    }

    DisposableEffect(context, lifecycle, session) {
        val watch = bleWatchAdapter(context) { state ->
            environmentRevision++
            if (state == BluetoothAdapter.STATE_OFF || state == BluetoothAdapter.STATE_TURNING_OFF) {
                stopScanning()
                enterTicket = false
                displayTicket = false
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> environmentRevision++
                Lifecycle.Event.ON_STOP -> {
                    sender?.close()
                    receiver?.closeTransport()
                    stopScanning()
                    enterTicket = false
                    displayTicket = false
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            stopScanning()
            lifecycle.removeObserver(observer)
            context.unregisterReceiver(watch)
            sender?.close()
            receiver?.closeTransport()
        }
    }

    fun startReceiving(ticket: BleTicket) {
        if (blocker != null || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            ticket.clear()
            return
        }
        receiver?.closeTransport()
        receiver = BleReceiveService(context, lifecycle, ticket, session)
    }

    val sendState = sender?.state?.collectAsState()?.value
    val receiveState = receiver?.state?.collectAsState()?.value
    val state = sendState ?: receiveState ?: BleUiState()

    if (state.status == BleStatus.DOWNLOADING && state.total > 0) {
        lastDownloadProgress = (state.sent / state.total.toFloat()).coerceIn(0f, 1f)
    }
    if (state.peers.isNotEmpty()) {
        lastPeers = state.peers
        lastTotal = state.total
    }

    val activeScanner = scanSession.takeIf { blocker == null }
    val heroSpec = rememberBleHeroSpec(
        blocker = blocker,
        state = state,
        isSending = isSending,
    )

    BackHandler(enabled = activeScanner != null, onBack = ::stopScanning)
    DawnTopBarScaffold(
        title = stringResource(if (isSending) R.string.transfer_ble_send else R.string.transfer_ble_receive),
        onBack = { if (scanSession != null) stopScanning() else session.close() },
    ) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            AnimatedContent(
                targetState = activeScanner,
                transitionSpec = {
                    DawnMotionTokens.cardStepTransform(forward = targetState != null, reducedMotion = reducedMotion)
                },
                label = "bleScannerTransition",
            ) { scanner ->
                // 离场阶段清除辅助语义，防止扫码取景与连接页节点被读屏重复播报。
                val slotModifier = if (scanner !== activeScanner) {
                    Modifier.clearAndSetSemantics { hideFromAccessibility() }
                } else {
                    Modifier
                }
                Box(slotModifier) {
                    if (scanner != null) {
                        DawnPairingQrScanner(
                            scanSession = scanner,
                            onText = { text ->
                                if (scanSession === scanner && blocker == null) {
                                    stopScanning()
                                    BleTicket.parse(text)?.let(::startReceiving)
                                }
                            },
                            onClose = { if (scanSession === scanner) stopScanning() },
                            acceptText = { text ->
                                BleTicket.parse(text)?.let {
                                    it.clear()
                                    true
                                } ?: false
                            },
                        )
                    } else {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            DawnGroupCard(title = stringResource(R.string.transfer_ble_connection)) {
                                Column(
                                    Modifier.fillMaxWidth().padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    TransferHeroStage(spec = heroSpec)

                                    val showDownloadBar = blocker == null &&
                                        state.status == BleStatus.DOWNLOADING &&
                                        state.total > 0
                                    DawnUnfold(expanded = showDownloadBar) {
                                        val percent = (lastDownloadProgress * 100f).roundToInt()
                                        TransferProgressBar(
                                            progress = lastDownloadProgress,
                                            leftLabel = stringResource(R.string.transfer_ble_downloading),
                                            rightLabel = stringResource(R.string.transfer_motion_percent, percent),
                                            tone = TransferTone.PRIMARY,
                                            completed = lastDownloadProgress >= 1f,
                                        )
                                    }

                                    val primaryGroup = when {
                                        blocker != null ->
                                            if (!bleGranted(context, permissions)) BleActionGroup.ALLOW
                                            else BleActionGroup.CHECK
                                        state.status.canStart() ->
                                            if (isSending) BleActionGroup.START_SEND
                                            else BleActionGroup.RECEIVE_ENTRY
                                        state.ticket != null -> BleActionGroup.SHOW_PAIRING
                                        else -> BleActionGroup.NONE
                                    }

                                    AnimatedContent(
                                        targetState = primaryGroup,
                                        transitionSpec = { DawnMotionTokens.cardMicroFadeTransform(reducedMotion) },
                                        label = "blePrimaryActions",
                                    ) { group ->
                                        Column(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            when (group) {
                                                BleActionGroup.ALLOW -> BleAction(R.string.transfer_ble_allow) {
                                                    requestPermissions.launch(permissions)
                                                }
                                                BleActionGroup.CHECK -> BleAction(R.string.transfer_ble_check) {
                                                    environmentRevision++
                                                }
                                                BleActionGroup.START_SEND -> BleAction(R.string.transfer_ble_start_broadcast) {
                                                    val payload = outgoing
                                                    if (payload != null && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                                                        sender?.close()
                                                        sender = BleSendService(context, payload)
                                                    }
                                                }
                                                BleActionGroup.RECEIVE_ENTRY -> {
                                                    BleAction(R.string.transfer_ble_scan) {
                                                        if (scanSession == null && blocker == null) {
                                                            scanSession = QrScanSession()
                                                        }
                                                    }
                                                    BleAction(R.string.transfer_ble_enter) { enterTicket = true }
                                                }
                                                BleActionGroup.SHOW_PAIRING -> BleAction(R.string.transfer_ble_show_pairing) {
                                                    displayTicket = true
                                                }
                                                BleActionGroup.NONE -> Unit
                                            }
                                        }
                                    }

                                    OutlinedButton(
                                        onClick = {
                                            stopScanning()
                                            session.close()
                                        },
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                    ) {
                                        Text(stringResource(R.string.transfer_ble_change_channel))
                                    }
                                }
                            }

                            DawnUnfold(expanded = state.peers.isNotEmpty() && blocker == null) {
                                DawnGroupCard(title = stringResource(R.string.transfer_ble_receivers)) {
                                    Column(
                                        Modifier.fillMaxWidth().padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        lastPeers.forEach { peer ->
                                            PeerStatus(peer, lastTotal)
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
    if (enterTicket && blocker == null) {
        BleTicketEntry(
            onDismiss = { enterTicket = false },
            onTicket = { ticket ->
                enterTicket = false
                startReceiving(ticket)
            },
        )
    }
    val pairing = state.ticket
    if (displayTicket && pairing != null && blocker == null) {
        BleTicketDisplay(pairing.text, onDismiss = { displayTicket = false })
    }
}

private enum class BleActionGroup {
    NONE,
    ALLOW,
    CHECK,
    START_SEND,
    RECEIVE_ENTRY,
    SHOW_PAIRING,
}

@Composable
private fun rememberBleHeroSpec(
    @StringRes blocker: Int?,
    state: BleUiState,
    isSending: Boolean,
): TransferHeroSpec {
    if (blocker != null) {
        return TransferHeroSpec(
            mode = TransferStageMode.ERROR,
            glyph = TransferHeroGlyph.BLUETOOTH,
            tone = TransferTone.AMBER,
            pillKind = TransferPillKind.WARN,
            pillText = stringResource(R.string.transfer_ble_connection),
            title = stringResource(blocker),
            subtitle = "",
            isSending = isSending,
        )
    }

    return when (state.status) {
        BleStatus.IDLE -> TransferHeroSpec(
            mode = TransferStageMode.IDLE,
            glyph = TransferHeroGlyph.BLUETOOTH,
            tone = TransferTone.PRIMARY,
            pillKind = TransferPillKind.DOT,
            pillText = stringResource(if (isSending) R.string.transfer_ble_send else R.string.transfer_ble_receive),
            title = stringResource(if (isSending) R.string.transfer_ble_send_idle else R.string.transfer_ble_receive_idle),
            subtitle = "",
            isSending = isSending,
        )
        BleStatus.STARTING -> TransferHeroSpec(
            mode = TransferStageMode.CONNECTING,
            glyph = TransferHeroGlyph.BLUETOOTH,
            tone = TransferTone.PRIMARY,
            pillKind = TransferPillKind.SPIN,
            pillText = stringResource(R.string.transfer_ble_connection),
            title = stringResource(R.string.transfer_ble_starting),
            subtitle = "",
            isSending = isSending,
        )
        BleStatus.ADVERTISING -> {
            // 发送端若已有正在传输分片的未完成回执设备，中央舞台平滑升格为发送进度环。
            val activePeers = if (isSending && state.total > 0) {
                state.peers.filter { it.receipt == null && it.queue == 0 && it.sent > 0 }
            } else {
                emptyList()
            }
            if (activePeers.isNotEmpty()) {
                val avgProgress = activePeers
                    .map { (it.sent.toFloat() / state.total).coerceIn(0f, 1f) }
                    .average()
                    .toFloat()
                TransferHeroSpec(
                    mode = TransferStageMode.PROGRESS,
                    glyph = TransferHeroGlyph.BLUETOOTH,
                    tone = TransferTone.PRIMARY,
                    pillKind = TransferPillKind.BREATHE,
                    pillText = stringResource(R.string.transfer_motion_sending),
                    title = stringResource(R.string.transfer_ble_open),
                    subtitle = "",
                    isSending = true,
                    progress = avgProgress,
                )
            } else {
                TransferHeroSpec(
                    mode = TransferStageMode.SONAR_OUT,
                    glyph = TransferHeroGlyph.BLUETOOTH,
                    tone = TransferTone.PRIMARY,
                    pillKind = TransferPillKind.BREATHE,
                    pillText = stringResource(R.string.transfer_ble_send),
                    title = stringResource(
                        if (state.peers.isEmpty()) R.string.transfer_ble_waiting else R.string.transfer_ble_open,
                    ),
                    subtitle = "",
                    isSending = true,
                )
            }
        }
        BleStatus.SCANNING -> TransferHeroSpec(
            mode = TransferStageMode.RADAR_IN,
            glyph = TransferHeroGlyph.BLUETOOTH,
            tone = TransferTone.PRIMARY,
            pillKind = TransferPillKind.BREATHE,
            pillText = stringResource(R.string.transfer_ble_receive),
            title = stringResource(R.string.transfer_ble_scanning),
            subtitle = "",
            isSending = false,
        )
        BleStatus.CONNECTING -> TransferHeroSpec(
            mode = TransferStageMode.CONNECTING,
            glyph = TransferHeroGlyph.BLUETOOTH,
            tone = TransferTone.PRIMARY,
            pillKind = TransferPillKind.SPIN,
            pillText = stringResource(R.string.transfer_ble_connection),
            title = stringResource(R.string.transfer_ble_connecting),
            subtitle = "",
            isSending = isSending,
        )
        BleStatus.RECONNECTING -> TransferHeroSpec(
            mode = TransferStageMode.CONNECTING,
            glyph = TransferHeroGlyph.BLUETOOTH,
            tone = TransferTone.PRIMARY,
            pillKind = TransferPillKind.SPIN,
            pillText = stringResource(R.string.transfer_ble_connection),
            title = stringResource(R.string.transfer_ble_reconnecting),
            subtitle = "",
            isSending = isSending,
        )
        BleStatus.QUEUED -> TransferHeroSpec(
            mode = TransferStageMode.WARNING,
            glyph = TransferHeroGlyph.BLUETOOTH,
            tone = TransferTone.AMBER,
            pillKind = TransferPillKind.WARN,
            pillText = stringResource(R.string.transfer_ble_connection),
            title = stringResource(R.string.transfer_ble_queued, state.queue),
            subtitle = "",
            isSending = isSending,
        )
        BleStatus.DOWNLOADING -> {
            val progress = if (state.total > 0) (state.sent / state.total.toFloat()).coerceIn(0f, 1f) else 0f
            TransferHeroSpec(
                mode = TransferStageMode.PROGRESS,
                glyph = TransferHeroGlyph.BLUETOOTH,
                tone = TransferTone.PRIMARY,
                pillKind = TransferPillKind.BREATHE,
                pillText = stringResource(R.string.transfer_motion_receiving),
                title = stringResource(R.string.transfer_ble_downloading),
                subtitle = "",
                isSending = false,
                progress = progress,
            )
        }
        BleStatus.EXPIRED,
        BleStatus.BLUETOOTH_OFF,
        BleStatus.FAILED,
        BleStatus.INVALID,
        BleStatus.BUSY,
        -> TransferHeroSpec(
            mode = TransferStageMode.ERROR,
            glyph = TransferHeroGlyph.ERROR,
            tone = TransferTone.ERROR,
            pillKind = TransferPillKind.WARN,
            pillText = stringResource(R.string.transfer_ble_connection),
            title = stringResource(
                when (state.status) {
                    BleStatus.EXPIRED -> R.string.transfer_ble_expired
                    BleStatus.BLUETOOTH_OFF -> R.string.transfer_ble_bluetooth_off
                    BleStatus.FAILED -> R.string.transfer_ble_failed
                    BleStatus.INVALID -> R.string.transfer_ble_invalid
                    BleStatus.BUSY -> R.string.transfer_ble_busy
                    else -> R.string.transfer_ble_failed
                },
            ),
            subtitle = "",
            isSending = isSending,
        )
    }
}

@android.annotation.SuppressLint("MissingPermission")
private fun supportsAdvertising(context: android.content.Context): Boolean =
    blePlatform { bleAdapter(context)?.bluetoothLeAdvertiser != null } == true

private fun BleStatus.canStart(): Boolean = when (this) {
    BleStatus.IDLE, BleStatus.EXPIRED, BleStatus.BLUETOOTH_OFF, BleStatus.FAILED, BleStatus.INVALID, BleStatus.BUSY -> true
    else -> false
}

@Composable
private fun BleAction(label: Int, onClick: () -> Unit) {
    Button(onClick, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(label)) }
}

@Composable
private fun PeerStatus(peer: BlePeerStatus, total: Int) {
    val reducedMotion = LocalReducedMotion.current
    val surfaces = rememberDawnSettingsSurfacePalette()
    val receipt = peer.receipt
    val rawProgress = if (total > 0) (peer.sent / total.toFloat()).coerceIn(0f, 1f) else 0f
    val isImported = receipt == BleReceipt.IMPORTED
    val isRejected = receipt == BleReceipt.REJECTED
    val ringProgress = if (receipt != null) 1f else rawProgress
    val isTransferring = receipt == null && peer.queue == 0 && peer.sent < total && total > 0

    val badgeTone = when (receipt) {
        BleReceipt.IMPORTED, BleReceipt.VERIFIED, BleReceipt.RECEIVED -> DawnGlyphTone.Teal
        BleReceipt.LOCKED -> DawnGlyphTone.Amber
        BleReceipt.REJECTED -> DawnGlyphTone.Danger
        null -> if (peer.queue > 0) DawnGlyphTone.Amber else DawnGlyphTone.Primary
    }
    val glyphColors = dawnGlyphColors(badgeTone)
    val pillBg by animateColorAsState(
        targetValue = glyphColors.containerColor,
        animationSpec = DawnMotionTokens.quickColorTween(reducedMotion),
        label = "peerPillBg",
    )
    val pillFg by animateColorAsState(
        targetValue = glyphColors.contentColor,
        animationSpec = DawnMotionTokens.quickColorTween(reducedMotion),
        label = "peerPillFg",
    )

    val stageText = when {
        receipt != null -> {
            val stage = stringResource(
                when (receipt) {
                    BleReceipt.RECEIVED -> R.string.transfer_ble_received
                    BleReceipt.LOCKED ->
                        if (peer.receiptWaitEnded) R.string.transfer_ble_password_required else R.string.transfer_ble_locked
                    BleReceipt.VERIFIED -> R.string.transfer_ble_verified
                    BleReceipt.IMPORTED -> R.string.transfer_ble_imported
                    BleReceipt.REJECTED -> R.string.transfer_ble_rejected
                },
            )
            if (peer.receiptWaitEnded) stringResource(R.string.transfer_ble_receipt_wait_ended, stage) else stage
        }
        peer.queue > 0 -> stringResource(R.string.transfer_ble_queued, peer.queue)
        total > 0 && peer.sent == total -> stringResource(R.string.transfer_ble_awaiting_receipt)
        isTransferring -> stringResource(R.string.transfer_motion_sending)
        else -> stringResource(R.string.transfer_ble_connecting)
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = surfaces.block,
        contentColor = surfaces.onSurface,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TransferBlePeerRing(
                progress = ringProgress,
                completed = isImported,
                rejected = isRejected,
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.transfer_ble_receiver_number, peer.number),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleSmall.tabularNumbers(),
                        fontWeight = FontWeight.SemiBold,
                        color = surfaces.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (isTransferring) {
                        Text(
                            text = stringResource(R.string.transfer_motion_percent, (rawProgress * 100f).roundToInt()),
                            style = MaterialTheme.typography.labelMedium.tabularNumbers(),
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                        )
                    }
                }

                Surface(
                    shape = CircleShape,
                    color = pillBg,
                    contentColor = pillFg,
                ) {
                    Text(
                        text = stageText,
                        modifier = Modifier
                            .padding(horizontal = 10.dp, vertical = 3.dp)
                            .semantics {
                                if (receipt != null) liveRegion = LiveRegionMode.Polite
                            },
                        style = MaterialTheme.typography.labelSmall.tabularNumbers(),
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun BleTicketDisplay(text: String, onDismiss: () -> Unit) {
    DawnActionDialog(
        title = stringResource(R.string.transfer_ble_pairing),
        onDismissRequest = onDismiss,
        onClose = onDismiss,
        securePolicy = SecureFlagPolicy.SecureOn,
    ) {
        Text(stringResource(R.string.transfer_ble_pairing_hint))
        DawnPairingQrCode(BleTicket.QR_PREFIX + text)
        val label = stringResource(R.string.transfer_ble_manual_label)
        Text(label)
        Text(
            text.chunked(5).joinToString(" "),
            Modifier.clearAndSetSemantics { contentDescription = label },
            style = MaterialTheme.typography.bodyLarge.tabularNumbers(),
        )
    }
}

@Composable
private fun BleTicketEntry(onDismiss: () -> Unit, onTicket: (BleTicket) -> Unit) {
    var input by remember { mutableStateOf("") }
    var invalid by remember { mutableStateOf(false) }
    var shakeCount by remember { mutableIntStateOf(0) }
    DawnActionDialog(
        title = stringResource(R.string.transfer_ble_enter),
        onDismissRequest = onDismiss,
        onClose = onDismiss,
        modifier = Modifier.imePadding(),
        securePolicy = SecureFlagPolicy.SecureOn,
        actions = {
            Button(
                onClick = {
                    val ticket = BleTicket.parse(input)
                    if (ticket == null) {
                        invalid = true
                        shakeCount += 1
                    } else {
                        input = ""
                        onTicket(ticket)
                    }
                },
                enabled = input.isNotBlank(),
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.transfer_ble_connect)) }
        },
    ) {
        TransferInvalidShakeBox(shakeKey = shakeCount) {
            OutlinedTextField(
                value = input,
                onValueChange = {
                    if (it.length <= 100) input = it
                    invalid = false
                },
                label = { Text(stringResource(R.string.transfer_ble_manual_label)) },
                supportingText = {
                    Text(stringResource(if (invalid) R.string.transfer_ble_bad_ticket else R.string.transfer_ble_manual_hint))
                },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                isError = invalid,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                visualTransformation = PasswordVisualTransformation(),
            )
        }
    }
}
