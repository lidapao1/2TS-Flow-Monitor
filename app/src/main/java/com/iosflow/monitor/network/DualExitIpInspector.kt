package com.iosflow.monitor.network

import com.iosflow.monitor.data.FlowCalculator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Locale
import java.util.concurrent.TimeUnit

data class IpEndpointInfo(
    val ip: String = "",
    val location: String = "",
    val ispOrAsn: String = "",
    val rttMs: Int? = null,
    val isChinaIp: Boolean? = null,
    val error: String? = null
)

data class NetworkInspectResult(
    val isLoading: Boolean = true,
    val isDeferredCellularGuard: Boolean = false,
    val domestic: IpEndpointInfo = IpEndpointInfo(),
    val overseas: IpEndpointInfo = IpEndpointInfo(),
    val localIpSummary: String = "检测中...",
    val cfEdgeSummary: String = "检测中...",
    val ipv6Summary: String = "检测中...",
    val latencyTargets: List<Pair<String, Int?>> = listOf(
        "国内直连" to null,
        "腾讯免流" to null,
        "国际CF" to null,
        "Google" to null
    )
)

/**
 * Dual-exit IP, split-tunneling route, Cloudflare colo, IPv6, and warmed keep-alive RTT inspector.
 * Extracted from SpeedTestSheet to keep UI lean and share HttpClientProvider's connection pool.
 */
object DualExitIpInspector {

    private const val INSPECT_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"

    private val CF_COLO_NAMES = mapOf(
        "NRT" to "日本东京",
        "KIX" to "日本大阪",
        "HKG" to "中国香港",
        "TPE" to "中国台北",
        "SIN" to "新加坡",
        "ICN" to "韩国首尔",
        "LAX" to "美国洛杉矶",
        "SJC" to "美国圣何塞",
        "SEA" to "美国西雅图",
        "ORD" to "美国芝加哥",
        "EWR" to "美国纽瓦克",
        "IAD" to "美国阿什本",
        "DFW" to "美国达拉斯",
        "FRA" to "德国法兰克福",
        "AMS" to "荷兰阿姆斯特丹",
        "LHR" to "英国伦敦",
        "CDG" to "法国巴黎",
        "SYD" to "澳大利亚悉尼",
        "BOM" to "印度孟买",
        "BKK" to "泰国曼谷",
        "KUL" to "马来西亚吉隆坡",
        "DXB" to "阿联酋迪拜",
        "YYZ" to "加拿大多伦多"
    )

    private val inspectClient: OkHttpClient
        get() = HttpClientProvider.derivedClient("dual_ip_inspect_5s") {
            callTimeout(8, TimeUnit.SECONDS)
            connectTimeout(5, TimeUnit.SECONDS)
            readTimeout(5, TimeUnit.SECONDS)
            writeTimeout(5, TimeUnit.SECONDS)
            cache(null)
        }

    fun buildDeferredCellularInspectState(): NetworkInspectResult = NetworkInspectResult(
        isLoading = false,
        isDeferredCellularGuard = true,
        domestic = IpEndpointInfo(error = "待点击检测"),
        overseas = IpEndpointInfo(error = "待点击检测"),
        localIpSummary = detectLocalInterfaceIps(),
        cfEdgeSummary = "点右上「刷新IP」按需检测",
        ipv6Summary = "待检测"
    )

    fun formatIpTransitionNotice(
        beforeIp: String,
        afterIp: String,
        maskIp: Boolean
    ): String {
        val shownAfter = if (maskIp) FlowCalculator.maskIpForShare(afterIp) else afterIp
        if (afterIp.isBlank()) return "切 IP 后重检完成"
        return if (beforeIp.isNotBlank() && afterIp != beforeIp) {
            val shownBefore = if (maskIp) FlowCalculator.maskIpForShare(beforeIp) else beforeIp
            "已切换 IP：$shownBefore → $shownAfter"
        } else {
            "IP 未变化（仍为 $shownAfter）"
        }
    }

