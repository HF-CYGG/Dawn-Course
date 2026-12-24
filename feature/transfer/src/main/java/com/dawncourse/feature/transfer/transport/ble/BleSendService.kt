package com.dawncourse.feature.transfer.transport.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.BroadcastReceiver
import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import com.dawncourse.feature.transfer.TransferPayload
import com.dawncourse.feature.transfer.TransferTransportSession
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.KeyPair
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 广播和 GATT 服务属于发送页。每个设备的读游标、认证与回执仅由服务线程修改。 */
@SuppressLint("MissingPermission")
internal class BleSendService(private val context: Context, private val payload: TransferPayload) {
    private val stopped = AtomicBoolean()
    private val thread = HandlerThread("DawnBleSender").apply { start() }
    private val worker = Handler(thread.looper)
    private val mutableState = MutableStateFlow(BleUiState(BleStatus.STARTING))
    val state = mutableState.asStateFlow()
    private val deadline = SystemClock.elapsedRealtime() + BLE_SESSION_MS
    private var receiver: BroadcastReceiver? = null
    private var key: KeyPair? = null
    private var ticket: BleTicket? = null
    private var bytes: ByteArray = byteArrayOf()
    private var digest: ByteArray = byteArrayOf()
    private var server: BluetoothGattServer? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private val peers = mutableMapOf<BluetoothDevice, Peer>()
    private val admissions = BleAdmissions()
    private val receipts = BleReceiptHistory()

    private enum class Phase {
        /** 等待带随机量与公钥的接收端问候。 */
        HELLO,
        /** 等待接收端持有私钥及票据的证明。 */
        PROOF,
        /** 已认证，按需回复排队或包清单。 */
        ADMISSION,
        /** 等待已认证块的恢复偏移。 */
        RESUME,
        /** 逐次响应当前接收端的读取。 */
        DATA,
        /** 数据阶段结束，等待路由回执。 */
        RECEIPT,
        /** 本连接拒绝下载，等待读取拒绝状态。 */
        DENIED,
    }

    private class Peer {
        var phase = Phase.HELLO
        var mtu = 23
        val connectedAt = SystemClock.elapsedRealtime()
        var lastActivity = connectedAt
        var receiptDeadline = 0L
        val input = BleFrameReader(145)
        var output: ByteArray? = null
        var cursor = 0
        var keys: BleKeys? = null
        var hello: BleHello? = null
        var challenge: BleHello? = null
        var identity: String? = null
        var number = 0
        var offset = 0
        var sent = 0
        var receipt: BleReceipt? = null
    }

