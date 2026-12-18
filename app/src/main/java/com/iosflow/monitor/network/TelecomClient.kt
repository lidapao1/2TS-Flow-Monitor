package com.iosflow.monitor.network

import com.iosflow.monitor.data.FlowCalculator
import com.iosflow.monitor.model.AuthMode
import com.iosflow.monitor.model.BucketCategory
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.model.DirectLoginResult
import com.iosflow.monitor.model.FlowSnapshot
import com.iosflow.monitor.model.QueryResult
import com.iosflow.monitor.model.SubPackageItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * China Telecom (中国电信) traffic query client.
 *
 * Supports:
 * - [AuthMode.DIRECT_LOGIN] / [AuthMode.PHONE_TOKEN]: Telecom App API (`appfuwu.189.cn:9021/query/userFluxPackage` & `qryImportantData`)
 * - [AuthMode.WEB_COOKIE] / [AuthMode.MANUAL_COOKIE]: H5 endpoints (`e.189.cn`, `wapside.189.cn:9001`)
 *   plus automatic fallback to captured WebView XHR/fetch JSON in [CarrierAccount.extraJson].
 */
object TelecomClient {

    private const val APP_USER_FLUX_URL = "https://appfuwu.189.cn:9021/query/userFluxPackage"
    private const val APP_IMPORTANT_DATA_URL = "https://appfuwu.189.cn:9021/query/qryImportantData"

    private const val H5_PACKAGE_DETAIL_URL = "https://e.189.cn/store/user/package_detail.do"
    private const val H5_BALANCE_URL = "https://e.189.cn/store/user/balance.do"
    private const val H5_WAPSIDE_FLOW_URL = "https://wapside.189.cn:9001/jt-sign/api/home/homeInfo"

    private const val MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    private const val APP_UA = "P216010901"
    private const val APP_CLIENT_TYPE = "#12.2.0#channel50#iPhone 14 Pro#"
    private const val APP_SHOP_ID = "20002"
    private const val APP_SOURCE = "110003"
    private const val APP_SOURCE_PASSWORD = "Sid98s"

    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    private val FORM_MEDIA_TYPE = "application/x-www-form-urlencoded; charset=utf-8".toMediaType()

