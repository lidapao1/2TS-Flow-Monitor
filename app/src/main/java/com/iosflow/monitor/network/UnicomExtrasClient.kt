package com.iosflow.monitor.network

import com.iosflow.monitor.model.CarrierAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * China Unicom value-added tools extracted from [UnicomClient]:
 * 1. Online Record detail query (`getOnlineRecordList`) + Clash anti-leak rule builder.
 * 2. Daily welfare sign-in (`act.10010.com/SigninApp/signin/daySign`).
 */
internal object UnicomExtrasClient {

    private const val ONLINE_RECORD_PATH = "/servicebusiness/OnlineRecord/getOnlineRecordList"
    private const val DAILY_SIGN_URL = "https://act.10010.com/SigninApp/signin/daySign"
    private const val WT_ORIGIN = "https://imgxx.client.10010.com"
    private const val WT_FLOW_REFERER = "https://imgxx.client.10010.com/yuliangchaxunsfwt/index.html"
    private const val WEB_DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"

    private val IPV4_LITERAL_REGEX = Regex("""^\d{1,3}(?:\.\d{1,3}){3}$""")
    private val PORT_SUFFIX_REGEX = Regex(""":\d+$""")

    private val quickHttpClient
        get() = HttpClientProvider.derivedClient("unicom_meta_5s") {
            connectTimeout(5, TimeUnit.SECONDS)
            readTimeout(5, TimeUnit.SECONDS)
            writeTimeout(5, TimeUnit.SECONDS)
        }

    private val onlineRecordHttpClient
        get() = HttpClientProvider.derivedClient("unicom_online_rec") {
            connectTimeout(8, TimeUnit.SECONDS)
            readTimeout(14, TimeUnit.SECONDS)
            writeTimeout(8, TimeUnit.SECONDS)
        }

    internal fun parseOnlineRecordJson(body: String): Result<UnicomClient.OnlineRecordReport> {
        val trimmed = body.trim()
        if (trimmed == "999999" || trimmed == "\"999999\"") {
            return Result.failure(IllegalStateException("AUTH_999999"))
        }
        if (trimmed.isEmpty() || trimmed.startsWith("<")) {
            return Result.failure(IllegalStateException("NON_JSON"))
        }
        val json = runCatching { JSONObject(trimmed) }.getOrNull()
            ?: return Result.failure(IllegalStateException("NON_JSON"))
        val code = json.optString("code", "")
        val data = json.optJSONObject("data")
        if (code != "0000" || data == null) {
            val desc = data?.optString("rspdesc", "").orEmpty()
                .ifBlank { json.optString("desc", "") }
                .ifBlank { json.optString("msg", "") }
            return Result.failure(IllegalStateException(desc.ifBlank { "接口返回 code=$code" }))
        }
        val arr = data.optJSONArray("onlineRecord") ?: JSONArray()
        val list = buildList(arr.length()) {
            for (idx in 0 until arr.length()) {
                val r = arr.optJSONObject(idx) ?: continue
                add(
                    UnicomClient.OnlineRecordEntry(
                        flowType = r.optString("flowType", "未知"),
                        webSite = r.optString("webSite", "-"),
                        urlType = r.optString("urlType", ""),
                        startTime = r.optString("startTime", "")
                    )
                )
            }
        }
        return Result.success(
            UnicomClient.OnlineRecordReport(
                queryTime = data.optString("queryTime", ""),
                totalCount = data.optInt("onlineRecordNum", list.size),
                warmTip = data.optString("warmTip", "").replace("<br/>", "\n").replace("<br>", "\n"),
                records = list
            )
        )
    }

