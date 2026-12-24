package com.dawncourse.feature.transfer.transport.lan

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.TetheringInterface
import android.net.TetheringManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Build.VERSION.SDK_INT
import android.os.Build.VERSION_CODES.TIRAMISU
import android.os.ext.SdkExtensions
import androidx.annotation.RequiresApi
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

internal const val LAN_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
internal const val LAN_HOTSPOT_HOST_API = 36
private const val SERVICE_TYPE = "_dawnshare._tcp."
private val callbackExecutor = Executor { it.run() }

internal fun requiresLanPermission(context: Context): Boolean =
    Build.VERSION.SDK_INT >= 37 && context.applicationInfo.targetSdkVersion >= 37

internal fun hasLanPermission(context: Context): Boolean = !requiresLanPermission(context) ||
    context.checkSelfPermission(LAN_PERMISSION) == PackageManager.PERMISSION_GRANTED

/** Wi-Fi 客户端使用 Android Network 约束出站路由。热点下游没有 Network，只接受系统报告的 Wi-Fi 热点接口。 */
internal data class LanLink(
    val address: Inet4Address,
    val prefix: Int,
    val interfaceName: String,
    val network: Network?,
) {
    fun admits(peer: java.net.InetAddress): Boolean = isLanPeer(address, prefix, peer)

    fun connect(socket: Socket, target: Inet4Address, port: Int) {
        if (!admits(target)) throw LanException(LanFailure.WRONG_NETWORK)
        network?.bindSocket(socket)
        socket.bind(InetSocketAddress(address, 0))
        socket.connect(InetSocketAddress(target, port), 3_000)
    }
}

internal class LanLinks(private val connectivity: ConnectivityManager, private val hotspotNames: () -> Set<String>) {
    @Suppress("DEPRECATION") // API 26 同样需要查找非默认的无网 Wi-Fi。
    fun current(): List<LanLink> = buildList {
        hotspotNames().forEach { name ->
            val link = NetworkInterface.getByName(name) ?: return@forEach
            if (link.isUp && !link.isLoopback) {
                link.interfaceAddresses.forEach { entry ->
                    val address = entry.address
                    val prefix = entry.networkPrefixLength.toInt()
                    if (address is Inet4Address && address.isLanAddress() && prefix in 1..30) {
                        add(LanLink(address, prefix, name, null))
                    }
                }
            }
        }
        connectivity.allNetworks.forEach { network ->
            val capabilities = connectivity.getNetworkCapabilities(network) ?: return@forEach
            if (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            ) return@forEach
            val properties = connectivity.getLinkProperties(network) ?: return@forEach
            val name = properties.interfaceName ?: return@forEach
            properties.linkAddresses.forEach { entry ->
                val address = entry.address
                if (address is Inet4Address && address.isLanAddress() && entry.prefixLength in 1..30) {
                    add(LanLink(address, entry.prefixLength, name, network))
                }
            }
        }
    }.distinct()
}

internal suspend fun <T> withLanLinks(context: Context, block: suspend (LanLinks) -> T): T {
    if (!hasLanPermission(context) ||
        context.checkSelfPermission(Manifest.permission.ACCESS_NETWORK_STATE) != PackageManager.PERMISSION_GRANTED
    ) throw LanException(LanFailure.PERMISSION)
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
        ?: throw LanException(LanFailure.NO_LINK)
    return if (Build.VERSION.SDK_INT >= LAN_HOTSPOT_HOST_API) withHotspotLinks(context, connectivity, block)
    else block(LanLinks(connectivity) { emptySet() })
}

@RequiresApi(LAN_HOTSPOT_HOST_API)
private suspend fun <T> withHotspotLinks(
    context: Context,
    connectivity: ConnectivityManager,
    block: suspend (LanLinks) -> T,
): T {
    val tethering = context.getSystemService(TetheringManager::class.java)
        ?: return block(LanLinks(connectivity) { emptySet() })
    val names = AtomicReference(emptySet<String>())
    val initial = CompletableDeferred<Unit>()
    val listener = object : TetheringManager.TetheringEventCallback {
        override fun onTetheredInterfacesChanged(interfaces: MutableSet<TetheringInterface>) {
            names.set(interfaces.filter { it.type == TetheringManager.TETHERING_WIFI }
                .map { it.`interface` }.toSet())
            initial.complete(Unit)
        }
    }
    val registered = try {
        tethering.registerTetheringEventCallback(callbackExecutor, listener)
        true
    } catch (_: SecurityException) {
        // 部分系统限制读取热点下游，普通 Wi-Fi 仍可使用。
        false
    }
    try {
        if (registered) withTimeoutOrNull(1_000L) { initial.await() }
        return block(LanLinks(connectivity, names::get))
    } finally {
        if (registered) runCatching { tethering.unregisterTetheringEventCallback(listener) }
    }
}

