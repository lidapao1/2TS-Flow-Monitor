package com.iosflow.monitor.network

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit

data class ExitIpInfo(
    val ip: String,
    val ipCity: String,
    val sourceLabel: String = "",
    val fetchedAtMs: Long = System.currentTimeMillis()
)

object ExitIpResolver {

    @Volatile
    private var cached: CachedEntry? = null

    @Volatile
    private var lastAttemptAtMs: Long = 0L

    private data class CachedEntry(
        val info: ExitIpInfo,
        val netSignature: String,
        val sourceIndex: Int
    )

    private val shortClient: OkHttpClient
        get() = HttpClientProvider.derivedClient("exit_ip_5s") {
            connectTimeout(5, TimeUnit.SECONDS)
            readTimeout(5, TimeUnit.SECONDS)
            writeTimeout(5, TimeUnit.SECONDS)
        }

    private val IPV4_OR_V6_REGEX = Regex("""(?:(?:\d{1,3}\.){3}\d{1,3}|[0-9a-fA-F:]{4,})""")
    private val IPIP_CN_REGEX = Regex("""当前\s*IP[：:]\s*([^\s]+).*?来自于[：:]\s*(.+)$""")

    fun currentCached(): ExitIpInfo? = cached?.info

    fun invalidateCache() {
        cached = null
        lastAttemptAtMs = 0L
    }

    fun resolveIfNeeded(
        sourceIndex: Int,
        netSignature: String,
        limitOncePerNet: Boolean,
        force: Boolean = false
    ): ExitIpInfo? {
        val now = System.currentTimeMillis()
        val snap = cached
        if (!force && snap != null && snap.sourceIndex == sourceIndex) {
            if (limitOncePerNet && snap.netSignature == netSignature) {
                return snap.info
            }
            if (now - snap.info.fetchedAtMs < 60_000L && snap.netSignature == netSignature) {
                return snap.info
            }
        }
        if (!force && now - lastAttemptAtMs < 15_000L && snap?.netSignature == netSignature) {
            return snap?.info
        }
        lastAttemptAtMs = now

        // 0=自动, 1=太平洋, 2=B站, 3=IPIP (4=旧版B站兼容)
        val order = when (sourceIndex.coerceIn(0, 4)) {
            1 -> listOf(1, 2, 3)
            2, 4 -> listOf(2, 1, 3)
            3 -> listOf(3, 1, 2)
            else -> listOf(1, 2, 3)
        }

        for (src in order) {
            val result = runCatching {
                when (src) {
                    1 -> queryPconline()
                    2 -> queryBilibili()
                    3 -> queryIpip()
                    else -> null
                }
            }.getOrNull()
            if (result != null && result.ip.isNotBlank()) {
                cached = CachedEntry(
                    info = result,
                    netSignature = netSignature,
                    sourceIndex = sourceIndex
                )
                return result
            }
        }
        return snap?.info
    }

    private fun queryPconline(): ExitIpInfo? {
        val req = Request.Builder()
            .url("https://whois.pconline.com.cn/ipJson.jsp?json=true")
            .get()
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/130.0.0.0 Mobile Safari/537.36")
            .build()
        return shortClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val bytes = resp.body?.bytes() ?: return null
            val contentTypeCharset = resp.body?.contentType()?.charset()
            val textGbk = String(bytes, contentTypeCharset ?: Charset.forName("GBK")).trim()
            val textUtf8 = String(bytes, Charsets.UTF_8).trim()
            val rawText = if (textUtf8.contains("pro") && !textUtf8.contains('\uFFFD')) textUtf8 else textGbk
            val json = runCatching { JSONObject(rawText) }.getOrNull() ?: return null
            val ip = json.optString("ip", "").trim()
            val addr = json.optString("addr", "").trim()
            val proCity = listOf(json.optString("pro", "").trim(), json.optString("city", "").trim())
                .filter { it.isNotEmpty() }
                .joinToString(" ")
            val cityText = addr.ifBlank { proCity }.ifBlank { "未知" }
            if (ip.isBlank()) null else ExitIpInfo(ip = ip, ipCity = cityText, sourceLabel = "太平洋")
        }
    }

    private fun queryIpip(): ExitIpInfo? {
        runCatching {
            val jsonReq = Request.Builder()
                .url("https://myip.ipip.net/json")
                .get()
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/130.0.0.0 Mobile Safari/537.36")
                .build()
            shortClient.newCall(jsonReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val obj = JSONObject(resp.body?.string().orEmpty())
                    if (obj.optString("ret") == "ok") {
                        val data = obj.optJSONObject("data")
                        val ip = data?.optString("ip", "")?.trim().orEmpty()
                        val locArr = data?.optJSONArray("location")
                        val loc = buildList {
                            if (locArr != null) {
                                for (i in 0 until locArr.length()) {
                                    val part = locArr.optString(i, "").trim()
                                    if (part.isNotEmpty()) add(part)
                                }
                            }
                        }.distinct().joinToString(" ").ifBlank { "未知" }
                        if (ip.isNotBlank()) {
                            return ExitIpInfo(ip = ip, ipCity = loc, sourceLabel = "IPIP")
                        }
                    }
                }
            }
        }
        val req = Request.Builder()
            .url("https://myip.ipip.net/")
            .get()
            .header("User-Agent", "curl/8.5.0")
            .build()
        return shortClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val line = resp.body?.string()?.trim().orEmpty()
            val m = IPIP_CN_REGEX.find(line)
            if (m != null) {
                val ip = m.groupValues[1].trim()
                val city = m.groupValues[2].trim().ifBlank { "未知" }
                if (ip.isNotBlank()) return ExitIpInfo(ip = ip, ipCity = city, sourceLabel = "IPIP")
            }
            val fallbackIp = IPV4_OR_V6_REGEX.find(line)?.value.orEmpty()
            if (fallbackIp.isNotBlank()) ExitIpInfo(ip = fallbackIp, ipCity = "未知", sourceLabel = "IPIP") else null
        }
    }

    private fun queryBilibili(): ExitIpInfo? {
        val req = Request.Builder()
            .url("https://api.bilibili.com/x/web-interface/zone")
            .get()
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/130.0.0.0 Mobile Safari/537.36")
            .build()
        return shortClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val text = resp.body?.string().orEmpty()
            val json = runCatching { JSONObject(text) }.getOrNull() ?: return null
            val data = json.optJSONObject("data") ?: return null
            val ip = data.optString("addr", "").trim()
            val location = listOf(
                data.optString("country", "").trim(),
                data.optString("province", "").trim(),
                data.optString("city", "").trim(),
                data.optString("isp", "").trim()
            ).filter { it.isNotEmpty() && it != "*" }
                .distinct()
                .joinToString(" ")
            if (ip.isBlank()) null else ExitIpInfo(ip = ip, ipCity = location.ifBlank { "未知" }, sourceLabel = "B站")
        }
    }
}
