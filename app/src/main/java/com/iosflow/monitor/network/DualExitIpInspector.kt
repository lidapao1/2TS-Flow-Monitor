package com.iosflow.monitor.network

import com.iosflow.monitor.data.FlowCalculator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.NetworkInterface
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.resume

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
        get() = HttpClientProvider.derivedClient("dual_ip_inspect_3s") {
            callTimeout(3, TimeUnit.SECONDS)
            connectTimeout(2, TimeUnit.SECONDS)
            readTimeout(2, TimeUnit.SECONDS)
            writeTimeout(2, TimeUnit.SECONDS)
            retryOnConnectionFailure(false)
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

    private fun isValidPublicIp(rawIp: String): Boolean {
        val ip = rawIp.trim()
        if (ip.isEmpty() || ip.contains('*') || ip.length > 46) return false
        if (isPrivateOrReservedIp(ip)) return false
        if (ip.contains(':')) {
            return ip.length >= 4 && ip.all {
                it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.'
            }
        }
        val parts = ip.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            val n = part.toIntOrNull()
            n != null && n in 0..255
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

    suspend fun inspectAll(inspectCalls: MutableList<Call>): NetworkInspectResult =
        inspectAllProgressive(inspectCalls) {}

    suspend fun inspectAllProgressive(
        activeCalls: MutableList<Call>,
        onUpdate: (NetworkInspectResult) -> Unit
    ): NetworkInspectResult = inspectAllProgressive(
        activeCalls = activeCalls,
        initialState = NetworkInspectResult(isLoading = true),
        onUpdate = onUpdate
    )

    suspend fun inspectAllProgressive(
        activeCalls: MutableList<Call>,
        initialState: NetworkInspectResult,
        onUpdate: (NetworkInspectResult) -> Unit
    ): NetworkInspectResult {
        val callbackDispatcher = currentCoroutineContext()[ContinuationInterceptor]
        val stateLock = Any()
        var current = initialState.copy(isLoading = true, isDeferredCellularGuard = false)

        suspend fun emitUpdate(transform: (NetworkInspectResult) -> NetworkInspectResult) {
            synchronized(stateLock) {
                current = transform(current)
            }
            if (callbackDispatcher != null) {
                withContext(callbackDispatcher) {
                    val latest = synchronized(stateLock) { current }
                    onUpdate(latest)
                }
            } else {
                val latest = synchronized(stateLock) { current }
                onUpdate(latest)
            }
        }

        return withContext(Dispatchers.IO) {
            val localIps = detectLocalInterfaceIps()
            emitUpdate { it.copy(localIpSummary = localIps) }

            coroutineScope {
                launch {
                    val dom = fetchDomesticExitInfo(activeCalls)
                    emitUpdate { it.copy(domestic = dom) }
                }
                launch {
                    val ovs = fetchOverseasExitInfo(activeCalls)
                    emitUpdate { it.copy(overseas = ovs) }
                }
                launch {
                    val cf = fetchCloudflareTraceSummary(activeCalls)
                    emitUpdate { it.copy(cfEdgeSummary = cf) }
                }
                launch {
                    val v6 = fetchIpv6Status(activeCalls)
                    emitUpdate { it.copy(ipv6Summary = v6) }
                }

                val latencySpecs = listOf(
                    Triple(0, "国内直连", "https://connect.rom.miui.com/generate_204" to false),
                    Triple(1, "腾讯免流", "https://dldir1.qq.com/weixin/Windows/WeChatSetup.exe" to true),
                    Triple(2, "国际CF", "https://cp.cloudflare.com/generate_204" to false),
                    Triple(3, "Google", "https://www.gstatic.com/generate_204" to false)
                )
                latencySpecs.forEach { (index, label, targetSpec) ->
                    launch {
                        val rtt = measureWarmedHttpRtt(
                            url = targetSpec.first,
                            calls = activeCalls,
                            byteZeroOnly = targetSpec.second
                        )
                        emitUpdate { snap ->
                            val updated = snap.latencyTargets.toMutableList()
                            if (index in updated.indices) {
                                updated[index] = label to rtt
                            }
                            snap.copy(latencyTargets = updated)
                        }
                    }
                }
            }

            emitUpdate { it.copy(isLoading = false) }
            synchronized(stateLock) { current }
        }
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

    private fun hasLocalGlobalIpv6(): Boolean = runCatching {
        val ifaces = NetworkInterface.getNetworkInterfaces() ?: return false
        while (ifaces.hasMoreElements()) {
            val nif = ifaces.nextElement()
            if (!nif.isUp || nif.isLoopback) continue
            val addrs = nif.inetAddresses
            while (addrs.hasMoreElements()) {
                val addr = addrs.nextElement()
                if (addr is Inet6Address &&
                    !addr.isLoopbackAddress &&
                    !addr.isLinkLocalAddress &&
                    !addr.isSiteLocalAddress &&
                    !addr.isAnyLocalAddress &&
                    !addr.isMulticastAddress
                ) {
                    val bytes = addr.address
                    if (bytes.size == 16 && (bytes[0].toInt() and 0xFE) != 0xFC) {
                        return true
                    }
                }
            }
        }
        false
    }.getOrDefault(false)

    private suspend fun <T : Any> raceFirstNonNull(
        timeoutMs: Long,
        tasks: List<suspend () -> T?>
    ): T? {
        if (tasks.isEmpty()) return null
        return withTimeoutOrNull(timeoutMs) {
            val winner = CompletableDeferred<T?>()
            val remaining = AtomicInteger(tasks.size)
            coroutineScope {
                val jobs = tasks.map { task ->
                    launch {
                        val res = try {
                            task()
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            null
                        }
                        if (res != null) {
                            winner.complete(res)
                        } else if (remaining.decrementAndGet() == 0) {
                            winner.complete(null)
                        }
                    }
                }
                try {
                    winner.await()
                } finally {
                    jobs.forEach { it.cancel() }
                }
            }
        }
    }

    private suspend fun executeGetString(
        url: String,
        calls: MutableList<Call>,
        byteZeroOnly: Boolean = false
    ): Pair<Int, String>? = suspendCancellableCoroutine { cont ->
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
        synchronized(calls) { calls += call }
        cont.invokeOnCancellation {
            synchronized(calls) { calls -= call }
            runCatching { call.cancel() }
        }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                synchronized(calls) { calls -= call }
                if (cont.isActive) cont.resume(null)
            }

            override fun onResponse(call: Call, response: Response) {
                val result = try {
                    response.use { resp ->
                        resp.code to resp.body?.string().orEmpty().trim()
                    }
                } catch (_: Exception) {
                    null
                } finally {
                    synchronized(calls) { calls -= call }
                }
                if (cont.isActive) cont.resume(result)
            }
        })
    }

    private fun parseBilibiliIpJson(body: String, rttMs: Int): IpEndpointInfo? {
        if (!body.startsWith("{")) return null
        return runCatching {
            val obj = JSONObject(body)
            if (obj.optInt("code", -1) != 0) return null
            val data = obj.optJSONObject("data") ?: return null
            val ip = data.optString("addr", "").trim()
            if (!isValidPublicIp(ip)) return null
            val country = data.optString("country", "").trim()
            val prov = data.optString("province", "").trim()
            val city = data.optString("city", "").trim()
            val isp = data.optString("isp", "").trim()
            val geo = listOf(country, prov, city).filter { it.isNotBlank() }.distinct().joinToString(" ")
            IpEndpointInfo(
                ip = ip,
                location = geo.ifBlank { country },
                ispOrAsn = isp,
                rttMs = rttMs,
                isChinaIp = country.contains("中国") ||
                    country.equals("China", ignoreCase = true) ||
                    country.equals("CN", ignoreCase = true)
            )
        }.getOrNull()
    }

    private fun parseIpipNetJson(body: String, rttMs: Int): IpEndpointInfo? {
        if (!body.startsWith("{")) return null
        return runCatching {
            val obj = JSONObject(body)
            if (obj.optString("ret") != "ok") return null
            val data = obj.optJSONObject("data") ?: return null
            val ip = data.optString("ip", "").trim()
            if (!isValidPublicIp(ip)) return null
            val locArr = data.optJSONArray("location")
            val rawSlots = buildList {
                if (locArr != null) {
                    for (i in 0 until locArr.length()) {
                        add(locArr.optString(i, "").trim())
                    }
                }
            }
            val country = rawSlots.getOrNull(0).orEmpty()
            val isp = when {
                rawSlots.size >= 5 -> rawSlots[4]
                rawSlots.count { it.isNotEmpty() } >= 4 -> rawSlots.lastOrNull { it.isNotEmpty() }.orEmpty()
                else -> ""
            }
            val geoSlots = if (rawSlots.size >= 5) rawSlots.subList(1, 4) else rawSlots.drop(1)
            val geo = geoSlots.filter { it.isNotBlank() && it != isp }.distinct().joinToString(" ")
            val finalGeo = listOf(country, geo).filter { it.isNotBlank() }.distinct().joinToString(" · ")
            IpEndpointInfo(
                ip = ip,
                location = finalGeo.ifBlank { country },
                ispOrAsn = isp,
                rttMs = rttMs,
                isChinaIp = country.contains("中国") ||
                    country.equals("China", ignoreCase = true) ||
                    country.equals("CN", ignoreCase = true)
            )
        }.getOrNull()
    }

    private fun parseQqNewsIpJson(body: String, rttMs: Int): IpEndpointInfo? {
        if (!body.startsWith("{")) return null
        return runCatching {
            val obj = JSONObject(body)
            val ip = obj.optString("ip", "").trim()
            if (!isValidPublicIp(ip)) return null
            val country = obj.optString("country", "").trim()
            val prov = obj.optString("province", "").trim()
            val city = obj.optString("city", "").trim()
            val isp = obj.optString("isp", "").trim()
            val geo = listOf(country, prov, city).filter { it.isNotBlank() }.distinct().joinToString(" ")
            IpEndpointInfo(
                ip = ip,
                location = geo.ifBlank { country },
                ispOrAsn = isp,
                rttMs = rttMs,
                isChinaIp = country.contains("中国") ||
                    country.equals("China", ignoreCase = true) ||
                    country.equals("CN", ignoreCase = true)
            )
        }.getOrNull()
    }

    private suspend fun fetchDomesticExitInfo(calls: MutableList<Call>): IpEndpointInfo {
        val winner = raceFirstNonNull(
            timeoutMs = 3_000L,
            tasks = listOf<suspend () -> IpEndpointInfo?>(
                {
                    val t0 = System.nanoTime()
                    executeGetString("https://api.bilibili.com/x/web-interface/zone", calls)
                        ?.takeIf { it.first in 200..299 }
                        ?.let { (_, body) ->
                            parseBilibiliIpJson(body, ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1))
                        }
                },
                {
                    val t0 = System.nanoTime()
                    executeGetString("https://api.live.bilibili.com/xlive/web-room/v1/index/getIpInfo", calls)
                        ?.takeIf { it.first in 200..299 }
                        ?.let { (_, body) ->
                            parseBilibiliIpJson(body, ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1))
                        }
                },
                {
                    val t0 = System.nanoTime()
                    executeGetString("https://myip.ipip.net/json", calls)
                        ?.takeIf { it.first in 200..299 }
                        ?.let { (_, body) ->
                            parseIpipNetJson(body, ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1))
                        }
                },
                {
                    val t0 = System.nanoTime()
                    executeGetString("https://r.inews.qq.com/api/ip2city", calls)
                        ?.takeIf { it.first in 200..299 }
                        ?.let { (_, body) ->
                            parseQqNewsIpJson(body, ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1))
                        }
                }
            )
        )
        return winner ?: IpEndpointInfo(error = "国内接口超时")
    }

    private fun parseIpWhoIsJson(body: String, rttMs: Int): IpEndpointInfo? {
        if (!body.startsWith("{")) return null
        return runCatching {
            val obj = JSONObject(body)
            val ip = obj.optString("ip", "").trim()
            if (!obj.optBoolean("success", true) || !isValidPublicIp(ip)) return null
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
            IpEndpointInfo(
                ip = ip,
                location = geo,
                ispOrAsn = asnText,
                rttMs = rttMs,
                isChinaIp = countryCode == "CN" || country.contains("中国")
            )
        }.getOrNull()
    }

    private fun parseIpInfoJson(body: String, rttMs: Int): IpEndpointInfo? {
        if (!body.startsWith("{")) return null
        return runCatching {
            val obj = JSONObject(body)
            val ip = obj.optString("ip", "").trim()
            if (!isValidPublicIp(ip)) return null
            val country = obj.optString("country", "").trim()
            val region = obj.optString("region", "").trim()
            val city = obj.optString("city", "").trim()
            val org = obj.optString("org", "").trim()
            val geo = listOf(country, region, city).filter { it.isNotBlank() }.distinct().joinToString(" ")
            IpEndpointInfo(
                ip = ip,
                location = geo,
                ispOrAsn = org,
                rttMs = rttMs,
                isChinaIp = country.equals("CN", ignoreCase = true)
            )
        }.getOrNull()
    }

    private fun parseCloudflareMetaJson(body: String, rttMs: Int): IpEndpointInfo? {
        if (!body.startsWith("{")) return null
        return runCatching {
            val obj = JSONObject(body)
            val ip = obj.optString("clientIp", "").trim()
            if (!isValidPublicIp(ip)) return null
            val country = obj.optString("country", "").trim()
            val region = obj.optString("region", "").trim()
            val city = obj.optString("city", "").trim()
            val colo = obj.optString("colo", "").trim().uppercase(Locale.US)
            val asn = obj.optInt("asn", 0)
            val asOrg = obj.optString("asOrganization", "").trim()
            val geo = listOf(country, region, city)
                .filter { it.isNotBlank() }
                .distinct()
                .take(3)
                .joinToString(" ")
                .ifBlank { CF_COLO_NAMES[colo] ?: colo }
            val asnText = buildString {
                if (asn > 0) append("AS$asn")
                if (asOrg.isNotBlank()) {
                    if (isNotEmpty()) append(" ")
                    append(asOrg)
                }
            }
            IpEndpointInfo(
                ip = ip,
                location = geo,
                ispOrAsn = asnText,
                rttMs = rttMs,
                isChinaIp = country.equals("CN", ignoreCase = true) || country.contains("中国")
            )
        }.getOrNull()
    }

    private suspend fun fetchOverseasExitInfo(calls: MutableList<Call>): IpEndpointInfo {
        val winner = raceFirstNonNull(
            timeoutMs = 3_000L,
            tasks = listOf<suspend () -> IpEndpointInfo?>(
                {
                    val t0 = System.nanoTime()
                    executeGetString("https://ipwho.is/?lang=zh-CN", calls)
                        ?.takeIf { it.first in 200..299 }
                        ?.let { (_, body) ->
                            parseIpWhoIsJson(body, ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1))
                        }
                },
                {
                    val t0 = System.nanoTime()
                    executeGetString("https://ipinfo.io/json", calls)
                        ?.takeIf { it.first in 200..299 }
                        ?.let { (_, body) ->
                            parseIpInfoJson(body, ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1))
                        }
                },
                {
                    val t0 = System.nanoTime()
                    executeGetString("https://speed.cloudflare.com/meta", calls)
                        ?.takeIf { it.first in 200..299 }
                        ?.let { (_, body) ->
                            parseCloudflareMetaJson(body, ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1))
                        }
                }
            )
        )
        return winner ?: IpEndpointInfo(error = "国外出口不可达")
    }

    private suspend fun fetchCloudflareTraceSummary(calls: MutableList<Call>): String {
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

    private suspend fun fetchIpv6Status(calls: MutableList<Call>): String {
        if (!hasLocalGlobalIpv6()) {
            return "未启用 (仅 IPv4)"
        }
        suspend fun probeIpv6(url: String): String? {
            val res = executeGetString(url, calls)
            val candidate = res?.second.orEmpty().trim()
            return if (res != null && res.first in 200..299 && candidate.contains(':') && isValidPublicIp(candidate)) {
                candidate
            } else {
                null
            }
        }
        val ip = raceFirstNonNull(
            timeoutMs = 2_500L,
            tasks = listOf<suspend () -> String?>(
                { probeIpv6("https://6.ipw.cn") },
                { probeIpv6("https://api6.ipify.org") }
            )
        )
        return if (!ip.isNullOrBlank()) "已启用 ($ip)" else "未启用 (仅 IPv4)"
    }

    private suspend fun executeProbeRtt(
        url: String,
        calls: MutableList<Call>,
        byteZeroOnly: Boolean
    ): Int? = suspendCancellableCoroutine { cont ->
        val req = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", INSPECT_UA)
            .header("Cache-Control", "no-store")
            .apply { if (byteZeroOnly) header("Range", "bytes=0-0") }
            .build()
        val call = inspectClient.newCall(req)
        synchronized(calls) { calls += call }
        cont.invokeOnCancellation {
            synchronized(calls) { calls -= call }
            runCatching { call.cancel() }
        }
        val t0 = System.nanoTime()
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                synchronized(calls) { calls -= call }
                if (cont.isActive) cont.resume(null)
            }

            override fun onResponse(call: Call, response: Response) {
                val rttMs = ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
                val ok = try {
                    response.use { resp ->
                        val body = resp.body
                        if (byteZeroOnly && resp.code == 206 && (body?.contentLength() ?: -1L) in 0L..64L) {
                            body?.byteStream()?.use { stream ->
                                while (stream.read() != -1) {
                                    // Drain tiny 1-byte range payload so HTTP/1.1 keep-alive reuses socket
                                }
                            }
                        } else {
                            body?.close()
                        }
                        resp.code in 200..399
                    }
                } catch (_: Exception) {
                    false
                } finally {
                    synchronized(calls) { calls -= call }
                }
                if (cont.isActive) cont.resume(if (ok) rttMs else null)
            }
        })
    }

    private suspend fun measureWarmedHttpRtt(
        url: String,
        calls: MutableList<Call>,
        byteZeroOnly: Boolean = false
    ): Int? = withTimeoutOrNull(2_500L) {
        val warmOk = executeProbeRtt(url, calls, byteZeroOnly) != null
        if (!warmOk) return@withTimeoutOrNull null
        executeProbeRtt(url, calls, byteZeroOnly)
    }
}
