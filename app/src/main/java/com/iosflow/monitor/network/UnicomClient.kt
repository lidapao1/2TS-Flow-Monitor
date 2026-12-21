package com.iosflow.monitor.network

import com.iosflow.monitor.data.FlowCalculator
import com.iosflow.monitor.model.AuthMode
import com.iosflow.monitor.model.BucketCategory
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.model.CarrierRepository
import com.iosflow.monitor.model.FlowSnapshot
import com.iosflow.monitor.model.QueryResult
import com.iosflow.monitor.model.SharedCardUsage
import com.iosflow.monitor.model.SubPackageItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

object UnicomClient : CarrierRepository {

    private const val ONLINE_REFRESH_URL = "https://m.client.10010.com/mobileService/onLine.htm"
    private const val FLOW_QUERY_URL =
        "https://m.client.10010.com/servicequerybusiness/operationservice/queryOcsPackageFlowLeftContentRevisedInJune"
    private const val USER_INFO_SEVEN_URL =
        "https://m.client.10010.com/mobileserviceimportant/home/queryUserInfoSeven"
    private const val BALANCE_NEW_URL =
        "https://m.client.10010.com/servicequerybusiness/balancenew/accountBalancenew.htm"
    private const val WT_CHECK_LOGIN_URL =
        "https://www.10010.com/mall/service/check/checklogin"
    private const val WT_FLOW_QUERY_URL =
        "https://mxx.client.10010.com/servicequerybusiness/operationservice/queryOcsPackageFlowLeftContentRevisedInJune"
    private const val WT_BALANCE_NEW_URL =
        "https://mxx.client.10010.com/servicequerybusiness/balancenew/accountBalancenew.htm"
    private const val WT_USER_INFO_SEVEN_URL =
        "https://mxx.client.10010.com/mobileserviceimportant/home/queryUserInfoSeven"
    private const val WT_ORIGIN = "https://imgxx.client.10010.com"
    private const val WT_FLOW_REFERER = "https://imgxx.client.10010.com/yuliangchaxunsfwt/index.html"
    private const val WT_BALANCE_REFERER = "https://imgxx.client.10010.com/shengyuhuafeiwt2024/index.html"
    private const val WEB_DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
    private const val UNICOM_APP_UA =
        "ChinaUnicom4.x/12.0.1 (com.chinaunicom.mobilebusiness; build:120001; iOS 19.2.0) Alamofire/5.9.1 unicom{version:iphone_c@12.0100}"
    private const val FIVEG_BASIC_DATA_PATH = "/servicebusiness/query/fiveg/getbasicdata"
    private const val ORDER_REL_QCI_PATH = "/servicebusiness/newOrdered/queryOrderRelationship"
    private const val META_CACHE_TTL_MS = 10 * 60_000L

    private val unicomNetworkMetaCache = ConcurrentHashMap<String, Pair<Long, String>>()

    private val quickMetaHttpClient
        get() = HttpClientProvider.derivedClient("unicom_meta_5s") {
            connectTimeout(5, TimeUnit.SECONDS)
            readTimeout(5, TimeUnit.SECONDS)
            writeTimeout(5, TimeUnit.SECONDS)
        }

    data class OrderedProductItem(
        val name: String,
        val productId: String,
        val categoryHint: String = "",
        val statusText: String = "在用",
        val dateHint: String = ""
    )

    data class OrderedProductsReport(
        val networkSummary: String,
        val hasSpeedLimit: Boolean,
        val items: List<OrderedProductItem>,
        val updatedCookie: String? = null,
        val updatedToken: String? = null
    )

    private val ONLINE_PARAM_KEYS = setOf(
        "token_online", "appId", "deviceId", "deviceModel",
        "deviceCode", "deviceBrand", "version", "netWay", "provinceChanel"
    )

    fun invalidateAccountCache(accountId: String) {
        if (accountId.isNotBlank()) {
            unicomNetworkMetaCache.remove(accountId)
        }
    }

    override suspend fun queryFlow(account: CarrierAccount): QueryResult = withContext(Dispatchers.IO) {
        if (account.carrier != Carrier.UNICOM) {
            return@withContext QueryResult.Error(
                message = "不支持的运营商：${account.carrier.displayName}",
                rawDiagnostic = "UnicomClient only supports Carrier.UNICOM, got ${account.carrier}"
            )
        }

        // DIRECT_LOGIN, WEB_COOKIE, MANUAL_COOKIE, and PHONE_TOKEN all share the same
        // cookie + onLine.htm (token_online + appId) refresh pipeline.
        @Suppress("UNUSED_VARIABLE")
        val mode = when (account.authMode) {
            AuthMode.DIRECT_LOGIN,
            AuthMode.WEB_COOKIE,
            AuthMode.MANUAL_COOKIE,
            AuthMode.PHONE_TOKEN -> account.authMode
        }

        val onlineParams = buildOnlineParams(account)
        val canRefresh = canRefreshWithOnline(onlineParams)

        val currentCookie = account.cookie.trim()
        val hasAppCred = hasAppEcsToken(currentCookie)

        // Web Hall (version=WT) path: used when WebView/H5 login wrote .10010.com cookies (JUT/jwt)
        // without native App ecs_token or token_online#appId.
        if (!hasAppCred && !canRefresh) {
            return@withContext queryViaWebHall(account, currentCookie)
        }

        var workingCookie = currentCookie
        var refreshedCookie: String? = null
        var refreshedToken: String? = null
        var refreshNote = ""

        var queryCookie = buildQueryCookie(workingCookie)
        if (queryCookie.isBlank()) {
            val refreshResult = refreshCookieOnline(workingCookie, onlineParams)
            if (refreshResult is RefreshResult.Success) {
                workingCookie = refreshResult.mergedCookie
                refreshedCookie = refreshResult.mergedCookie
                refreshedToken = refreshResult.rotatedToken
                refreshNote = refreshResult.diagnostic
                queryCookie = buildQueryCookie(workingCookie)
            } else if (refreshResult is RefreshResult.Failure) {
                return@withContext QueryResult.Error(
                    message = if (refreshResult.authExpired) {
                        "联通长效凭证已失效：${refreshResult.message}"
                    } else {
                        "联通自动续期暂未完成（网络波动）：${refreshResult.message}"
                    },
                    authExpired = refreshResult.authExpired,
                    rawDiagnostic = refreshResult.diagnostic
                )
            }
        }

        var finalQueryCookie = queryCookie
        var attemptResult = executeFlowQuery(finalQueryCookie)
        if (attemptResult is RawQueryOutcome.AuthExpired && canRefresh && refreshedCookie == null) {
            val refreshResult = refreshCookieOnline(workingCookie, onlineParams)
            if (refreshResult is RefreshResult.Success) {
                workingCookie = refreshResult.mergedCookie
                refreshedCookie = refreshResult.mergedCookie
                refreshedToken = refreshResult.rotatedToken
                refreshNote = refreshResult.diagnostic
                finalQueryCookie = buildQueryCookie(workingCookie)

                // Match original APK retry cadence after onLine.htm cookie rotation
                delay(100L)
                attemptResult = executeFlowQuery(finalQueryCookie)
                if (attemptResult is RawQueryOutcome.AuthExpired) {
                    for (i in 0 until 2) {
                        delay(300L)
                        attemptResult = executeFlowQuery(finalQueryCookie)
                        if (attemptResult !is RawQueryOutcome.AuthExpired) break
                    }
                }
                if (attemptResult is RawQueryOutcome.AuthExpired) {
                    delay(500L)
                    attemptResult = executeFlowQuery(finalQueryCookie)
                }
            } else if (refreshResult is RefreshResult.Failure) {
                return@withContext QueryResult.Error(
                    message = if (refreshResult.authExpired) {
                        "Cookie 已失效，自动续期失败：${refreshResult.message}"
                    } else {
                        "联通自动续期暂未完成（网络波动）：${refreshResult.message}"
                    },
                    authExpired = refreshResult.authExpired,
                    rawDiagnostic = "${attemptResult.diagnostic}\n--- onLine.htm ---\n${refreshResult.diagnostic}"
                )
            }
        }

        if (attemptResult is RawQueryOutcome.AuthExpired && !canRefresh && workingCookie.contains("=")) {
            return@withContext queryViaWebHall(account, workingCookie)
        }

        when (attemptResult) {
            is RawQueryOutcome.Success -> {
                val assetPlan = MultiCarrierRepository.resolveAssetFetchPlan(account.id)
                val assets = if (assetPlan.fetchBalance || assetPlan.fetchPoints) {
                    fetchUnicomUserAssets(
                        queryCookie = finalQueryCookie,
                        phone = account.phone.trim(),
                        fetchBalance = assetPlan.fetchBalance,
                        fetchPoints = assetPlan.fetchPoints
                    )
                } else {
                    UnicomUserAssets()
                }
                MultiCarrierRepository.markAssetsFetched(
                    accountId = account.id,
                    fetchedBalance = assetPlan.fetchBalance && assets.balanceText != "-",
                    fetchedPoints = assetPlan.fetchPoints && assets.pointsText != "-"
                )
                val networkMeta = fetchUnicomNetworkMeta(account.id, finalQueryCookie, isWebHall = false)
                parseFlowResponse(
                    account = account,
                    rawJson = attemptResult.body,
                    updatedCookie = refreshedCookie,
                    updatedToken = refreshedToken,
                    refreshNote = refreshNote,
                    assets = assets,
                    networkMetaText = networkMeta
                )
            }
            is RawQueryOutcome.AuthExpired -> QueryResult.Error(
                message = "Cookie 已失效，请重新登录或提取 Cookie",
                authExpired = true,
                rawDiagnostic = attemptResult.diagnostic,
                updatedCookie = refreshedCookie,
                updatedToken = refreshedToken
            )
            is RawQueryOutcome.NetworkError -> QueryResult.Error(
                message = attemptResult.message,
                authExpired = false,
                rawDiagnostic = attemptResult.diagnostic,
                updatedCookie = refreshedCookie,
                updatedToken = refreshedToken
            )
        }
    }

