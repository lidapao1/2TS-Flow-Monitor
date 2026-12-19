package com.iosflow.monitor.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class NetworkEnvSnapshot(
    val hasCellular: Boolean,
    val hasWifi: Boolean,
    val hasVpn: Boolean,
    val shortBadge: String,
    val detailTip: String,
    val hasTransparentProxy: Boolean = false
) {
    val hasProxyOrVpn: Boolean get() = hasVpn || hasTransparentProxy
    val isSafeCellularVpn: Boolean get() = hasCellular && !hasWifi && hasProxyOrVpn
    val isDirectCellularWarning: Boolean get() = hasCellular && !hasWifi && !hasProxyOrVpn
}

object NetworkEnvInspector {

    private val TUNNEL_IFACE_REGEX = Regex(
        "^(tun|tap|utun|ppp|wg|clash|meta|sing|mihomo|nekobox|v2ray|xray)\\d*$",
        RegexOption.IGNORE_CASE
    )

    private val FAKE_IP_PROBE_HOSTS = listOf("cp.cloudflare.com", "www.google.com")
    private const val PROBE_CACHE_TTL_MS = 4_000L

    private val probeExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "net-env-tproxy-probe").apply { isDaemon = true }
    }
    private val probeInFlight = AtomicBoolean(false)

    @Volatile private var lastNetworkHandle: Long = Long.MIN_VALUE
    @Volatile private var lastProbeAtMs: Long = 0L
    @Volatile private var fakeIpProxyDetected: Boolean = false
    @Volatile private var dualExitProxyDetected: Boolean = false

    private val _envRevision = MutableStateFlow(0)
    val envRevision: StateFlow<Int> = _envRevision.asStateFlow()

    private fun bumpRevision() {
        _envRevision.value = _envRevision.value + 1
    }

    fun isTunnelInterfaceName(rawName: String): Boolean {
        val clean = rawName.trim()
        return clean.isNotEmpty() && TUNNEL_IFACE_REGEX.matches(clean)
    }

    /**
     * Detects Fake-IP DNS addresses injected by Root transparent proxies (sing-box / Mihomo /
     * Clash Meta / BoxForRoot / Surge / Shadowrocket):
     * - IPv4 RFC 2544 benchmark pool `198.18.0.0/15` (`198.18.0.0` - `198.19.255.255`)
     * - IPv6 ULA pool `fc00::/7` (covers sing-box / Mihomo default `fdfe:dcba:9876::/48`)
     * Real public domains like `cp.cloudflare.com` or `www.google.com` never resolve to these.
     */
    fun isFakeIpAddress(addr: InetAddress): Boolean {
        val bytes = addr.address
        return when (bytes.size) {
            4 -> {
                val b0 = bytes[0].toInt() and 0xFF
                val b1 = bytes[1].toInt() and 0xFF
                b0 == 198 && (b1 == 18 || b1 == 19)
            }
            16 -> {
                val b0 = bytes[0].toInt() and 0xFF
                (b0 and 0xFE) == 0xFC
            }
            else -> false
        }
    }

    private fun probeFakeIpDnsSync(): Boolean {
        for (host in FAKE_IP_PROBE_HOSTS) {
            val addrs = runCatching { InetAddress.getAllByName(host) }.getOrNull() ?: continue
            if (addrs.any(::isFakeIpAddress)) {
                return true
            }
        }
        return false
    }

    private fun scheduleTransparentProxyProbe(expectedHandle: Long, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastProbeAtMs < PROBE_CACHE_TTL_MS) return
        if (!probeInFlight.compareAndSet(false, true)) return
        runCatching {
            probeExecutor.execute {
                try {
                    val detected = runCatching { probeFakeIpDnsSync() }.getOrDefault(false)
                    if (lastNetworkHandle == expectedHandle) {
                        val prev = fakeIpProxyDetected
                        fakeIpProxyDetected = detected
                        lastProbeAtMs = System.currentTimeMillis()
                        if (prev != detected) {
                            bumpRevision()
                        }
                    }
                } finally {
                    probeInFlight.set(false)
                }
            }
        }.onFailure {
            probeInFlight.set(false)
        }
    }

    /**
     * Cross-validates transparent proxy detection from dual-exit IP inspection (covers redir-host
     * TPROXY modes that do not use Fake-IP DNS).
     */
    fun reportDualExitIps(domesticIp: String, overseasIp: String) {
        val dom = domesticIp.trim()
        val ovs = overseasIp.trim()
        if (dom.isEmpty() || ovs.isEmpty()) return
        if (DualExitIpInspector.isPrivateOrReservedIp(dom) || DualExitIpInspector.isPrivateOrReservedIp(ovs)) {
            return
        }
        val split = !dom.equals(ovs, ignoreCase = true)
        val prev = dualExitProxyDetected
        dualExitProxyDetected = split
        if (prev != split) {
            bumpRevision()
        }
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
        hasVpn: Boolean,
        hasTransparentProxy: Boolean = false
    ): NetworkEnvSnapshot {
        return when {
            hasVpn && hasWifi -> NetworkEnvSnapshot(
                hasCellular = hasCellular,
                hasWifi = true,
                hasVpn = true,
                hasTransparentProxy = hasTransparentProxy,
                shortBadge = "Wi-Fi · VPN代理",
                detailTip = "当前走 Wi-Fi + VPN 隧道；若需实测运营商免流跳点，请先关闭 Wi-Fi 切换至移动数据"
            )
            hasVpn && hasCellular -> NetworkEnvSnapshot(
                hasCellular = true,
                hasWifi = false,
                hasVpn = true,
                hasTransparentProxy = hasTransparentProxy,
                shortBadge = "数据 · VPN代理",
                detailTip = "当前处于蜂窝移动数据 + VPN 代理环境，适合监测免流与定向流量跳点"
            )
            hasVpn -> NetworkEnvSnapshot(
                hasCellular = false,
                hasWifi = false,
                hasVpn = true,
                hasTransparentProxy = hasTransparentProxy,
                shortBadge = "VPN代理已连",
                detailTip = "已检测到 VPN 隧道连接"
            )
            hasTransparentProxy && hasWifi -> NetworkEnvSnapshot(
                hasCellular = hasCellular,
                hasWifi = true,
                hasVpn = false,
                hasTransparentProxy = true,
                shortBadge = "Wi-Fi · 透明代理",
                detailTip = "已检测到透明代理/分流（如 Box/sing-box/Clash TPROXY）；实测运营商免流跳点请先切回移动数据"
            )
            hasTransparentProxy && hasCellular -> NetworkEnvSnapshot(
                hasCellular = true,
                hasWifi = false,
                hasVpn = false,
                hasTransparentProxy = true,
                shortBadge = "数据 · 透明代理",
                detailTip = "当前处于蜂窝移动数据 + 透明代理/分流环境（TPROXY / Fake-IP），可正常监测免流与定向流量跳点"
            )
            hasTransparentProxy -> NetworkEnvSnapshot(
                hasCellular = false,
                hasWifi = false,
                hasVpn = false,
                hasTransparentProxy = true,
                shortBadge = "透明代理已连",
                detailTip = "已检测到透明代理/分流连接"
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
                detailTip = "当前处于蜂窝移动数据直连（未检测到 VPN 或透明代理），若依赖代理免流请注意防跳点"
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
        return previous.hasProxyOrVpn && !current.hasProxyOrVpn && current.hasCellular && !current.hasWifi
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
            val handle = active?.networkHandle ?: 0L
            if (handle != lastNetworkHandle) {
                lastNetworkHandle = handle
                lastProbeAtMs = 0L
                fakeIpProxyDetected = false
                dualExitProxyDetected = false
            }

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

            var hasTransparent = false
            if (!hasVpn && (hasCell || hasWifi)) {
                scheduleTransparentProxyProbe(handle)
                hasTransparent = fakeIpProxyDetected || dualExitProxyDetected
            }
            classify(
                hasCellular = hasCell,
                hasWifi = hasWifi,
                hasVpn = hasVpn,
                hasTransparentProxy = hasTransparent
            )
        }.getOrElse {
            classify(hasCellular = false, hasWifi = false, hasVpn = false)
        }
    }

    /**
     * Suspends off the main thread to run a fast Fake-IP transparent-proxy probe before returning
     * the updated [NetworkEnvSnapshot]. Safe for coroutines in UI and background services.
     */
    suspend fun inspectAsync(context: Context, forceProbe: Boolean = false): NetworkEnvSnapshot =
        withContext(Dispatchers.IO) {
            val base = inspect(context)
            if (base.hasVpn || (!base.hasCellular && !base.hasWifi)) return@withContext base
            val now = System.currentTimeMillis()
            if (forceProbe || now - lastProbeAtMs >= PROBE_CACHE_TTL_MS) {
                val detected = runCatching {
                    val future = probeExecutor.submit<Boolean> { probeFakeIpDnsSync() }
                    future.get(800L, TimeUnit.MILLISECONDS)
                }.getOrDefault(fakeIpProxyDetected)
                val prev = fakeIpProxyDetected
                fakeIpProxyDetected = detected
                lastProbeAtMs = System.currentTimeMillis()
                if (prev != detected) {
                    bumpRevision()
                }
            }
            inspect(context)
        }
}
