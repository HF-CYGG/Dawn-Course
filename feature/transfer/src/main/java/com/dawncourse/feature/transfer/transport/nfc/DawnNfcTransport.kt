package com.dawncourse.feature.transfer.transport.nfc

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.nfc.NfcAdapter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.dawncourse.core.ui.components.DawnGroupCard
import com.dawncourse.core.ui.components.DawnTopBarScaffold
import com.dawncourse.core.ui.components.DawnUnfold
import com.dawncourse.core.ui.theme.DawnMotionTokens
import com.dawncourse.core.ui.theme.LocalReducedMotion
import com.dawncourse.feature.transfer.R
import com.dawncourse.feature.transfer.TransferTransportSession
import com.dawncourse.feature.transfer.transport.ui.TransferHeroGlyph
import com.dawncourse.feature.transfer.transport.ui.TransferHeroSpec
import com.dawncourse.feature.transfer.transport.ui.TransferHeroStage
import com.dawncourse.feature.transfer.transport.ui.TransferNfcTopGlowOverlay
import com.dawncourse.feature.transfer.transport.ui.TransferPillKind
import com.dawncourse.feature.transfer.transport.ui.TransferProgressBar
import com.dawncourse.feature.transfer.transport.ui.TransferStageMode
import com.dawncourse.feature.transfer.transport.ui.TransferTone

