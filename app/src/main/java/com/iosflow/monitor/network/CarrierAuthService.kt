package com.iosflow.monitor.network

import android.graphics.BitmapFactory
import android.os.Build
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.DirectLoginResult
import com.iosflow.monitor.model.NativeSliderChallenge
import com.iosflow.monitor.model.NativeSliderTrackPoint
import com.iosflow.monitor.model.SmsSendResult
import com.iosflow.monitor.model.UnicomRiskChallenge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionSpec
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.X509EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

object CarrierAuthService {

    private const val UNICOM_M_BASE = "https://m.client.10010.com"
    private const val UNICOM_XHM_BASE = "https://loginxhm.10010.com"
    private const val UNICOM_SEND_SMS_PATH = "/mobileService/sendRadomNum.htm"
    private const val UNICOM_LOGIN_SMS_PATH = "/mobileService/radomLogin.htm"
    private const val UNICOM_LOGIN_PWD_PATH = "/mobileService/login.htm"
    private const val UNICOM_ONLINE_URL = "https://m.client.10010.com/mobileService/onLine.htm"
    const val UNICOM_ANDROID_VERSION = "android@13.0300"
    const val UNICOM_DEFAULT_APP_ID = "ChinaunicomMobileBusiness"
    private const val UNICOM_RISK_ORIGIN = "https://img.client.10010.com"
    private const val UNICOM_RISK_PATH = "/loginRisk/index.html"
    private const val CHALLENGE_TTL_MS = 5 * 60_000L
    private const val UNICOM_PUBLIC_KEY_B64 =
        "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDc+CZK9bBA9IU+gZUOc6FUGu7yO9WpTNB0PzmgFBh96Mg1WrovD1oqZ+eIF4LjvxKXGOdI79JRdve9NPhQo07+uqGQgE4imwNnRx7PFtCRryiIEcUoavuNtuRVoBAm6qdB0SrctgaqGfLgKvZHOnwTjyNqjBUxzMeQlEC2czEMSwIDAQAB"

    private data class PendingUnicomChallenge(
        val action: String,
        val phone: String,
        val targetUrl: String,
        val fallbackUrl: String?,
        val deviceId: String,
        val ua: String,
        val fields: LinkedHashMap<String, String>,
        val cookie: String,
        val createdAt: Long
    )

    private val pendingChallenges = ConcurrentHashMap<String, PendingUnicomChallenge>()

    fun unicomAndroidUa(version: String = UNICOM_ANDROID_VERSION, desmobile: String = ""): String {
        return "Mozilla/5.0 (Linux; Android ${Build.VERSION.RELEASE}; ${Build.MODEL} Build/AP3A; wv) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/130.0.0.0 Mobile Safari/537.36; " +
            "unicom{version:$version,desmobile:$desmobile};" +
            "devicetype{deviceBrand:${Build.MANUFACTURER},deviceModel:${Build.MODEL}};{yw_code:}"
    }

