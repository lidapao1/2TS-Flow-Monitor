package com.iosflow.monitor.network

import com.iosflow.monitor.data.FlowCalculator
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.DirectLoginResult
import com.iosflow.monitor.model.NativeSliderChallenge
import com.iosflow.monitor.model.NativeSliderTrackPoint
import com.iosflow.monitor.model.SmsSendResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

object CarrierAuthService {

    const val UNICOM_ANDROID_VERSION = UnicomAuthClient.UNICOM_ANDROID_VERSION
    const val UNICOM_DEFAULT_APP_ID = UnicomAuthClient.UNICOM_DEFAULT_APP_ID

    const val TELECOM_V2_QUERY_HOST = TelecomAuthClient.TELECOM_V2_QUERY_HOST
    const val TELECOM_V2_CLIENT_TYPE = TelecomAuthClient.TELECOM_V2_CLIENT_TYPE
    const val TELECOM_V2_SOURCE = TelecomAuthClient.TELECOM_V2_SOURCE
    const val TELECOM_V2_SOURCE_PASSWORD = TelecomAuthClient.TELECOM_V2_SOURCE_PASSWORD
    const val TELECOM_V2_SHOP_ID = TelecomAuthClient.TELECOM_V2_SHOP_ID

    private const val CHALLENGE_TTL_MS = 5 * 60_000L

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

    internal data class PendingNativeSlider(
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

    private val pendingSliders = ConcurrentHashMap<String, PendingNativeSlider>()
    private val mobileWebSmsSessions = ConcurrentHashMap<String, MobileWebSmsSession>()
    private val mobileH5SmsSessions = ConcurrentHashMap<String, MobileH5SmsSession>()

    private val JSON_MEDIA_TYPE = "application/json; charset=UTF-8".toMediaType()

    // =========================================================================
    // 中国联通 / 中国电信 委托入口（保持对外 API 与常量 100% 兼容）
    // =========================================================================

    fun unicomAndroidUa(version: String = UNICOM_ANDROID_VERSION, desmobile: String = ""): String =
        UnicomAuthClient.unicomAndroidUa(version, desmobile)

    fun unicomDeviceId(seedPhone: String = ""): String =
        UnicomAuthClient.unicomDeviceId(seedPhone)

    fun telecomClient(): OkHttpClient =
        TelecomAuthClient.telecomClient()

    fun transNumber(input: String, encode: Boolean = true): String =
        TelecomAuthClient.transNumber(input, encode)

    suspend fun sendUnicomSms(
        phone: String,
        verificationId: String? = null,
        resultToken: String? = null
    ): SmsSendResult = UnicomAuthClient.sendUnicomSms(phone, verificationId, resultToken)

    suspend fun loginUnicomSms(
        phone: String,
        smsCode: String,
        verificationId: String? = null,
        resultToken: String? = null
    ): DirectLoginResult = UnicomAuthClient.loginUnicomSms(phone, smsCode, verificationId, resultToken)

    suspend fun loginUnicomPassword(
        phone: String,
        appPassword: String,
        verificationId: String? = null,
        resultToken: String? = null
    ): DirectLoginResult = UnicomAuthClient.loginUnicomPassword(phone, appPassword, verificationId, resultToken)

    suspend fun requestTelecomAppSms(phone: String): SmsSendResult =
        TelecomAuthClient.requestTelecomAppSms(phone)

    suspend fun loginTelecomAppSms(phone: String, smsCode: String): DirectLoginResult =
        TelecomAuthClient.loginTelecomAppSms(phone, smsCode)

    suspend fun loginTelecomPassword(phone: String, servicePassword: String): DirectLoginResult =
        TelecomAuthClient.loginTelecomPassword(phone, servicePassword)

    internal fun registerPendingSliderInternal(slider: PendingNativeSlider) {
        pendingSliders[slider.verificationId] = slider
    }

    internal fun pendingSliderCountForTest(): Int = pendingSliders.size

    internal fun pruneExpiredChallengesInternal(now: Long = System.currentTimeMillis()) {
        UnicomAuthClient.pruneExpiredChallenges(now)
        TelecomAuthClient.pruneExpiredSessions(now)
        pendingSliders.entries.removeIf { now - it.value.createdAt > CHALLENGE_TTL_MS }
        mobileWebSmsSessions.entries.removeIf { now - it.value.createdAt > MOBILE_WEB_SMS_SESSION_TTL_MS }
        mobileH5SmsSessions.entries.removeIf { now - it.value.createdAt > MOBILE_H5_SMS_SESSION_TTL_MS }
    }

    private fun pruneExpiredChallenges() = pruneExpiredChallengesInternal()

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
        val visitor = CarrierCrypto.md5Hex("cmcc-v1|$phone")
        val instance = CarrierCrypto.md5Hex("cmcc-v1-inst|$phone")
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
        return cookies
    }