    fun isPrivateOrReservedIp(rawIp: String): Boolean {
        val ip = rawIp.trim().lowercase(Locale.US)
        if (ip.isEmpty()) return true
        if (ip.contains(':')) {
            return ip == "::1" ||
                ip.startsWith("fe80:") ||
                ip.startsWith("fc") ||
                ip.startsWith("fd")
        }
        val parts = ip.split('.')
        if (parts.size != 4) return false
        val o0 = parts[0].toIntOrNull() ?: return false
        val o1 = parts[1].toIntOrNull() ?: return false
        return when {
            o0 == 10 || o0 == 127 || o0 == 0 -> true
            o0 == 172 && o1 in 16..31 -> true
            o0 == 192 && o1 == 168 -> true
            o0 == 169 && o1 == 254 -> true
            o0 == 100 && o1 in 64..127 -> true // RFC 6598 Carrier-Grade NAT
            else -> false
        }
    }

    fun classifyVerdict(
        hasVpn: Boolean,
        defaultIp: String,
        cellularIp: String
    ): Triple<String, String, Boolean?> {
        val dIp = defaultIp.trim()
        val cIp = cellularIp.trim()
        if (dIp.isEmpty() || cIp.isEmpty()) {
            return Triple("等待出口检测完成", "需同时获取默认路由出口与直连出口后判定分流状态", null)
        }
        if (hasVpn) {
            return if (dIp != cIp) {
                Triple("代理隧道分流正常", "默认出口 ($dIp) 与直连出口 ($cIp) 已隔离", true)
            } else {
                Triple("双端出口完全一致（直连未走代理）", "VPN 已开启但出口仍为 $cIp，请检查分流规则或防跳配置", false)
            }
        }
        return if (dIp == cIp) {
            Triple("直连单出口模式", "当前未开启 VPN 隧道，出口为 $cIp", null)
        } else {
            Triple("双出口路由分流中", "国内 $cIp / 国际 $dIp", true)
        }
    }

    suspend fun inspectAll(inspectCalls: MutableList<Call>): NetworkInspectResult = withContext(Dispatchers.IO) {
        val domDeferred = async { fetchDomesticExitInfo(inspectCalls) }
        val ovsDeferred = async { fetchOverseasExitInfo(inspectCalls) }
        val cfDeferred = async { fetchCloudflareTraceSummary(inspectCalls) }
        val v6Deferred = async { fetchIpv6Status(inspectCalls) }
        val latDeferred = async {
            listOf(
                async { "国内直连" to measureWarmedHttpRtt("https://connect.rom.miui.com/generate_204", inspectCalls) },
                async {
                    "腾讯免流" to measureWarmedHttpRtt(
                        "https://dldir1.qq.com/weixin/Windows/WeChatSetup.exe",
                        inspectCalls,
                        byteZeroOnly = true
                    )
                },
                async { "国际CF" to measureWarmedHttpRtt("https://cp.cloudflare.com/generate_204", inspectCalls) },
                async { "Google" to measureWarmedHttpRtt("https://www.gstatic.com/generate_204", inspectCalls) }
            ).map { it.await() }
        }

        NetworkInspectResult(
            isLoading = false,
            domestic = domDeferred.await(),
            overseas = ovsDeferred.await(),
            localIpSummary = detectLocalInterfaceIps(),
            cfEdgeSummary = cfDeferred.await(),
            ipv6Summary = v6Deferred.await(),
            latencyTargets = latDeferred.await()
        )
    }

