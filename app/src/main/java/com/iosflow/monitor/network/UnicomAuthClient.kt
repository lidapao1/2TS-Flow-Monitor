package com.iosflow.monitor.network

import android.os.Build
import com.iosflow.monitor.model.DirectLoginResult
import com.iosflow.monitor.model.SmsSendResult
import com.iosflow.monitor.model.UnicomRiskChallenge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal object UnicomAuthClient {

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
        return CarrierCrypto.md5Hex(raw)
    }

    fun pruneExpiredChallenges(now: Long = System.currentTimeMillis()) {
        pendingChallenges.entries.removeIf { now - it.value.createdAt > CHALLENGE_TTL_MS }
    }

    internal fun seedChallengeForTest(challengeId: String, phone: String, createdAt: Long) {
        pendingChallenges[challengeId] = PendingUnicomChallenge(
            action = "send_sms",
            phone = phone,
            targetUrl = "$UNICOM_XHM_BASE$UNICOM_SEND_SMS_PATH",
            fallbackUrl = null,
            deviceId = "test-dev",
            ua = "test-ua",
            fields = LinkedHashMap(),
            cookie = "",
            createdAt = createdAt
        )
    }

    internal fun pendingChallengeCountForTest(): Int = pendingChallenges.size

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
            val pending = if (!verificationId.isNullOrBlank()) {
                pendingChallenges.remove(verificationId)?.takeIf { it.phone == cleanPhone }
            } else {
                null
            }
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
                val encryptedPhone = CarrierCrypto.rsaEncryptX509B64(
                    cleanPhone + CarrierCrypto.randomDigits(6),
                    UNICOM_PUBLIC_KEY_B64
                )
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
            val pending = if (!verificationId.isNullOrBlank()) {
                pendingChallenges.remove(verificationId)?.takeIf { it.phone == cleanPhone }
            } else {
                null
            }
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
                val encryptedPhone = CarrierCrypto.rsaEncryptX509B64(
                    cleanPhone + CarrierCrypto.randomDigits(6),
                    UNICOM_PUBLIC_KEY_B64
                )
                val encryptedSecret = CarrierCrypto.rsaEncryptX509B64(
                    secret + CarrierCrypto.randomDigits(6),
                    UNICOM_PUBLIC_KEY_B64
                )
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
}