    suspend fun queryOnlineRecords(
        account: CarrierAccount,
        year: Int,
        month: Int,
        day: Int,
        onCredentialsRefreshed: (cookie: String, rotatedToken: String?) -> Unit = { _, _ -> }
    ): Result<UnicomClient.OnlineRecordReport> = withContext(Dispatchers.IO) {
        MultiCarrierRepository.withAccountLock(account.id) {
            val effectiveAccount = MultiCarrierRepository.resolveEffectiveAccount(account)
            var workingCookie = effectiveAccount.cookie.trim()
            var workingToken: String? = null
            var cookieWasRefreshed = false
            val (yearStr, monthStr, dayStr) = formatOnlineRecordDateParts(year, month, day)
            val onlineParams = UnicomClient.buildOnlineParamsInternal(effectiveAccount)
            val canRefresh = UnicomClient.canRefreshWithOnlineInternal(onlineParams)

            if (workingCookie.isBlank() && !canRefresh) {
                return@withAccountLock Result.failure(IllegalStateException("缺少联通 Cookie，无法查询上网记录"))
            }

            if (workingCookie.isBlank() && canRefresh) {
                when (val refreshRes = UnicomClient.refreshCookieOnlineInternal("", onlineParams)) {
                    is UnicomClient.OnlineRefreshOutcome.Success -> {
                        workingCookie = refreshRes.mergedCookie
                        workingToken = refreshRes.rotatedToken?.takeIf { it.isNotBlank() }
                        cookieWasRefreshed = true
                        MultiCarrierRepository.recordCredentialRotation(
                            accountId = account.id,
                            previousCookie = effectiveAccount.cookie,
                            updatedCookie = workingCookie,
                            previousToken = effectiveAccount.token,
                            updatedToken = workingToken
                        )
                        onCredentialsRefreshed(workingCookie, workingToken)
                    }
                    is UnicomClient.OnlineRefreshOutcome.Failure -> {
                        return@withAccountLock Result.failure(IllegalStateException("Cookie 刷新失败：${refreshRes.message}"))
                    }
                }
            }

            val isWebHall = !UnicomClient.hasAppEcsTokenInternal(workingCookie) && !canRefresh
            val candidateUrls = if (isWebHall) {
                listOf(
                    "https://mxx.client.10010.com/servicequerybusiness/query/getOnlineRecordList" to true,
                    "https://m.client.10010.com/servicequerybusiness/query/getOnlineRecordList" to false,
                    "https://m.client.10010.com$ONLINE_RECORD_PATH" to false
                )
            } else {
                listOf(
                    "https://m.client.10010.com$ONLINE_RECORD_PATH" to false,
                    "https://m.client.10010.com/servicequerybusiness/query/getOnlineRecordList" to false
                )
            }

            var specificError: String? = null
            var sawBusy = false
            var refreshedOnce = false

            suspend fun runPass(cookieForPass: String): Pair<UnicomClient.OnlineRecordReport?, Boolean> {
                val queryCookie = if (!isWebHall) {
                    UnicomClient.buildQueryCookieInternal(cookieForPass).ifBlank { cookieForPass }
                } else {
                    cookieForPass
                }
                var sawAuthExpired = false
                for ((url, useWt) in candidateUrls) {
                    var hitBusy = false
                    val form = FormBody.Builder()
                        .add("duanlianjieabc", "")
                        .add("channelCode", "")
                        .add("serviceType", "")
                        .add("saleChannel", "")
                        .add("externalSources", "")
                        .add("contactCode", "")
                        .add("month", monthStr)
                        .add("day", dayStr)
                        .add("year", yearStr)
                        .add("target_mobile", "")
                        .apply { if (useWt) add("version", "WT") }
                        .build()
                    val req = Request.Builder()
                        .url(url)
                        .post(form)
                        .header("Cookie", queryCookie)
                        .header("User-Agent", if (useWt) WEB_DESKTOP_UA else CarrierAuthService.unicomAndroidUa())
                        .header("Origin", if (useWt) WT_ORIGIN else "https://img.client.10010.com")
                        .header("Referer", if (useWt) WT_FLOW_REFERER else "https://img.client.10010.com/")
                        .header("Accept", "application/json, text/plain, */*")
                        .build()
                    val outcome = runCatching {
                        onlineRecordHttpClient.newCall(req).execute().use { resp ->
                            val finalUrl = resp.request.url.toString()
                            val body = resp.body?.string().orEmpty().trim()
                            if (finalUrl.contains("busy", ignoreCase = true) || body.contains("busy", ignoreCase = true)) {
                                sawBusy = true
                                hitBusy = true
                                return@runCatching null
                            }
                            if (resp.code == 401 || resp.code == 403) {
                                sawAuthExpired = true
                                return@runCatching null
                            }
                            if (!resp.isSuccessful) {
                                if (resp.code != 404 && specificError == null) {
                                    specificError = "HTTP ${resp.code}"
                                }
                                return@runCatching null
                            }
                            val parsed = parseOnlineRecordJson(body)
                            parsed.getOrElse { err ->
                                val msg = err.message.orEmpty()
                                when (msg) {
                                    "AUTH_999999" -> sawAuthExpired = true
                                    "NON_JSON" -> if (specificError == null) specificError = "接口返回非 JSON 响应"
                                    else -> if (specificError == null) specificError = msg
                                }
                                null
                            }
                        }
                    }.getOrNull()
                    if (outcome != null) {
                        return outcome to false
                    }
                    if (hitBusy) {
                        break
                    }
                }
                return null to sawAuthExpired
            }

            val (firstReport, needRefresh) = runPass(workingCookie)
            if (firstReport != null) {
                return@withAccountLock Result.success(
                    firstReport.copy(
                        updatedCookie = if (cookieWasRefreshed) workingCookie else null,
                        updatedToken = if (cookieWasRefreshed) workingToken else null
                    )
                )
            }
            if (needRefresh && canRefresh && !refreshedOnce) {
                refreshedOnce = true
                val refreshRes = UnicomClient.refreshCookieOnlineInternal(workingCookie, onlineParams)
                if (refreshRes is UnicomClient.OnlineRefreshOutcome.Success) {
                    workingCookie = refreshRes.mergedCookie
                    workingToken = refreshRes.rotatedToken?.takeIf { it.isNotBlank() }
                    cookieWasRefreshed = true
                    MultiCarrierRepository.recordCredentialRotation(
                        accountId = account.id,
                        previousCookie = effectiveAccount.cookie,
                        updatedCookie = workingCookie,
                        previousToken = effectiveAccount.token,
                        updatedToken = workingToken
                    )
                    onCredentialsRefreshed(workingCookie, workingToken)
                    delay(150L)
                    val (retryReport, _) = runPass(workingCookie)
                    if (retryReport != null) {
                        return@withAccountLock Result.success(
                            retryReport.copy(
                                updatedCookie = workingCookie,
                                updatedToken = workingToken
                            )
                        )
                    }
                }
            }

            val finalMsg = when {
                sawBusy && specificError == null -> "联通上网详单接口夜间繁忙或维护中，请稍后再试"
                specificError != null -> specificError!!
                else -> "未能获取上网记录（请确认该号码已开启详单权限）"
            }
            Result.failure(IllegalStateException(finalMsg))
        }
    }