    suspend fun queryFlow(account: CarrierAccount): QueryResult = withContext(Dispatchers.IO) {
        try {
            when (account.authMode) {
                AuthMode.DIRECT_LOGIN -> {
                    val hasToken = account.token.isNotBlank() || hasTokenInExtraJson(account.extraJson)
                    if (hasToken) queryByPhoneToken(account) else queryByCookie(account)
                }
                AuthMode.PHONE_TOKEN -> queryByPhoneToken(account)
                AuthMode.WEB_COOKIE, AuthMode.MANUAL_COOKIE -> {
                    if (shouldRouteWebCookieAccountViaSavedPasswordToken(account)) {
                        queryByPhoneToken(account)
                    } else {
                        queryByCookie(account)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // If network failed on an offline-captured-only account, fall back to XHR snapshot
            if (canUseCapturedXhrFallback(account, onNetworkException = true)) {
                parseCapturedExtraJson(account, account.extraJson, updatedCookie = null)?.let {
                    return@withContext QueryResult.Success(it)
                }
            }
            QueryResult.Error(
                message = "电信查询异常: ${e.message ?: e.javaClass.simpleName}",
                authExpired = false,
                rawDiagnostic = e.stackTraceToString().take(800)
            )
        }
    }

    internal fun resolveSavedTelecomPassword(extraJson: String): String {
        val trimmed = extraJson.trim()
        if (!trimmed.startsWith("{")) return ""
        return runCatching {
            val obj = JSONObject(trimmed)
            obj.optString("telecomPassword", "").trim()
                .ifBlank { obj.optString("password", "").trim() }
        }.getOrDefault("")
    }

    internal fun canUseCapturedXhrFallback(account: CarrierAccount, onNetworkException: Boolean): Boolean {
        if (account.extraJson.isBlank()) return false
        val hasLiveCredentials = account.cookie.isNotBlank() || account.token.isNotBlank()
        if (onNetworkException) {
            return !hasLiveCredentials
        }
        return !hasLiveCredentials || account.lastRefreshTime <= 0L
    }

    internal fun shouldRouteWebCookieAccountViaSavedPasswordToken(account: CarrierAccount): Boolean {
        if (account.authMode != AuthMode.WEB_COOKIE && account.authMode != AuthMode.MANUAL_COOKIE) {
            return false
        }
        if (account.token.trim().isBlank()) return false
        return account.cookie.isBlank() || resolveSavedTelecomPassword(account.extraJson).isNotBlank()
    }

    private fun hasTokenInExtraJson(extraJson: String): Boolean {
        if (extraJson.isBlank()) return false
        return runCatching {
            val obj = JSONObject(extraJson)
            obj.optString("token", "").isNotBlank() ||
                resolveSavedTelecomPassword(extraJson).isNotBlank()
        }.getOrDefault(false)
    }

    private suspend fun queryByPhoneToken(account: CarrierAccount): QueryResult {
        val extraObj = account.extraJson.trim().takeIf { it.startsWith("{") }?.let {
            runCatching { JSONObject(it) }.getOrNull()
        }
        val tokenConfig = parseTokenPayload(account.token, account.phone)

        val phone = tokenConfig.phone
            .ifBlank { extraObj?.optString("phone", "").orEmpty().trim() }
        var currentToken = tokenConfig.token
            .ifBlank { extraObj?.optString("token", "").orEmpty().trim() }
        var provinceCode = extraObj?.optString("provinceCode", "").orEmpty().trim()
            .ifBlank { tokenConfig.extraHeaders["provinceCode"].orEmpty() }
        var cityCode = extraObj?.optString("cityCode", "").orEmpty().trim()
            .ifBlank { tokenConfig.extraHeaders["cityCode"].orEmpty() }
        val savedPassword = resolveSavedTelecomPassword(account.extraJson)
        val isV2Token = extraObj?.optBoolean("v2", false) == true
        val userId = extraObj?.optString("userId", "").orEmpty().trim()

        var reloginNote = ""
        var refreshedToken: String? = null

        if (currentToken.isBlank() && savedPassword.isNotBlank() && phone.isNotBlank()) {
            val relogin = CarrierAuthService.loginTelecomPassword(phone, savedPassword)
            if (relogin is DirectLoginResult.Success) {
                currentToken = relogin.token
                refreshedToken = relogin.token
                runCatching { JSONObject(relogin.extraJson) }.getOrNull()?.let { newExtra ->
                    provinceCode = newExtra.optString("provinceCode", provinceCode).ifBlank { provinceCode }
                    cityCode = newExtra.optString("cityCode", cityCode).ifBlank { cityCode }
                }
                reloginNote = "Token已自动登录"
            }
        }

        if (currentToken.isBlank() || phone.isBlank()) {
            if (canUseCapturedXhrFallback(account, onNetworkException = false)) {
                parseCapturedExtraJson(account, account.extraJson, null)?.let {
                    return QueryResult.Success(it)
                }
            }
            return QueryResult.Error(
                message = "缺少电信手机号或 Token，请重新登录或填写配置",
                authExpired = true
            )
        }

        if (isV2Token) {
            val v2Result = queryByAppV2(
                account = account,
                phone = phone,
                token = currentToken,
                provinceCode = provinceCode,
                cityCode = cityCode,
                userId = userId
            )
            if (v2Result is QueryResult.Error && v2Result.authExpired && savedPassword.isNotBlank()) {
                val relogin = CarrierAuthService.loginTelecomPassword(phone, savedPassword)
                if (relogin is DirectLoginResult.Success) {
                    currentToken = relogin.token
                    refreshedToken = relogin.token
                    runCatching { JSONObject(relogin.extraJson) }.getOrNull()?.let { newExtra ->
                        provinceCode = newExtra.optString("provinceCode", provinceCode).ifBlank { provinceCode }
                        cityCode = newExtra.optString("cityCode", cityCode).ifBlank { cityCode }
                    }
                    reloginNote = "v2到期已通过服务密码静默续登"
                } else {
                    return v2Result
                }
            } else {
                return v2Result
            }
        }

        val assetPlan = MultiCarrierRepository.resolveAssetFetchPlan(account.id)
        var pair = executeTelecomAppPair(
            phone = phone,
            token = currentToken,
            provinceCode = provinceCode,
            cityCode = cityCode,
            fetchImportant = assetPlan.fetchBalance || assetPlan.fetchPoints
        )

        // Auto-relogin silently on X201 when saved service password is available
        if ((isX201Expired(pair.importantResp) || isX201Expired(pair.fluxResp)) &&
            savedPassword.isNotBlank()
        ) {
            val relogin = CarrierAuthService.loginTelecomPassword(phone, savedPassword)
            if (relogin is DirectLoginResult.Success) {
                currentToken = relogin.token
                refreshedToken = relogin.token
                runCatching { JSONObject(relogin.extraJson) }.getOrNull()?.let { newExtra ->
                    provinceCode = newExtra.optString("provinceCode", provinceCode).ifBlank { provinceCode }
                    cityCode = newExtra.optString("cityCode", cityCode).ifBlank { cityCode }
                }
                reloginNote = "X201自动续登成功"
                pair = executeTelecomAppPair(
                    phone = phone,
                    token = currentToken,
                    provinceCode = provinceCode,
                    cityCode = cityCode,
                    fetchImportant = assetPlan.fetchBalance || assetPlan.fetchPoints
                )
            } else if (relogin is DirectLoginResult.Failed) {
                reloginNote = "X201续登失败:${relogin.message}"
            }
        }

        val importantResp = pair.importantResp
        val fluxResp = pair.fluxResp

        val diagnostics = buildString {
            appendLine("qryImportantData(${importantResp.code}): ${importantResp.body.take(400)}")
            appendLine("userFluxPackage(${fluxResp.code}): ${fluxResp.body.take(400)}")
            if (reloginNote.isNotBlank()) appendLine("relogin: $reloginNote")
        }.trim()

        if ((isAuthFailure(fluxResp) && isAuthFailure(importantResp)) ||
            isX201Expired(fluxResp) || isX201Expired(importantResp)
        ) {
            return QueryResult.Error(
                message = if (reloginNote.startsWith("X201续登失败")) {
                    "电信 Token 已失效且自动续登失败（${reloginNote.removePrefix("X201续登失败:")}）"
                } else {
                    "电信 Token 已失效或认证失败，请重新登录获取 Token"
                },
                authExpired = true,
                rawDiagnostic = diagnostics
            )
        }

        val items = mutableListOf<SubPackageItem>()
        var packageName = "中国电信套餐"
        var summaryTotalUsed = -1.0
        var summaryTotalRemain = -1.0
        var summaryTotalQuota = -1.0
        var balanceText = "-"
        var voiceText = "-"
        var pointsText = "-"

        val fluxJson = fluxResp.jsonOrNull()
        if (fluxJson != null && !isTelecomErrorPayload(fluxJson)) {
            val parsed = extractTelecomAppFlow(fluxJson, allowSummaryItems = false)
            items += parsed.items
            if (parsed.packageName.isNotBlank()) packageName = parsed.packageName
            if (parsed.summaryUsedMb >= 0) summaryTotalUsed = parsed.summaryUsedMb
            if (parsed.summaryRemainMb >= 0) summaryTotalRemain = parsed.summaryRemainMb
            if (parsed.summaryTotalMb >= 0) summaryTotalQuota = parsed.summaryTotalMb
            if (parsed.balanceText != "-") balanceText = parsed.balanceText
            if (parsed.voiceText != "-") voiceText = parsed.voiceText
            if (parsed.pointsText != "-") pointsText = parsed.pointsText
        }

        val importantJson = importantResp.jsonOrNull()
        if (importantJson != null && !isTelecomErrorPayload(importantJson)) {
            val parsed = extractTelecomAppFlow(importantJson, allowSummaryItems = items.isEmpty())
            if (parsed.items.isNotEmpty() && items.isEmpty()) {
                items += parsed.items
            } else if (parsed.items.isNotEmpty()) {
                mergeUniqueItems(items, parsed.items)
            }
            if (packageName == "中国电信套餐" && parsed.packageName.isNotBlank()) {
                packageName = parsed.packageName
            }
            if (parsed.summaryUsedMb >= 0) summaryTotalUsed = parsed.summaryUsedMb
            if (parsed.summaryRemainMb >= 0) summaryTotalRemain = parsed.summaryRemainMb
            if (parsed.summaryTotalMb >= 0) summaryTotalQuota = parsed.summaryTotalMb
            if (parsed.balanceText != "-") balanceText = parsed.balanceText
            if (parsed.voiceText != "-") voiceText = parsed.voiceText
            if (parsed.pointsText != "-") pointsText = parsed.pointsText
        }

        if (items.isEmpty() && summaryTotalUsed < 0 && summaryTotalRemain < 0) {
            if (canUseCapturedXhrFallback(account, onNetworkException = false)) {
                parseCapturedExtraJson(account, account.extraJson, null)?.let {
                    return QueryResult.Success(it)
                }
            }
            val authExpired = isTelecomErrorAuthExpired(fluxJson) || isTelecomErrorAuthExpired(importantJson)
            return QueryResult.Error(
                message = extractTelecomErrorMsg(fluxJson, importantJson)
                    ?: "未能解析电信流量数据，请检查手机号与 Token",
                authExpired = authExpired,
                rawDiagnostic = diagnostics
            )
        }

        MultiCarrierRepository.markAssetsFetched(
            accountId = account.id,
            fetchedBalance = assetPlan.fetchBalance && balanceText != "-",
            fetchedPoints = assetPlan.fetchPoints && pointsText != "-"
        )
        val rawSummary = buildString {
            append("Telecom App API (${items.size}项)")
            if (reloginNote.isNotBlank()) append(" | $reloginNote")
        }

        val snapshot = buildSnapshot(
            accountId = account.id,
            packageName = packageName,
            items = items,
            summaryUsedMb = summaryTotalUsed,
            summaryRemainMb = summaryTotalRemain,
            summaryQuotaMb = summaryTotalQuota,
            updatedCookie = null,
            updatedToken = refreshedToken,
            rawSummary = rawSummary,
            balanceText = balanceText,
            voiceText = voiceText,
            pointsText = pointsText
        )
        return QueryResult.Success(snapshot)
    }

    private data class TelecomV2ServiceOutcome(
        val authExpired: Boolean,
        val errorDesc: String,
        val data: JSONObject,
        val rawBody: String
    )

    private fun executeTelecomV2Service(
        path: String,
        code: String,
        fieldData: JSONObject,
        phone: String,
        token: String,
        provinceCode: String
    ): TelecomV2ServiceOutcome {
        val ts = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).format(Date())
        val body = JSONObject().apply {
            put("headerInfos", JSONObject().apply {
                put("broadAccount", "")
                put("clientType", CarrierAuthService.TELECOM_V2_CLIENT_TYPE)
                put("fixedLineToken", "")
                put("userLoginName", CarrierAuthService.transNumber(phone, encode = true))
                put("timestamp", ts)
                put("broadToken", "")
                put("fixedLineAccount", "")
                put("provinceCode", provinceCode)
                put("source", CarrierAuthService.TELECOM_V2_SOURCE)
                put("code", code)
                put("sourcePassword", CarrierAuthService.TELECOM_V2_SOURCE_PASSWORD)
                put("token", token)
                put("shopId", CarrierAuthService.TELECOM_V2_SHOP_ID)
            })
            put("content", JSONObject().apply {
                put("fieldData", fieldData)
                put("attach", "iPhone")
            })
        }.toString()

        val resp = executePostJson(
            url = "${CarrierAuthService.TELECOM_V2_QUERY_HOST}/$path",
            jsonBody = body,
            userAgent = APP_UA,
            client = CarrierAuthService.telecomClient()
        )
        val json = resp.jsonOrNull() ?: return TelecomV2ServiceOutcome(
            authExpired = false,
            errorDesc = "电信 v2 接口返回非 JSON（HTTP ${resp.code}）",
            data = JSONObject(),
            rawBody = resp.body
        )
        val hdr = json.optJSONObject("headerInfos")
        val hCode = hdr?.optString("code", "").orEmpty()
        val hReason = hdr?.optString("reason", "").orEmpty()
        val lowerReason = hReason.lowercase(Locale.ROOT)
        val expiredCodes = setOf("1001", "2001", "9999", "X201", "X110")
        val expiredHints = listOf("请重新登录", "重新登录", "鉴权失败", "未登录", "登录已失效", "会话已失效", "凭证已失效", "token失效", "token已过期", "token过期")
        val isExpired = hCode in expiredCodes || expiredHints.any { lowerReason.contains(it) }
        val rd = json.optJSONObject("responseData")
        val dataObj = rd?.optJSONObject("data") ?: JSONObject()
        return TelecomV2ServiceOutcome(
            authExpired = isExpired,
            errorDesc = hReason.ifBlank { rd?.optString("resultDesc", "").orEmpty() },
            data = dataObj,
            rawBody = resp.body
        )
    }

    private fun queryByAppV2(
        account: CarrierAccount,
        phone: String,
        token: String,
        provinceCode: String,
        cityCode: String,
        userId: String
    ): QueryResult {
        val encodedPhone = CarrierAuthService.transNumber(phone, encode = true)
        val diag = StringBuilder()

        // 1. Balance
        var balanceText = "-"
        val balOut = executeTelecomV2Service(
            path = "query/queryPhoneBillBalance",
            code = "queryPhoneBillBalance",
            fieldData = JSONObject().apply {
                put("account", encodedPhone)
                put("queryFlag", "1")
                put("provinceCode", provinceCode)
                put("cityCode", cityCode)
                put("shopId", CarrierAuthService.TELECOM_V2_SHOP_ID)
                put("accessAuth", "0")
                put("developCode", "")
                put("isChinatelecom", "1")
                put("netType", "")
            },
            phone = phone,
            token = token,
            provinceCode = provinceCode
        )
        diag.appendLine("v2.balance: ${balOut.rawBody.take(240)}")
        if (balOut.authExpired) {
            return QueryResult.Error(
                message = "电信登录已过期（${balOut.errorDesc}），请重新获取短信验证码登录",
                authExpired = true,
                rawDiagnostic = diag.toString()
            )
        }
        balOut.data.optJSONObject("chargeBean")?.let { bean ->
            val title = bean.optString("chargeTitle", "")
            val arrears = balOut.data.optString("totalArrears", "").toDoubleOrNull() ?: 0.0
            val charge = bean.optString("charge", "").toDoubleOrNull() ?: 0.0
            val signed = if (title.contains("欠费") || bean.optString("isShowRed", "") == "1" || arrears > 0.0) {
                -kotlin.math.abs(if (arrears > 0.0) arrears else charge)
            } else {
                charge
            }
            balanceText = String.format(Locale.US, "%.2f元", signed)
        }

        // 2. Integral / Points
        var pointsText = "-"
        val intOut = executeTelecomV2Service(
            path = "query/queryIntegral",
            code = "queryIntegral",
            fieldData = JSONObject().apply {
                put("account", encodedPhone)
                put("clientType", "1")
                put("shopId", CarrierAuthService.TELECOM_V2_SHOP_ID)
            },
            phone = phone,
            token = token,
            provinceCode = provinceCode
        )
        if (!intOut.authExpired) {
            val integral = intOut.data.opt("integral")?.toString().orEmpty().trim()
            if (integral.isNotBlank() && !integral.equals("null", ignoreCase = true)) {
                pointsText = integral
            }
        }

        // 3. Flow pool (KB -> MB), strictly excluding voice / SMS / non-flow ratable packages
        val ym = SimpleDateFormat("yyyyMM", Locale.US).format(Date())
        val pkgOut = executeTelecomV2Service(
            path = "query/userPackage",
            code = "userPackage",
            fieldData = JSONObject().apply {
                put("account", encodedPhone)
                put("billingCycle", ym)
                put("queryFlag", "0")
                put("shopId", CarrierAuthService.TELECOM_V2_SHOP_ID)
                put("clientType", "1")
            },
            phone = phone,
            token = token,
            provinceCode = provinceCode
        )
        diag.appendLine("v2.userPackage: ${pkgOut.rawBody.take(360)}")
        if (pkgOut.authExpired) {
            return QueryResult.Error(
                message = "电信登录已过期（${pkgOut.errorDesc}），请重新获取短信验证码登录",
                authExpired = true,
                rawDiagnostic = diag.toString()
            )
        }
        val (items, v2Totals, v2PkgVoiceRemain) = parseTelecomV2UserPackageForTest(pkgOut.data)
        val summaryUsedMb = v2Totals[0]
        val summaryRemainMb = v2Totals[1]
        val summaryQuotaMb = v2Totals[2]

        // 4. Voice + plan name
        var packageName = "中国电信套餐"
        var voiceText = "-"
        val usageOut = executeTelecomV2Service(
            path = "query/qryUserUsage",
            code = "qryUserUsage",
            fieldData = JSONObject().apply {
                put("account", encodedPhone)
                put("queryFlag", "1")
                put("clientType", "1")
                put("cityCode", cityCode)
                put("provinceCode", provinceCode)
                put("isChinatelecom", "1")
                put("netType", "")
                put("userId", userId)
                put("developCode", "")
                put("isNewUser", "0")
                put("phoneType", "0")
                put("shopId", CarrierAuthService.TELECOM_V2_SHOP_ID)
                put("isFromInternational", "0")
            },
            phone = phone,
            token = token,
            provinceCode = provinceCode
        )
        if (!usageOut.authExpired) {
            val planContent = usageOut.data.optJSONObject("productOFFInformation")
                ?.optString("content", "").orEmpty().trim()
            if (planContent.isNotBlank()) packageName = planContent
            val voiceArr = usageOut.data.optJSONArray("ratableResourcePackages")
            if (voiceArr != null && voiceArr.length() > 0) {
                val first = voiceArr.optJSONObject(0)
                val prog = first?.optJSONObject("usageProgress")
                val totalData = first?.optJSONObject("totalData")
                val vRemain = totalData?.optString("totalValue", "")?.toDoubleOrNull()
                var vUsed = prog?.optString("leftBottomTitle", "")?.toDoubleOrNull()
                var vTotal = prog?.optString("rightBottomTitle", "")?.toDoubleOrNull()
                if (vUsed != null && vTotal != null && vUsed > vTotal) {
                    val tmp = vUsed
                    vUsed = vTotal
                    vTotal = tmp
                }
                voiceText = when {
                    vRemain != null -> "${vRemain.roundToInt()}分钟"
                    vUsed != null && vTotal != null -> "${vUsed.roundToInt()}/${vTotal.roundToInt()}分钟"
                    else -> "-"
                }
            }
        }
        if (voiceText == "-" && v2PkgVoiceRemain >= 0.0) {
            voiceText = "${v2PkgVoiceRemain.roundToInt()}分钟"
        }

        if (items.isEmpty() && balanceText == "-" && summaryUsedMb == 0.0 && summaryRemainMb == 0.0) {
            return QueryResult.Error(
                message = pkgOut.errorDesc.ifBlank { balOut.errorDesc }.ifBlank { "未能获取电信 v2 套餐数据" },
                authExpired = false,
                rawDiagnostic = diag.toString()
            )
        }

        val snapshot = buildSnapshot(
            accountId = account.id,
            packageName = packageName,
            items = items,
            summaryUsedMb = summaryUsedMb,
            summaryRemainMb = summaryRemainMb,
            summaryQuotaMb = if (summaryQuotaMb > 0.0) summaryQuotaMb else (summaryUsedMb + summaryRemainMb),
            updatedCookie = null,
            updatedToken = null,
            rawSummary = "Telecom App v2 (${items.size}项)",
            balanceText = balanceText,
            voiceText = voiceText,
            pointsText = pointsText
        )
        return QueryResult.Success(snapshot)
    }

    private data class TelecomAppPairOutcome(
        val importantResp: HttpOutcome,
        val fluxResp: HttpOutcome
    )

    private fun executeTelecomAppPair(
        phone: String,
        token: String,
        provinceCode: String,
        cityCode: String,
        fetchImportant: Boolean = true
    ): TelecomAppPairOutcome {
        val ts = SimpleDateFormat("yyyyMMddHHmm00", Locale.US).format(Date())
        val encodedAccount = CarrierAuthService.transNumber(phone, encode = true)

        fun buildHeader(code: String): JSONObject = JSONObject().apply {
            put("code", code)
            put("clientType", APP_CLIENT_TYPE)
            put("timestamp", ts)
            put("shopId", APP_SHOP_ID)
            put("source", APP_SOURCE)
            put("sourcePassword", APP_SOURCE_PASSWORD)
            put("token", token)
            put("userLoginName", encodedAccount)
        }

        val importantBody = JSONObject().apply {
            put("headerInfos", buildHeader("qryImportantData"))
            put("content", JSONObject().apply {
                put("provinceCode", provinceCode)
                put("cityCode", cityCode)
                put("shopId", APP_SHOP_ID)
                put("isChinatelecom", "0")
                put("account", encodedAccount)
            })
        }.toString()

        val fluxBody = JSONObject().apply {
            put("headerInfos", buildHeader("userFluxPackage"))
            put("content", JSONObject().apply {
                put("queryFlag", "0")
                put("accessAuth", "1")
                put("account", encodedAccount)
            })
        }.toString()

        val telecomOkHttp = CarrierAuthService.telecomClient()
        val importantResp = if (fetchImportant) {
            executePostJson(APP_IMPORTANT_DATA_URL, importantBody, APP_UA, telecomOkHttp)
        } else {
            HttpOutcome(code = 200, body = "{}", finalUrl = APP_IMPORTANT_DATA_URL, setCookies = emptyList())
        }
        val fluxResp = executePostJson(APP_USER_FLUX_URL, fluxBody, APP_UA, telecomOkHttp)
        return TelecomAppPairOutcome(importantResp = importantResp, fluxResp = fluxResp)
    }

    private suspend fun queryByCookie(account: CarrierAccount): QueryResult {
        var currentCookie = account.cookie.trim()
        val savedPassword = resolveSavedTelecomPassword(account.extraJson)
        val cleanPhone = account.phone.trim()
        if (currentCookie.isBlank()) {
            if (savedPassword.isNotBlank() && cleanPhone.length == 11) {
                return queryByPhoneToken(account)
            }
            if (canUseCapturedXhrFallback(account, onNetworkException = false)) {
                parseCapturedExtraJson(account, account.extraJson, null)?.let {
                    return QueryResult.Success(it)
                }
            }
            return QueryResult.Error(
                message = "未配置电信 Cookie，请通过网页登录提取",
                authExpired = true
            )
        }

        val ts = System.currentTimeMillis()
        val assetPlan = MultiCarrierRepository.resolveAssetFetchPlan(account.id)
        val pkgResp = executeH5Request(
            url = "$H5_PACKAGE_DETAIL_URL?timestamp=$ts",
            cookie = currentCookie,
            referer = "https://e.189.cn/index.do",
            postForm = "timestamp=$ts"
        )
        if (pkgResp.setCookies.isNotEmpty()) {
            currentCookie = HttpClientProvider.mergeCookies(currentCookie, pkgResp.setCookies)
        }

        val balanceResp = if (assetPlan.fetchBalance) {
            executeH5Request(
                url = "$H5_BALANCE_URL?timestamp=$ts",
                cookie = currentCookie,
                referer = "https://e.189.cn/index.do",
                postForm = null
            )
        } else {
            HttpOutcome(code = 200, body = "{}", finalUrl = H5_BALANCE_URL, setCookies = emptyList())
        }
        if (balanceResp.setCookies.isNotEmpty()) {
            currentCookie = HttpClientProvider.mergeCookies(currentCookie, balanceResp.setCookies)
        }

        val updatedCookie = if (currentCookie != account.cookie.trim() && currentCookie.isNotBlank()) {
            currentCookie
        } else {
            null
        }

        val pkgJson = pkgResp.jsonOrNull()
        val balJson = balanceResp.jsonOrNull()

        // Explicit auth expiry from H5 -> auto-upgrade via saved service password before failing
        if (isAuthFailure(pkgResp) && isAuthFailure(balanceResp)) {
            if (savedPassword.isNotBlank() && cleanPhone.length == 11) {
                return queryByPhoneToken(account)
            }
            return QueryResult.Error(
                message = "电信网页 Cookie 已过期，请重新登录提取",
                authExpired = true,
                rawDiagnostic = "package_detail(${pkgResp.code}): ${pkgResp.body.take(300)}\nbalance(${balanceResp.code}): ${balanceResp.body.take(300)}"
            )
        }

        val items = mutableListOf<SubPackageItem>()
        var packageName = "中国电信套餐"
        var summaryUsed = -1.0
        var summaryRemain = -1.0
        var summaryQuota = -1.0
        var balanceText = "-"
        var voiceText = "-"
        var pointsText = "-"

        if (pkgJson != null && !isTelecomErrorPayload(pkgJson)) {
            val parsed = extractTelecomFlowFromJson(pkgJson, defaultUnitIsKb = false)
            items += parsed.items
            if (parsed.packageName.isNotBlank()) packageName = parsed.packageName
            if (parsed.summaryUsedMb >= 0) summaryUsed = parsed.summaryUsedMb
            if (parsed.summaryRemainMb >= 0) summaryRemain = parsed.summaryRemainMb
            if (parsed.summaryTotalMb >= 0) summaryQuota = parsed.summaryTotalMb
            if (parsed.balanceText != "-") balanceText = parsed.balanceText
            if (parsed.voiceText != "-") voiceText = parsed.voiceText
            if (parsed.pointsText != "-") pointsText = parsed.pointsText
        }

        if (balJson != null && !isTelecomErrorPayload(balJson)) {
            val parsed = extractTelecomFlowFromJson(balJson, defaultUnitIsKb = false)
            if (parsed.items.isNotEmpty()) mergeUniqueItems(items, parsed.items)
            if (packageName == "中国电信套餐" && parsed.packageName.isNotBlank()) {
                packageName = parsed.packageName
            }
            if (summaryUsed < 0 && parsed.summaryUsedMb >= 0) summaryUsed = parsed.summaryUsedMb
            if (summaryRemain < 0 && parsed.summaryRemainMb >= 0) summaryRemain = parsed.summaryRemainMb
            if (summaryQuota < 0 && parsed.summaryTotalMb >= 0) summaryQuota = parsed.summaryTotalMb
            if (balanceText == "-" && parsed.balanceText != "-") balanceText = parsed.balanceText
            if (voiceText == "-" && parsed.voiceText != "-") voiceText = parsed.voiceText
            if (pointsText == "-" && parsed.pointsText != "-") pointsText = parsed.pointsText
        }

        // Secondary endpoint: wapside jt-sign API if e.189.cn returned regional/non-flow shell
        var wapResp: HttpOutcome? = null
        if (items.isEmpty() && summaryUsed < 0 && summaryRemain < 0) {
            wapResp = executeH5Request(
                url = H5_WAPSIDE_FLOW_URL,
                cookie = currentCookie,
                referer = "https://wapside.189.cn:9001/",
                postJson = "{}"
            )
            if (wapResp.setCookies.isNotEmpty()) {
                currentCookie = HttpClientProvider.mergeCookies(currentCookie, wapResp.setCookies)
            }
            val wapJson = wapResp.jsonOrNull()
            if (wapJson != null && !isTelecomErrorPayload(wapJson)) {
                val parsed = extractTelecomFlowFromJson(wapJson, defaultUnitIsKb = true)
                items += parsed.items
                if (packageName == "中国电信套餐" && parsed.packageName.isNotBlank()) {
                    packageName = parsed.packageName
                }
                if (summaryUsed < 0 && parsed.summaryUsedMb >= 0) summaryUsed = parsed.summaryUsedMb
                if (summaryRemain < 0 && parsed.summaryRemainMb >= 0) summaryRemain = parsed.summaryRemainMb
                if (summaryQuota < 0 && parsed.summaryTotalMb >= 0) summaryQuota = parsed.summaryTotalMb
                if (balanceText == "-" && parsed.balanceText != "-") balanceText = parsed.balanceText
                if (voiceText == "-" && parsed.voiceText != "-") voiceText = parsed.voiceText
                if (pointsText == "-" && parsed.pointsText != "-") pointsText = parsed.pointsText
            }
        }

        if (items.isNotEmpty() || summaryUsed >= 0 || summaryRemain >= 0) {
            MultiCarrierRepository.markAssetsFetched(
                accountId = account.id,
                fetchedBalance = assetPlan.fetchBalance && balanceText != "-",
                fetchedPoints = assetPlan.fetchPoints && pointsText != "-"
            )
            val finalUpdatedCookie = if (currentCookie != account.cookie.trim() && currentCookie.isNotBlank()) {
                currentCookie
            } else {
                updatedCookie
            }
            return QueryResult.Success(
                buildSnapshot(
                    accountId = account.id,
                    packageName = packageName,
                    items = items,
                    summaryUsedMb = summaryUsed,
                    summaryRemainMb = summaryRemain,
                    summaryQuotaMb = summaryQuota,
                    updatedCookie = finalUpdatedCookie,
                    rawSummary = "Telecom H5 (${items.size}项)",
                    balanceText = balanceText,
                    voiceText = voiceText,
                    pointsText = pointsText
                )
            )
        }

        val diagnostics = buildString {
            appendLine("package_detail(${pkgResp.code}): ${pkgResp.body.take(350)}")
            appendLine("balance(${balanceResp.code}): ${balanceResp.body.take(250)}")
            wapResp?.let { appendLine("wapside(${it.code}): ${it.body.take(250)}") }
        }.trim()

        val errorAuthExpired = isTelecomErrorAuthExpired(pkgJson) ||
            isTelecomErrorAuthExpired(balJson) ||
            isAuthFailure(pkgResp) ||
            isAuthFailure(balanceResp) ||
            (wapResp != null && isAuthFailure(wapResp))

        if (errorAuthExpired) {
            if (savedPassword.isNotBlank() && cleanPhone.length == 11) {
                return queryByPhoneToken(account)
            }
            return QueryResult.Error(
                message = "电信会话已过期，请重新登录提取 Cookie",
                authExpired = true,
                rawDiagnostic = diagnostics
            )
        }

        // Regional endpoint or dynamic signature gate -> fall back to captured WebView XHR JSON only on first sync or offline import
        if (canUseCapturedXhrFallback(account, onNetworkException = false)) {
            parseCapturedExtraJson(account, account.extraJson, updatedCookie)?.let {
                return QueryResult.Success(it)
            }
        }

        val errMsg = extractTelecomErrorMsg(pkgJson, balJson, wapResp?.jsonOrNull())
            ?: "电信接口返回非预期数据（可能是省级网厅或签名校验限制），请在内置浏览器打开套餐余量页后提取"
        return QueryResult.Error(
            message = errMsg,
            authExpired = false,
            rawDiagnostic = diagnostics
        )
    }

    private fun parseCapturedExtraJson(
        account: CarrierAccount,
        rawExtra: String,
        updatedCookie: String?
    ): FlowSnapshot? {
        val trimmed = rawExtra.trim()
        if (trimmed.isEmpty()) return null

        val rootObj: JSONObject = when {
            trimmed.startsWith("{") -> runCatching { JSONObject(trimmed) }.getOrNull()
            trimmed.startsWith("[") -> runCatching {
                JSONObject().put("fluxPackages", JSONArray(trimmed))
            }.getOrNull()
            else -> null
        } ?: return null

        val parsed = extractTelecomFlowFromJson(rootObj, defaultUnitIsKb = false)
        if (parsed.items.isEmpty() && parsed.summaryUsedMb < 0 && parsed.summaryRemainMb < 0) {
            return null
        }
        return buildSnapshot(
            accountId = account.id,
            packageName = parsed.packageName.ifBlank { "中国电信套餐" },
            items = parsed.items,
            summaryUsedMb = parsed.summaryUsedMb,
            summaryRemainMb = parsed.summaryRemainMb,
            summaryQuotaMb = parsed.summaryTotalMb,
            updatedCookie = updatedCookie,
            rawSummary = "Telecom XHR捕获 (${parsed.items.size}项)",
            balanceText = parsed.balanceText,
            voiceText = parsed.voiceText,
            pointsText = parsed.pointsText
        )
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
                if (t.startsWith("[")) JSONObject().put("fluxPackages", JSONArray(t)) else JSONObject(t)
            }.getOrNull()
        }
    }