/** 系统 NSD 只公布随机服务名和端口。广播失败时，二维码中的固定地址仍可直接使用。 */
internal fun advertiseLan(context: Context, link: LanLink, pairing: LanPairing): AutoCloseable {
    val nsd = context.getSystemService(NsdManager::class.java) ?: return AutoCloseable {}
    val lock = legacyMulticastLock(context)
    val listener = object : NsdManager.RegistrationListener {
        override fun onServiceRegistered(info: NsdServiceInfo) = Unit
        override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) = Unit
        override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
        override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) = Unit
    }
    val info = NsdServiceInfo().apply {
        serviceName = pairing.serviceName
        serviceType = SERVICE_TYPE
        port = pairing.port
        if (SDK_INT >= TIRAMISU && SdkExtensions.getExtensionVersion(TIRAMISU) >= 3) {
            setNetwork(link.network)
        }
    }
    val started = runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }.isSuccess
    return AutoCloseable {
        if (started) runCatching { nsd.unregisterService(listener) }
        releaseMulticastLock(lock)
    }
}

/** 发现仅解析配对串指定的服务，查不到或返回不可信地址时交给数字地址直连。 */
@Suppress("DEPRECATION") // 旧版系统使用一次性解析，支持时在截止或取消时停止。
internal suspend fun discoverLan(context: Context, pairing: LanPairing, links: List<LanLink>): Inet4Address? {
    val nsd = context.getSystemService(NsdManager::class.java) ?: return null
    val lock = legacyMulticastLock(context)
    val found = Channel<NsdServiceInfo>(capacity = 1)
    val listener = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(type: String) = Unit
        override fun onDiscoveryStopped(type: String) = Unit
        override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
        override fun onStartDiscoveryFailed(type: String, code: Int) { found.close() }
        override fun onServiceLost(info: NsdServiceInfo) = Unit
        override fun onServiceFound(info: NsdServiceInfo) {
            if (info.serviceName != pairing.serviceName) return
            if (SDK_INT >= TIRAMISU && SdkExtensions.getExtensionVersion(TIRAMISU) >= 3) {
                // 热点下游的 Network 为 `null`，仍需与候选链路精确匹配。
                val network = info.network
                if (links.none { it.network == network }) return
            }
            found.trySend(info)
        }
    }
    var started = false
    try {
        val scope = links.map { it.network }.distinct().singleOrNull()
        if (SDK_INT >= TIRAMISU && SdkExtensions.getExtensionVersion(TIRAMISU) >= 3 && scope != null) {
            nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, scope, callbackExecutor, listener)
        } else {
            nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        }
        started = true
        return withTimeoutOrNull(2_500L) {
            val info = found.receiveCatching().getOrNull() ?: return@withTimeoutOrNull null
            val resolved = resolveLan(nsd, info) ?: return@withTimeoutOrNull null
            if (resolved.serviceName != pairing.serviceName || resolved.port != pairing.port) return@withTimeoutOrNull null
            val addresses = if (SDK_INT >= TIRAMISU && SdkExtensions.getExtensionVersion(TIRAMISU) >= 7) {
                resolved.hostAddresses
            } else {
                listOfNotNull(resolved.host)
            }
            val matchingLinks = if (SDK_INT >= TIRAMISU && SdkExtensions.getExtensionVersion(TIRAMISU) >= 3) {
                val network = resolved.network
                links.filter { it.network == network }
            } else {
                links
            }
            addresses.filterIsInstance<Inet4Address>().firstOrNull { address ->
                matchingLinks.any { it.admits(address) }
            }
        }
    } catch (_: SecurityException) {
        return null
    } catch (_: IllegalArgumentException) {
        return null
    } finally {
        if (started) runCatching { nsd.stopServiceDiscovery(listener) }
        found.cancel()
        releaseMulticastLock(lock)
    }
}

@Suppress("DEPRECATION")
private suspend fun resolveLan(nsd: NsdManager, info: NsdServiceInfo): NsdServiceInfo? {
    val result = CompletableDeferred<NsdServiceInfo?>()
    val listener = object : NsdManager.ResolveListener {
        override fun onResolveFailed(service: NsdServiceInfo, code: Int) { result.complete(null) }
        override fun onServiceResolved(service: NsdServiceInfo) { result.complete(service) }
    }
    nsd.resolveService(info, listener)
    return try {
        result.await()
    } finally {
        if (!result.isCompleted && SDK_INT >= TIRAMISU && SdkExtensions.getExtensionVersion(TIRAMISU) >= 7) {
            runCatching { nsd.stopServiceResolution(listener) }
        }
        result.cancel()
    }
}

private fun legacyMulticastLock(context: Context): WifiManager.MulticastLock? {
    if (SDK_INT >= TIRAMISU && SdkExtensions.getExtensionVersion(TIRAMISU) >= 7) return null
    if (context.checkSelfPermission(Manifest.permission.CHANGE_WIFI_MULTICAST_STATE) != PackageManager.PERMISSION_GRANTED) {
        return null
    }
    return runCatching {
        context.getSystemService(WifiManager::class.java)?.createMulticastLock("dawn-transfer")?.apply {
            setReferenceCounted(false)
            acquire()
        }
    }.getOrNull()
}

private fun releaseMulticastLock(lock: WifiManager.MulticastLock?) {
    if (lock?.isHeld == true) runCatching { lock.release() }
}
