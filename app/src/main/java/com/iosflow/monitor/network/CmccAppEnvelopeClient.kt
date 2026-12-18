package com.iosflow.monitor.network

import android.os.SystemClock
import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.model.QueryResult
import com.iosflow.monitor.model.SubPackageItem
import okhttp3.ConnectionSpec
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * China Mobile 12.5 App `autoLogin` envelope protocol client (`client.app.coc.10086.cn` + `clientaccess.10086.cn`),
 * supporting HAR / BoxJS / `session_template` / raw `autoLogin` envelopes and native App 12.5 session cookies.
 */
internal object CmccAppEnvelopeClient {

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

    private val CMCC_APP_MEDIA_TYPE = "application/Json; charset=utf-8".toMediaType()
    private val PHONE_REGEX = Regex("(?<!\\d)1[3-9]\\d{9}(?!\\d)")

    private data class CachedAppMeta(
        val packageName: String,
        val balanceText: String,
        val pointsText: String,
        val fetchedAt: Long
    )

    private val cmccAppSessionCache = ConcurrentHashMap<String, String>()
    private val cmccAppInvalidatedCookies = ConcurrentHashMap<String, String>()
    private val cmccAppMetaCache = ConcurrentHashMap<String, CachedAppMeta>()
    private val cmccAppValidityTermByPhone = ConcurrentHashMap<String, Long>()
    private val cmccAppRiskBlockedUntil = ConcurrentHashMap<String, Pair<Long, String>>()
    private val cmccAppLastMintMillisByPhone = ConcurrentHashMap<String, Long>()
    private val cmccAppDeadStreakByPhone = ConcurrentHashMap<String, Int>()
    private val cmccAutoLoginLock = Any()
    @Volatile
    private var lastCmccAutoLoginMillis = 0L
    internal val cmccAppRandom = SecureRandom()

    internal val cmccAppHttpClient
        get() = HttpClientProvider.derivedClient("cmcc_app_20s") {
            connectTimeout(20, TimeUnit.SECONDS)
            readTimeout(20, TimeUnit.SECONDS)
            writeTimeout(20, TimeUnit.SECONDS)
            connectionSpecs(listOf(ConnectionSpec.MODERN_TLS, ConnectionSpec.COMPATIBLE_TLS))
        }

    fun invalidateAccountCache(accountId: String, phone: String = "") {
        if (accountId.isNotBlank()) {
            cmccAppSessionCache.remove(accountId)
            cmccAppInvalidatedCookies.remove(accountId)
            cmccAppMetaCache.remove(accountId)
        }
        val cleanPhone = phone.trim()
        if (cleanPhone.isNotEmpty()) {
            cmccAppRiskBlockedUntil.remove(cleanPhone)
            cmccAppDeadStreakByPhone.remove(cleanPhone)
            cmccAppLastMintMillisByPhone.remove(cleanPhone)
            cmccAppValidityTermByPhone.remove(cleanPhone)
        }
    }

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

    private fun parsePlainCmccEnvelopeJson(plain: String): String? {
        if (!plain.startsWith("{")) return null
        val obj = runCatching { JSONObject(plain) }.getOrNull() ?: return null
        val tel = obj.optString("tel", "").trim()
        val hasCredentialField = obj.optString("xk", "").isNotBlank() ||
            obj.optString("cid", "").isNotBlank() ||
            obj.optString("cv", "").isNotBlank()
        return if (tel.isNotBlank() && hasCredentialField) plain else null
    }

