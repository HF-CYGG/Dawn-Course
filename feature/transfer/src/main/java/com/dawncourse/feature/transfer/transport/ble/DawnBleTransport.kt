package com.dawncourse.feature.transfer.transport.ble

import android.bluetooth.BluetoothAdapter
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.dawncourse.core.ui.components.DawnActionDialog
import com.dawncourse.core.ui.components.DawnGroupCard
import com.dawncourse.core.ui.components.DawnTopBarScaffold
import com.dawncourse.core.ui.theme.tabularNumbers
import com.dawncourse.feature.transfer.R
import com.dawncourse.feature.transfer.TransferTransportSession
import com.dawncourse.feature.transfer.transport.qr.DawnPairingQrCode
import com.dawncourse.feature.transfer.transport.qr.DawnPairingQrScanner

/** 挂载原生 BLE 发送或接收页。路由接管的收件回执由自身截止时间与前台生命周期约束。 */
@Composable
fun DawnBleTransport(session: TransferTransportSession) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val outgoing = session.outgoing
    val permissions = remember(outgoing) { blePermissions(outgoing != null) }
    var sender by remember(session) { mutableStateOf<BleSendService?>(null) }
    var receiver by remember(session) { mutableStateOf<BleReceiveService?>(null) }
    var displayTicket by remember(session) { mutableStateOf(false) }
    var scanTicket by remember(session) { mutableStateOf(false) }
    var enterTicket by remember(session) { mutableStateOf(false) }
    var environmentRevision by remember(session) { mutableIntStateOf(0) }
    val requestPermissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        environmentRevision++
    }
    val blocker = remember(context, permissions, environmentRevision) {
        when {
            !context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) || bleAdapter(context) == null ->
                R.string.transfer_ble_unsupported
            !bleGranted(context, permissions) ->
                if (outgoing == null && android.os.Build.VERSION.SDK_INT < 31) R.string.transfer_ble_location_permission
                else R.string.transfer_ble_nearby_permission
            !bleEnabled(bleAdapter(context)) -> R.string.transfer_ble_bluetooth_off
            outgoing == null && !bleLocationReady(context) -> R.string.transfer_ble_location_off
            outgoing != null && !supportsAdvertising(context) -> R.string.transfer_ble_no_advertiser
            else -> null
        }
    }

    DisposableEffect(context, lifecycle) {
        val watch = bleWatchAdapter(context) { state ->
            environmentRevision++
            if (state == BluetoothAdapter.STATE_OFF || state == BluetoothAdapter.STATE_TURNING_OFF) {
                scanTicket = false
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
                    scanTicket = false
                    enterTicket = false
                    displayTicket = false
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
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
    BackHandler(enabled = scanTicket) { scanTicket = false }
    DawnTopBarScaffold(
        title = stringResource(if (outgoing != null) R.string.transfer_ble_send else R.string.transfer_ble_receive),
        onBack = { if (scanTicket) scanTicket = false else session.close() },
    ) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (scanTicket && blocker == null) {
                DawnPairingQrScanner(
                    onText = { text ->
                        scanTicket = false
                        BleTicket.parse(text)?.let(::startReceiving)
                    },
                    onClose = { scanTicket = false },
                    acceptText = { text -> BleTicket.parse(text)?.let {
                        it.clear()
                        true
                    } ?: false },
                )
            } else {
                DawnGroupCard(title = stringResource(R.string.transfer_ble_connection)) {
                    Column(
                        Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (blocker != null) {
                            Text(stringResource(blocker))
                            if (!bleGranted(context, permissions)) {
                                BleAction(R.string.transfer_ble_allow) { requestPermissions.launch(permissions) }
                            } else {
                                BleAction(R.string.transfer_ble_check) { environmentRevision++ }
                            }
                        } else {
                            BleStatusContent(state, sending = outgoing != null)
                            if (state.status.canStart()) {
                                if (outgoing != null) {
                                    BleAction(R.string.transfer_ble_start_broadcast) {
                                        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                                            sender?.close()
                                            sender = BleSendService(context, outgoing)
                                        }
                                    }
                                } else {
                                    BleAction(R.string.transfer_ble_scan) { scanTicket = true }
                                    BleAction(R.string.transfer_ble_enter) { enterTicket = true }
                                }
                            } else if (state.ticket != null) {
                                BleAction(R.string.transfer_ble_show_pairing) { displayTicket = true }
                            }
                        }
                        OutlinedButton(session.close, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.transfer_ble_change_channel))
                        }
                    }
                }
                if (state.peers.isNotEmpty() && blocker == null) {
                    DawnGroupCard(title = stringResource(R.string.transfer_ble_receivers)) {
                        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            state.peers.forEach { PeerStatus(it, state.total) }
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
private fun BleStatusContent(state: BleUiState, sending: Boolean) {
    val message = when (state.status) {
        BleStatus.IDLE -> if (sending) R.string.transfer_ble_send_idle else R.string.transfer_ble_receive_idle
        BleStatus.STARTING -> R.string.transfer_ble_starting
        BleStatus.ADVERTISING -> if (state.peers.isEmpty()) R.string.transfer_ble_waiting else R.string.transfer_ble_open
        BleStatus.SCANNING -> R.string.transfer_ble_scanning
        BleStatus.CONNECTING -> R.string.transfer_ble_connecting
        BleStatus.QUEUED -> R.string.transfer_ble_queued
        BleStatus.DOWNLOADING -> R.string.transfer_ble_downloading
        BleStatus.RECONNECTING -> R.string.transfer_ble_reconnecting
        BleStatus.EXPIRED -> R.string.transfer_ble_expired
        BleStatus.BLUETOOTH_OFF -> R.string.transfer_ble_bluetooth_off
        BleStatus.FAILED -> R.string.transfer_ble_failed
        BleStatus.INVALID -> R.string.transfer_ble_invalid
        BleStatus.BUSY -> R.string.transfer_ble_busy
    }
    val text = if (state.status == BleStatus.QUEUED) stringResource(message, state.queue) else stringResource(message)
    Text(text, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    if (state.status == BleStatus.DOWNLOADING && state.total > 0) BleProgress(state.sent, state.total)
}

@Composable
private fun PeerStatus(peer: BlePeerStatus, total: Int) {
    Text(stringResource(R.string.transfer_ble_receiver_number, peer.number), style = MaterialTheme.typography.titleSmall.tabularNumbers())
    val receipt = peer.receipt
    when {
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
            val label = if (peer.receiptWaitEnded) {
                stringResource(R.string.transfer_ble_receipt_wait_ended, stage)
            } else {
                stage
            }
            Text(label, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        peer.queue > 0 -> Text(stringResource(R.string.transfer_ble_queued, peer.queue))
        peer.sent == total -> Text(stringResource(R.string.transfer_ble_awaiting_receipt))
        total > 0 -> BleProgress(peer.sent, total)
    }
}

@Composable
private fun BleProgress(sent: Int, total: Int) {
    LinearProgressIndicator(progress = { sent / total.toFloat() }, modifier = Modifier.fillMaxWidth())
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
                    if (ticket == null) invalid = true
                    else {
                        input = ""
                        onTicket(ticket)
                    }
                },
                enabled = input.isNotBlank(),
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.transfer_ble_connect)) }
        },
    ) {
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
