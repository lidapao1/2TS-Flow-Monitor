package com.iosflow.monitor.network

import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.model.DirectLoginResult
import com.iosflow.monitor.model.QueryResult
import com.iosflow.monitor.model.SmsSendResult
import com.iosflow.monitor.model.SubPackageItem
import com.iosflow.monitor.model.UnicomRiskChallenge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionSpec
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.RSAPublicKeySpec
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.TreeMap
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * China Mobile Official Android App 12.5.6 Direct SMS Login & `refreshToken` Multi-Month Auto-Renewal.
 *
 * Zero Root, Zero Packet Capture:
 * 1. `POST /biz-orange/DN/init/startInit` (`x-qen: 14`) -> acquires server session key `xk` (`rspBody.ssv`).
 * 2. `POST /biz-orange/LN/uamrandcode/sendMsgLoginNew` -> sends official App login SMS.
 * 3. `POST /biz-orange/LN/uamsmscode/login` (supports `214100` manual official slider `riskToken` continuation)
 *    -> mints App session `Cookie` (`JSESSIONID`, `UID`, `ticketID`, `SessionType`) + long-lived `refreshToken`.
 * 4. Every ~30 minutes when China Mobile server hard-expires `JSESSIONID` (`410000`), automatically calls
 *    `POST /biz-orange/LN/newuamauthlogin/login` with `refreshToken` + RSA-encrypted `cellNum` to mint a fresh
 *    `JSESSIONID` and persist rotated `refreshToken` without ever needing another SMS.
 */
object CmccAppDirectAuth {

    internal const val APP_HOST = "https://client.app.coc.10086.cn"
    internal const val APP_IT_HOST = "https://clientaccess.10086.cn"
    internal const val REQUEST_KEY = "bAIgvwAuA4tbDr9d"
    internal const val RESPONSE_KEY = "GS7VelkJl5IT1uwQ"
    internal const val IV = "9791027341711819"
    internal const val REQUEST_KEY_14 = "tVkdaRWRY0ZkV1Vr"
    internal const val RESPONSE_KEY_14 = "RYV0hCV1lV25KYVJ"
    internal const val IV_14 = "VjFSQ1ZtVkQxRTlQ"

    internal const val RSA_MODULUS_DEC =
        "1057247557430200423228463408900049264147933404503359160366367052305487124943643640671558548765979727475" +
            "433887696223224606865602945229802466803466953503135394517304340452359446759459225638688747037314280" +
            "57324840481069143458869573359983241771570807317451211716844407038770600497722009079707999727688660" +
            "303649771"
    internal const val RSA_EXPONENT = 65537L

    private const val APP_CLIENT_VERSION_NAME = "12.5.6"
    private const val APP_CLIENT_ANDROID_RELEASE = "16"
    private const val APP_CLIENT_APP_NAME = "中国移动"
    private const val APP_PACKAGE_NAME = "com.greenpoint.android.mc10086.activity"
    private const val APP_AK = "F4AA34B89513F0D087CA0EF11A3277469DC74905"
    private const val APP_SALT = "Leadeon/SecurityOrganization"

    internal const val INIT_PATH = "/biz-orange/DN/init/startInit"
    internal const val SEND_SMS_PATH = "/biz-orange/LN/uamrandcode/sendMsgLoginNew"
    internal const val LOGIN_PATH = "/biz-orange/LN/uamsmscode/login"
    internal const val REFRESH_PATH = "/biz-orange/DN/refreshSession"
    internal const val AUTH_REFRESH_PATH = "/biz-orange/LN/newuamauthlogin/login"

    private const val FLOW_REMAIN_PATH = "/biz-orange/BH/newPlanRemainQry/getNewPlanRemainQry"
    private const val USER_PLAN_NEW_PATH = "/biz-orange/BN/userPlanQry/getUserPlanQryNew"
    private const val USER_PLAN_PATH = "/biz-orange/BN/userPlanQry/getUserPlanQry"
    private const val USER_INFO_PATH = "/biz-orange/BN/userInformationService/getUserInformation"
    private const val REAL_FEE_PATH = "/biz-orange/BN/realFeeQuery/getRealFee"
    private const val PAY_FEE_PATH = "/biz-orange/BN/payFeesQuery/getPayFeesQueryInfo"
    private const val POINTS_PATH = "/biz-orange/BN/scoreQueryService/getScoreQuery"

    const val LOGIN_CAPTCHA_APP_ID = "02aecbb71abe2113e42a602056797e09"
    const val LOGIN_CAPTCHA_ORIGIN = "https://yxfk.market.chinamobile.com:8081"
    const val TOKEN_PREFIX = "CMCC_REFRESH_V1:"

    private const val SMS_COOLDOWN_MS = 58_000L
    private const val SMS_VALID_MS = 10 * 60_000L
    private const val PROACTIVE_REFRESH_INTERVAL_MS = 8 * 60_000L
    private const val META_CACHE_TTL_MS = 3 * 60_000L
    private const val ASSET_LIMIT_META_TTL_MS = 30 * 60_000L

    private val AUTH_EXPIRED_CODES = setOf("400007", "400009", "410000", "420000", "400001", "400006", "8051", "8052")
    private val TERMINAL_REAUTH_CODES = setOf(
        "410000", "420000", "400007", "220230", "214265", "214100", "214101", "214102"
    )
    private val COOKIE_ATTR_NAMES = setOf(
        "path", "domain", "expires", "max-age", "samesite", "comment", "version", "priority", "httponly", "secure"
    )
    private val CLIENT_ID_3DES_KEY = byteArrayOf(
        64, 120, 105, 39, 97, 110, 37, 108, 118, 100, 105, 97, 110, 35, 120, 105, 116, 111, 110, 103, 98, 117, 126, 38
    )
    private val CLIENT_ID_3DES_IV = "01234567".toByteArray(StandardCharsets.UTF_8)
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    private val secureRandom = SecureRandom()

    data class RefreshContext(
        val phone: String,
        val deviceId: String,
        val xk: String,
        val refreshToken: String,
        val validityTerm: String = "",
        val provinceCode: String = "",
        val cityCode: String = "",
        val refreshedAtMs: Long = 0L
    )

    private data class PendingAppSmsSession(
        val phone: String,
        val deviceId: String,
        var xk: String,
        var cookie: String,
        var initializedAtMs: Long,
        var smsSentAtMs: Long = 0L,
        var sliderChallengeId: String = "",
        var sliderPendingCode: String = "",
        var sliderLoginBody: Map<String, Any?> = emptyMap()
    )

    private data class CachedAppMeta(
        val packageName: String,
        val balanceText: String,
        val pointsText: String,
        val fetchedAtMs: Long
    )

    private data class GatewayCallOutcome(
        val httpCode: Int,
        val retCode: String,
        val retDesc: String,
        val json: JSONObject?,
        val mergedCookie: String
    )

    private sealed class RenewOutcome {
        data class Success(val cookie: String, val updatedCtx: RefreshContext) : RenewOutcome()
        data class TerminalExpired(val code: String, val message: String) : RenewOutcome()
        data class TransientFailure(val message: String) : RenewOutcome()
    }

    private val pendingSmsByPhone = ConcurrentHashMap<String, PendingAppSmsSession>()
    private val sessionCookieByAccount = ConcurrentHashMap<String, String>()
    private val invalidatedCookieByAccount = ConcurrentHashMap<String, String>()
    private val latestCtxByAccount = ConcurrentHashMap<String, RefreshContext>()
    private val lastRefreshPingByAccount = ConcurrentHashMap<String, Long>()
    private val metaCacheByAccount = ConcurrentHashMap<String, CachedAppMeta>()
    private val phoneLocks = ConcurrentHashMap<String, Any>()

