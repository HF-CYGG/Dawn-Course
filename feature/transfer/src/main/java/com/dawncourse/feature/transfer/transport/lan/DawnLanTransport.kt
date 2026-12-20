package com.dawncourse.feature.transfer.transport.lan

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.dawncourse.core.ui.components.DawnGroupCard
import com.dawncourse.core.ui.components.DawnTopBarScaffold
import com.dawncourse.feature.transfer.R
import com.dawncourse.feature.transfer.TransferReceiptStage
import com.dawncourse.feature.transfer.TransferTransportSession
import com.dawncourse.feature.transfer.transport.qr.DawnPairingQrCode
import com.dawncourse.feature.transfer.transport.qr.DawnPairingQrScanner

/** 课表互传路由的局域网入口。退出时取消配对或传输，已接管的独立回执由路由关闭。 */
@Composable
fun DawnLanTransport(session: TransferTransportSession) {
    val context = LocalContext.current.applicationContext
    val outgoing = session.outgoing
    val state = remember(session) { LanProgressState() }
    val status by state.status.collectAsState()
    var allowed by remember(session) { mutableStateOf(hasLanPermission(context)) }
    var generation by remember(session) { mutableStateOf(0) }
    var scanning by remember(session) { mutableStateOf(false) }
    var manual by remember(session) { mutableStateOf(false) }
    var typed by remember(session) { mutableStateOf("") }
    var request by remember(session) { mutableStateOf<String?>(null) }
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

    fun connect(code: String) {
        if (request != null) return
        scanning = false
        typed = ""
        request = code.trim()
    }

    BackHandler(enabled = scanning) { scanning = false }
    DawnTopBarScaffold(
        title = stringResource(if (outgoing == null) R.string.transfer_lan_receive else R.string.transfer_lan_send),
        onBack = { if (scanning) scanning = false else session.close() },
    ) {
        Column(
            Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (scanning && allowed) {
                DawnPairingQrScanner(onText = ::connect, onClose = { scanning = false })
            } else {
                DawnGroupCard(title = stringResource(R.string.transfer_lan_connection)) {
                    Column(
                        Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        val networkHint = if (Build.VERSION.SDK_INT >= LAN_HOTSPOT_HOST_API) {
                            R.string.transfer_lan_network_hint
                        } else R.string.transfer_lan_network_hint_legacy
                        LanMessage(networkHint)
                        if (!allowed) {
                            LanMessage(R.string.transfer_lan_permission)
                            LanButton(R.string.transfer_lan_allow) { permission.launch(LAN_PERMISSION) }
                        } else {
                            if (outgoing != null) {
                                LanSendContent(status, manual, onToggleCode = { manual = !manual }, onRetry = {
                                    manual = false
                                    generation += 1
                                })
                            } else if (request == null) {
                                if (status is LanStatus.Failed) LanTransferStatus(status)
                                LanMessage(R.string.transfer_lan_receive_hint)
                                LanButton(R.string.transfer_lan_scan) { scanning = true }
                                OutlinedTextField(
                                    value = typed,
                                    onValueChange = { if (it.length <= LanPairing.TEXT_LENGTH + 8) typed = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    label = { Text(stringResource(R.string.transfer_lan_code)) },
                                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                                        fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr,
                                    ),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
                                )
                                TextButton(
                                    onClick = { connect(typed) },
                                    enabled = typed.isNotBlank(),
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) { Text(stringResource(R.string.transfer_lan_connect)) }
                            } else {
                                LanTransferStatus(status)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LanSendContent(status: LanStatus, showCode: Boolean, onToggleCode: () -> Unit, onRetry: () -> Unit) {
    when (status) {
        is LanStatus.Pairing -> {
            LanMessage(R.string.transfer_lan_send_hint)
            DawnPairingQrCode(status.text, Modifier.fillMaxWidth())
            TextButton(onClick = onToggleCode, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(if (showCode) R.string.transfer_lan_hide_code else R.string.transfer_lan_show_code))
            }
            if (showCode) SelectionContainer {
                Text(status.text, style = MaterialTheme.typography.bodyMedium.copy(
                    fontFamily = FontFamily.Monospace, textDirection = TextDirection.Ltr,
                ))
            }
        }
        is LanStatus.Failed -> {
            LanTransferStatus(status)
            val retry = if (status.reason == LanFailure.NO_LINK) R.string.transfer_lan_retry_link else R.string.transfer_lan_retry
            LanButton(retry, onClick = onRetry)
        }
        is LanStatus.Receipt -> {
            LanTransferStatus(status)
            if (status.ended && status.stage != TransferReceiptStage.IMPORTED) {
                LanButton(R.string.transfer_lan_retry, onClick = onRetry)
            }
        }
        else -> LanTransferStatus(status)
    }
}

@Composable
private fun LanTransferStatus(status: LanStatus) {
    when (status) {
        LanStatus.Starting -> LanMessage(R.string.transfer_lan_starting)
        LanStatus.Connecting -> LanMessage(R.string.transfer_lan_connecting)
        is LanStatus.Moving -> {
            LanMessage(R.string.transfer_lan_transferring)
            LinearProgressIndicator(progress = { status.progress }, modifier = Modifier.fillMaxWidth())
        }
        is LanStatus.Receipt -> {
            val label = when (status.stage) {
                null -> if (status.ended) R.string.transfer_lan_unconfirmed else R.string.transfer_lan_wait_receipt
                TransferReceiptStage.RECEIVED -> R.string.transfer_lan_received
                TransferReceiptStage.LOCKED -> R.string.transfer_lan_locked
                TransferReceiptStage.VERIFIED -> R.string.transfer_lan_verified
                TransferReceiptStage.IMPORTED -> R.string.transfer_lan_imported
                TransferReceiptStage.REJECTED -> R.string.transfer_lan_rejected
            }
            LanMessage(label)
            if (status.ended && status.stage != null && !LanWire.terminal(status.stage)) {
                LanMessage(R.string.transfer_lan_receipt_ended)
            }
        }
        is LanStatus.Failed -> LanMessage(when (status.reason) {
            LanFailure.PERMISSION -> R.string.transfer_lan_permission
            LanFailure.NO_LINK -> R.string.transfer_lan_no_link
            LanFailure.INVALID_PAIRING -> R.string.transfer_lan_invalid_code
            LanFailure.WRONG_NETWORK -> R.string.transfer_lan_wrong_network
            LanFailure.CONNECTION -> R.string.transfer_lan_unreachable
            LanFailure.IDENTITY -> R.string.transfer_lan_identity
            LanFailure.EXPIRED -> R.string.transfer_lan_expired
            LanFailure.INVALID_PACKAGE -> R.string.transfer_lan_invalid_package
            LanFailure.BUSY -> R.string.transfer_lan_busy
        }, error = true)
        is LanStatus.Pairing -> Unit
    }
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
