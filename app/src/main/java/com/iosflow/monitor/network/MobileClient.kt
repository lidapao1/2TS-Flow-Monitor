package com.iosflow.monitor.network

import com.iosflow.monitor.data.FlowCalculator
import com.iosflow.monitor.model.AuthMode
import com.iosflow.monitor.model.BucketCategory
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.model.FlowSnapshot
import com.iosflow.monitor.model.QueryResult
import com.iosflow.monitor.model.SubPackageItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionSpec
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * China Mobile (中国移动) traffic query client.
 *
 * Supports:
 * - [AuthMode.DIRECT_LOGIN] / [AuthMode.WEB_COOKIE] / [AuthMode.MANUAL_COOKIE]
 * - [AuthMode.PHONE_TOKEN] (`x-token` / JWT Bearer token)
 *
 * Primary H5 queries use `shop.10086.cn` REST endpoints with Desktop Chrome UA,
 * falling back to `clientaccess.10086.cn` (when token is present),
 * captured WebView XHR/fetch JSON in [CarrierAccount.extraJson],
 * and finally `touch.10086.cn` / `wx.10086.cn`.
 */
object MobileClient {

    private const val SHOP_LOGINFO_URL = "https://shop.10086.cn/i/v1/auth/loginfo"
    private const val SHOP_PLAN_BAL_PREFIX = "https://shop.10086.cn/i/v1/fee/planbal/"
    private const val SHOP_BUSI_PLAN_PREFIX = "https://shop.10086.cn/i/v1/busi/plan/"
    private const val SHOP_FEE_REAL_PREFIX = "https://shop.10086.cn/i/v1/fee/real/"
    private const val SHOP_POINT_V2_PREFIX = "https://shop.10086.cn/i/v1/point/sum/v2/"
    private const val SHOP_POINT_V1_PREFIX = "https://shop.10086.cn/i/v1/point/sum/"
    private const val SHOP_MERGE_CUST_PREFIX = "https://shop.10086.cn/i/v1/cust/mergecust/"
    private const val SHOP_SSO_CHECK_URL =
        "https://login.10086.cn/SSOCheck.action?channelID=12003&backUrl=https%3A%2F%2Fshop.10086.cn%2Fi%2F%3Ff%3Dpackremainqry"
    private const val SHOP_REFERER = "https://shop.10086.cn/i/?f=packremainqry"
    private const val SHOP_AES_KEY = "043AOQGK6ykklyZA"

    private val noRedirectClient
        get() = HttpClientProvider.derivedClient("mobile_no_redirect") {
            followRedirects(false)
            followSslRedirects(false)
        }

    private const val TOUCH_PLAN_REM_PREFIX = "https://touch.10086.cn/i/v1/fee/planrem/"
    private const val CLIENT_ACCESS_PLAN_REM_URL =
        "https://clientaccess.10086.cn/biz-orange/BH/newPlanRemainQry/getNewPlanRemainQry"
    private const val WX_NEW_HOME_URL = "https://wx.10086.cn/website/spa/main/newHome"
    private const val WX_MAIN_PLAN_URL = "https://wx.10086.cn/website/serviceMargin/getMainPlan"
    private const val WX_FARE_BALANCE_URL = "https://wx.10086.cn/website/fareBalance"
    private const val WX_NEW_MARGIN_URL = "https://wx.10086.cn/website/uniApi/getNewMarginInfo"
    private const val WX_SCORE_URL = "https://wx.10086.cn/website/score/news"
    private const val WX_SSO_CHECK_URL =
        "https://login.10086.cn/SSOCheck.action?channelID=12034&backUrl=https%3A%2F%2Fwx.10086.cn%2Fwebsite%2Fspa%2Fmain%2FnewHome"
    private const val WX_AES_KEY = "1234123412ABCDEF"
    private const val WX_AES_IV = "ABCDEF1234123412"
    private const val WX_FP_HEADER = "e76ccba5165fa9b4966ad82a0088e520"
    private const val WX_LRSBHBG8_VALUE = "ZS93dUFVa2kzaEpQSjM0SG55MUFDdz09"

    private const val DESKTOP_CHROME_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
    private const val MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    private val CMCC_APP_MEDIA_TYPE = "application/Json; charset=utf-8".toMediaType()
    private val PHONE_REGEX = Regex("(?<!\\d)1[3-9]\\d{9}(?!\\d)")

    private const val SSO_KEEP_ALIVE_INTERVAL_MS = 6 * 60_000L
    private const val SHOP_META_CACHE_TTL_MS = 3 * 60_000L

    private const val CMCC_APP_LOGIN_HOST = "client.app.coc.10086.cn"
    private const val CMCC_APP_BIZ_HOST = "clientaccess.10086.cn"
    private const val CMCC_APP_PATH_AUTOLOGIN = "/biz-orange/LN/uamrandcodelogin/autoLogin"
    private const val CMCC_APP_PATH_ONEKEY_AUTOLOGIN = "/biz-orange/LN/uamonekeylogin/autoLogin"
    private const val CMCC_APP_PATH_REFRESH = "/biz-orange/DN/refreshSession"
    private const val CMCC_APP_PATH_FLOW = "/biz-orange/BH/newPlanRemainQry/getNewPlanRemainQry"
    private const val CMCC_APP_PATH_FEE_REAL = "/biz-orange/BN/realFeeQuery/getRealFee"
    private const val CMCC_APP_PATH_FEE = "/biz-orange/BN/payFeesQuery/getPayFeesQueryInfo"
    private const val CMCC_APP_PATH_POINTS = "/biz-orange/BN/scoreQueryService/getScoreQuery"
    private const val CMCC_APP_PATH_USER = "/biz-orange/BN/userInformationService/getUserInformation"
    private const val CMCC_APP_UA = "ChinaMobile/12.5.5 (iPhone; iOS 26.1; Scale/3.00)"
    private const val CMCC_APP_SALT = "Leadeon/SecurityOrganization"
    private const val CMCC_LOGIN_REQ_KEY = "tVkdaRWRY0ZkV1Vr"
    private const val CMCC_LOGIN_RESP_KEY = "RYV0hCV1lV25KYVJ"
    private const val CMCC_LOGIN_IV = "VjFSQ1ZtVkQxRTlQ"
    private const val CMCC_BIZ_REQ_KEY = "bAIgvwAuA4tbDr9d"
    private const val CMCC_BIZ_RESP_KEY = "GS7VelkJl5IT1uwQ"
    private const val CMCC_BIZ_IV = "9791027341711819"
    private const val CMCC_AUTOLOGIN_MIN_SPACING_MS = 2200L
    private const val CMCC_MIN_MINT_INTERVAL_MS = 65_000L

    // Official wx.10086.cn/cmcc-service -> h.app.coc.10086.cn H5-App gateway protocol
    private const val CMCC_H5_HOST = "h.app.coc.10086.cn"
    private const val CMCC_H5_ORIGIN = "https://wx.10086.cn"
    private const val CMCC_H5_REFERER = "https://wx.10086.cn/"
    internal const val CMCC_H5_PATH_SEND_SMS = "/biz-orange/LH/uamrandcodeH5/sendMsgLoginH5"
    internal const val CMCC_H5_PATH_LOGIN_SMS = "/biz-orange/LH/uamrandcodeloginH5/loginH5"
    private const val CMCC_H5_PATH_LOCAL = "/biz-orange/DA/local/getLocal"
    private const val CMCC_H5_PATH_FLOW = "/biz-orange/BH/newPlanRemainQry/getNewPlanRemainQry"
    private const val CMCC_H5_PATH_FEE_REAL_PRIMARY = "/biz-orange/BN/realFeeQuery/getRealFee"
    private const val CMCC_H5_PATH_FEE_REAL = "/biz-orange/BN/sscrz/getRealFee"
    private const val CMCC_H5_PATH_FEE_PRIMARY = "/biz-orange/BN/payFeesQuery/getPayFeesQueryInfo"
    private const val CMCC_H5_PATH_FEE = "/biz-orange/BRN/payFeesQuery/getPayFeesQueryInfo"
    private const val CMCC_H5_PATH_POINTS_PRIMARY = "/biz-orange/BN/scoreQueryService/getScoreQuery"
    private const val CMCC_H5_PATH_POINTS = "/biz-orange/BRN/score/getScoreQuery"
    private const val CMCC_H5_PATH_USER_PLAN = "/biz-orange/BN/userPlanQry/getUserPlanQry"
    private const val CMCC_H5_PATH_USER_PRIMARY = "/biz-orange/BN/userInformationService/getUserInformation"
    private const val CMCC_H5_PATH_USER = "/biz-orange/BRN/userInformationService/getUserInformation"
    private const val CMCC_H5_REQ_KEY = "foorettD7vcBawt3"
    private const val CMCC_H5_RESP_KEY = "UVic06tpXgMNiApm"
    private const val CMCC_H5_IV = "9791027341711819"
    private val CMCC_H5_FORM_MEDIA_TYPE = "application/x-www-form-urlencoded; charset=utf-8".toMediaType()
    private const val CMCC_H5_TRACE_CHARS = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"

    private data class CachedShopMeta(
        val packageName: String,
        val balanceText: String,
        val pointsText: String,
        val fetchedAt: Long
    )

    private val lastSsoKeepAliveAt = ConcurrentHashMap<String, Long>()
    private val lastH5GatewayKeepAliveAt = ConcurrentHashMap<String, Long>()
    private const val H5_GATEWAY_KEEP_ALIVE_INTERVAL_MS = 4 * 60_000L
    private val shopMetaCache = ConcurrentHashMap<String, CachedShopMeta>()
    private val cmccAppSessionCache = ConcurrentHashMap<String, String>()
    private val cmccAppInvalidatedCookies = ConcurrentHashMap<String, String>()
    private val cmccAppMetaCache = ConcurrentHashMap<String, CachedShopMeta>()
    private val cmccAppValidityTermByPhone = ConcurrentHashMap<String, Long>()
    private val cmccAppRiskBlockedUntil = ConcurrentHashMap<String, Pair<Long, String>>()
    private val cmccAppLastMintMillisByPhone = ConcurrentHashMap<String, Long>()
    private val cmccAppDeadStreakByPhone = ConcurrentHashMap<String, Int>()
    private val cmccAutoLoginLock = Any()
    @Volatile
    private var lastCmccAutoLoginMillis = 0L
    private val cmccAppRandom = SecureRandom()
    private val cmccAppHttpClient
        get() = HttpClientProvider.derivedClient("cmcc_app_20s") {
            connectTimeout(20, TimeUnit.SECONDS)
            readTimeout(20, TimeUnit.SECONDS)
            writeTimeout(20, TimeUnit.SECONDS)
            connectionSpecs(listOf(ConnectionSpec.MODERN_TLS, ConnectionSpec.COMPATIBLE_TLS))
        }

    private fun resolveMetaCacheTtlMs(): Long {
        val cfg = MultiCarrierRepository.currentAssetPolicyConfig()
        return if (cfg.limitBalance && cfg.limitPoints) 30 * 60_000L else SHOP_META_CACHE_TTL_MS
    }

    fun invalidateAccountCache(accountId: String, phone: String = "") {
        if (accountId.isNotBlank()) {
            cmccAppSessionCache.remove(accountId)
            cmccAppInvalidatedCookies.remove(accountId)
            cmccAppMetaCache.remove(accountId)
            shopMetaCache.remove(accountId)
            lastSsoKeepAliveAt.remove(accountId)
            lastH5GatewayKeepAliveAt.remove(accountId)
        }
        val cleanPhone = phone.trim()
        if (cleanPhone.isNotEmpty()) {
            cmccAppRiskBlockedUntil.remove(cleanPhone)
            cmccAppDeadStreakByPhone.remove(cleanPhone)
            cmccAppLastMintMillisByPhone.remove(cleanPhone)
        }
        CmccAppDirectAuth.invalidateAccountCache(accountId, cleanPhone)
    }

    suspend fun queryFlow(account: CarrierAccount): QueryResult = withContext(Dispatchers.IO) {
        try {
            queryInternal(account)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (account.cookie.isBlank() && account.token.isBlank() && account.extraJson.isNotBlank()) {
                parseCapturedExtraJson(account, account.extraJson, updatedCookie = null)?.let {
                    return@withContext QueryResult.Success(it)
                }
            }
            QueryResult.Error(
                message = "移动查询异常: ${e.message ?: e.javaClass.simpleName}",
                authExpired = false,
                rawDiagnostic = e.stackTraceToString().take(800)
            )
        }
    }

    data class KeepAlivePingOutcome(
        val alive: Boolean,
        val updatedCookie: String?,
        val ssoRenewed: Boolean,
        val channelNote: String = "",
        val authExpired: Boolean = false,
        val updatedToken: String? = null
    )

    suspend fun keepAliveCookieOnly(account: CarrierAccount): String? =
        keepAliveSession(account).updatedCookie

    suspend fun keepAliveSession(account: CarrierAccount): KeepAlivePingOutcome = withContext(Dispatchers.IO) {
        if (account.carrier != Carrier.MOBILE) return@withContext KeepAlivePingOutcome(false, null, false)
        val rawToken = account.token.trim()
        if (rawToken.isNotBlank()) {
            CmccAppDirectAuth.tryParseRefreshToken(rawToken)?.let { refreshCtx ->
                return@withContext CmccAppDirectAuth.keepAliveViaRefreshToken(account, refreshCtx)
            }
            tryParseCmccAutoLoginEnvelope(rawToken)?.let { env ->
                val res = queryViaCmccAppEnvelope(account, env, isNativeCookieOnly = false)
                return@withContext when (res) {
                    is QueryResult.Success -> {
                        val updated = res.snapshot.updatedCookie
                            ?: cmccAppSessionCache[account.id]?.takeIf { it != account.cookie.trim() }
                        KeepAlivePingOutcome(
                            alive = true,
                            updatedCookie = updated,
                            ssoRenewed = true,
                            channelNote = "App autoLogin"
                        )
                    }
                    else -> {
                        val expired = (res as? QueryResult.Error)?.authExpired == true
                        KeepAlivePingOutcome(
                            alive = false,
                            updatedCookie = null,
                            ssoRenewed = false,
                            channelNote = if (expired) "App autoLogin过期" else "App autoLogin网络波动",
                            authExpired = expired
                        )
                    }
                }
            }
        }
        if (isCmccH5GatewayAccount(account) && account.cookie.contains("JSESSIONID=")) {
            val h5Outcome = keepAliveCmccH5Gateway(account)
            if (h5Outcome.alive || !h5Outcome.authExpired) {
                return@withContext h5Outcome
            }
            val cleanedH5 = stripH5GatewayDeadCookies(account.cookie)
            val silentRes = MobileSilentReauthHelper.silentRenew(account.copy(cookie = cleanedH5))
            if (silentRes.ok) {
                val merged = mergeRawCookieStrings(cleanedH5, silentRes.cookie)
                lastSsoKeepAliveAt[account.id] = System.currentTimeMillis()
                MobileSilentReauthHelper.syncCookiesToWebView(merged)
                return@withContext KeepAlivePingOutcome(
                    alive = true,
                    updatedCookie = diffCookie(account.cookie, merged),
                    ssoRenewed = true,
                    channelNote = if (silentRes.viaCellularGateway) "微厅过期·蜂窝免密自愈" else "微厅过期·WebView自愈"
                )
            }
            if (extractSavedMobilePassword(account).isNotBlank()) {
                val pwdCookie = attemptSavedPasswordRelogin(
                    account.copy(cookie = cleanedH5),
                    cleanedH5,
                    StringBuilder()
                )
                if (pwdCookie != null) {
                    lastSsoKeepAliveAt[account.id] = System.currentTimeMillis()
                    MobileSilentReauthHelper.syncCookiesToWebView(pwdCookie)
                    return@withContext KeepAlivePingOutcome(
                        alive = true,
                        updatedCookie = diffCookie(account.cookie, pwdCookie),
                        ssoRenewed = true,
                        channelNote = "微厅过期·密码接管"
                    )
                }
            }
            return@withContext h5Outcome
        }
        val initialCookie = account.cookie.trim()
        if (initialCookie.isBlank()) {
            if (account.phone.trim().length == 11) {
                val silentRes = MobileSilentReauthHelper.silentRenew(account)
                if (silentRes.ok && silentRes.cookie.isNotBlank()) {
                    lastSsoKeepAliveAt[account.id] = System.currentTimeMillis()
                    MobileSilentReauthHelper.syncCookiesToWebView(silentRes.cookie)
                    return@withContext KeepAlivePingOutcome(
                        alive = true,
                        updatedCookie = silentRes.cookie,
                        ssoRenewed = true,
                        channelNote = if (silentRes.viaCellularGateway) "蜂窝免密自愈" else "WebView自愈"
                    )
                }
            }
            val pwdCookie = attemptSavedPasswordRelogin(account, "", StringBuilder())
            return@withContext if (pwdCookie != null) {
                lastSsoKeepAliveAt[account.id] = System.currentTimeMillis()
                MobileSilentReauthHelper.syncCookiesToWebView(pwdCookie)
                KeepAlivePingOutcome(
                    alive = true,
                    updatedCookie = pwdCookie,
                    ssoRenewed = true,
                    channelNote = "服务密码重登"
                )
            } else {
                KeepAlivePingOutcome(false, null, false)
            }
        }
        var workingCookie = initialCookie
        var triedSso = false

        if (workingCookie.contains("cmccssotoken", ignoreCase = true) &&
            System.currentTimeMillis() - (lastSsoKeepAliveAt[account.id] ?: 0L) >= SSO_KEEP_ALIVE_INTERVAL_MS
        ) {
            triedSso = true
            val ssoRes = refreshShopSessionViaSso(workingCookie)
            if (ssoRes.ok) {
                workingCookie = ssoRes.cookie
                lastSsoKeepAliveAt[account.id] = System.currentTimeMillis()
                MobileSilentReauthHelper.syncCookiesToWebView(workingCookie)
                return@withContext KeepAlivePingOutcome(
                    alive = true,
                    updatedCookie = diffCookie(initialCookie, workingCookie),
                    ssoRenewed = true,
                    channelNote = "SSO主动续期"
                )
            }
        }

        val loginfoOutcome = executeMobileGet(
            url = "$SHOP_LOGINFO_URL?_=${System.currentTimeMillis()}",
            cookie = workingCookie,
            token = "",
            referer = SHOP_REFERER,
            userAgent = DESKTOP_CHROME_UA
        )
        if (loginfoOutcome.setCookies.isNotEmpty()) {
            workingCookie = HttpClientProvider.mergeCookies(workingCookie, loginfoOutcome.setCookies)
        }
        val sawAuthExpiredLoginfo = isAuthFailure(loginfoOutcome)
        val retCode = loginfoOutcome.jsonOrNull()?.optString("retCode", "").orEmpty()
        if (retCode == "000000" && !sawAuthExpiredLoginfo) {
            lastSsoKeepAliveAt[account.id] = System.currentTimeMillis()
            MobileSilentReauthHelper.syncCookiesToWebView(workingCookie)
            return@withContext KeepAlivePingOutcome(
                alive = true,
                updatedCookie = diffCookie(initialCookie, workingCookie),
                ssoRenewed = false,
                channelNote = "shop.loginfo"
            )
        }

        if (!triedSso) {
            val ssoRes = refreshShopSessionViaSso(workingCookie)
            if (ssoRes.ok) {
                workingCookie = ssoRes.cookie
                lastSsoKeepAliveAt[account.id] = System.currentTimeMillis()
                MobileSilentReauthHelper.syncCookiesToWebView(workingCookie)
                return@withContext KeepAlivePingOutcome(
                    alive = true,
                    updatedCookie = diffCookie(initialCookie, workingCookie),
                    ssoRenewed = true,
                    channelNote = "SSO静默续期"
                )
            }
        }

        val silentRes = MobileSilentReauthHelper.silentRenew(account.copy(cookie = workingCookie))
        if (silentRes.ok) {
            val merged = mergeRawCookieStrings(workingCookie, silentRes.cookie)
            lastSsoKeepAliveAt[account.id] = System.currentTimeMillis()
            MobileSilentReauthHelper.syncCookiesToWebView(merged)
            return@withContext KeepAlivePingOutcome(
                alive = true,
                updatedCookie = diffCookie(initialCookie, merged),
                ssoRenewed = true,
                channelNote = if (silentRes.viaCellularGateway) "蜂窝免密自愈" else "WebView自愈"
            )
        }
        val pwdCookie = attemptSavedPasswordRelogin(account, workingCookie, StringBuilder())
        if (pwdCookie != null) {
            lastSsoKeepAliveAt[account.id] = System.currentTimeMillis()
            MobileSilentReauthHelper.syncCookiesToWebView(pwdCookie)
            return@withContext KeepAlivePingOutcome(
                alive = true,
                updatedCookie = diffCookie(initialCookie, pwdCookie),
                ssoRenewed = true,
                channelNote = "服务密码重登"
            )
        }
        KeepAlivePingOutcome(
            alive = false,
            updatedCookie = null,
            ssoRenewed = false,
            channelNote = if (sawAuthExpiredLoginfo) "SSO/H5会话已过期" else "网络波动",
            authExpired = sawAuthExpiredLoginfo
        )
    }

    private fun extractSavedMobilePassword(account: CarrierAccount): String {
        val raw = account.extraJson.trim()
        if (!raw.startsWith("{")) return ""
        return runCatching {
            JSONObject(raw).optString("mobilePassword", "").trim()
        }.getOrDefault("")
    }

    private suspend fun attemptSavedPasswordRelogin(
        account: CarrierAccount,
        currentCookie: String,
        diagnostics: StringBuilder
    ): String? {
        val savedPwd = extractSavedMobilePassword(account)
        val cleanPhone = resolvePhone(account.phone, currentCookie, account.token)
        if (savedPwd.isBlank() || cleanPhone.length != 11) return null
        val loginRes = CarrierAuthService.loginMobileNative(
            phone = cleanPhone,
            secret = savedPwd,
            isPasswordLogin = true,
            savedServicePassword = savedPwd
        )
        return when (loginRes) {
            is com.iosflow.monitor.model.DirectLoginResult.Success -> {
                diagnostics.appendLine("shop.nativePwdRelogin(true): ok")
                mergeRawCookieStrings(currentCookie, loginRes.cookie)
            }
            is com.iosflow.monitor.model.DirectLoginResult.Failed -> {
                diagnostics.appendLine("shop.nativePwdRelogin(false): ${loginRes.message}")
                null
            }
            else -> null
        }
    }

    private fun mergeRawCookieStrings(baseCookie: String, incomingCookie: String): String {
        val parts = incomingCookie.split(";").map { it.trim() }.filter { it.contains("=") }
        return if (parts.isEmpty()) baseCookie else HttpClientProvider.mergeCookies(baseCookie, parts)
    }

    private data class RenewAttemptOutcome(
        val cookie: String?,
        val bundleJson: String = "",
        val viaWebView: Boolean = false,
        val viaCellularGateway: Boolean = false
    )

    private suspend fun attemptSsoThenSilentWebView(
        account: CarrierAccount,
        currentCookie: String,
        diagnostics: StringBuilder
    ): RenewAttemptOutcome {
        if (currentCookie.contains("cmccssotoken", ignoreCase = true)) {
            val ssoRes = refreshShopSessionViaSso(currentCookie)
            diagnostics.appendLine("shop.sso(${ssoRes.ok}): ${ssoRes.diagnostic}")
            if (ssoRes.ok) {
                MobileSilentReauthHelper.syncCookiesToWebView(ssoRes.cookie)
                return RenewAttemptOutcome(ssoRes.cookie, "", viaWebView = false)
            }
        }
        val silentRes = MobileSilentReauthHelper.silentRenew(account.copy(cookie = currentCookie))
        diagnostics.appendLine("shop.silentWebView(${silentRes.ok}): ${silentRes.diagnostic}")
        if (silentRes.ok) {
            val merged = mergeRawCookieStrings(currentCookie, silentRes.cookie)
            return RenewAttemptOutcome(
                cookie = merged,
                bundleJson = silentRes.capturedBundleJson,
                viaWebView = true,
                viaCellularGateway = silentRes.viaCellularGateway
            )
        }
        val pwdCookie = attemptSavedPasswordRelogin(account, currentCookie, diagnostics)
        if (pwdCookie != null) {
            MobileSilentReauthHelper.syncCookiesToWebView(pwdCookie)
            return RenewAttemptOutcome(pwdCookie, "", viaWebView = false)
        }
        return RenewAttemptOutcome(null, "", viaWebView = false)
    }

