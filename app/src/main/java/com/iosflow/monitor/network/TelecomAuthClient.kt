package com.iosflow.monitor.network

import android.graphics.BitmapFactory
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.DirectLoginResult
import com.iosflow.monitor.model.NativeSliderChallenge
import com.iosflow.monitor.model.NativeSliderTrackPoint
import com.iosflow.monitor.model.SmsSendResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionSpec
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal object TelecomAuthClient {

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
    private const val TELECOM_SMS_SESSION_TTL_MS = 15 * 60_000L
    private const val TELECOM_PUBLIC_KEY_B64 =
        "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDBkLT15ThVgz6/NOl6s8GNPofdWzWbCkWnkaAm7O2LjkM1H7dMvzkiqdxU02jamGRHLX/ZNMCXHnPcW/sDhiFCBN18qFvy8g6VYb9QtroI09e176s+ZCtiv7hbin2cCTj99iUpnEloZm19lwHyo69u5UMiPMpq0/XKBO8lYhN/gwIDAQAB"

    private val JSON_MEDIA_TYPE = "application/json; charset=UTF-8".toMediaType()

    private data class TelecomSmsSession(
        val uid: String,
        val preKey: String,
        val isct: String,
        val createdAt: Long = System.currentTimeMillis()
    )

    private val telecomSmsSessions = ConcurrentHashMap<String, TelecomSmsSession>()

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

    fun pruneExpiredSessions(now: Long = System.currentTimeMillis()) {
        telecomSmsSessions.entries.removeIf { now - it.value.createdAt > TELECOM_SMS_SESSION_TTL_MS }
    }

    internal fun seedSmsSessionForTest(phone: String, createdAt: Long) {
        telecomSmsSessions[phone.trim()] = TelecomSmsSession(
            uid = telecomV2Uid(phone),
            preKey = "test-key",
            isct = "1",
            createdAt = createdAt
        )
    }

    internal fun smsSessionCountForTest(): Int = telecomSmsSessions.size

    private fun telecomV2Uid(phone: String): String =
        CarrierCrypto.md5Hex("CT_IOS_11_${phone.trim()}")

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
                telecomClient().newCall(req).execute().use { resp ->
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
            CarrierAuthService.pruneExpiredChallengesInternal()
            val now = System.currentTimeMillis()
            val existing = telecomSmsSessions[cleanPhone]
                ?.takeIf { now - it.createdAt <= TELECOM_SMS_SESSION_TTL_MS }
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

    fun fetchTelecomSliderChallenge(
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
        CarrierAuthService.registerPendingSliderInternal(
            CarrierAuthService.PendingNativeSlider(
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

    fun submitTelecomSlider(
        pending: CarrierAuthService.PendingNativeSlider,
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
            put("distance", CarrierCrypto.aesEcbEncryptB64(String.format(Locale.US, "%.4f", clamped), keyBytes))
            put("endTime", CarrierCrypto.aesEcbEncryptB64(stopTimeMs.toString(), keyBytes))
            put("startTime", CarrierCrypto.aesEcbEncryptB64(startTimeMs.toString(), keyBytes))
            put("key", pending.sliderKey)
            put("scene", "1")
            put("shopId", TELECOM_SHOP_ID)
            put("slidingTrack", CarrierCrypto.aesEcbEncryptB64(trackText, keyBytes))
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
            pruneExpiredSessions()
            val now = System.currentTimeMillis()
            val session = telecomSmsSessions[cleanPhone]
                ?.takeIf { now - it.createdAt <= TELECOM_SMS_SESSION_TTL_MS }
            val uid = session?.uid ?: telecomV2Uid(cleanPhone)
            val isct = session?.isct ?: "1"
            val ts = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).format(Date())
            val padCode = cleanCode.take(6).padEnd(6, '$')
            val modelPrefix = "iPhone 11".take(10).padEnd(10, ' ')
            val plain = modelPrefix + "16.1." + uid.take(12) + cleanPhone.take(11) +
                ts.take(14) + padCode + "0$$$" + "0."
            val cipher = CarrierCrypto.rsaEncryptX509B64(plain, TELECOM_PUBLIC_KEY_B64)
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
            telecomSmsSessions.remove(cleanPhone)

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
            val uuid = CarrierCrypto.randomDigits(16)
            val ts = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).format(Date())
            val encStr = "iPhone 14 13.2.${uuid.take(12)}$cleanPhone$ts${cleanPassword}0\$\$\$0."
            val encodedPhone = transNumber(cleanPhone, encode = true)
            val encodedPwd = transNumber(cleanPassword, encode = true)
            val cipherText = CarrierCrypto.rsaEncryptX509B64(encStr, TELECOM_PUBLIC_KEY_B64)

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

            telecomClient().newCall(request).execute().use { response ->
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

    private fun decodeImageDimensions(rawBase64OrDataUri: String, defaultW: Int, defaultH: Int): Pair<Int, Int> {
        return runCatching {
            val cleanB64 = rawBase64OrDataUri.substringAfter("base64,", rawBase64OrDataUri).trim()
            val bytes = Base64.getMimeDecoder().decode(cleanB64)
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            if (opts.outWidth > 0 && opts.outHeight > 0) opts.outWidth to opts.outHeight else defaultW to defaultH
        }.getOrDefault(defaultW to defaultH)
    }
}