    fun detectLocalInterfaceIps(): String {
        val ips = runCatching {
            val list = mutableListOf<String>()
            val ifaces = NetworkInterface.getNetworkInterfaces()
            if (ifaces != null) {
                while (ifaces.hasMoreElements()) {
                    val nif = ifaces.nextElement()
                    if (!nif.isUp || nif.isLoopback) continue
                    val addrs = nif.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            val hostAddr = addr.hostAddress?.trim().orEmpty()
                            if (hostAddr.isNotBlank() && hostAddr !in list) {
                                list += hostAddr
                            }
                        }
                    }
                }
            }
            list
        }.getOrDefault(emptyList())
        return if (ips.isEmpty()) "未获取到内网 IP" else ips.take(2).joinToString(" / ")
    }

    private fun executeGetString(url: String, calls: MutableList<Call>, byteZeroOnly: Boolean = false): Pair<Int, String>? {
        val req = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", INSPECT_UA)
            .header("Cache-Control", "no-store")
            .apply {
                if (byteZeroOnly) header("Range", "bytes=0-0")
            }
            .build()
        val call = inspectClient.newCall(req)
        calls += call
        return try {
            call.execute().use { resp ->
                resp.code to resp.body?.string().orEmpty().trim()
            }
        } catch (_: Exception) {
            null
        } finally {
            calls -= call
        }
    }

    private fun fetchDomesticExitInfo(calls: MutableList<Call>): IpEndpointInfo {
        val t0 = System.nanoTime()
        executeGetString("https://myip.ipip.net/json", calls)?.let { (code, body) ->
            if (code in 200..299 && body.startsWith("{")) {
                val rtt = ((System.nanoTime() - t0) / 1_000_000L).toInt()
                runCatching {
                    val obj = JSONObject(body)
                    if (obj.optString("ret") == "ok") {
                        val data = obj.optJSONObject("data")
                        val ip = data?.optString("ip", "").orEmpty().trim()
                        val locArr = data?.optJSONArray("location")
                        val parts = buildList {
                            if (locArr != null) {
                                for (i in 0 until locArr.length()) {
                                    val s = locArr.optString(i, "").trim()
                                    if (s.isNotEmpty()) add(s)
                                }
                            }
                        }
                        if (ip.isNotBlank()) {
                            val country = parts.firstOrNull().orEmpty()
                            val isp = if (parts.size >= 4) parts.last() else ""
                            val geo = parts.drop(1).let { if (isp.isNotBlank() && it.size > 1) it.dropLast(1) else it }
                                .distinct().joinToString(" ")
                            val finalGeo = listOf(country, geo).filter { it.isNotBlank() }.distinct().joinToString(" · ")
                            return IpEndpointInfo(
                                ip = ip,
                                location = finalGeo.ifBlank { country },
                                ispOrAsn = isp,
                                rttMs = rtt,
                                isChinaIp = country.contains("中国")
                            )
                        }
                    }
                }
            }
        }

        val t1 = System.nanoTime()
        executeGetString("https://r.inews.qq.com/api/ip2city", calls)?.let { (code, body) ->
            if (code in 200..299 && body.startsWith("{")) {
                val rtt = ((System.nanoTime() - t1) / 1_000_000L).toInt()
                runCatching {
                    val obj = JSONObject(body)
                    val ip = obj.optString("ip", "").trim()
                    if (ip.isNotBlank()) {
                        val country = obj.optString("country", "").trim()
                        val prov = obj.optString("province", "").trim()
                        val city = obj.optString("city", "").trim()
                        val isp = obj.optString("isp", "").trim()
                        val geo = listOf(country, prov, city).filter { it.isNotBlank() }.distinct().joinToString(" ")
                        return IpEndpointInfo(
                            ip = ip,
                            location = geo,
                            ispOrAsn = isp,
                            rttMs = rtt,
                            isChinaIp = country.contains("中国") || country.equals("China", ignoreCase = true)
                        )
                    }
                }
            }
        }

        val t2 = System.nanoTime()
        executeGetString("https://4.ipw.cn", calls)?.let { (code, body) ->
            if (code in 200..299 && body.count { it == '.' } == 3) {
                return IpEndpointInfo(
                    ip = body,
                    location = "中国直连",
                    rttMs = ((System.nanoTime() - t2) / 1_000_000L).toInt(),
                    isChinaIp = true
                )
            }
        }

        return IpEndpointInfo(error = "国内接口超时")
    }

    private fun fetchOverseasExitInfo(calls: MutableList<Call>): IpEndpointInfo {
        val t0 = System.nanoTime()
        executeGetString("https://ipwho.is/?lang=zh-CN", calls)?.let { (code, body) ->
            if (code in 200..299 && body.startsWith("{")) {
                val rtt = ((System.nanoTime() - t0) / 1_000_000L).toInt()
                runCatching {
                    val obj = JSONObject(body)
                    val ip = obj.optString("ip", "").trim()
                    if (obj.optBoolean("success", true) && ip.isNotBlank()) {
                        val country = obj.optString("country", "").trim()
                        val region = obj.optString("region", "").trim()
                        val city = obj.optString("city", "").trim()
                        val conn = obj.optJSONObject("connection")
                        val asn = conn?.optInt("asn", 0) ?: 0
                        val isp = conn?.optString("isp", "").orEmpty()
                            .ifBlank { conn?.optString("org", "").orEmpty() }
                            .trim()
                        val geo = listOf(country, region, city)
                            .filter { it.isNotBlank() }
                            .distinct()
                            .take(3)
                            .joinToString(" ")
                        val asnText = buildString {
                            if (asn > 0) append("AS$asn")
                            if (isp.isNotBlank()) {
                                if (isNotEmpty()) append(" ")
                                append(isp)
                            }
                        }
                        val countryCode = obj.optString("country_code", "").uppercase(Locale.US)
                        return IpEndpointInfo(
                            ip = ip,
                            location = geo,
                            ispOrAsn = asnText,
                            rttMs = rtt,
                            isChinaIp = countryCode == "CN" || country.contains("中国")
                        )
                    }
                }
            }
        }

        val t1 = System.nanoTime()
        executeGetString("https://ipinfo.io/json", calls)?.let { (code, body) ->
            if (code in 200..299 && body.startsWith("{")) {
                val rtt = ((System.nanoTime() - t1) / 1_000_000L).toInt()
                runCatching {
                    val obj = JSONObject(body)
                    val ip = obj.optString("ip", "").trim()
                    if (ip.isNotBlank()) {
                        val country = obj.optString("country", "").trim()
                        val region = obj.optString("region", "").trim()
                        val city = obj.optString("city", "").trim()
                        val org = obj.optString("org", "").trim()
                        val geo = listOf(country, region, city).filter { it.isNotBlank() }.distinct().joinToString(" ")
                        return IpEndpointInfo(
                            ip = ip,
                            location = geo,
                            ispOrAsn = org,
                            rttMs = rtt,
                            isChinaIp = country.equals("CN", ignoreCase = true)
                        )
                    }
                }
            }
        }

        return IpEndpointInfo(error = "国外出口不可达")
    }

    private fun fetchCloudflareTraceSummary(calls: MutableList<Call>): String {
        val resp = executeGetString("https://www.cloudflare.com/cdn-cgi/trace", calls) ?: return "未连接"
        if (resp.first !in 200..299 || resp.second.isBlank()) return "不可用"
        val map = LinkedHashMap<String, String>()
        resp.second.lines().forEach { line ->
            val idx = line.indexOf('=')
            if (idx > 0) {
                map[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
            }
        }
        val colo = map["colo"].orEmpty().uppercase(Locale.US)
        val loc = map["loc"].orEmpty().uppercase(Locale.US)
        val tls = map["tls"].orEmpty()
        val warp = map["warp"].orEmpty()
        val cityCn = CF_COLO_NAMES[colo]
        return buildString {
            if (colo.isNotBlank()) append(colo) else append("Edge")
            if (!cityCn.isNullOrBlank()) append(" $cityCn") else if (loc.isNotBlank()) append(" ($loc)")
            if (tls.isNotBlank()) append(" · $tls")
            if (warp == "on" || warp == "plus") append(" · WARP")
        }
    }

    private fun fetchIpv6Status(calls: MutableList<Call>): String {
        for (url in listOf("https://6.ipw.cn", "https://api6.ipify.org")) {
            val res = executeGetString(url, calls)
            val ip = res?.second.orEmpty().trim()
            if (res != null && res.first in 200..299 && ip.contains(':') && ip.length in 4..46) {
                return "已启用 ($ip)"
            }
        }
        return "未启用 (仅 IPv4)"
    }

    private fun measureWarmedHttpRtt(
        url: String,
        calls: MutableList<Call>,
        byteZeroOnly: Boolean = false
    ): Int? {
        repeat(2) { round ->
            val req = Request.Builder()
                .url(url)
                .get()
                .header("User-Agent", INSPECT_UA)
                .header("Cache-Control", "no-store")
                .apply { if (byteZeroOnly) header("Range", "bytes=0-0") }
                .build()
            val call = inspectClient.newCall(req)
            calls += call
            val t0 = System.nanoTime()
            val ok = try {
                call.execute().use { resp ->
                    resp.body?.close()
                    resp.code in 200..399
                }
            } catch (_: Exception) {
                false
            } finally {
                calls -= call
            }
            if (round == 1 && ok) {
                return ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
            }
            if (!ok) return null
        }
        return null
    }
}