    fun normalizeCmccEnvelopeToken(raw: String): String? {
        val trimmed = raw.trim().replaceFirst(Regex("(?i)^(?:2TS_)?CMCC_APP_V1:"), "").trim()
        if (trimmed.isEmpty()) return null
        val directPlain = if (trimmed.startsWith("{")) {
            trimmed
        } else {
            CarrierCrypto.aesCbcDecryptB64(trimmed, CMCC_LOGIN_REQ_KEY, CMCC_LOGIN_IV)?.trim().orEmpty()
        }
        if (parsePlainCmccEnvelopeJson(directPlain) != null) {
            return trimmed
        }
        val b64Clean = trimmed.replace(Regex("[^A-Za-z0-9+/=]"), "")
        val unwrapped = runCatching {
            if (b64Clean.isEmpty()) null
            else String(Base64.getMimeDecoder().decode(b64Clean), Charsets.UTF_8).trim()
        }.getOrNull() ?: return null
        if (unwrapped.isEmpty()) return null
        val unwrappedPlain = if (unwrapped.startsWith("{")) {
            unwrapped
        } else {
            CarrierCrypto.aesCbcDecryptB64(unwrapped, CMCC_LOGIN_REQ_KEY, CMCC_LOGIN_IV)?.trim().orEmpty()
        }
        return if (parsePlainCmccEnvelopeJson(unwrappedPlain) != null) unwrapped else null
    }

    fun tryParseCmccAutoLoginEnvelope(raw: String): String? {
        val normalized = normalizeCmccEnvelopeToken(raw) ?: return null
        val plain = if (normalized.startsWith("{")) {
            normalized
        } else {
            CarrierCrypto.aesCbcDecryptB64(normalized, CMCC_LOGIN_REQ_KEY, CMCC_LOGIN_IV)?.trim().orEmpty()
        }
        return parsePlainCmccEnvelopeJson(plain)
    }

    fun tryExtractPhoneFromCmccEnvelope(raw: String): String? {
        val env = tryParseCmccAutoLoginEnvelope(raw) ?: return null
        val tel = runCatching { JSONObject(env).optString("tel", "").trim() }.getOrNull().orEmpty()
        return tel.takeIf { PHONE_REGEX.matches(it) }
    }