    private suspend fun queryInternal(account: CarrierAccount): QueryResult {
        var currentCookie = account.cookie.trim()
        val rawToken = account.token.trim()
        var silentBundleJson = ""
        var phone = resolvePhone(account.phone, currentCookie, rawToken)
        var h5GatewayExpiredError: QueryResult.Error? = null

        // Priority for China Mobile App 12.5.6 direct SMS refreshToken & autoLogin envelope
        if (rawToken.isNotBlank()) {
            CmccAppDirectAuth.tryParseRefreshToken(rawToken)?.let { refreshCtx ->
                return CmccAppDirectAuth.queryViaRefreshToken(account, refreshCtx)
            }
            tryParseCmccAutoLoginEnvelope(rawToken)?.let { envelopeJson ->
                return queryViaCmccAppEnvelope(account, envelopeJson, isNativeCookieOnly = false)
            }
        }
        // Priority for wx.10086.cn/cmcc-service -> h.app.coc.10086.cn H5-App gateway (before native App cookie heuristic)
        if (isCmccH5GatewayAccount(account) && currentCookie.contains("JSESSIONID=")) {
            val h5Result = queryViaCmccH5Gateway(account)
            if (h5Result !is QueryResult.Error || !h5Result.authExpired) {
                return h5Result
            }
            h5GatewayExpiredError = h5Result
            currentCookie = stripH5GatewayDeadCookies(currentCookie)
        }
        val extractedNativeCookie = tryExtractCmccNativeAppCookie(currentCookie)
            ?: tryExtractCmccNativeAppCookie(rawToken)
        if (extractedNativeCookie != null && phone.length == 11 && !currentCookie.contains("jsessionid-cmcc", ignoreCase = true)) {
            val fallbackEnvelope = defaultCmccAppEnvelopeJson(phone)
            return queryViaCmccAppEnvelope(
                account = account.copy(cookie = extractedNativeCookie),
                envelopeJson = fallbackEnvelope,
                isNativeCookieOnly = true
            )
        }

        val diagnostics = StringBuilder()
        var sawAuthFailure = false
        var attemptedSsoRefresh = false
        var usedSsoRenew = false
        var usedWebViewHeal = false
        var usedCellularHeal = false

        if (currentCookie.isBlank() && rawToken.isBlank()) {
            if (h5GatewayExpiredError != null || phone.length == 11) {
                attemptedSsoRefresh = true
                val attempt = attemptSsoThenSilentWebView(account, currentCookie, diagnostics)
                if (attempt.bundleJson.isNotBlank()) silentBundleJson = attempt.bundleJson
                if (!attempt.cookie.isNullOrBlank()) {
                    currentCookie = attempt.cookie
                    when {
                        attempt.viaCellularGateway -> usedCellularHeal = true
                        attempt.viaWebView -> usedWebViewHeal = true
                        else -> usedSsoRenew = true
                    }
                    lastSsoKeepAliveAt[account.id] = System.currentTimeMillis()
                }
            }
            if (currentCookie.isBlank() && silentBundleJson.isBlank()) {
                h5GatewayExpiredError?.let { prevErr ->
                    val combinedDiag = buildString {
                        if (prevErr.rawDiagnostic.isNotBlank()) appendLine(prevErr.rawDiagnostic)
                        append(diagnostics.toString().trim())
                    }.trim()
                    return prevErr.copy(rawDiagnostic = combinedDiag)
                }
                if (account.extraJson.isNotBlank()) {
                    parseCapturedExtraJson(account, account.extraJson, updatedCookie = null)?.let {
                        return QueryResult.Success(it)
                    }
                }
                return QueryResult.Error(
                    message = "未配置移动 Cookie 或 Token，请先使用 App 直连或导入凭证",
                    authExpired = true
                )
            }
        }

        // 0) Proactive 6-minute SSO keep-alive: touch login.10086.cn before idle timeout hits
        if (currentCookie.isNotBlank() && currentCookie.contains("cmccssotoken", ignoreCase = true)) {
            val nowMs = System.currentTimeMillis()
            val lastPing = lastSsoKeepAliveAt[account.id] ?: 0L
            if (nowMs - lastPing >= SSO_KEEP_ALIVE_INTERVAL_MS) {
                val (ssoOk, ssoCookie, ssoDiag) = refreshShopSessionViaSso(currentCookie)
                diagnostics.appendLine("shop.sso.keepalive($ssoOk): $ssoDiag")
                if (ssoOk) {
                    currentCookie = ssoCookie
                    MobileSilentReauthHelper.syncCookiesToWebView(currentCookie)
                    lastSsoKeepAliveAt[account.id] = System.currentTimeMillis()
                    attemptedSsoRefresh = true
                    usedSsoRenew = true
                }
            }
        }

        // 1) Validate shop.10086.cn session via loginfo; renew silently via SSOCheck or offscreen WebView
        var loginfoOutcome: HttpOutcome? = null
        if (currentCookie.isNotBlank()) {
            val url = "$SHOP_LOGINFO_URL?_=${System.currentTimeMillis()}"
            loginfoOutcome = executeMobileGet(
                url = url,
                cookie = currentCookie,
                token = "",
                referer = SHOP_REFERER,
                userAgent = DESKTOP_CHROME_UA
            )
            if (loginfoOutcome.setCookies.isNotEmpty()) {
                currentCookie = HttpClientProvider.mergeCookies(currentCookie, loginfoOutcome.setCookies)
            }
            diagnostics.appendLine("shop.loginfo(${loginfoOutcome.code}): ${loginfoOutcome.body.take(260)}")

            var loginfoJson = loginfoOutcome.jsonOrNull()
            if (isAuthFailure(loginfoOutcome) || loginfoJson?.optString("retCode") == "500003") {
                if (!attemptedSsoRefresh) {
                    attemptedSsoRefresh = true
                    val attempt = attemptSsoThenSilentWebView(account, currentCookie, diagnostics)
                    val renewedCookie = attempt.cookie
                    if (attempt.bundleJson.isNotBlank()) silentBundleJson = attempt.bundleJson
                    if (renewedCookie != null) {
                        when {
                            attempt.viaCellularGateway -> usedCellularHeal = true
                            attempt.viaWebView -> usedWebViewHeal = true
                            else -> usedSsoRenew = true
                        }
                        currentCookie = renewedCookie
                        lastSsoKeepAliveAt[account.id] = System.currentTimeMillis()
                        sawAuthFailure = false
                        loginfoOutcome = executeMobileGet(
                            url = "$SHOP_LOGINFO_URL?_=${System.currentTimeMillis()}",
                            cookie = currentCookie,
                            token = "",
                            referer = SHOP_REFERER,
                            userAgent = DESKTOP_CHROME_UA
                        )
                        if (loginfoOutcome.setCookies.isNotEmpty()) {
                            currentCookie = HttpClientProvider.mergeCookies(currentCookie, loginfoOutcome.setCookies)
                        }
                        loginfoJson = loginfoOutcome.jsonOrNull()
                        diagnostics.appendLine("shop.loginfo.afterRenew(${loginfoOutcome.code}): ${loginfoOutcome.body.take(220)}")
                    } else {
                        sawAuthFailure = true
                    }
                } else {
                    val silentRes = MobileSilentReauthHelper.silentRenew(account.copy(cookie = currentCookie))
                    diagnostics.appendLine("shop.silentWebView.fallback(${silentRes.ok}): ${silentRes.diagnostic}")
                    if (silentRes.capturedBundleJson.isNotBlank()) silentBundleJson = silentRes.capturedBundleJson
                    val resolvedFallbackCookie = if (silentRes.ok) {
                        if (silentRes.viaCellularGateway) usedCellularHeal = true else usedWebViewHeal = true
                        mergeRawCookieStrings(currentCookie, silentRes.cookie)
                    } else {
                        attemptSavedPasswordRelogin(account, currentCookie, diagnostics)?.also {
                            usedSsoRenew = true
                        }
                    }
                    if (resolvedFallbackCookie != null) {
                        currentCookie = resolvedFallbackCookie
                        MobileSilentReauthHelper.syncCookiesToWebView(currentCookie)
                        lastSsoKeepAliveAt[account.id] = System.currentTimeMillis()
                        sawAuthFailure = false
                        loginfoOutcome = executeMobileGet(
                            url = "$SHOP_LOGINFO_URL?_=${System.currentTimeMillis()}",
                            cookie = currentCookie,
                            token = "",
                            referer = SHOP_REFERER,
                            userAgent = DESKTOP_CHROME_UA
                        )
                        if (loginfoOutcome.setCookies.isNotEmpty()) {
                            currentCookie = HttpClientProvider.mergeCookies(currentCookie, loginfoOutcome.setCookies)
                        }
                        loginfoJson = loginfoOutcome.jsonOrNull()
                    } else {
                        sawAuthFailure = true
                    }
                }
            }

            if (!sawAuthFailure && phone.isBlank()) {
                val loginValue = loginfoJson?.optJSONObject("data")?.optString("loginValue", "").orEmpty()
                val foundPhone = PHONE_REGEX.find(loginValue)?.value
                    ?: PHONE_REGEX.find(loginfoOutcome.body)?.value
                if (!foundPhone.isNullOrBlank()) {
                    phone = foundPhone
                }
            }
        }

        // 2) Primary live query: shop.10086.cn/i/v1/fee/planbal/{phone} + cached/live busi/plan + fee/real + point/sum/v2
        var shopPlanBalOutcome: HttpOutcome? = null
        var shopBusiPlanOutcome: HttpOutcome? = null
        if (!sawAuthFailure && phone.isNotBlank() && currentCookie.isNotBlank()) {
            val ts = System.currentTimeMillis()
            shopPlanBalOutcome = executeMobileGet(
                url = "$SHOP_PLAN_BAL_PREFIX$phone?_=$ts",
                cookie = currentCookie,
                token = "",
                referer = SHOP_REFERER,
                userAgent = DESKTOP_CHROME_UA
            )
            if (shopPlanBalOutcome.setCookies.isNotEmpty()) {
                currentCookie = HttpClientProvider.mergeCookies(currentCookie, shopPlanBalOutcome.setCookies)
            }
            diagnostics.appendLine("shop.planbal(${shopPlanBalOutcome.code}): ${shopPlanBalOutcome.body.take(320)}")

            var planBalJson = shopPlanBalOutcome.jsonOrNull()
            if ((isAuthFailure(shopPlanBalOutcome) || planBalJson?.optString("retCode") == "500003") && !attemptedSsoRefresh) {
                attemptedSsoRefresh = true
                val attempt = attemptSsoThenSilentWebView(account, currentCookie, diagnostics)
                val renewedCookie = attempt.cookie
                if (attempt.bundleJson.isNotBlank()) silentBundleJson = attempt.bundleJson
                if (renewedCookie != null) {
                    when {
                        attempt.viaCellularGateway -> usedCellularHeal = true
                        attempt.viaWebView -> usedWebViewHeal = true
                        else -> usedSsoRenew = true
                    }
                    currentCookie = renewedCookie
                    lastSsoKeepAliveAt[account.id] = System.currentTimeMillis()
                    shopPlanBalOutcome = executeMobileGet(
                        url = "$SHOP_PLAN_BAL_PREFIX$phone?_=${System.currentTimeMillis()}",
                        cookie = currentCookie,
                        token = "",
                        referer = SHOP_REFERER,
                        userAgent = DESKTOP_CHROME_UA
                    )
                    if (shopPlanBalOutcome.setCookies.isNotEmpty()) {
                        currentCookie = HttpClientProvider.mergeCookies(currentCookie, shopPlanBalOutcome.setCookies)
                    }
                    planBalJson = shopPlanBalOutcome.jsonOrNull()
                    diagnostics.appendLine("shop.planbal.retry(${shopPlanBalOutcome.code}): ${shopPlanBalOutcome.body.take(320)}")
                }
            }

            if (isAuthFailure(shopPlanBalOutcome) || planBalJson?.optString("retCode") == "500003") {
                val pwdRetryCookie = if (!attemptedSsoRefresh) {
                    null
                } else {
                    attemptSavedPasswordRelogin(account, currentCookie, diagnostics)
                }
                if (pwdRetryCookie != null) {
                    usedSsoRenew = true
                    currentCookie = pwdRetryCookie
                    MobileSilentReauthHelper.syncCookiesToWebView(currentCookie)
                    lastSsoKeepAliveAt[account.id] = System.currentTimeMillis()
                    shopPlanBalOutcome = executeMobileGet(
                        url = "$SHOP_PLAN_BAL_PREFIX$phone?_=${System.currentTimeMillis()}",
                        cookie = currentCookie,
                        token = "",
                        referer = SHOP_REFERER,
                        userAgent = DESKTOP_CHROME_UA
                    )
                    if (shopPlanBalOutcome.setCookies.isNotEmpty()) {
                        currentCookie = HttpClientProvider.mergeCookies(currentCookie, shopPlanBalOutcome.setCookies)
                    }
                    planBalJson = shopPlanBalOutcome.jsonOrNull()
                    diagnostics.appendLine("shop.planbal.pwdRetry(${shopPlanBalOutcome.code}): ${shopPlanBalOutcome.body.take(320)}")
                }
            }

            if (isAuthFailure(shopPlanBalOutcome) || planBalJson?.optString("retCode") == "500003") {
                sawAuthFailure = true
            } else if (planBalJson != null && !isMobileErrorPayload(planBalJson)) {
                val nowMeta = System.currentTimeMillis()
                val assetCfg = MultiCarrierRepository.currentAssetPolicyConfig()
                val metaTtl = resolveMetaCacheTtlMs()
                val cachedMeta = shopMetaCache[account.id]?.takeIf {
                    nowMeta - it.fetchedAt < metaTtl && it.packageName.isNotBlank()
                }
                var busiPackageName: String
                var shopBalanceText: String
                var shopPointsText: String
                if (cachedMeta != null) {
                    busiPackageName = cachedMeta.packageName
                    shopBalanceText = if (assetCfg.queryBalance) cachedMeta.balanceText else "-"
                    shopPointsText = if (assetCfg.queryPoints) cachedMeta.pointsText else "-"
                } else {
                    shopBusiPlanOutcome = executeMobileGet(
                        url = "$SHOP_BUSI_PLAN_PREFIX$phone?_=${System.currentTimeMillis()}",
                        cookie = currentCookie,
                        token = "",
                        referer = SHOP_REFERER,
                        userAgent = DESKTOP_CHROME_UA
                    )
                    if (shopBusiPlanOutcome.setCookies.isNotEmpty()) {
                        currentCookie = HttpClientProvider.mergeCookies(currentCookie, shopBusiPlanOutcome.setCookies)
                    }
                    diagnostics.appendLine("shop.busiplan(${shopBusiPlanOutcome.code}): ${shopBusiPlanOutcome.body.take(240)}")

                    busiPackageName = ""
                    val busiJson = shopBusiPlanOutcome.jsonOrNull()
                    if (busiJson != null && !isMobileErrorPayload(busiJson)) {
                        val decryptedBusi = decryptShopOutParam(busiJson)
                        busiPackageName = when (decryptedBusi) {
                            is JSONObject -> extractShopPackageName(decryptedBusi).ifBlank { extractPackageNameFromJson(decryptedBusi) }
                            else -> extractPackageNameFromJson(busiJson)
                        }
                        if (decryptedBusi != null) {
                            diagnostics.appendLine("shop.busiplan.dec: ${decryptedBusi.toString().take(240)}")
                        }
                    }

                    shopBalanceText = "-"
                    if (assetCfg.queryBalance) {
                        runCatching {
                            val feeOutcome = executeMobileGet(
                                url = "$SHOP_FEE_REAL_PREFIX$phone?_=${System.currentTimeMillis()}",
                                cookie = currentCookie,
                                token = "",
                                referer = SHOP_REFERER,
                                userAgent = DESKTOP_CHROME_UA
                            )
                            if (feeOutcome.setCookies.isNotEmpty()) {
                                currentCookie = HttpClientProvider.mergeCookies(currentCookie, feeOutcome.setCookies)
                            }
                            diagnostics.appendLine("shop.feereal(${feeOutcome.code}): ${feeOutcome.body.take(220)}")
                            val feeJson = feeOutcome.jsonOrNull()
                            if (feeJson != null && !isMobileErrorPayload(feeJson)) {
                                val decFee = decryptShopOutParam(feeJson)
                                diagnostics.appendLine("shop.feereal.dec: ${(decFee ?: feeJson).toString().take(220)}")
                                shopBalanceText = parseShopBalanceText(decFee ?: feeJson)
                            }
                        }
                    }

                    shopPointsText = "-"
                    if (assetCfg.queryPoints) {
                        runCatching {
                            val (pts, ptsCookie) = fetchShopPoints(phone, currentCookie, diagnostics)
                            shopPointsText = pts
                            currentCookie = ptsCookie
                        }
                    }

                    if (busiPackageName.isBlank() || (assetCfg.queryBalance && shopBalanceText == "-")) {
                        runCatching {
                            val (mcPkg, mcBal, mcPts, mcCookie) = fetchShopMergeCust(phone, currentCookie, diagnostics)
                            currentCookie = mcCookie
                            if (busiPackageName.isBlank() && mcPkg.isNotBlank()) busiPackageName = mcPkg
                            if (assetCfg.queryBalance && shopBalanceText == "-" && mcBal != "-") shopBalanceText = mcBal
                            if (assetCfg.queryPoints && shopPointsText == "-" && mcPts != "-") shopPointsText = mcPts
                        }
                    }

                    if (busiPackageName.isNotBlank() || shopBalanceText != "-" || shopPointsText != "-") {
                        shopMetaCache[account.id] = CachedShopMeta(
                            packageName = busiPackageName,
                            balanceText = shopBalanceText,
                            pointsText = shopPointsText,
                            fetchedAt = nowMeta
                        )
                    }
                }

                val decryptedPlanBal = decryptShopOutParam(planBalJson)
                var parsed = if (decryptedPlanBal != null) {
                    diagnostics.appendLine("shop.planbal.dec: ${decryptedPlanBal.toString().take(360)}")
                    parseShopPlanBalJson(decryptedPlanBal, busiPackageName)
                } else {
                    extractMobileFlowFromJson(planBalJson)
                }

                if (!parsed.hasData() && decryptedPlanBal is JSONObject) {
                    parsed = extractMobileFlowFromJson(decryptedPlanBal)
                }
                if (parsed.packageName.isBlank() && busiPackageName.isNotBlank()) {
                    parsed = parsed.copy(packageName = busiPackageName)
                }
                if (shopBalanceText != "-") {
                    parsed = parsed.copy(balanceText = shopBalanceText)
                }
                if (shopPointsText != "-") {
                    parsed = parsed.copy(pointsText = shopPointsText)
                }
                if (parsed.hasData()) {
                    MobileSilentReauthHelper.syncCookiesToWebView(currentCookie)
                    val channelTag = when {
                        usedCellularHeal -> " [蜂窝免密自愈]"
                        usedWebViewHeal -> " [WebView自愈]"
                        usedSsoRenew -> " [SSO续期]"
                        else -> ""
                    }
                    return QueryResult.Success(
                        buildSnapshot(
                            accountId = account.id,
                            parsed = parsed,
                            updatedCookie = diffCookie(account.cookie, currentCookie),
                            rawSummary = "Mobile shop.10086$channelTag (${parsed.items.size}项)"
                        )
                    )
                }
            } else if (planBalJson != null && isMobileAuthExpired(planBalJson)) {
                sawAuthFailure = true
            }
        }

        // 3) clientaccess.10086.cn ONLY when rawToken is present (never expire H5 cookie sessions on clientaccess 401)
        var clientAccessOutcome: HttpOutcome? = null
        if (rawToken.isNotBlank()) {
            val reqBody = JSONObject().apply {
                val inner = JSONObject().apply {
                    if (phone.isNotBlank()) {
                        put("cellNum", phone)
                        put("mobile", phone)
                    }
                }
                put("reqBody", inner)
                if (phone.isNotBlank()) put("cellNum", phone)
            }.toString()

            clientAccessOutcome = executeMobilePostJson(
                url = CLIENT_ACCESS_PLAN_REM_URL,
                jsonBody = reqBody,
                cookie = currentCookie,
                token = rawToken,
                origin = "https://touch.10086.cn",
                referer = "https://touch.10086.cn/i/mobile/service.html"
            )
            if (clientAccessOutcome.setCookies.isNotEmpty()) {
                currentCookie = HttpClientProvider.mergeCookies(currentCookie, clientAccessOutcome.setCookies)
            }
            diagnostics.appendLine("clientaccess(${clientAccessOutcome.code}): ${clientAccessOutcome.body.take(350)}")

            if (isAuthFailure(clientAccessOutcome)) {
                if (currentCookie.isBlank() || account.authMode == AuthMode.PHONE_TOKEN) {
                    sawAuthFailure = true
                }
            } else {
                val json = clientAccessOutcome.jsonOrNull()
                if (json != null && !isMobileErrorPayload(json)) {
                    val parsed = extractMobileFlowFromJson(json)
                    if (parsed.hasData()) {
                        return QueryResult.Success(
                            buildSnapshot(
                                accountId = account.id,
                                parsed = parsed,
                                updatedCookie = diffCookie(account.cookie, currentCookie),
                                rawSummary = "Mobile clientaccess (${parsed.items.size}项)"
                            )
                        )
                    }
                } else if (json != null && isMobileAuthExpired(json)) {
                    if (currentCookie.isBlank() || account.authMode == AuthMode.PHONE_TOKEN) {
                        sawAuthFailure = true
                    }
                }
            }
        }

        // 4) Fall back ONLY to freshly captured silent WebView XHR bundle (never stale login-time extraJson)
        val updatedCookieBeforeExtra = diffCookie(account.cookie, currentCookie)
        if (silentBundleJson.isNotBlank()) {
            parseCapturedExtraJson(account, silentBundleJson, updatedCookieBeforeExtra)?.let {
                return QueryResult.Success(it)
            }
        }

        // 5) Secondary fallback: touch.10086.cn & 2026 wx.10086.cn uniApi (72h uuid -> d.sid self-heal)
        var touchOutcome: HttpOutcome? = null
        if (phone.isNotBlank()) {
            val url = "$TOUCH_PLAN_REM_PREFIX$phone?time=${System.currentTimeMillis()}"
            touchOutcome = executeMobileGet(url, currentCookie, rawToken, "https://touch.10086.cn/i/mobile/service.html")
            val isHtml404 = touchOutcome.body.trimStart().startsWith("<")
            if (isHtml404) {
                diagnostics.appendLine("touch.planrem(${touchOutcome.code}): html_404_skipped")
            } else {
                diagnostics.appendLine("touch.planrem(${touchOutcome.code}): ${touchOutcome.body.take(350)}")
                if (isAuthFailure(touchOutcome)) {
                    sawAuthFailure = true
                } else {
                    val json = touchOutcome.jsonOrNull()
                    if (json != null && !isMobileErrorPayload(json)) {
                        val parsed = extractMobileFlowFromJson(json)
                        if (parsed.hasData()) {
                            val mergedTouchCookie = if (touchOutcome.setCookies.isNotEmpty()) {
                                HttpClientProvider.mergeCookies(currentCookie, touchOutcome.setCookies)
                            } else {
                                currentCookie
                            }
                            return QueryResult.Success(
                                buildSnapshot(
                                    accountId = account.id,
                                    parsed = parsed,
                                    updatedCookie = diffCookie(account.cookie, mergedTouchCookie),
                                    rawSummary = "Mobile touch.10086.cn (${parsed.items.size}项)"
                                )
                            )
                        }
                    } else if (json != null && isMobileAuthExpired(json)) {
                        sawAuthFailure = true
                    }
                }
            }
        }

        val wxResult = queryWxUniApiFallback(phone, currentCookie, diagnostics)
        if (wxResult.updatedCookie.isNotBlank()) {
            currentCookie = wxResult.updatedCookie
        }
        if (wxResult.parsed != null && wxResult.parsed.hasData()) {
            MobileSilentReauthHelper.syncCookiesToWebView(currentCookie)
            return QueryResult.Success(
                buildSnapshot(
                    accountId = account.id,
                    parsed = wxResult.parsed,
                    updatedCookie = diffCookie(account.cookie, currentCookie),
                    rawSummary = "Mobile wx.10086 [微厅72h] (${wxResult.parsed.items.size}项)"
                )
            )
        }
        if (!wxResult.maintenanceMsg.isNullOrBlank()) {
            return QueryResult.Error(
                message = wxResult.maintenanceMsg,
                authExpired = false,
                rawDiagnostic = diagnostics.toString().trim()
            )
        }
        if (wxResult.authExpired) {
            sawAuthFailure = true
        }

        if (sawAuthFailure) {
            val expiredHint = if (extractSavedMobilePassword(account).isNotBlank()) {
                "移动 H5 会话到期且服务密码免短信重登被官方拦截，请改用「App长效凭证(autoLogin)」"
            } else {
                "移动 H5 网页凭证已满2小时上限，请在编辑账号中配置「App长效凭证」或「服务密码」"
            }
            return QueryResult.Error(
                message = expiredHint,
                authExpired = true,
                rawDiagnostic = diagnostics.toString().trim()
            )
        }

        val serverMsg = extractMobileErrorMsg(
            shopPlanBalOutcome?.jsonOrNull(),
            loginfoOutcome?.jsonOrNull(),
            clientAccessOutcome?.jsonOrNull(),
            touchOutcome?.jsonOrNull()
        )
        return QueryResult.Error(
            message = serverMsg
                ?: if (phone.isBlank()) {
                    "未能从 Cookie 识别移动手机号且接口需要动态签名，请在账号中填写手机号或使用验证码/密码直连"
                } else {
                    "移动接口返回签名校验或非预期响应，请点击立即刷新或重新获取验证码登录"
                },
            authExpired = false,
            rawDiagnostic = diagnostics.toString().trim()
        )
    }

