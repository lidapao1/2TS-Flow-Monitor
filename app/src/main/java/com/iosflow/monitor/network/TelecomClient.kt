package com.iosflow.monitor.network

import com.iosflow.monitor.model.AuthMode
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
import kotlin.math.roundToInt

/**
 * China Telecom (中国电信) traffic query client.
 *
 * Supports:
 * - [AuthMode.DIRECT_LOGIN] / [AuthMode.PHONE_TOKEN]: Telecom App API (`appfuwu.189.cn:9021` & v2 gateway)
 * - [AuthMode.WEB_COOKIE] / [AuthMode.MANUAL_COOKIE]: H5 endpoints (`e.189.cn`, `wapside.189.cn:9001`)
 *   plus automatic fallback to captured WebView XHR/fetch JSON in [CarrierAccount.extraJson].
 *
 * JSON parsing and snapshot normalization live in [TelecomFlowParser].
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
            if (canUseCapturedXhrFallback(account, onNetworkException = true)) {
                TelecomFlowParser.parseCapturedExtraJson(account, account.extraJson, updatedCookie = null)?.let {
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

    internal fun parseTelecomV2UserPackageForTest(
        dataObj: JSONObject
    ): Triple<MutableList<SubPackageItem>, DoubleArray, Double> =
        TelecomFlowParser.parseTelecomV2UserPackage(dataObj)

    internal fun parseTelecomJsonForTest(root: JSONObject, defaultUnitIsKb: Boolean = false): FlowSnapshot =
        TelecomFlowParser.parseTelecomJsonForTest(root, defaultUnitIsKb)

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
                TelecomFlowParser.parseCapturedExtraJson(account, account.extraJson, null)?.let {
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
                userId = userId,
                updatedToken = refreshedToken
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
                rawDiagnostic = diagnostics,
                updatedToken = refreshedToken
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
            val parsed = TelecomFlowParser.extractTelecomAppFlow(fluxJson, allowSummaryItems = false)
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
            val parsed = TelecomFlowParser.extractTelecomAppFlow(importantJson, allowSummaryItems = items.isEmpty())
            if (parsed.items.isNotEmpty() && items.isEmpty()) {
                items += parsed.items
            } else if (parsed.items.isNotEmpty()) {
                TelecomFlowParser.mergeUniqueItems(items, parsed.items)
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
                TelecomFlowParser.parseCapturedExtraJson(account, account.extraJson, null)?.let {
                    return QueryResult.Success(it.copy(updatedToken = refreshedToken))
                }
            }
            val authExpired = isTelecomErrorAuthExpired(fluxJson) || isTelecomErrorAuthExpired(importantJson)
            return QueryResult.Error(
                message = extractTelecomErrorMsg(fluxJson, importantJson)
                    ?: "未能解析电信流量数据，请检查手机号与 Token",
                authExpired = authExpired,
                rawDiagnostic = diagnostics,
                updatedToken = refreshedToken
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

        val snapshot = TelecomFlowParser.buildSnapshot(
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
        val expiredCodes = setOf("1001", "2001", "X201", "X110")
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
        userId: String,
        updatedToken: String? = null
    ): QueryResult {
        val encodedPhone = CarrierAuthService.transNumber(phone, encode = true)
        val diag = StringBuilder()
        val assetPlan = MultiCarrierRepository.resolveAssetFetchPlan(account.id)

        // 1. Flow pool (KB -> MB) first — catches authExpired immediately on steady-state polls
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
                rawDiagnostic = diag.toString(),
                updatedToken = updatedToken
            )
        }
        val (items, v2Totals, v2PkgVoiceRemain) = TelecomFlowParser.parseTelecomV2UserPackage(pkgOut.data)
        val summaryUsedMb = v2Totals[0]
        val summaryRemainMb = v2Totals[1]
        val summaryQuotaMb = v2Totals[2]

        // 2. Balance (throttled via 30-min assetPlan to avoid extra radio calls on every background poll)
        var balanceText = "-"
        var balErrorDesc = ""
        if (assetPlan.fetchBalance) {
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
            balErrorDesc = balOut.errorDesc
            if (balOut.authExpired) {
                return QueryResult.Error(
                    message = "电信登录已过期（${balOut.errorDesc}），请重新获取短信验证码登录",
                    authExpired = true,
                    rawDiagnostic = diag.toString(),
                    updatedToken = updatedToken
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
        }

        // 3. Integral / Points (throttled via 30-min assetPlan)
        var pointsText = "-"
        if (assetPlan.fetchPoints) {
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
        }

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
                    vRemain != null -> TelecomFlowParser.formatVoiceMinutesOrUnlimited(vRemain)
                    vUsed != null && vTotal != null -> {
                        if (vTotal >= 99_999.0) "不限量" else "${vUsed.roundToInt()}/${vTotal.roundToInt()}分钟"
                    }
                    else -> "-"
                }
            }
        }
        if (voiceText == "-" && v2PkgVoiceRemain >= 0.0) {
            voiceText = TelecomFlowParser.formatVoiceMinutesOrUnlimited(v2PkgVoiceRemain)
        }

        if (items.isEmpty() && balanceText == "-" && summaryUsedMb == 0.0 && summaryRemainMb == 0.0) {
            return QueryResult.Error(
                message = pkgOut.errorDesc.ifBlank { balErrorDesc }.ifBlank { "未能获取电信 v2 套餐数据" },
                authExpired = false,
                rawDiagnostic = diag.toString(),
                updatedToken = updatedToken
            )
        }

        MultiCarrierRepository.markAssetsFetched(
            accountId = account.id,
            fetchedBalance = assetPlan.fetchBalance && balanceText != "-",
            fetchedPoints = assetPlan.fetchPoints && pointsText != "-"
        )

        val snapshot = TelecomFlowParser.buildSnapshot(
            accountId = account.id,
            packageName = packageName,
            items = items,
            summaryUsedMb = summaryUsedMb,
            summaryRemainMb = summaryRemainMb,
            summaryQuotaMb = if (summaryQuotaMb > 0.0) summaryQuotaMb else (summaryUsedMb + summaryRemainMb),
            updatedCookie = null,
            updatedToken = updatedToken,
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
                TelecomFlowParser.parseCapturedExtraJson(account, account.extraJson, null)?.let {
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

        if (isAuthFailure(pkgResp) && isAuthFailure(balanceResp)) {
            if (savedPassword.isNotBlank() && cleanPhone.length == 11) {
                return queryByPhoneToken(account)
            }
            return QueryResult.Error(
                message = "电信网页 Cookie 已过期，请重新登录提取",
                authExpired = true,
                rawDiagnostic = "package_detail(${pkgResp.code}): ${pkgResp.body.take(300)}\nbalance(${balanceResp.code}): ${balanceResp.body.take(300)}",
                updatedCookie = updatedCookie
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
            val parsed = TelecomFlowParser.extractTelecomFlowFromJson(pkgJson, defaultUnitIsKb = false)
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
            val parsed = TelecomFlowParser.extractTelecomFlowFromJson(balJson, defaultUnitIsKb = false)
            if (parsed.items.isNotEmpty()) TelecomFlowParser.mergeUniqueItems(items, parsed.items)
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
                val parsed = TelecomFlowParser.extractTelecomFlowFromJson(wapJson, defaultUnitIsKb = true)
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

        val finalUpdatedCookie = if (currentCookie != account.cookie.trim() && currentCookie.isNotBlank()) {
            currentCookie
        } else {
            updatedCookie
        }

        if (items.isNotEmpty() || summaryUsed >= 0 || summaryRemain >= 0) {
            MultiCarrierRepository.markAssetsFetched(
                accountId = account.id,
                fetchedBalance = assetPlan.fetchBalance && balanceText != "-",
                fetchedPoints = assetPlan.fetchPoints && pointsText != "-"
            )
            return QueryResult.Success(
                TelecomFlowParser.buildSnapshot(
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
                rawDiagnostic = diagnostics,
                updatedCookie = finalUpdatedCookie
            )
        }

        if (canUseCapturedXhrFallback(account, onNetworkException = false)) {
            TelecomFlowParser.parseCapturedExtraJson(account, account.extraJson, finalUpdatedCookie)?.let {
                return QueryResult.Success(it)
            }
        }

        val errMsg = extractTelecomErrorMsg(pkgJson, balJson, wapResp?.jsonOrNull())
            ?: "电信接口返回非预期数据（可能是省级网厅或签名校验限制），请在内置浏览器打开套餐余量页后提取"
        return QueryResult.Error(
            message = errMsg,
            authExpired = false,
            rawDiagnostic = diagnostics,
            updatedCookie = finalUpdatedCookie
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
                val phone = TelecomFlowParser.optText(innerHeader, "phoneNum", "phone", "mobile", "account")
                    .ifBlank { fallbackPhone.trim() }
                val token = TelecomFlowParser.optText(innerHeader, "token", "accessToken", "authToken")
                val userId = TelecomFlowParser.optText(innerHeader, "userId", "uid")
                val sessionKey = TelecomFlowParser.optText(innerHeader, "sessionKey", "sessionId")
                val extra = mutableMapOf<String, String>()
                listOf("provinceCode", "cityCode", "loginType", "timestamp").forEach { k ->
                    val v = TelecomFlowParser.optText(innerHeader, k)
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
        if (lowerUrl.contains("/login") || lowerUrl.contains("login.") || lowerUrl.contains("oauth")) {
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
            val respCode = TelecomFlowParser.optText(responseData, "resultCode", "code", "errorCode")
            if (respCode.isNotBlank() && respCode !in setOf("0", "0000", "00000", "200", "10000", "true", "success")) {
                val dataObj = responseData.optJSONObject("data")
                val hasData = dataObj?.has("flowInfo") == true ||
                    dataObj?.has("flowList") == true ||
                    responseData.has("fluxPackages")
                if (!hasData) return true
            }
        }

        val code = TelecomFlowParser.optText(json, "resultCode", "code", "errorCode", "retCode", "resCode")
        if (code.isNotBlank() && code !in setOf("0", "0000", "00000", "200", "10000", "true", "success")) {
            val hasData = json.has("fluxPackages") || json.has("userFluxPackages") ||
                json.has("flowInfo") || json.has("importantData") || json.has("responseData")
            if (!hasData) return true
        }
        val successFlag = TelecomFlowParser.optText(json, "success", "isSuccess")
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
        val nestedCode = responseData?.let { TelecomFlowParser.optText(it, "resultCode", "code", "errorCode") }.orEmpty()
        val code = TelecomFlowParser.optText(json, "resultCode", "code", "errorCode", "retCode", "resCode").ifBlank { nestedCode }
        if (code in setOf("401", "403", "10001", "10002", "-100", "E0001", "X201")) {
            return true
        }
        val nestedMsg = responseData?.let { TelecomFlowParser.optText(it, "resultDesc", "resultMsg", "msg", "message") }.orEmpty()
        val headerReason = json.optJSONObject("headerInfos")?.optString("reason", "").orEmpty()
        val msg = TelecomFlowParser.optText(json, "resultMsg", "msg", "message", "errorMsg", "retMsg", "resMsg", "desc")
            .ifBlank { nestedMsg }
            .ifBlank { headerReason }
        return Regex(
            "请登录|未登录|重新登录|登录超时|登录.*(?:失效|过期)|会话.*(?:失效|过期|超时)|凭证.*(?:失效|过期)|鉴权失败|token.*(?:失效|过期|无效|错误)|unauth",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(msg)
    }

    private fun extractTelecomErrorMsg(vararg jsons: JSONObject?): String? {
        for (j in jsons) {
            if (j == null) continue
            val responseData = j.optJSONObject("responseData")
            val msg = responseData?.let { TelecomFlowParser.optText(it, "resultDesc", "resultMsg", "msg", "message") }.orEmpty()
                .ifBlank { j.optJSONObject("headerInfos")?.optString("reason", "").orEmpty() }
                .ifBlank { TelecomFlowParser.optText(j, "resultMsg", "msg", "message", "errorMsg", "retMsg", "resMsg", "desc") }
            if (msg.isNotBlank()) return "电信接口提示: $msg"
        }
        return null
    }

    // endregion
}