    internal fun parseDailySignResponse(httpCode: Int, body: String): Result<String> {
        if (httpCode == 401 || httpCode == 403) {
            return Result.failure(IllegalStateException("AUTH_EXPIRED"))
        }
        if (httpCode !in 200..299) {
            return Result.failure(IllegalStateException("签到接口 HTTP $httpCode"))
        }
        val trimmed = body.trim()
        if (trimmed == "999999" || trimmed == "\"999999\"") {
            return Result.failure(IllegalStateException("AUTH_EXPIRED"))
        }
        val json = runCatching { JSONObject(trimmed) }.getOrNull()
        if (json != null) {
            val status = json.optString("status", "")
                .ifBlank { json.optString("code", "") }
                .trim()
            val msg = json.optString("msg", "")
                .ifBlank { json.optString("desc", "") }
                .ifBlank { json.optString("message", "") }
                .trim()
            val prize = json.optJSONObject("data")?.optString("prizeName", "")
                ?.ifBlank { json.optJSONObject("data")?.optString("signText", "") }
                .orEmpty()
                .trim()
            if (status == "0000" || status == "0" ||
                msg.contains("已签") || msg.contains("签到成功") || msg.contains("成功")
            ) {
                val label = when {
                    prize.isNotBlank() -> "签到成功：$prize"
                    msg.contains("已签") -> "今日已签到"
                    msg.isNotBlank() -> msg
                    else -> "签到成功"
                }
                return Result.success(label)
            }
            if (status in setOf("0002", "9999", "999999") ||
                msg.contains("登录") || msg.contains("失效") || msg.contains("未登录")
            ) {
                return Result.failure(IllegalStateException("AUTH_EXPIRED"))
            }
            return Result.failure(IllegalStateException(msg.ifBlank { "签到失败 ($status)" }))
        }
        if (trimmed.contains("已签")) return Result.success("今日已签到")
        if (trimmed.contains("成功")) return Result.success("签到成功")
        if (trimmed.contains("登录")) return Result.failure(IllegalStateException("AUTH_EXPIRED"))
        return Result.failure(IllegalStateException("签到返回异常响应"))
    }

