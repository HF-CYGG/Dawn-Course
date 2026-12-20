package com.dawncourse.core.data.repository

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.CancellationException

/** 只接受系统报告为实际 Wi-Fi 的网络，包括仅访问局域网的 WebDAV。 */
fun ConnectivityManager.isWebDavWifi(network: Network): Boolean =
    getNetworkCapabilities(network)?.isPhysicalWifi() == true

/** 只监听本次固定的 Network，默认网络切换不改变已绑定上传的路由。 */
internal fun ConnectivityManager.watchWebDavWifiLoss(network: Network, onUnavailable: () -> Unit): () -> Unit {
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onLost(lost: Network) {
            if (lost == network) onUnavailable()
        }

        override fun onCapabilitiesChanged(changed: Network, capabilities: NetworkCapabilities) {
            if (changed == network && !capabilities.isPhysicalWifi()) onUnavailable()
        }
    }
    registerNetworkCallback(
        NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(),
        callback,
    )
    return { unregisterNetworkCallback(callback) }
}

private fun NetworkCapabilities.isPhysicalWifi(): Boolean =
    hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
        hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
        !hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)

/** 区分本次网络丢失与 WorkManager 对整项任务的取消。 */
internal class WebDavWifiLost : CancellationException("自动备份使用的 Wi-Fi 已断开")