    fun unicomDeviceId(seedPhone: String = ""): String {
        val raw = "unicom|${Build.MANUFACTURER}|${Build.MODEL}|${seedPhone.trim()}"
        val digest = MessageDigest.getInstance("MD5").digest(raw.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private const val TELECOM_LOGIN_URL = "https://appgologin.189.cn:9031/login/client/userLoginNormal"
    private val TELECOM_V2_LOGIN_HOSTS = listOf(
        "https://appgologinsz.189.cn",
        "https://appgologin.189.cn:9031"
    )
    const val TELECOM_V2_QUERY_HOST = "https://appfuwuhd.189.cn"
    const val TELECOM_V2_CLIENT_TYPE = "#13.4.0#channel50#iPhone 11 Pro Max#"
    const val TELECOM_V2_SOURCE = "120002"
    const val TELECOM_V2_SOURCE_PASSWORD = "TiqmIZ"
    const val TELECOM_V2_SHOP_ID = "20004"
    private const val TELECOM_UA = "P216010901"
    private const val TELECOM_CLIENT_TYPE = "#12.2.0#channel50#iPhone 14 Pro#"
    private const val TELECOM_SHOP_ID = "20002"
    private const val TELECOM_SOURCE = "110003"
    private const val TELECOM_SOURCE_PASSWORD = "Sid98s"
    private const val TELECOM_PUBLIC_KEY_B64 =
        "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDBkLT15ThVgz6/NOl6s8GNPofdWzWbCkWnkaAm7O2LjkM1H7dMvzkiqdxU02jamGRHLX/ZNMCXHnPcW/sDhiFCBN18qFvy8g6VYb9QtroI09e176s+ZCtiv7hbin2cCTj99iUpnEloZm19lwHyo69u5UMiPMpq0/XKBO8lYhN/gwIDAQAB"

    private const val MOBILE_LOGIN_HOST = "https://login.10086.cn"
    private const val MOBILE_BACK_URL = "https://shop.10086.cn/i/?f=packremainqry"
    private const val MOBILE_LOGIN_PAGE =
        "$MOBILE_LOGIN_HOST/html/login/touch.html?channelID=12003&backUrl=https%3A%2F%2Fshop.10086.cn%2Fi%2F%3Ff%3Dpackremainqry"
    private const val MOBILE_LOAD_TOKEN_URL = "$MOBILE_LOGIN_HOST/loadToken.action"
    private const val MOBILE_GEN_CAPTCHA_URL = "$MOBILE_LOGIN_HOST/genCaptcha"
    private const val MOBILE_CHECK_CAPTCHA_URL = "$MOBILE_LOGIN_HOST/check"
    private const val MOBILE_SEND_SMS_V2_URL = "$MOBILE_LOGIN_HOST/sendRandomCodeV2"
    private const val MOBILE_SEND_SMS_ACTION_URL = "$MOBILE_LOGIN_HOST/sendRandomCodeAction.action"
    private const val MOBILE_LOGIN_URL = "$MOBILE_LOGIN_HOST/login.htm"
    private const val MOBILE_CHANNEL_ID = "12003"
    private const val MOBILE_WEB_SMS_SESSION_TTL_MS = 10 * 60_000L
    private const val MOBILE_H5_SMS_SESSION_TTL_MS = 5 * 60_000L
    private const val MOBILE_WEB_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36"
    private const val MOBILE_DESKTOP_CHROME_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
    private const val MOBILE_LOGIN_PUBKEY =
        "MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEAsgDq4OqxuEisnk2F0EJFmw4xKa5IrcqEYHvqxPs2" +
            "CHEg2kolhfWA2SjNuGAHxyDDE5MLtOvzuXjBx/5YJtc9zj2xR/0moesS+Vi/xtG1tkVaTCba+TV+Y5C61iyr" +
            "3FGqr+KOD4/XECu0Xky1W9ZmmaFADmZi7+6gO9wjgVpU9aLcBcw/loHOeJrCqjp7pA98hRJRY+MML8MK15mn" +
            "C4ebooOva+mJlstW6t/1lghR8WNV8cocxgcHHuXBxgns2MlACQbSdJ8c6Z3RQeRZBzyjfey6JCCfbEKouVrW" +
            "IUuPphBL3OANfgp0B+QG31bapvePTfXU48TYK0M5kE+8LgbbWQIDAQAB"

    private data class MobileH5SmsSession(
        val xk: String,
        val sx: Any,
        val cookies: String,
        val createdAt: Long = System.currentTimeMillis()
    )

    private data class MobileWebSmsSession(
        val cookies: String,
        val createdAt: Long = System.currentTimeMillis()
    )

    private data class TelecomSmsSession(
        val uid: String,
        val preKey: String,
        val isct: String,
        val createdAt: Long = System.currentTimeMillis()
    )

    private data class PendingNativeSlider(
        val verificationId: String,
        val carrier: Carrier,
        val phone: String,
        val uid: String = "",
        val preKey: String = "",
        val isct: String = "1",
        val sliderKey: String = "",
        val extraAesKeyB64: String = "",
        val captchaId: String = "",
        val cookieHeader: String = "",
        val deviceId: String = "",
        val xaBeforeToken: String = "",
        val bgWidth: Int = 600,
        val bgHeight: Int = 360,
        val templateWidth: Int = 110,
        val templateHeight: Int = 360,
        val createdAt: Long = System.currentTimeMillis()
    )

    private val telecomSmsSessions = ConcurrentHashMap<String, TelecomSmsSession>()
    private val pendingSliders = ConcurrentHashMap<String, PendingNativeSlider>()
    private val mobileWebSmsSessions = ConcurrentHashMap<String, MobileWebSmsSession>()
    private val mobileH5SmsSessions = ConcurrentHashMap<String, MobileH5SmsSession>()

    private val JSON_MEDIA_TYPE = "application/json; charset=UTF-8".toMediaType()
    private val ALPHANUMERIC_CHARS = ('0'..'9') + ('a'..'z') + ('A'..'Z')
    private val secureRandom = SecureRandom()

    private val telecomHttpClient: OkHttpClient
        get() = telecomClient()

    fun telecomClient(): OkHttpClient = HttpClientProvider.derivedClient("telecom_tls") {
        connectionSpecs(listOf(ConnectionSpec.MODERN_TLS, ConnectionSpec.COMPATIBLE_TLS))
    }

    fun transNumber(input: String, encode: Boolean = true): String {
        val delta = if (encode) 2 else -2
        val sb = StringBuilder(input.length)
        for (c in input) {
            sb.append(Char((c.code + delta) and 0xFFFF))
        }
        return sb.toString()
    }

    private fun buildUnicomV13Fields(deviceId: String): LinkedHashMap<String, String> {
        val dev = if (deviceId.length >= 24) deviceId else deviceId.padEnd(32, '0')
        return LinkedHashMap<String, String>().apply {
            put("appId", UNICOM_DEFAULT_APP_ID)
            put("version", UNICOM_ANDROID_VERSION)
            put("deviceId", dev)
            put("deviceCode", dev)
            put("androidId", dev.substring(8, 24))
            put("deviceBrand", Build.MANUFACTURER)
            put("deviceModel", Build.MODEL)
            put("deviceOS", "android${Build.VERSION.RELEASE}")
            put("keyVersion", "2")
            put("isFirstInstall", "1")
            put("netWay", "5G")
            put("provinceChanel", "general")
        }
    }

    private fun pruneExpiredChallenges() {
        val now = System.currentTimeMillis()
        pendingChallenges.entries.removeIf { now - it.value.createdAt > CHALLENGE_TTL_MS }
        pendingSliders.entries.removeIf { now - it.value.createdAt > CHALLENGE_TTL_MS }
        telecomSmsSessions.entries.removeIf { now - it.value.createdAt > 15 * 60_000L }
        mobileWebSmsSessions.entries.removeIf { now - it.value.createdAt > MOBILE_WEB_SMS_SESSION_TTL_MS }
        mobileH5SmsSessions.entries.removeIf { now - it.value.createdAt > MOBILE_H5_SMS_SESSION_TTL_MS }
    }

    fun activeMobileSmsChannelForPhone(phone: String): String? {
        val cleanPhone = phone.trim()
        if (cleanPhone.length != 11 || !cleanPhone.all { it.isDigit() }) return null
        val now = System.currentTimeMillis()
        val appDirectAt = CmccAppDirectAuth.activePendingSmsTimestamp(cleanPhone, now)
        val h5CreatedAt = mobileH5SmsSessions[cleanPhone]
            ?.takeIf { now - it.createdAt <= MOBILE_H5_SMS_SESSION_TTL_MS }
            ?.createdAt
        val webCreatedAt = mobileWebSmsSessions[cleanPhone]
            ?.takeIf { now - it.createdAt <= MOBILE_WEB_SMS_SESSION_TTL_MS }
            ?.createdAt
        val candidates = listOfNotNull(
            appDirectAt?.let { "APP_DIRECT" to it },
            h5CreatedAt?.let { "H5_APP_GATEWAY" to it },
            webCreatedAt?.let { "WEB_SSO" to it }
        )
        return candidates.maxByOrNull { it.second }?.first
    }

    internal fun clearMobileSmsSessionsForTest(phone: String) {
        val cleanPhone = phone.trim()
        mobileWebSmsSessions.remove(cleanPhone)
        mobileH5SmsSessions.remove(cleanPhone)
        CmccAppDirectAuth.clearPendingSmsForTest(cleanPhone)
    }

    internal fun seedMobileSmsSessionsForTest(
        phone: String,
        h5CreatedAt: Long? = null,
        webCreatedAt: Long? = null
    ) {
        val cleanPhone = phone.trim()
        clearMobileSmsSessionsForTest(cleanPhone)
        if (h5CreatedAt != null) {
            mobileH5SmsSessions[cleanPhone] = MobileH5SmsSession(
                xk = "test-xk",
                sx = "test-sx",
                cookies = "JSESSIONID=test",
                createdAt = h5CreatedAt
            )
        }
        if (webCreatedAt != null) {
            mobileWebSmsSessions[cleanPhone] = MobileWebSmsSession(
                cookies = "sendflag=test",
                createdAt = webCreatedAt
            )
        }
    }

    private fun isValidRiskUrl(url: String): Boolean {
        return url.startsWith("$UNICOM_RISK_ORIGIN$UNICOM_RISK_PATH")
    }

    private data class UnicomPostResponse(
        val httpCode: Int,
        val body: String,
        val json: JSONObject?,
        val mergedCookie: String,
        val usedUrl: String
    )

    private fun postUnicomFormWithFallback(
        primaryUrl: String,
        fallbackUrl: String?,
        fields: Map<String, String>,
        cookie: String,
        ua: String
    ): UnicomPostResponse {
        fun execOnce(url: String): UnicomPostResponse {
            val formBuilder = FormBody.Builder()
            fields.forEach { (k, v) -> formBuilder.add(k, v) }
            val req = Request.Builder()
                .url(url)
                .post(formBuilder.build())
                .header("User-Agent", ua)
                .header("Cookie", cookie)
                .header("Accept", "application/json, text/plain, */*")
                .header("Accept-Language", "zh-CN,zh-Hans;q=0.9")
                .build()
            HttpClientProvider.client.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                val nextCookie = HttpClientProvider.mergeCookies(cookie, resp.headers("Set-Cookie"))
                val json = runCatching { JSONObject(text) }.getOrNull()
                return UnicomPostResponse(resp.code, text, json, nextCookie, url)
            }
        }

        val first = runCatching { execOnce(primaryUrl) }.getOrElse { err ->
            if (!fallbackUrl.isNullOrBlank()) {
                return execOnce(fallbackUrl)
            }
            throw err
        }
        val firstCode = first.json?.optString("code", "").orEmpty()
        val shouldRetryFallback = !fallbackUrl.isNullOrBlank() &&
            (first.json == null || first.httpCode !in 200..299 || firstCode == "2")
        if (shouldRetryFallback) {
            runCatching { execOnce(fallbackUrl!!) }.getOrNull()?.let { second ->
                if (second.json != null && second.httpCode in 200..299) {
                    return second
                }
            }
        }
        return first
    }

    suspend fun sendUnicomSms(
        phone: String,
        verificationId: String? = null,
        resultToken: String? = null
    ): SmsSendResult = withContext(Dispatchers.IO) {
        val cleanPhone = phone.trim()
        if (cleanPhone.length != 11 || !cleanPhone.all { it.isDigit() }) {
            return@withContext SmsSendResult.Failed("请输入有效的 11 位手机号码")
        }

        try {
            pruneExpiredChallenges()
            val pending = if (!verificationId.isNullOrBlank()) pendingChallenges.remove(verificationId) else null
            val deviceId: String
            val ua: String
            val fields: LinkedHashMap<String, String>
            val cookieHeader: String
            val primaryUrl: String
            val fallbackUrl: String?

            if (pending != null && !resultToken.isNullOrBlank()) {
                deviceId = pending.deviceId
                ua = pending.ua
                fields = LinkedHashMap(pending.fields).apply { put("resultToken", resultToken) }
                cookieHeader = pending.cookie
                primaryUrl = pending.targetUrl
                fallbackUrl = pending.fallbackUrl
            } else {
                deviceId = unicomDeviceId(cleanPhone)
                ua = unicomAndroidUa(UNICOM_ANDROID_VERSION)
                val encryptedPhone = rsaEncrypt(cleanPhone + randomDigits(6), UNICOM_PUBLIC_KEY_B64)
                fields = buildUnicomV13Fields(deviceId).apply {
                    put("mobile", encryptedPhone)
                    put("send_flag", "")
                    put("loginCodeLen", "6")
                }
                cookieHeader = "devicedId=$deviceId"
                primaryUrl = "$UNICOM_XHM_BASE$UNICOM_SEND_SMS_PATH"
                fallbackUrl = "$UNICOM_M_BASE$UNICOM_SEND_SMS_PATH"
            }

            val resp = postUnicomFormWithFallback(primaryUrl, fallbackUrl, fields, cookieHeader, ua)
            if (resp.httpCode !in 200..299) {
                return@withContext SmsSendResult.Failed(
                    "HTTP ${resp.httpCode} 发送失败（可点下方「去联通App取码」）"
                )
            }

            val json = resp.json
                ?: return@withContext SmsSendResult.Failed(
                    "发送失败：接口返回非 JSON（可点下方「去联通App取码」）"
                )

            val rspCode = json.optString("rsp_code", "")
            val code = json.optString("code", "")
            if (code == "ECS99998" || code == "ECS99999") {
                val type = json.optString("type", "")
                val verifyUrl = json.optString("url", "")
                val errMsg = json.optString("rsp_desc")
                    .ifBlank { json.optString("dsc") }
                    .ifBlank { "联通要求完成安全验证" }
                if (type == "4") {
                    return@withContext SmsSendResult.Failed(
                        "联通要求在中国联通 App 内完成人脸验证，请点击「去联通取码」到官方 App 发送验证码"
                    )
                }
                if (isValidRiskUrl(verifyUrl)) {
                    val challengeId = UUID.randomUUID().toString()
                    pendingChallenges[challengeId] = PendingUnicomChallenge(
                        action = "send_sms",
                        phone = cleanPhone,
                        targetUrl = resp.usedUrl,
                        fallbackUrl = null,
                        deviceId = deviceId,
                        ua = ua,
                        fields = fields,
                        cookie = resp.mergedCookie,
                        createdAt = System.currentTimeMillis()
                    )
                    return@withContext SmsSendResult.NeedRiskVerify(
                        challenge = UnicomRiskChallenge(
                            verificationId = challengeId,
                            url = verifyUrl,
                            contextJson = resp.body,
                            action = "send_sms"
                        ),
                        message = errMsg
                    )
                }
                return@withContext SmsSendResult.Failed("$errMsg（建议点「去联通取码」）")
            }

            if (rspCode == "0000" || code == "0") {
                SmsSendResult.Sent("验证码已发送至 $cleanPhone，请注意查收")
            } else {
                val errDesc = json.optString("rsp_desc")
                    .ifBlank { json.optString("desc") }
                    .ifBlank { json.optString("dsc") }
                    .ifBlank { "发送失败" }
                SmsSendResult.Failed(
                    "$errDesc（可点「去联通取码」打开联通 App 获取短信验证码）"
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SmsSendResult.Failed(
                "发送验证码异常：${e.message ?: e.javaClass.simpleName}（可点「去联通取码」打开联通 App 取码）"
            )
        }
    }

    suspend fun loginUnicomSms(
        phone: String,
        smsCode: String,
        verificationId: String? = null,
        resultToken: String? = null
    ): DirectLoginResult = withContext(Dispatchers.IO) {
        val cleanPhone = phone.trim()
        val cleanSmsCode = smsCode.trim()
        if (cleanPhone.length != 11 || !cleanPhone.all { it.isDigit() }) {
            return@withContext DirectLoginResult.Failed("请输入有效的 11 位手机号码")
        }
        if (cleanSmsCode.isBlank()) {
            return@withContext DirectLoginResult.Failed("请输入短信验证码")
        }
        executeUnicomLogin(
            action = "login_sms",
            cleanPhone = cleanPhone,
            secret = cleanSmsCode,
            isPasswordLogin = false,
            verificationId = verificationId,
            resultToken = resultToken
        )
    }

    suspend fun loginUnicomPassword(
        phone: String,
        appPassword: String,
        verificationId: String? = null,
        resultToken: String? = null
    ): DirectLoginResult = withContext(Dispatchers.IO) {
        val cleanPhone = phone.trim()
        if (cleanPhone.length != 11 || !cleanPhone.all { it.isDigit() }) {
            return@withContext DirectLoginResult.Failed("请输入有效的 11 位手机号码")
        }
        if (appPassword.isBlank()) {
            return@withContext DirectLoginResult.Failed("请输入联通 App 登录密码")
        }
        executeUnicomLogin(
            action = "login_pwd",
            cleanPhone = cleanPhone,
            secret = appPassword,
            isPasswordLogin = true,
            verificationId = verificationId,
            resultToken = resultToken
        )
    }

    private fun executeUnicomLogin(
        action: String,
        cleanPhone: String,
        secret: String,
        isPasswordLogin: Boolean,
        verificationId: String?,
        resultToken: String?
    ): DirectLoginResult {
        return try {
            pruneExpiredChallenges()
            val pending = if (!verificationId.isNullOrBlank()) pendingChallenges.remove(verificationId) else null
            val deviceId: String
            val ua: String
            val fields: LinkedHashMap<String, String>
            val cookieHeader: String
            val primaryUrl: String
            val fallbackUrl: String?
            val version = UNICOM_ANDROID_VERSION

            if (pending != null && !resultToken.isNullOrBlank()) {
                deviceId = pending.deviceId
                ua = pending.ua
                fields = LinkedHashMap(pending.fields).apply { put("resultToken", resultToken) }
                cookieHeader = pending.cookie
                primaryUrl = pending.targetUrl
                fallbackUrl = pending.fallbackUrl
            } else {
                deviceId = unicomDeviceId(cleanPhone)
                ua = unicomAndroidUa(version)
                // Unicom v13.3 (keyVersion="2"): RSA PKCS#1 v1.5 encrypt (value + 6-char random salt)
                val encryptedPhone = rsaEncrypt(cleanPhone + randomDigits(6), UNICOM_PUBLIC_KEY_B64)
                val encryptedSecret = rsaEncrypt(secret + randomDigits(6), UNICOM_PUBLIC_KEY_B64)
                val timestamp = SimpleDateFormat("yyyyMMddHHmmss", Locale.ROOT).format(Date())

                fields = buildUnicomV13Fields(deviceId).apply {
                    put("mobile", encryptedPhone)
                    put("password", encryptedSecret)
                    put("isRemberPwd", "true")
                    put("timestamp", timestamp)
                    if (isPasswordLogin) {
                        put("simCount", "1")
                    } else {
                        put("loginStyle", "0")
                        put("voice_code", "")
                        put("voiceoff_flag", "1")
                        put("yw_code", "")
                    }
                }
                cookieHeader = "devicedId=$deviceId"
                val path = if (isPasswordLogin) UNICOM_LOGIN_PWD_PATH else UNICOM_LOGIN_SMS_PATH
                primaryUrl = "$UNICOM_M_BASE$path"
                fallbackUrl = "$UNICOM_XHM_BASE$path"
            }

            val resp = postUnicomFormWithFallback(primaryUrl, fallbackUrl, fields, cookieHeader, ua)
            if (resp.httpCode !in 200..299) {
                return DirectLoginResult.Failed("联通登录请求失败：HTTP ${resp.httpCode}")
            }

            val json = resp.json
                ?: return DirectLoginResult.Failed("联通登录返回非 JSON 数据")

            val code = json.optString("code", "")
            if (code == "ECS99998" || code == "ECS99999") {
                val type = json.optString("type", "")
                val verifyUrl = json.optString("url", "")
                val errMsg = json.optString("dsc")
                    .ifBlank { json.optString("desc") }
                    .ifBlank { json.optString("rsp_desc") }
                    .ifBlank { "联通要求完成身份安全验证" }
                if (type == "4") {
                    return DirectLoginResult.Failed(
                        "联通要求刷脸身份验证（ECS1500），请先在「中国联通 App」完成登录后切回本工具登录或网页登录"
                    )
                }
                if (isValidRiskUrl(verifyUrl)) {
                    val challengeId = UUID.randomUUID().toString()
                    pendingChallenges[challengeId] = PendingUnicomChallenge(
                        action = action,
                        phone = cleanPhone,
                        targetUrl = resp.usedUrl,
                        fallbackUrl = null,
                        deviceId = deviceId,
                        ua = ua,
                        fields = fields,
                        cookie = resp.mergedCookie,
                        createdAt = System.currentTimeMillis()
                    )
                    return DirectLoginResult.NeedRiskVerify(
                        challenge = UnicomRiskChallenge(
                            verificationId = challengeId,
                            url = verifyUrl,
                            contextJson = resp.body,
                            action = action
                        ),
                        message = errMsg
                    )
                }
                return DirectLoginResult.Failed(errMsg)
            }

            if (code != "0" && code != "0000") {
                val msg = json.optString("dsc")
                    .ifBlank { json.optString("desc") }
                    .ifBlank { json.optString("rsp_desc") }
                    .ifBlank { "登录失败，请检查手机号或验证码" }
                return DirectLoginResult.Failed(msg)
            }

            var mergedCookie = resp.mergedCookie
            val jsonEcsToken = json.optString("ecs_token", "").trim()
            val jsonEcsAcc = json.optString("ecs_acc", "").trim()
            val jsonOnlinToken = json.optString("token_online", "").trim()
                .ifBlank { json.optString("onlin_token", "").trim() }

            val extraCookies = mutableListOf<String>()
            if (jsonEcsToken.isNotBlank() &&
                HttpClientProvider.extractCookieValue(mergedCookie, "ecs_token").isNullOrBlank()
            ) {
                extraCookies += "ecs_token=$jsonEcsToken"
            }
            if (jsonEcsAcc.isNotBlank() &&
                HttpClientProvider.extractCookieValue(mergedCookie, "ecs_acc").isNullOrBlank()
            ) {
                extraCookies += "ecs_acc=$jsonEcsAcc"
            }
            if (extraCookies.isNotEmpty()) {
                mergedCookie = HttpClientProvider.mergeCookies(mergedCookie, extraCookies)
            }

            var tokenOnline = jsonOnlinToken
                .ifBlank { HttpClientProvider.extractCookieValue(mergedCookie, "onlin_token").orEmpty().trim() }
            val finalAppId = json.optString("appId", "").trim().ifBlank { UNICOM_DEFAULT_APP_ID }
            val desmobile = json.optString("desmobile", "").trim()

            var hasEcsToken = !HttpClientProvider.extractCookieValue(mergedCookie, "ecs_token").isNullOrBlank()
            if (!hasEcsToken && tokenOnline.isNotBlank()) {
                runCatching {
                    val onlineBody = FormBody.Builder()
                        .add("reqtime", System.currentTimeMillis().toString())
                        .add("flushkey", "1")
                        .add("step", "welcom")
                        .add("token_online", tokenOnline)
                        .add("provinceChanel", "general")
                        .add("appId", finalAppId)
                        .add("deviceCode", deviceId)
                        .add("netWay", "5G")
                        .add("version", version)
                        .add("deviceId", deviceId)
                        .add("deviceModel", Build.MODEL)
                        .add("deviceBrand", Build.MANUFACTURER)
                        .build()
                    val onlineReq = Request.Builder()
                        .url(UNICOM_ONLINE_URL)
                        .post(onlineBody)
                        .header("User-Agent", ua)
                        .header("Cookie", "devicedId=$deviceId")
                        .header("Accept", "*/*")
                        .build()
                    HttpClientProvider.client.newCall(onlineReq).execute().use { onResp ->
                        val onText = onResp.body?.string().orEmpty()
                        mergedCookie = HttpClientProvider.mergeCookies(mergedCookie, onResp.headers("Set-Cookie"))
                        val onJson = runCatching { JSONObject(onText) }.getOrNull()
                        val rotatedToken = onJson?.optString("token_online", "").orEmpty().trim()
                        if (rotatedToken.isNotBlank()) {
                            tokenOnline = rotatedToken
                        }
                        val onAcc = onJson?.optString("ecs_acc", "").orEmpty().trim()
                        val onTok = onJson?.optString("ecs_token", "").orEmpty().trim()
                        val onExtra = mutableListOf<String>()
                        if (onTok.isNotBlank() && HttpClientProvider.extractCookieValue(mergedCookie, "ecs_token").isNullOrBlank()) {
                            onExtra += "ecs_token=$onTok"
                        }
                        if (onAcc.isNotBlank() && HttpClientProvider.extractCookieValue(mergedCookie, "ecs_acc").isNullOrBlank()) {
                            onExtra += "ecs_acc=$onAcc"
                        }
                        if (onExtra.isNotEmpty()) {
                            mergedCookie = HttpClientProvider.mergeCookies(mergedCookie, onExtra)
                        }
                    }
                }
                hasEcsToken = !HttpClientProvider.extractCookieValue(mergedCookie, "ecs_token").isNullOrBlank()
            }

            val extraJson = JSONObject()
                .put("token_online", tokenOnline)
                .put("appId", finalAppId)
                .put("deviceId", deviceId)
                .put("deviceCode", deviceId)
                .put("deviceModel", Build.MODEL)
                .put("deviceBrand", Build.MANUFACTURER)
                .put("netWay", "5G")
                .put("provinceChanel", "general")
                .put("version", version)
                .apply {
                    if (desmobile.isNotBlank()) put("desmobile", desmobile)
                }
                .toString()

            if (!hasEcsToken && tokenOnline.isBlank()) {
                return DirectLoginResult.Failed("登录成功但未获取到 ecs_token 或 token_online")
            }

            DirectLoginResult.Success(
                cookie = mergedCookie,
                token = tokenOnline,
                appId = finalAppId,
                extraJson = extraJson,
                phone = cleanPhone,
                message = "联通登录成功，已写入长效 ecs_token" +
                    if (tokenOnline.isNotBlank()) " 与 token_online 自动续期凭证" else ""
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DirectLoginResult.Failed("联通登录异常：${e.message ?: e.javaClass.simpleName}")
        }
    }

    // =========================================================================
    // 中国电信 App v2 短信验证码 + 原生滑块 + 密码直连
    // =========================================================================

    private fun telecomV2Uid(phone: String): String =
        md5Hex("CT_IOS_11_${phone.trim()}")

    private data class TelecomV2Response(
        val httpCode: Int,
        val responseData: JSONObject,
        val data: JSONObject,
        val rawBody: String
    )

    private fun postTelecomV2Login(
        code: String,
        fieldData: JSONObject,
        hdrExtra: Map<String, String> = emptyMap()
    ): TelecomV2Response {
        val ts = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).format(Date())
        val headerInfos = JSONObject().apply {
            put("broadAccount", "")
            put("broadToken", "")
            put("fixedLineAccount", "")
            put("fixedLineToken", "")
            put("provinceCode", "")
            put("code", code)
            put("source", TELECOM_V2_SOURCE)
            put("sourcePassword", TELECOM_V2_SOURCE_PASSWORD)
            put("userLoginName", hdrExtra["userLoginName"] ?: "")
            put("clientType", TELECOM_V2_CLIENT_TYPE)
            put("token", "")
            put("timestamp", hdrExtra["timestamp"] ?: ts)
            put("shopId", TELECOM_V2_SHOP_ID)
        }
        val payload = JSONObject().apply {
            put("headerInfos", headerInfos)
            put("content", JSONObject().apply {
                put("attach", "iPhone")
                put("fieldData", fieldData)
            })
        }.toString()

        var lastError: Exception? = null
        for (host in TELECOM_V2_LOGIN_HOSTS) {
            try {
                val req = Request.Builder()
                    .url("$host/login/client/$code")
                    .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .header("Accept", "application/json")
                    .header("Content-Type", "application/json; charset=UTF-8")
                    .header("user-agent", TELECOM_UA)
                    .build()
                telecomHttpClient.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    val json = runCatching { JSONObject(body) }.getOrNull()
                        ?: throw IllegalStateException("电信接口返回非 JSON 数据: ${body.take(120)}")
                    val rd = json.optJSONObject("responseData") ?: JSONObject()
                    val dataObj = rd.optJSONObject("data") ?: JSONObject()
                    return TelecomV2Response(resp.code, rd, dataObj, body)
                }
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw IllegalStateException("电信服务器不可达: ${lastError?.message ?: "网络异常"}")
    }

    suspend fun requestTelecomAppSms(phone: String): SmsSendResult = withContext(Dispatchers.IO) {
        val cleanPhone = phone.trim()
        if (cleanPhone.length != 11 || !cleanPhone.all { it.isDigit() }) {
            return@withContext SmsSendResult.Failed("请输入有效的 11 位手机号码")
        }
        try {
            pruneExpiredChallenges()
            val existing = telecomSmsSessions[cleanPhone]
            val uid = existing?.uid ?: telecomV2Uid(cleanPhone)
            var preKey = existing?.preKey.orEmpty()
            var isct = existing?.isct ?: "1"

            val preField = JSONObject().apply {
                put("deviceUid", uid)
                put("imsi", "")
                put("key", preKey)
                put("payType", "")
                put("phoneNum", transNumber(cleanPhone, encode = true))
                put("salesProdId", "")
                put("scene", "55")
                put("signSignatureString", "")
                put("validationCode", "")
            }
            val step1 = postTelecomV2Login("getLoginRandomCode", preField)
            val newKey = step1.data.optString("key", "")
            if (newKey.isNotBlank()) preKey = newKey
            if (step1.data.has("isChinatelecom") && !step1.data.isNull("isChinatelecom")) {
                isct = step1.data.opt("isChinatelecom")?.toString().orEmpty().ifBlank { isct }
            }
            telecomSmsSessions[cleanPhone] = TelecomSmsSession(uid = uid, preKey = preKey, isct = isct)

            val rc = step1.responseData.optString("resultCode", "")
            val rdesc = step1.responseData.optString("resultDesc", "")
            if (rc == "0" || rc == "0000" || rdesc.contains("成功") || rdesc.contains("已发送")) {
                return@withContext SmsSendResult.Sent("电信验证码已发送至 $cleanPhone，请注意查收")
            }

            fetchTelecomSliderChallenge(cleanPhone, uid, preKey, isct)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SmsSendResult.Failed("电信获取验证码异常：${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun fetchTelecomSliderChallenge(
        cleanPhone: String,
        uid: String,
        preKey: String,
        isct: String
    ): SmsSendResult {
        val field = JSONObject().apply {
            put("account", transNumber(cleanPhone, encode = true))
            put("clientType", "1")
            put("deviceUid", transNumber(uid, encode = true))
            put("scene", "1")
        }
        val resp = postTelecomV2Login("getSliderVerificationPicture", field)
        val bg = resp.data.optString("backgroundImg", "").ifBlank { resp.data.optString("bigImg", "") }
        val slider = resp.data.optString("sliderImg", "").ifBlank { resp.data.optString("smallImg", "") }
        val sliderKey = resp.data.optString("key", "")
        val extraAes = resp.data.optString("extra", "")
        if (bg.isBlank() || slider.isBlank() || sliderKey.isBlank() || extraAes.isBlank()) {
            val desc = resp.responseData.optString("resultDesc", "").ifBlank { "获取电信安全滑块失败" }
            return SmsSendResult.Failed(desc)
        }

        val (bgW, bgH) = decodeImageDimensions(bg, defaultW = 320, defaultH = 160)
        val (slW, slH) = decodeImageDimensions(slider, defaultW = bgW, defaultH = bgH)

        val verificationId = UUID.randomUUID().toString()
        pendingSliders[verificationId] = PendingNativeSlider(
            verificationId = verificationId,
            carrier = Carrier.TELECOM,
            phone = cleanPhone,
            uid = uid,
            preKey = preKey,
            isct = isct,
            sliderKey = sliderKey,
            extraAesKeyB64 = extraAes,
            bgWidth = bgW,
            bgHeight = bgH,
            templateWidth = slW,
            templateHeight = slH
        )
        return SmsSendResult.NeedNativeSlider(
            challenge = NativeSliderChallenge(
                verificationId = verificationId,
                carrier = Carrier.TELECOM,
                phone = cleanPhone,
                backgroundBase64 = bg,
                sliderBase64 = slider,
                bgWidth = bgW,
                bgHeight = bgH,
                sliderWidth = slW,
                sliderHeight = slH,
                tip = "拖动下方滑块对齐中国电信安全拼图缺口"
            ),
            message = "请完成中国电信安全滑块验证以发送短信验证码"
        )
    }

    suspend fun loginTelecomAppSms(
        phone: String,
        smsCode: String
    ): DirectLoginResult = withContext(Dispatchers.IO) {
        val cleanPhone = phone.trim()
        val cleanCode = smsCode.trim()
        if (cleanPhone.length != 11 || !cleanPhone.all { it.isDigit() }) {
            return@withContext DirectLoginResult.Failed("请输入有效的 11 位手机号码")
        }
        if (cleanCode.isBlank()) {
            return@withContext DirectLoginResult.Failed("请输入短信验证码")
        }
        try {
            val session = telecomSmsSessions[cleanPhone]
            val uid = session?.uid ?: telecomV2Uid(cleanPhone)
            val isct = session?.isct ?: "1"
            val ts = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).format(Date())
            val padCode = cleanCode.take(6).padEnd(6, '$')
            val modelPrefix = "iPhone 11".take(10).padEnd(10, ' ')
            val plain = modelPrefix + "16.1." + uid.take(12) + cleanPhone.take(11) +
                ts.take(14) + padCode + "0$$$" + "0."
            val cipher = rsaEncrypt(plain, TELECOM_PUBLIC_KEY_B64)
            val authEncoded = Base64.getEncoder().encodeToString(
                transNumber(cleanCode, encode = true).toByteArray(StandardCharsets.UTF_8)
            )
            val fieldData = JSONObject().apply {
                put("accountType", "")
                put("authentication", authEncoded)
                put("clientType", "1")
                put("deviceUid", uid)
                put("isChinatelecom", isct)
                put("loginAuthCipherAsymmertric", cipher)
                put("loginType", "2")
                put("phoneNum", transNumber(cleanPhone, encode = true))
                put("signSignatureString", "")
                put("systemVersion", "16.1.1")
            }
            val resp = postTelecomV2Login(
                code = "userLoginNormal",
                fieldData = fieldData,
                hdrExtra = mapOf(
                    "userLoginName" to transNumber(cleanPhone, encode = true),
                    "timestamp" to ts
                )
            )
            val loginSuccess = resp.data.optJSONObject("loginSuccessResult")
            val token = loginSuccess?.optString("token", "").orEmpty().trim()
            if (token.isBlank()) {
                val failObj = resp.data.optJSONObject("loginFailResult")
                val reason = failObj?.optString("reason", "").orEmpty()
                    .ifBlank { resp.responseData.optString("resultDesc", "") }
                    .ifBlank { "电信短信登录失败，请检查验证码是否准确" }
                return@withContext DirectLoginResult.Failed(reason)
            }

            val provinceCode = loginSuccess?.optString("provinceCode", "").orEmpty()
            val cityCode = loginSuccess?.optString("cityCode", "").orEmpty()
            val provinceName = loginSuccess?.optString("provinceName", "").orEmpty()
            val cityName = loginSuccess?.optString("cityName", "").orEmpty()
            val userId = loginSuccess?.optString("userId", "").orEmpty()

            val extraJson = JSONObject()
                .put("token", token)
                .put("v2", true)
                .put("provinceCode", provinceCode)
                .put("cityCode", cityCode)
                .put("provinceName", provinceName)
                .put("cityName", cityName)
                .put("userId", userId)
                .toString()

            DirectLoginResult.Success(
                token = token,
                extraJson = extraJson,
                phone = cleanPhone,
                message = "电信 App v2 登录成功，已自动写入长效 Token"
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DirectLoginResult.Failed("电信短信登录异常：${e.message ?: e.javaClass.simpleName}")
        }
    }

    // =========================================================================
    // 中国移动 纯 HTTP 短信验证码 (+ 原生滑块) & 服务密码直连
    // =========================================================================

    private fun mobileWebHeaders(referer: String = MOBILE_LOGIN_PAGE): Map<String, String> = mapOf(
        "User-Agent" to MOBILE_WEB_UA,
        "Accept" to "application/json, text/javascript, */*; q=0.01",
        "X-Requested-With" to "XMLHttpRequest",
        "Referer" to referer,
        "Origin" to MOBILE_LOGIN_HOST
    )

    private fun mobileDeviceId(phone: String): String {
        val visitor = md5Hex("cmcc-v1|$phone")
        val instance = md5Hex("cmcc-v1-inst|$phone")
        return "${visitor}_${instance}"
    }

    private fun fetchSendflagCookie(endpoint: String, existingCookies: String): String {
        var cookies = existingCookies
        val url = "$MOBILE_LOGIN_HOST/$endpoint?timestamp=${System.currentTimeMillis()}"
        val req = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", MOBILE_WEB_UA)
            .header("Referer", MOBILE_LOGIN_PAGE)
            .apply { if (cookies.isNotBlank()) header("Cookie", cookies) }
            .build()
        runCatching {
            HttpClientProvider.client.newCall(req).execute().use { resp ->
                cookies = HttpClientProvider.mergeCookies(cookies, resp.headers("Set-Cookie"))
            }
        }
        return cookies
    }

    private fun fetchInitialMobileTouchCookies(): String {
        var cookies = ""
        val pageReq = Request.Builder()
            .url(MOBILE_LOGIN_PAGE)
            .get()
            .header("User-Agent", MOBILE_WEB_UA)
            .header("Referer", MOBILE_LOGIN_HOST)
            .build()
        runCatching {
            HttpClientProvider.client.newCall(pageReq).execute().use { resp ->
                cookies = HttpClientProvider.mergeCookies(cookies, resp.headers("Set-Cookie"))
            }
        }
        cookies = fetchSendflagCookie("loadSendflag.htm", cookies)
        runCatching {
            val uidReq = Request.Builder()
                .url("$MOBILE_LOGIN_HOST/checkUidAvailable.action")
                .post(FormBody.Builder().build())
                .apply {
                    mobileWebHeaders().forEach { (k, v) -> header(k, v) }
                    if (cookies.isNotBlank()) header("Cookie", cookies)
                }
                .build()
            HttpClientProvider.client.newCall(uidReq).execute().use { resp ->
                cookies = HttpClientProvider.mergeCookies(cookies, resp.headers("Set-Cookie"))
            }
        }
        // Match $(document).ready in new_touch.js: load captchazh.htm?type=05 to receive CaptchaCode & rdmdmd5
        runCatching {
            val captchaImgReq = Request.Builder()
                .url("$MOBILE_LOGIN_HOST/captchazh.htm?type=05&timestamp=${System.currentTimeMillis()}")
                .get()
                .header("User-Agent", MOBILE_WEB_UA)
                .header("Referer", MOBILE_LOGIN_PAGE)
                .apply { if (cookies.isNotBlank()) header("Cookie", cookies) }
                .build()
            HttpClientProvider.client.newCall(captchaImgReq).execute().use { resp ->
                cookies = HttpClientProvider.mergeCookies(cookies, resp.headers("Set-Cookie"))
            }
        }
        android.util.Log.d(
            "CarrierAuth",
            "fetchInitialMobileTouchCookies sendflagPresent=${!HttpClientProvider.extractCookieValue(cookies, "sendflag").isNullOrBlank()}"
        )
        return cookies
    }

    private fun loadMobileXaTokenAndCookies(phone: String, initialCookies: String = ""): Pair<String, String> {
        var cookies = if (initialCookies.isNotBlank()) initialCookies else fetchInitialMobileTouchCookies()

        var xaToken = ""
        val encPhone = rsaEncrypt(phone, MOBILE_LOGIN_PUBKEY)
        // Best-effort chkNumberAction.action (official flow calls this before loadToken.action)
        runCatching {
            val chkForm = FormBody.Builder()
                .add("userName", encPhone)
                .add("loginMode", "03")
                .add("channelID", MOBILE_CHANNEL_ID)
                .build()
            val chkReq = Request.Builder()
                .url("$MOBILE_LOGIN_HOST/chkNumberAction.action")
                .post(chkForm)
                .apply {
                    mobileWebHeaders().forEach { (k, v) -> header(k, v) }
                    if (cookies.isNotBlank()) header("Cookie", cookies)
                }
                .build()
            HttpClientProvider.client.newCall(chkReq).execute().use { resp ->
                cookies = HttpClientProvider.mergeCookies(cookies, resp.headers("Set-Cookie"))
            }
        }

        val candidates = listOf(
            FormBody.Builder().add("userName", encPhone).build(),
            FormBody.Builder().add("userName", phone).build(),
            FormBody.Builder().add("account", encPhone).build(),
            FormBody.Builder().build()
        )
        for (body in candidates) {
            val req = Request.Builder()
                .url(MOBILE_LOAD_TOKEN_URL)
                .post(body)
                .apply {
                    mobileWebHeaders().forEach { (k, v) -> header(k, v) }
                    if (cookies.isNotBlank()) header("Cookie", cookies)
                }
                .build()
            val ok = runCatching {
                HttpClientProvider.client.newCall(req).execute().use { resp ->
                    cookies = HttpClientProvider.mergeCookies(cookies, resp.headers("Set-Cookie"))
                    val text = resp.body?.string().orEmpty()
                    val json = runCatching { JSONObject(text) }.getOrNull() ?: return@use false
                    val rspCode = json.optString("rspCode", "")
                    val resObj = json.opt("result")
                    val candidate = when (resObj) {
                        is JSONObject -> resObj.optString("token", "")
                        is String -> resObj
                        else -> ""
                    }.ifBlank { json.optString("token", "") }
                    if ((rspCode == "0000" || rspCode == "0" || candidate.isNotBlank()) && candidate.isNotBlank()) {
                        xaToken = candidate
                        true
                    } else {
                        false
                    }
                }
            }.getOrDefault(false)
            if (ok) break
        }
        return xaToken to cookies
    }

    suspend fun requestMobileNativeSms(phone: String): SmsSendResult = withContext(Dispatchers.IO) {
        val cleanPhone = phone.trim()
        if (cleanPhone.length != 11 || !cleanPhone.all { it.isDigit() }) {
            return@withContext SmsSendResult.Failed("请输入有效的 11 位手机号码")
        }
        try {
            pruneExpiredChallenges()
            val cookies = fetchInitialMobileTouchCookies()
            fetchMobileSliderChallenge(
                cleanPhone = cleanPhone,
                initialCookie = cookies,
                xaBeforeToken = ""
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SmsSendResult.Failed("移动获取验证码异常：${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun fetchMobileSliderChallenge(
        cleanPhone: String,
        initialCookie: String,
        xaBeforeToken: String
    ): SmsSendResult {
        var cookies = initialCookie
        val req = Request.Builder()
            .url(MOBILE_GEN_CAPTCHA_URL)
            .get()
            .apply {
                mobileWebHeaders().forEach { (k, v) -> header(k, v) }
                if (cookies.isNotBlank()) header("Cookie", cookies)
            }
            .build()
        HttpClientProvider.client.newCall(req).execute().use { resp ->
            cookies = HttpClientProvider.mergeCookies(cookies, resp.headers("Set-Cookie"))
            val body = resp.body?.string().orEmpty()
            val json = runCatching { JSONObject(body) }.getOrNull()
                ?: return SmsSendResult.Failed("移动安全滑块接口返回非 JSON（HTTP ${resp.code}）")
            val captchaId = json.optString("id", "")
            val cap = json.optJSONObject("captcha")
            val bg = cap?.optString("backgroundImage", "").orEmpty()
            val tpl = cap?.optString("templateImage", "").orEmpty()
            val bgW = cap?.optInt("backgroundImageWidth", 600)?.takeIf { it > 0 } ?: 600
            val bgH = cap?.optInt("backgroundImageHeight", 360)?.takeIf { it > 0 } ?: 360
            val tplW = cap?.optInt("templateImageWidth", 110)?.takeIf { it > 0 } ?: 110
            val tplH = cap?.optInt("templateImageHeight", bgH)?.takeIf { it > 0 } ?: bgH
            if (captchaId.isBlank() || bg.isBlank() || tpl.isBlank()) {
                return SmsSendResult.Failed("获取移动安全滑块失败，请稍后重试")
            }

            val verificationId = UUID.randomUUID().toString()
            pendingSliders[verificationId] = PendingNativeSlider(
                verificationId = verificationId,
                carrier = Carrier.MOBILE,
                phone = cleanPhone,
                captchaId = captchaId,
                cookieHeader = cookies,
                deviceId = mobileDeviceId(cleanPhone),
                xaBeforeToken = xaBeforeToken,
                bgWidth = bgW,
                bgHeight = bgH,
                templateWidth = tplW,
                templateHeight = tplH
            )
            return SmsSendResult.NeedNativeSlider(
                challenge = NativeSliderChallenge(
                    verificationId = verificationId,
                    carrier = Carrier.MOBILE,
                    phone = cleanPhone,
                    backgroundBase64 = bg,
                    sliderBase64 = tpl,
                    bgWidth = bgW,
                    bgHeight = bgH,
                    sliderWidth = tplW,
                    sliderHeight = tplH,
                    tip = "拖动下方滑块拼合中国移动安全验证图"
                ),
                message = "请完成中国移动安全滑块验证以发送短信验证码"
            )
        }
    }

    suspend fun refreshNativeSlider(verificationId: String): SmsSendResult = withContext(Dispatchers.IO) {
        val pending = pendingSliders.remove(verificationId)
            ?: return@withContext SmsSendResult.Failed("安全验证已过期，请重新点击获取验证码")
        try {
            when (pending.carrier) {
                Carrier.TELECOM -> fetchTelecomSliderChallenge(
                    cleanPhone = pending.phone,
                    uid = pending.uid,
                    preKey = pending.preKey,
                    isct = pending.isct
                )
                Carrier.MOBILE -> fetchMobileSliderChallenge(
                    cleanPhone = pending.phone,
                    initialCookie = pending.cookieHeader,
                    xaBeforeToken = pending.xaBeforeToken
                )
                else -> SmsSendResult.Failed("不支持的运营商滑块刷新")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SmsSendResult.Failed("刷新滑块失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    suspend fun submitNativeSlider(
        verificationId: String,
        dragFraction: Float,
        startTimeMs: Long,
        stopTimeMs: Long,
        track: List<NativeSliderTrackPoint>
    ): SmsSendResult = withContext(Dispatchers.IO) {
        pruneExpiredChallenges()
        val pending = pendingSliders.remove(verificationId)
            ?: return@withContext SmsSendResult.Failed("滑块验证会话已过期，请重新获取验证码")
        try {
            when (pending.carrier) {
                Carrier.TELECOM -> submitTelecomSlider(pending, dragFraction, startTimeMs, stopTimeMs, track)
                Carrier.MOBILE -> submitMobileSlider(pending, dragFraction, startTimeMs, stopTimeMs, track)
                else -> SmsSendResult.Failed("不支持的滑块运营商")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SmsSendResult.Failed("滑块提交异常：${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun submitTelecomSlider(
        pending: PendingNativeSlider,
        dragFraction: Float,
        startTimeMs: Long,
        stopTimeMs: Long,
        track: List<NativeSliderTrackPoint>
    ): SmsSendResult {
        val clamped = dragFraction.coerceIn(0f, 1f)
        val keyBytes = Base64.getMimeDecoder().decode(pending.extraAesKeyB64)
        val totalSpanX = track.lastOrNull()?.x?.takeIf { it > 0 } ?: 1
        val trackText = if (track.isNotEmpty()) {
            track.joinToString("%") { pt ->
                val ratio = ((pt.x.toFloat() / totalSpanX) * clamped).coerceIn(0f, 1f)
                String.format(Locale.US, "%.3f#0.000#%d", ratio, startTimeMs + pt.t.coerceAtLeast(0))
            }
        } else {
            val steps = 12
            val dt = ((stopTimeMs - startTimeMs).coerceAtLeast(240L)) / steps
            (1..steps).joinToString("%") { idx ->
                val r = clamped * idx / steps
                String.format(Locale.US, "%.3f#0.000#%d", r, startTimeMs + idx * dt)
            }
        }
        val verifyField = JSONObject().apply {
            put("account", transNumber(pending.phone, encode = true))
            put("clientType", "1")
            put("deviceUid", transNumber(pending.uid, encode = true))
            put("distance", aesEcbEncryptB64(String.format(Locale.US, "%.4f", clamped), keyBytes))
            put("endTime", aesEcbEncryptB64(stopTimeMs.toString(), keyBytes))
            put("startTime", aesEcbEncryptB64(startTimeMs.toString(), keyBytes))
            put("key", pending.sliderKey)
            put("scene", "1")
            put("shopId", TELECOM_SHOP_ID)
            put("slidingTrack", aesEcbEncryptB64(trackText, keyBytes))
        }
        val verifyResp = postTelecomV2Login("verificationSliderPicture", verifyField)
        val sign = verifyResp.data.optString("signSignatureString", "")
        if (sign.isBlank()) {
            return fetchTelecomSliderChallenge(pending.phone, pending.uid, pending.preKey, pending.isct).let {
                if (it is SmsSendResult.NeedNativeSlider) {
                    it.copy(message = "拼图未完全对齐，已刷新新滑块，请再试一次")
                } else {
                    it
                }
            }
        }

        val smsField = JSONObject().apply {
            put("deviceUid", pending.uid)
            put("imsi", "")
            put("key", pending.preKey)
            put("payType", "")
            put("phoneNum", transNumber(pending.phone, encode = true))
            put("salesProdId", "")
            put("scene", "55")
            put("signSignatureString", sign)
            put("validationCode", "")
        }
        val smsResp = postTelecomV2Login("getLoginRandomCode", smsField)
        val updatedKey = smsResp.data.optString("key", "").ifBlank { pending.preKey }
        val updatedIsct = smsResp.data.opt("isChinatelecom")?.toString()?.ifBlank { pending.isct }
            ?: pending.isct
        telecomSmsSessions[pending.phone] = TelecomSmsSession(
            uid = pending.uid,
            preKey = updatedKey,
            isct = updatedIsct
        )

        val rc = smsResp.responseData.optString("resultCode", "")
        val desc = smsResp.responseData.optString("resultDesc", "")
        return if (rc == "0" || rc == "0000" || desc.contains("成功") || desc.contains("60s") || desc.contains("重复获取")) {
            SmsSendResult.Sent("电信验证通过，短信验证码已发送至 ${pending.phone}")
        } else {
            SmsSendResult.Failed(desc.ifBlank { "电信下发验证码失败（$rc）" })
        }
    }

    private fun submitMobileSlider(
        pending: PendingNativeSlider,
        dragFraction: Float,
        startTimeMs: Long,
        stopTimeMs: Long,
        track: List<NativeSliderTrackPoint>
    ): SmsSendResult {
        var cookies = pending.cookieHeader
        val bgW = 300
        val bgH = 180
        val tplW = Math.round(bgW.toFloat() * pending.templateWidth / pending.bgWidth.coerceAtLeast(1))
            .coerceIn(20, bgW - 20)
        val tplH = bgH

        val isoFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val trackJson = JSONArray()
        val effectiveTrack = if (track.isNotEmpty()) {
            track
        } else {
            val endX = ((bgW - tplW) * dragFraction.coerceIn(0f, 1f)).toInt()
            listOf(
                NativeSliderTrackPoint(0, 0, "down", 0),
                NativeSliderTrackPoint(endX / 2, 0, "move", 180),
                NativeSliderTrackPoint(endX, 0, "move", 360),
                NativeSliderTrackPoint(endX, 0, "up", 420)
            )
        }
        effectiveTrack.forEach { pt ->
            trackJson.put(
                JSONObject()
                    .put("x", pt.x)
                    .put("y", pt.y)
                    .put("type", pt.type)
                    .put("t", pt.t)
            )
        }

        val checkPayload = JSONObject().apply {
            put("id", pending.captchaId)
            put("data", JSONObject().apply {
                put("bgImageWidth", bgW)
                put("bgImageHeight", bgH)
                put("templateImageWidth", tplW)
                put("templateImageHeight", tplH)
                put("startTime", isoFmt.format(Date(startTimeMs)))
                put("stopTime", isoFmt.format(Date(stopTimeMs.coerceAtLeast(startTimeMs + 50))))
                put("trackList", trackJson)
            })
        }.toString()

        val checkReq = Request.Builder()
            .url(MOBILE_CHECK_CAPTCHA_URL)
            .post(checkPayload.toRequestBody(JSON_MEDIA_TYPE))
            .apply {
                mobileWebHeaders().forEach { (k, v) -> header(k, v) }
                if (cookies.isNotBlank()) header("Cookie", cookies)
            }
            .build()

        var validId = ""
        HttpClientProvider.client.newCall(checkReq).execute().use { resp ->
            cookies = HttpClientProvider.mergeCookies(cookies, resp.headers("Set-Cookie"))
            val body = resp.body?.string().orEmpty()
            val json = runCatching { JSONObject(body) }.getOrNull()
            val code = json?.optInt("code", -1) ?: -1
            val successFlag = code == 200 || json?.optBoolean("success", false) == true
            val dataObj = json?.optJSONObject("data")
            validId = dataObj?.optString("id", "").orEmpty()
                .ifBlank { dataObj?.optString("validId", "").orEmpty() }
                .ifBlank { json?.optString("validId", "").orEmpty() }
                .ifBlank { if (successFlag) pending.captchaId else "" }
            if (!successFlag || validId.isBlank()) {
                return fetchMobileSliderChallenge(pending.phone, cookies, pending.xaBeforeToken).let {
                    if (it is SmsSendResult.NeedNativeSlider) {
                        it.copy(message = "滑块拼图未通过，已为您刷新图片，请重试")
                    } else {
                        it
                    }
                }
            }
        }

        // Strict new_touch.js order on the SAME session cookies:
        // 0) Ensure sendflag cookie from /loadSendflag.htm is present before /sendRandomCodeV2
        if (HttpClientProvider.extractCookieValue(cookies, "sendflag").isNullOrBlank()) {
            cookies = fetchSendflagCookie("loadSendflag.htm", cookies)
        }
        // 1) chkNumberAction.action + loadToken.action (userName=et(phone)) -> Xa-before
        val (xaToken, sessionCookies) = loadMobileXaTokenAndCookies(pending.phone, initialCookies = cookies)
        cookies = sessionCookies

        // 2) /sendRandomCodeV2 with Xa-before + et(phone) + et(validId) + type="01"
        val encPhone = rsaEncrypt(pending.phone, MOBILE_LOGIN_PUBKEY)
        val encValidId = rsaEncrypt(validId, MOBILE_LOGIN_PUBKEY)
        val v2Form = FormBody.Builder()
            .add("userName", encPhone)
            .add("inputCode", encValidId)
            .add("type", "01")
            .add("channelID", MOBILE_CHANNEL_ID)
            .build()
        val smsReq = Request.Builder()
            .url(MOBILE_SEND_SMS_V2_URL)
            .post(v2Form)
            .apply {
                mobileWebHeaders().forEach { (k, v) -> header(k, v) }
                if (xaToken.isNotBlank()) header("Xa-before", xaToken)
                if (cookies.isNotBlank()) header("Cookie", cookies)
            }
            .build()
        val v2Result = runCatching {
            HttpClientProvider.client.newCall(smsReq).execute().use { resp ->
                cookies = HttpClientProvider.mergeCookies(cookies, resp.headers("Set-Cookie"))
                val body = resp.body?.string().orEmpty()
                resp.code to body
            }
        }.getOrElse { 0 to "" }

        if (isMobileSmsSendSuccess(v2Result.second)) {
            cookies = fetchSendflagCookie("sendflag.htm", cookies)
            if (cookies.isNotBlank()) {
                mobileWebSmsSessions[pending.phone] = MobileWebSmsSession(cookies = cookies)
            }
            return SmsSendResult.Sent("移动安全验证通过，短信验证码已发送至 ${pending.phone}")
        }
        if (cookies.isNotBlank()) {
            mobileWebSmsSessions[pending.phone] = MobileWebSmsSession(cookies = cookies)
        }

        // Fallback ONLY when /sendRandomCodeV2 failed at HTTP/transport level or returned blank
        var actionBody = ""
        if (v2Result.first !in 200..299 || v2Result.second.isBlank()) {
            val actionForm = FormBody.Builder()
                .add("userName", encPhone)
                .add("inputCode", encValidId)
                .add("type", "01")
                .add("channelID", MOBILE_CHANNEL_ID)
                .build()
            val actionReq = Request.Builder()
                .url(MOBILE_SEND_SMS_ACTION_URL)
                .post(actionForm)
                .apply {
                    mobileWebHeaders().forEach { (k, v) -> header(k, v) }
                    if (xaToken.isNotBlank()) header("Xa-before", xaToken)
                    if (cookies.isNotBlank()) header("Cookie", cookies)
                }
                .build()
            actionBody = runCatching {
                HttpClientProvider.client.newCall(actionReq).execute().use { resp ->
                    cookies = HttpClientProvider.mergeCookies(cookies, resp.headers("Set-Cookie"))
                    if (cookies.isNotBlank()) {
                        mobileWebSmsSessions[pending.phone] = MobileWebSmsSession(cookies = cookies)
                    }
                    resp.body?.string().orEmpty()
                }
            }.getOrDefault("")
            if (isMobileSmsSendSuccess(actionBody)) {
                cookies = fetchSendflagCookie("sendflag.htm", cookies)
                if (cookies.isNotBlank()) {
                    mobileWebSmsSessions[pending.phone] = MobileWebSmsSession(cookies = cookies)
                }
                return SmsSendResult.Sent("移动安全验证通过，短信验证码已发送至 ${pending.phone}")
            }
        }

        val errJson = runCatching { JSONObject(v2Result.second) }.getOrNull()
            ?: runCatching { JSONObject(actionBody) }.getOrNull()
        val rawErr = errJson?.optString("desc", "").orEmpty()
            .ifBlank { errJson?.optString("resultDesc", "").orEmpty() }
            .ifBlank { errJson?.optString("msg", "").orEmpty() }
            .ifBlank { errJson?.optString("rspDesc", "").orEmpty() }
            .ifBlank { v2Result.second.ifBlank { actionBody }.trim().removeSurrounding("\"") }
        val desc = when (rawErr) {
            "1" -> "短信暂时无法发送，请1分钟后再试(1)"
            "2" -> "今日短信获取已达上限(2)"
            "3" -> "发送过于频繁，请稍后再试(3)"
            "4", "5" -> "登录渠道异常($rawErr)"
            "6", "7", "8", "9" -> "短信发送校验未通过($rawErr)，请重试滑块验证"
            "4005" -> "手机号格式或运营商校验未通过(4005)"
            else -> rawErr.take(80)
        }
        return SmsSendResult.Failed("移动下发短信失败：$desc")
    }

    private fun isMobileSmsSendSuccess(body: String): Boolean {
        if (body.isBlank()) return false
        val trimmed = body.trim()
        if (trimmed == "0" || trimmed == "\"0\"") return true
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower.contains("succeed") || trimmed.contains("成功") || trimmed.contains("已发送")) return true
        val json = runCatching { JSONObject(trimmed) }.getOrNull() ?: return false
        val code = json.optString("rspCode", "").ifBlank { json.optString("code", "") }
        return code == "0000" || code == "0" || json.optString("result", "") == "0"
    }

    internal fun buildMobileWebLoginFormFields(
        cleanPhone: String,
        cleanSecret: String,
        isPasswordLogin: Boolean,
        deviceId: String,
        timestamp: String,
        isNew: String? = null
    ): LinkedHashMap<String, String> {
        // Exact new_touch.js LoginSubmit() payload: pwdType=02 only sends account + password (RSA-encrypted),
        // without smsPwd/inputCode/email_sms; smsPwd is only used for pwdType=01 service-password 2FA.
        return LinkedHashMap<String, String>().apply {
            put("accountType", "01")
            put("pwdType", if (isPasswordLogin) "01" else "02")
            put("account", rsaEncrypt(cleanPhone, MOBILE_LOGIN_PUBKEY))
            put("password", rsaEncrypt(cleanSecret, MOBILE_LOGIN_PUBKEY))
            if (isPasswordLogin) {
                put("smsPwd", "")
            }
            put("backUrl", MOBILE_BACK_URL)
            put("rememberMe", "0")
            put("channelID", MOBILE_CHANNEL_ID)
            put("loginMode", "03")
            put("protocol", "https:")
            if (!isNew.isNullOrBlank()) {
                put("isNew", isNew)
            }
            put("deviceId", deviceId)
            put("deviceIdSource", "cache")
            put("timestamp", timestamp)
        }
    }

    private fun postMobileWebLogin(
        client: OkHttpClient,
        cleanPhone: String,
        cleanSecret: String,
        isPasswordLogin: Boolean,
        deviceId: String,
        xaBefore: String,
        cookiesIn: String,
        isNew: String? = null
    ): Pair<String, Result<JSONObject>> {
        var cookies = cookiesIn
        val ts = System.currentTimeMillis().toString()
        val fields = buildMobileWebLoginFormFields(
            cleanPhone = cleanPhone,
            cleanSecret = cleanSecret,
            isPasswordLogin = isPasswordLogin,
            deviceId = deviceId,
            timestamp = ts,
            isNew = isNew
        )
        val formBuilder = FormBody.Builder()
        fields.forEach { (k, v) -> formBuilder.add(k, v) }
        val loginReq = Request.Builder()
            .url(MOBILE_LOGIN_URL)
            .post(formBuilder.build())
            .apply {
                mobileWebHeaders().forEach { (k, v) -> header(k, v) }
                if (xaBefore.isNotBlank()) header("Xa-before", xaBefore)
                if (cookies.isNotBlank()) header("Cookie", cookies)
            }
            .build()
        val jsonResult = client.newCall(loginReq).execute().use { resp ->
            cookies = HttpClientProvider.mergeCookies(cookies, resp.headers("Set-Cookie"))
            val body = resp.body?.string().orEmpty()
            if (resp.code != 200) {
                Result.failure(IllegalStateException("移动登录请求失败：HTTP ${resp.code}"))
            } else {
                val parsed = runCatching { JSONObject(body) }.getOrNull()
                if (parsed == null) {
                    Result.failure(IllegalStateException("移动登录返回非 JSON：${body.take(80)}"))
                } else {
                    Result.success(parsed)
                }
            }
        }
        return cookies to jsonResult
    }

    suspend fun loginMobileNative(
        phone: String,
        secret: String,
        isPasswordLogin: Boolean,
        savedServicePassword: String = ""
    ): DirectLoginResult = withContext(Dispatchers.IO) {
        val cleanPhone = phone.trim()
        val cleanSecret = secret.trim()
        if (cleanPhone.length != 11 || !cleanPhone.all { it.isDigit() }) {
            return@withContext DirectLoginResult.Failed("请输入有效的 11 位手机号码")
        }
        if (cleanSecret.isBlank()) {
            return@withContext DirectLoginResult.Failed(
                if (isPasswordLogin) "请输入中国移动服务密码" else "请输入短信验证码"
            )
        }
        val now = System.currentTimeMillis()
        if (!isPasswordLogin) {
            val webSession = mobileWebSmsSessions[cleanPhone]
                ?.takeIf { now - it.createdAt <= MOBILE_WEB_SMS_SESSION_TTL_MS }
            if (webSession == null) {
                val activeH5 = mobileH5SmsSessions[cleanPhone]
                    ?.takeIf { now - it.createdAt <= MOBILE_H5_SMS_SESSION_TTL_MS }
                if (activeH5 != null) {
                    return@withContext loginMobileH5AppSms(
                        phone = cleanPhone,
                        code = cleanSecret,
                        savedServicePassword = savedServicePassword
                    )
                }
            }
        }
        try {
            val webSession = if (!isPasswordLogin) {
                mobileWebSmsSessions[cleanPhone]
                    ?.takeIf { now - it.createdAt <= MOBILE_WEB_SMS_SESSION_TTL_MS }
            } else {
                null
            }
            val preCookies = webSession?.cookies.orEmpty()
            val (xaBefore, initialCookies) = if (isPasswordLogin || preCookies.isBlank()) {
                loadMobileXaTokenAndCookies(cleanPhone, preCookies)
            } else {
                "" to preCookies
            }
            var cookies = initialCookies
            val deviceId = mobileDeviceId(cleanPhone)
            val noRedirectClient = HttpClientProvider.derivedClient("auth_no_redirect") {
                followRedirects(false)
                followSslRedirects(false)
            }

            val (firstCookies, firstOutcome) = postMobileWebLogin(
                client = noRedirectClient,
                cleanPhone = cleanPhone,
                cleanSecret = cleanSecret,
                isPasswordLogin = isPasswordLogin,
                deviceId = deviceId,
                xaBefore = xaBefore,
                cookiesIn = cookies
            )
            cookies = firstCookies
            var resultJson = firstOutcome.getOrElse { err ->
                return@withContext DirectLoginResult.Failed(err.message ?: "移动登录请求失败")
            }

            if (resultJson.optString("result", "") == "9") {
                val (retryCookies, retryOutcome) = postMobileWebLogin(
                    client = noRedirectClient,
                    cleanPhone = cleanPhone,
                    cleanSecret = cleanSecret,
                    isPasswordLogin = isPasswordLogin,
                    deviceId = deviceId,
                    xaBefore = xaBefore,
                    cookiesIn = cookies,
                    isNew = "1"
                )
                cookies = retryCookies
                resultJson = retryOutcome.getOrElse { err ->
                    return@withContext DirectLoginResult.Failed(err.message ?: "移动登录请求失败")
                }
            }

            if (!isPasswordLogin && cookies.isNotBlank()) {
                mobileWebSmsSessions[cleanPhone] = MobileWebSmsSession(
                    cookies = cookies,
                    createdAt = webSession?.createdAt ?: now
                )
            }

            if (resultJson.optString("result", "") != "0") {
                val errCode = resultJson.optString("code", "").trim()
                val rawDesc = resultJson.optString("desc", "").trim()
                val hint = when {
                    errCode == "6001" || errCode == "6002" || errCode == "2037" ||
                        rawDesc.contains("随机码") || rawDesc.contains("验证码") -> {
                        val base = rawDesc.ifBlank { "短信验证码错误或已过期" }
                        if (errCode.isNotBlank() && !base.contains(errCode)) "$base($errCode)" else base
                    }
                    errCode == "8002" -> rawDesc.ifBlank { "中国移动服务密码错误" } + "(8002)"
                    errCode == "4005" || errCode == "2036" ->
                        "该号码密码登录需配合短信随机码($errCode)，无法仅凭服务密码后台续期，请改用「App长效(挤号)」方案"
                    errCode == "3012" -> rawDesc.ifBlank { "风控要求滑块验证，请重新获取短信验证码登录" }
                    errCode == "8009" || errCode == "8012" ->
                        rawDesc.ifBlank { "账号已被临时锁定，请稍后再试" }
                    else -> {
                        val base = rawDesc.ifBlank { "移动登录失败" }
                        if (errCode.isNotBlank() && !base.contains(errCode)) "$base($errCode)" else base
                    }
                }
                return@withContext DirectLoginResult.Failed(hint)
            }
            if (resultJson.optString("code", "") == "3011") {
                return@withContext DirectLoginResult.Failed("该移动号码开启了密码登录二次短信保护(3011)，纯服务密码无法免短信续登，请改用「App长效(挤号)」方案")
            }
            if (!isPasswordLogin) {
                mobileWebSmsSessions.remove(cleanPhone)
            }

            val isLocal = resultJson.optBoolean("islocal", false)
            val assertUrl = if (isLocal) {
                MOBILE_BACK_URL
            } else {
                val base = resultJson.optString("assertAcceptURL", "")
                if (base.isBlank()) {
                    return@withContext DirectLoginResult.Failed("移动登录返回缺少跳转凭证")
                }
                val encodedBack = java.net.URLEncoder.encode(MOBILE_BACK_URL, "UTF-8")
                val sep = if (base.contains("?")) "&" else "?"
                "$base${sep}backUrl=$encodedBack&artifact=${resultJson.optString("artifact", "")}&type=${resultJson.optString("type", "")}"
            }

            // Follow SSO ticket exchanges step-by-step so all intermediate Set-Cookies on shop/login are preserved
            var nextUrl: String? = assertUrl
            var hops = 0
            while (!nextUrl.isNullOrBlank() && hops < 8) {
                hops++
                val stepReq = Request.Builder()
                    .url(nextUrl)
                    .get()
                    .header("User-Agent", MOBILE_WEB_UA)
                    .header("Referer", MOBILE_LOGIN_PAGE)
                    .apply { if (cookies.isNotBlank()) header("Cookie", cookies) }
                    .build()
                nextUrl = noRedirectClient.newCall(stepReq).execute().use { resp ->
                    cookies = HttpClientProvider.mergeCookies(cookies, resp.headers("Set-Cookie"))
                    val loc = resp.header("Location")
                    if (resp.code in 300..399 && !loc.isNullOrBlank()) {
                        resp.request.url.resolve(loc)?.toString()
                    } else {
                        null
                    }
                }
            }

            // Warm shop.10086.cn loginfo using Desktop Chrome UA so jsessionid-cmcc lands cleanly
            runCatching {
                val loginfoReq = Request.Builder()
                    .url("https://shop.10086.cn/i/v1/auth/loginfo?_=${System.currentTimeMillis()}")
                    .get()
                    .header("User-Agent", MOBILE_DESKTOP_CHROME_UA)
                    .header("Referer", "https://shop.10086.cn/i/?f=packremainqry")
                    .apply { if (cookies.isNotBlank()) header("Cookie", cookies) }
                    .build()
                HttpClientProvider.client.newCall(loginfoReq).execute().use { resp ->
                    cookies = HttpClientProvider.mergeCookies(cookies, resp.headers("Set-Cookie"))
                }
            }

            // Best-effort second SSO leg: chain into wx.10086.cn (channelID=12034) to also mint 72h self-heal `uuid` cookie
            runCatching {
                var wxNext: String? =
                    "https://login.10086.cn/SSOCheck.action?channelID=12034&backUrl=https%3A%2F%2Fwx.10086.cn%2Fwebsite%2Fspa%2Fmain%2FnewHome"
                var wxHops = 0
                while (!wxNext.isNullOrBlank() && wxHops < 6) {
                    wxHops++
                    val wxReq = Request.Builder()
                        .url(wxNext)
                        .get()
                        .header("User-Agent", MOBILE_DESKTOP_CHROME_UA)
                        .header("Referer", "https://wx.10086.cn/")
                        .apply { if (cookies.isNotBlank()) header("Cookie", cookies) }
                        .build()
                    wxNext = noRedirectClient.newCall(wxReq).execute().use { resp ->
                        cookies = HttpClientProvider.mergeCookies(cookies, resp.headers("Set-Cookie"))
                        val loc = resp.header("Location")
                        if (resp.code in 300..399 && !loc.isNullOrBlank()) {
                            resp.request.url.resolve(loc)?.toString()
                        } else {
                            null
                        }
                    }
                }
            }

            val hasSso = !HttpClientProvider.extractCookieValue(cookies, "cmccssotoken").isNullOrBlank() ||
                !HttpClientProvider.extractCookieValue(cookies, "jsessionid-cmcc").isNullOrBlank() ||
                !HttpClientProvider.extractCookieValue(cookies, "is_login").isNullOrBlank()
            if (!hasSso) {
                return@withContext DirectLoginResult.Failed("移动登录跳转后未取得有效 SSO Cookie，请重试")
            }

            val persistedPwd = if (isPasswordLogin) cleanSecret else savedServicePassword.trim()
            val extraObj = JSONObject().put("deviceId", deviceId)
            if (persistedPwd.isNotBlank()) {
                extraObj.put("mobilePassword", persistedPwd)
            }
            DirectLoginResult.Success(
                cookie = cookies,
                extraJson = extraObj.toString(),
                phone = cleanPhone,
                message = buildString {
                    append(if (isPasswordLogin) "移动服务密码直连成功" else "移动验证码登录成功")
                    if (persistedPwd.isNotBlank()) append("（已加密保存自动续期凭据）")
                }
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DirectLoginResult.Failed("移动登录异常：${e.message ?: e.javaClass.simpleName}")
        }
    }

    suspend fun requestMobileAppDirectSms(phone: String): SmsSendResult =
        CmccAppDirectAuth.requestAppSms(phone)

    suspend fun loginMobileAppDirectSms(
        phone: String,
        code: String,
        savedServicePassword: String = "",
        challengeId: String? = null,
        riskToken: String? = null
    ): DirectLoginResult = CmccAppDirectAuth.loginAppSms(
        phone = phone,
        smsCode = code,
        savedServicePassword = savedServicePassword,
        challengeId = challengeId,
        riskToken = riskToken
    )

    suspend fun requestMobileH5AppSms(phone: String): SmsSendResult = withContext(Dispatchers.IO) {
        val cleanPhone = phone.trim()
        if (cleanPhone.length != 11 || !cleanPhone.all { it.isDigit() }) {
            return@withContext SmsSendResult.Failed("请输入有效的 11 位手机号码")
        }
        try {
            pruneExpiredChallenges()
            val xk = UUID.randomUUID().toString()
            val reqBody = JSONObject()
                .put("cellNum", cleanPhone)
                .put("channlCode", "2")
            val envelope = MobileClient.buildCmccH5EnvelopeJson(
                phone = "99999999999",
                xk = xk,
                reqBody = reqBody
            )
            val (httpCode, plainText, setCookies) = MobileClient.executeCmccH5Request(
                path = MobileClient.CMCC_H5_PATH_SEND_SMS,
                plainEnvelope = envelope,
                xk = xk,
                cookie = ""
            )
            val cookies = if (setCookies.isNotEmpty()) {
                HttpClientProvider.mergeCookies("", setCookies)
            } else {
                ""
            }
            val json = runCatching { JSONObject(plainText) }.getOrNull()
                ?: return@withContext SmsSendResult.Failed("微厅App网关发码返回异常 (HTTP $httpCode)")
            val retCode = json.optString("retCode", "")
            val retDesc = json.optString("retDesc", "").trim()
            val rspBody = json.optJSONObject("rspBody")
            val rawSx = rspBody?.opt("sx")?.takeIf { it !== JSONObject.NULL }
            val sxStr = rawSx?.toString()?.trim().orEmpty()
            if (retCode == "000000" && rawSx != null && sxStr.isNotEmpty()) {
                mobileH5SmsSessions[cleanPhone] = MobileH5SmsSession(
                    xk = xk,
                    sx = rawSx,
                    cookies = cookies
                )
                val maskedPhone = com.iosflow.monitor.data.FlowCalculator.maskPhoneForDisplay(cleanPhone)
                return@withContext SmsSendResult.Sent("微厅App网关验证码已发送至 $maskedPhone（5 分钟内有效）")
            }
            val detail = retDesc.ifBlank { retCode.ifBlank { "HTTP $httpCode" } }
            SmsSendResult.Failed("微厅App网关发码失败：$detail")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SmsSendResult.Failed("微厅App网关发码异常：${e.message ?: e.javaClass.simpleName}")
        }
    }

    suspend fun loginMobileH5AppSms(
        phone: String,
        code: String,
        savedServicePassword: String = ""
    ): DirectLoginResult = withContext(Dispatchers.IO) {
        val cleanPhone = phone.trim()
        val cleanCode = code.trim()
        if (cleanPhone.length != 11 || !cleanPhone.all { it.isDigit() }) {
            return@withContext DirectLoginResult.Failed("请输入有效的 11 位手机号码")
        }
        if (cleanCode.length != 6 || !cleanCode.all { it.isDigit() }) {
            return@withContext DirectLoginResult.Failed("请输入 6 位数字短信验证码")
        }
        val now = System.currentTimeMillis()
        val session = mobileH5SmsSessions[cleanPhone]
        if (session == null) {
            val activeWeb = mobileWebSmsSessions[cleanPhone]
                ?.takeIf { now - it.createdAt <= MOBILE_WEB_SMS_SESSION_TTL_MS }
            if (activeWeb != null) {
                return@withContext loginMobileNative(
                    phone = cleanPhone,
                    secret = cleanCode,
                    isPasswordLogin = false,
                    savedServicePassword = savedServicePassword
                )
            }
            return@withContext DirectLoginResult.Failed("请先点击「获取验证码」下发短信")
        }
        if (now - session.createdAt > MOBILE_H5_SMS_SESSION_TTL_MS) {
            mobileH5SmsSessions.remove(cleanPhone)
            return@withContext DirectLoginResult.Failed("验证码会话已超过 5 分钟有效期，请重新获取验证码")
        }
        try {
            val reqBody = JSONObject()
                .put("cellNum", cleanPhone)
                .put("verifyCode", cleanCode)
                .put("sendSmsFlag", 0)
                .put("sx", session.sx)
                .put("channlCode", "2")
            val envelope = MobileClient.buildCmccH5EnvelopeJson(
                phone = "99999999999",
                xk = session.xk,
                reqBody = reqBody
            )
            val (httpCode, plainText, setCookies) = MobileClient.executeCmccH5Request(
                path = MobileClient.CMCC_H5_PATH_LOGIN_SMS,
                plainEnvelope = envelope,
                xk = session.xk,
                cookie = session.cookies
            )
            var mergedCookies = if (setCookies.isNotEmpty()) {
                HttpClientProvider.mergeCookies(session.cookies, setCookies)
            } else {
                session.cookies
            }
            val json = runCatching { JSONObject(plainText) }.getOrNull()
                ?: return@withContext DirectLoginResult.Failed("微厅App网关登录返回非 JSON (HTTP $httpCode)")
            val retCode = json.optString("retCode", "")
            val retDesc = json.optString("retDesc", "").trim()
            val rspBody = json.optJSONObject("rspBody")
            if (retCode == "310001") {
                return@withContext DirectLoginResult.Failed("请先获取验证码(310001)")
            }
            if (retCode != "000000" || rspBody == null) {
                val hint = retDesc.ifBlank { retCode.ifBlank { "HTTP $httpCode" } }
                return@withContext DirectLoginResult.Failed("微厅App网关登录失败：$hint")
            }

            if (HttpClientProvider.extractCookieValue(mergedCookies, "JSESSIONID").isNullOrBlank()) {
                return@withContext DirectLoginResult.Failed("微厅App网关登录未返回 JSESSIONID 会话 Cookie，请重试")
            }
            mobileH5SmsSessions.remove(cleanPhone)

            val provinceCode = rspBody.optString("provinceCode", "").trim().ifBlank { "100" }
            val cityCode = rspBody.optString("cityCode", "").trim().ifBlank { "0000" }
            val resolvedUserPhone = rspBody.optString("userName", "").trim()
                .takeIf { it.length == 11 && it.all { ch -> ch.isDigit() } }
                ?: cleanPhone

            val extraObj = JSONObject()
                .put("mobileH5Gateway", true)
                .put("mobileH5Xk", session.xk)
                .put("provinceCode", provinceCode)
                .put("cityCode", cityCode)
            val cleanPwd = savedServicePassword.trim()
            if (cleanPwd.isNotEmpty()) {
                extraObj.put("mobilePassword", cleanPwd)
            }

            DirectLoginResult.Success(
                cookie = mergedCookies,
                extraJson = extraObj.toString(),
                phone = resolvedUserPhone,
                message = "微厅App网关登录成功（独立会话，不挤官方App）"
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DirectLoginResult.Failed("微厅App网关登录异常：${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun decodeImageDimensions(rawBase64OrDataUri: String, defaultW: Int, defaultH: Int): Pair<Int, Int> {
        return runCatching {
            val cleanB64 = rawBase64OrDataUri.substringAfter("base64,", rawBase64OrDataUri).trim()
            val bytes = Base64.getMimeDecoder().decode(cleanB64)
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            if (opts.outWidth > 0 && opts.outHeight > 0) opts.outWidth to opts.outHeight else defaultW to defaultH
        }.getOrDefault(defaultW to defaultH)
    }

    private fun aesEcbEncryptB64(plainText: String, keyBytes: ByteArray): String {
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"))
        val encrypted = cipher.doFinal(plainText.toByteArray(StandardCharsets.UTF_8))
        return Base64.getEncoder().encodeToString(encrypted)
    }

    private fun md5Hex(raw: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(raw.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    suspend fun loginTelecomPassword(
        phone: String,
        servicePassword: String
    ): DirectLoginResult = withContext(Dispatchers.IO) {
        val cleanPhone = phone.trim()
        val cleanPassword = servicePassword.trim()
        if (cleanPhone.length != 11 || !cleanPhone.all { it.isDigit() }) {
            return@withContext DirectLoginResult.Failed("请输入有效的 11 位手机号码")
        }
        if (cleanPassword.isBlank()) {
            return@withContext DirectLoginResult.Failed("请输入电信服务密码")
        }

        try {
            val uuid = randomDigits(16)
            val ts = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).format(Date())
            val encStr = "iPhone 14 13.2.${uuid.take(12)}$cleanPhone$ts${cleanPassword}0\$\$\$0."
            val encodedPhone = transNumber(cleanPhone, encode = true)
            val encodedPwd = transNumber(cleanPassword, encode = true)
            val cipherText = rsaEncrypt(encStr, TELECOM_PUBLIC_KEY_B64)

            val payload = JSONObject().apply {
                put("content", JSONObject().apply {
                    put("fieldData", JSONObject().apply {
                        put("accountType", "")
                        put("authentication", encodedPwd)
                        put("deviceUid", uuid)
                        put("isChinatelecom", "")
                        put("loginAuthCipherAsymmertric", cipherText)
                        put("loginType", "4")
                        put("phoneNum", encodedPhone)
                        put("systemVersion", "13.2.3")
                    })
                    put("attach", "test")
                })
                put("headerInfos", JSONObject().apply {
                    put("code", "userLoginNormal")
                    put("clientType", TELECOM_CLIENT_TYPE)
                    put("timestamp", ts)
                    put("shopId", TELECOM_SHOP_ID)
                    put("source", TELECOM_SOURCE)
                    put("sourcePassword", TELECOM_SOURCE_PASSWORD)
                    put("token", "")
                    put("userLoginName", encodedPhone)
                })
            }.toString()

            val request = Request.Builder()
                .url(TELECOM_LOGIN_URL)
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .header("Accept", "application/json")
                .header("Content-Type", "application/json; charset=UTF-8")
                .header("user-agent", TELECOM_UA)
                .build()

            telecomHttpClient.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext DirectLoginResult.Failed("电信登录请求失败：HTTP ${response.code}")
                }

                val json = runCatching { JSONObject(body) }.getOrNull()
                    ?: return@withContext DirectLoginResult.Failed("电信登录返回非 JSON 数据")

                val responseData = json.optJSONObject("responseData")
                val resultCode = responseData?.optString("resultCode", "").orEmpty()
                if (resultCode != "0000") {
                    val headerReason = json.optJSONObject("headerInfos")?.optString("reason", "").orEmpty()
                    val msg = responseData?.optString("resultDesc", "")
                        ?.ifBlank { responseData.optString("resultMsg", "") }
                        .orEmpty()
                        .ifBlank { headerReason }
                        .ifBlank { "电信登录失败，请检查手机号与服务密码" }
                    return@withContext DirectLoginResult.Failed(msg)
                }

                val dataObj = responseData?.optJSONObject("data")
                val loginSuccess = dataObj?.optJSONObject("loginSuccessResult")
                    ?: responseData?.optJSONObject("loginSuccessResult")

                val token = loginSuccess?.optString("token", "").orEmpty()
                    .ifBlank { dataObj?.optString("token", "").orEmpty() }
                    .trim()
                if (token.isBlank()) {
                    return@withContext DirectLoginResult.Failed("电信登录未返回有效 Token")
                }

                val provinceCode = loginSuccess?.optString("provinceCode", "").orEmpty()
                    .ifBlank { dataObj?.optString("provinceCode", "").orEmpty() }
                val cityCode = loginSuccess?.optString("cityCode", "").orEmpty()
                    .ifBlank { dataObj?.optString("cityCode", "").orEmpty() }

                val extraJson = JSONObject()
                    .put("token", token)
                    .put("provinceCode", provinceCode)
                    .put("cityCode", cityCode)
                    .put("password", cleanPassword)
                    .toString()

                DirectLoginResult.Success(
                    token = token,
                    extraJson = extraJson,
                    phone = cleanPhone,
                    message = "电信登录成功，已自动写入长效 Token"
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DirectLoginResult.Failed("电信登录异常：${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun rsaEncrypt(plainText: String, publicKeyBase64: String): String {
        val keyBytes = Base64.getDecoder().decode(publicKeyBase64)
        val keySpec = X509EncodedKeySpec(keyBytes)
        val publicKey = KeyFactory.getInstance("RSA").generatePublic(keySpec)
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, publicKey)
        val encrypted = cipher.doFinal(plainText.toByteArray(StandardCharsets.UTF_8))
        return Base64.getEncoder().encodeToString(encrypted)
    }

    private fun randomAlphanumeric(length: Int): String {
        val sb = StringBuilder(length)
        repeat(length) {
            sb.append(ALPHANUMERIC_CHARS[secureRandom.nextInt(ALPHANUMERIC_CHARS.size)])
        }
        return sb.toString()
    }

    private fun randomDigits(len: Int = 6): String =
        (1..len).map { ('0'..'9').elementAt(secureRandom.nextInt(10)) }.joinToString("")
}
