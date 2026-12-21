package com.dawncourse.feature.transfer.transport.nfc

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.nfc.NfcAdapter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.dawncourse.core.ui.components.DawnGroupCard
import com.dawncourse.core.ui.components.DawnTopBarScaffold
import com.dawncourse.core.ui.theme.tabularNumbers
import com.dawncourse.feature.transfer.R
import com.dawncourse.feature.transfer.TransferTransportSession

/** NFC 会话从用户授权或系统交接启动，并随当前前台页面退出。 */
@Composable
fun DawnNfcTransport(session: TransferTransportSession, systemArrival: DawnNfcArrival? = null) {
    val activity = LocalActivity.current
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val controller = remember(session, activity, lifecycle, scope) {
        NfcTransferController(activity, lifecycle, session, scope)
    }
    val sending = session.outgoing != null
    val state = controller.status.collectAsState().value

    DisposableEffect(controller, context, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> controller.refresh()
                Lifecycle.Event.ON_PAUSE -> controller.stop()
                else -> Unit
            }
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                // NFC 系统组件可有独立 UID，状态以系统查询结果为准。
                controller.refresh()
            }
        }
        val filter = IntentFilter(NfcAdapter.ACTION_ADAPTER_STATE_CHANGED).apply {
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        lifecycle.addObserver(observer)
        onDispose {
            controller.close()
            lifecycle.removeObserver(observer)
            context.unregisterReceiver(receiver)
        }
    }

    DisposableEffect(controller, lifecycle, systemArrival) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) controller.startRequested(systemArrival)
        }
        // 添加观察者时 Lifecycle 会追赶当前状态，首次已 RESUMED 也只消费一次。
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    val close = {
        controller.close()
        session.close()
    }
    BackHandler(onBack = close)
    DawnTopBarScaffold(
        title = stringResource(if (sending) R.string.transfer_nfc_send else R.string.transfer_nfc_receive),
        onBack = close,
    ) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
        ) {
            DawnGroupCard(title = stringResource(R.string.transfer_nfc_connection)) {
                Column(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        stringResource(state.phase.label(sending)),
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    if (state.total > 0) {
                        LinearProgressIndicator(
                            progress = { state.received.toFloat() / state.total },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            stringResource(R.string.transfer_nfc_progress, state.received, state.total),
                            style = MaterialTheme.typography.bodySmall.tabularNumbers(),
                        )
                    }
                    val action = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    val canStart = state.phase.canStart()
                    if (!sending && (canStart || state.active)) {
                        Text(
                            stringResource(R.string.transfer_nfc_reader_mode_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (state.active && state.phase != NfcPhase.RECEIVED) {
                        OutlinedButton(controller::stop, action) {
                            Text(stringResource(R.string.transfer_nfc_stop))
                        }
                    } else if (!state.active && canStart) {
                        Button(controller::start, action) {
                            Text(stringResource(if (sending) R.string.transfer_nfc_start_send else R.string.transfer_nfc_start_receive))
                        }
                    }
                    OutlinedButton(close, action) {
                        Text(stringResource(R.string.transfer_nfc_change_channel))
                    }
                }
            }
        }
    }
}

private fun NfcPhase.canStart(): Boolean = when (this) {
    NfcPhase.IDLE, NfcPhase.INVALID, NfcPhase.FAILED, NfcPhase.EXPIRED -> true
    else -> false
}

private fun NfcPhase.label(sending: Boolean): Int = when (this) {
    NfcPhase.IDLE -> if (sending) R.string.transfer_nfc_send_intro else R.string.transfer_nfc_receive_intro
    NfcPhase.UNSUPPORTED -> if (sending) R.string.transfer_nfc_send_unsupported else R.string.transfer_nfc_receive_unsupported
    NfcPhase.DISABLED -> R.string.transfer_nfc_disabled
    NfcPhase.LOCKED -> R.string.transfer_nfc_locked
    NfcPhase.PREPARING -> R.string.transfer_nfc_preparing
    NfcPhase.WAITING_SEND, NfcPhase.WAITING_RECEIVE -> R.string.transfer_nfc_waiting
    NfcPhase.READING -> R.string.transfer_nfc_reading
    NfcPhase.INTERRUPTED -> R.string.transfer_nfc_interrupted
    NfcPhase.OTHER_TAG -> R.string.transfer_nfc_other_tag
    NfcPhase.INVALID -> R.string.transfer_nfc_invalid
    NfcPhase.FAILED -> R.string.transfer_nfc_failed
    NfcPhase.EXPIRED -> R.string.transfer_nfc_expired
    NfcPhase.RECEIVED -> if (sending) R.string.transfer_nfc_bytes_received else R.string.transfer_nfc_opening
}