    private fun parseCapturedExtraJson(
        account: CarrierAccount,
        rawExtra: String,
        updatedCookie: String?
    ): FlowSnapshot? {
        val trimmed = rawExtra.trim()
        if (trimmed.isEmpty()) return null

        val root = when {
            trimmed.startsWith("{") -> runCatching { JSONObject(trimmed) }.getOrNull()
            trimmed.startsWith("[") -> runCatching { JSONObject().put("planRemain", JSONArray(trimmed)) }.getOrNull()
            else -> null
        } ?: return null

        if (root.optBoolean("__bundle__", false)) {
            val busiRaw = root.optString("busiplan", "").trim()
            val feeRaw = root.optString("feereal", "").trim()
            val pointRaw = root.optString("pointsum", "").trim()
            val planRaw = root.optString("planbal", "").trim().ifBlank { root.optString("other", "").trim() }

            var packageNameHint = ""
            if (busiRaw.startsWith("{")) {
                runCatching { JSONObject(busiRaw) }.getOrNull()?.let { busiJson ->
                    val dec = decryptShopOutParam(busiJson)
                    packageNameHint = when (dec) {
                        is JSONObject -> extractShopPackageName(dec).ifBlank { extractPackageNameFromJson(dec) }
                        else -> extractPackageNameFromJson(busiJson)
                    }
                }
            }
            var balanceText = "-"
            if (feeRaw.startsWith("{")) {
                runCatching { JSONObject(feeRaw) }.getOrNull()?.let { feeJson ->
                    val dec = decryptShopOutParam(feeJson)
                    balanceText = parseShopBalanceText(dec ?: feeJson)
                }
            }
            var pointsText = "-"
            if (pointRaw.startsWith("{")) {
                runCatching { JSONObject(pointRaw) }.getOrNull()?.let { ptJson ->
                    val dec = decryptShopOutParam(ptJson)
                    pointsText = parseShopPointsText(dec ?: ptJson)
                }
            }

            if (planRaw.isBlank()) return null
            val planRoot = when {
                planRaw.startsWith("{") -> runCatching { JSONObject(planRaw) }.getOrNull()
                planRaw.startsWith("[") -> runCatching { JSONObject().put("planRemain", JSONArray(planRaw)) }.getOrNull()
                else -> null
            } ?: return null
            val decryptedPlan = decryptShopOutParam(planRoot)
            var parsed = if (decryptedPlan != null) {
                parseShopPlanBalJson(decryptedPlan, packageNameHint)
            } else {
                extractMobileFlowFromJson(planRoot)
            }
            if (!parsed.hasData() && decryptedPlan is JSONObject) {
                parsed = extractMobileFlowFromJson(decryptedPlan)
            }
            if (parsed.packageName.isBlank() && packageNameHint.isNotBlank()) {
                parsed = parsed.copy(packageName = packageNameHint)
            }
            if (balanceText != "-") parsed = parsed.copy(balanceText = balanceText)
            if (pointsText != "-") parsed = parsed.copy(pointsText = pointsText)
            if (!parsed.hasData()) return null
            return buildSnapshot(
                accountId = account.id,
                parsed = parsed,
                updatedCookie = updatedCookie,
                rawSummary = "Mobile XHR缓存 (${parsed.items.size}项)"
            )
        }

        val decrypted = decryptShopOutParam(root)
        var parsed = if (decrypted != null) {
            parseShopPlanBalJson(decrypted, packageNameHint = "")
        } else {
            extractMobileFlowFromJson(root)
        }
        if (!parsed.hasData() && decrypted is JSONObject) {
            parsed = extractMobileFlowFromJson(decrypted)
        }
        if (!parsed.hasData()) return null

        return buildSnapshot(
            accountId = account.id,
            parsed = parsed,
            updatedCookie = updatedCookie,
            rawSummary = "Mobile XHR缓存 (${parsed.items.size}项)"
        )
    }

    private fun warmWxNewHomeCookie(cookie: String): String {
        var working = cookie
        runCatching {
            val req = Request.Builder()
                .url(WX_NEW_HOME_URL)
                .get()
                .header("User-Agent", DESKTOP_CHROME_UA)
                .header("Accept", "text/html,application/xhtml+xml,*/*")
                .header("Referer", WX_NEW_HOME_URL)
                .applyAuthHeaders(working, "")
                .build()
            HttpClientProvider.client.newCall(req).execute().use { resp ->
                if (resp.headers("Set-Cookie").isNotEmpty()) {
                    working = HttpClientProvider.mergeCookies(working, resp.headers("Set-Cookie"))
                }
            }
        }
        return working
    }

    private fun followWxSsoCheck(cookie: String): String {
        var working = cookie
        var nextUrl: HttpUrl? = WX_SSO_CHECK_URL.toHttpUrlOrNull() ?: return working
        runCatching {
            for (hop in 0 until 6) {
                val url = nextUrl ?: break
                val req = Request.Builder()
                    .url(url)
                    .get()
                    .header("User-Agent", DESKTOP_CHROME_UA)
                    .header("Accept", "text/html,application/xhtml+xml,*/*")
                    .header("Referer", WX_NEW_HOME_URL)
                    .applyAuthHeaders(working, "")
                    .build()
                noRedirectClient.newCall(req).execute().use { resp ->
                    val setCookies = resp.headers("Set-Cookie")
                    if (setCookies.isNotEmpty()) {
                        working = HttpClientProvider.mergeCookies(working, setCookies)
                    }
                    if (resp.code in listOf(301, 302, 303, 307, 308)) {
                        val loc = resp.header("Location").orEmpty()
                        if (loc.isBlank() || loc.contains("artifact=-1") || loc.contains("login.10086.cn/login", ignoreCase = true)) {
                            return working
                        }
                        nextUrl = resp.request.url.resolve(loc)
                    } else {
                        nextUrl = null
                    }
                }
            }
        }
        return working
    }

    private data class WxQueryOutcome(
        val parsed: ParsedMobileData?,
        val updatedCookie: String,
        val authExpired: Boolean,
        val maintenanceMsg: String?
    )

    internal fun generateWxUniFingerprint(ua: String, screenW: Int = 1920, screenH: Int = 1080): String {
        val tsHex = java.lang.Long.toHexString(System.currentTimeMillis())
        val rand7 = StringBuilder().apply {
            repeat(7) { append(cmccAppRandom.nextInt(10)) }
        }.toString()
        val buf = ArrayList<Int>(4)
        var a = 0L
        for (ch in ua) {
            val t = ch.code and 0xFF
            buf.add(0, t)
            if (buf.size >= 4) {
                var n = 0L
                for (i in 0 until 4) {
                    n = n or ((buf[i].toLong() and 0xFFL) shl (8 * i))
                }
                a = a xor n
                buf.clear()
            }
        }
        if (buf.isNotEmpty()) {
            var n = 0L
            for (i in buf.indices) {
                n = n or ((buf[i].toLong() and 0xFFL) shl (8 * i))
            }
            a = a xor n
        }
        val uaHashHex = java.lang.Long.toHexString(a and 0xFFFFFFFFL)
        val screenHex = java.lang.Long.toHexString((screenW.toLong() * screenH.toLong()).coerceAtLeast(1L))
        val rand15 = StringBuilder(15).apply {
            repeat(15) { append(cmccAppRandom.nextInt(10)) }
        }.toString()
        return "$tsHex-$rand7-$uaHashHex-$screenHex-$rand15"
    }

    internal fun decryptWxPayload(raw: String): String {
        if (raw.isBlank()) return raw
        val stripped = raw.replace(Regex("\\s+"), "")
        val candidates = ArrayList<ByteArray>(2)
        if (stripped.length >= 32 && stripped.length % 2 == 0 && stripped.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            runCatching {
                ByteArray(stripped.length / 2) { idx ->
                    stripped.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
                }
            }.getOrNull()?.let { candidates += it }
        }
        if (stripped.length >= 16 && stripped.all { it.isLetterOrDigit() || it in "+/=_-" }) {
            runCatching {
                var normalized = stripped.replace('-', '+').replace('_', '/')
                val rem = normalized.length % 4
                if (rem != 0) normalized += "=".repeat(4 - rem)
                java.util.Base64.getDecoder().decode(normalized)
            }.getOrNull()?.let { candidates += it }
        }
        val keySpec = SecretKeySpec(WX_AES_KEY.toByteArray(Charsets.UTF_8), "AES")
        val ivSpec = IvParameterSpec(WX_AES_IV.toByteArray(Charsets.UTF_8))
        for (bytes in candidates) {
            if (bytes.isEmpty() || bytes.size % 16 != 0) continue
            val decrypted = runCatching {
                val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                cipher.init(Cipher.DECRYPT_MODE, keySpec, ivSpec)
                String(cipher.doFinal(bytes), Charsets.UTF_8)
            }.getOrNull()
            if (!decrypted.isNullOrBlank()) return decrypted
        }
        return raw
    }

    private fun queryWxUniApiFallback(
        phone: String,
        initialCookie: String,
        diagnostics: StringBuilder
    ): WxQueryOutcome {
        var workingCookie = initialCookie
        if (!workingCookie.contains("uuid=", ignoreCase = true) && workingCookie.contains("cmccssotoken", ignoreCase = true)) {
            workingCookie = followWxSsoCheck(workingCookie)
        }
        var csrfToken = ""
        runCatching {
            val req = Request.Builder()
                .url(WX_NEW_HOME_URL)
                .get()
                .header("User-Agent", DESKTOP_CHROME_UA)
                .header("Accept", "text/html,application/xhtml+xml,*/*")
                .header("Referer", WX_NEW_HOME_URL)
                .applyAuthHeaders(workingCookie, "")
                .build()
            HttpClientProvider.client.newCall(req).execute().use { resp ->
                if (resp.headers("Set-Cookie").isNotEmpty()) {
                    workingCookie = HttpClientProvider.mergeCookies(workingCookie, resp.headers("Set-Cookie"))
                }
                val html = resp.body?.string().orEmpty()
                csrfToken = Regex("\"csrf\"\\s*:\\s*\"([^\"]+)\"").find(html)?.groupValues?.getOrNull(1).orEmpty()
            }
        }

        val uniHeaders = LinkedHashMap<String, String>().apply {
            if (csrfToken.isNotBlank()) put("csrf-token", csrfToken)
            put(WX_FP_HEADER, generateWxUniFingerprint(DESKTOP_CHROME_UA))
            put("Lrsbhbg8", WX_LRSBHBG8_VALUE)
        }

        fun isMaintenanceHtml(text: String): Boolean {
            return text.contains("系统升级") || text.contains("升级维护") || text.contains("系统维护中")
        }

        fun execWx(url: String, method: String = "GET", jsonBody: String? = null, useUniHeaders: Boolean = false): Triple<Int, JSONObject?, String?> {
            val ts = System.currentTimeMillis()
            val fullUrl = if (url.contains("?")) "$url&t=$ts" else "$url?t=$ts"
            val builder = Request.Builder()
                .url(fullUrl)
                .header("User-Agent", DESKTOP_CHROME_UA)
                .header("Accept", "application/json, text/plain, */*")
                .header("Origin", "https://wx.10086.cn")
                .header("Referer", WX_NEW_HOME_URL)
                .header("X-Requested-With", "XMLHttpRequest")
                .applyAuthHeaders(workingCookie, "")
            if (useUniHeaders) {
                uniHeaders.forEach { (k, v) -> builder.header(k, v) }
            }
            if (method == "POST") {
                builder.post((jsonBody ?: "{}").toRequestBody(JSON_MEDIA_TYPE))
            } else {
                builder.get()
            }
            return try {
                noRedirectClient.newCall(builder.build()).execute().use { resp ->
                    if (resp.headers("Set-Cookie").isNotEmpty()) {
                        workingCookie = HttpClientProvider.mergeCookies(workingCookie, resp.headers("Set-Cookie"))
                    }
                    val body = resp.body?.string().orEmpty()
                    if (isMaintenanceHtml(body)) {
                        return Triple(resp.code, null, "移动网厅系统升级维护中，请稍后自动恢复")
                    }
                    if (resp.code in listOf(401, 403) || resp.code in 300..399) {
                        return Triple(resp.code, null, null)
                    }
                    val decText = decryptWxPayload(body).trim()
                    val json = runCatching { JSONObject(decText) }.getOrNull()
                    Triple(resp.code, json, null)
                }
            } catch (_: Exception) {
                Triple(0, null, null)
            }
        }

        var planName = ""
        var balanceText = "-"
        var pointsText = "-"
        var voiceMins = -1.0
        val items = mutableListOf<SubPackageItem>()
        var sawAuth = false
        var summaryUsed = -1.0
        var summaryRemain = -1.0
        var summaryTotal = -1.0

        val (planCode, planJson, planMaint) = execWx(WX_MAIN_PLAN_URL)
        if (!planMaint.isNullOrBlank()) return WxQueryOutcome(null, workingCookie, false, planMaint)
        diagnostics.appendLine("wx.plan($planCode): ${planJson?.toString()?.take(180)}")
        if (planCode in listOf(401, 403) || planCode in 300..399) sawAuth = true
        planJson?.optJSONObject("object")?.optJSONObject("resultData")?.let { rd ->
            planName = optText(rd, "curPlanName", "mainProdName").ifBlank { planName }
        }

        val (feeCode, feeJson, feeMaint) = execWx(WX_FARE_BALANCE_URL)
        if (!feeMaint.isNullOrBlank()) return WxQueryOutcome(null, workingCookie, false, feeMaint)
        diagnostics.appendLine("wx.fee($feeCode): ${feeJson?.toString()?.take(180)}")
        if (feeCode in listOf(401, 403) || feeCode in 300..399) sawAuth = true
        feeJson?.optJSONObject("data")?.optJSONObject("realFeeQryRsp")?.let { rsp ->
            val rawBal = optText(rsp, "curFeeTotal", "curFee").toDoubleOrNull()
            if (rawBal != null) balanceText = "${String.format(Locale.US, "%.2f", rawBal)}元"
        }

        val (marginCode, marginJson, marginMaint) = execWx(
            url = WX_NEW_MARGIN_URL,
            method = "POST",
            jsonBody = "{\"operation\":\"getCustomerKeyMessage\"}",
            useUniHeaders = true
        )
        if (!marginMaint.isNullOrBlank()) return WxQueryOutcome(null, workingCookie, false, marginMaint)
        diagnostics.appendLine("wx.margin($marginCode): ${marginJson?.toString()?.take(240)}")
        if (marginCode in listOf(401, 403) || marginCode in 300..399) sawAuth = true
        marginJson?.optJSONObject("data")?.optJSONObject("resultData")?.let { rd ->
            fun scaleWxToMb(raw: Any?, unit: String): Double {
                val num = raw?.toString()?.toDoubleOrNull() ?: return -1.0
                return when (unit.trim()) {
                    "02" -> num / 1024.0
                    "03" -> num
                    else -> num * 1024.0 // wx uniApi "04" = GB
                }
            }
            val flowInfo = rd.optJSONObject("planRemainFlowInfo") ?: rd.optJSONObject("planRemianFlowInfo")
            if (flowInfo != null) {
                fun readBlock(key: String, category: BucketCategory, defaultTitle: String) {
                    val obj = flowInfo.optJSONObject(key) ?: return
                    val unit = optText(obj, "unit").ifBlank { "04" }
                    val usedMb = scaleWxToMb(obj.opt("usedNum"), unit).coerceAtLeast(0.0)
                    val totalMb = scaleWxToMb(obj.opt("sumNum"), unit).coerceAtLeast(0.0)
                    val remainMb = scaleWxToMb(obj.opt("remainNum"), unit).coerceAtLeast(0.0)
                    if (usedMb > 0.0 || totalMb > 0.0 || remainMb > 0.0) {
                        val effectiveTotal = if (totalMb > 0.0) totalMb else usedMb + remainMb
                        items += SubPackageItem(
                            title = defaultTitle,
                            category = category,
                            usedMb = round2(usedMb),
                            remainMb = round2(remainMb),
                            totalMb = round2(effectiveTotal)
                        )
                    }
                }
                readBlock("planRemain", BucketCategory.DOMESTIC, "国内通用流量")
                if (items.none { it.category == BucketCategory.DOMESTIC }) {
                    readBlock("planRemian", BucketCategory.DOMESTIC, "国内通用流量")
                }
                readBlock("directionalFlowInfo", BucketCategory.DIRECT, "国内定向免流")
                readBlock("otherRemian", BucketCategory.PROVINCE, "省内/其他流量")
                flowInfo.optJSONObject("totalInfo")?.let { tot ->
                    val unit = optText(tot, "unit").ifBlank { "04" }
                    summaryUsed = scaleWxToMb(tot.opt("usedNum"), unit)
                    summaryTotal = scaleWxToMb(tot.opt("sumNum"), unit)
                    summaryRemain = scaleWxToMb(tot.opt("remainNum"), unit)
                }
            }
            val voiceInfo = rd.optJSONObject("planRemainVoiceInfo") ?: rd.optJSONObject("planRemianVoiceInfo")
            val vPlan = voiceInfo?.optJSONObject("planRemain") ?: voiceInfo?.optJSONObject("planRemian")
            val vRem = vPlan?.opt("remainNum")?.toString()?.toDoubleOrNull()
            if (vRem != null) {
                voiceMins = vRem
            }
        }

        val (scoreCode, scoreJson, _) = execWx(WX_SCORE_URL)
        diagnostics.appendLine("wx.score($scoreCode): ${scoreJson?.toString()?.take(140)}")
        scoreJson?.optJSONObject("qryInfoRsp")?.let { rsp ->
            val pts = optText(rsp, "pointValue")
            if (pts.isNotBlank()) pointsText = parseShopPointsText(rsp)
        }

        val parsed = ParsedMobileData(
            packageName = planName,
            items = items,
            summaryUsedMb = summaryUsed,
            summaryRemainMb = summaryRemain,
            summaryTotalMb = summaryTotal,
            voiceRemainMinutes = voiceMins,
            balanceText = balanceText,
            pointsText = pointsText
        )
        return WxQueryOutcome(
            parsed = if (parsed.hasData()) parsed else null,
            updatedCookie = workingCookie,
            authExpired = !parsed.hasData() && sawAuth,
            maintenanceMsg = null
        )
    }

    private data class SsoRefreshOutcome(
        val ok: Boolean,
        val cookie: String,
        val diagnostic: String
    )

    private fun refreshShopSessionViaSso(cookie: String): SsoRefreshOutcome {
        var workingCookie = cookie
        var nextUrl: HttpUrl? = SHOP_SSO_CHECK_URL.toHttpUrlOrNull() ?: return SsoRefreshOutcome(false, workingCookie, "invalid url")
        val hops = mutableListOf<String>()

        try {
            for (step in 0 until 6) {
                val url = nextUrl ?: break
                val req = Request.Builder()
                    .url(url)
                    .get()
                    .header("User-Agent", DESKTOP_CHROME_UA)
                    .header("Accept", "text/html,application/xhtml+xml,application/json,*/*")
                    .header("Referer", SHOP_REFERER)
                    .applyAuthHeaders(workingCookie, "")
                    .build()

                noRedirectClient.newCall(req).execute().use { resp ->
                    val setCookies = resp.headers("Set-Cookie")
                    if (setCookies.isNotEmpty()) {
                        workingCookie = HttpClientProvider.mergeCookies(workingCookie, setCookies)
                    }
                    hops += "${url.host}${url.encodedPath}:${resp.code}"
                    if (resp.code in listOf(301, 302, 303, 307, 308)) {
                        val loc = resp.header("Location").orEmpty()
                        if (loc.isBlank() || loc.contains("artifact=-1") || loc.contains("ssoFail", ignoreCase = true) ||
                            loc.contains("login.10086.cn/login", ignoreCase = true)
                        ) {
                            return SsoRefreshOutcome(false, workingCookie, hops.joinToString(" -> ") + " [terminated:$loc]")
                        }
                        nextUrl = resp.request.url.resolve(loc)
                    } else {
                        nextUrl = null
                    }
                }
                if (nextUrl == null) break
            }

            val verify = executeMobileGet(
                url = "$SHOP_LOGINFO_URL?_=${System.currentTimeMillis()}",
                cookie = workingCookie,
                token = "",
                referer = SHOP_REFERER,
                userAgent = DESKTOP_CHROME_UA
            )
            if (verify.setCookies.isNotEmpty()) {
                workingCookie = HttpClientProvider.mergeCookies(workingCookie, verify.setCookies)
            }
            val retCode = verify.jsonOrNull()?.optString("retCode", "").orEmpty()
            return SsoRefreshOutcome(retCode == "000000", workingCookie, "${hops.joinToString(" -> ")} | verify=$retCode")
        } catch (e: Exception) {
            return SsoRefreshOutcome(false, workingCookie, "${hops.joinToString(" -> ")} | err=${e.message}")
        }
    }

    private data class MergeCustOutcome(
        val packageName: String,
        val balanceText: String,
        val pointsText: String,
        val updatedCookie: String
    )

    private fun fetchShopPoints(phone: String, cookie: String, diagnostics: StringBuilder): Pair<String, String> {
        var workingCookie = cookie
        val urls = listOf(
            "$SHOP_POINT_V2_PREFIX$phone?_=${System.currentTimeMillis()}",
            "$SHOP_POINT_V1_PREFIX$phone?_=${System.currentTimeMillis()}"
        )
        for ((idx, url) in urls.withIndex()) {
            val out = executeMobileGet(url, workingCookie, "", SHOP_REFERER, DESKTOP_CHROME_UA)
            if (out.setCookies.isNotEmpty()) {
                workingCookie = HttpClientProvider.mergeCookies(workingCookie, out.setCookies)
            }
            diagnostics.appendLine("shop.point.v${if (idx == 0) 2 else 1}(${out.code}): ${out.body.take(180)}")
            val json = out.jsonOrNull()
            if (json != null && !isMobileErrorPayload(json)) {
                val dec = decryptShopOutParam(json)
                diagnostics.appendLine("shop.point.dec: ${(dec ?: json).toString().take(180)}")
                val pts = parseShopPointsText(dec ?: json)
                if (pts != "-") return pts to workingCookie
            }
        }
        return "-" to workingCookie
    }

    private fun fetchShopMergeCust(phone: String, cookie: String, diagnostics: StringBuilder): MergeCustOutcome {
        var workingCookie = cookie
        val out = executeMobileGet(
            "$SHOP_MERGE_CUST_PREFIX$phone?_=${System.currentTimeMillis()}",
            workingCookie,
            "",
            SHOP_REFERER,
            DESKTOP_CHROME_UA
        )
        if (out.setCookies.isNotEmpty()) {
            workingCookie = HttpClientProvider.mergeCookies(workingCookie, out.setCookies)
        }
        diagnostics.appendLine("shop.mergecust(${out.code}): ${out.body.take(220)}")
        val json = out.jsonOrNull() ?: return MergeCustOutcome("", "-", "-", workingCookie)
        if (isMobileErrorPayload(json)) return MergeCustOutcome("", "-", "-", workingCookie)
        val dec = decryptShopOutParam(json)
        val node = dec ?: json
        diagnostics.appendLine("shop.mergecust.dec: ${node.toString().take(240)}")
        val pkg = when (node) {
            is JSONObject -> extractShopPackageName(node).ifBlank { extractPackageNameFromJson(node) }
            else -> ""
        }
        return MergeCustOutcome(
            packageName = pkg,
            balanceText = parseShopBalanceText(node),
            pointsText = parseShopPointsText(node),
            updatedCookie = workingCookie
        )
    }

