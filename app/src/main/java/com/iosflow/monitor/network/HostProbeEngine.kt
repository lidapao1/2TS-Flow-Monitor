package com.iosflow.monitor.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetAddress
import java.util.concurrent.TimeUnit

internal data class HostPresetGroup(
    val label: String,
    val hosts: List<String>
)

internal data class HostProbeItemState(
    val host: String,
    val isChecking: Boolean = false,
    val resolvedIp: String = "",
    val allIps: List<String> = emptyList(),
    val rttMs: Int? = null,
    val httpCode: Int? = null,
    val serverHeader: String = "",
    val tlsVersion: String = "",
    val cdnHint: String = "",
    val responseHeadersSummary: String = "",
    val error: String? = null,
    val hasProbed: Boolean = false
)

internal object HostProbeEngine {

    val PRESET_GROUPS = listOf(
        HostPresetGroup(
            label = "联通免流系",
            hosts = listOf(
                "pull.free.video.10010.com",
                "m.client.10010.com",
                "upos-sz-mirrorcos.bilivideo.com",
                "gw.alicdn.com",
                "v.qq.com",
                "k.youku.com",
                "sf1-cdn-tos.huoshanzstatic.com"
            )
        ),
        HostPresetGroup(
            label = "移动免流系",
            hosts = listOf(
                "pull.free.video.10086.cn",
                "mgsp.miguvideo.com",
                "yun.139.com",
                "wap.10086.cn",
                "shop.10086.cn",
                "clientaccess.10086.cn",
                "ltsbsy.qq.com",
                "dldir1.qq.com",
                "wx.10086.cn",
                "a.hl.mi.com"
            )
        ),
        HostPresetGroup(
            label = "电信免流系",
            hosts = listOf(
                "ltetp.tv189.com",
                "e.189.cn",
                "appfuwuhd.189.cn",
                "cloud.189.cn",
                "vip.iqiyi.com",
                "ali-safety-video.acfun.cn",
                "sf3-cdn-tos.bdstatic.com",
                "dl.music.163.com"
            )
        )
    )

    private val probeClient: OkHttpClient
        get() = HttpClientProvider.derivedClient("host_probe_5s") {
            callTimeout(7, TimeUnit.SECONDS)
            connectTimeout(5, TimeUnit.SECONDS)
            readTimeout(5, TimeUnit.SECONDS)
            writeTimeout(5, TimeUnit.SECONDS)
            followRedirects(false)
            followSslRedirects(false)
            cache(null)
        }

    fun sanitizeProbeHostInput(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val extracted = HostBatchParser.parseHosts(trimmed, maxHosts = 1).firstOrNull()
        if (!extracted.isNullOrBlank()) return extracted
        val candidate = trimmed
            .replace(Regex("(?i)^https?://"), "")
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
            .substringBefore(':')
            .trim()
            .trimEnd('.')
        val valid = candidate.isNotEmpty() &&
            candidate.length <= 253 &&
            candidate.contains('.') &&
            !candidate.startsWith('.') &&
            !candidate.startsWith('-') &&
            !candidate.endsWith('-') &&
            candidate.all { ch -> ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '.' || ch == '-' }
        return if (valid) candidate else ""
    }

    internal fun detectCdnHintFromHeaders(headerLookup: (String) -> String?): String {
        return when {
            headerLookup("CF-RAY") != null -> "Cloudflare"
            headerLookup("EagleId") != null || headerLookup("X-Swift-CacheTime") != null -> "Alibaba/Tengine"
            headerLookup("EO-LOG-UUID") != null || headerLookup("X-NWS-LOG-UUID") != null -> "Tencent CDN"
            headerLookup("Ohc-Cache-HIT") != null || headerLookup("X-BD-TraceId") != null -> "Baidu/ChinaCache"
            headerLookup("X-Hw-Id") != null || headerLookup("X-Via-JSL") != null -> "Huawei/JSL"
            else -> headerLookup("X-Cache")?.take(20).orEmpty()
        }
    }