    private fun buildOnlineParams(account: CarrierAccount): LinkedHashMap<String, String> {
        val params = LinkedHashMap<String, String>()
        if (account.extraJson.isNotBlank()) {
            try {
                val json = JSONObject(account.extraJson)
                val keys = json.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    if (key !in ONLINE_PARAM_KEYS) continue
                    val value = json.optString(key, "").trim()
                    if (value.isNotEmpty() && !json.isNull(key)) {
                        params[key] = value
                    }
                }
            } catch (_: Exception) {
                // Ignore malformed extraJson and fall back to account.token / account.appId
            }
        }
        val combinedSource = listOf(account.token.trim(), account.cookie.trim())
            .firstOrNull { it.contains("#") && !it.contains("=") }
        if (!combinedSource.isNullOrBlank()) {
            val parts = combinedSource.split("#").map { it.trim() }
            if (parts.isNotEmpty() && parts[0].isNotBlank() && params["token_online"].isNullOrBlank()) {
                params["token_online"] = parts[0]
            }
            if (parts.size >= 2 && parts[1].isNotBlank() && params["appId"].isNullOrBlank()) {
                params["appId"] = parts[1]
            }
        }
        if (account.token.isNotBlank() && !account.token.contains("#") && params["token_online"].isNullOrBlank()) {
            params["token_online"] = account.token.trim()
        }
        if (account.appId.isNotBlank() && params["appId"].isNullOrBlank()) {
            params["appId"] = account.appId.trim()
        }
        if (!params["token_online"].isNullOrBlank()) {
            val deviceId = params["deviceId"]?.takeIf { it.isNotBlank() }
                ?: CarrierAuthService.unicomDeviceId(account.phone)
            params.putIfAbsent("appId", CarrierAuthService.UNICOM_DEFAULT_APP_ID)
            params.putIfAbsent("version", CarrierAuthService.UNICOM_ANDROID_VERSION)
            params["deviceId"] = deviceId
            params.putIfAbsent("deviceCode", deviceId)
            params.putIfAbsent("deviceModel", android.os.Build.MODEL)
            params.putIfAbsent("deviceBrand", android.os.Build.MANUFACTURER)
            params.putIfAbsent("netWay", "5G")
            params.putIfAbsent("provinceChanel", "general")
        }
        return params
    }

    private fun canRefreshWithOnline(params: Map<String, String>): Boolean {
        return !params["token_online"].isNullOrBlank() && !params["appId"].isNullOrBlank()
    }

    private fun hasAppEcsToken(rawCookie: String): Boolean {
        val trimmed = rawCookie.trim()
        if (trimmed.isBlank()) return false
        if (!HttpClientProvider.extractCookieValue(trimmed, "ecs_token").isNullOrBlank()) return true
        return !trimmed.contains("=") && !trimmed.contains("#") && trimmed.length >= 24
    }

    private fun buildQueryCookie(rawCookie: String): String {
        val trimmed = rawCookie.trim()
        if (trimmed.isBlank()) return ""
        val ecsAcc = HttpClientProvider.extractCookieValue(trimmed, "ecs_acc")
        val ecsToken = HttpClientProvider.extractCookieValue(trimmed, "ecs_token")
        return when {
            !ecsAcc.isNullOrBlank() && !ecsToken.isNullOrBlank() -> "ecs_acc=$ecsAcc;ecs_token=$ecsToken"
            !ecsToken.isNullOrBlank() -> "ecs_token=$ecsToken"
            !trimmed.contains("=") && !trimmed.contains("#") && trimmed.length >= 24 -> "ecs_token=$trimmed"
            else -> trimmed
        }
    }

    private fun queryViaWebHall(account: CarrierAccount, initialCookie: String): QueryResult {
        val trimmedCookie = initialCookie.trim()
        val cachedFlowJson = extractCachedFlowJson(account.extraJson)
        if (trimmedCookie.isBlank()) {
            if (!cachedFlowJson.isNullOrBlank()) {
                return parseFlowResponse(
                    account = account,
                    rawJson = cachedFlowJson,
                    updatedCookie = null,
                    refreshNote = "网页捕获缓存",
                    assets = UnicomUserAssets()
                )
            }
            return QueryResult.Error(
                message = "联通登录凭证为空，请点击编辑通过网页登录提取 Cookie",
                authExpired = true,
                rawDiagnostic = "cookie and extraJson are both blank"
            )
        }

        val diagnostics = StringBuilder()
        var workingCookie = trimmedCookie

        // 1) Touch www.10010.com checklogin to refresh session cookies & synthesize loginflag/userprocode
        workingCookie = touchWebHallCheckLogin(workingCookie, diagnostics)

        // 2) Execute official Web Hall (version=WT) flow query against mxx.client.10010.com
        val (flowOutcome, postFlowCookie) = executeWebHallFlowQuery(workingCookie)
        workingCookie = postFlowCookie

        when (flowOutcome) {
            is RawQueryOutcome.Success -> {
                val assetPlan = MultiCarrierRepository.resolveAssetFetchPlan(account.id)
                val assets = if (assetPlan.fetchBalance || assetPlan.fetchPoints) {
                    fetchWebHallUserAssets(
                        cookie = workingCookie,
                        phone = account.phone.trim(),
                        fetchBalance = assetPlan.fetchBalance,
                        fetchPoints = assetPlan.fetchPoints
                    )
                } else {
                    UnicomUserAssets()
                }
                MultiCarrierRepository.markAssetsFetched(
                    accountId = account.id,
                    fetchedBalance = assetPlan.fetchBalance && assets.balanceText != "-",
                    fetchedPoints = assetPlan.fetchPoints && assets.pointsText != "-"
                )
                val networkMeta = fetchUnicomNetworkMeta(account.id, workingCookie, isWebHall = true)
                val updatedCookie = workingCookie.takeIf { it != trimmedCookie && it.isNotBlank() }
                return parseFlowResponse(
                    account = account,
                    rawJson = flowOutcome.body,
                    updatedCookie = updatedCookie,
                    refreshNote = "网厅WT直连",
                    assets = assets,
                    networkMetaText = networkMeta
                )
            }
            is RawQueryOutcome.AuthExpired -> {
                diagnostics.appendLine("wt.flowQuery(AuthExpired): ${flowOutcome.diagnostic}")
                val updatedCookie = workingCookie.takeIf { it != trimmedCookie && it.isNotBlank() }
                return QueryResult.Error(
                    message = "联通网页 Cookie 已过期或未完成登录，请点击编辑重新网页登录",
                    authExpired = true,
                    rawDiagnostic = diagnostics.toString().trim(),
                    updatedCookie = updatedCookie
                )
            }
            is RawQueryOutcome.NetworkError -> {
                diagnostics.appendLine("wt.flowQuery(NetErr): ${flowOutcome.diagnostic}")
                val updatedCookie = workingCookie.takeIf { it != trimmedCookie && it.isNotBlank() }
                if (!cachedFlowJson.isNullOrBlank()) {
                    return parseFlowResponse(
                        account = account,
                        rawJson = cachedFlowJson,
                        updatedCookie = updatedCookie,
                        refreshNote = "网页捕获缓存",
                        assets = UnicomUserAssets()
                    )
                }
                return QueryResult.Error(
                    message = flowOutcome.message,
                    authExpired = false,
                    rawDiagnostic = diagnostics.toString().trim(),
                    updatedCookie = updatedCookie
                )
            }
        }
    }

    private fun buildWtFormBody(): FormBody {
        return FormBody.Builder()
            .add("duanlianjieabc", "")
            .add("channelCode", "")
            .add("serviceType", "")
            .add("saleChannel", "")
            .add("externalSources", "")
            .add("contactCode", "")
            .add("ticket", "")
            .add("ticketPhone", "")
            .add("ticketChannel", "")
            .add("version", "WT")
            .build()
    }

    private fun touchWebHallCheckLogin(cookie: String, diagnostics: StringBuilder): String {
        var merged = cookie
        runCatching {
            val req = Request.Builder()
                .url("$WT_CHECK_LOGIN_URL?_=${System.currentTimeMillis()}")
                .post(FormBody.Builder().build())
                .header("Cookie", merged)
                .header("Origin", WT_ORIGIN)
                .header("Referer", WT_FLOW_REFERER)
                .header("User-Agent", WEB_DESKTOP_UA)
                .header("Accept", "application/json, text/plain, */*")
                .header("X-Requested-With", "XMLHttpRequest")
                .build()
            HttpClientProvider.client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                val setCookies = resp.headers("Set-Cookie")
                if (setCookies.isNotEmpty()) {
                    merged = HttpClientProvider.mergeCookies(merged, setCookies)
                }
                diagnostics.appendLine("wt.checklogin(${resp.code}): ${body.take(220)}")
                val root = runCatching { JSONObject(body) }.getOrNull()
                val data = root?.optJSONObject("data") ?: root
                if (data != null && data.optBoolean("isLogin", false)) {
                    val synthesized = mutableListOf("loginflag=true")
                    val userInfo = data.optJSONObject("userInfo")
                    if (userInfo != null) {
                        val prov = userInfo.optString("provincecode", "").trim()
                            .takeIf { it.isNotEmpty() }?.padStart(3, '0')
                        val cityCode = userInfo.optString("citycode", "").trim()
                            .takeIf { it.isNotEmpty() }
                        if (prov != null) synthesized += "userprocode=$prov"
                        if (cityCode != null) {
                            synthesized += "citycode=$cityCode"
                            val cityCookie = if (prov == "098") "011|" else if (prov != null) "${prov}|${cityCode.padStart(3, '0')}" else null
                            if (cityCookie != null) synthesized += "city=$cityCookie"
                        }
                        val encPhone = userInfo.optString("encryptPhoneNumber", "").trim()
                            .takeIf { it.isNotEmpty() }
                        if (encPhone != null) {
                            synthesized += "u_account=${java.net.URLEncoder.encode(encPhone, "UTF-8")}"
                        }
                    }
                    merged = HttpClientProvider.mergeCookies(merged, synthesized)
                }
            }
        }.onFailure { err ->
            diagnostics.appendLine("wt.checklogin(err): ${err.message}")
        }
        return merged
    }

    private fun executeWebHallFlowQuery(cookie: String): Pair<RawQueryOutcome, String> {
        var currentCookie = cookie
        return try {
            val req = Request.Builder()
                .url(WT_FLOW_QUERY_URL)
                .post(buildWtFormBody())
                .header("Cookie", currentCookie)
                .header("Origin", WT_ORIGIN)
                .header("Referer", WT_FLOW_REFERER)
                .header("User-Agent", WEB_DESKTOP_UA)
                .header("Accept", "application/json, text/plain, */*")
                .build()
            HttpClientProvider.client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty().trim()
                val setCookies = resp.headers("Set-Cookie")
                if (setCookies.isNotEmpty()) {
                    currentCookie = HttpClientProvider.mergeCookies(currentCookie, setCookies)
                }
                if (resp.code == 401 || resp.code == 403) {
                    return RawQueryOutcome.AuthExpired("HTTP ${resp.code}: ${body.take(250)}") to currentCookie
                }
                if (!resp.isSuccessful) {
                    return RawQueryOutcome.NetworkError(
                        message = "联通网厅接口返回 HTTP ${resp.code}",
                        diagnostic = "wt.flowQuery HTTP ${resp.code}: ${body.take(250)}"
                    ) to currentCookie
                }
                if (body == "\"999999\"" || body == "999999") {
                    return RawQueryOutcome.AuthExpired("Unicom WT returned 999999 (unauthenticated)") to currentCookie
                }
                if (isUnicomTransientMaintenanceBody(body)) {
                    return RawQueryOutcome.NetworkError(
                        message = "联通网厅服务繁忙或升级维护中，稍后自动重试",
                        diagnostic = "wt.flowQuery maintenance: ${body.take(250)}"
                    ) to currentCookie
                }
                val json = try {
                    JSONObject(body)
                } catch (e: Exception) {
                    return RawQueryOutcome.AuthExpired(
                        "Non-JSON WT response (${e.message}): ${body.take(250)}"
                    ) to currentCookie
                }
                val hasFlowData = hasAnyJsonKeyIgnoreCase(
                    json,
                    "packageName", "resources", "MlResources", "RzbResources", "TwResources", "unshared"
                )
                if (!hasFlowData) {
                    if (isUnicomTransientMaintenanceJson(json)) {
                        return RawQueryOutcome.NetworkError(
                            message = "联通网厅系统繁忙，稍后自动重试",
                            diagnostic = "wt.flowQuery busy JSON: ${body.take(350)}"
                        ) to currentCookie
                    }
                    return RawQueryOutcome.AuthExpired(
                        "Missing flow fields in WT JSON: ${body.take(350)}"
                    ) to currentCookie
                }
                RawQueryOutcome.Success(body) to currentCookie
            }
        } catch (e: Exception) {
            RawQueryOutcome.NetworkError(
                message = "网络请求失败：${e.message ?: e.javaClass.simpleName}",
                diagnostic = "wt.flowQuery exception: ${e.javaClass.simpleName}: ${e.message}"
            ) to currentCookie
        }
    }

    private fun fetchWebHallUserAssets(
        cookie: String,
        phone: String = "",
        fetchBalance: Boolean = true,
        fetchPoints: Boolean = true
    ): UnicomUserAssets {
        var balanceText = "-"
        var voiceText = "-"
        var pointsText = "-"

        if (fetchBalance) {
            runCatching {
                val req = Request.Builder()
                    .url(WT_BALANCE_NEW_URL)
                    .post(buildWtFormBody())
                    .header("Cookie", cookie)
                    .header("Origin", WT_ORIGIN)
                    .header("Referer", WT_BALANCE_REFERER)
                    .header("User-Agent", WEB_DESKTOP_UA)
                    .header("Accept", "application/json, text/plain, */*")
                    .build()
                HttpClientProvider.client.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    val json = JSONObject(body)
                    val bal = json.optString("curntbalancecust", "")
                        .ifBlank { json.optString("balance", "") }
                        .trim()
                    if (bal.isNotBlank() && bal != "--") {
                        val d = bal.toDoubleOrNull()
                        balanceText = if (d != null) "${String.format(Locale.US, "%.2f", d)}元" else "${bal}元"
                    }
                }
            }
        }

        if (fetchPoints || (fetchBalance && balanceText == "-")) {
            runCatching {
                val form = FormBody.Builder()
                    .add("version", "WT")
                    .add("showType", "00")
                    .apply {
                        if (phone.isNotBlank()) {
                            add("currentPhone", phone)
                            add("desmobile", phone)
                        }
                    }
                    .build()
                val req = Request.Builder()
                    .url(WT_USER_INFO_SEVEN_URL)
                    .post(form)
                    .header("Cookie", cookie)
                    .header("Origin", WT_ORIGIN)
                    .header("Referer", WT_FLOW_REFERER)
                    .header("User-Agent", WEB_DESKTOP_UA)
                    .header("Accept", "application/json, text/plain, */*")
                    .build()
                HttpClientProvider.client.newCall(req).execute().use { resp ->
                    val json = JSONObject(resp.body?.string().orEmpty())
                    val dataObj = json.optJSONObject("data") ?: json
                    val list = dataObj.optJSONArray("dataList")
                        ?: json.optJSONArray("dataList")
                        ?: JSONArray()
                    for (i in 0 until list.length()) {
                        val item = list.optJSONObject(i) ?: continue
                        val itemType = item.optString("type", "").trim().lowercase(Locale.ROOT)
                        val title = item.optString("remainTitle", "")
                            .ifBlank { item.optString("title", "") }
                            .ifBlank { item.optString("paperwork", "") }
                        val unit = item.optString("unit", "")
                        val numStr = item.optString("number", "").ifBlank { item.optString("remain", "") }.trim()
                        if (numStr.isBlank() || numStr == "-") continue
                        when {
                            fetchPoints && (itemType == "point" || title.contains("积分")) -> {
                                val d = numStr.toDoubleOrNull()
                                pointsText = if (d != null && d % 1.0 == 0.0) d.toLong().toString() else numStr
                            }
                            fetchBalance && balanceText == "-" && (itemType == "fee" || title.contains("话费") || title.contains("余额") || unit == "元") -> {
                                val d = numStr.toDoubleOrNull()
                                balanceText = if (d != null) "${String.format(Locale.US, "%.2f", d)}元" else "${numStr}元"
                            }
                            itemType == "voice" || title.contains("语音") || title.contains("通话") || unit == "分钟" -> {
                                val d = numStr.toDoubleOrNull()
                                voiceText = if (d != null) "${d.toInt()}分钟" else "${numStr}分钟"
                            }
                        }
                    }
                }
            }
        }

        return UnicomUserAssets(
            balanceText = balanceText,
            voiceText = voiceText,
            pointsText = pointsText
        )
    }

    private fun extractCachedFlowJson(extraJson: String): String? {
        val trimmed = extraJson.trim()
        if (trimmed.isEmpty() || trimmed == "\"999999\"" || trimmed == "999999") return null
        val root = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
        val candidateStr = if (root.optBoolean("__bundle__", false)) {
            root.optString("planbal", "").trim()
        } else {
            trimmed
        }
        if (candidateStr.isBlank() || candidateStr == "\"999999\"" || candidateStr == "999999") return null
        val candidateJson = runCatching { JSONObject(candidateStr) }.getOrNull() ?: return null
        val hasFlow = candidateJson.has("packageName") ||
            candidateJson.has("resources") ||
            candidateJson.has("MlResources") ||
            candidateJson.has("RzbResources") ||
            candidateJson.has("unshared")
        return if (hasFlow) candidateStr else null
    }

    internal fun isOnlineRefreshAuthExpired(httpCode: Int, responseBody: String): Boolean {
        if (httpCode == 401 || httpCode == 403) return true
        if (httpCode !in 200..299) return false
        val trimmed = responseBody.trim()
        if (!trimmed.startsWith("{")) return false
        val json = runCatching { JSONObject(trimmed) }.getOrNull() ?: return false
        val code = json.optString("code", "").trim()
            .ifBlank { json.optString("respCode", "").trim() }
        val dsc = json.optString("dsc", "").trim()
            .ifBlank { json.optString("desc", "").trim() }
            .ifBlank { json.optString("message", "").trim() }
        if (code == "999999" || Regex("系统繁忙|稍后再试|网络繁忙|服务暂不可用").containsMatchIn(dsc)) {
            return false
        }
        if (code in setOf("1", "2", "4", "999998", "ECS99999", "401", "403") ||
            Regex("重新登录|登录已失效|会话已失效|凭证.*失效|token.*(?:失效|过期|错误|无效)|非法请求|其他设备|踢下线", RegexOption.IGNORE_CASE).containsMatchIn(dsc)
        ) {
            return true
        }
        return false
    }

    private fun isUnicomTransientMaintenanceBody(rawBody: String): Boolean {
        val t = rawBody.trim()
        if (t.isEmpty()) return true
        return t.equals("busy", ignoreCase = true) ||
            Regex("系统繁忙|系统升级|服务升级|维护中|稍后再试|Service Unavailable|Bad Gateway|Gateway Time-?out", RegexOption.IGNORE_CASE)
                .containsMatchIn(t)
    }

    private fun isUnicomTransientMaintenanceJson(json: JSONObject): Boolean {
        val msg = json.optString("desc", "")
            .ifBlank { json.optString("dsc", "") }
            .ifBlank { json.optString("msg", "") }
            .ifBlank { json.optString("message", "") }
        return Regex("系统繁忙|系统升级|服务升级|维护中|稍后再试|网络繁忙|超时").containsMatchIn(msg)
    }

    private fun refreshCookieOnline(
        oldCookie: String,
        params: Map<String, String>
    ): RefreshResult {
        return try {
            val version = params["version"]?.takeIf { it.isNotBlank() }
                ?: CarrierAuthService.UNICOM_ANDROID_VERSION
            val deviceId = params["deviceId"]?.takeIf { it.isNotBlank() }
                ?: HttpClientProvider.extractCookieValue(oldCookie, "devicedId")
                ?: CarrierAuthService.unicomDeviceId("")
            val ua = if (version.startsWith("iphone", ignoreCase = true)) {
                UNICOM_APP_UA
            } else {
                CarrierAuthService.unicomAndroidUa(version)
            }
            val formBuilder = FormBody.Builder()
                .add("reqtime", System.currentTimeMillis().toString())
                .add("flushkey", "1")
                .add("step", "welcom")
                .add("token_online", params["token_online"].orEmpty())
                .add("provinceChanel", params["provinceChanel"]?.takeIf { it.isNotBlank() } ?: "general")
                .add("appId", params["appId"].orEmpty())
                .add("deviceCode", params["deviceCode"]?.takeIf { it.isNotBlank() } ?: deviceId)
                .add("netWay", params["netWay"]?.takeIf { it.isNotBlank() } ?: "5G")
                .add("version", version)
                .add("deviceId", deviceId)
                .add("deviceModel", params["deviceModel"]?.takeIf { it.isNotBlank() } ?: android.os.Build.MODEL)
                .add("deviceBrand", params["deviceBrand"]?.takeIf { it.isNotBlank() } ?: android.os.Build.MANUFACTURER)

            val request = Request.Builder()
                .url(ONLINE_REFRESH_URL)
                .post(formBuilder.build())
                .header("User-Agent", ua)
                .header("Cookie", "devicedId=$deviceId")
                .header("Accept", "*/*")
                .build()

            HttpClientProvider.client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                val setCookies = response.headers("Set-Cookie")
                var merged = HttpClientProvider.mergeCookies(oldCookie, setCookies)
                val bodyJson = runCatching { JSONObject(body) }.getOrNull()
                if (bodyJson != null) {
                    val fallbackCookies = mutableListOf<String>()
                    val jsonAcc = bodyJson.optString("ecs_acc", "").trim()
                    val jsonToken = bodyJson.optString("ecs_token", "").trim()
                    if (jsonAcc.isNotBlank() &&
                        HttpClientProvider.extractCookieValue(merged, "ecs_acc").isNullOrBlank()
                    ) {
                        fallbackCookies += "ecs_acc=$jsonAcc"
                    }
                    if (jsonToken.isNotBlank() &&
                        HttpClientProvider.extractCookieValue(merged, "ecs_token").isNullOrBlank()
                    ) {
                        fallbackCookies += "ecs_token=$jsonToken"
                    }
                    if (fallbackCookies.isNotEmpty()) {
                        merged = HttpClientProvider.mergeCookies(merged, fallbackCookies)
                    }
                }
                val ecsAcc = HttpClientProvider.extractCookieValue(merged, "ecs_acc")
                val ecsToken = HttpClientProvider.extractCookieValue(merged, "ecs_token")

                if (response.isSuccessful && !ecsToken.isNullOrBlank()) {
                    val rotatedToken = bodyJson?.optString("token_online", "").orEmpty().trim()
                    val cleanRefreshed = if (!ecsAcc.isNullOrBlank()) {
                        "ecs_acc=$ecsAcc; ecs_token=$ecsToken"
                    } else {
                        "ecs_token=$ecsToken"
                    }
                    val finalCookie = if (oldCookie.isBlank()) {
                        cleanRefreshed
                    } else {
                        merged
                    }
                    RefreshResult.Success(
                        mergedCookie = finalCookie,
                        rotatedToken = rotatedToken.takeIf { it.isNotEmpty() },
                        diagnostic = "onLine.htm HTTP ${response.code}, rotatedToken=${rotatedToken.isNotEmpty()}"
                    )
                } else {
                    RefreshResult.Failure(
                        message = "HTTP ${response.code} 未返回有效 ecs_token",
                        diagnostic = "onLine.htm HTTP ${response.code}, setCookieCount=${setCookies.size}, body=${body.take(300)}",
                        authExpired = isOnlineRefreshAuthExpired(response.code, body)
                    )
                }
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (e: Exception) {
            RefreshResult.Failure(
                message = e.message ?: "onLine.htm 请求异常",
                diagnostic = "onLine.htm exception: ${e.javaClass.simpleName}: ${e.message}",
                authExpired = false
            )
        }
    }

    private fun executeFlowQuery(queryCookie: String): RawQueryOutcome {
        return try {
            val formBody = FormBody.Builder()
                .add("externalSources", "")
                .add("contactCode", "")
                .add("serviceType", "")
                .add("saleChannel", "")
                .add("channelCode", "")
                .add("duanlianjieabc", "")
                .add("ticket", "")
                .add("ticketPhone", "")
                .add("ticketChannel", "")
                .add("userNumber", "")
                .add("language", "chinese")
                .build()
            val request = Request.Builder()
                .url(FLOW_QUERY_URL)
                .post(formBody)
                .header("Cookie", queryCookie)
                .header("User-Agent", CarrierAuthService.unicomAndroidUa())
                .header("Referer", "https://img.client.10010.com/")
                .header("Origin", "https://img.client.10010.com")
                .header("X-Requested-With", "com.sinovatech.unicom.ui")
                .header("Accept", "application/json, text/plain, */*")
                .build()

            HttpClientProvider.client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.code == 401 || response.code == 403) {
                    return RawQueryOutcome.AuthExpired("HTTP ${response.code}: ${body.take(300)}")
                }
                if (!response.isSuccessful) {
                    return RawQueryOutcome.NetworkError(
                        message = "接口返回 HTTP ${response.code}",
                        diagnostic = "flowQuery HTTP ${response.code}: ${body.take(300)}"
                    )
                }
                if (isUnicomTransientMaintenanceBody(body)) {
                    return RawQueryOutcome.NetworkError(
                        message = "联通接口繁忙或维护中，稍后自动重试",
                        diagnostic = "flowQuery maintenance: ${body.take(300)}"
                    )
                }
                val json = try {
                    JSONObject(body)
                } catch (e: Exception) {
                    return RawQueryOutcome.AuthExpired(
                        "Non-JSON response (${e.message}): ${body.take(300)}"
                    )
                }
                val hasFlowData = hasAnyJsonKeyIgnoreCase(
                    json,
                    "packageName", "resources", "MlResources", "RzbResources", "TwResources", "unshared"
                )
                if (!hasFlowData) {
                    if (isUnicomTransientMaintenanceJson(json)) {
                        return RawQueryOutcome.NetworkError(
                            message = "联通系统繁忙，稍后自动重试",
                            diagnostic = "flowQuery busy JSON: ${body.take(400)}"
                        )
                    }
                    return RawQueryOutcome.AuthExpired(
                        "Missing flow fields in JSON: ${body.take(400)}"
                    )
                }
                RawQueryOutcome.Success(body)
            }
        } catch (e: Exception) {
            RawQueryOutcome.NetworkError(
                message = "网络请求失败：${e.message ?: e.javaClass.simpleName}",
                diagnostic = "flowQuery exception: ${e.javaClass.simpleName}: ${e.message}"
            )
        }
    }

    private fun parseFlowResponse(
        account: CarrierAccount,
        rawJson: String,
        updatedCookie: String?,
        updatedToken: String? = null,
        refreshNote: String,
        assets: UnicomUserAssets = UnicomUserAssets(),
        networkMetaText: String = ""
    ): QueryResult {
        return try {
            val root = JSONObject(rawJson)
            val packageName = root.optString("packageName", "未知").ifBlank { "未知" }
            val queryTimeStr = root.optString("time", "").ifBlank { root.optString("queryTime", "") }
            val nowMillis = System.currentTimeMillis()

            val items = mutableListOf<SubPackageItem>()

            // 1. Parse MlResources (联通公免流量 — case-insensitive, multi-wrapper details + userResource fallback)
            var publicFreeUsedMb = 0.0
            val mlGroupMap = LinkedHashMap<String, Double>()
            val mlExtraction = extractAllDetails(root, "MlResources", "mlResources")
            for (entry in mlExtraction.details) {
                val obj = entry.obj
                val feeName = obj.optString("feePolicyName", "").trim()
                val addName = obj.optString("addUpItemName", "").trim()
                val policyName = feeName.ifBlank { addName }.ifBlank { "公免流量" }
                if (classifyUnicomNonFlow(entry, feeName, addName, policyName) != null) continue
                val used = obj.optDouble("use", 0.0).coerceAtLeast(0.0)
                publicFreeUsedMb += used
                mlGroupMap[policyName] = (mlGroupMap[policyName] ?: 0.0) + used
            }
            if (mlExtraction.details.isEmpty() && mlExtraction.wrapperUserResourceTotal > 0.0) {
                publicFreeUsedMb = mlExtraction.wrapperUserResourceTotal
                mlGroupMap["联通公免流量"] = publicFreeUsedMb
            }
            for ((policyName, used) in mlGroupMap) {
                items.add(
                    SubPackageItem(
                        title = policyName,
                        category = BucketCategory.PUBLIC_FREE,
                        usedMb = used,
                        remainMb = 0.0,
                        totalMb = 0.0,
                        isUnlimited = false
                    )
                )
            }

            // 2. Parse resources, unshared, RzbResources, TwResources (filtering voice/SMS/non-flow across ALL groups)
            var limitedTotalUsedMb = 0.0
            var limitedTotalRemainMb = 0.0
            var limitedTotalQuotaMb = 0.0
            var domesticUsedMb = 0.0
            var domesticRemainMb = 0.0
            var directUsedMb = 0.0
            var directRemainMb = 0.0
            var unlimitedUsedMb = 0.0
            var inPlanVoiceRemain = -1.0
            var twVoiceRemain = -1.0

            val sourceGroups = listOf(
                listOf("resources"),
                listOf("unshared"),
                listOf("RzbResources", "rzbResources"),
                listOf("TwResources", "twResources")
            )
            for (aliases in sourceGroups) {
                val primaryKey = aliases.first()
                val isUnshared = primaryKey == "unshared"
                val isRzb = primaryKey == "RzbResources"
                val isTw = primaryKey == "TwResources"
                val details = extractAllDetails(root, *aliases.toTypedArray()).details
                for (entry in details) {
                    val obj = entry.obj
                    val flowType = obj.optString("flowType", "").trim()
                    val itemUnit = obj.optString("unit", "").trim().ifBlank { entry.wrapperUnit }
                    val total = parseUnicomMetricMb(obj, "total", 0.0, itemUnit).coerceAtLeast(0.0)
                    val used = parseUnicomMetricMb(obj, "use", 0.0, itemUnit).coerceAtLeast(0.0)
                    val rawRemain = if (obj.has("remain") && !obj.isNull("remain")) {
                        parseUnicomMetricMb(obj, "remain", -1.0, itemUnit)
                    } else {
                        -1.0
                    }
                    val feePolicyName = obj.optString("feePolicyName", "").trim()
                    val addUpItemName = obj.optString("addUpItemName", "").trim()
                    val endDate = obj.optString("endDate", "").trim()
                    val sharedCards = parseSharedCards(obj)

                    var carryUsed = -1.0
                    var carryRemain = -1.0
                    var carryTotal = -1.0
                    if (obj.has("beforeUse") || obj.has("beforeTotal") || obj.has("beforeRemain")) {
                        val bTotal = parseUnicomMetricMb(obj, "beforeTotal", 0.0, itemUnit).coerceAtLeast(0.0)
                        val bUsed = parseUnicomMetricMb(obj, "beforeUse", 0.0, itemUnit).coerceAtLeast(0.0)
                        val bRemainRaw = if (obj.has("beforeRemain") && !obj.isNull("beforeRemain")) {
                            parseUnicomMetricMb(obj, "beforeRemain", -1.0, itemUnit)
                        } else {
                            -1.0
                        }
                        if (bTotal > 0.0 || bUsed > 0.0 || bRemainRaw > 0.0) {
                            carryTotal = if (bTotal > 0.0) bTotal else (bUsed + bRemainRaw.coerceAtLeast(0.0))
                            carryUsed = bUsed
                            carryRemain = if (bRemainRaw >= 0.0) bRemainRaw else (carryTotal - bUsed).coerceAtLeast(0.0)
                        }
                    }

                    val baseTitle = feePolicyName.ifBlank { addUpItemName }.ifBlank { "未知包" }

                    // Skip voice, SMS, MMS, fee, points, and duration buckets across ALL resource arrays (not only TwResources!)
                    val nonFlowKind = classifyUnicomNonFlow(entry, feePolicyName, addUpItemName, baseTitle)
                    if (nonFlowKind != null) {
                        if (nonFlowKind == "voice") {
                            val voiceRem = when {
                                rawRemain >= 0.0 -> rawRemain
                                total > 0.0 -> (total - used).coerceAtLeast(0.0)
                                else -> -1.0
                            }
                            if (voiceRem in 0.0..99_998.9) {
                                if (isTw) {
                                    twVoiceRemain = if (twVoiceRemain < 0.0) voiceRem else twVoiceRemain + voiceRem
                                } else {
                                    inPlanVoiceRemain = if (inPlanVoiceRemain < 0.0) voiceRem else inPlanVoiceRemain + voiceRem
                                }
                            }
                        }
                        continue
                    }

                    val isUnlimited = !isTw && !isRzb &&
                        (total == 0.0 || FlowCalculator.isNumericUnlimitedTrafficSentinel(total, rawRemain))
                    val isDirectionalTitle = baseTitle.contains("定向") ||
                        baseTitle.contains("专享免费") ||
                        baseTitle.contains("专属流量") ||
                        baseTitle.contains("免流")

                    val (baseCategory, typeLabel) = when {
                        isRzb -> BucketCategory.DAILY_RENT to "日租包"
                        isTw && !isDirectionalTitle -> BucketCategory.OUT_OF_PLAN to "套餐外流量"
                        flowType == "2" -> BucketCategory.DIRECT to "定向流量"
                        flowType != "1" && isDirectionalTitle -> BucketCategory.DIRECT to "定向流量"
                        flowType == "1" -> BucketCategory.DOMESTIC to "国内流量"
                        flowType == "3" -> BucketCategory.PROVINCE to "省内流量"
                        else -> BucketCategory.OUT_OF_PLAN to (flowType.ifBlank { "其他流量" })
                    }

                    if (isUnlimited) {
                        unlimitedUsedMb += used
                        if (baseCategory == BucketCategory.DIRECT) {
                            directUsedMb += used
                            items.add(
                                SubPackageItem(
                                    title = baseTitle,
                                    category = BucketCategory.DIRECT,
                                    usedMb = used,
                                    remainMb = 0.0,
                                    totalMb = 0.0,
                                    isUnlimited = true,
                                    endDate = endDate,
                                    isUnshared = isUnshared,
                                    sharedCards = sharedCards
                                )
                            )
                        } else {
                            if (baseCategory == BucketCategory.DOMESTIC) {
                                domesticUsedMb += used
                            }
                            val unlimitedTitle = if (baseTitle.contains("不限量")) {
                                baseTitle
                            } else {
                                "${typeLabel}不限量-$baseTitle"
                            }
                            items.add(
                                SubPackageItem(
                                    title = unlimitedTitle,
                                    category = BucketCategory.UNLIMITED,
                                    usedMb = used,
                                    remainMb = 0.0,
                                    totalMb = 0.0,
                                    isUnlimited = true,
                                    endDate = endDate,
                                    isUnshared = isUnshared,
                                    sharedCards = sharedCards
                                )
                            )
                        }
                    } else {
                        val remain = if (rawRemain >= 0.0) rawRemain else (total - used).coerceAtLeast(0.0)
                        if (baseCategory != BucketCategory.OUT_OF_PLAN) {
                            limitedTotalQuotaMb += total
                        }
                        limitedTotalUsedMb += used
                        limitedTotalRemainMb += remain

                        when (baseCategory) {
                            BucketCategory.DOMESTIC -> {
                                domesticUsedMb += used
                                domesticRemainMb += remain
                            }
                            BucketCategory.OUT_OF_PLAN,
                            BucketCategory.DAILY_RENT -> {
                                domesticUsedMb += used
                            }
                            BucketCategory.DIRECT -> {
                                directUsedMb += used
                                directRemainMb += remain
                            }
                            else -> Unit
                        }

                        items.add(
                            SubPackageItem(
                                title = baseTitle,
                                category = baseCategory,
                                usedMb = used,
                                remainMb = remain,
                                totalMb = total,
                                isUnlimited = false,
                                endDate = endDate,
                                isUnshared = isUnshared,
                                sharedCards = sharedCards,
                                carryOverUsedMb = carryUsed,
                                carryOverRemainMb = carryRemain,
                                carryOverTotalMb = carryTotal
                            )
                        )
                    }
                }
            }

            val totalUsedMb = limitedTotalUsedMb + unlimitedUsedMb + publicFreeUsedMb

            val summary = buildString {
                append("套餐: ").append(packageName)
                if (queryTimeStr.isNotBlank()) {
                    append(" | 接口时间: ").append(queryTimeStr)
                }
                append(" | 国内已用: ").append(formatMb(domesticUsedMb))
                append(" / 剩: ").append(formatMb(domesticRemainMb))
                append(" | 定向已用: ").append(formatMb(directUsedMb))
                append(" / 剩: ").append(formatMb(directRemainMb))
                if (publicFreeUsedMb > 0.0) {
                    append(" | 公免: ").append(formatMb(publicFreeUsedMb))
                }
                append(" | 子项: ").append(items.size)
                if (updatedCookie != null) {
                    append(" | Cookie已刷新")
                }
                if (refreshNote.isNotBlank()) {
                    append(" (").append(refreshNote).append(")")
                }
                if (networkMetaText.isNotBlank()) {
                    append(" | ").append(networkMetaText)
                }
            }

            val balanceText = assets.balanceText.takeIf { it != "-" }
                ?: extractClearNumericField(root, "balance", "leftFee", "curFee", "realFee")
                    ?.let { "${String.format(Locale.US, "%.2f", it)}元" }
                ?: "-"
            val voiceText = assets.voiceText.takeIf { it != "-" }
                ?: inPlanVoiceRemain.takeIf { it >= 0.0 }?.let { "${it.toInt()}分钟" }
                ?: twVoiceRemain.takeIf { it >= 0.0 }?.let { "${it.toInt()}分钟" }
                ?: extractClearNumericField(root, "canUseValueAll", "voiceRemain", "remainVoice", "voiceBalance", "leftVoice")
                    ?.let { "${it.toInt()}分钟" }
                ?: "-"
            val pointsText = assets.pointsText

            QueryResult.Success(
                FlowSnapshot(
                    accountId = account.id,
                    carrier = Carrier.UNICOM,
                    packageName = packageName,
                    queryTimeMillis = nowMillis,
                    totalUsedMb = totalUsedMb,
                    totalRemainMb = limitedTotalRemainMb,
                    totalQuotaMb = limitedTotalQuotaMb,
                    domesticUsedMb = domesticUsedMb,
                    domesticRemainMb = domesticRemainMb,
                    directUsedMb = directUsedMb,
                    directRemainMb = directRemainMb,
                    publicFreeUsedMb = publicFreeUsedMb,
                    items = items,
                    updatedCookie = updatedCookie,
                    updatedToken = updatedToken,
                    rawSummary = summary,
                    balanceText = balanceText,
                    voiceText = voiceText,
                    pointsText = pointsText,
                    networkMetaText = networkMetaText
                )
            )
        } catch (e: Exception) {
            QueryResult.Error(
                message = "解析联通流量数据失败：${e.message ?: e.javaClass.simpleName}",
                authExpired = false,
                rawDiagnostic = "parseFlowResponse exception: ${e.message}\nbody=${rawJson.take(400)}"
            )
        }
    }

    private data class UnicomUserAssets(
        val balanceText: String = "-",
        val voiceText: String = "-",
        val pointsText: String = "-"
    )

    private fun fetchUnicomUserAssets(
        queryCookie: String,
        phone: String = "",
        fetchBalance: Boolean = true,
        fetchPoints: Boolean = true
    ): UnicomUserAssets {
        var balanceText = "-"
        var voiceText = "-"
        var pointsText = "-"
        val appVersion = CarrierAuthService.UNICOM_ANDROID_VERSION
        val appUa = CarrierAuthService.unicomAndroidUa(appVersion)

        if (fetchPoints) {
            runCatching {
                val form = FormBody.Builder()
                    .add("version", appVersion)
                    .add("showType", "00")
                    .apply {
                        if (phone.isNotBlank()) {
                            add("currentPhone", phone)
                            add("desmobile", phone)
                        }
                    }
                    .build()
                val req = Request.Builder()
                    .url(USER_INFO_SEVEN_URL)
                    .post(form)
                    .header("Cookie", queryCookie)
                    .header("User-Agent", appUa)
                    .header("Accept", "application/json, text/plain, */*")
                    .build()
                HttpClientProvider.client.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    val json = JSONObject(body)
                    val dataObj = json.optJSONObject("data") ?: json
                    val list = dataObj.optJSONArray("dataList")
                        ?: json.optJSONArray("dataList")
                        ?: JSONArray()
                    for (i in 0 until list.length()) {
                        val item = list.optJSONObject(i) ?: continue
                        val itemType = item.optString("type", "").trim().lowercase(Locale.ROOT)
                        val title = item.optString("remainTitle", "")
                            .ifBlank { item.optString("title", "") }
                            .ifBlank { item.optString("paperwork", "") }
                        val unit = item.optString("unit", "")
                        val numStr = item.optString("number", "").ifBlank { item.optString("remain", "") }.trim()
                        if (numStr.isBlank() || numStr == "-") continue
                        when {
                            itemType == "point" || title.contains("积分") -> {
                                val d = numStr.toDoubleOrNull()
                                pointsText = if (d != null && d % 1.0 == 0.0) d.toLong().toString() else numStr
                            }
                            fetchBalance && (itemType == "fee" || title.contains("话费") || title.contains("余额") || unit == "元") -> {
                                val d = numStr.toDoubleOrNull()
                                balanceText = if (d != null) "${String.format(Locale.US, "%.2f", d)}元" else "${numStr}元"
                            }
                            itemType == "voice" || title.contains("语音") || title.contains("通话") || unit == "分钟" -> {
                                val d = numStr.toDoubleOrNull()
                                voiceText = if (d != null) "${d.toInt()}分钟" else "${numStr}分钟"
                            }
                        }
                    }
                }
            }
        }

        if (fetchBalance && balanceText == "-") {
            runCatching {
                val form = FormBody.Builder()
                    .add("version", appVersion)
                    .add("reqtime", SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
                    .build()
                val req = Request.Builder()
                    .url(BALANCE_NEW_URL)
                    .post(form)
                    .header("Cookie", queryCookie)
                    .header("User-Agent", appUa)
                    .header("Accept", "application/json, text/plain, */*")
                    .build()
                HttpClientProvider.client.newCall(req).execute().use { resp ->
                    val json = JSONObject(resp.body?.string().orEmpty())
                    val bal = json.optString("curntbalancecust", "")
                        .ifBlank { json.optString("balance", "") }
                        .trim()
                    if (bal.isNotBlank() && bal != "--") {
                        val d = bal.toDoubleOrNull()
                        balanceText = if (d != null) "${String.format(Locale.US, "%.2f", d)}元" else "${bal}元"
                    }
                }
            }
        }

        return UnicomUserAssets(
            balanceText = balanceText,
            voiceText = voiceText,
            pointsText = pointsText
        )
    }

    private fun parseUnicomMetricMb(obj: JSONObject, key: String, fallback: Double, unitHint: String): Double {
        if (!obj.has(key) || obj.isNull(key)) return fallback
        val raw = obj.opt(key)?.toString()?.trim().orEmpty()
        if (raw.isEmpty() || raw.equals("null", ignoreCase = true) || raw == "--") return fallback
        val num = Regex("[-+]?\\d+(?:\\.\\d+)?").find(raw)?.value?.toDoubleOrNull() ?: return fallback
        val upper = raw.uppercase(Locale.ROOT)
        val hint = unitHint.trim().uppercase(Locale.ROOT)
        return when {
            upper.contains("TB") || hint.contains("TB") || hint == "T" -> num * 1024.0 * 1024.0
            upper.contains("GB") || upper.endsWith("G") || hint.contains("GB") || hint == "G" -> num * 1024.0
            upper.contains("KB") || upper.endsWith("K") || hint.contains("KB") || hint == "K" -> num / 1024.0
            else -> num
        }
    }

    private fun readCardFlagString(card: JSONObject, vararg keys: String): String {
        for (key in keys) {
            if (!card.has(key) || card.isNull(key)) continue
            val value = card.opt(key)?.toString()?.trim().orEmpty()
            if (value.isNotEmpty() && !value.equals("null", ignoreCase = true)) {
                return value
            }
        }
        return ""
    }

    private fun parseSharedCards(obj: JSONObject): List<SharedCardUsage> {
        val arr = obj.optJSONArray("viceCardlist")
            ?: obj.optJSONArray("viceCardList")
            ?: obj.optJSONArray("shareList")
            ?: return emptyList()
        if (arr.length() == 0) return emptyList()

        data class RawCard(
            val masked: String,
            val usedMb: Double,
            val explicitPrimary: Boolean?,
            val isCurrent: Boolean,
            val originalIndex: Int
        )

        val rows = ArrayList<RawCard>(arr.length())
        for (i in 0 until arr.length()) {
            val card = arr.optJSONObject(i) ?: continue
            val cardUnit = card.optString("unit", "").trim()
            val usedMb = parseUnicomMetricMb(card, "use", -1.0, cardUnit)
                .let { if (it >= 0.0) it else parseUnicomMetricMb(card, "used", 0.0, cardUnit) }
                .coerceAtLeast(0.0)
            val rawPhone = readCardFlagString(card, "usernumber", "viceCardNum", "mobile", "number")
            if (rawPhone.isBlank()) continue
            val masked = if (rawPhone.length == 11 && !rawPhone.contains("*")) {
                "${rawPhone.take(2)}*******${rawPhone.takeLast(2)}"
            } else {
                rawPhone
            }
            // China Unicom OCS returns `viceCardflag` ("1" = primary/主卡, "0" = secondary/副卡)
            // independently from `currentLoginFlag` ("1" = currently signed-in phone number).
            // Never fall back to `i == 0` as primary, because Unicom does not guarantee the
            // primary card sits at index 0 across primary vs secondary logins.
            val viceCardFlag = readCardFlagString(card, "viceCardflag", "viceCardFlag")
            val mainCardFlag = readCardFlagString(card, "mainCard", "isMain")
            val cardType = readCardFlagString(card, "cardType")
            val currentFlag = readCardFlagString(card, "currentLoginFlag", "currentFlag")
            val explicitPrimary: Boolean? = when {
                viceCardFlag == "1" || mainCardFlag == "1" ||
                    mainCardFlag.equals("true", ignoreCase = true) || cardType.contains("主") -> true
                viceCardFlag == "0" || mainCardFlag == "0" ||
                    mainCardFlag.equals("false", ignoreCase = true) || cardType.contains("副") -> false
                else -> null
            }
            val isCurrent = currentFlag == "1" || currentFlag.equals("true", ignoreCase = true)
            rows.add(RawCard(masked, usedMb, explicitPrimary, isCurrent, i))
        }
        if (rows.isEmpty()) return emptyList()

        val primaryCount = rows.count { it.explicitPrimary == true }
        val singlePrimary = primaryCount == 1

        val labeled = rows.map { row ->
            val roleRank: Int
            val label: String
            when {
                row.masked.startsWith("主卡") || row.masked.startsWith("副卡") -> {
                    roleRank = if (row.masked.startsWith("主卡")) 0 else 1
                    label = row.masked
                }
                singlePrimary && row.explicitPrimary == true -> {
                    roleRank = 0
                    label = "主卡${row.masked}"
                }
                singlePrimary -> {
                    roleRank = 1
                    label = "副卡${row.masked}"
                }
                primaryCount == 0 && row.explicitPrimary == false -> {
                    roleRank = 1
                    label = "副卡${row.masked}"
                }
                else -> {
                    // Missing or ambiguous (multiple primary flags): never guess index 0 is 主卡.
                    roleRank = 2
                    label = if (row.isCurrent) "当前${row.masked}" else row.masked
                }
            }
            Triple(roleRank, row.originalIndex, SharedCardUsage(label = label, usedMb = row.usedMb))
        }

        return labeled
            .sortedWith(compareBy<Triple<Int, Int, SharedCardUsage>> { it.first }.thenBy { it.second })
            .map { it.third }
    }

    private fun extractClearNumericField(root: JSONObject, vararg keys: String): Double? {
        for (key in keys) {
            if (!root.has(key) || root.isNull(key)) continue
            val raw = root.opt(key)?.toString()?.trim().orEmpty()
            if (raw.isEmpty() || raw.equals("null", ignoreCase = true)) continue
            raw.toDoubleOrNull()?.let { return it }
        }
        return null
    }

    internal fun parseFlowResponseForTest(account: CarrierAccount, rawJson: String): QueryResult {
        return parseFlowResponse(account = account, rawJson = rawJson, updatedCookie = null, refreshNote = "test")
    }

    private data class UnicomDetailEntry(
        val obj: JSONObject,
        val wrapperType: String,
        val wrapperUnit: String
    )

    private data class DetailsExtraction(
        val details: List<UnicomDetailEntry>,
        val wrapperUserResourceTotal: Double
    )

    private fun isExplicitDataUnit(rawUnit: String): Boolean {
        val u = rawUnit.trim().uppercase(Locale.ROOT)
        if (u.isEmpty()) return false
        return u.contains("TB") || u.contains("GB") || u.contains("MB") || u.contains("KB") ||
            u == "T" || u == "G" || u == "M" || u == "K"
    }

    private fun classifyUnicomNonFlow(
        entry: UnicomDetailEntry,
        feePolicyName: String,
        addUpItemName: String,
        baseTitle: String
    ): String? {
        val obj = entry.obj
        val ownUnit = obj.optString("unit", "").trim()
        val effectiveUnit = ownUnit.ifBlank { entry.wrapperUnit }
        val elemType = obj.optString("elemType", "").trim()
        val ownResType = obj.optString("resourceType", "")
            .ifBlank { obj.optString("resType", "") }
            .ifBlank { obj.optString("type", "") }
            .trim()
            .lowercase(Locale.ROOT)
        val effectiveResType = ownResType.ifBlank { entry.wrapperType.trim().lowercase(Locale.ROOT) }

        val unitLower = effectiveUnit.lowercase(Locale.ROOT)
        if (unitLower.contains("分") || unitLower.contains("秒") || unitLower.contains("小时") ||
            unitLower == "min" || unitLower == "mins" || unitLower.contains("minute")
        ) {
            return "voice"
        }
        if (FlowCalculator.isNonTrafficUnit(effectiveUnit)) {
            return "other"
        }

        val specificTitle = addUpItemName.ifBlank { feePolicyName }.ifBlank { baseTitle }
        val hasExplicitFlowInSpecificTitle = specificTitle.contains("流量") || specificTitle.contains("免流")

        if (elemType in setOf("1", "01") || (ownResType in setOf("voice", "call") && !hasExplicitFlowInSpecificTitle)) {
            return "voice"
        }
        if (elemType in setOf("2", "02") ||
            (ownResType in setOf("sms", "mms", "message", "point", "fee", "wlan") && !hasExplicitFlowInSpecificTitle)
        ) {
            return "other"
        }
        if (!isExplicitDataUnit(ownUnit)) {
            if (effectiveResType in setOf("voice", "call") && !hasExplicitFlowInSpecificTitle) {
                return "voice"
            }
            if (effectiveResType in setOf("sms", "mms", "message", "point", "fee", "wlan") && !hasExplicitFlowInSpecificTitle) {
                return "other"
            }
        }

        val checkTitles = buildList {
            if (addUpItemName.isNotBlank()) add(addUpItemName)
            if (!addUpItemName.contains("流量") && !addUpItemName.contains("免流")) {
                if (feePolicyName.isNotBlank()) add(feePolicyName)
                if (baseTitle.isNotBlank()) add(baseTitle)
            }
        }
        if (checkTitles.any { FlowCalculator.isNonTrafficResourceTitle(it) }) {
            val vText = "$specificTitle $baseTitle"
            val looksVoice = vText.contains("语音") || vText.contains("通话") || vText.contains("主叫") ||
                vText.contains("被叫") || vText.contains("分钟") || vText.contains("亲情") ||
                vText.contains("家庭") || vText.contains("短号") || vText.contains("互拨") ||
                vText.contains("拨打") || vText.contains("接听") || vText.contains("固话") ||
                vText.lowercase(Locale.ROOT).contains("volte")
            return if (looksVoice) "voice" else "other"
        }
        return null
    }

    private fun hasAnyJsonKeyIgnoreCase(obj: JSONObject, vararg keys: String): Boolean {
        val it = obj.keys()
        while (it.hasNext()) {
            val k = it.next()
            if (keys.any { target -> k.equals(target, ignoreCase = true) }) {
                return true
            }
        }
        return false
    }

    private fun optJsonArrayIgnoreCase(obj: JSONObject, vararg keys: String): JSONArray? {
        for (target in keys) {
            obj.optJSONArray(target)?.let { return it }
        }
        val it = obj.keys()
        while (it.hasNext()) {
            val k = it.next()
            if (keys.any { target -> k.equals(target, ignoreCase = true) }) {
                obj.optJSONArray(k)?.let { return it }
            }
        }
        return null
    }

    private fun extractAllDetails(root: JSONObject, vararg keys: String): DetailsExtraction {
        val arr = optJsonArrayIgnoreCase(root, *keys) ?: return DetailsExtraction(emptyList(), 0.0)
        val out = mutableListOf<UnicomDetailEntry>()
        var userResourceSum = 0.0
        for (i in 0 until arr.length()) {
            val wrapper = arr.optJSONObject(i) ?: continue
            val wType = wrapper.optString("type", "")
                .ifBlank { wrapper.optString("resourceType", "") }
                .ifBlank { wrapper.optString("elemType", "") }
                .trim()
            val wUnit = wrapper.optString("unit", "").trim()
            val wTypeLower = wType.lowercase(Locale.ROOT)
            val wrapperNonFlow = wTypeLower in setOf("voice", "call", "sms", "mms", "message", "point", "fee", "wlan", "1", "01", "2", "02") ||
                FlowCalculator.isNonTrafficUnit(wUnit)
            val ur = wrapper.optString("userResource", "").trim().toDoubleOrNull()
                ?: wrapper.optDouble("use", 0.0).takeIf { !it.isNaN() }
                ?: 0.0
            if (ur > 0.0 && !wrapperNonFlow) userResourceSum += ur
            val details = wrapper.optJSONArray("details")
            if (details != null) {
                for (j in 0 until details.length()) {
                    details.optJSONObject(j)?.let { detailObj ->
                        out += UnicomDetailEntry(detailObj, wType, wUnit)
                    }
                }
            }
        }
        return DetailsExtraction(out, userResourceSum)
    }

    /**
     * Fetches Unicom 5G contracted downlink rate, QCI priority level, and speed-limit status (50027)
     * from `getbasicdata` & `queryOrderRelationship` (ported from yatotm/unicomvue), cached for 10 min.
     */
    private fun fetchUnicomNetworkMeta(accountId: String, cookie: String, isWebHall: Boolean): String {
        val now = System.currentTimeMillis()
        unicomNetworkMetaCache[accountId]?.let { (cachedAt, cachedVal) ->
            if (now - cachedAt < META_CACHE_TTL_MS) return cachedVal
        }

        val baseHost = if (isWebHall) "https://mxx.client.10010.com" else "https://m.client.10010.com"
        val ua = if (isWebHall) WEB_DESKTOP_UA else CarrierAuthService.unicomAndroidUa()
        val formBody = if (isWebHall) {
            buildWtFormBody()
        } else {
            FormBody.Builder().add("version", CarrierAuthService.UNICOM_ANDROID_VERSION).build()
        }

        var basicRateMbps = 0.0
        runCatching {
            val req = Request.Builder()
                .url("$baseHost$FIVEG_BASIC_DATA_PATH")
                .post(formBody)
                .header("Cookie", cookie)
                .header("User-Agent", ua)
                .apply {
                    if (isWebHall) {
                        header("Origin", WT_ORIGIN)
                        header("Referer", WT_FLOW_REFERER)
                    } else {
                        header("Referer", "https://img.client.10010.com/")
                        header("Origin", "https://img.client.10010.com")
                    }
                }
                .header("Accept", "application/json, text/plain, */*")
                .build()
            quickMetaHttpClient.newCall(req).execute().use { resp ->
                val json = JSONObject(resp.body?.string().orEmpty())
                val rateObj = json.optJSONObject("rateResource")
                    ?: json.optJSONObject("data")?.optJSONObject("rateResource")
                val rawRate = rateObj?.optString("rate", "").orEmpty()
                basicRateMbps = maxOf(basicRateMbps, parseRateMbps(rawRate))
            }
        }

        var qciText = ""
        var hasLimit = false
        var orderMaxMbps = 0.0
        runCatching {
            val req = Request.Builder()
                .url("$baseHost$ORDER_REL_QCI_PATH")
                .post(formBody)
                .header("Cookie", cookie)
                .header("User-Agent", ua)
                .apply {
                    if (isWebHall) {
                        header("Origin", WT_ORIGIN)
                        header("Referer", WT_FLOW_REFERER)
                    } else {
                        header("Referer", "https://img.client.10010.com/")
                        header("Origin", "https://img.client.10010.com")
                    }
                }
                .header("Accept", "application/json, text/plain, */*")
                .build()
            quickMetaHttpClient.newCall(req).execute().use { resp ->
                val json = JSONObject(resp.body?.string().orEmpty())
                val rootData = json.optJSONObject("data") ?: json
                val qciNum = rootData.optString("qci", "")
                    .ifBlank { rootData.optString("qciNum", "") }
                    .trim()
                val orderLists = listOfNotNull(
                    rootData.optJSONArray("list"),
                    rootData.optJSONArray("orderList"),
                    rootData.optJSONArray("productList"),
                    json.optJSONArray("list"),
                    json.optJSONArray("productList")
                )
                var hasServiceList = false
                var hasVvip = false
                var hasVip = false
                for (arr in orderLists) {
                    if (arr.length() > 0) hasServiceList = true
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i) ?: continue
                        val state = item.optString("stateName", "")
                            .ifBlank { item.optString("statusDesc", "") }
                            .ifBlank { item.optString("servicestate", "") }
                            .ifBlank { item.optString("state", "") }
                            .trim()
                        val inactive = state.contains("退订") || state.contains("失效") ||
                            state.contains("取消") || state.contains("停用") || state.contains("已退")
                        if (inactive) continue

                        val id = item.optString("productId", "")
                            .ifBlank { item.optString("id", "") }
                            .trim()
                        val name = item.optString("productName", "")
                            .ifBlank { item.optString("name", "") }
                            .ifBlank { item.optString("title", "") }
                            .trim()

                        if (id == "50027" || name.contains("限速")) {
                            hasLimit = true
                        }
                        if (name.contains("VVIP", ignoreCase = true)) {
                            hasVvip = true
                        } else if (name.contains("VIP", ignoreCase = true) &&
                            (name.contains("5G") || name.contains("网络") || name.contains("服务质量"))
                        ) {
                            hasVip = true
                        }
                        val downMatch = Regex("(?:下行[^\\d]{0,6})?(\\d+(?:\\.\\d+)?)\\s*(Gbps|Mbps)", RegexOption.IGNORE_CASE)
                            .find(name)
                        if (downMatch != null) {
                            val num = downMatch.groupValues[1].toDoubleOrNull() ?: 0.0
                            val unit = downMatch.groupValues[2]
                            val mbps = if (unit.equals("Gbps", ignoreCase = true)) num * 1000.0 else num
                            if (mbps > orderMaxMbps) orderMaxMbps = mbps
                        }
                    }
                }
                qciText = when {
                    qciNum.isNotBlank() && qciNum.all { it.isDigit() } -> "QCI $qciNum"
                    hasVvip -> "QCI 6(VVIP推断)"
                    hasVip -> "QCI 8(VIP推断)"
                    hasServiceList -> "QCI 9(默认推断)"
                    else -> ""
                }
            }
        }

        val finalMbps = maxOf(basicRateMbps, orderMaxMbps)
        val formatted = buildList {
            if (finalMbps >= 1.0) {
                val mbpsStr = if (finalMbps % 1.0 == 0.0) finalMbps.toLong().toString() else String.format(Locale.US, "%.0f", finalMbps)
                add("签约 ${mbpsStr}Mbps")
            }
            if (qciText.isNotBlank()) add(qciText)
            if (hasLimit) add("⚠ 已触发限速")
        }.joinToString(" · ")

        unicomNetworkMetaCache[accountId] = now to formatted
        return formatted
    }

    private fun parseRateMbps(raw: String): Double {
        val clean = raw.trim()
        if (clean.isBlank()) return 0.0
        val match = Regex("(\\d+(?:\\.\\d+)?)\\s*(G|M)?", RegexOption.IGNORE_CASE).find(clean) ?: return 0.0
        val num = match.groupValues[1].toDoubleOrNull() ?: return 0.0
        return if (match.groupValues[2].equals("G", ignoreCase = true)) num * 1000.0 else num
    }

    internal sealed class OnlineRefreshOutcome {
        data class Success(val mergedCookie: String, val rotatedToken: String?) : OnlineRefreshOutcome()
        data class Failure(val message: String, val authExpired: Boolean) : OnlineRefreshOutcome()
    }

    internal fun buildOnlineParamsInternal(account: CarrierAccount): LinkedHashMap<String, String> =
        buildOnlineParams(account)

    internal fun canRefreshWithOnlineInternal(params: Map<String, String>): Boolean =
        canRefreshWithOnline(params)

    internal fun hasAppEcsTokenInternal(rawCookie: String): Boolean =
        hasAppEcsToken(rawCookie)

    internal fun buildQueryCookieInternal(rawCookie: String): String =
        buildQueryCookie(rawCookie)

    internal fun refreshCookieOnlineInternal(
        oldCookie: String,
        params: Map<String, String>
    ): OnlineRefreshOutcome {
        return when (val res = refreshCookieOnline(oldCookie, params)) {
            is RefreshResult.Success -> OnlineRefreshOutcome.Success(res.mergedCookie, res.rotatedToken)
            is RefreshResult.Failure -> OnlineRefreshOutcome.Failure(res.message, res.authExpired)
        }
    }

    internal fun parseOrderedProductsJson(
        orderBody: String,
        basic5gBody: String = ""
    ): Result<OrderedProductsReport> =
        UnicomExtrasClient.parseOrderedProductsJson(orderBody, basic5gBody)

    suspend fun queryOrderedProducts(account: CarrierAccount): Result<OrderedProductsReport> =
        UnicomExtrasClient.queryOrderedProducts(account)

    private fun formatMb(mb: Double): String {
        return if (mb >= 1024.0) {
            String.format(Locale.US, "%.2fG", mb / 1024.0)
        } else {
            String.format(Locale.US, "%.2fM", mb)
        }
    }

    private sealed class RefreshResult {
        data class Success(
            val mergedCookie: String,
            val rotatedToken: String? = null,
            val diagnostic: String
        ) : RefreshResult()
        data class Failure(val message: String, val diagnostic: String, val authExpired: Boolean) : RefreshResult()
    }

    private sealed class RawQueryOutcome {
        data class Success(val body: String) : RawQueryOutcome()
        data class AuthExpired(val diagnostic: String) : RawQueryOutcome()
        data class NetworkError(val message: String, val diagnostic: String) : RawQueryOutcome()
    }
}
