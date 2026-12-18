package com.iosflow.monitor.network

import android.annotation.SuppressLint
import okhttp3.OkHttpClient
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

object HttpClientProvider {

    private val PROTECTED_AUTH_COOKIES = setOf(
        "cmccssotoken",
        "ecs_token",
        "token_online",
        "uuid",
        "ecs_acc",
        "jut",
        "jwt",
        "c",
        "defaultloginuser_p",
        "telnum",
        "ticketid",
        "uid"
    )

    @Volatile
    private var ignoreSslCert: Boolean = false

    @Volatile
    private var ignoreHostnameVerifier: Boolean = false

    private val EXPIRES_YEAR_REGEX = Regex("""\b(19\d{2}|20\d{2})\b""")
    private val DASHED_4Y_DATE_REGEX = Regex("""(\b\d{1,2})-([A-Za-z]{3})-(\d{4}\b)""")
    private val DASHED_2Y_DATE_REGEX = Regex("""(\b\d{1,2})-([A-Za-z]{3})-(\d{2}\b)""")
    private val UTC_ZONE_TOKEN_REGEX = Regex("""\bUTC\b""", RegexOption.IGNORE_CASE)

    private val baseClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .callTimeout(25, TimeUnit.SECONDS)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val trustAllManager: X509TrustManager by lazy { createOptInTrustAllManager() }