/** NFC 会话从用户授权或系统交接启动，并随当前前台页面退出。 */
@Composable
fun DawnNfcTransport(session: TransferTransportSession, systemArrival: DawnNfcArrival? = null) {
    val activity = LocalActivity.current
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val reducedMotion = LocalReducedMotion.current
    val scope = rememberCoroutineScope()
    val controller = remember(session, activity, lifecycle, scope) {
        NfcTransferController(activity, lifecycle, session, scope)
    }
    val sending = session.outgoing != null
    val state = controller.status.collectAsState().value

    // 缓存最近有效字节进度，确保跨 READING / INTERRUPTED / RECEIVED 切换时进度条实例不断裂。
    var lastReceived by remember(session) { mutableIntStateOf(0) }
    var lastTotal by remember(session) { mutableIntStateOf(0) }
    if (state.total > 0) {
        lastReceived = state.received.coerceIn(0, state.total)
        lastTotal = state.total
    }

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
    val heroSpec = rememberNfcHeroSpec(state = state, sending = sending)
    val glowActive = state.active &&
        state.phase != NfcPhase.IDLE &&
        state.phase != NfcPhase.FAILED &&
        state.phase != NfcPhase.EXPIRED

    BackHandler(onBack = close)
    DawnTopBarScaffold(
        title = stringResource(if (sending) R.string.transfer_nfc_send else R.string.transfer_nfc_receive),
        onBack = close,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
            ) {
                DawnGroupCard(title = stringResource(R.string.transfer_nfc_connection)) {
                    Column(
                        Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        TransferHeroStage(spec = heroSpec)

                        // 同一进度条实例跨读取、重贴与收齐态连续变色，不重置宽度。
                        DawnUnfold(expanded = state.total > 0) {
                            val barProgress = if (lastTotal > 0) (lastReceived.toFloat() / lastTotal).coerceIn(0f, 1f) else 0f
                            val barTone = when (state.phase) {
                                NfcPhase.INTERRUPTED, NfcPhase.OTHER_TAG -> TransferTone.AMBER
                                NfcPhase.RECEIVED -> TransferTone.TEAL
                                NfcPhase.UNSUPPORTED,
                                NfcPhase.DISABLED,
                                NfcPhase.LOCKED,
                                NfcPhase.INVALID,
                                NfcPhase.FAILED,
                                NfcPhase.EXPIRED,
                                -> TransferTone.ERROR
                                else -> TransferTone.PRIMARY
                            }
                            TransferProgressBar(
                                progress = barProgress,
                                leftLabel = stringResource(state.phase.label(sending)),
                                rightLabel = stringResource(R.string.transfer_nfc_progress, lastReceived, lastTotal),
                                tone = barTone,
                                completed = state.phase == NfcPhase.RECEIVED || (lastTotal > 0 && lastReceived >= lastTotal),
                            )
                        }

                        val actionModifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        val canStart = state.phase.canStart()
                        DawnUnfold(expanded = !sending && (canStart || state.active)) {
                            Text(
                                stringResource(R.string.transfer_nfc_reader_mode_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        val primaryAction = when {
                            state.active && state.phase != NfcPhase.RECEIVED -> NfcPrimaryAction.STOP
                            !state.active && canStart -> NfcPrimaryAction.START
                            else -> NfcPrimaryAction.NONE
                        }
                        AnimatedContent(
                            targetState = primaryAction,
                            transitionSpec = { DawnMotionTokens.cardMicroFadeTransform(reducedMotion) },
                            label = "nfcPrimaryAction",
                        ) { action ->
                            when (action) {
                                NfcPrimaryAction.STOP -> OutlinedButton(controller::stop, actionModifier) {
                                    Text(stringResource(R.string.transfer_nfc_stop))
                                }
                                NfcPrimaryAction.START -> Button(controller::start, actionModifier) {
                                    Text(
                                        stringResource(
                                            if (sending) R.string.transfer_nfc_start_send else R.string.transfer_nfc_start_receive,
                                        ),
                                    )
                                }
                                NfcPrimaryAction.NONE -> Unit
                            }
                        }

                        OutlinedButton(close, actionModifier) {
                            Text(stringResource(R.string.transfer_nfc_change_channel))
                        }
                    }
                }
            }

            // 顶缘极光层置于滚动内容上方，纯 Canvas 绘制不拦截点击与滑动手势。
            TransferNfcTopGlowOverlay(
                active = glowActive,
                tone = heroSpec.tone,
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }
    }
}

private enum class NfcPrimaryAction {
    NONE,
    START,
    STOP,
}

@Composable
private fun rememberNfcHeroSpec(state: NfcStatus, sending: Boolean): TransferHeroSpec {
    val label = stringResource(state.phase.label(sending))
    return when (state.phase) {
        NfcPhase.IDLE -> TransferHeroSpec(
            mode = TransferStageMode.NFC_IDLE,
            glyph = TransferHeroGlyph.NFC,
            tone = TransferTone.PRIMARY,
            pillKind = TransferPillKind.DOT,
            pillText = stringResource(if (sending) R.string.transfer_nfc_send else R.string.transfer_nfc_receive),
            title = label,
            subtitle = "",
            isSending = sending,
        )
        NfcPhase.PREPARING -> TransferHeroSpec(
            mode = TransferStageMode.CONNECTING,
            glyph = TransferHeroGlyph.NFC,
            tone = TransferTone.PRIMARY,
            pillKind = TransferPillKind.SPIN,
            pillText = stringResource(R.string.transfer_nfc_connection),
            title = label,
            subtitle = "",
            isSending = sending,
        )
        NfcPhase.WAITING_SEND, NfcPhase.WAITING_RECEIVE -> TransferHeroSpec(
            mode = TransferStageMode.NFC_WAITING,
            glyph = TransferHeroGlyph.NFC,
            tone = TransferTone.PRIMARY,
            pillKind = TransferPillKind.BREATHE,
            pillText = stringResource(if (sending) R.string.transfer_nfc_send else R.string.transfer_nfc_receive),
            title = label,
            subtitle = "",
            isSending = sending,
        )
        NfcPhase.READING -> {
            val progress = if (state.total > 0) (state.received.toFloat() / state.total).coerceIn(0f, 1f) else 0f
            TransferHeroSpec(
                mode = TransferStageMode.PROGRESS,
                glyph = TransferHeroGlyph.NFC,
                tone = TransferTone.PRIMARY,
                pillKind = TransferPillKind.BREATHE,
                pillText = stringResource(R.string.transfer_nfc_receive),
                title = label,
                subtitle = "",
                isSending = false,
                progress = progress,
            )
        }
        NfcPhase.INTERRUPTED, NfcPhase.OTHER_TAG -> TransferHeroSpec(
            mode = TransferStageMode.NFC_INTERRUPTED,
            glyph = TransferHeroGlyph.NFC,
            tone = TransferTone.AMBER,
            pillKind = TransferPillKind.WARN,
            pillText = stringResource(R.string.transfer_nfc_connection),
            title = label,
            subtitle = "",
            isSending = sending,
        )
        NfcPhase.RECEIVED -> TransferHeroSpec(
            mode = TransferStageMode.SUCCESS,
            glyph = TransferHeroGlyph.CHECK,
            tone = TransferTone.TEAL,
            pillKind = TransferPillKind.CHECK,
            pillText = stringResource(R.string.transfer_motion_step_received),
            title = label,
            subtitle = "",
            isSending = sending,
            progress = 1f,
        )
        NfcPhase.UNSUPPORTED,
        NfcPhase.DISABLED,
        NfcPhase.LOCKED,
        NfcPhase.INVALID,
        NfcPhase.FAILED,
        NfcPhase.EXPIRED,
        -> TransferHeroSpec(
            mode = TransferStageMode.ERROR,
            glyph = TransferHeroGlyph.ERROR,
            tone = TransferTone.ERROR,
            pillKind = TransferPillKind.WARN,
            pillText = stringResource(R.string.transfer_nfc_connection),
            title = label,
            subtitle = "",
            isSending = sending,
        )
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
