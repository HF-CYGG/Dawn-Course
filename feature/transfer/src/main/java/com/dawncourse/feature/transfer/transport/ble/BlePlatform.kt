package com.dawncourse.feature.transfer.transport.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import java.util.UUID

internal val BLE_SERVICE = UUID.fromString("f8d21794-e746-4a37-8bde-1c6023cfcb09")
internal val BLE_SERVICE_PARCEL = ParcelUuid(BLE_SERVICE)
internal val BLE_INPUT = UUID.fromString("f8d21794-e746-4a37-8bde-1c6023cfcb0a")
internal val BLE_OUTPUT = UUID.fromString("f8d21794-e746-4a37-8bde-1c6023cfcb0b")

internal const val BLE_SESSION_MS = 600_000L
internal const val BLE_IDLE_MS = 18_000L

internal enum class BleStatus {
    /** 等待用户启动。 */
    IDLE,
    /** 正在创建 GATT 服务。 */
    STARTING,
    /** 正在广播，等待附近接收端。 */
    ADVERTISING,
    /** 正在寻找票据对应的广播。 */
    SCANNING,
    /** 正在建立连接并认证。 */
    CONNECTING,
    /** 当前下载槽已满。 */
    QUEUED,
    /** 正在接收经过认证的块。 */
    DOWNLOADING,
    /** 正在重新发现同一发送端。 */
    RECONNECTING,
    /** 会话已到截止时间。 */
    EXPIRED,
    /** 蓝牙在会话期间关闭。 */
    BLUETOOTH_OFF,
    /** 启动或无线操作失败。 */
    FAILED,
    /** 连接协议、配对凭据或包认证失败。 */
    INVALID,
    /** 发送方暂时无法接纳连接。 */
    BUSY,
}

internal class BlePairingDisplay(val text: String)

internal data class BleUiState(
    val status: BleStatus = BleStatus.IDLE,
    val sent: Int = 0,
    val total: Int = 0,
    val queue: Int = 0,
    val ticket: BlePairingDisplay? = null,
    val peers: List<BlePeerStatus> = emptyList(),
)

internal fun bleAdapter(context: Context): BluetoothAdapter? =
    context.getSystemService(BluetoothManager::class.java)?.adapter

internal fun blePermissions(sending: Boolean): Array<String> = when {
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> arrayOf(
        Manifest.permission.BLUETOOTH_CONNECT,
        if (sending) Manifest.permission.BLUETOOTH_ADVERTISE else Manifest.permission.BLUETOOTH_SCAN,
    )
    !sending -> arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    else -> emptyArray()
}

internal fun bleGranted(context: Context, permissions: Array<String>): Boolean =
    permissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

internal fun bleLocationReady(context: Context): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return true
    val manager = context.getSystemService(LocationManager::class.java) ?: return false
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        manager.isLocationEnabled
    } else {
        manager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
            manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }
}

@SuppressLint("MissingPermission")
internal fun bleEnabled(adapter: BluetoothAdapter?): Boolean = blePlatform { adapter?.isEnabled == true } == true

/** Nearby 权限可在会话中撤销。关闭资源时也使用同一平台异常边界。 */
internal inline fun <T> blePlatform(action: () -> T): T? = try {
    action()
} catch (_: SecurityException) {
    null
} catch (_: IllegalStateException) {
    null
}

internal fun bleWatchAdapter(context: Context, onChanged: (Int) -> Unit): BroadcastReceiver {
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                onChanged(intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR))
            }
        }
    }
    // 蓝牙栈在系统应用进程中广播，其 UID 可与系统 UID 不同。
    ContextCompat.registerReceiver(context, receiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
        ContextCompat.RECEIVER_EXPORTED)
    return receiver
}