    /**
     * Opt-in trust manager activated ONLY when the user explicitly toggles the 1TS packet-capture
     * debug switch ("忽略 SSL 证书校验", default false). Standard requests always use [baseClient].
     */
    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private fun createOptInTrustAllManager(): X509TrustManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private val trustAllSslContext: SSLContext by lazy {
        SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(trustAllManager), SecureRandom())
        }
    }

    private val permissiveHostnameVerifier = HostnameVerifier { _, _ -> true }
    private val clientVariants = ConcurrentHashMap<Int, OkHttpClient>()
    private val derivedVariants = ConcurrentHashMap<String, OkHttpClient>()

    fun updateTlsPolicy(ignoreSsl: Boolean, ignoreHostname: Boolean) {
        ignoreSslCert = ignoreSsl
        ignoreHostnameVerifier = ignoreHostname
    }

    private fun currentTlsMask(): Int {
        var mask = 0
        if (ignoreSslCert) mask = mask or 1
        if (ignoreHostnameVerifier) mask = mask or 2
        return mask
    }

    private fun applyTlsPolicy(builder: OkHttpClient.Builder, mask: Int): OkHttpClient.Builder {
        if ((mask and 1) != 0) {
            runCatching {
                builder.sslSocketFactory(trustAllSslContext.socketFactory, trustAllManager)
            }
        }
        if ((mask and 2) != 0) {
            builder.hostnameVerifier(permissiveHostnameVerifier)
        }
        return builder
    }

    val client: OkHttpClient
        get() {
            val mask = currentTlsMask()
            return clientVariants.computeIfAbsent(mask) { m ->
                if (m == 0) {
                    baseClient
                } else {
                    applyTlsPolicy(baseClient.newBuilder(), m).build()
                }
            }
        }

    fun derivedClient(tag: String, configure: OkHttpClient.Builder.() -> Unit): OkHttpClient {
        val mask = currentTlsMask()
        val key = "$tag|$mask"
        return derivedVariants.computeIfAbsent(key) {
            val b = baseClient.newBuilder()
            configure(b)
            applyTlsPolicy(b, mask)
            b.build()
        }
    }

    fun mergeCookies(oldCookie: String, setCookieHeaders: List<String>): String {
        val cookieMap = parseCookieMap(oldCookie)
        for (rawHeader in setCookieHeaders) {
            if (rawHeader.isBlank()) continue
            val parts = rawHeader.split(';')
            val nameValue = parts.firstOrNull()?.trim().orEmpty()
            val eqIndex = nameValue.indexOf('=')
            if (eqIndex <= 0) continue

            val key = nameValue.substring(0, eqIndex).trim()
            val value = nameValue.substring(eqIndex + 1).trim()
            if (key.isEmpty()) continue

            val isExpired = parts.drop(1).any { attr ->
                val trimmed = attr.trim()
                when {
                    trimmed.startsWith("max-age=", ignoreCase = true) -> {
                        val secs = trimmed.substringAfter('=').trim().toLongOrNull()
                        secs != null && secs <= 0L
                    }
                    trimmed.startsWith("expires=", ignoreCase = true) -> {
                        isCookieExpiresInPast(trimmed)
                    }
                    else -> false
                }
            } || value.isEmpty() ||
                value == "\"\"" ||
                value.equals("deleted", ignoreCase = true) ||
                value.equals("null", ignoreCase = true) ||
                value.equals("\"null\"", ignoreCase = true)

            if (isExpired) {
                val isProtected = key.lowercase() in PROTECTED_AUTH_COOKIES
                val existing = cookieMap.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value
                if (isProtected && !existing.isNullOrBlank()) {
                    continue
                }
                removeCaseInsensitive(cookieMap, key)
            } else {
                removeCaseInsensitive(cookieMap, key)
                cookieMap[key] = value
            }
        }
        return cookieMap.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    internal fun isCookieExpiresInPast(
        expiresAttr: String,
        nowEpochMs: Long = System.currentTimeMillis()
    ): Boolean {
        val rawVal = expiresAttr.substringAfter('=', "").trim().trim('"')
        if (rawVal.isEmpty()) return false
        if (rawVal == "0" || rawVal == "-1") return true

        val expanded4Y = DASHED_4Y_DATE_REGEX.replace(rawVal, "$1 $2 $3")
        val expanded2Y = DASHED_2Y_DATE_REGEX.replace(expanded4Y) { m ->
            val yy = m.groupValues[3].toIntOrNull() ?: 0
            val yyyy = if (yy >= 70) 1900 + yy else 2000 + yy
            "${m.groupValues[1]} ${m.groupValues[2]} $yyyy"
        }
        val normalized = UTC_ZONE_TOKEN_REGEX.replace(expanded2Y, "GMT")

        val parsedEpochMs = runCatching {
            Instant.from(DateTimeFormatter.RFC_1123_DATE_TIME.parse(normalized)).toEpochMilli()
        }.getOrNull()
        if (parsedEpochMs != null) {
            return parsedEpochMs <= (nowEpochMs - 60_000L)
        }

        val yr = EXPIRES_YEAR_REGEX.find(expanded2Y)?.groupValues?.get(1)?.toIntOrNull()
        val currentYear = Instant.ofEpochMilli(nowEpochMs).atZone(ZoneOffset.UTC).year
        return yr != null && yr < currentYear
    }

    fun extractCookieValue(cookie: String, key: String): String? {
        if (cookie.isBlank() || key.isBlank()) return null
        val cookieMap = parseCookieMap(cookie)
        cookieMap[key]?.let { if (it.isNotEmpty()) return it }
        return cookieMap.entries
            .firstOrNull { it.key.equals(key, ignoreCase = true) }
            ?.value
            ?.takeIf { it.isNotEmpty() }
    }

    private fun parseCookieMap(cookie: String): LinkedHashMap<String, String> {
        val map = LinkedHashMap<String, String>()
        if (cookie.isBlank()) return map
        for (segment in cookie.split(';')) {
            val trimmed = segment.trim()
            if (trimmed.isEmpty()) continue
            val eqIndex = trimmed.indexOf('=')
            if (eqIndex <= 0) continue
            val k = trimmed.substring(0, eqIndex).trim()
            val v = trimmed.substring(eqIndex + 1).trim()
            if (k.isNotEmpty()) {
                removeCaseInsensitive(map, k)
                map[k] = v
            }
        }
        return map
    }

    private fun removeCaseInsensitive(map: MutableMap<String, String>, key: String) {
        val existingKey = map.keys.firstOrNull { it.equals(key, ignoreCase = true) }
        if (existingKey != null) {
            map.remove(existingKey)
        }
    }
}