    private val httpClient
        get() = HttpClientProvider.derivedClient("cmcc_app_direct_20s") {
            connectTimeout(15, TimeUnit.SECONDS)
            readTimeout(20, TimeUnit.SECONDS)
            writeTimeout(20, TimeUnit.SECONDS)
            followRedirects(false)
            followSslRedirects(false)
            connectionSpecs(listOf(ConnectionSpec.MODERN_TLS, ConnectionSpec.COMPATIBLE_TLS))
        }

    fun invalidateAccountCache(accountId: String, phone: String = "") {
        if (accountId.isNotBlank()) {
            sessionCookieByAccount.remove(accountId)
            invalidatedCookieByAccount.remove(accountId)
            latestCtxByAccount.remove(accountId)
            lastRefreshPingByAccount.remove(accountId)
            metaCacheByAccount.remove(accountId)
        }
        val cleanPhone = phone.trim()
        if (cleanPhone.isNotEmpty()) {
            pendingSmsByPhone.remove(cleanPhone)
        }
    }

    fun hasActivePendingSms(phone: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val clean = phone.trim()
        val session = pendingSmsByPhone[clean] ?: return false
        return session.smsSentAtMs > 0L && (nowMs - session.smsSentAtMs) <= SMS_VALID_MS
    }

    fun activePendingSmsTimestamp(phone: String, nowMs: Long = System.currentTimeMillis()): Long? {
        val clean = phone.trim()
        val session = pendingSmsByPhone[clean] ?: return null
        return session.smsSentAtMs.takeIf { it > 0L && (nowMs - it) <= SMS_VALID_MS }
    }

    internal fun clearPendingSmsForTest(phone: String) {
        pendingSmsByPhone.remove(phone.trim())
    }

    fun deterministicDeviceId(phone: String): String {
        val raw = "cmcc_app_v1256|${phone.trim()}"
        return md5Hex(raw).take(16)
    }

    fun md5Hex(text: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(text.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun aesEncrypt(text: String, key: String = REQUEST_KEY, iv: String = IV): String {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(key.toByteArray(StandardCharsets.UTF_8), "AES"),
            IvParameterSpec(iv.toByteArray(StandardCharsets.UTF_8))
        )
        return Base64.getEncoder().encodeToString(cipher.doFinal(text.toByteArray(StandardCharsets.UTF_8)))
    }

    fun aesDecrypt(cipherB64: String, key: String = RESPONSE_KEY, iv: String = IV): String? {
        return runCatching {
            val cleaned = cipherB64.replace(Regex("[^A-Za-z0-9+/=]"), "")
            if (cleaned.isEmpty()) return null
            val bytes = Base64.getMimeDecoder().decode(cleaned)
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(key.toByteArray(StandardCharsets.UTF_8), "AES"),
                IvParameterSpec(iv.toByteArray(StandardCharsets.UTF_8))
            )
            String(cipher.doFinal(bytes), StandardCharsets.UTF_8)
        }.getOrNull()
    }

    fun clientId(androidId: String, mac: String = "02:00:00:00:00:00"): String {
        val plain = ("oaid|#\$deviceId|#\$$androidId|#\$$mac|#\$null").toByteArray(StandardCharsets.UTF_8)
        val cipher = Cipher.getInstance("DESede/CBC/PKCS5Padding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(CLIENT_ID_3DES_KEY, "DESede"),
            IvParameterSpec(CLIENT_ID_3DES_IV)
        )
        return Base64.getEncoder().encodeToString(cipher.doFinal(plain))
    }