    private fun loadMobileXaTokenAndCookies(phone: String, initialCookies: String = ""): Pair<String, String> {
        var cookies = if (initialCookies.isNotBlank()) initialCookies else fetchInitialMobileTouchCookies()

        var xaToken = ""
        val encPhone = CarrierCrypto.rsaEncryptX509B64(phone, MOBILE_LOGIN_PUBKEY)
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
        val now = System.currentTimeMillis()
        pruneExpiredChallengesInternal(now)
        val pending = pendingSliders.remove(verificationId)
            ?.takeIf { now - it.createdAt <= CHALLENGE_TTL_MS }
            ?: return@withContext SmsSendResult.Failed("安全验证已过期，请重新点击获取验证码")
        try {
            when (pending.carrier) {
                Carrier.TELECOM -> TelecomAuthClient.fetchTelecomSliderChallenge(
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
        val now = System.currentTimeMillis()
        pruneExpiredChallengesInternal(now)
        val pending = pendingSliders.remove(verificationId)
            ?.takeIf { now - it.createdAt <= CHALLENGE_TTL_MS }
            ?: return@withContext SmsSendResult.Failed("滑块验证会话已过期，请重新获取验证码")
        try {
            when (pending.carrier) {
                Carrier.TELECOM -> TelecomAuthClient.submitTelecomSlider(pending, dragFraction, startTimeMs, stopTimeMs, track)
                Carrier.MOBILE -> submitMobileSlider(pending, dragFraction, startTimeMs, stopTimeMs, track)
                else -> SmsSendResult.Failed("不支持的滑块运营商")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SmsSendResult.Failed("滑块提交异常：${e.message ?: e.javaClass.simpleName}")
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

        if (HttpClientProvider.extractCookieValue(cookies, "sendflag").isNullOrBlank()) {
            cookies = fetchSendflagCookie("loadSendflag.htm", cookies)
        }
        val (xaToken, sessionCookies) = loadMobileXaTokenAndCookies(pending.phone, initialCookies = cookies)
        cookies = sessionCookies

        val encPhone = CarrierCrypto.rsaEncryptX509B64(pending.phone, MOBILE_LOGIN_PUBKEY)
        val encValidId = CarrierCrypto.rsaEncryptX509B64(validId, MOBILE_LOGIN_PUBKEY)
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
        return LinkedHashMap<String, String>().apply {
            put("accountType", "01")
            put("pwdType", if (isPasswordLogin) "01" else "02")
            put("account", CarrierCrypto.rsaEncryptX509B64(cleanPhone, MOBILE_LOGIN_PUBKEY))
            put("password", CarrierCrypto.rsaEncryptX509B64(cleanSecret, MOBILE_LOGIN_PUBKEY))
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
                val encodedBack = URLEncoder.encode(MOBILE_BACK_URL, "UTF-8")
                val sep = if (base.contains("?")) "&" else "?"
                "$base${sep}backUrl=$encodedBack&artifact=${resultJson.optString("artifact", "")}&type=${resultJson.optString("type", "")}"
            }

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
                val maskedPhone = FlowCalculator.maskPhoneForDisplay(cleanPhone)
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
            val mergedCookies = if (setCookies.isNotEmpty()) {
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
}