    suspend fun performDailySignIn(account: CarrierAccount): Result<Pair<String, Pair<String?, String?>>> =
        withContext(Dispatchers.IO) {
            MultiCarrierRepository.withAccountLock(account.id) {
                val effective = MultiCarrierRepository.resolveEffectiveAccount(account)
                var workingCookie = effective.cookie.trim()
                var rotatedToken: String? = null
                var cookieChanged = false
                val onlineParams = UnicomClient.buildOnlineParamsInternal(effective)
                val canRefresh = UnicomClient.canRefreshWithOnlineInternal(onlineParams)

                if (workingCookie.isBlank() && canRefresh) {
                    when (val res = UnicomClient.refreshCookieOnlineInternal("", onlineParams)) {
                        is UnicomClient.OnlineRefreshOutcome.Success -> {
                            workingCookie = res.mergedCookie
                            rotatedToken = res.rotatedToken?.takeIf { it.isNotBlank() }
                            cookieChanged = true
                        }
                        is UnicomClient.OnlineRefreshOutcome.Failure -> {
                            return@withAccountLock Result.failure(IllegalStateException("联通签到失败：${res.message}"))
                        }
                    }
                }
                if (workingCookie.isBlank()) {
                    return@withAccountLock Result.failure(IllegalStateException("缺少联通登录凭证，无法签到"))
                }

                fun attemptSign(cookieForCall: String): Result<String> {
                    val queryCookie = UnicomClient.buildQueryCookieInternal(cookieForCall).ifBlank { cookieForCall }
                    val req = Request.Builder()
                        .url(DAILY_SIGN_URL)
                        .post(FormBody.Builder().build())
                        .header("Cookie", queryCookie)
                        .header("User-Agent", CarrierAuthService.unicomAndroidUa())
                        .header("Origin", "https://act.10010.com")
                        .header("Referer", "https://img.client.10010.com/qiandao/index.html")
                        .header("Accept", "application/json, text/plain, */*")
                        .build()
                    return quickHttpClient.newCall(req).execute().use { resp ->
                        parseDailySignResponse(resp.code, resp.body?.string().orEmpty())
                    }
                }

                var outcome = runCatching { attemptSign(workingCookie) }.getOrElse { Result.failure(it) }
                if (outcome.exceptionOrNull()?.message == "AUTH_EXPIRED" && canRefresh) {
                    val res = UnicomClient.refreshCookieOnlineInternal(workingCookie, onlineParams)
                    if (res is UnicomClient.OnlineRefreshOutcome.Success) {
                        workingCookie = res.mergedCookie
                        rotatedToken = res.rotatedToken?.takeIf { it.isNotBlank() }
                        cookieChanged = true
                        outcome = runCatching { attemptSign(workingCookie) }.getOrElse { Result.failure(it) }
                    }
                }
                outcome.map { msg ->
                    val updatedCookie = if (cookieChanged) workingCookie else null
                    if (updatedCookie != null || rotatedToken != null) {
                        MultiCarrierRepository.recordCredentialRotation(
                            accountId = account.id,
                            previousCookie = effective.cookie,
                            updatedCookie = updatedCookie,
                            previousToken = effective.token,
                            updatedToken = rotatedToken
                        )
                    }
                    msg to (updatedCookie to rotatedToken)
                }.recoverCatching { err ->
                    val clean = if (err.message == "AUTH_EXPIRED") "联通登录态已过期，请先刷新/重登后再签到" else (err.message ?: "签到失败")
                    throw IllegalStateException(clean)
                }
            }
        }

