package com.iosflow.monitor.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.net.NetworkInterface

data class NetworkEnvSnapshot(
    val hasCellular: Boolean,
    val hasWifi: Boolean,
    val hasVpn: Boolean,
    val shortBadge: String,
    val detailTip: String
) {
    val isSafeCellularVpn: Boolean get() = hasCellular && !hasWifi && hasVpn
    val isDirectCellularWarning: Boolean get() = hasCellular && !hasWifi && !hasVpn
}

object NetworkEnvInspector {

    private val TUNNEL_IFACE_REGEX = Regex(
        "^(tun|tap|utun|ppp|wg|clash|meta|sing|mihomo|nekobox|v2ray|xray)\\d*$",
        RegexOption.IGNORE_CASE
    )

    fun isTunnelInterfaceName(rawName: String): Boolean {
        val clean = rawName.trim()
        return clean.isNotEmpty() && TUNNEL_IFACE_REGEX.matches(clean)
    }

    private fun hasActiveTunnelNetworkInterface(): Boolean {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return false
            while (interfaces.hasMoreElements()) {
                val ni = interfaces.nextElement()
                if (!ni.isUp || ni.isLoopback) continue
                if (isTunnelInterfaceName(ni.name) && ni.inetAddresses.hasMoreElements()) {
                    return true
                }
            }
            false
        }.getOrDefault(false)
    }

    fun classify(
        hasCellular: Boolean,
        hasWifi: Boolean,
        hasVpn: Boolean
    ): NetworkEnvSnapshot {
        return when {
            hasVpn && hasWifi -> NetworkEnvSnapshot(
                hasCellular = hasCellular,
                hasWifi = true,
                hasVpn = true,
                shortBadge = "Wi-Fi · VPN代理",
                detailTip = "当前走 Wi-Fi + VPN 隧道；若需实测运营商免流跳点，请先关闭 Wi-Fi 切换至移动数据"
            )
            hasVpn && hasCellular -> NetworkEnvSnapshot(
                hasCellular = true,
                hasWifi = false,
                hasVpn = true,
                shortBadge = "数据 · VPN代理",
                detailTip = "当前处于蜂窝移动数据 + VPN 代理环境，适合监测免流与定向流量跳点"
            )
            hasVpn -> NetworkEnvSnapshot(
                hasCellular = false,
                hasWifi = false,
                hasVpn = true,
                shortBadge = "VPN代理已连",
                detailTip = "已检测到 VPN 隧道连接"
            )
            hasWifi -> NetworkEnvSnapshot(
                hasCellular = hasCellular,
                hasWifi = true,
                hasVpn = false,
                shortBadge = "Wi-Fi直连",
                detailTip = "当前使用 Wi-Fi 网络直连，不会消耗蜂窝套餐流量"
            )
            hasCellular -> NetworkEnvSnapshot(
                hasCellular = true,
                hasWifi = false,
                hasVpn = false,
                shortBadge = "数据直连 · 无VPN",
                detailTip = "当前处于蜂窝移动数据直连（未检测到 Clash/V2Ray 等 VPN 代理），若依赖代理免流请注意防跳点"
            )
            else -> NetworkEnvSnapshot(
                hasCellular = false,
                hasWifi = false,
                hasVpn = false,
                shortBadge = "无网络连接",
                detailTip = "当前未检测到可用数据或 Wi-Fi 网络"
            )
        }
    }

    fun didDropVpnToDirectCellular(
        previous: NetworkEnvSnapshot?,
        current: NetworkEnvSnapshot
    ): Boolean {
        if (previous == null) return false
        return previous.hasVpn && !current.hasVpn && current.hasCellular && !current.hasWifi
    }

    @Suppress("DEPRECATION")
    fun inspect(context: Context): NetworkEnvSnapshot {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return classify(hasCellular = false, hasWifi = false, hasVpn = false)
            var hasCell = false
            var hasWifi = false
            var hasVpn = false

            val active = cm.activeNetwork
            val activeCaps = active?.let { cm.getNetworkCapabilities(it) }
            if (activeCaps != null) {
                if (activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) hasCell = true
                if (activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) hasWifi = true
                if (activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) hasVpn = true
            }
            for (net in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(net) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) hasVpn = true
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                ) {
                    hasWifi = true
                }
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                ) {
                    hasCell = true
                }
            }
            if (!hasVpn) {
                val hasDefaultProxy = runCatching { cm.defaultProxy != null }.getOrDefault(false)
                if (hasDefaultProxy || hasActiveTunnelNetworkInterface()) {
                    hasVpn = true
                }
            }
            classify(hasCellular = hasCell, hasWifi = hasWifi, hasVpn = hasVpn)
        }.getOrElse {
            classify(hasCellular = false, hasWifi = false, hasVpn = false)
        }
    }
}