    fun encryptPhone(
        phone: String,
        nowMillis: Long = System.currentTimeMillis(),
        modulusDecimal: String = RSA_MODULUS_DEC,
        exponent: Long = RSA_EXPONENT
    ): String {
        val fmt = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("GMT+8")
        }
        val stamp = fmt.format(Date(nowMillis))
        val plainBytes = ("leadeon${phone.trim()}$stamp").toByteArray(StandardCharsets.UTF_8)
        val pubSpec = RSAPublicKeySpec(BigInteger(modulusDecimal), BigInteger.valueOf(exponent))
        val pubKey = KeyFactory.getInstance("RSA").generatePublic(pubSpec)
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, pubKey)
        return Base64.getEncoder().encodeToString(cipher.doFinal(plainBytes))
    }

    /**
     * Preserves embedded `UID`, `ticketID`, and `SessionType` fields when China Mobile packs
     * multiple cookies into one `Set-Cookie` header or rotates only `JSESSIONID`.
     */
    fun mergeAppCookie(previous: String, setCookieHeaders: List<String>): String {
        val ordered = LinkedHashMap<String, Pair<String, String>>()
        val allSources = ArrayList<String>(1 + setCookieHeaders.size).apply {
            if (previous.isNotBlank()) add(previous)
            addAll(setCookieHeaders)
        }
        for (source in allSources) {
            if (source.isBlank()) continue
            for (rawSegment in source.split(';')) {
                val segment = rawSegment.trim()
                if (segment.isEmpty() || '\r' in segment || '\n' in segment) continue
                val eqIdx = segment.indexOf('=')
                if (eqIdx <= 0) continue
                val key = segment.substring(0, eqIdx).trim()
                val value = segment.substring(eqIdx + 1).trim()
                val lowerKey = key.lowercase(Locale.ROOT)
                if (key.isEmpty() || lowerKey in COOKIE_ATTR_NAMES) continue
                val isDeleted = value.isEmpty() ||
                    value == "\"\"" ||
                    value.equals("deleted", ignoreCase = true) ||
                    value.equals("null", ignoreCase = true) ||
                    value.equals("\"null\"", ignoreCase = true)
                if (isDeleted) {
                    if (lowerKey !in setOf("uid", "ticketid", "sessiontype")) {
                        ordered.remove(lowerKey)
                    }
                } else {
                    ordered[lowerKey] = key to value
                }
            }
        }
        return ordered.values.joinToString("; ") { "${it.first}=${it.second}" }
    }

    internal fun extractJsessionId(cookie: String): String {
        if (cookie.isBlank()) return "null"
        for (part in cookie.split(';')) {
            val trimmed = part.trim()
            val eqIdx = trimmed.indexOf('=')
            if (eqIdx > 0) {
                val k = trimmed.substring(0, eqIdx).trim()
                if (k.equals("JSESSIONID", ignoreCase = true)) {
                    val v = trimmed.substring(eqIdx + 1).trim()
                    if (v.isNotEmpty()) return v
                }
            }
        }
        return "null"
    }

    internal fun toCanonicalJson(value: Any?): String {
        return when (value) {
            null, JSONObject.NULL -> "null"
            is Boolean -> value.toString()
            is Number -> value.toString()
            is String -> buildJsonStringLiteral(value)
            is Map<*, *> -> {
                val sorted = TreeMap<String, Any?>()
                for ((k, v) in value) {
                    if (k != null) sorted[k.toString()] = v
                }
                sorted.entries.joinToString(separator = ",", prefix = "{", postfix = "}") { (k, v) ->
                    "${buildJsonStringLiteral(k)}:${toCanonicalJson(v)}"
                }
            }
            is JSONObject -> {
                val sorted = TreeMap<String, Any?>()
                val keys = value.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    sorted[k] = value.opt(k)
                }
                sorted.entries.joinToString(separator = ",", prefix = "{", postfix = "}") { (k, v) ->
                    "${buildJsonStringLiteral(k)}:${toCanonicalJson(v)}"
                }
            }
            is Iterable<*> -> value.joinToString(separator = ",", prefix = "[", postfix = "]") { toCanonicalJson(it) }
            is JSONArray -> {
                val list = ArrayList<Any?>(value.length())
                for (i in 0 until value.length()) list += value.opt(i)
                list.joinToString(separator = ",", prefix = "[", postfix = "]") { toCanonicalJson(it) }
            }
            else -> buildJsonStringLiteral(value.toString())
        }
    }

    private fun buildJsonStringLiteral(text: String): String {
        val sb = StringBuilder(text.length + 2)
        sb.append('"')
        for (ch in text) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append(String.format(Locale.US, "\\u%04x", ch.code))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    internal fun buildEnvelopeMap(
        body: Map<String, Any?>,
        deviceId: String,
        xk: String = "null",
        cookie: String = "",
        phone: String = "",
        provinceCode: String = "",
        cityCode: String = "",
        gatewayHost: String = APP_HOST,
        appAuthenticated: Boolean = false,
        loginComponent: Boolean = false
    ): Map<String, Any?> {
        val authenticated = gatewayHost == APP_IT_HOST && appAuthenticated && phone.isNotBlank()
        val cid = clientId(deviceId)
        val map = LinkedHashMap<String, Any?>().apply {
            put("ak", APP_AK)
            put("cid", cid)
            put("city", if (authenticated) cityCode else "")
            put("ctid", cid)
            put("cv", APP_CLIENT_VERSION_NAME)
            put("en", "0")
            put("imei", "")
            put("nt", "3")
            put("packageName", APP_PACKAGE_NAME)
            put("prov", if (authenticated) provinceCode else "")
            put("reqBody", body)
            put("sb", "Xiaomi")
            put("sn", "2210132C")
            put("sp", "1080x2250")
            put("st", "1")
            put("sv", APP_CLIENT_ANDROID_RELEASE)
            put("t", if (cookie.isNotBlank()) md5Hex(cookie) else "")
            put("tel", if (authenticated) phone else "99999999999")
            put("xc", "A2081")
            put("xk", xk.ifBlank { "null" })
            if (loginComponent) {
                put("appKey", "00000159")
                put("baseFrameVersion", "0.0.1")
                put("componentID", "BI2021SA000055")
                put("componentVersion", "2.0.0")
            }
        }
        return map
    }

    internal fun buildWireRequest(
        fullUrl: String,
        path: String,
        envelope: Map<String, Any?>,
        xk: String = "null",
        cookie: String = "",
        millis: Long = System.currentTimeMillis(),
        nonce: String = "",
        version: Int = 14
    ): Pair<String, Map<String, String>> {
        val bodyJson = toCanonicalJson(envelope)
        val stamp = millis.toString()
        val actualNonce = nonce.ifBlank { (10_000_000 + secureRandom.nextInt(90_000_000)).toString() }
        val effectiveXk = xk.ifBlank { "null" }
        val xToken = aesEncrypt("${effectiveXk}_${path}_${stamp}_${actualNonce}", REQUEST_KEY, IV)
        val sessionId = extractJsessionId(cookie)
        val cv = envelope["cv"]?.toString() ?: APP_CLIENT_VERSION_NAME
        val sv = envelope["sv"]?.toString() ?: APP_CLIENT_ANDROID_RELEASE
        val sn = envelope["sn"]?.toString() ?: "2210132C"
        val headers = LinkedHashMap<String, String>().apply {
            put("Content-Type", "application/json; charset=utf-8")
            put("x-qen", version.toString())
            put("x-time", stamp)
            put("x-nonce", actualNonce)
            put("x-token", xToken)
            put("xs", md5Hex("${fullUrl}_${bodyJson}_$APP_SALT"))
            put("x-sign", md5Hex("${xToken}_${stamp}_${actualNonce}_$sessionId"))
            put("User-Agent", "okhttp/3.14.9 ChinaMobile/$cv (Linux; Android $sv; $sn)")
            if (cookie.isNotBlank()) {
                put("Cookie", cookie)
            }
        }
        val cipherBody = if (version == 14) {
            aesEncrypt(bodyJson, REQUEST_KEY_14, IV_14)
        } else {
            aesEncrypt(bodyJson, REQUEST_KEY, IV)
        }
        return cipherBody to headers
    }

    fun serializeRefreshToken(ctx: RefreshContext): String {
        val obj = JSONObject()
            .put("v", 1)
            .put("phone", ctx.phone)
            .put("deviceId", ctx.deviceId)
            .put("xk", ctx.xk)
            .put("refreshToken", ctx.refreshToken)
            .put("validityTerm", ctx.validityTerm)
            .put("provinceCode", ctx.provinceCode)
            .put("cityCode", ctx.cityCode)
            .put("refreshedAtMs", ctx.refreshedAtMs)
        return "$TOKEN_PREFIX$obj"
    }

    fun tryParseRefreshToken(rawToken: String): RefreshContext? {
        val trimmed = rawToken.trim()
        if (!trimmed.startsWith(TOKEN_PREFIX, ignoreCase = true)) return null
        val jsonPart = trimmed.substring(TOKEN_PREFIX.length).trim()
        if (!jsonPart.startsWith("{")) return null
        val obj = runCatching { JSONObject(jsonPart) }.getOrNull() ?: return null
        val refreshToken = obj.optString("refreshToken", "").trim()
        val phone = obj.optString("phone", "").trim()
        if (refreshToken.isEmpty() || phone.length != 11) return null
        val deviceId = obj.optString("deviceId", "").trim().ifBlank { deterministicDeviceId(phone) }
        return RefreshContext(
            phone = phone,
            deviceId = deviceId,
            xk = obj.optString("xk", "").trim().ifBlank { "null" },
            refreshToken = refreshToken,
            validityTerm = obj.optString("validityTerm", "").trim(),
            provinceCode = obj.optString("provinceCode", "").trim(),
            cityCode = obj.optString("cityCode", "").trim(),
            refreshedAtMs = obj.optLong("refreshedAtMs", 0L)
        )
    }

    private fun initializationBody(deviceId: String): Map<String, Any?> {
        return mapOf(
            "ssk" to clientId(deviceId),
            "imei" to "",
            "provinceCode" to "",
            "cityCode" to "",
            "channelCode" to "A2081",
            "pkgName" to APP_PACKAGE_NAME,
            "appName" to APP_CLIENT_APP_NAME,
            "androidId" to deviceId.take(16),
            "oaid" to "",
            "supportAppStore" to 1,
            "supportDeepLink" to 1,
            "supportQuickApp" to 1,
            "mac" to "00:00:00:00:00:00",
            "deviceType" to "1",
            "deviceWidth" to "1080",
            "deviceHeight" to "2400",
            "density" to "440",
            "deviceId" to "6694594664447",
            "appVersion" to APP_CLIENT_VERSION_NAME,
            "cellNums" to "99999999999",
            "cellNum" to "99999999999",
            "reqNumber" to "1",
            "networkType" to "3",
            "preloadNetworkType" to "2",
            "recordFrequency" to emptyList<Any>()
        )
    }

    private fun executeGatewayCall(
        gatewayHost: String,
        path: String,
        body: Map<String, Any?>,
        deviceId: String,
        xk: String,
        cookie: String,
        phone: String = "",
        provinceCode: String = "",
        cityCode: String = "",
        appAuthenticated: Boolean = false,
        requestVersion: Int = 14,
        diagnostics: StringBuilder? = null
    ): GatewayCallOutcome {
        val fullUrl = "$gatewayHost$path"
        val envelope = buildEnvelopeMap(
            body = body,
            deviceId = deviceId,
            xk = xk,
            cookie = cookie,
            phone = phone,
            provinceCode = provinceCode,
            cityCode = cityCode,
            gatewayHost = gatewayHost,
            appAuthenticated = appAuthenticated,
            loginComponent = path.contains("/LN/")
        )
        val (cipherBody, headers) = buildWireRequest(
            fullUrl = fullUrl,
            path = path,
            envelope = envelope,
            xk = xk,
            cookie = cookie,
            version = requestVersion
        )
        val reqBuilder = Request.Builder()
            .url(fullUrl)
            .post(cipherBody.toRequestBody(JSON_MEDIA_TYPE))
        headers.forEach { (k, v) -> reqBuilder.header(k, v) }

        return httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            val rawBody = resp.body?.string().orEmpty()
            val pen = resp.header("x-pen").orEmpty().trim()
            val plainText = when {
                rawBody.trimStart().startsWith("{") -> rawBody
                pen == "14" -> aesDecrypt(rawBody, RESPONSE_KEY_14, IV_14)
                pen == "2" -> aesDecrypt(rawBody, RESPONSE_KEY, IV)
                requestVersion == 14 -> aesDecrypt(rawBody, RESPONSE_KEY_14, IV_14) ?: aesDecrypt(rawBody, RESPONSE_KEY, IV)
                else -> aesDecrypt(rawBody, RESPONSE_KEY, IV) ?: aesDecrypt(rawBody, RESPONSE_KEY_14, IV_14)
            }.orEmpty()
            val shortName = path.substringAfterLast('/')
            diagnostics?.appendLine("cmcc_direct.$shortName(${resp.code},pen=$pen): ${plainText.take(240)}")
            val json = runCatching { JSONObject(plainText) }.getOrNull()
            val retCode = json?.optString("retCode", "").orEmpty()
            val retDesc = json?.optString("retDesc", "").orEmpty().trim()
            val setCookies = resp.headers("Set-Cookie")
            val mergedCookie = if (retCode == "000000" && setCookies.isNotEmpty()) {
                mergeAppCookie(cookie, setCookies)
            } else {
                cookie
            }
            GatewayCallOutcome(
                httpCode = resp.code,
                retCode = retCode,
                retDesc = retDesc,
                json = json,
                mergedCookie = mergedCookie
            )
        }
    }

    private fun parseRspBodyObject(json: JSONObject?): JSONObject? {
        if (json == null) return null
        val raw = json.opt("rspBody") ?: return null
        return when (raw) {
            is JSONObject -> raw
            is String -> runCatching { JSONObject(raw) }.getOrNull()
            else -> null
        }
    }

    private fun requestFreshXk(deviceId: String, diagnostics: StringBuilder? = null): Pair<String, String> {
        val initOut = executeGatewayCall(
            gatewayHost = APP_HOST,
            path = INIT_PATH,
            body = initializationBody(deviceId),
            deviceId = deviceId,
            xk = "null",
            cookie = "",
            requestVersion = 14,
            diagnostics = diagnostics
        )
        if (initOut.httpCode != 200 || initOut.retCode != "000000") {
            val detail = initOut.retDesc.ifBlank { initOut.retCode.ifBlank { "HTTP ${initOut.httpCode}" } }
            throw IllegalStateException("移动 App 登录网关初始化失败：$detail")
        }
        val ssv = parseRspBodyObject(initOut.json)?.optString("ssv", "")?.trim().orEmpty()
        if (ssv.isEmpty() || ssv == "null") {
            throw IllegalStateException("移动 App 登录网关初始化未返回会话密钥(ssv)")
        }
        return ssv to initOut.mergedCookie
    }

    suspend fun requestAppSms(phone: String): SmsSendResult = withContext(Dispatchers.IO) {
        val cleanPhone = phone.trim()
        if (cleanPhone.length != 11 || !cleanPhone.all { it.isDigit() }) {
            return@withContext SmsSendResult.Failed("请输入有效的 11 位中国移动手机号码")
        }
        val nowMs = System.currentTimeMillis()
        val existing = pendingSmsByPhone[cleanPhone]
        if (existing != null && existing.smsSentAtMs > 0L) {
            val elapsed = nowMs - existing.smsSentAtMs
            if (elapsed in 0 until SMS_COOLDOWN_MS) {
                val remainSec = ((SMS_COOLDOWN_MS - elapsed + 999L) / 1000L).coerceAtLeast(1L)
                return@withContext SmsSendResult.Failed("验证码发送间隔为 60 秒，请 ${remainSec} 秒后再试")
            }
        }
        try {
            val deviceId = existing?.deviceId ?: deterministicDeviceId(cleanPhone)
            val needInit = existing == null ||
                existing.xk.isBlank() ||
                existing.xk == "null" ||
                (nowMs - existing.initializedAtMs) > SMS_VALID_MS
            val (xk, initCookie) = if (needInit) {
                requestFreshXk(deviceId)
            } else {
                existing!!.xk to existing.cookie
            }

            val session = PendingAppSmsSession(
                phone = cleanPhone,
                deviceId = deviceId,
                xk = xk,
                cookie = initCookie,
                initializedAtMs = if (needInit) nowMs else existing!!.initializedAtMs,
                smsSentAtMs = nowMs
            )
            pendingSmsByPhone[cleanPhone] = session

            val smsOut = executeGatewayCall(
                gatewayHost = APP_HOST,
                path = SEND_SMS_PATH,
                body = mapOf(
                    "cellNum" to cleanPhone,
                    "pageUrl" to "LL0001",
                    "channelId" to "1"
                ),
                deviceId = deviceId,
                xk = xk,
                cookie = initCookie,
                requestVersion = 14
            )
            if (smsOut.mergedCookie.isNotBlank()) {
                session.cookie = smsOut.mergedCookie
            }
            if (smsOut.httpCode == 200 && smsOut.retCode == "000000") {
                val masked = com.iosflow.monitor.data.FlowCalculator.maskPhoneForDisplay(cleanPhone)
                SmsSendResult.Sent("移动官方 App 验证码已发送至 $masked（登录成功后将自动开启免抓包长效续期）")
            } else {
                session.smsSentAtMs = 0L
                val code = smsOut.retCode.ifBlank { "HTTP_${smsOut.httpCode}" }
                val hint = when (code) {
                    "214100" -> "中国移动发码触发安全限制(214100)，请稍后再试或临时切至微厅网关"
                    "214101", "214102" -> "中国移动 App 发码受限($code)，请先在官方 App 核对账号状态"
                    else -> "${smsOut.retDesc.ifBlank { "发送验证码未通过" }} ($code)"
                }
                SmsSendResult.Failed("移动 App 发码失败：$hint")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            pendingSmsByPhone[cleanPhone]?.smsSentAtMs = 0L
            SmsSendResult.Failed("移动 App 发码异常：${e.message ?: e.javaClass.simpleName}")
        }
    }

    suspend fun loginAppSms(
        phone: String,
        smsCode: String,
        savedServicePassword: String = "",
        challengeId: String? = null,
        riskToken: String? = null
    ): DirectLoginResult = withContext(Dispatchers.IO) {
        val cleanPhone = phone.trim()
        val cleanCode = smsCode.trim()
        if (cleanPhone.length != 11 || !cleanPhone.all { it.isDigit() }) {
            return@withContext DirectLoginResult.Failed("请输入有效的 11 位中国移动手机号码")
        }
        val nowMs = System.currentTimeMillis()
        val session = pendingSmsByPhone[cleanPhone]
            ?: return@withContext DirectLoginResult.Failed("请先点击「获取验证码」下发移动 App 登录短信")
        if (session.smsSentAtMs <= 0L || (nowMs - session.smsSentAtMs) >= SMS_VALID_MS) {
            pendingSmsByPhone.remove(cleanPhone)
            return@withContext DirectLoginResult.Failed("验证码已超过 10 分钟有效期，请重新获取验证码")
        }

        val cleanRiskToken = riskToken?.trim().orEmpty()
        val cleanChallengeId = challengeId?.trim().orEmpty()
        val loginBody: Map<String, Any?> = if (cleanRiskToken.isNotEmpty()) {
            if (session.sliderChallengeId.isEmpty() || session.sliderChallengeId != cleanChallengeId || session.sliderLoginBody.isEmpty()) {
                return@withContext DirectLoginResult.Failed("本次滑块验证已失效，请重新点击登录或重新获取验证码")
            }
            val merged = LinkedHashMap(session.sliderLoginBody).apply {
                put("riskToken", cleanRiskToken)
            }
            session.sliderChallengeId = ""
            session.sliderPendingCode = ""
            session.sliderLoginBody = emptyMap()
            merged
        } else {
            if (cleanCode.length != 6 || !cleanCode.all { it.isDigit() }) {
                return@withContext DirectLoginResult.Failed("请输入 6 位数字短信验证码")
            }
            if (session.sliderChallengeId.isNotEmpty() &&
                session.sliderPendingCode == cleanCode &&
                session.sliderLoginBody.isNotEmpty()
            ) {
                val ctxJson = JSONObject()
                    .put("appId", LOGIN_CAPTCHA_APP_ID)
                    .put("captchaOrigin", LOGIN_CAPTCHA_ORIGIN)
                    .toString()
                return@withContext DirectLoginResult.NeedRiskVerify(
                    challenge = UnicomRiskChallenge(
                        verificationId = session.sliderChallengeId,
                        url = "$LOGIN_CAPTCHA_ORIGIN/mgt/decision-captcha/zw-captcha/index.js",
                        contextJson = ctxJson,
                        action = "cmcc_app_login_214100",
                        carrier = Carrier.MOBILE
                    ),
                    message = "请拖动官方滑块完成安全验证(214100)"
                )
            }
            session.sliderChallengeId = ""
            session.sliderPendingCode = ""
            session.sliderLoginBody = emptyMap()
            mapOf(
                "cellNum" to encryptPhone(cleanPhone, nowMs),
                "verifyCode" to cleanCode,
                "imei" to "",
                "sendSmsFlag" to "0",
                "devToken" to "",
                "pageUrl" to "LL0001",
                "channelId" to "1"
            )
        }

        try {
            val loginOut = executeGatewayCall(
                gatewayHost = APP_HOST,
                path = LOGIN_PATH,
                body = loginBody,
                deviceId = session.deviceId,
                xk = session.xk,
                cookie = session.cookie,
                requestVersion = 14
            )
            if (loginOut.retCode == "214100") {
                if (cleanRiskToken.isNotEmpty()) {
                    return@withContext DirectLoginResult.Failed("官方未通过本次滑块验证(214100)，请稍后重新获取验证码再试")
                }
                val newChallengeId = UUID.randomUUID().toString()
                session.sliderChallengeId = newChallengeId
                session.sliderPendingCode = cleanCode
                session.sliderLoginBody = loginBody
                val ctxJson = JSONObject()
                    .put("appId", LOGIN_CAPTCHA_APP_ID)
                    .put("captchaOrigin", LOGIN_CAPTCHA_ORIGIN)
                    .toString()
                return@withContext DirectLoginResult.NeedRiskVerify(
                    challenge = UnicomRiskChallenge(
                        verificationId = newChallengeId,
                        url = "$LOGIN_CAPTCHA_ORIGIN/mgt/decision-captcha/zw-captcha/index.js",
                        contextJson = ctxJson,
                        action = "cmcc_app_login_214100",
                        carrier = Carrier.MOBILE
                    ),
                    message = "中国移动要求完成官方滑块验证(214100)，拖动通过后自动完成登录"
                )
            }

            if (loginOut.httpCode != 200 || loginOut.retCode != "000000") {
                val code = loginOut.retCode.ifBlank { "HTTP_${loginOut.httpCode}" }
                val hint = when (code) {
                    "213010" -> "短信验证码校验未通过(213010)，请核对最新收到的 6 位移动 App 验证码"
                    "214101", "214102" -> "中国移动 App 安全风控拦截($code)，请先在官方 App 核对账号提示"
                    else -> "${loginOut.retDesc.ifBlank { "登录未通过" }} ($code)"
                }
                return@withContext DirectLoginResult.Failed("移动 App 登录失败：$hint")
            }

            val profile = parseRspBodyObject(loginOut.json)
            var finalCookie = loginOut.mergedCookie
            val profileCookie = profile?.optString("cookie", "").orEmpty().trim()
            if (profileCookie.contains("JSESSIONID=")) {
                finalCookie = mergeAppCookie(finalCookie, listOf(profileCookie))
            }
            if (!finalCookie.contains("JSESSIONID=")) {
                return@withContext DirectLoginResult.Failed("移动 App 登录成功但响应缺少 JSESSIONID 会话，请重试")
            }

            val refreshToken = profile?.optString("refreshToken", "").orEmpty().trim()
            val validityTerm = profile?.opt("validityTerm")?.takeIf { it !== JSONObject.NULL }?.toString()?.trim().orEmpty()
            val provinceCode = profile?.optString("provinceCode", "").orEmpty().trim()
            val cityCode = profile?.optString("cityCode", "").orEmpty().trim()

            pendingSmsByPhone.remove(cleanPhone)

            val extraObj = JSONObject()
                .put("cmccAppDirect", true)
                .put("cmccAppDeviceId", session.deviceId)
                .put("mobileH5Gateway", false)
            if (provinceCode.isNotEmpty()) extraObj.put("provinceCode", provinceCode)
            if (cityCode.isNotEmpty()) extraObj.put("cityCode", cityCode)
            if (savedServicePassword.trim().isNotEmpty()) {
                extraObj.put("mobilePassword", savedServicePassword.trim())
            }

            val serializedToken = if (refreshToken.isNotEmpty()) {
                serializeRefreshToken(
                    RefreshContext(
                        phone = cleanPhone,
                        deviceId = session.deviceId,
                        xk = session.xk,
                        refreshToken = refreshToken,
                        validityTerm = validityTerm,
                        provinceCode = provinceCode,
                        cityCode = cityCode,
                        refreshedAtMs = System.currentTimeMillis()
                    )
                )
            } else {
                ""
            }

            DirectLoginResult.Success(
                cookie = finalCookie,
                token = serializedToken,
                extraJson = extraObj.toString(),
                phone = cleanPhone,
                message = if (serializedToken.isNotEmpty()) {
                    "移动 App 免抓包长效登录成功（已签发 refreshToken 自动换票凭证）"
                } else {
                    "移动 App 登录成功（官方未下发 refreshToken，当前为单次会话）"
                }
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DirectLoginResult.Failed("移动 App 登录异常：${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun resolveActiveContext(account: CarrierAccount, parsed: RefreshContext): RefreshContext {
        val cached = latestCtxByAccount[account.id]
        return if (cached != null && cached.phone == parsed.phone && cached.refreshedAtMs >= parsed.refreshedAtMs) {
            cached
        } else {
            parsed
        }
    }

    private fun resolveActiveCookie(account: CarrierAccount): String {
        val invalidated = invalidatedCookieByAccount[account.id]
        val cached = sessionCookieByAccount[account.id]?.takeIf {
            it.contains("JSESSIONID=") && it != invalidated
        }
        if (!cached.isNullOrBlank()) return cached
        val persisted = account.cookie.trim()
        return if (persisted.contains("JSESSIONID=") && persisted != invalidated) persisted else ""
    }

    private fun renewViaNewUamAuthLogin(
        accountId: String,
        initialCtx: RefreshContext,
        previousCookie: String,
        diagnostics: StringBuilder
    ): RenewOutcome {
        val lock = phoneLocks.computeIfAbsent(initialCtx.phone) { Any() }
        synchronized(lock) {
            val latestCachedCtx = latestCtxByAccount[accountId]
            val latestCachedCookie = sessionCookieByAccount[accountId]
            if (latestCachedCtx != null &&
                latestCachedCookie != null &&
                latestCachedCookie.contains("JSESSIONID=") &&
                latestCachedCookie != previousCookie &&
                latestCachedCookie != invalidatedCookieByAccount[accountId] &&
                (System.currentTimeMillis() - latestCachedCtx.refreshedAtMs) < 60_000L
            ) {
                return RenewOutcome.Success(latestCachedCookie, latestCachedCtx)
            }

            var ctx = if (latestCachedCtx != null && latestCachedCtx.refreshedAtMs > initialCtx.refreshedAtMs) {
                latestCachedCtx
            } else {
                initialCtx
            }
            if (ctx.refreshToken.isBlank()) {
                return RenewOutcome.TerminalExpired("NO_REFRESH_TOKEN", "缺少 refreshToken 续期凭据，请重新短信登录一次")
            }

            return try {
                if (ctx.xk.isBlank() || ctx.xk == "null") {
                    val (freshXk, _) = requestFreshXk(ctx.deviceId, diagnostics)
                    ctx = ctx.copy(xk = freshXk)
                }

                val loginType = if (previousCookie.contains("sessiontype=", ignoreCase = true)) "80028" else "60028"
                fun callAuthRefresh(currentXk: String): GatewayCallOutcome {
                    val authBody = mapOf(
                        "cellNum" to encryptPhone(ctx.phone),
                        "imei" to "",
                        "devToken" to "",
                        "sendSmsFlag" to "0",
                        "loginType" to loginType,
                        "refreshToken" to ctx.refreshToken,
                        "pageUrl" to "ZF10000",
                        "channelId" to "1",
                        "reqSource" to "appStart"
                    )
                    return executeGatewayCall(
                        gatewayHost = APP_HOST,
                        path = AUTH_REFRESH_PATH,
                        body = authBody,
                        deviceId = ctx.deviceId,
                        xk = currentXk,
                        cookie = previousCookie,
                        requestVersion = 14,
                        diagnostics = diagnostics
                    )
                }

                var out = callAuthRefresh(ctx.xk)
                if (out.retCode in setOf("950101", "950102", "950103")) {
                    val (freshXk, _) = requestFreshXk(ctx.deviceId, diagnostics)
                    ctx = ctx.copy(xk = freshXk)
                    out = callAuthRefresh(ctx.xk)
                }

                if (out.httpCode != 200 || out.retCode != "000000") {
                    val code = out.retCode.ifBlank { "HTTP_${out.httpCode}" }
                    return if (code in TERMINAL_REAUTH_CODES) {
                        val reason = when (code) {
                            "420000" -> "该号码刚刚在其他设备打开了中国移动官方 App（420000 单设备互斥），请重新验证码登录"
                            "214100", "214101", "214102" -> "官方安全校验要求重新验证账号 ($code)"
                            else -> "官方长期续期凭据已到期 ($code)，请重新验证码登录"
                        }
                        RenewOutcome.TerminalExpired(code, reason)
                    } else {
                        RenewOutcome.TransientFailure("${out.retDesc.ifBlank { "APP 自动换票暂未完成" }} ($code)")
                    }
                }

                val profile = parseRspBodyObject(out.json)
                var renewedCookie = mergeAppCookie(previousCookie, emptyList())
                if (out.mergedCookie.isNotBlank()) {
                    renewedCookie = mergeAppCookie(renewedCookie, listOf(out.mergedCookie))
                }
                val bodyCookie = profile?.optString("cookie", "").orEmpty().trim()
                if (bodyCookie.contains("JSESSIONID=")) {
                    renewedCookie = mergeAppCookie(renewedCookie, listOf(bodyCookie))
                }
                if (!renewedCookie.contains("JSESSIONID=")) {
                    return RenewOutcome.TransientFailure("newuamauthlogin 返回 000000 但未携带新 JSESSIONID")
                }

                val nextRefreshToken = profile?.optString("refreshToken", "")?.trim().orEmpty().ifBlank { ctx.refreshToken }
                val nextValidity = profile?.opt("validityTerm")?.takeIf { it !== JSONObject.NULL }?.toString()?.trim().orEmpty()
                    .ifBlank { ctx.validityTerm }
                val nextProv = profile?.optString("provinceCode", "")?.trim().orEmpty().ifBlank { ctx.provinceCode }
                val nextCity = profile?.optString("cityCode", "")?.trim().orEmpty().ifBlank { ctx.cityCode }

                val updatedCtx = ctx.copy(
                    refreshToken = nextRefreshToken,
                    validityTerm = nextValidity,
                    provinceCode = nextProv,
                    cityCode = nextCity,
                    refreshedAtMs = System.currentTimeMillis()
                )
                if (accountId.isNotBlank()) {
                    sessionCookieByAccount[accountId] = renewedCookie
                    invalidatedCookieByAccount.remove(accountId)
                    latestCtxByAccount[accountId] = updatedCtx
                    lastRefreshPingByAccount[accountId] = updatedCtx.refreshedAtMs
                }
                RenewOutcome.Success(renewedCookie, updatedCtx)
            } catch (e: Exception) {
                diagnostics.appendLine("cmcc_direct.authRefresh.err: ${e.message}")
                RenewOutcome.TransientFailure(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    private fun executeBusinessEndpoint(
        path: String,
        ctx: RefreshContext,
        cookie: String,
        diagnostics: StringBuilder
    ): GatewayCallOutcome {
        val body = mapOf("cellNum" to ctx.phone)
        val primary = executeGatewayCall(
            gatewayHost = APP_HOST,
            path = path,
            body = body,
            deviceId = ctx.deviceId,
            xk = ctx.xk,
            cookie = cookie,
            phone = ctx.phone,
            provinceCode = ctx.provinceCode,
            cityCode = ctx.cityCode,
            appAuthenticated = true,
            requestVersion = 14,
            diagnostics = diagnostics
        )
        if (primary.retCode == "000000" || primary.retCode in AUTH_EXPIRED_CODES) {
            return primary
        }
        return executeGatewayCall(
            gatewayHost = APP_IT_HOST,
            path = path,
            body = body,
            deviceId = ctx.deviceId,
            xk = ctx.xk,
            cookie = cookie,
            phone = ctx.phone,
            provinceCode = ctx.provinceCode,
            cityCode = ctx.cityCode,
            appAuthenticated = true,
            requestVersion = 2,
            diagnostics = diagnostics
        )
    }

    fun keepAliveViaRefreshToken(
        account: CarrierAccount,
        parsedCtx: RefreshContext
    ): MobileClient.KeepAlivePingOutcome {
        val diagnostics = StringBuilder()
        var ctx = resolveActiveContext(account, parsedCtx)
        var sessionCookie = resolveActiveCookie(account)

        if (sessionCookie.isBlank()) {
            return when (val renewed = renewViaNewUamAuthLogin(account.id, ctx, account.cookie, diagnostics)) {
                is RenewOutcome.Success -> {
                    val newToken = serializeRefreshToken(renewed.updatedCtx)
                    MobileClient.KeepAlivePingOutcome(
                        alive = true,
                        updatedCookie = MobileClient.diffCookie(account.cookie, renewed.cookie),
                        updatedToken = newToken.takeIf { it != account.token.trim() },
                        ssoRenewed = true,
                        channelNote = "App refreshToken换票续期"
                    )
                }
                is RenewOutcome.TerminalExpired -> MobileClient.KeepAlivePingOutcome(
                    alive = false,
                    updatedCookie = null,
                    ssoRenewed = false,
                    channelNote = renewed.message,
                    authExpired = true
                )
                is RenewOutcome.TransientFailure -> MobileClient.KeepAlivePingOutcome(
                    alive = false,
                    updatedCookie = null,
                    ssoRenewed = false,
                    channelNote = "App换票网络波动: ${renewed.message}",
                    authExpired = false
                )
            }
        }

        return try {
            if (ctx.xk.isBlank() || ctx.xk == "null") {
                val (freshXk, _) = requestFreshXk(ctx.deviceId, diagnostics)
                ctx = ctx.copy(xk = freshXk)
                if (account.id.isNotBlank()) latestCtxByAccount[account.id] = ctx
            }
            val refreshOut = executeGatewayCall(
                gatewayHost = APP_HOST,
                path = REFRESH_PATH,
                body = mapOf("cellNum" to ctx.phone),
                deviceId = ctx.deviceId,
                xk = ctx.xk,
                cookie = sessionCookie,
                requestVersion = 14,
                diagnostics = diagnostics
            )
            if (refreshOut.retCode == "000000") {
                sessionCookie = refreshOut.mergedCookie
                if (account.id.isNotBlank()) {
                    sessionCookieByAccount[account.id] = sessionCookie
                    lastRefreshPingByAccount[account.id] = System.currentTimeMillis()
                }
                val newToken = serializeRefreshToken(ctx)
                MobileClient.KeepAlivePingOutcome(
                    alive = true,
                    updatedCookie = MobileClient.diffCookie(account.cookie, sessionCookie),
                    updatedToken = newToken.takeIf { it != account.token.trim() },
                    ssoRenewed = false,
                    channelNote = "App refreshSession在线"
                )
            } else if (refreshOut.retCode in AUTH_EXPIRED_CODES) {
                invalidatedCookieByAccount[account.id] = sessionCookie
                when (val renewed = renewViaNewUamAuthLogin(account.id, ctx, sessionCookie, diagnostics)) {
                    is RenewOutcome.Success -> {
                        val newToken = serializeRefreshToken(renewed.updatedCtx)
                        MobileClient.KeepAlivePingOutcome(
                            alive = true,
                            updatedCookie = MobileClient.diffCookie(account.cookie, renewed.cookie),
                            updatedToken = newToken.takeIf { it != account.token.trim() },
                            ssoRenewed = true,
                            channelNote = "App refreshToken换票续期"
                        )
                    }
                    is RenewOutcome.TerminalExpired -> MobileClient.KeepAlivePingOutcome(
                        alive = false,
                        updatedCookie = null,
                        ssoRenewed = false,
                        channelNote = renewed.message,
                        authExpired = true
                    )
                    is RenewOutcome.TransientFailure -> MobileClient.KeepAlivePingOutcome(
                        alive = false,
                        updatedCookie = null,
                        ssoRenewed = false,
                        channelNote = "App换票暂未完成: ${renewed.message}",
                        authExpired = false
                    )
                }
            } else if (refreshOut.retCode in TERMINAL_REAUTH_CODES) {
                MobileClient.KeepAlivePingOutcome(
                    alive = false,
                    updatedCookie = null,
                    ssoRenewed = false,
                    channelNote = "App会话需重验(${refreshOut.retCode})",
                    authExpired = true
                )
            } else {
                MobileClient.KeepAlivePingOutcome(
                    alive = false,
                    updatedCookie = null,
                    ssoRenewed = false,
                    channelNote = "App保活波动(${refreshOut.retCode.ifBlank { refreshOut.httpCode }})",
                    authExpired = false
                )
            }
        } catch (e: Exception) {
            MobileClient.KeepAlivePingOutcome(
                alive = false,
                updatedCookie = null,
                ssoRenewed = false,
                channelNote = "App保活网络波动",
                authExpired = false
            )
        }
    }

    fun queryViaRefreshToken(
        account: CarrierAccount,
        parsedCtx: RefreshContext
    ): QueryResult {
        val diagnostics = StringBuilder()
        var ctx = resolveActiveContext(account, parsedCtx)
        var sessionCookie = resolveActiveCookie(account)
        var didSilentRenew = false

        if (ctx.xk.isBlank() || ctx.xk == "null") {
            runCatching { requestFreshXk(ctx.deviceId, diagnostics) }.getOrNull()?.let { (freshXk, _) ->
                ctx = ctx.copy(xk = freshXk)
                if (account.id.isNotBlank()) latestCtxByAccount[account.id] = ctx
            }
        }

        // 1) Mint a fresh session immediately if cookie is empty or previously marked expired
        if (sessionCookie.isBlank()) {
            when (val renewed = renewViaNewUamAuthLogin(account.id, ctx, account.cookie, diagnostics)) {
                is RenewOutcome.Success -> {
                    sessionCookie = renewed.cookie
                    ctx = renewed.updatedCtx
                    didSilentRenew = true
                }
                is RenewOutcome.TerminalExpired -> {
                    return QueryResult.Error(
                        message = renewed.message,
                        authExpired = true,
                        rawDiagnostic = diagnostics.toString().trim()
                    )
                }
                is RenewOutcome.TransientFailure -> {
                    return QueryResult.Error(
                        message = "移动 App 自动换票暂未完成：${renewed.message}（凭证仍保留，稍后自动重试）",
                        authExpired = false,
                        rawDiagnostic = diagnostics.toString().trim()
                    )
                }
            }
        } else {
            // Proactive 8-minute refreshSession ping; if 30-min server cutoff already hit (410000), renew before querying
            val nowMs = System.currentTimeMillis()
            val lastPing = lastRefreshPingByAccount[account.id] ?: 0L
            if (nowMs - lastPing >= PROACTIVE_REFRESH_INTERVAL_MS) {
                runCatching {
                    executeGatewayCall(
                        gatewayHost = APP_HOST,
                        path = REFRESH_PATH,
                        body = mapOf("cellNum" to ctx.phone),
                        deviceId = ctx.deviceId,
                        xk = ctx.xk,
                        cookie = sessionCookie,
                        requestVersion = 14,
                        diagnostics = diagnostics
                    )
                }.getOrNull()?.let { pingOut ->
                    if (pingOut.retCode == "000000") {
                        sessionCookie = pingOut.mergedCookie
                        if (account.id.isNotBlank()) {
                            sessionCookieByAccount[account.id] = sessionCookie
                            lastRefreshPingByAccount[account.id] = nowMs
                        }
                    } else if (pingOut.retCode in AUTH_EXPIRED_CODES) {
                        invalidatedCookieByAccount[account.id] = sessionCookie
                        when (val renewed = renewViaNewUamAuthLogin(account.id, ctx, sessionCookie, diagnostics)) {
                            is RenewOutcome.Success -> {
                                sessionCookie = renewed.cookie
                                ctx = renewed.updatedCtx
                                didSilentRenew = true
                            }
                            is RenewOutcome.TerminalExpired -> {
                                return QueryResult.Error(
                                    message = renewed.message,
                                    authExpired = true,
                                    rawDiagnostic = diagnostics.toString().trim()
                                )
                            }
                            is RenewOutcome.TransientFailure -> Unit
                        }
                    }
                }
            }
        }

        // 2) Execute 20085 flow & voice remain query; if 30-min cutoff hits mid-flight, renew via refreshToken and retry once
        var flowOut = executeBusinessEndpoint(FLOW_REMAIN_PATH, ctx, sessionCookie, diagnostics)
        if (flowOut.mergedCookie.isNotBlank()) {
            sessionCookie = flowOut.mergedCookie
            if (account.id.isNotBlank()) sessionCookieByAccount[account.id] = sessionCookie
        }
        if (flowOut.retCode in AUTH_EXPIRED_CODES && !didSilentRenew) {
            diagnostics.appendLine("cmcc_direct.flow expired (${flowOut.retCode}), renewing via newuamauthlogin")
            invalidatedCookieByAccount[account.id] = sessionCookie
            when (val renewed = renewViaNewUamAuthLogin(account.id, ctx, sessionCookie, diagnostics)) {
                is RenewOutcome.Success -> {
                    sessionCookie = renewed.cookie
                    ctx = renewed.updatedCtx
                    didSilentRenew = true
                    flowOut = executeBusinessEndpoint(FLOW_REMAIN_PATH, ctx, sessionCookie, diagnostics)
                    if (flowOut.mergedCookie.isNotBlank()) {
                        sessionCookie = flowOut.mergedCookie
                        if (account.id.isNotBlank()) sessionCookieByAccount[account.id] = sessionCookie
                    }
                }
                is RenewOutcome.TerminalExpired -> {
                    if (account.id.isNotBlank()) sessionCookieByAccount.remove(account.id)
                    return QueryResult.Error(
                        message = renewed.message,
                        authExpired = true,
                        rawDiagnostic = diagnostics.toString().trim()
                    )
                }
                is RenewOutcome.TransientFailure -> {
                    return QueryResult.Error(
                        message = "移动 App 30分钟换票续期暂未完成：${renewed.message}（稍后自动重试）",
                        authExpired = false,
                        rawDiagnostic = diagnostics.toString().trim()
                    )
                }
            }
        }

        val flowRspBody = parseRspBodyObject(flowOut.json) ?: flowOut.json
        if (flowOut.retCode != "000000" || flowRspBody == null) {
            val isAuthDead = flowOut.retCode in AUTH_EXPIRED_CODES || flowOut.retCode == "420000"
            val msg = if (flowOut.retCode == "420000") {
                "该号码已在其他设备登录中国移动官方 App（420000 单设备互斥），请重新验证码登录"
            } else {
                "移动 App 余量查询失败：${flowOut.retCode} ${flowOut.retDesc}".trim()
            }
            return QueryResult.Error(
                message = msg,
                authExpired = isAuthDead,
                rawDiagnostic = diagnostics.toString().trim()
            )
        }

        val items = mutableListOf<SubPackageItem>()
        val nativeVoiceRemain = MobileClient.parseCmccAppPlanRemainRowsInternal(flowRspBody, items)
        var parsed = if (items.isNotEmpty()) {
            MobileClient.ParsedMobileData(
                packageName = "",
                items = items,
                summaryUsedMb = -1.0,
                summaryRemainMb = -1.0,
                summaryTotalMb = -1.0,
                voiceRemainMinutes = nativeVoiceRemain
            )
        } else {
            MobileClient.extractMobileFlowFromJsonInternal(flowRspBody)
        }
        if (nativeVoiceRemain >= 0.0 && parsed.voiceRemainMinutes < 0.0) {
            parsed = parsed.copy(voiceRemainMinutes = nativeVoiceRemain)
        }

        // 3) Metadata (package name, real-time balance, points) respecting AssetPolicyConfig TTL
        val nowMeta = System.currentTimeMillis()
        val assetCfg = MultiCarrierRepository.currentAssetPolicyConfig()
        val metaTtl = if (assetCfg.limitBalance && assetCfg.limitPoints) ASSET_LIMIT_META_TTL_MS else META_CACHE_TTL_MS
        val cachedMeta = metaCacheByAccount[account.id]?.takeIf {
            nowMeta - it.fetchedAtMs < metaTtl && it.packageName.isNotBlank() && it.balanceText != "-"
        }
        var pkgName = parsed.packageName
        var balText = parsed.balanceText
        var ptsText = parsed.pointsText

        if (cachedMeta != null) {
            if (pkgName.isBlank()) pkgName = cachedMeta.packageName
            if (balText == "-" && assetCfg.queryBalance) balText = cachedMeta.balanceText
            if (ptsText == "-" && assetCfg.queryPoints) ptsText = cachedMeta.pointsText
        } else {
            if (assetCfg.queryBalance) {
                runCatching {
                    for (feePath in listOf(REAL_FEE_PATH, PAY_FEE_PATH)) {
                        val feeOut = executeBusinessEndpoint(feePath, ctx, sessionCookie, diagnostics)
                        if (feeOut.mergedCookie.isNotBlank()) sessionCookie = feeOut.mergedCookie
                        if (feeOut.retCode == "000000") {
                            val feeBody = parseRspBodyObject(feeOut.json) ?: feeOut.json
                            val parsedBal = MobileClient.parseShopBalanceTextInternal(feeBody)
                            if (parsedBal != "-") {
                                balText = parsedBal
                                break
                            }
                        }
                    }
                }
            }
            if (assetCfg.queryPoints) {
                runCatching {
                    val ptsOut = executeBusinessEndpoint(POINTS_PATH, ctx, sessionCookie, diagnostics)
                    if (ptsOut.mergedCookie.isNotBlank()) sessionCookie = ptsOut.mergedCookie
                    if (ptsOut.retCode == "000000") {
                        val ptsBody = parseRspBodyObject(ptsOut.json) ?: ptsOut.json
                        val parsedPts = MobileClient.parseShopPointsTextInternal(ptsBody)
                        if (parsedPts != "-") ptsText = parsedPts
                    }
                }
            }
            runCatching {
                for (planPath in listOf(USER_PLAN_NEW_PATH, USER_PLAN_PATH)) {
                    val planOut = executeBusinessEndpoint(planPath, ctx, sessionCookie, diagnostics)
                    if (planOut.mergedCookie.isNotBlank()) sessionCookie = planOut.mergedCookie
                    if (planOut.retCode == "000000") {
                        val planBody = parseRspBodyObject(planOut.json) ?: planOut.json
                        if (planBody != null) {
                            val detected = MobileClient.parseCmccUserPlanNameInternal(planBody)
                            if (detected.isNotBlank()) {
                                pkgName = detected
                                break
                            }
                        }
                    }
                }
                if (pkgName.isBlank()) {
                    val userOut = executeBusinessEndpoint(USER_INFO_PATH, ctx, sessionCookie, diagnostics)
                    if (userOut.mergedCookie.isNotBlank()) sessionCookie = userOut.mergedCookie
                    if (userOut.retCode == "000000") {
                        val uBody = parseRspBodyObject(userOut.json) ?: userOut.json
                        if (uBody != null) {
                            val detected = MobileClient.extractUserPlanFallbackInternal(uBody)
                            if (detected.isNotBlank()) pkgName = detected
                        }
                    }
                }
            }
            if (pkgName.isNotBlank() && balText != "-" && account.id.isNotBlank()) {
                metaCacheByAccount[account.id] = CachedAppMeta(
                    packageName = pkgName,
                    balanceText = balText,
                    pointsText = ptsText,
                    fetchedAtMs = nowMeta
                )
            }
        }

        if (account.id.isNotBlank()) {
            sessionCookieByAccount[account.id] = sessionCookie
            latestCtxByAccount[account.id] = ctx
        }

        parsed = parsed.copy(
            packageName = pkgName,
            balanceText = balText,
            pointsText = ptsText
        )
        if (!parsed.hasData()) {
            return QueryResult.Error(
                message = "移动 App 接口返回成功但未解析到流量明细",
                authExpired = false,
                rawDiagnostic = diagnostics.toString().trim()
            )
        }

        val serializedToken = serializeRefreshToken(ctx)
        val updatedToken = serializedToken.takeIf { it != account.token.trim() }
        val renewTag = if (didSilentRenew) " [自动换票续期]" else ""
        val baseSnapshot = MobileClient.buildSnapshotInternal(
            accountId = account.id,
            parsed = parsed,
            updatedCookie = MobileClient.diffCookie(account.cookie, sessionCookie),
            rawSummary = "Mobile App长效直连 (${parsed.items.size}项)$renewTag"
        )
        return QueryResult.Success(
            if (updatedToken != null) baseSnapshot.copy(updatedToken = updatedToken) else baseSnapshot
        )
    }
}