    private fun executePostJson(
        url: String,
        jsonBody: String,
        userAgent: String,
        client: OkHttpClient = HttpClientProvider.client
    ): HttpOutcome {
        val request = Request.Builder()
            .url(url)
            .post(jsonBody.toRequestBody(JSON_MEDIA_TYPE))
            .header("User-Agent", userAgent)
            .header("Content-Type", "application/json; charset=UTF-8")
            .header("Accept", "application/json, text/plain, */*")
            .build()
        return executeCall(request, client)
    }

    private fun executeH5Request(
        url: String,
        cookie: String,
        referer: String,
        postForm: String? = null,
        postJson: String? = null
    ): HttpOutcome {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", MOBILE_UA)
            .header("Accept", "application/json, text/javascript, */*; q=0.01")
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Referer", referer)
            .header("Cookie", cookie)

        when {
            postJson != null -> builder.post(postJson.toRequestBody(JSON_MEDIA_TYPE))
            postForm != null -> builder.post(postForm.toRequestBody(FORM_MEDIA_TYPE))
            else -> builder.get()
        }
        return executeCall(builder.build())
    }

    private fun executeCall(
        request: Request,
        client: OkHttpClient = HttpClientProvider.client
    ): HttpOutcome {
        client.newCall(request).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            return HttpOutcome(
                code = resp.code,
                body = bodyStr,
                finalUrl = resp.request.url.toString(),
                setCookies = resp.headers("Set-Cookie")
            )
        }
    }

    // endregion

    // region Auth & Error detection

    private data class TokenConfig(
        val phone: String,
        val token: String,
        val userId: String = "",
        val sessionKey: String = "",
        val extraHeaders: Map<String, String> = emptyMap()
    )

    private fun parseTokenPayload(rawToken: String, fallbackPhone: String): TokenConfig {
        val trimmed = rawToken.trim()
        if (trimmed.startsWith("{")) {
            val json = runCatching { JSONObject(trimmed) }.getOrNull()
            if (json != null) {
                val innerHeader = json.optJSONObject("headerInfos") ?: json
                val phone = optText(innerHeader, "phoneNum", "phone", "mobile", "account")
                    .ifBlank { fallbackPhone.trim() }
                val token = optText(innerHeader, "token", "accessToken", "authToken")
                val userId = optText(innerHeader, "userId", "uid")
                val sessionKey = optText(innerHeader, "sessionKey", "sessionId")
                val extra = mutableMapOf<String, String>()
                listOf("provinceCode", "cityCode", "loginType", "timestamp").forEach { k ->
                    val v = optText(innerHeader, k)
                    if (v.isNotBlank()) extra[k] = v
                }
                return TokenConfig(phone, token, userId, sessionKey, extra)
            }
        }
        return TokenConfig(phone = fallbackPhone.trim(), token = trimmed)
    }

    private fun isX201Expired(outcome: HttpOutcome): Boolean {
        val json = outcome.jsonOrNull() ?: return false
        val headerCode = json.optJSONObject("headerInfos")?.optString("code", "").orEmpty()
        if (headerCode.equals("X201", ignoreCase = true)) return true
        val respCode = json.optJSONObject("responseData")?.optString("resultCode", "").orEmpty()
        return respCode.equals("X201", ignoreCase = true)
    }

    private fun isAuthFailure(outcome: HttpOutcome): Boolean {
        if (outcome.code == 401 || outcome.code == 403) return true
        val lowerUrl = outcome.finalUrl.lowercase(Locale.ROOT)
        if (lowerUrl.contains("login") || lowerUrl.contains("auth") || lowerUrl.contains("oauth")) {
            return true
        }
        val lowerBody = outcome.body.lowercase(Locale.ROOT)
        if (outcome.body.trimStart().startsWith("<") &&
            (lowerBody.contains("login") || lowerBody.contains("登录") || lowerBody.contains("统一认证"))
        ) {
            return true
        }
        val json = outcome.jsonOrNull() ?: return false
        return isTelecomErrorAuthExpired(json)
    }

    private fun isTelecomErrorPayload(json: JSONObject): Boolean {
        val headerCode = json.optJSONObject("headerInfos")?.optString("code", "").orEmpty()
        if (headerCode.equals("X201", ignoreCase = true)) return true

        val responseData = json.optJSONObject("responseData")
        if (responseData != null) {
            val respCode = optText(responseData, "resultCode", "code", "errorCode")
            if (respCode.isNotBlank() && respCode !in setOf("0", "0000", "00000", "200", "10000", "true", "success")) {
                val dataObj = responseData.optJSONObject("data")
                val hasData = dataObj?.has("flowInfo") == true ||
                    dataObj?.has("flowList") == true ||
                    responseData.has("fluxPackages")
                if (!hasData) return true
            }
        }

        val code = optText(json, "resultCode", "code", "errorCode", "retCode", "resCode")
        if (code.isNotBlank() && code !in setOf("0", "0000", "00000", "200", "10000", "true", "success")) {
            // Check whether actual payload data is still present despite non-zero wrapper code
            val hasData = json.has("fluxPackages") || json.has("userFluxPackages") ||
                json.has("flowInfo") || json.has("importantData") || json.has("responseData")
            if (!hasData) return true
        }
        val successFlag = optText(json, "success", "isSuccess")
        if (successFlag.equals("false", ignoreCase = true) && !json.has("fluxPackages")) {
            return true
        }
        return false
    }

    internal fun isTelecomErrorAuthExpired(json: JSONObject?): Boolean {
        if (json == null) return false
        val headerCode = json.optJSONObject("headerInfos")?.optString("code", "").orEmpty()
        if (headerCode.equals("X201", ignoreCase = true)) return true
        val responseData = json.optJSONObject("responseData")
        val nestedCode = responseData?.let { optText(it, "resultCode", "code", "errorCode") }.orEmpty()
        val code = optText(json, "resultCode", "code", "errorCode", "retCode", "resCode").ifBlank { nestedCode }
        if (code in setOf("401", "403", "10001", "10002", "9999", "-100", "E0001", "X201")) {
            return true
        }
        val nestedMsg = responseData?.let { optText(it, "resultDesc", "resultMsg", "msg", "message") }.orEmpty()
        val headerReason = json.optJSONObject("headerInfos")?.optString("reason", "").orEmpty()
        val msg = optText(json, "resultMsg", "msg", "message", "errorMsg", "retMsg", "resMsg", "desc")
            .ifBlank { nestedMsg }
            .ifBlank { headerReason }
        return msg.contains("登录") ||
            msg.contains("失效") ||
            msg.contains("过期") ||
            msg.contains("token", ignoreCase = true) ||
            msg.contains("session", ignoreCase = true) ||
            msg.contains("unauth", ignoreCase = true)
    }

    private fun extractTelecomErrorMsg(vararg jsons: JSONObject?): String? {
        for (j in jsons) {
            if (j == null) continue
            val responseData = j.optJSONObject("responseData")
            val msg = responseData?.let { optText(it, "resultDesc", "resultMsg", "msg", "message") }.orEmpty()
                .ifBlank { j.optJSONObject("headerInfos")?.optString("reason", "").orEmpty() }
                .ifBlank { optText(j, "resultMsg", "msg", "message", "errorMsg", "retMsg", "resMsg", "desc") }
            if (msg.isNotBlank()) return "电信接口提示: $msg"
        }
        return null
    }

    // endregion

    internal fun parseTelecomV2UserPackageForTest(
        dataObj: JSONObject
    ): Triple<MutableList<SubPackageItem>, DoubleArray, Double> {
        val items = mutableListOf<SubPackageItem>()
        var summaryUsedMb = 0.0
        var summaryRemainMb = 0.0
        var summaryQuotaMb = 0.0
        var voiceRemainMins = -1.0

        val pkgArray = dataObj.optJSONObject("productOFFRatable")
            ?.optJSONArray("ratableResourcePackages")
            ?: dataObj.optJSONArray("ratableResourcePackages")
            ?: JSONArray()

        for (i in 0 until pkgArray.length()) {
            val pkg = pkgArray.optJSONObject(i) ?: continue
            val pkgTitle = optText(pkg, "title", "ratableResourceName", "resourceName", "name", "productOFFName", "typeName")
            val pkgUnit = optText(pkg, "unit", "unitName", "measureUnit", "unitType", "flowUnit", "resUnit")
            val pkgRatableType = optText(pkg, "ratableResourceType", "ratableType", "serviceType", "iconType", "elemType")

            if (isVoiceOrSmsItem(pkgTitle, pkgUnit, "", pkgRatableType)) {
                if (isVoiceMetadata(pkgTitle, pkgUnit, pkgRatableType)) {
                    val vRem = pkg.optString("balanceAmount", "").toDoubleOrNull()
                    if (vRem != null && vRem >= 0.0) {
                        voiceRemainMins = if (voiceRemainMins < 0.0) vRem else voiceRemainMins + vRem
                    }
                }
                continue
            }

            val subArr = pkg.optJSONArray("productInfos") ?: JSONArray()
            var pkgFlowSubCount = 0
            var pkgFlowUsedMb = 0.0
            var pkgFlowRemainMb = 0.0

            for (j in 0 until subArr.length()) {
                val sub = subArr.optJSONObject(j) ?: continue
                val subResName = optText(sub, "ratableResourceName", "resourceName", "resName", "fluxName", "flowName")
                val subOfferName = optText(sub, "productOFFName", "productName", "offerName", "title", "name")
                val subUnit = optText(sub, "unit", "unitName", "measureUnit", "unitType", "flowUnit", "resUnit").ifBlank { pkgUnit }
                val subRatableType = optText(sub, "ratableResourceType", "ratableType", "serviceType", "iconType", "elemType").ifBlank { pkgRatableType }

                val subIsNonFlow = isVoiceOrSmsItem(subResName, subUnit, "", subRatableType) ||
                    (!subResName.contains("流量") && !subResName.contains("免流") &&
                        isVoiceOrSmsItem(subOfferName, subUnit, "", subRatableType))
                if (subIsNonFlow) {
                    val vName = subResName.ifBlank { subOfferName }
                    if (isVoiceMetadata(vName, subUnit, subRatableType)) {
                        val vRem = sub.optString("balanceAmount", "").toDoubleOrNull()
                        if (vRem != null && vRem >= 0.0) {
                            voiceRemainMins = if (voiceRemainMins < 0.0) vRem else voiceRemainMins + vRem
                        }
                    }
                    continue
                }

                val displayName = when {
                    subOfferName.isNotBlank() && subResName.isNotBlank() &&
                        subResName != subOfferName &&
                        (subResName.contains("定向") || subResName.contains("专属") || subResName.contains("免流") ||
                            subResName.contains("省内") || subResName.contains("日租") || subResName.contains("闲时")) &&
                        !subOfferName.contains(subResName) -> "$subOfferName · $subResName"
                    subOfferName.isNotBlank() -> subOfferName
                    subResName.isNotBlank() -> subResName
                    pkgTitle.isNotBlank() -> pkgTitle
                    else -> "流量包"
                }

                val sUsedMb = max(0.0, parseTrafficToMb(firstPresentValue(sub, "usageAmount", "used", "use"), subUnit, defaultUnitIsKb = true))
                val sRemainMb = max(0.0, parseTrafficToMb(firstPresentValue(sub, "balanceAmount", "balance", "remain"), subUnit, defaultUnitIsKb = true))
                val sTotalMb = max(0.0, parseTrafficToMb(firstPresentValue(sub, "ratableAmount", "totalAmount", "total"), subUnit, defaultUnitIsKb = true))
                val unlimited = sTotalMb >= 9_000_000.0 || sRemainMb >= 9_000_000.0 ||
                    (sTotalMb <= 0.0 && (displayName.contains("不限") || displayName.contains("畅享")))

                pkgFlowSubCount++
                pkgFlowUsedMb += sUsedMb
                if (!unlimited) pkgFlowRemainMb += sRemainMb
                summaryQuotaMb += if (unlimited) 0.0 else sTotalMb

                items += SubPackageItem(
                    title = displayName,
                    usedMb = round2(sUsedMb),
                    remainMb = if (unlimited) 0.0 else round2(sRemainMb),
                    totalMb = if (unlimited) 0.0 else round2(sTotalMb),
                    isUnlimited = unlimited,
                    category = classifyTelecomCategory("$displayName $subResName $pkgTitle", "", unlimited)
                )
            }

            if (subArr.length() == 0) {
                val pUsedMb = parseTrafficToMb(firstPresentValue(pkg, "usageAmount", "used"), pkgUnit, defaultUnitIsKb = true)
                val pRemainMb = parseTrafficToMb(firstPresentValue(pkg, "balanceAmount", "balance", "remain"), pkgUnit, defaultUnitIsKb = true)
                if (pUsedMb >= 0.0) summaryUsedMb += pUsedMb
                if (pRemainMb >= 0.0) summaryRemainMb += pRemainMb
            } else if (pkgFlowSubCount > 0) {
                if (pkgFlowSubCount == subArr.length()) {
                    val pUsedMb = parseTrafficToMb(firstPresentValue(pkg, "usageAmount", "used"), pkgUnit, defaultUnitIsKb = true)
                    val pRemainMb = parseTrafficToMb(firstPresentValue(pkg, "balanceAmount", "balance", "remain"), pkgUnit, defaultUnitIsKb = true)
                    summaryUsedMb += if (pUsedMb >= 0.0) pUsedMb else pkgFlowUsedMb
                    summaryRemainMb += if (pRemainMb >= 0.0) pRemainMb else pkgFlowRemainMb
                } else {
                    summaryUsedMb += pkgFlowUsedMb
                    summaryRemainMb += pkgFlowRemainMb
                }
            }
        }
        return Triple(items, doubleArrayOf(summaryUsedMb, summaryRemainMb, summaryQuotaMb), voiceRemainMins)
    }

    internal fun parseTelecomJsonForTest(root: JSONObject, defaultUnitIsKb: Boolean = false): FlowSnapshot {
        val appParsed = extractTelecomAppFlow(root, allowSummaryItems = true)
        val parsed = if (appParsed.items.isNotEmpty() || appParsed.summaryUsedMb >= 0 || appParsed.summaryRemainMb >= 0) {
            appParsed
        } else {
            extractTelecomFlowFromJson(root, defaultUnitIsKb)
        }
        return buildSnapshot(
            accountId = "test_telecom",
            packageName = parsed.packageName.ifBlank { "中国电信套餐" },
            items = parsed.items,
            summaryUsedMb = parsed.summaryUsedMb,
            summaryRemainMb = parsed.summaryRemainMb,
            summaryQuotaMb = parsed.summaryTotalMb,
            updatedCookie = null,
            rawSummary = "test",
            balanceText = parsed.balanceText,
            voiceText = parsed.voiceText,
            pointsText = parsed.pointsText
        )
    }

    private data class ParsedTelecomData(
        val packageName: String,
        val items: List<SubPackageItem>,
        val summaryUsedMb: Double,
        val summaryRemainMb: Double,
        val summaryTotalMb: Double,
        val balanceText: String = "-",
        val voiceText: String = "-",
        val pointsText: String = "-"
    )

    private fun extractTelecomAppFlow(
        root: JSONObject,
        allowSummaryItems: Boolean
    ): ParsedTelecomData {
        val items = mutableListOf<SubPackageItem>()
        var packageName = ""
        var summaryUsed = -1.0
        var summaryRemain = -1.0
        var summaryTotal = -1.0

        val responseData = root.optJSONObject("responseData") ?: root
        val dataObj = responseData.optJSONObject("data") ?: responseData
        val flowInfo = dataObj.optJSONObject("flowInfo") ?: responseData.optJSONObject("flowInfo")

        val balanceInfo = dataObj.optJSONObject("balanceInfo")
            ?: responseData.optJSONObject("balanceInfo")
            ?: root.optJSONObject("balanceInfo")
        val indexBalanceDataInfo = balanceInfo?.optJSONObject("indexBalanceDataInfo") ?: balanceInfo
        val balRaw = indexBalanceDataInfo?.let {
            optText(it, "balance", "indexBalance", "bal", "amount")
        }.orEmpty()
        var balanceText = "-"
        if (balRaw.isNotBlank()) {
            val balClean = balRaw.replace("元", "").trim()
            val balNum = balClean.toDoubleOrNull()
            balanceText = when {
                balNum != null -> "${String.format(Locale.US, "%.2f", balNum)}元"
                balClean.isNotBlank() -> "${balClean}元"
                else -> "-"
            }
        }

        val voiceInfo = dataObj.optJSONObject("voiceInfo")
            ?: responseData.optJSONObject("voiceInfo")
            ?: root.optJSONObject("voiceInfo")
        val voiceDataInfo = voiceInfo?.optJSONObject("voiceDataInfo") ?: voiceInfo
        val voiceRaw = voiceDataInfo?.let {
            optText(it, "balance", "voiceBalance", "remain", "surplus")
        }.orEmpty()
        var voiceText = "-"
        if (voiceRaw.isNotBlank()) {
            val voiceClean = voiceRaw.replace("分钟", "").replace("分", "").trim()
            val voiceNum = voiceClean.toDoubleOrNull()
            voiceText = when {
                voiceNum != null -> "${voiceNum.toInt()}分钟"
                voiceClean.isNotBlank() -> "${voiceClean}分钟"
                else -> "-"
            }
        }

        val pointInfo = dataObj.optJSONObject("pointInfo")
            ?: responseData.optJSONObject("pointInfo")
            ?: root.optJSONObject("pointInfo")
            ?: dataObj
        val pointRaw = pointInfo?.let {
            optText(it, "point", "pointValue", "totalPoint", "availPoint", "integral", "myPoint")
        }.orEmpty()
        var pointsText = "-"
        if (pointRaw.isNotBlank()) {
            val pClean = pointRaw.replace("积分", "").replace("分", "").trim()
            val pNum = pClean.toDoubleOrNull()
            pointsText = when {
                pNum != null -> if (pNum % 1.0 == 0.0) pNum.toLong().toString() else String.format(Locale.US, "%.1f", pNum)
                pClean.isNotBlank() && Regex("\\d").containsMatchIn(pClean) -> pClean
                else -> "-"
            }
        }

        val pkgCandidates = listOf(dataObj, responseData, flowInfo, root)
        for (candObj in pkgCandidates) {
            if (candObj == null || packageName.isNotBlank()) continue
            val cand = optText(
                candObj,
                "productName", "mainProductName", "mainOfferName", "productOfferName",
                "offerName", "packageName", "planName", "mealName", "comboName", "prodName"
            )
            if (cand.isNotBlank() && !cand.contains("流量包")) {
                packageName = cand
            }
        }

        if (flowInfo != null) {
            // 1. Parse totalAmount (values in KB by default)
            flowInfo.optJSONObject("totalAmount")?.let { totalObj ->
                val unit = optText(totalObj, "unit", "unitName", "flowUnit", "measureUnit")
                val uMb = parseTrafficToMb(firstPresentValue(totalObj, "used", "usedAmount", "use"), unit, defaultUnitIsKb = true)
                val rMb = parseTrafficToMb(firstPresentValue(totalObj, "balance", "remain", "surplus"), unit, defaultUnitIsKb = true)
                val tMb = parseTrafficToMb(firstPresentValue(totalObj, "total", "totalAmount", "all"), unit, defaultUnitIsKb = true)
                if (uMb >= 0) summaryUsed = round2(uMb)
                if (rMb >= 0) summaryRemain = round2(rMb)
                if (tMb >= 0) {
                    summaryTotal = round2(tMb)
                } else if (uMb >= 0 || rMb >= 0) {
                    summaryTotal = round2(max(0.0, uMb) + max(0.0, rMb))
                }
            }

            // 2. Parse flowList (items with title, leftTitle, leftTitleHh, rightTitle, rightTitleHh, rightTitleEnd)
            val flowList = flowInfo.optJSONArray("flowList") ?: dataObj.optJSONArray("flowList")
            if (flowList != null) {
                for (i in 0 until flowList.length()) {
                    val itemObj = flowList.optJSONObject(i) ?: continue
                    parseTelecomFlowListItem(itemObj)?.let { item ->
                        mergeUniqueItems(items, listOf(item))
                    }
                }
            }

            // 3. Parse commonFlow & specialAmount (values in KB by default) as fallback items if flowList had none
            if (allowSummaryItems && items.isEmpty()) {
                parseSummaryBucketObject(
                    rawNode = flowInfo.opt("commonFlow"),
                    defaultTitle = "通用流量",
                    category = BucketCategory.DOMESTIC
                )?.let { items += it }

                parseSummaryBucketObject(
                    rawNode = flowInfo.opt("specialAmount"),
                    defaultTitle = "专用/定向流量",
                    category = BucketCategory.DIRECT
                )?.let { items += it }
            }
        }

        // Fallback to general multi-schema parser if Telecom App specific fields yielded nothing
        if (items.isEmpty() && summaryUsed < 0 && summaryRemain < 0) {
            return extractTelecomFlowFromJson(root, defaultUnitIsKb = true).copy(
                balanceText = balanceText,
                voiceText = voiceText,
                pointsText = pointsText
            )
        }

        return ParsedTelecomData(
            packageName = packageName,
            items = items,
            summaryUsedMb = summaryUsed,
            summaryRemainMb = summaryRemain,
            summaryTotalMb = summaryTotal,
            balanceText = balanceText,
            voiceText = voiceText,
            pointsText = pointsText
        )
    }

    private fun parseSummaryBucketObject(
        rawNode: Any?,
        defaultTitle: String,
        category: BucketCategory
    ): SubPackageItem? {
        if (rawNode == null || rawNode === JSONObject.NULL) return null
        return when (rawNode) {
            is JSONObject -> {
                val unit = optText(rawNode, "unit", "unitName", "flowUnit", "measureUnit")
                val uMb = parseTrafficToMb(firstPresentValue(rawNode, "used", "usedAmount", "use"), unit, defaultUnitIsKb = true)
                val rMb = parseTrafficToMb(firstPresentValue(rawNode, "balance", "remain", "surplus"), unit, defaultUnitIsKb = true)
                val tMb = parseTrafficToMb(firstPresentValue(rawNode, "total", "totalAmount", "all"), unit, defaultUnitIsKb = true)
                if (uMb < 0 && rMb < 0 && tMb < 0) return null
                val used = max(0.0, uMb)
                val remain = if (rMb >= 0) rMb else if (tMb >= 0 && uMb >= 0) max(0.0, tMb - uMb) else 0.0
                val total = max(max(0.0, tMb), used + remain)
                val title = optText(rawNode, "title", "name").ifBlank { defaultTitle }
                if (FlowCalculator.isNonTrafficUnit(unit) || FlowCalculator.isNonTrafficResourceTitle(title)) return null
                SubPackageItem(
                    title = title,
                    category = category,
                    usedMb = round2(used),
                    remainMb = round2(remain),
                    totalMb = round2(total)
                )
            }
            else -> {
                val rMb = parseTrafficToMb(rawNode, "", defaultUnitIsKb = true)
                if (rMb < 0) null else SubPackageItem(
                    title = defaultTitle,
                    category = category,
                    usedMb = 0.0,
                    remainMb = round2(rMb),
                    totalMb = round2(rMb)
                )
            }
        }
    }

    private fun parseTelecomFlowListItem(obj: JSONObject): SubPackageItem? {
        val title = optText(
            obj,
            "title", "fluxName", "flowName", "packageName", "productName", "name"
        )
        if (title.isBlank()) return null

        val leftTitle = optText(obj, "leftTitle", "leftBottomTitle")
        val leftTitleHh = optText(obj, "leftTitleHh")
        val rightTitle = optText(obj, "rightTitle", "rightBottomTitle")
        val rightTitleHh = optText(obj, "rightTitleHh")
        val rightTitleEnd = optText(obj, "rightTitleEnd", "totalUnit")
        val unitText = optText(obj, "unit", "unitName", "flowUnit", "measureUnit", "resUnit", "unitType", "totalUnit")
        val resType = optText(obj, "resType", "fluxType", "flowType", "type", "resourceType")
        val ratableType = optText(obj, "ratableResourceType", "ratableType", "serviceType", "iconType", "elemType")

        if (isVoiceOrSmsItem(title, unitText, resType, ratableType) ||
            listOf(leftTitle, leftTitleHh, rightTitle, rightTitleHh, rightTitleEnd).any {
                FlowCalculator.isNonTrafficUnit(it) || FlowCalculator.isNonTrafficResourceTitle(it)
            }
        ) {
            return null
        }

        // Check if this item uses Telecom flowList title fields
        val hasTitleFields = optText(obj, "leftTitle").isNotBlank() || leftTitleHh.isNotBlank() ||
            optText(obj, "rightTitle").isNotBlank() || rightTitleHh.isNotBlank()

        if (!hasTitleFields) {
            // Try standard numeric fields
            val usedRaw = firstPresentValue(obj, "used", "usedFlux", "usedAmount", "useAmount", "usedFlow", "use")
            val remainRaw = firstPresentValue(obj, "balance", "remain", "left", "surplus", "remainFlux", "remainAmount")
            val totalRaw = firstPresentValue(obj, "total", "all", "totalFlux", "totalAmount", "quota")
            if (usedRaw == null && remainRaw == null && totalRaw == null) return null

            val unitHint = unitText.ifBlank { inferTelecomUnitFromObject(obj) }
            val defaultKb = unitHint.isBlank()
            var usedMb = parseTrafficToMb(usedRaw, unitHint, defaultKb)
            var remainMb = parseTrafficToMb(remainRaw, unitHint, defaultKb)
            var totalMb = parseTrafficToMb(totalRaw, unitHint, defaultKb)
            val isUnlimited = isUnlimitedPackage(title, resType, obj, totalMb, remainMb)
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
            val endDate = optText(obj, "endDate", "expireTime", "effEndDate", "invalidTime", "expireDate")
            return SubPackageItem(
                title = title,
                category = classifyTelecomCategory(title, resType, isUnlimited),
                usedMb = round2(usedMb),
                remainMb = round2(remainMb),
                totalMb = round2(totalMb),
                isUnlimited = isUnlimited,
                endDate = endDate
            )
        }

        val endUnit = extractUnitFromText(rightTitleEnd)
        val leftIsRemain = leftTitle.contains("剩") && !leftTitle.contains("用")
        val rightIsUsed = rightTitle.contains("用") && !rightTitle.contains("剩")
        val swapSides = leftIsRemain || rightIsUsed

        val usedLabel = if (swapSides) rightTitle else leftTitle
        val usedNumStr = if (swapSides) rightTitleHh else leftTitleHh
        val remainLabel = if (swapSides) leftTitle else rightTitle
        val remainNumStr = if (swapSides) leftTitleHh else rightTitleHh

        var usedMb = parseTitleSideToMb(usedNumStr, usedLabel, endUnit)
        var remainOrTotalMb = parseTitleSideToMb(remainNumStr, remainLabel, endUnit)

        val rightIsTotal = remainLabel.contains("总") || remainLabel.contains("共")
        var remainMb = if (rightIsTotal && remainOrTotalMb >= 0 && usedMb >= 0) {
            max(0.0, remainOrTotalMb - usedMb)
        } else {
            remainOrTotalMb
        }
        var totalMb = if (rightIsTotal && remainOrTotalMb >= 0) {
            remainOrTotalMb
        } else {
            max(0.0, usedMb) + max(0.0, remainMb)
        }

        val combinedText = "$title $leftTitle $leftTitleHh $rightTitle $rightTitleHh $rightTitleEnd"
        val isUnlimited = isUnlimitedPackage(combinedText, "", obj, totalMb, remainMb)
        if (isUnlimited) {
            usedMb = max(0.0, usedMb)
            remainMb = 0.0
            totalMb = usedMb
        } else {
            if (usedMb < 0 && remainMb < 0) return null
            usedMb = max(0.0, usedMb)
            remainMb = max(0.0, remainMb)
            totalMb = max(totalMb, usedMb + remainMb)
        }

        val endDate = optText(obj, "endDate", "expireTime", "effEndDate", "invalidTime", "expireDate")
            .ifBlank {
                if (endUnit.isBlank() && rightTitleEnd.isNotBlank() &&
                    (Regex("\\d").containsMatchIn(rightTitleEnd) || rightTitleEnd.contains("有效") || rightTitleEnd.contains("到期"))
                ) {
                    rightTitleEnd
                } else {
                    ""
                }
            }

        return SubPackageItem(
            title = title,
            category = classifyTelecomCategory(title, "", isUnlimited),
            usedMb = round2(usedMb),
            remainMb = round2(remainMb),
            totalMb = round2(totalMb),
            isUnlimited = isUnlimited,
            endDate = endDate
        )
    }

    private fun parseTitleSideToMb(hhText: String, labelText: String, fallbackUnit: String): Double {
        val primary = hhText.trim()
        val secondary = labelText.trim()
        val target = when {
            primary.isNotEmpty() && Regex("\\d").containsMatchIn(primary) -> primary
            secondary.isNotEmpty() && Regex("\\d").containsMatchIn(secondary) -> secondary
            else -> return -1.0
        }
        val targetUnit = extractUnitFromText(target)
        val unitHint = targetUnit.ifBlank { extractUnitFromText(secondary) }.ifBlank { fallbackUnit }
        return parseTrafficToMb(target, unitHint, defaultUnitIsKb = false)
    }

    private fun extractUnitFromText(text: String): String {
        val upper = text.trim().uppercase(Locale.ROOT)
        if (upper.isEmpty()) return ""
        val match = Regex("(TB|GB|MB|KB)").find(upper)
        if (match != null) return match.value
        if (upper in setOf("T", "G", "M", "K", "B")) return upper
        val trailing = Regex("\\d\\s*([TGMKB])(?:\\b|$)").find(upper)
        return trailing?.groupValues?.getOrNull(1).orEmpty()
    }

    private fun extractTelecomFlowFromJson(root: JSONObject, defaultUnitIsKb: Boolean): ParsedTelecomData {
        val items = mutableListOf<SubPackageItem>()
        var packageName = ""
        var summaryUsed = -1.0
        var summaryRemain = -1.0
        var summaryTotal = -1.0

        var balanceText = "-"
        var voiceText = "-"
        var pointsText = "-"

        val visitedObjects = mutableListOf<JSONObject>()
        collectObjects(
            root,
            visitedObjects,
            maxDepth = 6,
            skipKeys = setOf("voiceInfo", "voiceDataInfo", "smsInfo", "mmsInfo", "balanceInfo", "pointInfo", "chargeBean")
        )
        val allObjects = mutableListOf<JSONObject>()
        collectObjects(root, allObjects, maxDepth = 6)

        for (obj in visitedObjects) {
            if (packageName.isBlank()) {
                val cand = optText(
                    obj,
                    "productName", "mainProductName", "offerName", "packageName",
                    "planName", "mealName", "comboName", "prodName"
                )
                if (cand.isNotBlank() && !cand.contains("流量包")) {
                    packageName = cand
                }
            }

            if (balanceText == "-") {
                val balRaw = optText(
                    obj,
                    "totalBalanceAvailable", "balanceAvailable", "cashBalance",
                    "useableBalance", "realBalance", "indexBalance", "leftBalance",
                    "feeBalance"
                )
                if (balRaw.isNotBlank() && balRaw != "-") {
                    val clean = balRaw.replace("元", "").trim()
                    val num = clean.toDoubleOrNull()
                    if (num != null) {
                        balanceText = "${String.format(Locale.US, "%.2f", num)}元"
                    }
                }
            }

            if (voiceText == "-") {
                val voiceRaw = optText(
                    obj,
                    "voiceBalance", "remainVoice", "voiceRemain", "canUseVoice"
                )
                if (voiceRaw.isNotBlank() && voiceRaw != "-") {
                    val clean = voiceRaw.replace("分钟", "").replace("分", "").trim()
                    val num = clean.toDoubleOrNull()
                    if (num != null) {
                        voiceText = "${num.toInt()}分钟"
                    }
                }
            }

            if (pointsText == "-") {
                val pointRaw = optText(
                    obj,
                    "pointValue", "availPoint", "totalPoint", "myPoint", "integral"
                )
                if (pointRaw.isNotBlank() && pointRaw != "-") {
                    val clean = pointRaw.replace("积分", "").replace("分", "").trim()
                    val num = clean.toDoubleOrNull()
                    if (num != null) {
                        pointsText = if (num % 1.0 == 0.0) num.toLong().toString() else String.format(Locale.US, "%.1f", num)
                    }
                }
            }

            // Summary block (e.g. qryImportantData -> flowInfo)
            val flowInfo = obj.optJSONObject("flowInfo") ?: obj.optJSONObject("flowSummary") ?: obj
            val hasSummaryKeys = flowInfo.has("flowUsed") || flowInfo.has("flowBalance") ||
                flowInfo.has("flowTotal") || flowInfo.has("commonUsed") ||
                flowInfo.has("canUseFlowAll") || flowInfo.has("usedFlow") ||
                flowInfo.has("surplusFlow") || flowInfo.has("totalFlow")

            if (hasSummaryKeys) {
                val unit = optText(flowInfo, "unit", "unitName", "flowUnit", "measureUnit")
                val usedVal = firstPresentValue(flowInfo, "flowUsed", "usedFlow", "totalUsedFlow", "useFlow")
                val remainVal = firstPresentValue(flowInfo, "flowBalance", "surplusFlow", "balanceFlow", "remainFlow", "canUseFlowAll")
                val totalVal = firstPresentValue(flowInfo, "flowTotal", "totalFlow", "allFlow")

                val uMb = parseTrafficToMb(usedVal, unit, defaultUnitIsKb)
                val rMb = parseTrafficToMb(remainVal, unit, defaultUnitIsKb)
                val tMb = parseTrafficToMb(totalVal, unit, defaultUnitIsKb)

                if (uMb >= 0 && summaryUsed < 0) summaryUsed = uMb
                if (rMb >= 0 && summaryRemain < 0) summaryRemain = rMb
                if (tMb >= 0 && summaryTotal < 0) summaryTotal = tMb

                // Also synthesize domestic/direct items from common/special summary if no array items exist
                val commonUsed = parseTrafficToMb(firstPresentValue(flowInfo, "commonUsed", "generalUsed"), unit, defaultUnitIsKb)
                val commonRemain = parseTrafficToMb(firstPresentValue(flowInfo, "commonBalance", "commonSurplus", "generalBalance"), unit, defaultUnitIsKb)
                val specialUsed = parseTrafficToMb(firstPresentValue(flowInfo, "specialUsed", "directUsed"), unit, defaultUnitIsKb)
                val specialRemain = parseTrafficToMb(firstPresentValue(flowInfo, "specialBalance", "specialSurplus", "directBalance"), unit, defaultUnitIsKb)

                if (commonUsed >= 0 || commonRemain >= 0) {
                    val u = max(0.0, commonUsed)
                    val r = max(0.0, commonRemain)
                    mergeUniqueItems(
                        items,
                        listOf(
                            SubPackageItem(
                                title = "通用流量汇总",
                                category = BucketCategory.DOMESTIC,
                                usedMb = u,
                                remainMb = r,
                                totalMb = u + r
                            )
                        )
                    )
                }
                if (specialUsed >= 0 || specialRemain >= 0) {
                    val u = max(0.0, specialUsed)
                    val r = max(0.0, specialRemain)
                    mergeUniqueItems(
                        items,
                        listOf(
                            SubPackageItem(
                                title = "定向/专属流量汇总",
                                category = BucketCategory.DIRECT,
                                usedMb = u,
                                remainMb = r,
                                totalMb = u + r
                            )
                        )
                    )
                }
            }

            // Package arrays
            val arrayKeys = listOf(
                "fluxPackages", "userFluxPackages", "fluxPackage", "packageList",
                "fluxList", "flowList", "items", "itemList", "resources",
                "detailList", "resList", "offerList", "ratableResourceList",
                "productOFFInfo", "productInfos"
            )
            for (arrKey in arrayKeys) {
                val arr = obj.optJSONArray(arrKey) ?: continue
                parsePackageArray(arr, defaultUnitIsKb, items)
            }
        }

        // Also sum voice items if no summary voice balance field was present
        if (voiceText == "-") {
            var voiceMinSum = -1.0
            for (obj in allObjects) {
                val unit = optText(obj, "unit", "unitName", "measureUnit")
                val name = optText(obj, "ratableResourceName", "resName", "title", "name")
                val isVoice = unit.contains("分") ||
                    ((name.contains("语音") || name.contains("通话")) && !name.contains("流量"))
                if (isVoice) {
                    val rawNum = firstPresentValue(obj, "balance", "remain", "balanceAmount", "remainAmount")
                        ?.toString()?.replace(Regex("[^0-9.-]"), "")?.toDoubleOrNull()
                    if (rawNum != null && rawNum >= 0.0) {
                        voiceMinSum = if (voiceMinSum < 0.0) rawNum else voiceMinSum + rawNum
                    }
                }
            }
            if (voiceMinSum >= 0.0) {
                voiceText = "${voiceMinSum.toInt()}分钟"
            }
        }

        // Handle top-level items array wrapper
        root.optJSONArray("fluxPackages")?.let { parsePackageArray(it, defaultUnitIsKb, items) }

        return ParsedTelecomData(
            packageName = packageName,
            items = items,
            summaryUsedMb = summaryUsed,
            summaryRemainMb = summaryRemain,
            summaryTotalMb = summaryTotal,
            balanceText = balanceText,
            voiceText = voiceText,
            pointsText = pointsText
        )
    }

    private fun parsePackageArray(
        arr: JSONArray,
        defaultUnitIsKb: Boolean,
        out: MutableList<SubPackageItem>
    ) {
        val parsed = mutableListOf<SubPackageItem>()
        for (i in 0 until arr.length()) {
            val itemObj = arr.optJSONObject(i) ?: continue

            val ownResName = optText(itemObj, "ratableResourceName", "resourceName", "resName", "fluxName", "flowName")
            val ownTitle = optText(
                itemObj,
                "productName", "packageName", "productOFFName", "offerName", "fluxName", "flowName",
                "resName", "ratableResourceName", "title", "name", "typeName", "acctItemName"
            )
            val unitText = optText(itemObj, "unit", "unitName", "flowUnit", "measureUnit", "resUnit", "unitType", "totalUnit")
            val resType = optText(itemObj, "resType", "fluxType", "flowType", "type", "resourceType")
            val ratableType = optText(itemObj, "ratableResourceType", "ratableType", "serviceType", "iconType", "elemType")

            // Check parent wrapper BEFORE recursing into nested arrays so voice wrappers never leak children
            if (isVoiceOrSmsItem(ownResName, unitText, resType, ratableType) ||
                (!ownResName.contains("流量") && !ownResName.contains("免流") &&
                    isVoiceOrSmsItem(ownTitle, unitText, resType, ratableType))
            ) {
                continue
            }

            // Nested sub-arrays (e.g. productOFFInfo -> productInfo / fluxList / productInfos)
            val nestedKeys = listOf("fluxList", "flowList", "items", "resources", "subItems", "details", "ratableResources", "productInfos")
            var hasNested = false
            for (nk in nestedKeys) {
                val subArr = itemObj.optJSONArray(nk)
                if (subArr != null && subArr.length() > 0) {
                    parsePackageArray(subArr, defaultUnitIsKb, out)
                    hasNested = true
                }
            }

            val title = ownTitle.ifBlank { if (hasNested) "" else "流量包" }
            if (title.isBlank()) continue

            val usedRaw = firstPresentValue(
                itemObj,
                "used", "usedFlux", "usedAmount", "useAmount", "usedFlow", "use", "usage", "usedNum", "usedValue"
            )
            val remainRaw = firstPresentValue(
                itemObj,
                "balance", "remain", "left", "surplus", "remainFlux", "balanceAmount",
                "remainAmount", "leftAmount", "surplusFlow", "remainFlow", "balanceNum"
            )
            val totalRaw = firstPresentValue(
                itemObj,
                "total", "all", "totalFlux", "totalAmount", "ratableAmount", "maxAmount", "quota", "totalFlow"
            )

            // Must have at least one traffic metric
            if (usedRaw == null && remainRaw == null && totalRaw == null) continue

            val unitHint = unitText.ifBlank { inferTelecomUnitFromObject(itemObj) }
            val itemDefaultKb = if (unitHint.isNotBlank()) false else defaultUnitIsKb

            var usedMb = parseTrafficToMb(usedRaw, unitHint, itemDefaultKb)
            var remainMb = parseTrafficToMb(remainRaw, unitHint, itemDefaultKb)
            var totalMb = parseTrafficToMb(totalRaw, unitHint, itemDefaultKb)

            val isUnlimited = isUnlimitedPackage(title, resType, itemObj, totalMb, remainMb)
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

            val endDate = optText(itemObj, "endDate", "expireTime", "effEndDate", "invalidTime", "expireDate")
            val category = classifyTelecomCategory(title, resType, isUnlimited)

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

    private fun inferTelecomUnitFromObject(obj: JSONObject): String {
        val candidates = listOf("used", "usedFlux", "balance", "remain", "total", "ratableAmount")
        for (k in candidates) {
            val v = obj.opt(k)
            if (v is Number) {
                val d = v.toDouble()
                // Large integer like 31457280 (30GB in KB) or 1048576 (1GB in KB)
                if (d >= 500_000.0) return "KB"
            }
        }
        return ""
    }

    private fun isExplicitDataUnit(unit: String): Boolean {
        val u = unit.trim().uppercase(Locale.ROOT)
        if (u.isEmpty()) return false
        return u.contains("TB") || u.contains("GB") || u.contains("MB") || u.contains("KB") ||
            u in setOf("T", "G", "M", "K", "B", "BYTE", "03", "04", "05")
    }

    private fun isVoiceMetadata(title: String, unit: String, ratableType: String): Boolean {
        val u = unit.trim().lowercase(Locale.ROOT)
        if (u.contains("分") || u.contains("秒") || u.contains("小时") || u == "min" || u == "mins" || u.contains("minute")) {
            return true
        }
        val hasFlowInTitle = title.contains("流量") || title.contains("免流")
        val rt = ratableType.trim().lowercase(Locale.ROOT)
        if (!hasFlowInTitle && rt in setOf("1", "01", "11", "voice", "call")) {
            return true
        }
        return FlowCalculator.isNonTrafficResourceTitle(title) &&
            (title.contains("通话") || title.contains("语音") || title.contains("主叫") ||
                title.contains("被叫") || title.contains("分钟") || title.contains("亲情") ||
                title.contains("短号") || title.contains("互拨") || title.contains("固话"))
    }

    private fun isVoiceOrSmsItem(
        title: String,
        unit: String,
        resType: String,
        ratableType: String = ""
    ): Boolean {
        if (FlowCalculator.isNonTrafficUnit(unit)) {
            return true
        }
        val hasFlowInTitle = title.contains("流量") || title.contains("免流")
        val rt = ratableType.trim().lowercase(Locale.ROOT)
        val res = resType.trim().lowercase(Locale.ROOT)
        if (!hasFlowInTitle) {
            if (rt in setOf("1", "01", "11", "2", "02", "21", "voice", "call", "sms", "mms", "message", "point", "fee", "wlan")) {
                return true
            }
            if (res in setOf("voice", "call", "sms", "mms", "message", "point", "fee", "wlan")) {
                return true
            }
        }
        // Even if unit was omitted or defaulted, explicit non-flow resource titles like "国内通话" / "5G套餐-国内语音" must be excluded
        if (title.isNotBlank() && FlowCalculator.isNonTrafficResourceTitle(title)) {
            return true
        }
        return false
    }

    private fun isUnlimitedPackage(
        title: String,
        resType: String,
        obj: JSONObject,
        totalMb: Double,
        remainMb: Double
    ): Boolean {
        val lower = "$title $resType".lowercase(Locale.ROOT)
        if (lower.contains("不限") || lower.contains("畅享") || lower.contains("达量降速") || lower.contains("无限")) {
            return true
        }
        val flag = optText(obj, "isUnlimited", "unlimited", "infiniteFlag")
        if (flag == "1" || flag.equals("true", ignoreCase = true)) return true
        if (totalMb >= 9_000_000.0 || remainMb >= 9_000_000.0) return true
        return false
    }

    private fun classifyTelecomCategory(
        title: String,
        resType: String,
        isUnlimited: Boolean
    ): BucketCategory {
        val text = "$title $resType".lowercase(Locale.ROOT)
        return when {
            text.contains("定向") || text.contains("专属") || text.contains("免流") ||
                text.contains("抖音") || text.contains("快手") || text.contains("头条") ||
                text.contains("腾讯") || text.contains("阿里") || text.contains("百度") ||
                text.contains("网易") || text.contains("哔哩") || text.contains("b站") ||
                text.contains("爱奇艺") || text.contains("优酷") || text.contains("芒果") ||
                text.contains("微博") || text.contains("微信") || text.contains("游戏") ||
                text.contains("视频") -> BucketCategory.DIRECT

            text.contains("公免") || text.contains("免费") || text.contains("赠送") ||
                text.contains("福利") || text.contains("签到") || text.contains("权益") -> BucketCategory.PUBLIC_FREE

            isUnlimited -> BucketCategory.UNLIMITED

            text.contains("省内") || text.contains("本地") || text.contains("区域") ||
                text.contains("校园") || text.contains("闲时") || text.contains("夜间") -> BucketCategory.PROVINCE

            text.contains("日租") || text.contains("日包") || text.contains("小时") ||
                text.contains("天包") -> BucketCategory.DAILY_RENT

            else -> BucketCategory.DOMESTIC
        }
    }

    private fun parseTrafficToMb(value: Any?, unitHint: String?, defaultUnitIsKb: Boolean): Double {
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
                    hint.contains("GB") || hint == "G" || hint == "05" -> num * 1024.0
                    hint.contains("MB") || hint == "M" || hint == "04" -> num
                    hint.contains("KB") || hint == "K" || hint == "03" -> num / 1024.0
                    hint == "B" || hint == "BYTE" -> num / (1024.0 * 1024.0)
                    defaultUnitIsKb -> num / 1024.0
                    else -> num
                }
            }
        }
    }

    private fun buildSnapshot(
        accountId: String,
        packageName: String,
        items: List<SubPackageItem>,
        summaryUsedMb: Double,
        summaryRemainMb: Double,
        summaryQuotaMb: Double,
        updatedCookie: String?,
        updatedToken: String? = null,
        rawSummary: String,
        balanceText: String = "-",
        voiceText: String = "-",
        pointsText: String = "-"
    ): FlowSnapshot {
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
        else max(0.0, summaryUsedMb).takeIf { summaryUsedMb >= 0 } ?: itemsUsed

        val totalRemain = if (meteredItems.isNotEmpty() && (itemsRemain > 0.0 || summaryRemainMb < 0)) itemsRemain
        else max(0.0, summaryRemainMb).takeIf { summaryRemainMb >= 0 } ?: itemsRemain

        val totalQuota = when {
            itemsQuota > 0.0 -> max(itemsQuota, totalUsed + totalRemain)
            summaryQuotaMb >= 0.0 -> max(summaryQuotaMb, totalUsed + totalRemain)
            else -> totalUsed + totalRemain
        }

        // If summary totals exist and there were no domestic items parsed, credit summary to domestic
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

        return FlowSnapshot(
            accountId = accountId,
            carrier = Carrier.TELECOM,
            packageName = packageName.ifBlank { "中国电信套餐" },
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
            updatedToken = updatedToken,
            rawSummary = rawSummary,
            balanceText = balanceText.ifBlank { "-" },
            voiceText = voiceText.ifBlank { "-" },
            pointsText = pointsText.ifBlank { "-" }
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

    private fun round2(v: Double): Double = (v * 100.0).roundToInt() / 100.0

    // endregion
}