    fun tryExtractCmccEnvelopeFromHarOrJson(raw: String): Triple<String, String, String>? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{")) return null
        val root = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null

        for (key in listOf("cmcc_login", "loginEnvelope", "envelope", "autoLogin")) {
            val cand = root.optString(key, "").trim()
            val normalized = if (cand.isNotEmpty()) normalizeCmccEnvelopeToken(cand) else null
            if (normalized != null) {
                return Triple(normalized, root.optString("cmccLoginPath", ""), root.optString("cmccUserAgent", ""))
            }
        }
        root.optJSONObject("session_template")?.let { tmpl ->
            normalizeCmccEnvelopeToken(tmpl.toString())?.let { normalized ->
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

    fun shouldReusePersistedCmccAppCookie(cookie: String, invalidatedCookie: String?): Boolean {
        val clean = cookie.trim()
        if (clean.isEmpty()) return false
        if (!invalidatedCookie.isNullOrBlank() && clean == invalidatedCookie.trim()) return false
        return clean.contains("JSESSIONID=") && (clean.contains("ticketID=") || clean.contains("UID="))
    }

    fun keepAliveViaEnvelope(account: CarrierAccount, envelopeJson: String): MobileClient.KeepAlivePingOutcome {
        val res = queryViaCmccAppEnvelope(account, envelopeJson, isNativeCookieOnly = false)
        return when (res) {
            is QueryResult.Success -> {
                val updated = res.snapshot.updatedCookie
                    ?: cmccAppSessionCache[account.id]?.takeIf { it != account.cookie.trim() }
                MobileClient.KeepAlivePingOutcome(
                    alive = true,
                    updatedCookie = updated,
                    ssoRenewed = true,
                    channelNote = "App autoLogin"
                )
            }
            else -> {
                val expired = (res as? QueryResult.Error)?.authExpired == true
                MobileClient.KeepAlivePingOutcome(
                    alive = false,
                    updatedCookie = null,
                    ssoRenewed = false,
                    channelNote = if (expired) "App autoLogin过期" else "App autoLogin网络波动",
                    authExpired = expired
                )
            }
        }
    }

    fun queryViaCmccAppEnvelope(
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
        val resolvedUa = resolveCmccAppUa(envObj, extraObj?.optString("cmccUserAgent", "").orEmpty().trim())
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
                rawDiagnostic = diagnostics.toString().trim(),
                updatedCookie = MobileClient.diffCookie(account.cookie, sessionCookie)
            )
        }
        if (tel.isNotBlank()) {
            cmccAppDeadStreakByPhone.remove(tel)
        }

        val items = mutableListOf<SubPackageItem>()
        val nativeVoiceRemain = CmccPlanRemainParser.parsePlanRemainRows(flowRspBody, items)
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
            MobileClient.extractMobileFlowFromJsonInternal(flowRspBody, is20085Schema = true)
        }
        if (nativeVoiceRemain >= 0.0 && parsed.voiceRemainMinutes < 0.0) {
            parsed = parsed.copy(voiceRemainMinutes = nativeVoiceRemain)
        }

        val nowMeta = System.currentTimeMillis()
        val assetCfg = MultiCarrierRepository.currentAssetPolicyConfig()
        val metaTtl = MobileClient.resolveMetaCacheTtlMsInternal()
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
                    val feeParsed = realFeeRes.rspBody?.let { MobileClient.parseShopBalanceTextInternal(it) } ?: "-"
                    if (feeParsed != "-") {
                        balText = feeParsed
                    } else {
                        val feeRes = executeCmccAppBizQuery(CMCC_APP_PATH_FEE, bizEnvelope, xk, sessionCookie, resolvedUa, diagnostics)
                        if (feeRes.updatedCookie.isNotBlank()) sessionCookie = feeRes.updatedCookie
                        feeRes.rspBody?.let { feeObj ->
                            val fallbackFee = MobileClient.parseShopBalanceTextInternal(feeObj)
                            if (fallbackFee != "-") balText = fallbackFee
                        }
                    }
                }
            }
            if (assetCfg.queryPoints) {
                runCatching {
                    val ptsRes = executeCmccAppBizQuery(CMCC_APP_PATH_POINTS, bizEnvelope, xk, sessionCookie, resolvedUa, diagnostics)
                    ptsRes.rspBody?.let { ptsObj ->
                        val pStr = MobileClient.parseShopPointsTextInternal(ptsObj)
                        if (pStr != "-") ptsText = pStr
                    }
                }
            }
            runCatching {
                val userPlanRes = executeCmccAppBizQuery(CmccH5GatewayClient.CMCC_H5_PATH_USER_PLAN, bizEnvelope, xk, sessionCookie, resolvedUa, diagnostics)
                if (userPlanRes.updatedCookie.isNotBlank()) sessionCookie = userPlanRes.updatedCookie
                userPlanRes.rspBody?.let { pObj ->
                    val detectedPlan = MobileClient.parseCmccUserPlanNameInternal(pObj)
                    if (detectedPlan.isNotBlank()) pkgName = detectedPlan
                }
                if (pkgName.isBlank()) {
                    val userRes = executeCmccAppBizQuery(CMCC_APP_PATH_USER, bizEnvelope, xk, sessionCookie, resolvedUa, diagnostics)
                    userRes.rspBody?.let { uObj ->
                        val detectedPkg = MobileClient.extractUserPlanFallbackInternal(uObj)
                        if (detectedPkg.isNotBlank()) pkgName = detectedPkg
                    }
                }
            }
            if (pkgName.isNotBlank() && balText != "-" && account.id.isNotBlank()) {
                cmccAppMetaCache[account.id] = CachedAppMeta(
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
                rawDiagnostic = diagnostics.toString().trim(),
                updatedCookie = MobileClient.diffCookie(account.cookie, sessionCookie)
            )
        }
        val validityDays = cmccAppValidityTermByPhone[tel]?.let { term ->
            val leftMs = term - System.currentTimeMillis()
            if (leftMs > 0L) (leftMs / 86_400_000L).toInt().coerceAtLeast(1) else null
        }
        val summarySuffix = if (validityDays != null) " · 凭证余${validityDays}天" else ""
        return QueryResult.Success(
            MobileClient.buildSnapshotInternal(
                accountId = account.id,
                parsed = parsed,
                updatedCookie = MobileClient.diffCookie(account.cookie, sessionCookie),
                rawSummary = "Mobile App长效 (${parsed.items.size}项$summarySuffix)"
            )
        )
    }

    fun resolveCmccAppUa(envObj: JSONObject, customUa: String = ""): String {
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

    fun checkCmccRiskBlocked(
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

    fun recordCmccMintSuccessForTest(tel: String, atMillis: Long = System.currentTimeMillis()) {
        if (tel.isNotBlank()) {
            cmccAppLastMintMillisByPhone[tel] = atMillis
        }
    }

    fun clearCmccRiskStateForTest() {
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
            val nowElapsed = SystemClock.elapsedRealtime()
            val waitMs = lastCmccAutoLoginMillis + CMCC_AUTOLOGIN_MIN_SPACING_MS - nowElapsed
            if (waitMs > 0L) {
                try {
                    Thread.sleep(waitMs)
                } catch (_: InterruptedException) {
                }
            }
            return try {
                val encBody = CarrierCrypto.aesCbcEncryptB64(envelopeJson, CMCC_LOGIN_REQ_KEY, CMCC_LOGIN_IV)
                val placeholderSid = UUID.randomUUID().toString()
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
                    lastCmccAutoLoginMillis = SystemClock.elapsedRealtime()
                    val respText = resp.body?.string().orEmpty()
                    val plainText = CarrierCrypto.aesCbcDecryptB64(respText, CMCC_LOGIN_RESP_KEY, CMCC_LOGIN_IV) ?: "{}"
                    diagnostics.appendLine("cmcc_app.${loginPath.substringBeforeLast('/').substringAfterLast('/')}(${resp.code}): ${plainText.take(260)}")
                    val out = runCatching { JSONObject(plainText) }.getOrNull() ?: JSONObject()
                    val code = out.optString("retCode", "")
                    val desc = out.optString("retDesc", "")
                    if (resp.code >= 500 || (code.isBlank() && resp.code != 401 && resp.code != 403)) {
                        return CmccAutoLoginResult.Failed("autoLogin HTTP ${resp.code} 网关暂不可用")
                    }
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
                                val encRetryBody = CarrierCrypto.aesCbcEncryptB64(c2.toString(), CMCC_LOGIN_REQ_KEY, CMCC_LOGIN_IV)
                                val retrySid = UUID.randomUUID().toString()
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
                                    val r2Plain = CarrierCrypto.aesCbcDecryptB64(r2.body?.string().orEmpty(), CMCC_LOGIN_RESP_KEY, CMCC_LOGIN_IV) ?: "{}"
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
                lastCmccAutoLoginMillis = SystemClock.elapsedRealtime()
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
    ): MobileClient.CmccBizQueryResult {
        return try {
            val sid = HttpClientProvider.extractCookieValue(cookie, "JSESSIONID").orEmpty()
            val encBody = CarrierCrypto.aesCbcEncryptB64(bizEnvelope, CMCC_LOGIN_REQ_KEY, CMCC_LOGIN_IV)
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
                val plainText = CarrierCrypto.aesCbcDecryptB64(respText, CMCC_LOGIN_RESP_KEY, CMCC_LOGIN_IV)
                diagnostics.appendLine("cmcc_app.refreshSession(${resp.code}): ${(plainText ?: respText).take(220)}")
                val out = plainText?.let { runCatching { JSONObject(it) }.getOrNull() }
                val code = out?.optString("retCode", "").orEmpty()
                MobileClient.CmccBizQueryResult(
                    ok = code == "000000",
                    rspBody = out?.optJSONObject("rspBody"),
                    updatedCookie = mergedRespCookie,
                    errorMessage = if (code == "000000") "" else "$code ${out?.optString("retDesc", "").orEmpty()}".trim()
                )
            }
        } catch (e: Exception) {
            diagnostics.appendLine("cmcc_app.refreshSession.err: ${e.message}")
            MobileClient.CmccBizQueryResult(ok = false, errorMessage = e.message ?: e.javaClass.simpleName)
        }
    }

    private fun executeCmccAppBizQuery(
        path: String,
        bizEnvelope: String,
        xk: String,
        cookie: String,
        userAgent: String,
        diagnostics: StringBuilder
    ): MobileClient.CmccBizQueryResult {
        return try {
            val sid = HttpClientProvider.extractCookieValue(cookie, "JSESSIONID").orEmpty()
            val encBody = CarrierCrypto.aesCbcEncryptB64(bizEnvelope, CMCC_BIZ_REQ_KEY, CMCC_BIZ_IV)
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
                val plainText = CarrierCrypto.aesCbcDecryptB64(respText, CMCC_BIZ_RESP_KEY, CMCC_BIZ_IV)
                val shortPath = path.substringAfterLast('/')
                diagnostics.appendLine("cmcc_app.$shortPath(${resp.code}): ${(plainText ?: respText).take(260)}")
                if (plainText == null) {
                    return MobileClient.CmccBizQueryResult(ok = false, updatedCookie = mergedRespCookie, errorMessage = "响应解密失败(HTTP ${resp.code})")
                }
                val out = runCatching { JSONObject(plainText) }.getOrNull()
                    ?: return MobileClient.CmccBizQueryResult(ok = false, updatedCookie = mergedRespCookie, errorMessage = "响应非 JSON")
                val code = out.optString("retCode", "")
                val desc = out.optString("retDesc", "")
                val expiredCodes = setOf("410000", "400001", "400006", "8051", "8052", "6001")
                val expiredHints = listOf("请重新登录", "重新登录", "未进行任何操作", "会话已失效", "请先登录", "凭据已失效")
                when {
                    code in expiredCodes || expiredHints.any { desc.contains(it) } ->
                        MobileClient.CmccBizQueryResult(ok = false, sessionExpired = true, updatedCookie = mergedRespCookie, errorMessage = "$code $desc".trim())
                    code == "000000" ->
                        MobileClient.CmccBizQueryResult(ok = true, rspBody = out.optJSONObject("rspBody") ?: out, updatedCookie = mergedRespCookie)
                    else ->
                        MobileClient.CmccBizQueryResult(ok = false, updatedCookie = mergedRespCookie, errorMessage = "$code $desc".trim())
                }
            }
        } catch (e: Exception) {
            diagnostics.appendLine("cmcc_app.${path.substringAfterLast('/')}.err: ${e.message}")
            MobileClient.CmccBizQueryResult(ok = false, errorMessage = e.message ?: e.javaClass.simpleName)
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
        val token = CarrierCrypto.aesCbcEncryptB64("${xk}_${path}_${now}_${nonce}", CMCC_BIZ_REQ_KEY, CMCC_BIZ_IV)
        return mapOf(
            "Content-Type" to "application/Json",
            "User-Agent" to userAgent,
            "x-qen" to qen,
            "x-time" to now,
            "x-nonce" to nonce,
            "xs" to CarrierCrypto.md5Hex("https://$host${path}_${envelopeStr}_$CMCC_APP_SALT"),
            "x-token" to token,
            "x-sign" to CarrierCrypto.md5Hex("${token}_${now}_${nonce}_${sid}")
        )
    }

    private fun extractCmccAppSessionCookie(setCookies: List<String>): String {
        val merged = CmccAppDirectAuth.mergeAppCookie("", setCookies)
        return if (merged.contains("JSESSIONID=")) merged else ""
    }

    fun encryptCmccAppEnvelopeForTest(plainJson: String): String =
        CarrierCrypto.aesCbcEncryptB64(plainJson, CMCC_LOGIN_REQ_KEY, CMCC_LOGIN_IV)
}