    private fun parseShopBalanceText(node: Any?): String {
        if (node == null) return "-"
        val objs = mutableListOf<JSONObject>()
        collectObjects(node, objs, maxDepth = 5)
        val rawFee = objs.firstNotNullOfOrNull { obj ->
            optText(obj, "realBalanceFee", "curFee", "curFeeTotal", "availBalance", "remainFee", "balance", "leftFee", "realFee")
                .takeIf { it.isNotBlank() && it != "--" && !it.equals("null", ignoreCase = true) }
        }.orEmpty()
        val cleanFee = rawFee.replace("元", "").trim()
        val feeNum = cleanFee.toDoubleOrNull()
        return when {
            feeNum != null -> "${String.format(Locale.US, "%.2f", feeNum)}元"
            cleanFee.isNotBlank() && Regex("\\d").containsMatchIn(cleanFee) -> "${cleanFee}元"
            else -> "-"
        }
    }

    internal fun parseShopBalanceTextInternal(node: Any?): String = parseShopBalanceText(node)

    internal fun parseCmccUserPlanNameInternal(rspBody: JSONObject): String = parseCmccUserPlanName(rspBody)

    internal fun parseShopPointsTextInternal(node: Any?): String = parseShopPointsText(node)

    internal fun extractUserPlanFallbackInternal(uBody: JSONObject): String {
        val userInfo = uBody.optJSONObject("userInfo") ?: uBody
        return extractShopPackageName(userInfo).ifBlank { extractPackageNameFromJson(userInfo) }
    }

    internal fun parseCmccBalanceTextForTest(rspBody: JSONObject): String = parseShopBalanceText(rspBody)

    private fun parseCmccUserPlanName(rspBody: JSONObject): String {
        val infos = rspBody.optJSONArray("planQryInfos")
        if (infos != null && infos.length() > 0) {
            var firstNonBlank = ""
            for (i in 0 until infos.length()) {
                val info = infos.optJSONObject(i) ?: continue
                val name = optText(info, "curPlanName", "mainProdName", "mainPlanName", "planName")
                    .takeIf { it.isNotBlank() && it != "----" && !it.contains("未获取到") }
                    .orEmpty()
                if (name.isBlank()) continue
                if (firstNonBlank.isBlank()) firstNonBlank = name
                if (optText(info, "type") == "0") return name
            }
            if (firstNonBlank.isNotBlank()) return firstNonBlank
        }
        rspBody.optJSONObject("planQryInfo")?.let { info ->
            val name = optText(info, "curPlanName", "mainProdName", "mainPlanName", "planName")
                .takeIf { it.isNotBlank() && it != "----" && !it.contains("未获取到") }
                .orEmpty()
            if (name.isNotBlank()) return name
        }
        return optText(rspBody, "curPlanName", "mainProdName", "mainPlanName")
            .takeIf { it.isNotBlank() && it != "----" && !it.contains("未获取到") }
            .orEmpty()
    }

    internal fun parseCmccUserPlanNameForTest(rspBody: JSONObject): String = parseCmccUserPlanName(rspBody)

    private fun parseShopPointsText(node: Any?): String {
        if (node == null) return "-"
        val objs = mutableListOf<JSONObject>()
        collectObjects(node, objs, maxDepth = 5)
        val rawPts = objs.firstNotNullOfOrNull { obj ->
            optText(obj, "pointValue", "totalPoint", "validPoint", "curPoint", "sumPoint", "availPoint", "point", "score")
                .takeIf { it.isNotBlank() && it != "--" && !it.equals("null", ignoreCase = true) }
        }.orEmpty()
        val clean = rawPts.replace("分", "").replace("积分", "").trim()
        val num = clean.toDoubleOrNull()
        return when {
            num != null -> if (num % 1.0 == 0.0) num.toLong().toString() else String.format(Locale.US, "%.1f", num)
            clean.isNotBlank() && Regex("\\d").containsMatchIn(clean) -> clean
            else -> "-"
        }
    }

    // region HTTP helpers

    private data class HttpOutcome(
        val code: Int,
        val body: String,
        val finalUrl: String,
        val setCookies: List<String>
    ) {
        fun jsonOrNull(): JSONObject? {
            val t = body.trim()
            if (!t.startsWith("{") && !t.startsWith("[")) return null
            return runCatching {
                if (t.startsWith("[")) JSONObject().put("planRemain", JSONArray(t)) else JSONObject(t)
            }.getOrNull()
        }
    }

    private fun executeMobileGet(
        url: String,
        cookie: String,
        token: String,
        referer: String,
        userAgent: String = MOBILE_UA
    ): HttpOutcome {
        val builder = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", userAgent)
            .header("Accept", "application/json, text/plain, */*")
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Referer", referer)
            .applyAuthHeaders(cookie, token)
        return executeCall(builder.build())
    }

    private fun executeMobilePostJson(
        url: String,
        jsonBody: String,
        cookie: String,
        token: String,
        origin: String,
        referer: String
    ): HttpOutcome {
        val builder = Request.Builder()
            .url(url)
            .post(jsonBody.toRequestBody(JSON_MEDIA_TYPE))
            .header("User-Agent", MOBILE_UA)
            .header("Content-Type", "application/json; charset=UTF-8")
            .header("Accept", "application/json, text/plain, */*")
            .header("Origin", origin)
            .header("Referer", referer)
            .header("X-Requested-With", "XMLHttpRequest")
            .applyAuthHeaders(cookie, token)
        return executeCall(builder.build())
    }

    private fun Request.Builder.applyAuthHeaders(cookie: String, token: String): Request.Builder {
        if (cookie.isNotBlank()) header("Cookie", cookie)
        if (token.isNotBlank()) {
            val cleanToken = parseTokenString(token)
            if (cleanToken.isNotBlank()) {
                header("x-token", cleanToken)
                header("token", cleanToken)
                val bearer = if (cleanToken.startsWith("Bearer ", ignoreCase = true)) cleanToken else "Bearer $cleanToken"
                header("Authorization", bearer)
            }
        }
        return this
    }

    private fun executeCall(request: Request): HttpOutcome {
        HttpClientProvider.client.newCall(request).execute().use { resp ->
            return HttpOutcome(
                code = resp.code,
                body = resp.body?.string().orEmpty(),
                finalUrl = resp.request.url.toString(),
                setCookies = resp.headers("Set-Cookie")
            )
        }
    }

    // endregion

    // region Phone / Token / Auth helpers

    private fun resolvePhone(accountPhone: String, cookie: String, token: String): String {
        val direct = accountPhone.trim()
        if (PHONE_REGEX.matches(direct)) return direct

        val cookieKeys = listOf("mobile", "phone", "uid", "loginName", "userMobile", "J_CMCC_PHONE", "CmProvid_phone")
        for (k in cookieKeys) {
            val v = HttpClientProvider.extractCookieValue(cookie, k)
            if (!v.isNullOrBlank()) {
                PHONE_REGEX.find(v)?.value?.let { return it }
            }
        }
        PHONE_REGEX.find(cookie)?.value?.let { return it }
        PHONE_REGEX.find(token)?.value?.let { return it }
        return direct
    }

    private fun parseTokenString(raw: String): String {
        val t = raw.trim()
        if (t.startsWith("{")) {
            val json = runCatching { JSONObject(t) }.getOrNull()
            if (json != null) {
                return optText(json, "x-token", "token", "accessToken", "jwt")
            }
        }
        return t
    }

    private fun isAuthFailure(outcome: HttpOutcome): Boolean {
        if (outcome.code == 401 || outcome.code == 403) return true
        val url = outcome.finalUrl.lowercase(Locale.ROOT)
        if (url.contains("login.10086.cn") || url.contains("oauth") || url.contains("/login")) {
            return true
        }
        val body = outcome.body.lowercase(Locale.ROOT)
        if (outcome.body.trimStart().startsWith("<") &&
            (body.contains("login.10086.cn") || body.contains("统一认证") || body.contains("请登录"))
        ) {
            return true
        }
        val json = outcome.jsonOrNull() ?: return false
        return isMobileAuthExpired(json)
    }

    private fun isMobileErrorPayload(json: JSONObject): Boolean {
        val code = optText(json, "retCode", "code", "resultCode", "status", "errorCode")
        if (code.isNotBlank() && code !in setOf("0", "0000", "000000", "200", "true", "success")) {
            val hasFlow = (!json.isNull("data") && json.opt("data") != null) ||
                (!json.isNull("rspBody") && json.opt("rspBody") != null) ||
                (!json.isNull("planRemain") && json.opt("planRemain") != null) ||
                (!json.isNull("resources") && json.opt("resources") != null)
            if (!hasFlow) return true
        }
        return false
    }

    private fun isMobileAuthExpired(json: JSONObject): Boolean {
        val code = optText(json, "retCode", "code", "resultCode", "status")
        if (code in setOf("401", "403", "10001", "999001", "200001", "000004", "400001", "500003")) {
            return true
        }
        val msg = optText(json, "retMsg", "msg", "message", "desc", "errorMsg")
        return msg.contains("未登录") ||
            msg.contains("请登录") ||
            msg.contains("重新登录") ||
            msg.contains("会话") ||
            msg.contains("超时") ||
            msg.contains("失效") ||
            msg.contains("token", ignoreCase = true)
    }

    private fun extractMobileErrorMsg(vararg jsons: JSONObject?): String? {
        for (j in jsons) {
            if (j == null) continue
            val msg = optText(j, "retMsg", "msg", "message", "desc", "errorMsg")
            val lower = msg.lowercase(Locale.ROOT)
            if (msg.isNotBlank() && lower != "success" && lower != "ok" && msg != "成功") {
                return "移动接口提示: $msg"
            }
        }
        return null
    }