    suspend fun testHttpSpoofHeader(
        spoofHost: String,
        activeCalls: MutableList<Call>
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val cleanHost = sanitizeProbeHostInput(spoofHost)
        if (cleanHost.isEmpty()) {
            return@withContext false to "请输入有效的 ASCII 免流域名"
        }
        var call: Call? = null
        try {
            val req = Request.Builder()
                .url("http://connect.rom.miui.com/generate_204")
                .get()
                .header("Host", cleanHost)
                .header("X-Online-Host", cleanHost)
                .header("User-Agent", "Dalvik/2.1.0 (Linux; U; Android 14)")
                .build()
            val newCall = probeClient.newCall(req)
            call = newCall
            activeCalls += newCall
            val t0 = System.nanoTime()
            newCall.execute().use { resp ->
                val ms = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
                val srv = resp.header("Server").orEmpty()
                val loc = resp.header("Location").orEmpty()
                interpretSpoofProbeHttpResponse(
                    code = resp.code,
                    rttMs = ms,
                    serverHeader = srv,
                    locationHeader = loc
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false to "网关阻断或连接重置：${e.message ?: e.javaClass.simpleName}"
        } finally {
            call?.let { activeCalls -= it }
        }
    }

    internal fun interpretSpoofProbeHttpResponse(
        code: Int,
        rttMs: Long,
        serverHeader: String,
        locationHeader: String = ""
    ): Pair<Boolean, String> {
        val srvTail = if (serverHeader.isNotBlank()) " · $serverHeader" else ""
        val isCarrierPortalHijack = code in 300..308 &&
            (locationHeader.contains("10086.cn", ignoreCase = true) ||
                locationHeader.contains("10010.com", ignoreCase = true) ||
                locationHeader.contains("189.cn", ignoreCase = true))
        if (isCarrierPortalHijack) {
            return false to "HTTP $code ($rttMs ms) · 运营商网关重定向拦截$srvTail"
        }
        if (code == 204 || code in 200..299 || code in 300..308) {
            return true to "HTTP $code ($rttMs ms) · 代理已接管并放行伪装头$srvTail"
        }
        if (code == 400 || code == 403 || code == 404) {
            return true to "HTTP $code ($rttMs ms) · 运营商80端口未阻断伪装头（直达源站，开免流代理后即可接管）$srvTail"
        }
        return false to "HTTP $code ($rttMs ms) · 响应异常拦截$srvTail"
    }

    suspend fun probeSingleHost(host: String, activeCalls: MutableList<Call>): HostProbeItemState {
        currentCoroutineContext().ensureActive()
        var allIps = runCatching {
            InetAddress.getAllByName(host).mapNotNull { it.hostAddress }.distinct().take(4)
        }.getOrDefault(emptyList())
        if (allIps.isEmpty()) {
            delay(120L)
            currentCoroutineContext().ensureActive()
            allIps = runCatching {
                InetAddress.getAllByName(host).mapNotNull { it.hostAddress }.distinct().take(4)
            }.getOrDefault(emptyList())
        }
        val resolvedIp = allIps.firstOrNull().orEmpty()

        data class CallMeta(
            val code: Int? = null,
            val server: String = "",
            val rttMs: Long? = null,
            val tls: String = "",
            val cdn: String = "",
            val summary: String = ""
        )

        suspend fun executeOnce(scheme: String, method: String, captureHeader: Boolean): CallMeta {
            currentCoroutineContext().ensureActive()
            var call: Call? = null
            return try {
                val reqBuilder = Request.Builder()
                    .url("$scheme://$host/")
                    .header("Host", host)
                    .header("User-Agent", "Dalvik/2.1.0 (Linux; U; Android 14)")
                if (method == "HEAD") {
                    reqBuilder.head()
                } else {
                    reqBuilder.get().header("Range", "bytes=0-0")
                }
                val newCall = probeClient.newCall(reqBuilder.build())
                call = newCall
                activeCalls += newCall
                val t0 = System.nanoTime()
                newCall.execute().use { resp ->
                    val dt = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
                    val tls = resp.handshake?.tlsVersion?.javaName
                        ?: if (scheme == "http") "HTTP/80" else ""
                    val srv = if (captureHeader) {
                        listOfNotNull(
                            resp.header("Server")?.take(24),
                            resp.header("Via")?.take(24)
                        ).joinToString(" · ")
                    } else {
                        ""
                    }
                    val cdn = if (captureHeader) {
                        detectCdnHintFromHeaders { name -> resp.header(name) }
                    } else {
                        ""
                    }
                    val hdrSummary = if (captureHeader) {
                        listOf("Server", "Content-Type", "X-Cache", "Via", "Location")
                            .mapNotNull { k -> resp.header(k)?.let { v -> "$k: ${v.take(36)}" } }
                            .joinToString(" | ")
                    } else {
                        ""
                    }
                    CallMeta(resp.code, srv, dt, tls, cdn, hdrSummary)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                CallMeta()
            } finally {
                call?.let { activeCalls -= it }
            }
        }

        val warmHead = executeOnce(scheme = "https", method = "HEAD", captureHeader = false)
        val measured = when {
            warmHead.code != null && warmHead.code != 405 ->
                executeOnce(scheme = "https", method = "HEAD", captureHeader = true)
            else -> {
                val httpsGet = executeOnce(scheme = "https", method = "GET", captureHeader = true)
                if (httpsGet.code != null) {
                    httpsGet
                } else {
                    val httpWarm = executeOnce(scheme = "http", method = "GET", captureHeader = false)
                    if (httpWarm.code != null) executeOnce(scheme = "http", method = "GET", captureHeader = true) else warmHead
                }
            }
        }
        return HostProbeItemState(
            host = host,
            isChecking = false,
            resolvedIp = resolvedIp,
            allIps = allIps,
            rttMs = (measured.rttMs ?: warmHead.rttMs)?.toInt(),
            httpCode = measured.code ?: warmHead.code,
            serverHeader = measured.server.ifBlank { warmHead.server },
            tlsVersion = measured.tls.ifBlank { warmHead.tls },
            cdnHint = measured.cdn.ifBlank { warmHead.cdn },
            responseHeadersSummary = measured.summary,
            error = if ((measured.code ?: warmHead.code) == null) "连接失败或握手超时" else null,
            hasProbed = true
        )
    }
}
