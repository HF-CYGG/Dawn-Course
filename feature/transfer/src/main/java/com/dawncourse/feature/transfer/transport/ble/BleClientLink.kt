package com.dawncourse.feature.transfer.transport.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

internal class BleLinkException : Exception()

/** 仅寻找票据指定的发送会话。找到设备或取消后立即释放扫描。 */
@SuppressLint("MissingPermission")
internal suspend fun bleFindSender(context: Context, ticket: BleTicket): BluetoothDevice {
    val scanner = blePlatform { bleAdapter(context)?.bluetoothLeScanner } ?: throw BleLinkException()
    val result = CompletableDeferred<BluetoothDevice>()
    val tag = ticket.discovery
    val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, resultItem: ScanResult) {
            val data = resultItem.scanRecord?.getServiceData(BLE_SERVICE_PARCEL)
            if (data != null && data.contentEquals(tag)) result.complete(resultItem.device)
        }

        override fun onScanFailed(errorCode: Int) {
            result.completeExceptionally(BleLinkException())
        }
    }
    val filter = ScanFilter.Builder().setServiceUuid(BLE_SERVICE_PARCEL).build()
    val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
    try {
        if (blePlatform {
                scanner.startScan(listOf(filter), settings, callback)
                true
            } != true) throw BleLinkException()
        return withTimeoutOrNull(12_000L) { result.await() } ?: throw BleLinkException()
    } finally {
        blePlatform { scanner.stopScan(callback) }
    }
}

/** 一个协程串行发起 ATT 操作。Android 回调只递送完成事件，取消后关闭该 GATT 实例。 */
@SuppressLint("MissingPermission", "DEPRECATION")
internal class BleClientLink : AutoCloseable {
    private enum class Operation {
        /** 物理连接建立。 */
        CONNECT,
        /** 协商的 ATT MTU。 */
        MTU,
        /** 发现服务与特征。 */
        SERVICES,
        /** 一次读响应。 */
        READ,
        /** 一次写确认。 */
        WRITE,
    }

    private data class Event(val operation: Operation, val status: Int, val mtu: Int = 23, val value: ByteArray? = null)

    private val events = Channel<Event>(16)
    val disconnected = CompletableDeferred<Unit>()
    private var gatt: BluetoothGatt? = null
    private var input: BluetoothGattCharacteristic? = null
    private var output: BluetoothGattCharacteristic? = null
    private var mtu = 23

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                events.trySend(Event(Operation.CONNECT, status))
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                signalDisconnect()
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            events.trySend(Event(Operation.MTU, status, mtu))
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            events.trySend(Event(Operation.SERVICES, status))
        }

        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int,
        ) {
            if (characteristic.uuid == BLE_OUTPUT) events.trySend(Event(Operation.READ, status, value = value.copyOf()))
        }

        @Deprecated("用于 API 26–32 的系统回调")
        override fun onCharacteristicRead(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && characteristic.uuid == BLE_OUTPUT) {
                events.trySend(Event(Operation.READ, status, value = characteristic.value?.copyOf()))
            }
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (characteristic.uuid == BLE_INPUT) events.trySend(Event(Operation.WRITE, status))
        }
    }

    suspend fun connect(context: Context, device: BluetoothDevice) {
        val link = blePlatform { device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE) }
            ?: throw BleLinkException()
        gatt = link
        await(Operation.CONNECT)
        if (blePlatform { link.requestMtu(517) } == true) {
            // 部分旧控制器不回调 MTU。以 23 起步，后到的回调仍可更新上限。
            withTimeoutOrNull(2_000L) { await(Operation.MTU, requireSuccess = false) }
        }
        blePlatform { link.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) }
        if (blePlatform { link.discoverServices() } != true) throw BleLinkException()
        await(Operation.SERVICES)
        val service = link.getService(BLE_SERVICE) ?: throw BleLinkException()
        input = service.getCharacteristic(BLE_INPUT) ?: throw BleLinkException()
        output = service.getCharacteristic(BLE_OUTPUT) ?: throw BleLinkException()
    }

    suspend fun write(message: ByteArray) {
        val link = gatt ?: throw BleLinkException()
        val characteristic = input ?: throw BleLinkException()
        val frame = bleFrame(message)
        var offset = 0
        while (offset < frame.size) {
            val end = minOf(frame.size, offset + BleWire.writeLimit(mtu))
            val value = frame.copyOfRange(offset, end)
            val started = blePlatform {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    link.writeCharacteristic(characteristic, value, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) ==
                        BluetoothStatusCodes.SUCCESS
                } else {
                    characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    characteristic.value = value
                    link.writeCharacteristic(characteristic)
                }
            }
            if (started != true) throw BleLinkException()
            await(Operation.WRITE)
            offset = end
        }
    }

    suspend fun read(maxBytes: Int): ByteArray {
        val link = gatt ?: throw BleLinkException()
        val characteristic = output ?: throw BleLinkException()
        val frame = BleFrameReader(maxBytes)
        while (true) {
            if (blePlatform { link.readCharacteristic(characteristic) } != true) throw BleLinkException()
            val piece = await(Operation.READ).value ?: throw BleLinkException()
            bleRequire(piece.size <= 511)
            frame.append(piece)?.let { return it }
        }
    }

    override fun close() {
        signalDisconnect()
        val link = gatt ?: return
        gatt = null
        blePlatform { link.disconnect() }
        blePlatform { link.close() }
    }

    private fun signalDisconnect() {
        disconnected.complete(Unit)
        events.close(BleLinkException())
    }

    private suspend fun await(operation: Operation, requireSuccess: Boolean = true): Event =
        withTimeoutOrNull(8_000L) {
            var event = events.receive()
            while (event.operation == Operation.MTU && operation != Operation.MTU) {
                if (event.status == BluetoothGatt.GATT_SUCCESS) mtu = event.mtu
                event = events.receive()
            }
            if (event.operation != operation || (requireSuccess && event.status != BluetoothGatt.GATT_SUCCESS)) {
                throw BleLinkException()
            }
            if (operation == Operation.MTU && event.status == BluetoothGatt.GATT_SUCCESS) mtu = event.mtu
            event
        } ?: throw BleLinkException()
}