    /**
     * Decrypts `shop.10086.cn` `data.outParam` payload:
     * 1. Base64-decode `outParam` into UTF-8 `innerBase64` (stripping whitespace).
     * 2. AES-128-CBC (PKCS5Padding) decrypt with key = IV = `"043AOQGK6ykklyZA"`, falling back to plain JSON if unencrypted.
     */
    private fun decryptShopOutParam(root: JSONObject): Any? {
        val dataObj = root.optJSONObject("data")
        val outParam = dataObj?.optString("outParam", "")?.takeIf { it.isNotBlank() }
            ?: root.optString("outParam", "").takeIf { it.isNotBlank() }
            ?: return null

        return try {
            val innerText = String(java.util.Base64.getMimeDecoder().decode(outParam), Charsets.UTF_8)
                .replace(Regex("\\s+"), "")
            if (innerText.isBlank()) return null

            val jsonText = runCatching {
                val cipherBytes = java.util.Base64.getMimeDecoder().decode(innerText)
                val keyBytes = SHOP_AES_KEY.toByteArray(Charsets.UTF_8)
                val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(keyBytes))
                String(cipher.doFinal(cipherBytes), Charsets.UTF_8).trim()
            }.getOrNull()?.takeIf { it.startsWith("{") || it.startsWith("[") }
                ?: innerText.takeIf { it.startsWith("{") || it.startsWith("[") }
                ?: return null

            JSONTokener(jsonText).nextValue()
        } catch (_: Exception) {
            null
        }
    }

    private fun extractShopPackageName(obj: JSONObject): String {
        val curPlanName = optText(obj, "curPlanName", "mainProdName", "planName", "mealName")
        val brandName = optText(obj, "brandName")
        return when {
            brandName.isNotBlank() && curPlanName.isNotBlank() && !curPlanName.contains(brandName) ->
                "$brandName · $curPlanName"
            curPlanName.isNotBlank() -> curPlanName
            else -> ""
        }
    }

    private fun parseShopPlanBalJson(decrypted: Any, packageNameHint: String): ParsedMobileData {
        val rootArray: JSONArray = when (decrypted) {
            is JSONArray -> decrypted
            is JSONObject -> {
                decrypted.optJSONArray("planRemain")
                    ?: decrypted.optJSONArray("arr")
                    ?: JSONArray().put(decrypted)
            }
            else -> return ParsedMobileData(packageNameHint, emptyList(), -1.0, -1.0, -1.0)
        }

        val items = mutableListOf<SubPackageItem>()
        var detectedPlanName = packageNameHint
        var totalVoiceRemain = -1.0

        for (i in 0 until rootArray.length()) {
            val section = rootArray.optJSONObject(i) ?: continue
            val sectionType = optText(section, "type")
            val arr = section.optJSONArray("arr")

            if (sectionType == "2" && arr != null) {
                parseShopOutOfPlanArray(arr, items)
                continue
            }

            val voiceMins = if (arr != null) {
                parseShopInPlanArray(arr, items)
            } else if (section.has("mealName") || section.has("resInfos")) {
                parseShopInPlanArray(JSONArray().put(section), items)
            } else {
                -1.0
            }
            if (voiceMins >= 0.0) {
                totalVoiceRemain = if (totalVoiceRemain < 0.0) voiceMins else totalVoiceRemain + voiceMins
            }
        }

        // Never fall back to a flow package title (like "30GB行业应用流量包") when tariff plan name is absent
        if (rootArray.length() > 0 && (items.isNotEmpty() || totalVoiceRemain >= 0.0)) {
            if (totalVoiceRemain < 0.0) {
                totalVoiceRemain = 0.0
            }
        }

        return ParsedMobileData(
            packageName = detectedPlanName,
            items = items,
            summaryUsedMb = -1.0,
            summaryRemainMb = -1.0,
            summaryTotalMb = -1.0,
            voiceRemainMinutes = totalVoiceRemain
        )
    }

    private fun parseShopInPlanArray(arr: JSONArray, out: MutableList<SubPackageItem>): Double {
        var voiceRemainAcc = 0.0
        var sawVoice = false

        for (i in 0 until arr.length()) {
            val mealObj = arr.optJSONObject(i) ?: continue
            val mealName = optText(mealObj, "mealName", "planName", "offerName").trim()
            val resInfos = mealObj.optJSONArray("resInfos") ?: continue

            for (j in 0 until resInfos.length()) {
                val resObj = resInfos.optJSONObject(j) ?: continue
                val resCode = optText(resObj, "resCode", "resourcesCode").trim()
                val resUnit = optText(resObj, "unit", "unitCode", "unitName", "measureUnit").trim()
                val topResName = optText(resObj, "resConName", "resName", "resourcesName").trim()
                val isVoiceByName = resCode.isBlank() && (
                    resUnit in setOf("01", "1") ||
                        resUnit.contains("分") ||
                        resUnit.contains("min", ignoreCase = true) ||
                        (FlowCalculator.isNonTrafficResourceTitle(topResName) &&
                            (topResName.contains("语音") || topResName.contains("通话") || topResName.contains("主叫") ||
                                topResName.contains("被叫") || topResName.contains("分钟") || topResName.contains("亲情") ||
                                topResName.contains("家庭") || topResName.contains("短号") || topResName.contains("互拨")))
                    )
                if (resCode == "01" || isVoiceByName) {
                    val isVideoCall = topResName.contains("视频") || topResName.contains("可视")
                    val secList = resObj.optJSONArray("secResInfos")
                    if (!isVideoCall) {
                        if (secList != null && secList.length() > 0) {
                            for (k in 0 until secList.length()) {
                                val sec = secList.optJSONObject(k) ?: continue
                                val conInfo = sec.optJSONObject("resConInfo") ?: sec
                                val mins = parseMobileVoiceMinutes(conInfo)
                                if (mins >= 0.0) {
                                    voiceRemainAcc += mins
                                    sawVoice = true
                                }
                            }
                        } else {
                            val conInfo = resObj.optJSONObject("resConInfo") ?: resObj
                            val mins = parseMobileVoiceMinutes(conInfo)
                            if (mins >= 0.0) {
                                voiceRemainAcc += mins
                                sawVoice = true
                            }
                        }
                    }
                    continue
                }
                // Official pack_remain_1cc1975.js: "04" = 移动数据流量; skip 02(短信)/03(彩信)/05(WLAN)/06(视频通话)
                if (resCode.isNotBlank() && resCode != "04") continue
                if (resCode.isBlank() && (FlowCalculator.isNonTrafficUnit(resUnit) || FlowCalculator.isNonTrafficResourceTitle(topResName))) {
                    continue
                }

                val secList = resObj.optJSONArray("secResInfos")
                if (secList != null && secList.length() > 0) {
                    for (k in 0 until secList.length()) {
                        val sec = secList.optJSONObject(k) ?: continue
                        val secResCode = optText(sec, "resCode", "resourcesCode").trim()
                        if (secResCode == "01") {
                            val conInfo = sec.optJSONObject("resConInfo") ?: sec
                            val mins = parseMobileVoiceMinutes(conInfo)
                            if (mins >= 0.0) {
                                voiceRemainAcc += mins
                                sawVoice = true
                            }
                            continue
                        }
                        if (secResCode.isNotBlank() && secResCode != "04") continue
                        val rawConName = optText(sec, "resConName", "resName", "secResourcesName")
                        val secUnit = optText(sec, "unit", "unitCode", "unitName", "measureUnit").ifBlank { resUnit }
                        val conInfo = sec.optJSONObject("resConInfo") ?: sec
                        addShopMealItem(mealName, rawConName, conInfo, out, secUnit, resCode.ifBlank { secResCode })
                    }
                } else {
                    val rawConName = optText(resObj, "resConName", "resName", "secResourcesName")
                    val conInfo = resObj.optJSONObject("resConInfo") ?: resObj
                    addShopMealItem(mealName, rawConName, conInfo, out, resUnit, resCode)
                }
            }
        }
        return if (sawVoice) voiceRemainAcc else -1.0
    }

    private fun parseMobileVoiceMinutes(conInfo: JSONObject): Double {
        val balRaw = firstPresentValue(
            conInfo,
            "balMeal", "remainRes", "validRes", "remain", "surplus",
            "leftRes", "canUse", "remained", "voiceRemain"
        ) ?: return -1.0
        val str = balRaw.toString().trim()
        if (str.isEmpty() || str.equals("null", ignoreCase = true) || str == "--") return -1.0
        val numMatch = Regex("[-+]?\\d+(?:\\.\\d+)?").find(str) ?: return -1.0
        val num = numMatch.value.toDoubleOrNull() ?: return -1.0
        if (num < 0.0) return -1.0
        val unit = optText(conInfo, "unit", "unitCode").ifBlank { "01" }
        return when {
            str.contains("秒") -> num / 60.0
            str.contains("小时") -> num * 60.0
            unit in setOf("01", "1") || unit.contains("分") || unit.contains("min", ignoreCase = true) -> num
            else -> num
        }
    }

    private fun addShopMealItem(
        mealName: String,
        rawConName: String,
        conInfo: JSONObject,
        out: MutableList<SubPackageItem>,
        parentUnit: String = "",
        effectiveResCode: String = ""
    ) {
        val useRaw = firstPresentValue(conInfo, "useMeal", "usedRes", "use")
        val balRaw = firstPresentValue(conInfo, "balMeal", "remainRes", "remain")
        val totalRaw = firstPresentValue(conInfo, "totalMeal", "totalRes", "total")
        if (useRaw == null && balRaw == null && totalRaw == null) return

        val unit = optText(conInfo, "unit", "unitCode", "unitName", "measureUnit")
            .ifBlank { parentUnit }
            .ifBlank { "04" }
        if (unit.trim() in setOf("01", "1", "02", "2", "06", "6") || FlowCalculator.isNonTrafficUnit(unit)) return

        val isDirectionalByPrefix = rawConName.startsWith("10-")
        val cleanConName = rawConName.removePrefix("10-").trim()
        if (cleanConName.isNotBlank() && FlowCalculator.isNonTrafficResourceTitle(cleanConName)) return
        if (cleanConName.isBlank() && FlowCalculator.isNonTrafficResourceTitle(mealName)) return
        val displayTitle = when {
            mealName.isNotBlank() && cleanConName.isNotBlank() &&
                cleanConName != mealName && cleanConName != "移动数据流量" -> "$mealName · $cleanConName"
            mealName.isNotBlank() -> mealName
            cleanConName.isNotBlank() -> cleanConName
            else -> "移动流量包"
        }
        if (FlowCalculator.isNonTrafficResourceTitle(displayTitle)) return

        val totalStr = totalRaw?.toString()?.trim().orEmpty()
        val totalNumeric = totalStr.toDoubleOrNull()
        val isUnlimited = (totalNumeric == null && totalStr.isNotBlank() && !totalStr.contains("MB", true) && !totalStr.contains("GB", true) && !totalStr.contains("KB", true)) ||
            displayTitle.contains("不限") || displayTitle.contains("畅享") || displayTitle.contains("达量降速")

        var usedMb = parseMobileTrafficToMb(useRaw, unit)
        var remainMb = parseMobileTrafficToMb(balRaw, unit)
        var totalMb = parseMobileTrafficToMb(totalRaw, unit)

        if (isUnlimited) {
            usedMb = max(0.0, usedMb)
            remainMb = 0.0
            totalMb = usedMb
        } else {
            if (usedMb < 0 && totalMb >= 0 && remainMb >= 0) usedMb = max(0.0, totalMb - remainMb)
            if (remainMb < 0 && totalMb >= 0 && usedMb >= 0) remainMb = max(0.0, totalMb - usedMb)
            if (totalMb < 0 && usedMb >= 0 && remainMb >= 0) totalMb = usedMb + remainMb
            usedMb = max(0.0, usedMb)
            remainMb = max(0.0, remainMb)
            totalMb = max(totalMb, usedMb + remainMb)
        }

        val endDate = cleanShopEndDate(optText(conInfo, "expireDate", "endDate", "validDate"))
        val hasGenericKeyword = cleanConName.contains("通用") || displayTitle.contains("通用")
        val hasExplicitDirectKeyword = displayTitle.contains("定向") ||
            displayTitle.contains("免流") ||
            displayTitle.contains("专属")
        val category = when {
            isDirectionalByPrefix || hasExplicitDirectKeyword -> BucketCategory.DIRECT
            displayTitle.contains("公免") || displayTitle.contains("免费") || displayTitle.contains("赠送") ||
                displayTitle.contains("福利") || displayTitle.contains("权益") || displayTitle.contains("活动") -> BucketCategory.PUBLIC_FREE
            isUnlimited -> BucketCategory.UNLIMITED
            hasGenericKeyword -> BucketCategory.DOMESTIC
            displayTitle.contains("省内") || displayTitle.contains("本地") || displayTitle.contains("校园") ||
                displayTitle.contains("区域") || displayTitle.contains("闲时") || displayTitle.contains("夜间") -> BucketCategory.PROVINCE
            displayTitle.contains("日租") || displayTitle.contains("日包") || displayTitle.contains("小时") -> BucketCategory.DAILY_RENT
            else -> BucketCategory.DOMESTIC
        }

        val item = SubPackageItem(
            title = displayTitle,
            category = category,
            usedMb = round4(usedMb),
            remainMb = round4(remainMb),
            totalMb = round4(totalMb),
            isUnlimited = isUnlimited,
            endDate = endDate
        )
        out += item
    }

    private fun parseShopOutOfPlanArray(arr: JSONArray, out: MutableList<SubPackageItem>) {
        for (i in 0 until arr.length()) {
            val section = arr.optJSONObject(i) ?: continue
            val code = optText(section, "code")
            if (code.isNotBlank() && code != "04") continue
            val sources = section.optJSONArray("sources") ?: continue
            for (j in 0 until sources.length()) {
                val src = sources.optJSONObject(j) ?: continue
                val unit = optText(src, "unit").ifBlank { "03" }
                if (unit in setOf("01", "1", "02", "2")) continue
                val usageMb = parseMobileTrafficToMb(firstPresentValue(src, "usageAmount"), unit)
                if (usageMb <= 0.0) continue

                val classify = optText(src, "classify")
                val label = when (classify) {
                    "03" -> "套餐外国际流量"
                    else -> "套餐外国内流量"
                }
                val item = SubPackageItem(
                    title = label,
                    category = BucketCategory.OUT_OF_PLAN,
                    usedMb = round4(usageMb),
                    remainMb = 0.0,
                    totalMb = round4(usageMb),
                    isUnlimited = false
                )
                out += item
            }
        }
    }

    internal fun parseShopOutOfPlanForTest(arr: JSONArray): List<SubPackageItem> {
        val list = mutableListOf<SubPackageItem>()
        parseShopOutOfPlanArray(arr, list)
        return list
    }

    internal fun parseShopPlanBalForTest(decrypted: Any, packageNameHint: String = ""): FlowSnapshot {
        val parsed = parseShopPlanBalJson(decrypted, packageNameHint)
        return buildSnapshot("test_mobile_shop", parsed, updatedCookie = null, rawSummary = "test")
    }

    internal fun parseMobileJsonForTest(root: JSONObject): FlowSnapshot {
        val appItems = mutableListOf<SubPackageItem>()
        val appVoice = parseCmccAppPlanRemainRows(root, appItems)
        var parsed = if (appItems.isNotEmpty()) {
            ParsedMobileData(
                packageName = "",
                items = appItems,
                summaryUsedMb = -1.0,
                summaryRemainMb = -1.0,
                summaryTotalMb = -1.0,
                voiceRemainMinutes = appVoice
            )
        } else {
            extractMobileFlowFromJson(root)
        }
        if (appVoice >= 0.0 && parsed.voiceRemainMinutes <= 0.0) {
            parsed = parsed.copy(voiceRemainMinutes = appVoice)
        }
        return buildSnapshot("test_mobile_json", parsed, updatedCookie = null, rawSummary = "test")
    }

    private fun cleanShopEndDate(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        if (Regex("^\\d{14}$").matches(trimmed)) {
            val datePart = trimmed.substring(0, 8)
            val today = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
            if (datePart == today) return ""
            return "${datePart.substring(0, 4)}-${datePart.substring(4, 6)}-${datePart.substring(6, 8)}"
        }
        return trimmed
    }

    internal fun diffCookie(oldCookie: String, newCookie: String): String? {
        val oldTrim = oldCookie.trim()
        val newTrim = newCookie.trim()
        return if (newTrim.isNotBlank() && newTrim != oldTrim) newTrim else null
    }

    // endregion

    // region Multi-schema China Mobile JSON parser

    internal data class ParsedMobileData(
        val packageName: String,
        val items: List<SubPackageItem>,
        val summaryUsedMb: Double,
        val summaryRemainMb: Double,
        val summaryTotalMb: Double,
        val voiceRemainMinutes: Double = -1.0,
        val balanceText: String = "-",
        val pointsText: String = "-"
    ) {
        fun hasData(): Boolean = items.isNotEmpty() || summaryUsedMb >= 0 || summaryRemainMb >= 0
    }

    private fun isLikelySubPackTitle(candidate: String): Boolean {
        return candidate.contains("流量包") ||
            candidate.contains("赠予流量") ||
            candidate.contains("赠送流量") ||
            candidate.contains("专用套餐")
    }

    private fun extractPackageNameFromJson(root: JSONObject): String {
        val objects = mutableListOf<JSONObject>()
        collectObjects(root, objects, maxDepth = 6)
        for (obj in objects) {
            if (obj.has("resInfos") || obj.has("planRemain") || obj.has("flowInfoRes") || obj.has("planRemianFlowInfoRes")) continue
            val cand = optText(
                obj,
                "curPlanName", "mainProdName", "mainPlanName", "planName",
                "nextPlanName", "prodName", "packageName"
            )
            if (cand.isNotBlank() && !isLikelySubPackTitle(cand)) return cand
        }
        return ""
    }

    private fun extractMobileFlowFromJson(root: JSONObject): ParsedMobileData {
        val items = mutableListOf<SubPackageItem>()
        val curPlanTotalItems = mutableListOf<SubPackageItem>()
        var packageName = ""
        var summaryUsed = -1.0
        var summaryRemain = -1.0
        var summaryTotal = -1.0

        val objects = mutableListOf<JSONObject>()
        collectObjects(
            root,
            objects,
            maxDepth = 8,
            skipKeys = setOf(
                "planRemainVoiceInfo", "planRemianVoiceInfo",
                "planRemianVoiceListRes", "planRemainVoiceListRes",
                "planRemianSmsListRes", "planRemainSmsListRes",
                "voiceInfo", "smsInfo", "mmsInfo", "pointInfo",
                "scoreInfo", "realFeeQryRsp", "qryInfoRsp"
            )
        )
        val allObjects = mutableListOf<JSONObject>()
        collectObjects(root, allObjects, maxDepth = 8)

        for (obj in objects) {
            if (packageName.isBlank() &&
                !obj.has("resInfos") &&
                !obj.has("secResInfos") &&
                !obj.has("flowInfoRes") &&
                !obj.has("planRemianFlowInfoRes")
            ) {
                val cand = optText(
                    obj,
                    "curPlanName", "mainProdName", "mainPlanName", "planName",
                    "nextPlanName", "prodName", "packageName"
                )
                if (cand.isNotBlank() && !isLikelySubPackTitle(cand)) packageName = cand
            }

            // Summary fields
            val flowSummary = obj.optJSONObject("flowInfo")
                ?: obj.optJSONObject("flowSummary")
                ?: obj.optJSONObject("planRemainInfo")
                ?: obj

            val hasFlowKeys = flowSummary.has("flowUsed") || flowSummary.has("usedFlow") ||
                flowSummary.has("remainFlow") || flowSummary.has("surplusFlow") ||
                flowSummary.has("allFlow") || flowSummary.has("totalFlow") ||
                flowSummary.has("flowTotal") || flowSummary.has("flowRemain") ||
                flowSummary.has("gprsUsed") || flowSummary.has("gprsRemain")

            val hasResSummaryKeys = (flowSummary.has("totalRes") || flowSummary.has("usedRes") ||
                flowSummary.has("remainRes") || flowSummary.has("validRes")) &&
                isDataTrafficResource(
                    optText(flowSummary, "secResourcesName", "resourcesName", "resName", "name"),
                    optText(flowSummary, "unit", "unitCode", "flowUnit", "unitName", "measureUnit"),
                    optText(flowSummary, "resourcesCode", "resCode", "resType", "flowType")
                )

            if (hasFlowKeys || hasResSummaryKeys) {
                val unit = optText(flowSummary, "unit", "unitCode", "flowUnit", "unitName", "measureUnit")
                val uMb = parseMobileTrafficToMb(
                    firstPresentValue(flowSummary, "flowUsed", "usedFlow", "gprsUsed", "useFlow", "usedRes"),
                    unit
                )
                val rMb = parseMobileTrafficToMb(
                    firstPresentValue(flowSummary, "flowRemain", "remainFlow", "surplusFlow", "gprsRemain", "leftFlow", "remainRes", "validRes"),
                    unit
                )
                val tMb = parseMobileTrafficToMb(
                    firstPresentValue(flowSummary, "flowTotal", "totalFlow", "allFlow", "gprsTotal", "totalRes"),
                    unit
                )
                if (uMb >= 0 && summaryUsed < 0) summaryUsed = uMb
                if (rMb >= 0 && summaryRemain < 0) summaryRemain = rMb
                if (tMb >= 0 && summaryTotal < 0) summaryTotal = tMb
            }

            val arrayKeys = listOf(
                "arr", "secResourcesInfo", "resourcesInfo",
                "planRemain", "newPlanRemainList", "resources", "subResources",
                "flowList", "flowInfoList", "items", "itemList", "resList",
                "detailList", "flowDetailList", "mealList", "packageList"
            )
            for (k in arrayKeys) {
                val arr = obj.optJSONArray(k) ?: continue
                parseMobileResourceArray(arr, items)
            }

            obj.optJSONArray("curPlanTotalList")?.let { arr ->
                parseMobileResourceArray(arr, curPlanTotalItems)
            }
        }

        if (curPlanTotalItems.isNotEmpty()) {
            val nonUnlimitedTotals = curPlanTotalItems.filterNot { it.isUnlimited }
            if (summaryUsed < 0 && curPlanTotalItems.any { it.usedMb > 0 }) {
                summaryUsed = curPlanTotalItems.sumOf { it.usedMb }
            }
            if (summaryRemain < 0 && nonUnlimitedTotals.isNotEmpty()) {
                summaryRemain = nonUnlimitedTotals.sumOf { it.remainMb }
            }
            if (summaryTotal < 0 && nonUnlimitedTotals.isNotEmpty()) {
                summaryTotal = nonUnlimitedTotals.sumOf { it.totalMb }
            }
            if (items.isEmpty()) {
                items += curPlanTotalItems
            }
        }

        val voiceAccum = doubleArrayOf(-1.0)
        for (obj in allObjects) {
            if (obj.optString("resCode") == "01" ||
                optText(obj, "unit", "unitCode") in setOf("01", "1") ||
                optText(obj, "resConName", "resName").let { it.contains("语音") || it.contains("通话") }
            ) {
                val vMin = parseMobileVoiceMinutes(obj.optJSONObject("resConInfo") ?: obj)
                if (vMin >= 0.0) {
                    voiceAccum[0] = if (voiceAccum[0] < 0.0) vMin else voiceAccum[0] + vMin
                }
            }
        }
        if (voiceAccum[0] < 0.0 && (items.isNotEmpty() || summaryRemain >= 0.0 || summaryUsed >= 0.0)) {
            voiceAccum[0] = 0.0
        }

        val balFallback = parseShopBalanceText(root)
        val ptsFallback = parseShopPointsText(root)

        return ParsedMobileData(
            packageName = packageName,
            items = items,
            summaryUsedMb = summaryUsed,
            summaryRemainMb = summaryRemain,
            summaryTotalMb = summaryTotal,
            voiceRemainMinutes = voiceAccum[0],
            balanceText = balFallback,
            pointsText = ptsFallback
        )
    }

    private fun parseMobileResourceArray(
        arr: JSONArray,
        out: MutableList<SubPackageItem>,
        fallbackTitle: String = ""
    ) {
        val parsed = mutableListOf<SubPackageItem>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue

            val ownTitle = optText(
                obj,
                "secResourcesName", "resourcesName", "resName", "flowName",
                "packageName", "offerName", "title", "name", "typeName"
            ).ifBlank { fallbackTitle }
            val ownUnit = optText(obj, "unit", "unitCode", "unitName", "flowUnit", "measureUnit")
            val ownResCode = optText(obj, "resourcesCode", "resCode", "resType", "flowType", "type")
            val ownResCodeLower = ownResCode.trim().lowercase(Locale.ROOT)

            // Skip non-flow wrappers BEFORE recursing so voice/SMS parents never leak child items
            if (ownResCodeLower in setOf("01", "02", "03", "05", "06", "voice", "call", "sms", "mms", "wlan", "point", "fee") ||
                ownUnit.trim() in setOf("01", "1", "02", "2", "06", "6") ||
                FlowCalculator.isNonTrafficUnit(ownUnit) ||
                (ownTitle.isNotBlank() && FlowCalculator.isNonTrafficResourceTitle(ownTitle))
            ) {
                continue
            }

            // Category wrapper like arr[i].resourcesInfo or resourcesInfo[i].secResourcesInfo
            val nestedKeys = listOf(
                "arr", "resourcesInfo", "secResourcesInfo", "resConInfo",
                "resources", "subResources", "items", "itemList", "flowList", "details", "resList"
            )
            for (nk in nestedKeys) {
                val sub = obj.optJSONArray(nk)
                if (sub != null && sub.length() > 0) {
                    parseMobileResourceArray(sub, out, ownTitle)
                }
            }

            // shop.10086.cn planbal often nests quantities inside resConInfo object
            val resConObj = obj.optJSONObject("resConInfo")

            val remainRaw = firstPresentValue(
                obj,
                "remainRes", "validRes", "flowRemain", "remained", "remain", "remainFlow",
                "surplus", "leftRes", "left", "balance", "canUse", "remainNum"
            ) ?: resConObj?.let {
                firstPresentValue(
                    it,
                    "remainRes", "validRes", "flowRemain", "remained", "remain", "remainFlow",
                    "surplus", "leftRes", "left", "balance", "canUse", "remainNum"
                )
            }

            val usedRaw = firstPresentValue(
                obj,
                "usedRes", "flowUsed", "used", "usedFlow", "useRes", "use", "usedNum", "consumed"
            ) ?: resConObj?.let {
                firstPresentValue(
                    it,
                    "usedRes", "flowUsed", "used", "usedFlow", "useRes", "use", "usedNum", "consumed"
                )
            }

            val totalRaw = firstPresentValue(
                obj,
                "allRes", "totalRes", "flowTotal", "total", "totalFlow", "all", "maxRes", "quota"
            ) ?: resConObj?.let {
                firstPresentValue(
                    it,
                    "allRes", "totalRes", "flowTotal", "total", "totalFlow", "all", "maxRes", "quota"
                )
            }

            if (remainRaw == null && usedRaw == null && totalRaw == null) {
                continue
            }

            val title = ownTitle
                .ifBlank {
                    resConObj?.let {
                        optText(it, "secResourcesName", "resourcesName", "resName", "flowName", "title", "name")
                    }.orEmpty()
                }
                .ifBlank { "移动流量包" }

            val unitCode = optText(obj, "unit", "unitCode", "unitName", "flowUnit", "measureUnit")
                .ifBlank {
                    resConObj?.let { optText(it, "unit", "unitCode", "unitName", "flowUnit", "measureUnit") }.orEmpty()
                }
            val resCode = optText(obj, "resourcesCode", "resCode", "resType", "flowType", "type")
                .ifBlank {
                    resConObj?.let { optText(it, "resourcesCode", "resCode", "resType", "flowType", "type") }.orEmpty()
                }

            if (!isDataTrafficResource(title, unitCode, resCode)) continue

            var usedMb = parseMobileTrafficToMb(usedRaw, unitCode)
            var remainMb = parseMobileTrafficToMb(remainRaw, unitCode)
            var totalMb = parseMobileTrafficToMb(totalRaw, unitCode)

            val isUnlimited = isUnlimitedMobileItem(title, resCode, resConObj ?: obj, totalMb, remainMb)
            if (isUnlimited) {
                usedMb = max(0.0, usedMb)
                remainMb = 0.0
                totalMb = usedMb
            } else {
                if (usedMb < 0 && totalMb >= 0 && remainMb >= 0) usedMb = max(0.0, totalMb - remainMb)
                if (remainMb < 0 && totalMb >= 0 && usedMb >= 0) remainMb = max(0.0, totalMb - usedMb)
                if (totalMb < 0 && usedMb >= 0 && remainMb >= 0) totalMb = usedMb + remainMb
                usedMb = max(0.0, usedMb)
                remainMb = max(0.0, remainMb)
                totalMb = max(totalMb, usedMb + remainMb)
            }

            val endDate = optText(obj, "endDate", "validDate", "expireTime", "invalidDate", "endTime")
                .ifBlank {
                    resConObj?.let {
                        optText(it, "endDate", "validDate", "expireTime", "invalidDate", "endTime")
                    }.orEmpty()
                }
            val category = classifyMobileCategory(title, resCode, isUnlimited)

            parsed += SubPackageItem(
                title = title,
                category = category,
                usedMb = round2(usedMb),
                remainMb = round2(remainMb),
                totalMb = round2(totalMb),
                isUnlimited = isUnlimited,
                endDate = endDate
            )
        }
        if (parsed.isNotEmpty()) {
            mergeUniqueItems(out, parsed)
        }
    }

    /**
     * China Mobile's `planRemain` mixes voice (分钟), SMS (条), and data (KB/MB/GB) in the same list.
     * Filter strictly so voice minutes or SMS counts are never added into MB totals.
     */
    private fun isDataTrafficResource(title: String, unitCode: String, resCode: String): Boolean {
        val u = unitCode.trim().lowercase(Locale.ROOT)
        // Explicit non-data units (CMCC: "01"=minutes, "02"=SMS, "06"=video call minutes in shop/touch schemas)
        if (u in setOf("01", "1", "02", "2", "06", "6") || FlowCalculator.isNonTrafficUnit(u)) {
            return false
        }

        val rc = resCode.trim().lowercase(Locale.ROOT)
        if (rc in setOf("01", "02", "03", "05", "06", "voice", "call", "sms", "mms", "wlan", "point", "fee")) {
            return false
        }

        if (FlowCalculator.isNonTrafficResourceTitle(title)) {
            return false
        }

        val text = "$title $resCode".lowercase(Locale.ROOT)
        if (text.contains("语音") || text.contains("通话") || text.contains("分钟") ||
            text.contains("短信") || text.contains("彩信") || text.contains("来电")
        ) {
            if (!text.contains("流量") && !text.contains("免流")) return false
        }

        // Explicit data units ("03"=KB, "04"=MB, "05"=GB) or resCode=="04" or traffic keywords
        if (u in setOf("03", "3", "04", "4", "05", "5") ||
            rc == "04" ||
            u.contains("kb") || u.contains("mb") || u.contains("gb") || u.contains("tb") ||
            u == "k" || u == "m" || u == "g"
        ) {
            return true
        }

        return text.contains("流量") ||
            text.contains("gprs") ||
            text.contains("5g") ||
            text.contains("4g") ||
            text.contains("通用") ||
            text.contains("定向") ||
            text.contains("专属") ||
            text.contains("免流") ||
            text.contains("结转") ||
            text.contains("日租") ||
            text.contains("不限") ||
            text.contains("flow") ||
            text.contains("flux") ||
            text.contains("data")
    }

    private fun isUnlimitedMobileItem(
        title: String,
        resCode: String,
        obj: JSONObject,
        totalMb: Double,
        remainMb: Double
    ): Boolean {
        val text = "$title $resCode".lowercase(Locale.ROOT)
        if (text.contains("不限") || text.contains("畅享") || text.contains("无限") || text.contains("达量降速")) {
            return true
        }
        val flag = optText(obj, "isUnlimited", "unlimited", "unlimitedFlag")
        if (flag == "1" || flag.equals("true", ignoreCase = true)) return true
        if (totalMb >= 9_000_000.0 || remainMb >= 9_000_000.0) return true
        return false
    }

    private fun classifyMobileCategory(
        title: String,
        resCode: String,
        isUnlimited: Boolean
    ): BucketCategory {
        val text = "$title $resCode".lowercase(Locale.ROOT)
        return when {
            text.contains("定向") || text.contains("专属") || text.contains("免流") ||
                text.contains("抖音") || text.contains("快手") || text.contains("视频") ||
                text.contains("腾讯") || text.contains("阿里") || text.contains("百度") ||
                text.contains("网易") || text.contains("哔哩") || text.contains("b站") ||
                text.contains("芒果") || text.contains("爱奇艺") || text.contains("优酷") ||
                text.contains("微博") || text.contains("微信") || text.contains("游戏") ||
                text.contains("头条") || text.contains("咪咕") -> BucketCategory.DIRECT

            text.contains("公免") || text.contains("免费") || text.contains("赠送") ||
                text.contains("福利") || text.contains("权益") || text.contains("活动") -> BucketCategory.PUBLIC_FREE

            isUnlimited -> BucketCategory.UNLIMITED
            title.contains("通用") -> BucketCategory.DOMESTIC

            text.contains("省内") || text.contains("本地") || text.contains("校园") ||
                text.contains("区域") || text.contains("闲时") || text.contains("夜间") -> BucketCategory.PROVINCE

            text.contains("日租") || text.contains("日包") || text.contains("小时") -> BucketCategory.DAILY_RENT

            else -> BucketCategory.DOMESTIC
        }
    }

    private fun parseMobileTrafficToMb(value: Any?, unitHint: String?): Double {
        if (value == null || value === JSONObject.NULL) return -1.0
        val rawStr = value.toString().trim()
        if (rawStr.isEmpty() || rawStr.equals("null", ignoreCase = true) || rawStr == "--") return -1.0

        val upper = rawStr.uppercase(Locale.ROOT)
        val numMatch = Regex("[-+]?\\d+(?:\\.\\d+)?").find(upper) ?: return -1.0
        val num = numMatch.value.toDoubleOrNull() ?: return -1.0

        return when {
            upper.contains("TB") || upper.endsWith("T") -> num * 1024.0 * 1024.0
            upper.contains("GB") || upper.endsWith("G") -> num * 1024.0
            upper.contains("MB") || upper.endsWith("M") -> num
            upper.contains("KB") || upper.endsWith("K") -> num / 1024.0
            upper.endsWith("B") -> num / (1024.0 * 1024.0)
            else -> {
                val hint = unitHint?.trim()?.uppercase(Locale.ROOT).orEmpty()
                when {
                    hint.contains("TB") || hint == "T" -> num * 1024.0 * 1024.0
                    hint.contains("GB") || hint == "G" || hint == "05" || hint == "5" -> num * 1024.0
                    hint.contains("MB") || hint == "M" || hint == "04" || hint == "4" -> num
                    hint.contains("KB") || hint == "K" || hint == "03" || hint == "3" -> num / 1024.0
                    else -> num // touch.10086.cn defaults to MB when unit is omitted
                }
            }
        }
    }

    private fun buildSnapshot(
        accountId: String,
        parsed: ParsedMobileData,
        updatedCookie: String?,
        rawSummary: String
    ): FlowSnapshot {
        val items = parsed.items
        val meteredItems = items.filterNot { it.isUnlimited }
        val domesticItems = items.filter { it.category == BucketCategory.DOMESTIC }
        val directItems = items.filter { it.category == BucketCategory.DIRECT }
        val publicFreeItems = items.filter { it.category == BucketCategory.PUBLIC_FREE }

        val domesticUsed = items
            .filter {
                it.category == BucketCategory.DOMESTIC ||
                    (it.category == BucketCategory.UNLIMITED &&
                        !it.title.contains("定向") && !it.title.contains("免流") &&
                        !it.title.contains("专属") && !it.title.contains("公免"))
            }
            .sumOf { it.usedMb }
        val domesticRemain = domesticItems.filterNot { it.isUnlimited }.sumOf { it.remainMb }
        val directUsed = directItems.sumOf { it.usedMb }
        val directRemain = directItems.filterNot { it.isUnlimited }.sumOf { it.remainMb }
        val publicFreeUsed = publicFreeItems.sumOf { it.usedMb }

        val itemsUsed = items.sumOf { it.usedMb }
        val itemsRemain = meteredItems.sumOf { it.remainMb }
        val itemsQuota = meteredItems.sumOf { it.totalMb }

        val totalUsed = if (items.isNotEmpty() && itemsUsed > 0.0) itemsUsed
        else if (parsed.summaryUsedMb >= 0.0) max(0.0, parsed.summaryUsedMb)
        else itemsUsed

        val totalRemain = if (meteredItems.isNotEmpty() && (itemsRemain > 0.0 || parsed.summaryRemainMb < 0.0)) itemsRemain
        else if (parsed.summaryRemainMb >= 0.0) max(0.0, parsed.summaryRemainMb)
        else itemsRemain

        val totalQuota = when {
            itemsQuota > 0.0 -> max(itemsQuota, totalUsed + totalRemain)
            parsed.summaryTotalMb >= 0.0 -> max(parsed.summaryTotalMb, totalUsed + totalRemain)
            else -> totalUsed + totalRemain
        }

        val finalDomesticUsed = if (domesticItems.isEmpty() && directItems.isEmpty() && items.isEmpty() && totalUsed > 0) {
            totalUsed
        } else {
            domesticUsed
        }
        val finalDomesticRemain = if (domesticItems.isEmpty() && directItems.isEmpty() && items.isEmpty() && totalRemain > 0) {
            totalRemain
        } else {
            domesticRemain
        }

        val voiceText = if (parsed.voiceRemainMinutes >= 0.0) {
            "${parsed.voiceRemainMinutes.toInt()}分钟"
        } else {
            "-"
        }

        return FlowSnapshot(
            accountId = accountId,
            carrier = Carrier.MOBILE,
            packageName = parsed.packageName.ifBlank { "中国移动套餐" },
            queryTimeMillis = System.currentTimeMillis(),
            totalUsedMb = round2(totalUsed),
            totalRemainMb = round2(totalRemain),
            totalQuotaMb = round2(totalQuota),
            domesticUsedMb = round2(finalDomesticUsed),
            domesticRemainMb = round2(finalDomesticRemain),
            directUsedMb = round2(directUsed),
            directRemainMb = round2(directRemain),
            publicFreeUsedMb = round2(publicFreeUsed),
            items = items,
            updatedCookie = updatedCookie,
            rawSummary = rawSummary,
            balanceText = parsed.balanceText.ifBlank { "-" },
            voiceText = voiceText,
            pointsText = parsed.pointsText.ifBlank { "-" }
        )
    }

    private fun mergeUniqueItems(target: MutableList<SubPackageItem>, additions: List<SubPackageItem>) {
        for (item in additions) {
            val key = "${item.title.trim()}|${item.category}|${item.usedMb.roundToInt()}|${item.remainMb.roundToInt()}"
            val exists = target.any {
                "${it.title.trim()}|${it.category}|${it.usedMb.roundToInt()}|${it.remainMb.roundToInt()}" == key
            }
            if (!exists) target += item
        }
    }

    private fun collectObjects(
        node: Any?,
        out: MutableList<JSONObject>,
        maxDepth: Int,
        depth: Int = 0,
        skipKeys: Set<String> = emptySet()
    ) {
        if (node == null || depth > maxDepth) return
        when (node) {
            is JSONObject -> {
                out += node
                val keys = node.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (k in skipKeys) continue
                    val child = node.opt(k)
                    if (child is JSONObject || child is JSONArray) {
                        collectObjects(child, out, maxDepth, depth + 1, skipKeys)
                    }
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    val elem = node.opt(i)
                    if (elem is JSONObject) {
                        collectObjects(elem, out, maxDepth, depth + 1, skipKeys)
                    }
                }
            }
        }
    }

    private fun optText(obj: JSONObject, vararg keys: String): String {
        for (k in keys) {
            if (!obj.has(k) || obj.isNull(k)) continue
            val v = obj.opt(k)?.toString()?.trim().orEmpty()
            if (v.isNotEmpty() && !v.equals("null", ignoreCase = true)) {
                return v
            }
        }
        return ""
    }

    private fun firstPresentValue(obj: JSONObject, vararg keys: String): Any? {
        for (k in keys) {
            if (!obj.has(k) || obj.isNull(k)) continue
            val v = obj.opt(k)
            if (v != null && !v.toString().trim().equals("null", ignoreCase = true)) {
                return v
            }
        }
        return null
    }

    private fun round2(v: Double): Double = (v * 100.0).roundToLong() / 100.0

    private fun round4(v: Double): Double = (v * 10000.0).roundToLong() / 10000.0

    // endregion

    // region China Mobile App autoLogin Envelope (ported from ha-china-mobile / paperclip)

    fun tryExtractCmccNativeAppCookie(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val cookieCandidate = if (trimmed.contains("curl", ignoreCase = true)) {
            Regex("""(?:-H\s+['"]Cookie:\s*|(?:-b|--cookie)\s+['"])([^'"]+)['"]""", RegexOption.IGNORE_CASE)
                .find(trimmed)
                ?.groupValues
                ?.getOrNull(1)
                ?.trim()
                .orEmpty()
        } else {
            trimmed
        }
        if (cookieCandidate.isBlank()) return null
        if (cookieCandidate.contains("jsessionid-cmcc", ignoreCase = true)) return null
        val jsid = HttpClientProvider.extractCookieValue(cookieCandidate, "JSESSIONID")
        return if (!jsid.isNullOrBlank()) cookieCandidate else null
    }

    private fun defaultCmccAppEnvelopeJson(phone: String): String {
        return JSONObject().apply {
            put("tel", phone)
            put("sv", "16.1.1")
            put("nt", "3")
            put("sn", "iPhone12,5")
            put("en", "0")
            put("sp", "1242x2688")
            put("t", "83216123546aa27f10780c5c645b0e30")
            put("imei", "A903F8A96F7048B69764722BCF90EE8")
            put("ctid", "A903F8A96F7048B69764722BCF90EE81")
            put("cid", "bf8649694f1e86dbbe9fbcd3e26f92407695b550aa7b4d3e0f51934ac10c6666")
            put("ak", "F5AA34B89513F0D087CA0EF11A3277469DC74905")
            put("xk", "2408b2a5d0956f22ad08471f3c63d5d8e31dbca45e16a53875c4154317b270adacb3c15d")
            put("xc", "B2000")
            put("cv", "12.5.5")
            put("sb", "apple")
            put("st", 2)
            put("prov", "451")
            put("city", "0459")
        }.toString()
    }

    private fun parsePlainCmccEnvelopeJson(plain: String): String? {
        if (!plain.startsWith("{")) return null
        val obj = runCatching { JSONObject(plain) }.getOrNull() ?: return null
        val tel = obj.optString("tel", "").trim()
        val hasCredentialField = obj.optString("xk", "").isNotBlank() ||
            obj.optString("cid", "").isNotBlank() ||
            obj.optString("cv", "").isNotBlank()
        return if (tel.isNotBlank() && hasCredentialField) plain else null
    }

    internal fun normalizeCmccEnvelopeToken(raw: String): String? {
        val trimmed = raw.trim().replaceFirst(Regex("(?i)^(?:2TS_)?CMCC_APP_V1:"), "").trim()
        if (trimmed.isEmpty()) return null
        val directPlain = if (trimmed.startsWith("{")) {
            trimmed
        } else {
            cmccAesDecrypt(trimmed, CMCC_LOGIN_REQ_KEY, CMCC_LOGIN_IV)?.trim().orEmpty()
        }
        if (parsePlainCmccEnvelopeJson(directPlain) != null) {
            return trimmed
        }
        val b64Clean = trimmed.replace(Regex("[^A-Za-z0-9+/=]"), "")
        val unwrapped = runCatching {
            if (b64Clean.isEmpty()) null
            else String(java.util.Base64.getMimeDecoder().decode(b64Clean), Charsets.UTF_8).trim()
        }.getOrNull() ?: return null
        if (unwrapped.isEmpty()) return null
        val unwrappedPlain = if (unwrapped.startsWith("{")) {
            unwrapped
        } else {
            cmccAesDecrypt(unwrapped, CMCC_LOGIN_REQ_KEY, CMCC_LOGIN_IV)?.trim().orEmpty()
        }
        return if (parsePlainCmccEnvelopeJson(unwrappedPlain) != null) unwrapped else null
    }

    fun tryParseCmccAutoLoginEnvelope(raw: String): String? {
        val normalized = normalizeCmccEnvelopeToken(raw) ?: return null
        val plain = if (normalized.startsWith("{")) {
            normalized
        } else {
            cmccAesDecrypt(normalized, CMCC_LOGIN_REQ_KEY, CMCC_LOGIN_IV)?.trim().orEmpty()
        }
        return parsePlainCmccEnvelopeJson(plain)
    }

    fun tryExtractPhoneFromCmccEnvelope(raw: String): String? {
        val env = tryParseCmccAutoLoginEnvelope(raw) ?: return null
        val tel = runCatching { JSONObject(env).optString("tel", "").trim() }.getOrNull().orEmpty()
        return tel.takeIf { PHONE_REGEX.matches(it) }
    }

    /**
     * Extracts a China Mobile 12.5 `autoLogin` envelope from HAR capture logs, BoxJS JSON exports,
     * or `session_template` configs. Returns `Triple(envelopeOrCipherText, requestPath, userAgent)`.
     */
    fun tryExtractCmccEnvelopeFromHarOrJson(raw: String): Triple<String, String, String>? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{")) return null
        val root = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null

        // 1) BoxJS / JSON export: cmcc_login / loginEnvelope / session_template
        for (key in listOf("cmcc_login", "loginEnvelope", "envelope", "autoLogin")) {
            val cand = root.optString(key, "").trim()
            val normalized = if (cand.isNotEmpty()) normalizeCmccEnvelopeToken(cand) else null
            if (normalized != null) {
                return Triple(normalized, root.optString("cmccLoginPath", ""), root.optString("cmccUserAgent", ""))
            }
        }
        root.optJSONObject("session_template")?.let { tmpl ->
            val str = tmpl.toString()
            normalizeCmccEnvelopeToken(str)?.let { normalized ->
                return Triple(normalized, root.optString("url", ""), root.optString("ua", ""))
            }
        }
        root.optJSONObject("datas")?.let { datas ->
            for (k in listOf("cmcc_login", "loginEnvelope", "@cmcc.cmcc_login")) {
                val cand = datas.optString(k, "").trim()
                val normalized = if (cand.isNotEmpty()) normalizeCmccEnvelopeToken(cand) else null
                if (normalized != null) {
                    return Triple(normalized, "", "")
                }
            }
        }

        // 2) HAR JSON: log.entries[].request
        val entries = root.optJSONObject("log")?.optJSONArray("entries") ?: return null
        var bestNonAuto: Triple<String, String, String>? = null
        for (i in 0 until entries.length()) {
            val entry = entries.optJSONObject(i) ?: continue
            val req = entry.optJSONObject("request") ?: continue
            val reqUrl = req.optString("url", "").trim()
            val postText = req.optJSONObject("postData")?.optString("text", "")?.trim().orEmpty()
            if (postText.isEmpty()) continue

            var reqUa = ""
            var hasXToken = false
            val headers = req.optJSONArray("headers")
            if (headers != null) {
                for (h in 0 until headers.length()) {
                    val hdr = headers.optJSONObject(h) ?: continue
                    val hName = hdr.optString("name", "").trim().lowercase(Locale.ROOT)
                    val hVal = hdr.optString("value", "").trim()
                    if (hName == "x-token" && hVal.isNotEmpty()) hasXToken = true
                    if (hName == "user-agent" && hVal.isNotEmpty()) reqUa = hVal
                }
            }
            if (!hasXToken && !reqUrl.contains("10086.cn", ignoreCase = true)) continue
            val normalizedPost = normalizeCmccEnvelopeToken(postText) ?: continue

            val path = runCatching {
                val noScheme = reqUrl.substringAfter("://", "")
                val slash = noScheme.indexOf('/')
                if (slash >= 0) noScheme.substring(slash).substringBefore('?') else ""
            }.getOrDefault("")
            val triple = Triple(normalizedPost, path, reqUa)
            if (reqUrl.trimEnd('/').endsWith("/autoLogin", ignoreCase = true)) {
                return triple
            }
            if (bestNonAuto == null) bestNonAuto = triple
        }
        return bestNonAuto
    }

    private sealed class CmccAutoLoginResult {
        data class Success(val cookie: String) : CmccAutoLoginResult()
        data class RateLimited(val message: String) : CmccAutoLoginResult()
        data class AuthRejected(val message: String) : CmccAutoLoginResult()
        data class Failed(val message: String) : CmccAutoLoginResult()
    }

    internal fun shouldReusePersistedCmccAppCookie(cookie: String, invalidatedCookie: String?): Boolean {
        val clean = cookie.trim()
        if (clean.isEmpty()) return false
        if (!invalidatedCookie.isNullOrBlank() && clean == invalidatedCookie.trim()) return false
        return clean.contains("JSESSIONID=") && (clean.contains("ticketID=") || clean.contains("UID="))
    }

    private fun queryViaCmccAppEnvelope(
        account: CarrierAccount,
        envelopeJson: String,
        isNativeCookieOnly: Boolean = false
    ): QueryResult {
        val diagnostics = StringBuilder()
        val envObj = runCatching { JSONObject(envelopeJson) }.getOrNull()
            ?: return QueryResult.Error("移动 App 登录体 JSON 格式无效", authExpired = true)
        val extraObj = runCatching {
            val rawEx = account.extraJson.trim()
            if (rawEx.startsWith("{")) JSONObject(rawEx) else null
        }.getOrNull()
        val customLoginPath = extraObj?.optString("cmccLoginPath", "").orEmpty().trim()
        val resolvedUa = resolveCmccAppUaForTest(envObj, extraObj?.optString("cmccUserAgent", "").orEmpty().trim())
        val tel = envObj.optString("tel", "").trim().ifBlank { account.phone.trim() }
        val xk = envObj.optString("xk", "").trim()
        val bizEnvelope = JSONObject(envelopeJson).apply {
            put("reqBody", JSONObject().put("cellNum", tel))
        }.toString()

        var sessionCookie = if (isNativeCookieOnly) {
            account.cookie.trim()
        } else {
            cmccAppSessionCache[account.id]
                ?.takeIf { it.contains("JSESSIONID=") }
                ?: account.cookie.trim().takeIf {
                    shouldReusePersistedCmccAppCookie(it, cmccAppInvalidatedCookies[account.id])
                }
                ?: ""
        }

        if (sessionCookie.isBlank() && !isNativeCookieOnly) {
            when (val loginRes = cmccAppAutoLogin(envelopeJson, tel, xk, customLoginPath, resolvedUa, diagnostics)) {
                is CmccAutoLoginResult.Success -> {
                    sessionCookie = loginRes.cookie
                    cmccAppSessionCache[account.id] = sessionCookie
                    cmccAppInvalidatedCookies.remove(account.id)
                }
                is CmccAutoLoginResult.RateLimited -> {
                    return QueryResult.Error(
                        message = "移动 App 限流提示：${loginRes.message}（凭证有效，稍后自动重试）",
                        authExpired = false,
                        rawDiagnostic = diagnostics.toString().trim()
                    )
                }
                is CmccAutoLoginResult.AuthRejected -> {
                    return QueryResult.Error(
                        message = "移动 App autoLogin 凭证已失效：${loginRes.message}",
                        authExpired = true,
                        rawDiagnostic = diagnostics.toString().trim()
                    )
                }
                is CmccAutoLoginResult.Failed -> {
                    return QueryResult.Error(
                        message = "移动 App autoLogin 失败：${loginRes.message}",
                        authExpired = false,
                        rawDiagnostic = diagnostics.toString().trim()
                    )
                }
            }
        }

        // Best-effort refreshSession keep-alive on client.app.coc.10086.cn (x-qen=14) to extend native 12.5 session TTL
        val refreshRes = executeCmccAppRefreshSession(bizEnvelope, xk, sessionCookie, resolvedUa, diagnostics)
        if (refreshRes.updatedCookie.isNotBlank()) {
            sessionCookie = refreshRes.updatedCookie
            if (!isNativeCookieOnly) cmccAppSessionCache[account.id] = sessionCookie
        }

        var flowRes = executeCmccAppBizQuery(CMCC_APP_PATH_FLOW, bizEnvelope, xk, sessionCookie, resolvedUa, diagnostics)
        if (flowRes.updatedCookie.isNotBlank()) {
            sessionCookie = flowRes.updatedCookie
            if (!isNativeCookieOnly) cmccAppSessionCache[account.id] = sessionCookie
        }
        if (flowRes.sessionExpired) {
            if (isNativeCookieOnly) {
                return QueryResult.Error(
                    message = "移动 App 12.5 会话 Cookie 已过期（${flowRes.errorMessage}），请重新粘贴更新",
                    authExpired = true,
                    rawDiagnostic = diagnostics.toString().trim()
                )
            }
            diagnostics.appendLine("cmcc_app.flow session expired (410000), replaying autoLogin")
            if (sessionCookie.isNotBlank()) {
                cmccAppInvalidatedCookies[account.id] = sessionCookie
            }
            cmccAppSessionCache.remove(account.id)
            when (val loginRes = cmccAppAutoLogin(envelopeJson, tel, xk, customLoginPath, resolvedUa, diagnostics)) {
                is CmccAutoLoginResult.Success -> {
                    sessionCookie = loginRes.cookie
                    cmccAppSessionCache[account.id] = sessionCookie
                    cmccAppInvalidatedCookies.remove(account.id)
                    flowRes = executeCmccAppBizQuery(CMCC_APP_PATH_FLOW, bizEnvelope, xk, sessionCookie, resolvedUa, diagnostics)
                    if (flowRes.updatedCookie.isNotBlank()) {
                        sessionCookie = flowRes.updatedCookie
                        cmccAppSessionCache[account.id] = sessionCookie
                    }
                }
                is CmccAutoLoginResult.RateLimited -> {
                    return QueryResult.Error(
                        message = "移动 App 限流提示：${loginRes.message}（请稍后刷新）",
                        authExpired = false,
                        rawDiagnostic = diagnostics.toString().trim()
                    )
                }
                is CmccAutoLoginResult.AuthRejected -> {
                    cmccAppSessionCache.remove(account.id)
                    return QueryResult.Error(
                        message = "移动 App autoLogin 凭证已失效：${loginRes.message}",
                        authExpired = true,
                        rawDiagnostic = diagnostics.toString().trim()
                    )
                }
                is CmccAutoLoginResult.Failed -> {
                    return QueryResult.Error(
                        message = "移动 App autoLogin 续期失败：${loginRes.message}",
                        authExpired = false,
                        rawDiagnostic = diagnostics.toString().trim()
                    )
                }
            }
        }

        val flowRspBody = flowRes.rspBody
        if (flowRes.sessionExpired && tel.isNotBlank()) {
            val streak = (cmccAppDeadStreakByPhone[tel] ?: 0) + 1
            cmccAppDeadStreakByPhone[tel] = streak
            if (streak >= 3) {
                recordCmccRiskBlock(tel, "session-dead")
            }
        }
        if (!flowRes.ok || flowRspBody == null) {
            return QueryResult.Error(
                message = "移动 App 余量查询失败：${flowRes.errorMessage}",
                authExpired = flowRes.sessionExpired,
                rawDiagnostic = diagnostics.toString().trim()
            )
        }
        if (tel.isNotBlank()) {
            cmccAppDeadStreakByPhone.remove(tel)
        }

        val items = mutableListOf<SubPackageItem>()
        val nativeVoiceRemain = parseCmccAppPlanRemainRows(flowRspBody, items)
        var parsed = if (items.isNotEmpty()) {
            ParsedMobileData(
                packageName = "",
                items = items,
                summaryUsedMb = -1.0,
                summaryRemainMb = -1.0,
                summaryTotalMb = -1.0,
                voiceRemainMinutes = nativeVoiceRemain
            )
        } else {
            extractMobileFlowFromJson(flowRspBody)
        }
        if (nativeVoiceRemain >= 0.0 && parsed.voiceRemainMinutes < 0.0) {
            parsed = parsed.copy(voiceRemainMinutes = nativeVoiceRemain)
        }

        val nowMeta = System.currentTimeMillis()
        val assetCfg = MultiCarrierRepository.currentAssetPolicyConfig()
        val metaTtl = resolveMetaCacheTtlMs()
        val cachedMeta = cmccAppMetaCache[account.id]?.takeIf {
            nowMeta - it.fetchedAt < metaTtl &&
                it.packageName.isNotBlank() && it.balanceText != "-"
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
                    val realFeeRes = executeCmccAppBizQuery(CMCC_APP_PATH_FEE_REAL, bizEnvelope, xk, sessionCookie, resolvedUa, diagnostics)
                    if (realFeeRes.updatedCookie.isNotBlank()) sessionCookie = realFeeRes.updatedCookie
                    val feeParsed = realFeeRes.rspBody?.let { parseShopBalanceText(it) } ?: "-"
                    if (feeParsed != "-") {
                        balText = feeParsed
                    } else {
                        val feeRes = executeCmccAppBizQuery(CMCC_APP_PATH_FEE, bizEnvelope, xk, sessionCookie, resolvedUa, diagnostics)
                        if (feeRes.updatedCookie.isNotBlank()) sessionCookie = feeRes.updatedCookie
                        feeRes.rspBody?.let { feeObj ->
                            val fallbackFee = parseShopBalanceText(feeObj)
                            if (fallbackFee != "-") balText = fallbackFee
                        }
                    }
                }
            }
            if (assetCfg.queryPoints) {
                runCatching {
                    val ptsRes = executeCmccAppBizQuery(CMCC_APP_PATH_POINTS, bizEnvelope, xk, sessionCookie, resolvedUa, diagnostics)
                    ptsRes.rspBody?.let { ptsObj ->
                        val pStr = parseShopPointsText(ptsObj)
                        if (pStr != "-") ptsText = pStr
                    }
                }
            }
            runCatching {
                val userPlanRes = executeCmccAppBizQuery(CMCC_H5_PATH_USER_PLAN, bizEnvelope, xk, sessionCookie, resolvedUa, diagnostics)
                if (userPlanRes.updatedCookie.isNotBlank()) sessionCookie = userPlanRes.updatedCookie
                userPlanRes.rspBody?.let { pObj ->
                    val detectedPlan = parseCmccUserPlanName(pObj)
                    if (detectedPlan.isNotBlank()) pkgName = detectedPlan
                }
                if (pkgName.isBlank()) {
                    val userRes = executeCmccAppBizQuery(CMCC_APP_PATH_USER, bizEnvelope, xk, sessionCookie, resolvedUa, diagnostics)
                    userRes.rspBody?.let { uObj ->
                        val userInfo = uObj.optJSONObject("userInfo") ?: uObj
                        val detectedPkg = extractShopPackageName(userInfo).ifBlank { extractPackageNameFromJson(userInfo) }
                        if (detectedPkg.isNotBlank()) pkgName = detectedPkg
                    }
                }
            }
            if (pkgName.isNotBlank() && balText != "-") {
                cmccAppMetaCache[account.id] = CachedShopMeta(
                    packageName = pkgName,
                    balanceText = balText,
                    pointsText = ptsText,
                    fetchedAt = nowMeta
                )
            }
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
        val validityDays = cmccAppValidityTermByPhone[tel]?.let { term ->
            val leftMs = term - System.currentTimeMillis()
            if (leftMs > 0L) (leftMs / 86_400_000L).toInt().coerceAtLeast(1) else null
        }
        val summarySuffix = if (validityDays != null) " · 凭证余${validityDays}天" else ""
        return QueryResult.Success(
            buildSnapshot(
                accountId = account.id,
                parsed = parsed,
                updatedCookie = diffCookie(account.cookie, sessionCookie),
                rawSummary = "Mobile App长效 (${parsed.items.size}项$summarySuffix)"
            )
        )
    }

    internal fun extractMobileFlowFromJsonInternal(root: JSONObject): ParsedMobileData =
        extractMobileFlowFromJson(root)

    internal fun buildSnapshotInternal(
        accountId: String,
        parsed: ParsedMobileData,
        updatedCookie: String?,
        rawSummary: String
    ): FlowSnapshot = buildSnapshot(accountId, parsed, updatedCookie, rawSummary)

    internal fun parseCmccAppPlanRemainRowsInternal(rspBody: JSONObject, out: MutableList<SubPackageItem>): Double =
        parseCmccAppPlanRemainRows(rspBody, out)

    internal fun parseCmccAppPlanRemainRowsForTest(rspBody: JSONObject, out: MutableList<SubPackageItem>): Double =
        parseCmccAppPlanRemainRows(rspBody, out)

    // Official CMCC newPlanRemainQry unit table (Module 58735): 01=分钟, 02=条, 03=MB, 04=GB, 05=次, 06=天
    private val CMCC_H5_NON_FLOW_UNITS = setOf("01", "1", "02", "2", "05", "5", "06", "6")
    private val CMCC_EXPLICIT_NON_FLOW_CODES = setOf("01", "02", "05", "06", "voice", "call", "sms", "mms", "point", "fee")

    private fun parseH5UnitAmountToMb(rawVal: Any?, unitCode: String): Double {
        if (rawVal == null) return -1.0
        val str = when (rawVal) {
            is JSONObject -> optText(rawVal, "value", "num", "amount")
            else -> rawVal.toString().trim()
        }
        if (str.isEmpty() || str.equals("null", ignoreCase = true) || str == "--" || str.equals("N", ignoreCase = true)) {
            return -1.0
        }
        val effectiveUnit = when {
            rawVal is JSONObject && optText(rawVal, "unit").isNotBlank() -> optText(rawVal, "unit")
            else -> unitCode
        }.trim().uppercase(Locale.ROOT)
        if (effectiveUnit in CMCC_H5_NON_FLOW_UNITS || FlowCalculator.isNonTrafficUnit(effectiveUnit)) {
            return -1.0
        }
        val numMatch = Regex("[-+]?\\d+(?:\\.\\d+)?").find(str) ?: return -1.0
        val num = numMatch.value.toDoubleOrNull()?.coerceAtLeast(0.0) ?: return -1.0
        val upperStr = str.uppercase(Locale.ROOT)
        return when {
            upperStr.endsWith("TB") || effectiveUnit == "TB" -> num * 1024.0 * 1024.0
            upperStr.endsWith("GB") || upperStr.endsWith("G") || effectiveUnit == "04" || effectiveUnit == "GB" || effectiveUnit == "G" -> num * 1024.0
            upperStr.endsWith("KB") || upperStr.endsWith("K") || effectiveUnit == "KB" || effectiveUnit == "K" -> num / 1024.0
            upperStr.endsWith("MB") || upperStr.endsWith("M") || effectiveUnit == "03" || effectiveUnit == "MB" || effectiveUnit == "M" -> num
            else -> num
        }
    }

    private fun resolveH5FlowTypeLabel(flowType: String): String = when (flowType.trim()) {
        "0" -> "国内通用流量"
        "1" -> "国内定向流量"
        "2" -> "国内其他流量"
        "3" -> "WLAN流量"
        else -> flowType.trim()
    }

    private fun resolveH5FlowCategory(title: String, flowType: String, isUnlimited: Boolean): BucketCategory {
        if (isUnlimited) return BucketCategory.UNLIMITED
        val ft = flowType.trim()
        if (title.contains("定向") || title.contains("专属") || title.contains("免流")) return BucketCategory.DIRECT
        return when (ft) {
            "0" -> classifyMobileCategory(title, ft, false)
            "1" -> if (title.contains("通用")) BucketCategory.DOMESTIC else BucketCategory.DIRECT
            "2", "3" -> classifyMobileCategory(title, ft, false)
            else -> classifyMobileCategory(title, ft, false)
        }
    }

    private fun parseCmccAppPlanRemainRows(rspBody: JSONObject, out: MutableList<SubPackageItem>): Double {
        val qryRes = rspBody.optJSONObject("newPlanRemainQryRes") ?: rspBody
        val listSections = mutableListOf<JSONObject>()
        when (val listNode = qryRes.opt("planRemianFlowListRes")) {
            is JSONObject -> listSections += listNode
            is JSONArray -> {
                for (sIdx in 0 until listNode.length()) {
                    listNode.optJSONObject(sIdx)?.let { listSections += it }
                }
            }
        }

        val added = mutableListOf<SubPackageItem>()
        for (section in listSections) {
            val sectionUnit = optText(section, "unit")
            val rows = section.optJSONArray("planRemianFlowRes") ?: continue
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val flowType = optText(row, "flowtype", "flowType", "resourcesCode")
                val rowResCode = optText(row, "resourcesCode", "resCode", "resType").trim().lowercase(Locale.ROOT)
                if (rowResCode in CMCC_EXPLICIT_NON_FLOW_CODES) continue
                val groupUnit = optText(row, "unit").ifBlank { sectionUnit }
                val groupDesc = optText(row, "mealTypeDesc", "flowTypeDesc", "flowName", "secResourcesName", "resourcesName", "resName", "mealName")
                val defaultGroupLabel = resolveH5FlowTypeLabel(flowType).ifBlank { "移动套餐流量" }

                val countBeforeGroup = added.size
                val planInfoArr = row.optJSONArray("planRemianFlowInfoRes")
                if (planInfoArr != null && planInfoArr.length() > 0) {
                    for (pIdx in 0 until planInfoArr.length()) {
                        val planObj = planInfoArr.optJSONObject(pIdx) ?: continue
                        val planName = optText(planObj, "planName", "mealName", "resName")
                        val planUnit = optText(planObj, "unit").ifBlank { groupUnit }
                        val flowInfoArr = planObj.optJSONArray("flowInfoRes")
                        if (flowInfoArr != null && flowInfoArr.length() > 0) {
                            for (fIdx in 0 until flowInfoArr.length()) {
                                val flowObj = flowInfoArr.optJSONObject(fIdx) ?: continue
                                val flowName = optText(flowObj, "flowName", "resName", "title")
                                val leafTitle = when {
                                    planName.isNotBlank() && flowName.isNotBlank() && flowName != planName -> "$planName · $flowName"
                                    planName.isNotBlank() -> planName
                                    flowName.isNotBlank() -> flowName
                                    groupDesc.isNotBlank() -> groupDesc
                                    else -> defaultGroupLabel
                                }
                                val leafUnit = optText(flowObj, "unit").ifBlank { planUnit }
                                val flowResCode = optText(flowObj, "resourcesCode", "resCode", "resType").trim().lowercase(Locale.ROOT)
                                val flowHasTrafficWord = flowName.contains("流量") || flowName.contains("免流")
                                if (leafUnit.trim() in CMCC_H5_NON_FLOW_UNITS ||
                                    FlowCalculator.isNonTrafficUnit(leafUnit) ||
                                    flowResCode in CMCC_EXPLICIT_NON_FLOW_CODES ||
                                    FlowCalculator.isNonTrafficResourceTitle(flowName) ||
                                    FlowCalculator.isNonTrafficResourceTitle(leafTitle) ||
                                    (!flowHasTrafficWord && FlowCalculator.isNonTrafficResourceTitle(planName))
                                ) {
                                    continue
                                }
                                val totalRaw = firstPresentValue(flowObj, "totalRes", "flowSumNum")
                                val usedRaw = firstPresentValue(flowObj, "usedRes", "flowUsdNum")
                                val remainRaw = firstPresentValue(flowObj, "remainRes", "flowRemainNum")
                                val unlimitedToken = listOf(totalRaw, remainRaw).any {
                                    it?.toString()?.trim().equals("N", ignoreCase = true)
                                }
                                val totalMbRaw = parseH5UnitAmountToMb(totalRaw, leafUnit)
                                val usedMbRaw = parseH5UnitAmountToMb(usedRaw, leafUnit)
                                val remainMbRaw = parseH5UnitAmountToMb(remainRaw, leafUnit)
                                if (totalMbRaw < 0.0 && usedMbRaw < 0.0 && remainMbRaw < 0.0 && !unlimitedToken) continue
                                val usedMb = usedMbRaw.coerceAtLeast(0.0)
                                val totalMb = if (totalMbRaw >= 0.0) totalMbRaw else 0.0
                                val remainMb = when {
                                    unlimitedToken -> 0.0
                                    remainMbRaw >= 0.0 -> remainMbRaw
                                    totalMb > 0.0 -> max(0.0, totalMb - usedMb)
                                    else -> 0.0
                                }
                                val isUnlimited = unlimitedToken || isUnlimitedMobileItem(leafTitle, flowType, flowObj, totalMb, remainMb)
                                val cat = resolveH5FlowCategory(leafTitle, flowType, isUnlimited)
                                added += SubPackageItem(
                                    title = leafTitle,
                                    category = cat,
                                    usedMb = round4(usedMb),
                                    remainMb = round4(if (isUnlimited) 0.0 else remainMb),
                                    totalMb = round4(if (isUnlimited) usedMb else max(totalMb, usedMb + remainMb)),
                                    isUnlimited = isUnlimited
                                )
                            }
                        } else {
                            val planTitle = planName.ifBlank { groupDesc }.ifBlank { defaultGroupLabel }
                            val planResCode = optText(planObj, "resourcesCode", "resCode", "resType").trim().lowercase(Locale.ROOT)
                            if (planUnit.trim() in CMCC_H5_NON_FLOW_UNITS ||
                                FlowCalculator.isNonTrafficUnit(planUnit) ||
                                planResCode in CMCC_EXPLICIT_NON_FLOW_CODES ||
                                FlowCalculator.isNonTrafficResourceTitle(planName) ||
                                FlowCalculator.isNonTrafficResourceTitle(planTitle)
                            ) {
                                continue
                            }
                            val totalRaw = firstPresentValue(planObj, "totalRes", "flowSumNum")
                            val usedRaw = firstPresentValue(planObj, "usedRes", "flowUsdNum")
                            val remainRaw = firstPresentValue(planObj, "remainRes", "flowRemainNum")
                            val unlimitedToken = listOf(totalRaw, remainRaw).any {
                                it?.toString()?.trim().equals("N", ignoreCase = true)
                            }
                            val totalMbRaw = parseH5UnitAmountToMb(totalRaw, planUnit)
                            val usedMbRaw = parseH5UnitAmountToMb(usedRaw, planUnit)
                            val remainMbRaw = parseH5UnitAmountToMb(remainRaw, planUnit)
                            if (totalMbRaw < 0.0 && usedMbRaw < 0.0 && remainMbRaw < 0.0 && !unlimitedToken) continue
                            val usedMb = usedMbRaw.coerceAtLeast(0.0)
                            val totalMb = if (totalMbRaw >= 0.0) totalMbRaw else 0.0
                            val remainMb = when {
                                unlimitedToken -> 0.0
                                remainMbRaw >= 0.0 -> remainMbRaw
                                totalMb > 0.0 -> max(0.0, totalMb - usedMb)
                                else -> 0.0
                            }
                            val isUnlimited = unlimitedToken || isUnlimitedMobileItem(planTitle, flowType, planObj, totalMb, remainMb)
                            val cat = resolveH5FlowCategory(planTitle, flowType, isUnlimited)
                            added += SubPackageItem(
                                title = planTitle,
                                category = cat,
                                usedMb = round4(usedMb),
                                remainMb = round4(if (isUnlimited) 0.0 else remainMb),
                                totalMb = round4(if (isUnlimited) usedMb else max(totalMb, usedMb + remainMb)),
                                isUnlimited = isUnlimited
                            )
                        }
                    }
                }

                // Only emit group summary when no child plan/flow leaves were produced
                if (added.size == countBeforeGroup) {
                    val title = when {
                        groupDesc.isNotBlank() && flowType.isNotBlank() && !groupDesc.contains(flowType) -> "$groupDesc ($flowType)"
                        groupDesc.isNotBlank() -> groupDesc
                        else -> defaultGroupLabel
                    }
                    if (groupUnit.trim() in CMCC_H5_NON_FLOW_UNITS ||
                        FlowCalculator.isNonTrafficUnit(groupUnit) ||
                        rowResCode in CMCC_EXPLICIT_NON_FLOW_CODES ||
                        FlowCalculator.isNonTrafficResourceTitle(groupDesc) ||
                        FlowCalculator.isNonTrafficResourceTitle(title)
                    ) {
                        continue
                    }
                    val totalMbRaw = parseH5UnitAmountToMb(firstPresentValue(row, "flowSumNum", "totalRes"), groupUnit)
                    val usedMbRaw = parseH5UnitAmountToMb(firstPresentValue(row, "flowUsdNum", "usedRes"), groupUnit)
                    val remainMbRaw = parseH5UnitAmountToMb(firstPresentValue(row, "flowRemainNum", "remainRes"), groupUnit)
                    if (totalMbRaw < 0.0 && usedMbRaw < 0.0 && remainMbRaw < 0.0) continue
                    val totalMb = totalMbRaw.coerceAtLeast(0.0)
                    val usedMb = usedMbRaw.coerceAtLeast(0.0)
                    val remainMb = if (remainMbRaw >= 0.0) remainMbRaw else max(0.0, totalMb - usedMb)
                    val isUnlimited = isUnlimitedMobileItem(title, flowType, row, totalMb, remainMb)
                    val cat = resolveH5FlowCategory(title, flowType, isUnlimited)
                    added += SubPackageItem(
                        title = title,
                        category = cat,
                        usedMb = round4(usedMb),
                        remainMb = round4(if (isUnlimited) 0.0 else remainMb),
                        totalMb = round4(if (isUnlimited) usedMb else max(totalMb, usedMb + remainMb)),
                        isUnlimited = isUnlimited
                    )
                }
            }
        }
        if (added.isNotEmpty()) {
            out.addAll(added)
        }

        // Parse voice minutes from planRemianVoiceListRes.planRemianVoiceInfoRes[] (object or array section)
        val voiceSections = mutableListOf<JSONObject>()
        when (val voiceNode = qryRes.opt("planRemianVoiceListRes")) {
            is JSONObject -> voiceSections += voiceNode
            is JSONArray -> {
                for (vSecIdx in 0 until voiceNode.length()) {
                    voiceNode.optJSONObject(vSecIdx)?.let { voiceSections += it }
                }
            }
        }
        if (voiceSections.isEmpty()) return -1.0
        var voiceRemainSum = -1.0
        for (vSec in voiceSections) {
            val voiceRows = vSec.optJSONArray("planRemianVoiceInfoRes") ?: continue
            for (i in 0 until voiceRows.length()) {
                val vRow = voiceRows.optJSONObject(i) ?: continue
                val rem = vRow.optString("voiceRemainNum", "").toDoubleOrNull()
                    ?: run {
                        val sum = vRow.optString("voiceSumNum", "").toDoubleOrNull()
                        val usd = vRow.optString("voiceUsdNum", "").toDoubleOrNull()
                        if (sum != null && usd != null) max(0.0, sum - usd) else null
                    }
                if (rem != null && rem >= 0.0) {
                    voiceRemainSum = if (voiceRemainSum < 0.0) rem else voiceRemainSum + rem
                }
            }
        }
        return voiceRemainSum
    }

    internal fun resolveCmccAppUaForTest(envObj: JSONObject, customUa: String = ""): String {
        val cleanCustom = customUa.trim()
        if (cleanCustom.isNotBlank()) return cleanCustom
        val cv = envObj.optString("cv", "").trim().ifBlank { "12.5.5" }
        val sv = envObj.optString("sv", "").trim().ifBlank { "26.1" }
        val st = envObj.optString("st", "2").trim()
        return if (st == "1") {
            "ChinaMobile/$cv (Linux; Android $sv)"
        } else {
            "ChinaMobile/$cv (iPhone; iOS $sv; Scale/3.00)"
        }
    }

    internal fun checkCmccRiskBlocked(
        tel: String,
        nowMillis: Long = System.currentTimeMillis()
    ): String? {
        if (tel.isBlank()) return null
        val entry = cmccAppRiskBlockedUntil[tel]
        if (entry != null) {
            val remainMs = entry.first - nowMillis
            if (remainMs > 0L) {
                val mins = ((remainMs + 59_999L) / 60_000L).coerceAtLeast(1L)
                return "${entry.second}（风控保护静默中，约 ${mins} 分钟后重试，避免触发人脸校验）"
            } else {
                cmccAppRiskBlockedUntil.remove(tel)
            }
        }
        val lastMint = cmccAppLastMintMillisByPhone[tel]
        if (lastMint != null) {
            val elapsed = nowMillis - lastMint
            if (elapsed in 0L until CMCC_MIN_MINT_INTERVAL_MS) {
                val remainSec = ((CMCC_MIN_MINT_INTERVAL_MS - elapsed + 999L) / 1000L).coerceAtLeast(1L)
                return "233031防风控冷却中（距上次App现签不足65秒，请${remainSec}秒后再试）"
            }
        }
        return null
    }

    internal fun recordCmccMintSuccessForTest(tel: String, atMillis: Long = System.currentTimeMillis()) {
        if (tel.isNotBlank()) {
            cmccAppLastMintMillisByPhone[tel] = atMillis
        }
    }

    internal fun clearCmccRiskStateForTest() {
        cmccAppRiskBlockedUntil.clear()
        cmccAppLastMintMillisByPhone.clear()
    }

    private fun recordCmccRiskBlock(tel: String, code: String) {
        if (tel.isBlank()) return
        val durationMs = when (code) {
            "214103" -> 24 * 3_600_000L
            "session-dead" -> 6 * 3_600_000L
            "214100", "213245" -> 2 * 3_600_000L
            "233031" -> 10 * 60_000L
            else -> return
        }
        cmccAppRiskBlockedUntil[tel] = (System.currentTimeMillis() + durationMs) to code
    }

    private fun cmccAppAutoLogin(
        envelopeJson: String,
        tel: String,
        xk: String,
        customLoginPath: String,
        userAgent: String,
        diagnostics: StringBuilder
    ): CmccAutoLoginResult {
        checkCmccRiskBlocked(tel)?.let { blockedMsg ->
            diagnostics.appendLine("cmcc_app.autoLogin.skipped: $blockedMsg")
            return CmccAutoLoginResult.RateLimited(blockedMsg)
        }
        val pathsToTry = buildList {
            if (customLoginPath.startsWith("/biz-orange/") && customLoginPath.endsWith("/autoLogin")) {
                add(customLoginPath)
            }
            add(CMCC_APP_PATH_AUTOLOGIN)
            add(CMCC_APP_PATH_ONEKEY_AUTOLOGIN)
            add("/biz-orange/DN/uamrandcodelogin/autoLogin")
            add("/biz-orange/DN/uamonekeylogin/autoLogin")
            add("/biz-orange/LN/realPersonAuthentication/autoLogin")
        }.distinct()
        var lastResult: CmccAutoLoginResult = CmccAutoLoginResult.Failed("未知错误")
        for ((idx, loginPath) in pathsToTry.withIndex()) {
            val attempt = executeCmccAppAutoLoginPath(loginPath, envelopeJson, tel, xk, userAgent, diagnostics)
            when (attempt) {
                is CmccAutoLoginResult.Success,
                is CmccAutoLoginResult.RateLimited -> return attempt
                is CmccAutoLoginResult.AuthRejected -> {
                    lastResult = attempt
                    // Do not spam fallback login endpoints on explicit single-device kick (420000) or expired ticket (213245)
                    if (attempt.message.startsWith("420000") || attempt.message.startsWith("213245")) {
                        return attempt
                    }
                    if (idx == pathsToTry.lastIndex) return attempt
                }
                is CmccAutoLoginResult.Failed -> return attempt
            }
        }
        return lastResult
    }

    private fun executeCmccAppAutoLoginPath(
        loginPath: String,
        envelopeJson: String,
        tel: String,
        xk: String,
        userAgent: String,
        diagnostics: StringBuilder
    ): CmccAutoLoginResult {
        synchronized(cmccAutoLoginLock) {
            val nowElapsed = android.os.SystemClock.elapsedRealtime()
            val waitMs = lastCmccAutoLoginMillis + CMCC_AUTOLOGIN_MIN_SPACING_MS - nowElapsed
            if (waitMs > 0L) {
                try {
                    Thread.sleep(waitMs)
                } catch (_: InterruptedException) {
                }
            }
            return try {
                val encBody = cmccAesEncrypt(envelopeJson, CMCC_LOGIN_REQ_KEY, CMCC_LOGIN_IV)
                // autoLogin requires Cookie header matching the JSESSIONID concatenated in x-sign (else 950102)
                val placeholderSid = java.util.UUID.randomUUID().toString()
                val headers = buildCmccSignedHeaders(
                    host = CMCC_APP_LOGIN_HOST,
                    path = loginPath,
                    envelopeStr = envelopeJson,
                    xk = xk,
                    sid = placeholderSid,
                    qen = "14",
                    userAgent = userAgent
                )
                val reqBuilder = Request.Builder()
                    .url("https://$CMCC_APP_LOGIN_HOST$loginPath")
                    .post(encBody.toRequestBody(CMCC_APP_MEDIA_TYPE))
                    .header("Cookie", "JSESSIONID=$placeholderSid; UID=placeholder")
                headers.forEach { (k, v) -> reqBuilder.header(k, v) }

                cmccAppHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    lastCmccAutoLoginMillis = android.os.SystemClock.elapsedRealtime()
                    val respText = resp.body?.string().orEmpty()
                    val plainText = cmccAesDecrypt(respText, CMCC_LOGIN_RESP_KEY, CMCC_LOGIN_IV) ?: "{}"
                    diagnostics.appendLine("cmcc_app.${loginPath.substringBeforeLast('/').substringAfterLast('/')}(${resp.code}): ${plainText.take(260)}")
                    val out = runCatching { JSONObject(plainText) }.getOrNull() ?: JSONObject()
                    val code = out.optString("retCode", "")
                    val desc = out.optString("retDesc", "")
                    if (code == "000000") {
                        cmccAppRiskBlockedUntil.remove(tel)
                        val validity = out.optJSONObject("rspBody")?.optLong("validityTerm", 0L) ?: 0L
                        if (validity > 0L && tel.isNotBlank()) {
                            cmccAppValidityTermByPhone[tel] = validity
                        }
                        val cookie = extractCmccAppSessionCookie(resp.headers("Set-Cookie"))
                        if (cookie.isBlank()) {
                            CmccAutoLoginResult.Failed("autoLogin 未返回 JSESSIONID/ticketID")
                        } else {
                            if (tel.isNotBlank()) {
                                cmccAppLastMintMillisByPhone[tel] = System.currentTimeMillis()
                            }
                            CmccAutoLoginResult.Success(cookie)
                        }
                    } else if (code == "420000") {
                        CmccAutoLoginResult.AuthRejected("420000 该号码已在其他设备登录，官方App与本工具互斥下线")
                    } else if (code == "213245") {
                        // Captured uamrandcodelogin envelopes embed a timestamp inside RSA reqBody.cellNum that ages out after days;
                        // try re-encrypting cellNum + sysTime once before declaring the ticket dead.
                        val refreshedEnv = if (tel.length == 11 && loginPath.contains("uamrandcodelogin", ignoreCase = true)) {
                            runCatching {
                                val clone = JSONObject(envelopeJson)
                                val rb = clone.optJSONObject("reqBody")
                                if (rb != null && !rb.has("__cellRefreshed")) {
                                    rb.put("cellNum", CmccAppDirectAuth.encryptPhone(tel))
                                    rb.put("sysTime", (System.currentTimeMillis() / 1000L).toString())
                                    clone.toString()
                                } else null
                            }.getOrNull()
                        } else null
                        if (refreshedEnv != null && refreshedEnv != envelopeJson && !envelopeJson.contains("__cellRefreshed")) {
                            val markedCheck = runCatching {
                                val c2 = JSONObject(refreshedEnv)
                                val encRetryBody = cmccAesEncrypt(c2.toString(), CMCC_LOGIN_REQ_KEY, CMCC_LOGIN_IV)
                                val retrySid = java.util.UUID.randomUUID().toString()
                                val retryHeaders = buildCmccSignedHeaders(
                                    host = CMCC_APP_LOGIN_HOST,
                                    path = loginPath,
                                    envelopeStr = c2.toString(),
                                    xk = xk,
                                    sid = retrySid,
                                    qen = "14",
                                    userAgent = userAgent
                                )
                                val retryReq = Request.Builder()
                                    .url("https://$CMCC_APP_LOGIN_HOST$loginPath")
                                    .post(encRetryBody.toRequestBody(CMCC_APP_MEDIA_TYPE))
                                    .header("Cookie", "JSESSIONID=$retrySid")
                                retryHeaders.forEach { (k, v) -> retryReq.header(k, v) }
                                cmccAppHttpClient.newCall(retryReq.build()).execute().use { r2 ->
                                    val r2Plain = cmccAesDecrypt(r2.body?.string().orEmpty(), CMCC_LOGIN_RESP_KEY, CMCC_LOGIN_IV) ?: "{}"
                                    diagnostics.appendLine("cmcc_app.autoLogin.reEncryptCell(${r2.code}): ${r2Plain.take(200)}")
                                    val r2Json = runCatching { JSONObject(r2Plain) }.getOrNull()
                                    if (r2Json?.optString("retCode") == "000000") {
                                        extractCmccAppSessionCookie(r2.headers("Set-Cookie")).takeIf { it.isNotBlank() }
                                    } else null
                                }
                            }.getOrNull()
                            if (!markedCheck.isNullOrBlank()) {
                                cmccAppRiskBlockedUntil.remove(tel)
                                if (tel.isNotBlank()) cmccAppLastMintMillisByPhone[tel] = System.currentTimeMillis()
                                return CmccAutoLoginResult.Success(markedCheck)
                            }
                        }
                        recordCmccRiskBlock(tel, code)
                        CmccAutoLoginResult.AuthRejected("213245 App登录票据已失效，请重新获取验证码或抓包更新")
                    } else if (code == "214100" || code == "214103") {
                        recordCmccRiskBlock(tel, code)
                        CmccAutoLoginResult.RateLimited("$code 触发官方安全风控，已暂停自动续期避免触发人脸校验")
                    } else if (code == "233031" || Regex("频繁|繁忙|稍后|超时|限制|风控").containsMatchIn(desc)) {
                        if (code == "233031") recordCmccRiskBlock(tel, "233031")
                        CmccAutoLoginResult.RateLimited("$code $desc".trim())
                    } else {
                        CmccAutoLoginResult.AuthRejected("$code $desc".trim())
                    }
                }
            } catch (e: Exception) {
                lastCmccAutoLoginMillis = android.os.SystemClock.elapsedRealtime()
                diagnostics.appendLine("cmcc_app.autoLogin.err: ${e.message}")
                CmccAutoLoginResult.Failed(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    private fun executeCmccAppRefreshSession(
        bizEnvelope: String,
        xk: String,
        cookie: String,
        userAgent: String,
        diagnostics: StringBuilder
    ): CmccBizQueryResult {
        return try {
            val sid = HttpClientProvider.extractCookieValue(cookie, "JSESSIONID").orEmpty()
            val encBody = cmccAesEncrypt(bizEnvelope, CMCC_LOGIN_REQ_KEY, CMCC_LOGIN_IV)
            val headers = buildCmccSignedHeaders(
                host = CMCC_APP_LOGIN_HOST,
                path = CMCC_APP_PATH_REFRESH,
                envelopeStr = bizEnvelope,
                xk = xk,
                sid = sid.ifBlank { "null" },
                qen = "14",
                userAgent = userAgent
            )
            val reqBuilder = Request.Builder()
                .url("https://$CMCC_APP_LOGIN_HOST$CMCC_APP_PATH_REFRESH")
                .post(encBody.toRequestBody(CMCC_APP_MEDIA_TYPE))
            if (cookie.isNotBlank()) reqBuilder.header("Cookie", cookie)
            headers.forEach { (k, v) -> reqBuilder.header(k, v) }

            cmccAppHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val mergedRespCookie = if (resp.headers("Set-Cookie").isNotEmpty()) {
                    HttpClientProvider.mergeCookies(cookie, resp.headers("Set-Cookie"))
                } else {
                    ""
                }
                val respText = resp.body?.string().orEmpty()
                val plainText = cmccAesDecrypt(respText, CMCC_LOGIN_RESP_KEY, CMCC_LOGIN_IV)
                diagnostics.appendLine("cmcc_app.refreshSession(${resp.code}): ${(plainText ?: respText).take(220)}")
                val out = plainText?.let { runCatching { JSONObject(it) }.getOrNull() }
                val code = out?.optString("retCode", "").orEmpty()
                CmccBizQueryResult(
                    ok = code == "000000",
                    rspBody = out?.optJSONObject("rspBody"),
                    updatedCookie = mergedRespCookie,
                    errorMessage = if (code == "000000") "" else "${code} ${out?.optString("retDesc", "").orEmpty()}".trim()
                )
            }
        } catch (e: Exception) {
            diagnostics.appendLine("cmcc_app.refreshSession.err: ${e.message}")
            CmccBizQueryResult(ok = false, errorMessage = e.message ?: e.javaClass.simpleName)
        }
    }

    internal data class CmccBizQueryResult(
        val ok: Boolean,
        val sessionExpired: Boolean = false,
        val rspBody: JSONObject? = null,
        val updatedCookie: String = "",
        val errorMessage: String = ""
    )

    private fun executeCmccAppBizQuery(
        path: String,
        bizEnvelope: String,
        xk: String,
        cookie: String,
        userAgent: String,
        diagnostics: StringBuilder
    ): CmccBizQueryResult {
        return try {
            val sid = HttpClientProvider.extractCookieValue(cookie, "JSESSIONID").orEmpty()
            val encBody = cmccAesEncrypt(bizEnvelope, CMCC_BIZ_REQ_KEY, CMCC_BIZ_IV)
            val headers = buildCmccSignedHeaders(
                host = CMCC_APP_BIZ_HOST,
                path = path,
                envelopeStr = bizEnvelope,
                xk = xk,
                sid = sid,
                qen = "2",
                userAgent = userAgent
            )
            val reqBuilder = Request.Builder()
                .url("https://$CMCC_APP_BIZ_HOST$path")
                .post(encBody.toRequestBody(CMCC_APP_MEDIA_TYPE))
                .header("Cookie", cookie)
            headers.forEach { (k, v) -> reqBuilder.header(k, v) }

            cmccAppHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val mergedRespCookie = if (resp.headers("Set-Cookie").isNotEmpty()) {
                    HttpClientProvider.mergeCookies(cookie, resp.headers("Set-Cookie"))
                } else {
                    ""
                }
                val respText = resp.body?.string().orEmpty()
                val plainText = cmccAesDecrypt(respText, CMCC_BIZ_RESP_KEY, CMCC_BIZ_IV)
                val shortPath = path.substringAfterLast('/')
                diagnostics.appendLine("cmcc_app.$shortPath(${resp.code}): ${(plainText ?: respText).take(260)}")
                if (plainText == null) {
                    return CmccBizQueryResult(ok = false, updatedCookie = mergedRespCookie, errorMessage = "响应解密失败(HTTP ${resp.code})")
                }
                val out = runCatching { JSONObject(plainText) }.getOrNull()
                    ?: return CmccBizQueryResult(ok = false, updatedCookie = mergedRespCookie, errorMessage = "响应非 JSON")
                val code = out.optString("retCode", "")
                val desc = out.optString("retDesc", "")
                val expiredCodes = setOf("410000", "400001", "400006", "8051", "8052", "6001")
                val expiredHints = listOf("请重新登录", "重新登录", "未进行任何操作", "会话已失效", "请先登录", "凭据已失效")
                when {
                    code in expiredCodes || expiredHints.any { desc.contains(it) } ->
                        CmccBizQueryResult(ok = false, sessionExpired = true, updatedCookie = mergedRespCookie, errorMessage = "$code $desc".trim())
                    code == "000000" ->
                        CmccBizQueryResult(ok = true, rspBody = out.optJSONObject("rspBody") ?: out, updatedCookie = mergedRespCookie)
                    else ->
                        CmccBizQueryResult(ok = false, updatedCookie = mergedRespCookie, errorMessage = "$code $desc".trim())
                }
            }
        } catch (e: Exception) {
            diagnostics.appendLine("cmcc_app.${path.substringAfterLast('/')}.err: ${e.message}")
            CmccBizQueryResult(ok = false, errorMessage = e.message ?: e.javaClass.simpleName)
        }
    }

    private fun buildCmccSignedHeaders(
        host: String,
        path: String,
        envelopeStr: String,
        xk: String,
        sid: String,
        qen: String,
        userAgent: String = CMCC_APP_UA
    ): Map<String, String> {
        val now = System.currentTimeMillis().toString()
        val nonce = buildString(8) {
            repeat(8) { append(cmccAppRandom.nextInt(10)) }
        }
        val token = cmccAesEncrypt("${xk}_${path}_${now}_${nonce}", CMCC_BIZ_REQ_KEY, CMCC_BIZ_IV)
        return mapOf(
            "Content-Type" to "application/Json",
            "User-Agent" to userAgent,
            "x-qen" to qen,
            "x-time" to now,
            "x-nonce" to nonce,
            "xs" to cmccMd5("https://$host${path}_${envelopeStr}_$CMCC_APP_SALT"),
            "x-token" to token,
            "x-sign" to cmccMd5("${token}_${now}_${nonce}_${sid}")
        )
    }

    private fun extractCmccAppSessionCookie(setCookies: List<String>): String {
        val merged = CmccAppDirectAuth.mergeAppCookie("", setCookies)
        return if (merged.contains("JSESSIONID=")) merged else ""
    }

    private fun cmccMd5(text: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun cmccAesEncrypt(plain: String, key: String, iv: String): String =
        aesCbcB64EncryptJvm(plain, key, iv)

    internal fun encryptCmccAppEnvelopeForTest(plainJson: String): String =
        cmccAesEncrypt(plainJson, CMCC_LOGIN_REQ_KEY, CMCC_LOGIN_IV)

    private fun cmccAesDecrypt(text: String, key: String, iv: String): String? =
        aesCbcB64DecryptJvm(text, key, iv)

    // endregion

    // region China Mobile wx.10086 H5-App Gateway (h.app.coc.10086.cn)

    internal fun stripH5GatewayDeadCookies(cookie: String): String {
        if (cookie.isBlank()) return ""
        return cookie.split(';')
            .map { it.trim() }
            .filter { part ->
                val name = part.substringBefore('=').trim()
                part.contains('=') &&
                    !name.equals("JSESSIONID", ignoreCase = true) &&
                    !name.equals("telNum", ignoreCase = true)
            }
            .joinToString("; ")
    }

    internal fun isCmccH5GatewayAccount(account: CarrierAccount): Boolean {
        val cookie = account.cookie
        val hasH5Session = cookie.contains("JSESSIONID=", ignoreCase = false) &&
            !cookie.contains("jsessionid-cmcc", ignoreCase = true)
        val rawExtra = account.extraJson.trim()
        if (rawExtra.startsWith("{")) {
            val flag = runCatching { JSONObject(rawExtra).optBoolean("mobileH5Gateway", false) }.getOrDefault(false)
            if (flag) return hasH5Session
        }
        return hasH5Session &&
            cookie.contains("telNum=", ignoreCase = false) &&
            tryParseCmccAutoLoginEnvelope(account.token) == null
    }

    internal fun buildCmccH5EnvelopeJson(
        phone: String,
        xk: String,
        prov: String = "100",
        city: String = "0000",
        reqBody: JSONObject,
        ak: String? = null
    ): String {
        val cleanPhone = phone.trim().ifBlank { "99999999999" }
        return JSONObject().apply {
            put("cid", "0")
            put("en", "0")
            put("t", "0")
            put("sn", "0")
            put("cv", "0")
            put("st", "0")
            put("sv", "0")
            put("sp", "0")
            put("xk", xk)
            if (ak != null) {
                put("ak", ak)
            }
            put("xc", "web")
            put("imei", "")
            put("nt", "")
            put("sb", "")
            put("prov", prov.ifBlank { "100" })
            put("city", city.ifBlank { "0000" })
            put("tel", cleanPhone)
            put("reqBody", reqBody)
        }.toString()
    }

    internal fun encryptCmccH5Body(plainText: String): String =
        aesCbcB64EncryptJvm(plainText, CMCC_H5_REQ_KEY, CMCC_H5_IV)

    internal fun decryptCmccH5Response(rawBody: String): String? {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return null
        val cipherB64 = if (trimmed.startsWith("{")) {
            runCatching { JSONObject(trimmed).optString("body", "") }.getOrDefault("")
        } else {
            trimmed
        }
        if (cipherB64.isBlank()) return null
        return aesCbcB64DecryptJvm(cipherB64, CMCC_H5_RESP_KEY, CMCC_H5_IV)
    }

    internal fun buildCmccH5SignedHeaders(
        path: String,
        xk: String,
        jsessionId: String? = null,
        fixedTime: String? = null,
        fixedNonce: String? = null
    ): Map<String, String> {
        val now = fixedTime ?: System.currentTimeMillis().toString()
        val nonce = fixedNonce ?: buildString(8) {
            repeat(8) { append(cmccAppRandom.nextInt(10)) }
        }
        val traceTail = buildString(20) {
            repeat(20) { append(CMCC_H5_TRACE_CHARS[cmccAppRandom.nextInt(CMCC_H5_TRACE_CHARS.length)]) }
        }
        val xToken = encryptCmccH5Body("${xk}_${path}_${now}_${nonce}")
        val sidForSign = jsessionId?.trim()?.takeIf { it.isNotEmpty() } ?: "null"
        val xSign = cmccMd5("${xToken}_${now}_${nonce}_${sidForSign}")
        return mapOf(
            "User-Agent" to MOBILE_UA,
            "Accept" to "application/json, text/plain, */*",
            "Origin" to CMCC_H5_ORIGIN,
            "Referer" to CMCC_H5_REFERER,
            "x-time" to now,
            "x-nonce" to nonce,
            "x-token" to xToken,
            "x-sign" to xSign,
            "x-qen" to "1",
            "TRACE" to "${xk}_${path}_${now}_${traceTail}"
        )
    }

    internal fun executeCmccH5Request(
        path: String,
        plainEnvelope: String,
        xk: String,
        cookie: String
    ): Triple<Int, String, List<String>> {
        val sid = HttpClientProvider.extractCookieValue(cookie, "JSESSIONID")
        val encBody = encryptCmccH5Body(plainEnvelope)
        val headers = buildCmccH5SignedHeaders(path = path, xk = xk, jsessionId = sid)
        val reqBuilder = Request.Builder()
            .url("https://$CMCC_H5_HOST$path")
            .post(encBody.toRequestBody(CMCC_H5_FORM_MEDIA_TYPE))
        if (cookie.isNotBlank()) {
            reqBuilder.header("Cookie", cookie)
        }
        headers.forEach { (k, v) -> reqBuilder.header(k, v) }

        return cmccAppHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val decrypted = decryptCmccH5Response(raw) ?: raw
            Triple(resp.code, decrypted, resp.headers("Set-Cookie"))
        }
    }

    private fun executeCmccH5BizQuery(
        path: String,
        phone: String,
        xk: String,
        prov: String,
        city: String,
        cookie: String,
        diagnostics: StringBuilder
    ): CmccBizQueryResult {
        return try {
            val reqBody = JSONObject().apply {
                put("cellNum", phone)
                put("provinceCode", prov)
                put("cityCode", city)
            }
            val envelope = buildCmccH5EnvelopeJson(phone = phone, xk = xk, prov = prov, city = city, reqBody = reqBody)
            val (httpCode, plainText, setCookies) = executeCmccH5Request(path, envelope, xk, cookie)
            val mergedRespCookie = if (setCookies.isNotEmpty()) {
                HttpClientProvider.mergeCookies(cookie, setCookies)
            } else {
                ""
            }
            val shortPath = path.substringAfterLast('/')
            diagnostics.appendLine("cmcc_h5.$shortPath($httpCode): ${plainText.take(260)}")
            val out = runCatching { JSONObject(plainText) }.getOrNull()
                ?: return CmccBizQueryResult(ok = false, updatedCookie = mergedRespCookie, errorMessage = "响应非 JSON (HTTP $httpCode)")
            val code = out.optString("retCode", "")
            val desc = out.optString("retDesc", "")
            val expiredCodes = setOf("410000", "400001", "400006", "8051", "8052", "6001")
            val expiredHints = listOf("请重新登录", "重新登录", "未进行任何操作", "会话已失效", "请先登录", "凭据已失效", "null Cookie")
            when {
                code in expiredCodes || expiredHints.any { desc.contains(it, ignoreCase = true) } ->
                    CmccBizQueryResult(ok = false, sessionExpired = true, updatedCookie = mergedRespCookie, errorMessage = "$code $desc".trim())
                code == "000000" ->
                    CmccBizQueryResult(ok = true, rspBody = out.optJSONObject("rspBody") ?: out, updatedCookie = mergedRespCookie)
                else ->
                    CmccBizQueryResult(ok = false, updatedCookie = mergedRespCookie, errorMessage = "$code $desc".trim())
            }
        } catch (e: Exception) {
            diagnostics.appendLine("cmcc_h5.${path.substringAfterLast('/')}.err: ${e.message}")
            CmccBizQueryResult(ok = false, errorMessage = e.message ?: e.javaClass.simpleName)
        }
    }

    internal fun buildH5GatewayKeepAliveOutcome(
        initialCookie: String,
        latestCookie: String,
        localOk: Boolean,
        localSessionExpired: Boolean,
        flowResult: CmccBizQueryResult
    ): KeepAlivePingOutcome {
        val alive = flowResult.ok || (!flowResult.sessionExpired && localOk)
        val expired = !alive && (flowResult.sessionExpired || (!flowResult.ok && localSessionExpired))
        val note = when {
            flowResult.ok -> "微厅App网关"
            alive -> "微厅App网关(本地保活)"
            expired -> "微厅App网关过期"
            else -> "微厅App网关网络波动"
        }
        return KeepAlivePingOutcome(
            alive = alive,
            updatedCookie = diffCookie(initialCookie, latestCookie),
            ssoRenewed = latestCookie != initialCookie && latestCookie.isNotBlank(),
            channelNote = note,
            authExpired = expired
        )
    }

    private fun keepAliveCmccH5Gateway(account: CarrierAccount): KeepAlivePingOutcome {
        val extraObj = runCatching {
            val raw = account.extraJson.trim()
            if (raw.startsWith("{")) JSONObject(raw) else null
        }.getOrNull()
        val phone = account.phone.trim()
        val xk = extraObj?.optString("mobileH5Xk", "").orEmpty().trim().ifBlank { java.util.UUID.randomUUID().toString() }
        val prov = extraObj?.optString("provinceCode", "").orEmpty().trim().ifBlank { "100" }
        val city = extraObj?.optString("cityCode", "").orEmpty().trim().ifBlank { "0000" }
        if (phone.length != 11) {
            return KeepAlivePingOutcome(false, null, false, "微厅App网关缺少手机号")
        }
        val diagnostics = StringBuilder()
        var sessionCookie = account.cookie.trim()
        if (sessionCookie.contains("UID=") && sessionCookie.contains("ticketID=")) {
            runCatching {
                val appEnvJson = JSONObject(defaultCmccAppEnvelopeJson(phone))
                val appXk = appEnvJson.optString("xk", "")
                val bizEnv = appEnvJson.put("reqBody", JSONObject().put("cellNum", phone)).toString()
                val refreshRes = executeCmccAppRefreshSession(bizEnv, appXk, sessionCookie, CMCC_APP_UA, diagnostics)
                if (refreshRes.ok && refreshRes.updatedCookie.isNotBlank()) {
                    sessionCookie = refreshRes.updatedCookie
                }
            }
        }
        val localRes = executeCmccH5BizQuery(CMCC_H5_PATH_LOCAL, phone, xk, prov, city, sessionCookie, diagnostics)
        if (localRes.updatedCookie.isNotBlank()) sessionCookie = localRes.updatedCookie
        val flowRes = executeCmccH5BizQuery(CMCC_H5_PATH_FLOW, phone, xk, prov, city, sessionCookie, diagnostics)
        if (flowRes.updatedCookie.isNotBlank()) sessionCookie = flowRes.updatedCookie
        return buildH5GatewayKeepAliveOutcome(
            initialCookie = account.cookie,
            latestCookie = sessionCookie,
            localOk = localRes.ok,
            localSessionExpired = localRes.sessionExpired,
            flowResult = flowRes
        )
    }

    private fun queryViaCmccH5Gateway(account: CarrierAccount): QueryResult {
        val diagnostics = StringBuilder()
        val extraObj = runCatching {
            val raw = account.extraJson.trim()
            if (raw.startsWith("{")) JSONObject(raw) else null
        }.getOrNull()
        val phone = account.phone.trim().ifBlank {
            resolvePhone(account.phone, account.cookie, account.token)
        }
        if (phone.length != 11) {
            return QueryResult.Error("微厅App网关缺少有效 11 位手机号，请在账号中填写手机号", authExpired = false)
        }
        val xk = extraObj?.optString("mobileH5Xk", "").orEmpty().trim().ifBlank { java.util.UUID.randomUUID().toString() }
        val prov = extraObj?.optString("provinceCode", "").orEmpty().trim().ifBlank { "100" }
        val city = extraObj?.optString("cityCode", "").orEmpty().trim().ifBlank { "0000" }
        var sessionCookie = account.cookie.trim()

        val nowTouch = System.currentTimeMillis()
        val lastH5Touch = lastH5GatewayKeepAliveAt[account.id] ?: 0L
        if (nowTouch - lastH5Touch >= H5_GATEWAY_KEEP_ALIVE_INTERVAL_MS) {
            if (sessionCookie.contains("UID=") && sessionCookie.contains("ticketID=")) {
                runCatching {
                    val appEnvJson = JSONObject(defaultCmccAppEnvelopeJson(phone))
                    val appXk = appEnvJson.optString("xk", "")
                    val bizEnv = appEnvJson.put("reqBody", JSONObject().put("cellNum", phone)).toString()
                    val refreshRes = executeCmccAppRefreshSession(bizEnv, appXk, sessionCookie, CMCC_APP_UA, diagnostics)
                    if (refreshRes.ok && refreshRes.updatedCookie.isNotBlank()) {
                        sessionCookie = refreshRes.updatedCookie
                    }
                }
            }
            val localRes = executeCmccH5BizQuery(CMCC_H5_PATH_LOCAL, phone, xk, prov, city, sessionCookie, diagnostics)
            if (localRes.updatedCookie.isNotBlank()) {
                sessionCookie = localRes.updatedCookie
            }
            if (localRes.ok) {
                lastH5GatewayKeepAliveAt[account.id] = nowTouch
            }
        }

        val flowRes = executeCmccH5BizQuery(CMCC_H5_PATH_FLOW, phone, xk, prov, city, sessionCookie, diagnostics)
        if (flowRes.updatedCookie.isNotBlank()) {
            sessionCookie = flowRes.updatedCookie
        }
        if (flowRes.sessionExpired) {
            return QueryResult.Error(
                message = "微厅App网关会话已过期（${flowRes.errorMessage}），请重新获取免滑块验证码登录",
                authExpired = true,
                rawDiagnostic = diagnostics.toString().trim()
            )
        }
        val flowRspBody = flowRes.rspBody
        if (!flowRes.ok || flowRspBody == null) {
            return QueryResult.Error(
                message = "微厅App网关余量查询失败：${flowRes.errorMessage}",
                authExpired = false,
                rawDiagnostic = diagnostics.toString().trim()
            )
        }

        val items = mutableListOf<SubPackageItem>()
        val nativeVoiceRemain = parseCmccAppPlanRemainRows(flowRspBody, items)
        var parsed = if (items.isNotEmpty()) {
            ParsedMobileData(
                packageName = "",
                items = items,
                summaryUsedMb = -1.0,
                summaryRemainMb = -1.0,
                summaryTotalMb = -1.0,
                voiceRemainMinutes = nativeVoiceRemain
            )
        } else {
            extractMobileFlowFromJson(flowRspBody)
        }
        if (nativeVoiceRemain >= 0.0 && parsed.voiceRemainMinutes < 0.0) {
            parsed = parsed.copy(voiceRemainMinutes = nativeVoiceRemain)
        }

        val nowMeta = System.currentTimeMillis()
        val assetCfg = MultiCarrierRepository.currentAssetPolicyConfig()
        val metaTtl = resolveMetaCacheTtlMs()
        val cachedMeta = cmccAppMetaCache[account.id]?.takeIf {
            nowMeta - it.fetchedAt < metaTtl &&
                it.packageName.isNotBlank() && it.balanceText != "-"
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
                    for (feePath in listOf(
                        CMCC_H5_PATH_FEE_REAL_PRIMARY,
                        CMCC_H5_PATH_FEE_REAL,
                        CMCC_H5_PATH_FEE_PRIMARY,
                        CMCC_H5_PATH_FEE
                    )) {
                        val feeRes = executeCmccH5BizQuery(feePath, phone, xk, prov, city, sessionCookie, diagnostics)
                        if (feeRes.updatedCookie.isNotBlank()) sessionCookie = feeRes.updatedCookie
                        val parsedFee = feeRes.rspBody?.let { parseShopBalanceText(it) } ?: "-"
                        if (parsedFee != "-") {
                            balText = parsedFee
                            break
                        }
                    }
                }
            }
            if (assetCfg.queryPoints) {
                runCatching {
                    for (ptsPath in listOf(CMCC_H5_PATH_POINTS_PRIMARY, CMCC_H5_PATH_POINTS)) {
                        val ptsRes = executeCmccH5BizQuery(ptsPath, phone, xk, prov, city, sessionCookie, diagnostics)
                        if (ptsRes.updatedCookie.isNotBlank()) sessionCookie = ptsRes.updatedCookie
                        val pStr = ptsRes.rspBody?.let { parseShopPointsText(it) } ?: "-"
                        if (pStr != "-") {
                            ptsText = pStr
                            break
                        }
                    }
                }
            }
            runCatching {
                val userPlanRes = executeCmccH5BizQuery(CMCC_H5_PATH_USER_PLAN, phone, xk, prov, city, sessionCookie, diagnostics)
                if (userPlanRes.updatedCookie.isNotBlank()) sessionCookie = userPlanRes.updatedCookie
                userPlanRes.rspBody?.let { pObj ->
                    val detectedPlan = parseCmccUserPlanName(pObj)
                    if (detectedPlan.isNotBlank()) pkgName = detectedPlan
                }
                if (pkgName.isBlank()) {
                    for (userPath in listOf(CMCC_H5_PATH_USER_PRIMARY, CMCC_H5_PATH_USER)) {
                        val userRes = executeCmccH5BizQuery(userPath, phone, xk, prov, city, sessionCookie, diagnostics)
                        if (userRes.updatedCookie.isNotBlank()) sessionCookie = userRes.updatedCookie
                        val detectedPkg = userRes.rspBody?.let { uObj ->
                            val userInfo = uObj.optJSONObject("userInfo") ?: uObj
                            extractShopPackageName(userInfo).ifBlank { extractPackageNameFromJson(userInfo) }
                        }.orEmpty()
                        if (detectedPkg.isNotBlank()) {
                            pkgName = detectedPkg
                            break
                        }
                    }
                }
            }
            if (pkgName.isNotBlank() && balText != "-") {
                cmccAppMetaCache[account.id] = CachedShopMeta(
                    packageName = pkgName,
                    balanceText = balText,
                    pointsText = ptsText,
                    fetchedAt = nowMeta
                )
            }
        }

        parsed = parsed.copy(
            packageName = pkgName,
            balanceText = balText,
            pointsText = ptsText
        )
        if (!parsed.hasData()) {
            return QueryResult.Error(
                message = "微厅App网关接口返回成功但未解析到流量明细",
                authExpired = false,
                rawDiagnostic = diagnostics.toString().trim()
            )
        }
        return QueryResult.Success(
            buildSnapshot(
                accountId = account.id,
                parsed = parsed,
                updatedCookie = diffCookie(account.cookie, sessionCookie),
                rawSummary = "Mobile 微厅App网关 (${parsed.items.size}项)"
            )
        )
    }

    private fun aesCbcB64EncryptJvm(plain: String, key: String, iv: String): String {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(key.toByteArray(Charsets.UTF_8), "AES"),
            IvParameterSpec(iv.toByteArray(Charsets.UTF_8))
        )
        return java.util.Base64.getEncoder().encodeToString(cipher.doFinal(plain.toByteArray(Charsets.UTF_8)))
    }

    private fun aesCbcB64DecryptJvm(text: String, key: String, iv: String): String? {
        return runCatching {
            val cleaned = text.replace(Regex("[^A-Za-z0-9+/=]"), "")
            if (cleaned.isEmpty()) return null
            val raw = java.util.Base64.getMimeDecoder().decode(cleaned)
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(key.toByteArray(Charsets.UTF_8), "AES"),
                IvParameterSpec(iv.toByteArray(Charsets.UTF_8))
            )
            String(cipher.doFinal(raw), Charsets.UTF_8)
        }.getOrNull()
    }

    // endregion
}
