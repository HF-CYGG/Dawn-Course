package com.dawncourse.feature.transfer.transport.ble

import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import androidx.annotation.MainThread
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.dawncourse.feature.transfer.TransferPayload
import com.dawncourse.feature.transfer.TransferReceiptSink
import com.dawncourse.feature.transfer.TransferReceiptStage
import com.dawncourse.feature.transfer.TransferTransportSession
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.KeyPair
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** 收件协程单独拥有 GATT；预览路由只通过主线程句柄提交有界回执。 */
internal class BleReceiveService(
    private val context: Context,
    private val lifecycle: Lifecycle,
    private val ticket: BleTicket,
    private val session: TransferTransportSession,
) {
    private val mutableState = MutableStateFlow(BleUiState(BleStatus.SCANNING))
    val state = mutableState.asStateFlow()
    private val deadline = SystemClock.elapsedRealtime() + BLE_SESSION_MS
    private val download = BleDownload(TransferPayload.MAX_BYTES)
    private var handedOff = false
    private val observer = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_DESTROY) cancel()
    }
    private val worker: Job = CoroutineScope(Dispatchers.IO).launch(start = CoroutineStart.LAZY) { run() }
    private val adapterWatch = bleWatchAdapter(context) {
        if (it == BluetoothAdapter.STATE_TURNING_OFF || it == BluetoothAdapter.STATE_OFF) {
            mutableState.update { it.copy(status = BleStatus.BLUETOOTH_OFF) }
            cancel()
        }
    }

    init {
        lifecycle.addObserver(observer)
        worker.invokeOnCompletion {
            ticket.clear()
            download.clear()
            Handler(Looper.getMainLooper()).post {
                lifecycle.removeObserver(observer)
                context.unregisterReceiver(adapterWatch)
            }
        }
        worker.start()
    }

    @MainThread
    fun closeTransport() {
        if (!handedOff) cancel()
    }

    private fun cancel() = worker.cancel()

    private suspend fun run() {
        try {
            val identity = bleKeyPair()
            var attempts = 0
            while (attempts < MAX_ATTEMPTS) {
                if (SystemClock.elapsedRealtime() >= deadline) {
                    status(BleStatus.EXPIRED)
                    return
                }
                try {
                    receive(identity)
                    return
                } catch (_: BleLinkException) {
                    // 保留已验证的整块和本次接收私钥，重新连接时由发送端再次认证。
                }
                attempts++
                if (attempts < MAX_ATTEMPTS) {
                    status(BleStatus.RECONNECTING)
                    delay(attempts * 1_250L)
                }
            }
            status(BleStatus.FAILED)
        } catch (_: BleProtocolException) {
            status(BleStatus.INVALID)
        } catch (_: GeneralSecurityException) {
            status(BleStatus.FAILED)
        }
    }

    private suspend fun receive(identity: KeyPair) {
        val link = BleClientLink()
        var keys: BleKeys? = null
        try {
            val remaining = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1)
            val complete = withTimeoutOrNull(remaining) {
                status(BleStatus.SCANNING)
                val remote = bleFindSender(context, ticket)
                status(BleStatus.CONNECTING)
                link.connect(context, remote)
                val hello = BleHello.create(identity)
                link.write(hello.bytes)
                val challenge = BleHello.parse(link.read(145))
                val channel = BleKeys.derive(ticket, identity, hello, challenge, true)
                keys = channel
                link.write(channel.proof)
                if (!awaitAdmission(link, channel)) return@withTimeoutOrNull false
                transfer(link, channel)
                true
            }
            if (complete == null) status(BleStatus.EXPIRED)
            if (complete != true) return
            val channel = keys ?: throw BleProtocolException()
            val digest = download.digest?.copyOf() ?: throw BleProtocolException()
            val verified = download.verifiedBytes()
            val receipt = BleRouteReceipt()
            try {
                val accepted = withContext(Dispatchers.Main.immediate) {
                    if (SystemClock.elapsedRealtime() >= deadline || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                        false
                    } else {
                        handedOff = session.submitReceivedPackage(verified, receipt)
                        handedOff
                    }
                }
                download.clear()
                if (accepted) {
                    withTimeoutOrNull(TransferTransportSession.RECEIPT_TIMEOUT_MILLIS) {
                        sendReceipts(link, receipt, channel, digest)
                    }
                } else {
                    status(if (SystemClock.elapsedRealtime() >= deadline) BleStatus.EXPIRED else BleStatus.FAILED)
                }
            } catch (_: BleLinkException) {
                // 路由已接管，回执无线失败不会重交包或撤销导入。
            } finally {
                digest.fill(0)
                receipt.stages.close()
            }
        } finally {
            keys?.close()
            link.close()
        }
    }

    private suspend fun awaitAdmission(link: BleClientLink, channel: BleKeys): Boolean {
        while (true) {
            val decision = channel.open(link.read(64))
            when (decision.firstOrNull()) {
                BleWire.WAIT -> {
                    bleRequire(decision.size == 1 + Int.SIZE_BYTES)
                    val position = ByteBuffer.wrap(decision, 1, Int.SIZE_BYTES).int
                    bleRequire(position in 1..4)
                    status(BleStatus.QUEUED, position)
                    delay(1_000L)
                }
                BleWire.MANIFEST -> {
                    bleRequire(decision.size == 1 + Int.SIZE_BYTES + BLE_DIGEST_BYTES)
                    val size = ByteBuffer.wrap(decision, 1, Int.SIZE_BYTES).int
                    download.manifest(size, decision.copyOfRange(1 + Int.SIZE_BYTES, decision.size))
                    return true
                }
                BleWire.UNAVAILABLE -> {
                    bleRequire(decision.size == 1)
                    status(BleStatus.BUSY)
                    return false
                }
                else -> throw BleProtocolException()
            }
        }
    }

    private suspend fun transfer(link: BleClientLink, channel: BleKeys) {
        val digest = download.digest ?: throw BleProtocolException()
        link.write(channel.seal(bleInt(download.offset), digest))
        status(BleStatus.DOWNLOADING)
        while (download.offset < download.size) {
            val block = channel.open(link.read(BLE_FRAME_MAX), digest)
            try {
                download.append(block)
            } finally {
                block.fill(0)
            }
            status(BleStatus.DOWNLOADING)
        }
    }

    private suspend fun sendReceipts(
        link: BleClientLink,
        receipt: BleRouteReceipt,
        channel: BleKeys,
        digest: ByteArray,
    ) {
        while (true) {
            val stage = select<BleReceipt?> {
                link.disconnected.onAwait { null }
                receipt.stages.onReceiveCatching { it.getOrNull() }
            } ?: return
            link.write(channel.seal(byteArrayOf(stage.wire), digest))
            if (stage.terminal) return
        }
    }

    private fun status(value: BleStatus, queue: Int = 0) {
        mutableState.update {
            if (it.status == BleStatus.BLUETOOTH_OFF) it else BleUiState(value, download.offset, download.size, queue)
        }
    }

    private companion object {
        const val MAX_ATTEMPTS = 4
    }
}

private class BleRouteReceipt : TransferReceiptSink {
    val stages = Channel<BleReceipt>(BleReceipt.entries.size)

    @MainThread
    override fun onStage(stage: TransferReceiptStage) {
        stages.trySend(when (stage) {
            TransferReceiptStage.RECEIVED -> BleReceipt.RECEIVED
            TransferReceiptStage.LOCKED -> BleReceipt.LOCKED
            TransferReceiptStage.VERIFIED -> BleReceipt.VERIFIED
            TransferReceiptStage.IMPORTED -> BleReceipt.IMPORTED
            TransferReceiptStage.REJECTED -> BleReceipt.REJECTED
        })
    }

    /** 关闭后拒收新事件，已排队的最后回执仍可在无线截止前发送。 */
    @MainThread
    override fun close() {
        stages.close()
    }
}
