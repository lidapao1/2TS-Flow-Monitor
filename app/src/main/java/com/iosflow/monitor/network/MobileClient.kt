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
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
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

    internal val noRedirectClient
        get() = HttpClientProvider.derivedClient("mobile_no_redirect") {
            followRedirects(false)
            followSslRedirects(false)
        }

    private const val TOUCH_PLAN_REM_PREFIX = "https://touch.10086.cn/i/v1/fee/planrem/"
    private const val CLIENT_ACCESS_PLAN_REM_URL =
        "https://clientaccess.10086.cn/biz-orange/BH/newPlanRemainQry/getNewPlanRemainQry"

    internal const val DESKTOP_CHROME_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
    internal const val MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    internal val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    private val PHONE_REGEX = Regex("(?<!\\d)1[3-9]\\d{9}(?!\\d)")

    private const val SSO_KEEP_ALIVE_INTERVAL_MS = 6 * 60_000L
    private const val SHOP_META_CACHE_TTL_MS = 3 * 60_000L

    // Official wx.10086.cn/cmcc-service -> h.app.coc.10086.cn H5-App gateway paths delegated to CmccH5GatewayClient
    internal const val CMCC_H5_PATH_SEND_SMS = CmccH5GatewayClient.CMCC_H5_PATH_SEND_SMS
    internal const val CMCC_H5_PATH_LOGIN_SMS = CmccH5GatewayClient.CMCC_H5_PATH_LOGIN_SMS

    private data class CachedShopMeta(
        val packageName: String,
        val balanceText: String,
        val pointsText: String,
        val fetchedAt: Long
    )

    private val lastSsoKeepAliveAt = ConcurrentHashMap<String, Long>()
    private val shopMetaCache = ConcurrentHashMap<String, CachedShopMeta>()
    internal val cmccAppRandom get() = CmccAppEnvelopeClient.cmccAppRandom
    internal val cmccAppHttpClient get() = CmccAppEnvelopeClient.cmccAppHttpClient

    private fun resolveMetaCacheTtlMs(): Long {
        val cfg = MultiCarrierRepository.currentAssetPolicyConfig()
        return if (cfg.limitBalance && cfg.limitPoints) 30 * 60_000L else SHOP_META_CACHE_TTL_MS
    }

    internal fun resolveMetaCacheTtlMsInternal(): Long = resolveMetaCacheTtlMs()

    fun invalidateAccountCache(accountId: String, phone: String = "") {
        if (accountId.isNotBlank()) {
            shopMetaCache.remove(accountId)
            lastSsoKeepAliveAt.remove(accountId)
        }
        val cleanPhone = phone.trim()
        CmccAppEnvelopeClient.invalidateAccountCache(accountId, cleanPhone)
        CmccH5GatewayClient.invalidateAccountCache(accountId)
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

    suspend fun keepAliveSession(account: CarrierAccount): KeepAlivePingOutcome = withContext(Dispatchers.IO) {
        if (account.carrier != Carrier.MOBILE) return@withContext KeepAlivePingOutcome(false, null, false)
        val rawToken = account.token.trim()
        if (rawToken.isNotBlank()) {
            CmccAppDirectAuth.tryParseRefreshToken(rawToken)?.let { refreshCtx ->
                return@withContext CmccAppDirectAuth.keepAliveViaRefreshToken(account, refreshCtx)
            }
            tryParseCmccAutoLoginEnvelope(rawToken)?.let { env ->
                return@withContext CmccAppEnvelopeClient.keepAliveViaEnvelope(account, env)
            }
        }
        if (isCmccH5GatewayAccount(account) && account.cookie.contains("JSESSIONID=")) {
            val h5Outcome = CmccH5GatewayClient.keepAlive(account)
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
            val h5Result = CmccH5GatewayClient.queryFlow(account)
            if (h5Result !is QueryResult.Error || !h5Result.authExpired) {
                return h5Result
            }
            h5GatewayExpiredError = h5Result
            currentCookie = stripH5GatewayDeadCookies(currentCookie)
        }
        val extractedNativeCookie = tryExtractCmccNativeAppCookie(currentCookie)
            ?: tryExtractCmccNativeAppCookie(rawToken)
        if (extractedNativeCookie != null && phone.length == 11 && !currentCookie.contains("jsessionid-cmcc", ignoreCase = true)) {
            val neutralEnvelope = JSONObject().apply {
                put("tel", phone)
                put("sv", android.os.Build.VERSION.RELEASE.ifBlank { "14" })
                put("nt", "1")
                put("sn", android.os.Build.MODEL.ifBlank { "Android" })
                put("en", "0")
                put("sp", "1080x2400")
                put("ak", CmccAppDirectAuth.APP_AK)
                put("xk", "")
                put("xc", "A0000")
                put("cv", CmccAppDirectAuth.APP_CLIENT_VERSION_NAME)
                put("sb", android.os.Build.BRAND.ifBlank { "Android" })
                put("st", 1)
                put("prov", "100")
                put("city", "0000")
            }.toString()
            return queryViaCmccAppEnvelope(
                account = account.copy(cookie = extractedNativeCookie),
                envelopeJson = neutralEnvelope,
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
                    if (account.id.isNotBlank()) {
                        lastSsoKeepAliveAt[account.id] = System.currentTimeMillis()
                    }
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

                    if ((busiPackageName.isNotBlank() || shopBalanceText != "-" || shopPointsText != "-") &&
                        account.id.isNotBlank()
                    ) {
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
                    val h5Items = mutableListOf<SubPackageItem>()
                    val rspBody = json.optJSONObject("rspBody") ?: json
                    val h5Voice = parseCmccAppPlanRemainRows(rspBody, h5Items)
                    val parsed = if (h5Items.isNotEmpty()) {
                        ParsedMobileData(
                            packageName = extractPackageNameFromJson(rspBody),
                            items = h5Items,
                            summaryUsedMb = -1.0,
                            summaryRemainMb = -1.0,
                            summaryTotalMb = -1.0,
                            voiceRemainMinutes = h5Voice,
                            balanceText = parseShopBalanceText(rspBody),
                            pointsText = parseShopPointsText(rspBody)
                        )
                    } else {
                        extractMobileFlowFromJson(json, is20085Schema = true)
                    }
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

        val wxResult = CmccWxChannelClient.queryWxUniApiFallback(currentCookie, diagnostics)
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

    internal fun generateWxUniFingerprint(ua: String, screenW: Int = 1920, screenH: Int = 1080): String =
        CmccWxChannelClient.generateWxUniFingerprint(ua, screenW, screenH)

    internal fun decryptWxPayload(raw: String): String =
        CmccWxChannelClient.decryptWxPayload(raw)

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

    internal fun resolvePhoneInternal(accountPhone: String, cookie: String, token: String): String =
        resolvePhone(accountPhone, cookie, token)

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
        if (code in setOf("401", "403", "10001", "999001", "200001", "000004", "400001", "500003", "410000", "420000")) {
            return true
        }
        val msg = optText(json, "retMsg", "msg", "message", "desc", "errorMsg")
        return Regex(
            "未登录|请登录|重新登录|登录超时|登录.*(?:失效|过期)|会话.*(?:超时|失效|过期)|凭证.*(?:失效|过期)|token.*(?:失效|过期|无效|错误)",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(msg)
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

    private fun decryptShopOutParam(root: JSONObject): Any? =
        CmccShopParser.decryptShopOutParam(root)

    private fun extractShopPackageName(obj: JSONObject): String =
        CmccShopParser.extractShopPackageName(obj)

    private fun parseShopPlanBalJson(decrypted: Any, packageNameHint: String): ParsedMobileData =
        CmccShopParser.parseShopPlanBalJson(decrypted, packageNameHint)

    internal fun parseShopOutOfPlanForTest(arr: JSONArray): List<SubPackageItem> {
        val list = mutableListOf<SubPackageItem>()
        CmccShopParser.parseShopOutOfPlanArray(arr, list)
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

    private fun extractPackageNameFromJson(root: JSONObject): String =
        CmccGenericFlowParser.extractPackageNameFromJson(root)

    private fun extractMobileFlowFromJson(root: JSONObject, is20085Schema: Boolean = false): ParsedMobileData =
        CmccGenericFlowParser.extractMobileFlowFromJson(root, is20085Schema)

    internal fun isUnlimitedMobileItemInternal(
        title: String,
        resCode: String,
        obj: JSONObject,
        totalMb: Double,
        remainMb: Double
    ): Boolean = CmccGenericFlowParser.isUnlimitedMobileItem(title, resCode, obj, totalMb, remainMb)

    internal fun classifyMobileCategoryInternal(
        title: String,
        resCode: String,
        isUnlimited: Boolean
    ): BucketCategory = CmccGenericFlowParser.classifyMobileCategory(title, resCode, isUnlimited)

    internal fun parseMobileTrafficToMbInternal(
        value: Any?,
        unitHint: String?,
        is20085Schema: Boolean = false
    ): Double = CmccGenericFlowParser.parseMobileTrafficToMb(value, unitHint, is20085Schema)

    private fun buildSnapshot(
        accountId: String,
        parsed: ParsedMobileData,
        updatedCookie: String?,
        rawSummary: String
    ): FlowSnapshot = CmccGenericFlowParser.buildSnapshot(accountId, parsed, updatedCookie, rawSummary)

    private fun collectObjects(
        node: Any?,
        out: MutableList<JSONObject>,
        maxDepth: Int,
        depth: Int = 0,
        skipKeys: Set<String> = emptySet()
    ) = CmccGenericFlowParser.collectObjects(node, out, maxDepth, depth, skipKeys)

    private fun optText(obj: JSONObject, vararg keys: String): String =
        CmccGenericFlowParser.optText(obj, *keys)

    internal fun firstPresentValueInternal(obj: JSONObject, vararg keys: String): Any? =
        CmccGenericFlowParser.firstPresentValue(obj, *keys)

    internal fun optTextInternal(obj: JSONObject, vararg keys: String): String =
        CmccGenericFlowParser.optText(obj, *keys)

    internal fun round2Internal(v: Double): Double = CmccGenericFlowParser.round2(v)

    // endregion

    // region China Mobile App autoLogin Envelope forwarders (delegated to CmccAppEnvelopeClient)

    fun tryExtractCmccNativeAppCookie(raw: String): String? =
        CmccAppEnvelopeClient.tryExtractCmccNativeAppCookie(raw)

    internal fun normalizeCmccEnvelopeToken(raw: String): String? =
        CmccAppEnvelopeClient.normalizeCmccEnvelopeToken(raw)

    fun tryParseCmccAutoLoginEnvelope(raw: String): String? =
        CmccAppEnvelopeClient.tryParseCmccAutoLoginEnvelope(raw)

    fun tryExtractPhoneFromCmccEnvelope(raw: String): String? =
        CmccAppEnvelopeClient.tryExtractPhoneFromCmccEnvelope(raw)

    fun tryExtractCmccEnvelopeFromHarOrJson(raw: String): Triple<String, String, String>? =
        CmccAppEnvelopeClient.tryExtractCmccEnvelopeFromHarOrJson(raw)

    internal fun shouldReusePersistedCmccAppCookie(cookie: String, invalidatedCookie: String?): Boolean =
        CmccAppEnvelopeClient.shouldReusePersistedCmccAppCookie(cookie, invalidatedCookie)

    private fun queryViaCmccAppEnvelope(
        account: CarrierAccount,
        envelopeJson: String,
        isNativeCookieOnly: Boolean = false
    ): QueryResult = CmccAppEnvelopeClient.queryViaCmccAppEnvelope(account, envelopeJson, isNativeCookieOnly)

    internal fun extractMobileFlowFromJsonInternal(root: JSONObject, is20085Schema: Boolean = false): ParsedMobileData =
        extractMobileFlowFromJson(root, is20085Schema = is20085Schema)

    internal fun buildSnapshotInternal(
        accountId: String,
        parsed: ParsedMobileData,
        updatedCookie: String?,
        rawSummary: String
    ): FlowSnapshot = buildSnapshot(accountId, parsed, updatedCookie, rawSummary)

    internal fun parseCmccAppPlanRemainRowsInternal(rspBody: JSONObject, out: MutableList<SubPackageItem>): Double =
        CmccPlanRemainParser.parsePlanRemainRows(rspBody, out)

    internal fun parseCmccAppPlanRemainRowsForTest(rspBody: JSONObject, out: MutableList<SubPackageItem>): Double =
        CmccPlanRemainParser.parsePlanRemainRows(rspBody, out)

    private fun parseCmccAppPlanRemainRows(rspBody: JSONObject, out: MutableList<SubPackageItem>): Double =
        CmccPlanRemainParser.parsePlanRemainRows(rspBody, out)

    internal fun resolveCmccAppUaForTest(envObj: JSONObject, customUa: String = ""): String =
        CmccAppEnvelopeClient.resolveCmccAppUa(envObj, customUa)

    internal fun checkCmccRiskBlocked(
        tel: String,
        nowMillis: Long = System.currentTimeMillis()
    ): String? = CmccAppEnvelopeClient.checkCmccRiskBlocked(tel, nowMillis)

    internal fun recordCmccMintSuccessForTest(tel: String, atMillis: Long = System.currentTimeMillis()) =
        CmccAppEnvelopeClient.recordCmccMintSuccessForTest(tel, atMillis)

    internal fun clearCmccRiskStateForTest() =
        CmccAppEnvelopeClient.clearCmccRiskStateForTest()

    internal data class CmccBizQueryResult(
        val ok: Boolean,
        val sessionExpired: Boolean = false,
        val rspBody: JSONObject? = null,
        val updatedCookie: String = "",
        val errorMessage: String = ""
    )

    internal fun encryptCmccAppEnvelopeForTest(plainJson: String): String =
        CmccAppEnvelopeClient.encryptCmccAppEnvelopeForTest(plainJson)

    // endregion

    // region China Mobile wx.10086 H5-App Gateway forwarders (delegated to CmccH5GatewayClient)

    internal fun stripH5GatewayDeadCookies(cookie: String): String =
        CmccH5GatewayClient.stripH5GatewayDeadCookies(cookie)

    internal fun isCmccH5GatewayAccount(account: CarrierAccount): Boolean =
        CmccH5GatewayClient.isCmccH5GatewayAccount(account)

    internal fun buildCmccH5EnvelopeJson(
        phone: String,
        xk: String,
        prov: String = "100",
        city: String = "0000",
        reqBody: JSONObject,
        ak: String? = null
    ): String = CmccH5GatewayClient.buildCmccH5EnvelopeJson(phone, xk, prov, city, reqBody, ak)

    internal fun encryptCmccH5Body(plainText: String): String =
        CmccH5GatewayClient.encryptCmccH5Body(plainText)

    internal fun decryptCmccH5Response(rawBody: String): String? =
        CmccH5GatewayClient.decryptCmccH5Response(rawBody)

    internal fun buildCmccH5SignedHeaders(
        path: String,
        xk: String,
        jsessionId: String? = null,
        fixedTime: String? = null,
        fixedNonce: String? = null
    ): Map<String, String> = CmccH5GatewayClient.buildCmccH5SignedHeaders(path, xk, jsessionId, fixedTime, fixedNonce)

    internal fun executeCmccH5Request(
        path: String,
        plainEnvelope: String,
        xk: String,
        cookie: String
    ): Triple<Int, String, List<String>> = CmccH5GatewayClient.executeCmccH5Request(path, plainEnvelope, xk, cookie)

    internal fun buildH5GatewayKeepAliveOutcome(
        initialCookie: String,
        latestCookie: String,
        localOk: Boolean,
        localSessionExpired: Boolean,
        flowResult: CmccBizQueryResult
    ): KeepAlivePingOutcome = CmccH5GatewayClient.buildH5GatewayKeepAliveOutcome(
        initialCookie = initialCookie,
        latestCookie = latestCookie,
        localOk = localOk,
        localSessionExpired = localSessionExpired,
        flowResult = flowResult
    )

    private fun aesCbcB64EncryptJvm(plain: String, key: String, iv: String): String =
        CarrierCrypto.aesCbcEncryptB64(plain, key, iv)

    private fun aesCbcB64DecryptJvm(text: String, key: String, iv: String): String? =
        CarrierCrypto.aesCbcDecryptB64(text, key, iv)

    // endregion
}