    fun formatOnlineRecordDateParts(year: Int, month: Int, day: Int): Triple<String, String, String> {
        val y = String.format(Locale.US, "%04d", year.coerceIn(2000, 2099))
        val m = String.format(Locale.US, "%02d", month.coerceIn(1, 12))
        val d = String.format(Locale.US, "%02d", day.coerceIn(1, 31))
        return Triple(y, m, d)
    }

    fun isExemptRecordFlowType(flowType: String): Boolean {
        return flowType.contains("免") || flowType.contains("定向") || flowType.contains("专属")
    }

    fun buildClashAntiLeakRules(
        records: List<UnicomClient.OnlineRecordEntry>,
        targetPolicy: String = "PROXY"
    ): String {
        val counts = LinkedHashMap<String, Int>()
        for (rec in records) {
            if (isExemptRecordFlowType(rec.flowType)) continue
            val target = extractCleanRecordTarget(rec.webSite) ?: continue
            counts[target] = (counts[target] ?: 0) + 1
        }
        if (counts.isEmpty()) return ""
        val domainSet = counts.keys.filterNot { isValidIpv4Literal(it) }.toSet()
        val prunedCounts = LinkedHashMap<String, Int>()
        for ((target, count) in counts) {
            if (isValidIpv4Literal(target)) {
                prunedCounts[target] = (prunedCounts[target] ?: 0) + count
            } else {
                val canonical = domainSet
                    .filter { anc -> target == anc || target.endsWith(".$anc") }
                    .minByOrNull { it.length }
                    ?: target
                prunedCounts[canonical] = (prunedCounts[canonical] ?: 0) + count
            }
        }
        val ordered = prunedCounts.entries
            .sortedByDescending { it.value }
            .map { it.key }
        return buildString {
            appendLine("# 2TS 联通跳点计费域名防漏规则 (共 ${ordered.size} 条)")
            ordered.forEach { host ->
                if (isValidIpv4Literal(host)) {
                    appendLine("IP-CIDR,$host/32,$targetPolicy,no-resolve")
                } else {
                    appendLine("DOMAIN-SUFFIX,$host,$targetPolicy")
                }
            }
        }.trim()
    }

    private fun isValidIpv4Literal(candidate: String): Boolean {
        if (!IPV4_LITERAL_REGEX.matches(candidate)) return false
        return candidate.split('.').all { part ->
            val n = part.toIntOrNull()
            n != null && n in 0..255
        }
    }

    private fun extractCleanRecordTarget(rawWebSite: String): String? {
        val trimmed = rawWebSite.trim()
        if (trimmed.isEmpty() || trimmed == "-") return null
        val ipCandidate = trimmed
            .substringAfter("://", trimmed)
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
            .let { PORT_SUFFIX_REGEX.replace(it, "") }
            .trim('.')
            .trim()
        if (isValidIpv4Literal(ipCandidate)) {
            return ipCandidate
        }
        val normalized = trimmed
            .replace('(', ' ')
            .replace(')', ' ')
            .replace('（', ' ')
            .replace('）', ' ')
        return HostBatchParser.parseHosts(normalized, maxHosts = 1).firstOrNull()
    }
}
