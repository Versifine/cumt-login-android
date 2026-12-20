package com.versi.cumtlogin

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import java.net.Inet4Address
import java.util.concurrent.ConcurrentHashMap

data class ActiveCampusWifi(
    val network: Network,
    val ssid: String,
    val ipv4: String?,
    val captivePortal: Boolean,
)

object CampusWifi {
    // 实时缓存来自 NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) 的 CUMT_Stu 网卡句柄。
    // 当手机开着 5G 流量时，系统默认网络仍是蜂窝，但这里始终保有 wlan0 的准确 Network 对象。
    private val trackedNetworks = ConcurrentHashMap<Long, ActiveCampusWifi>()

    fun buildWifiListenRequest(captivePortalOnly: Boolean = false): NetworkRequest =
        NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .apply {
                if (captivePortalOnly) {
                    addCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
                }
                // 关键：移除 FOREGROUND 与 VALIDATED 要求，确保开启 5G 移动数据 + 系统智能选网时，
                // 未认证的后台探测态 CUMT_Stu Wi-Fi 也能在第一时间触发回调。
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    removeCapability(NetworkCapabilities.NET_CAPABILITY_FOREGROUND)
                }
                removeCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            }
            .build()

    fun updateTracked(wifi: ActiveCampusWifi) {
        trackedNetworks[wifi.network.networkHandle] = wifi
    }

    fun getTracked(handle: Long): ActiveCampusWifi? = trackedNetworks[handle]

    fun removeTracked(handle: Long): ActiveCampusWifi? = trackedNetworks.remove(handle)

    fun clearTracked() {
        trackedNetworks.clear()
    }

    fun resolveSsid(context: Context, caps: NetworkCapabilities?): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val info = caps?.transportInfo as? WifiInfo
            val fromCaps = PortalProtocol.normalizeSsid(info?.ssid)
            if (fromCaps != null) return fromCaps
        }
        return try {
            val wm = context.applicationContext.getSystemService(WifiManager::class.java)
            @Suppress("DEPRECATION")
            PortalProtocol.normalizeSsid(wm?.connectionInfo?.ssid)
        } catch (_: SecurityException) {
            null
        }
    }

    fun extractIpv4(linkProperties: LinkProperties?): String? {
        if (linkProperties == null) return null
        return linkProperties.linkAddresses
            .map { it.address }
            .filterIsInstance<Inet4Address>()
            .map { it.hostAddress }
            .firstOrNull { PortalProtocol.isCampusIpv4(it) }
    }

    fun extractIpv4(cm: ConnectivityManager, network: Network): String? =
        extractIpv4(cm.getLinkProperties(network))

    fun inspectNetwork(
        context: Context,
        network: Network,
        providedCaps: NetworkCapabilities? = null,
        providedLinkProperties: LinkProperties? = null,
    ): ActiveCampusWifi? {
        val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return null
        val caps = providedCaps ?: cm.getNetworkCapabilities(network) ?: return null
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return null
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) return null
        val tracked = trackedNetworks[network.networkHandle]
        val ssid = resolveSsid(context, caps) ?: tracked?.ssid ?: return null
        if (!PortalProtocol.isTargetSsid(ssid)) return null
        val ipv4 = extractIpv4(providedLinkProperties) ?: extractIpv4(cm, network) ?: tracked?.ipv4
        return ActiveCampusWifi(
            network = network,
            ssid = ssid,
            ipv4 = ipv4,
            captivePortal = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
        )
    }

    fun findActive(context: Context, preferredNetwork: Network? = null): ActiveCampusWifi? {
        val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return null
        if (preferredNetwork != null) {
            inspectNetwork(context, preferredNetwork)?.let { return it }
            trackedNetworks[preferredNetwork.networkHandle]?.let { cached ->
                if (cm.getNetworkCapabilities(cached.network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
                    return cached.copy(ipv4 = extractIpv4(cm, cached.network) ?: cached.ipv4)
                }
                trackedNetworks.remove(cached.network.networkHandle)
            }
        }
        for (cached in trackedNetworks.values) {
            val caps = cm.getNetworkCapabilities(cached.network)
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            ) {
                return cached.copy(
                    ipv4 = extractIpv4(cm, cached.network) ?: cached.ipv4,
                    captivePortal = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
                )
            } else {
                trackedNetworks.remove(cached.network.networkHandle)
            }
        }
        val active = cm.activeNetwork
        if (active != null && active != preferredNetwork) {
            inspectNetwork(context, active)?.let { return it }
        }
        @Suppress("DEPRECATION")
        for (net in cm.allNetworks) {
            if (net == preferredNetwork || net == active) continue
            inspectNetwork(context, net)?.let { return it }
        }
        return null
    }
}