    private val broadcast = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings) = enqueue {
            val pairing = ticket ?: return@enqueue
            mutableState.value = BleUiState(BleStatus.ADVERTISING, total = bytes.size,
                ticket = BlePairingDisplay(pairing.text()), peers = state.value.peers)
        }

        override fun onStartFailure(errorCode: Int) = enqueue { stop(BleStatus.FAILED) }
    }

    private val callback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) = enqueue {
            if (status == BluetoothGatt.GATT_SUCCESS && service.uuid == BLE_SERVICE) advertise()
            else stop(BleStatus.FAILED)
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) = enqueue {
            if (newState != BluetoothProfile.STATE_CONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                remove(device, disconnect = false)
            } else if (device !in peers) {
                if (peers.size < MAX_LINKS) peers[device] = Peer()
                else blePlatform { server?.cancelConnection(device) }
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) = enqueue { peers[device]?.mtu = mtu }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            characteristic: BluetoothGattCharacteristic,
        ) = enqueue {
            val peer = peers[device]
            val reply = if (peer != null && offset == 0 && characteristic.uuid == BLE_OUTPUT) {
                protocolOrNull { read(peer) }
            } else null
            if (respond(device, requestId, reply != null, reply) && peer != null && reply != null) {
                onReadSent(peer)
            } else {
                remove(device)
            }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray,
        ) {
            if (value.size !in 1..512) {
                enqueue {
                    if (responseNeeded) respond(device, requestId, false)
                    remove(device)
                }
                return
            }
            val segment = value.copyOf()
            enqueue {
                val peer = peers[device]
                val accepted = peer != null && characteristic.uuid == BLE_INPUT && !preparedWrite &&
                    responseNeeded && offset == 0 && protocolOrNull { write(peer, segment) } != null
                val answered = responseNeeded && respond(device, requestId, accepted)
                if (!accepted || !answered) remove(device)
            }
        }
    }

    init {
        enqueue { start() }
    }

    fun close() = stop(null)

    private fun enqueue(action: () -> Unit) {
        if (!stopped.get()) worker.post {
            if (!stopped.get()) {
                if (SystemClock.elapsedRealtime() >= deadline) stop(BleStatus.EXPIRED) else action()
            }
        }
    }

    private fun start() {
        if (!bleEnabled(bleAdapter(context))) {
            stop(BleStatus.BLUETOOTH_OFF)
            return
        }
        receiver = bleWatchAdapter(context) {
            if (it == BluetoothAdapter.STATE_TURNING_OFF || it == BluetoothAdapter.STATE_OFF) {
                stop(BleStatus.BLUETOOTH_OFF)
            }
        }
        try {
            key = bleKeyPair().also { ticket = BleTicket.create(it) }
        } catch (_: GeneralSecurityException) {
            stop(BleStatus.FAILED)
            return
        }
        bytes = payload.copyBytes()
        if (bytes.size !in 1..TransferPayload.MAX_BYTES) {
            stop(BleStatus.INVALID)
            return
        }
        digest = bleHash(bytes)
        val manager = context.getSystemService(BluetoothManager::class.java)
        server = blePlatform { manager?.openGattServer(context, callback) }
        val service = BluetoothGattService(BLE_SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY).apply {
            addCharacteristic(BluetoothGattCharacteristic(BLE_INPUT, BluetoothGattCharacteristic.PROPERTY_WRITE,
                BluetoothGattCharacteristic.PERMISSION_WRITE))
            addCharacteristic(BluetoothGattCharacteristic(BLE_OUTPUT, BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ))
        }
        if (blePlatform { server?.addService(service) } != true) {
            stop(BleStatus.FAILED)
            return
        }
        worker.postDelayed({ if (state.value.status == BleStatus.STARTING) stop(BleStatus.FAILED) }, BLE_IDLE_MS)
        tick()
    }

    private fun advertise() {
        val tag = ticket?.discovery ?: return
        advertiser = blePlatform { bleAdapter(context)?.bluetoothLeAdvertiser }
        val radio = advertiser ?: run {
            stop(BleStatus.FAILED)
            return
        }
        val options = AdvertiseSettings.Builder().setConnectable(true)
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY).build()
        val advertisement = AdvertiseData.Builder().addServiceUuid(BLE_SERVICE_PARCEL).build()
        val scanResponse = AdvertiseData.Builder().addServiceData(BLE_SERVICE_PARCEL, tag).build()
        if (blePlatform { radio.startAdvertising(options, advertisement, scanResponse, broadcast)
                true } != true) {
            stop(BleStatus.FAILED)
        }
    }

    private fun read(peer: Peer): ByteArray {
        val output = peer.output ?: bleFrame(nextOutput(peer)).also { peer.output = it }
        val end = minOf(output.size, peer.cursor + BleWire.readLimit(peer.mtu))
        val result = output.copyOfRange(peer.cursor, end)
        peer.cursor = end
        peer.lastActivity = SystemClock.elapsedRealtime()
        if (end == output.size) {
            peer.output = null
            peer.cursor = 0
        }
        return result
    }

    private fun onReadSent(peer: Peer) {
        if (peer.output != null || peer.sent == peer.offset) return
        peer.sent = peer.offset
        peer.identity?.let { admissions.sent(it, peer.sent) }
        if (peer.sent == bytes.size) peer.phase = Phase.RECEIPT
        publish()
    }

    private fun nextOutput(peer: Peer): ByteArray = when (peer.phase) {
        Phase.PROOF -> {
            val challenge = peer.challenge ?: throw BleProtocolException()
            peer.challenge = null
            challenge.bytes
        }
        Phase.ADMISSION -> {
            val position = admissions.position(peer.identity ?: throw BleProtocolException())
            bleRequire(position >= 0)
            if (position == 0) {
                peer.phase = Phase.RESUME
                keys(peer).seal(byteArrayOf(BleWire.MANIFEST) + bleInt(bytes.size) + digest)
            } else {
                keys(peer).seal(byteArrayOf(BleWire.WAIT) + bleInt(position))
            }
        }
        Phase.DATA -> {
            val plaintext = BleWire.block(bytes, peer.offset)
            try {
                keys(peer).seal(plaintext, digest).also { peer.offset += plaintext.size - Int.SIZE_BYTES }
            } finally {
                plaintext.fill(0)
            }
        }
        Phase.DENIED -> keys(peer).seal(byteArrayOf(BleWire.UNAVAILABLE))
        else -> throw BleProtocolException()
    }

    private fun write(peer: Peer, segment: ByteArray) {
        bleRequire(peer.output == null && segment.size <= BleWire.writeLimit(peer.mtu))
        bleRequire(peer.phase in WRITABLE_PHASES)
        peer.lastActivity = SystemClock.elapsedRealtime()
        val message = peer.input.append(segment) ?: return
        when (peer.phase) {
            Phase.HELLO -> {
                val own = key ?: throw BleProtocolException()
                val hello = BleHello.parse(message)
                val challenge = BleHello.create(own)
                peer.hello = hello
                peer.challenge = challenge
                peer.keys = BleKeys.derive(ticket ?: throw BleProtocolException(), own, hello, challenge, false)
                peer.phase = Phase.PROOF
            }
            Phase.PROOF -> authenticate(peer, message)
            Phase.RESUME -> resume(peer, message)
            Phase.RECEIPT -> acceptReceipt(peer, message)
            else -> throw BleProtocolException()
        }
    }

    private fun authenticate(peer: Peer, message: ByteArray) {
        bleRequire(peer.challenge == null && bleEqual(message, keys(peer).proof))
        val hello = peer.hello ?: throw BleProtocolException()
        val identity = Base64.getEncoder().encodeToString(bleHash(hello.publicKey))
        peer.hello = null
        val number = admissions.join(identity)
        if (number == null) {
            peer.phase = Phase.DENIED
            return
        }
        peer.identity = identity
        peer.number = number
        peer.phase = Phase.ADMISSION
        publish()
    }

    private fun resume(peer: Peer, message: ByteArray) {
        val request = keys(peer).open(message, digest)
        bleRequire(request.size == Int.SIZE_BYTES)
        val offset = ByteBuffer.wrap(request).int
        bleRequire(offset in 0..bytes.size && (offset % BLE_BLOCK_BYTES == 0 || offset == bytes.size))
        bleRequire(admissions.canResume(peer.identity ?: throw BleProtocolException(), offset))
        peer.offset = offset
        peer.sent = offset
        peer.phase = if (offset == bytes.size) Phase.RECEIPT else Phase.DATA
        publish()
    }

    private fun acceptReceipt(peer: Peer, message: ByteArray) {
        val decoded = keys(peer).open(message, digest)
        val stage = BleReceipt.entries.firstOrNull { it.wire == decoded.singleOrNull() }
            ?: throw BleProtocolException()
        bleRequire(stage.follows(peer.receipt))
        if (stage == BleReceipt.RECEIVED) {
            admissions.received(peer.identity ?: throw BleProtocolException())
            peer.receiptDeadline = SystemClock.elapsedRealtime() + TransferTransportSession.RECEIPT_TIMEOUT_MILLIS
        }
        peer.receipt = stage
        receipts.record(peer.number, bytes.size, stage)
        publish()
    }

    private fun keys(peer: Peer): BleKeys = peer.keys ?: throw BleProtocolException()

    private fun respond(device: BluetoothDevice, id: Int, ok: Boolean, value: ByteArray? = null): Boolean {
        if (stopped.get()) return false
        val status = if (ok) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_FAILURE
        return blePlatform { server?.sendResponse(device, id, status, 0, value) } == true
    }

    private fun remove(device: BluetoothDevice, disconnect: Boolean = true) {
        val peer = peers.remove(device)
        peer?.keys?.close()
        peer?.identity?.let(admissions::leave)
        if (disconnect) blePlatform { server?.cancelConnection(device) }
        if (peer?.identity != null) {
            receipts.endWait(peer.number)
            publish()
        }
    }

    private fun publish() {
        val inProgress = peers.values.filter { it.identity != null && it.receipt == null }.map {
            BlePeerStatus(it.number, it.sent, admissions.position(it.identity.orEmpty()))
        }
        mutableState.value = mutableState.value.copy(peers = (inProgress + receipts.statuses).sortedBy { it.number })
    }

    private fun tick() {
        if (stopped.get()) return
        val now = SystemClock.elapsedRealtime()
        if (now >= deadline) {
            stop(BleStatus.EXPIRED)
            return
        }
        peers.filterValues {
            if (it.receiptDeadline > 0) now >= it.receiptDeadline
            else if (it.identity == null) now - it.connectedAt >= BLE_IDLE_MS
            else now - it.lastActivity >= BLE_IDLE_MS
        }.keys.toList().forEach { remove(it) }
        worker.postDelayed(::tick, 1_000L)
    }

    private fun stop(status: BleStatus?) {
        if (!stopped.compareAndSet(false, true)) return
        worker.post {
            worker.removeCallbacksAndMessages(null)
            receiver?.let(context::unregisterReceiver)
            receiver = null
            blePlatform { advertiser?.stopAdvertising(broadcast) }
            peers.keys.toList().forEach { remove(it) }
            blePlatform { server?.close() }
            server = null
            advertiser = null
            bytes.fill(0)
            digest.fill(0)
            ticket?.clear()
            ticket = null
            key = null
            mutableState.value = mutableState.value.copy(status = status ?: BleStatus.IDLE, ticket = null)
            thread.quitSafely()
        }
    }

    private inline fun <T> protocolOrNull(action: () -> T): T? = try {
        action()
    } catch (_: BleProtocolException) {
        null
    }

    private companion object {
        const val MAX_LINKS = 8
        val WRITABLE_PHASES = setOf(Phase.HELLO, Phase.PROOF, Phase.RESUME, Phase.RECEIPT)
    }
}
