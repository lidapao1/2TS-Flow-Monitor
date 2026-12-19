package com.iosflow.monitor.network

import com.iosflow.monitor.model.CarrierAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * China Unicom ordered products & 5G QCI speed-tier / throttle inspection extracted from [UnicomClient].
 */
internal object UnicomExtrasClient {

    private const val ORDER_REL_PATH = "/servicebusiness/newOrdered/queryOrderRelationship"
    private const val ORDER_REL_ALT_PATH = "/mobileservicequery/operationserviceNew/queryOrderRelationship"
    private const val FIVEG_BASIC_PATH = "/servicebusiness/query/fiveg/getbasicdata"
    private const val WT_ORIGIN = "https://imgxx.client.10010.com"
    private const val WT_FLOW_REFERER = "https://imgxx.client.10010.com/yuliangchaxunsfwt/index.html"
    private const val WEB_DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"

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

    internal fun parseOrderedProductsJson(
        orderBody: String,
        basic5gBody: String = ""
    ): Result<UnicomClient.OrderedProductsReport> {
        val trimmed = orderBody.trim()
        if (trimmed == "999999" || trimmed == "\"999999\"") {
            return Result.failure(IllegalStateException("AUTH_999999"))
        }
        if (trimmed.isEmpty() || trimmed.startsWith("<")) {
            return Result.failure(IllegalStateException("NON_JSON"))
        }
        val json = runCatching { JSONObject(trimmed) }.getOrNull()
            ?: return Result.failure(IllegalStateException("NON_JSON"))
        val code = json.optString("code", "")
        if (code.isNotEmpty() && code != "0000" && code != "0" && code != "200") {
            val msg = json.optString("desc", "")
                .ifBlank { json.optString("msg", "") }
                .ifBlank { json.optJSONObject("data")?.optString("rspdesc", "").orEmpty() }
            if (code == "999999" || msg.contains("登录", ignoreCase = true)) {
                return Result.failure(IllegalStateException("AUTH_999999"))
            }
            return Result.failure(IllegalStateException(msg.ifBlank { "接口返回 code=$code" }))
        }

        var basicRateMbps = 0.0
        val cleanBasic = basic5gBody.trim()
        if (cleanBasic.startsWith("{")) {
            runCatching {
                val bJson = JSONObject(cleanBasic)
                val rateObj = bJson.optJSONObject("rateResource")
                    ?: bJson.optJSONObject("data")?.optJSONObject("rateResource")
                val rawRate = rateObj?.optString("rate", "").orEmpty().trim()
                val m = Regex("(\\d+(?:\\.\\d+)?)\\s*(G|M)?", RegexOption.IGNORE_CASE).find(rawRate)
                if (m != null) {
                    val num = m.groupValues[1].toDoubleOrNull() ?: 0.0
                    val mbps = if (m.groupValues[2].equals("G", ignoreCase = true)) num * 1000.0 else num
                    basicRateMbps = maxOf(basicRateMbps, mbps)
                }
            }
        }

        val rootData = json.optJSONObject("data") ?: json
        val qciNum = rootData.optString("qci", "").ifBlank { rootData.optString("qciNum", "") }.trim()

        val seenKeys = HashSet<String>()
        val parsedItems = ArrayList<UnicomClient.OrderedProductItem>()
        var hasLimit = false
        var hasVvip = false
        var hasVip = false
        var orderMaxMbps = 0.0

        val nestedContainerKeys = setOf(
            "list", "orderlist", "productlist", "orderedlist", "packagelist", "vaslist",
            "flowlist", "datalist", "childlist", "items", "children", "sublist", "bizlist",
            "result", "data", "taocan", "basicpackage", "valueadded", "addedservice", "otherlist"
        )
        val primaryProductNameKeys = listOf(
            "productName", "bizName", "serviceName", "prodName", "feePolicyName",
            "offerName", "spName", "vasName", "elementName", "elemName", "packageName"
        )
        val leafMetaHintKeys = listOf(
            "productId", "prodId", "bizId", "serviceId", "feePolicyId", "offerId", "id",
            "servicestate", "state", "status", "stateName", "statusDesc",
            "effectiveDate", "startDate", "effectTime", "openTime",
            "expireDate", "endDate", "invalidTime", "price", "fee", "feeDesc", "remark"
        )

        fun hasChildArray(obj: JSONObject): Boolean {
            val it = obj.keys()
            while (it.hasNext()) {
                val k = it.next()
                if (obj.optJSONArray(k) != null) return true
            }
            return false
        }

        fun JSONObject.optClean(key: String): String {
            if (isNull(key)) return ""
            val v = optString(key, "").trim()
            return if (v.equals("null", ignoreCase = true) || v.equals("undefined", ignoreCase = true)) "" else v
        }

        fun humanizeProductGroup(raw: String): String {
            val clean = raw.trim()
            if (clean.isEmpty() || clean.equals("null", ignoreCase = true)) return ""
            return when (clean.lowercase(Locale.ROOT)) {
                "mainproductinfo" -> "主套餐"
                "otherproductinfo" -> "附加业务"
                "flowproductinfo", "flowpackageinfo" -> "流量包"
                "valueaddedinfo", "spproductinfo" -> "增值服务"
                in nestedContainerKeys -> ""
                else -> clean
            }
        }

        fun recordProductItem(item: JSONObject, fallbackGroup: String) {
            var name = ""
            for (k in primaryProductNameKeys) {
                val v = item.optClean(k)
                if (v.isNotEmpty()) {
                    name = v
                    break
                }
            }
            if (name.isEmpty()) {
                val hasMeta = leafMetaHintKeys.any { item.has(it) }
                if (hasMeta) {
                    name = item.optClean("name")
                        .ifBlank { item.optClean("title") }
                }
            }
            if (name.isEmpty()) return

            val id = item.optClean("productId")
                .ifBlank { item.optClean("prodId") }
                .ifBlank { item.optClean("bizId") }
                .ifBlank { item.optClean("serviceId") }
                .ifBlank { item.optClean("feePolicyId") }
                .ifBlank { item.optClean("offerId") }
                .ifBlank { item.optClean("id") }

            val rawState = item.optClean("stateName")
                .ifBlank { item.optClean("statusDesc") }
                .ifBlank { item.optClean("servicestate") }
                .ifBlank { item.optClean("state") }
                .ifBlank { item.optClean("status") }
            val inactive = rawState.contains("退订") ||
                rawState.contains("失效") ||
                rawState.contains("取消") ||
                rawState.contains("停用") ||
                rawState.contains("已退") ||
                rawState.contains("关闭") ||
                rawState.equals("inactive", ignoreCase = true) ||
                rawState.equals("expired", ignoreCase = true)
            if (inactive) return

            val dedupKey = "$name|$id"
            if (!seenKeys.add(dedupKey)) return

            if (id == "50027" || name.contains("限速")) hasLimit = true
            if (name.contains("VVIP", ignoreCase = true)) {
                hasVvip = true
            } else if (name.contains("VIP", ignoreCase = true) &&
                (name.contains("5G") || name.contains("网络") || name.contains("服务质量"))
            ) {
                hasVip = true
            }
            val downMatch = Regex("(?:下行[^\\d]{0,8})?(\\d+(?:\\.\\d+)?)\\s*(Gbps|Mbps)", RegexOption.IGNORE_CASE)
                .find(name)
            if (downMatch != null) {
                val num = downMatch.groupValues[1].toDoubleOrNull() ?: 0.0
                val mbps = if (downMatch.groupValues[2].equals("Gbps", ignoreCase = true)) num * 1000.0 else num
                if (mbps > orderMaxMbps) orderMaxMbps = mbps
            }

            val catHint = humanizeProductGroup(
                item.optClean("typeName")
                    .ifBlank { item.optClean("categoryName") }
                    .ifBlank { item.optClean("bizType") }
                    .ifBlank { item.optClean("price") }
                    .ifBlank { item.optClean("feeDesc") }
                    .ifBlank { fallbackGroup }
            )
            val start = item.optClean("effectiveDate")
                .ifBlank { item.optClean("startDate") }
                .ifBlank { item.optClean("effectTime") }
                .ifBlank { item.optClean("openTime") }
            val end = item.optClean("expireDate")
                .ifBlank { item.optClean("endDate") }
                .ifBlank { item.optClean("invalidTime") }
            val dateHint = when {
                start.isNotBlank() && end.isNotBlank() -> "$start ~ $end"
                end.isNotBlank() -> "至 $end"
                start.isNotBlank() -> "$start 生效"
                else -> ""
            }
            val statusLabel = when {
                rawState.isEmpty() || rawState.all { it.isDigit() } -> "在用"
                else -> rawState
            }
            parsedItems += UnicomClient.OrderedProductItem(
                name = name,
                productId = id,
                categoryHint = catHint,
                statusText = statusLabel,
                dateHint = dateHint
            )
        }

        fun walkNode(node: Any?, groupLabel: String, depth: Int) {
            if (node == null || depth > 6) return
            when (node) {
                is JSONArray -> {
                    for (i in 0 until node.length()) {
                        walkNode(node.opt(i), groupLabel, depth + 1)
                    }
                }
                is JSONObject -> {
                    val sectionLabel = node.optString("title", "")
                        .ifBlank { node.optString("typeName", "") }
                        .ifBlank { node.optString("categoryName", "") }
                        .ifBlank { node.optString("groupName", "") }
                        .trim()
                    val hasChildren = hasChildArray(node)
                    if (!hasChildren) {
                        recordProductItem(node, groupLabel)
                    } else {
                        // Some product objects also carry a small sub-array (e.g. tags); record if explicit product key exists
                        if (primaryProductNameKeys.any { node.optString(it, "").isNotBlank() }) {
                            recordProductItem(node, groupLabel)
                        }
                        val nextGroup = sectionLabel.ifBlank { groupLabel }
                        val keys = node.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            val child = node.opt(k)
                            if (child is JSONArray || child is JSONObject) {
                                val childGroup = nextGroup.ifBlank { k }
                                walkNode(child, childGroup, depth + 1)
                            }
                        }
                    }
                }
            }
        }

        walkNode(rootData, "", 0)
        if (rootData !== json && parsedItems.isEmpty()) {
            walkNode(json, "", 0)
        }

        val finalMbps = maxOf(basicRateMbps, orderMaxMbps)
        val qciText = when {
            qciNum.isNotBlank() && qciNum.all { it.isDigit() } -> "QCI $qciNum"
            hasVvip -> "QCI 6 (VVIP 优享)"
            hasVip -> "QCI 8 (VIP 权益)"
            parsedItems.isNotEmpty() -> "QCI 9 (标准优先级)"
            else -> ""
        }
        val summaryParts = buildList {
            if (finalMbps >= 1.0) {
                val mbpsStr = if (finalMbps % 1.0 == 0.0) {
                    finalMbps.toLong().toString()
                } else {
                    String.format(Locale.US, "%.0f", finalMbps)
                }
                add("签约下行 ${mbpsStr}Mbps")
            }
            if (qciText.isNotBlank()) add(qciText)
            add(if (hasLimit) "⚠ 已触发限速" else "未触发限速")
        }

        return Result.success(
            UnicomClient.OrderedProductsReport(
                networkSummary = summaryParts.joinToString(" · "),
                hasSpeedLimit = hasLimit,
                items = parsedItems
            )
        )
    }

    suspend fun queryOrderedProducts(
        account: CarrierAccount
    ): Result<UnicomClient.OrderedProductsReport> = withContext(Dispatchers.IO) {
        MultiCarrierRepository.withAccountLock(account.id) {
            val effective = MultiCarrierRepository.resolveEffectiveAccount(account)
            var workingCookie = effective.cookie.trim()
            var rotatedToken: String? = null
            var cookieChanged = false
            val onlineParams = UnicomClient.buildOnlineParamsInternal(effective)
            val canRefresh = UnicomClient.canRefreshWithOnlineInternal(onlineParams)

            if (workingCookie.isBlank() && !canRefresh) {
                return@withAccountLock Result.failure(IllegalStateException("缺少联通登录凭证，请先添加或重登联通账号"))
            }
            if (workingCookie.isBlank() && canRefresh) {
                when (val res = UnicomClient.refreshCookieOnlineInternal("", onlineParams)) {
                    is UnicomClient.OnlineRefreshOutcome.Success -> {
                        workingCookie = res.mergedCookie
                        rotatedToken = res.rotatedToken?.takeIf { it.isNotBlank() }
                        cookieChanged = true
                    }
                    is UnicomClient.OnlineRefreshOutcome.Failure -> {
                        return@withAccountLock Result.failure(IllegalStateException("联通凭证续期失败：${res.message}"))
                    }
                }
            }

            fun executeOnce(cookieToUse: String): Result<UnicomClient.OrderedProductsReport> {
                val isWebHall = !UnicomClient.hasAppEcsTokenInternal(cookieToUse) && !canRefresh
                val baseHost = if (isWebHall) "https://mxx.client.10010.com" else "https://m.client.10010.com"
                val ua = if (isWebHall) WEB_DESKTOP_UA else CarrierAuthService.unicomAndroidUa()
                val form = if (isWebHall) {
                    FormBody.Builder().add("version", "WT").add("desmobile", effective.phone).build()
                } else {
                    FormBody.Builder().add("version", CarrierAuthService.UNICOM_ANDROID_VERSION).build()
                }
                val origin = if (isWebHall) WT_ORIGIN else "https://img.client.10010.com"
                val referer = if (isWebHall) WT_FLOW_REFERER else "https://img.client.10010.com/"
                val effectiveCookie = if (isWebHall) cookieToUse else UnicomClient.buildQueryCookieInternal(cookieToUse)

                val basic5gBody = runCatching {
                    val bReq = Request.Builder()
                        .url("$baseHost$FIVEG_BASIC_PATH")
                        .post(form)
                        .header("Cookie", effectiveCookie)
                        .header("User-Agent", ua)
                        .header("Origin", origin)
                        .header("Referer", referer)
                        .header("Accept", "application/json, text/plain, */*")
                        .build()
                    quickHttpClient.newCall(bReq).execute().use { it.body?.string().orEmpty() }
                }.getOrDefault("")

                fun requestOrderPath(path: String): Result<UnicomClient.OrderedProductsReport> {
                    val orderReq = Request.Builder()
                        .url("$baseHost$path")
                        .post(form)
                        .header("Cookie", effectiveCookie)
                        .header("User-Agent", ua)
                        .header("Origin", origin)
                        .header("Referer", referer)
                        .header("Accept", "application/json, text/plain, */*")
                        .build()
                    return onlineRecordHttpClient.newCall(orderReq).execute().use { resp ->
                        if (resp.code == 401 || resp.code == 403) {
                            Result.failure(IllegalStateException("AUTH_999999"))
                        } else {
                            parseOrderedProductsJson(resp.body?.string().orEmpty(), basic5gBody)
                        }
                    }
                }

                val primary = requestOrderPath(ORDER_REL_PATH)
                if (primary.isSuccess && primary.getOrNull()?.items.isNullOrEmpty() && !isWebHall) {
                    val alt = runCatching { requestOrderPath(ORDER_REL_ALT_PATH) }.getOrNull()
                    if (alt != null && alt.isSuccess && !alt.getOrNull()?.items.isNullOrEmpty()) {
                        return alt
                    }
                }
                return primary
            }

            var attempt = runCatching { executeOnce(workingCookie) }.getOrElse { Result.failure(it) }
            val errCode = attempt.exceptionOrNull()?.message.orEmpty()
            if ((errCode == "AUTH_999999" || errCode == "NON_JSON") && canRefresh) {
                val refreshRes = UnicomClient.refreshCookieOnlineInternal(workingCookie, onlineParams)
                if (refreshRes is UnicomClient.OnlineRefreshOutcome.Success) {
                    workingCookie = refreshRes.mergedCookie
                    rotatedToken = refreshRes.rotatedToken?.takeIf { it.isNotBlank() }
                    cookieChanged = true
                    attempt = runCatching { executeOnce(workingCookie) }.getOrElse { Result.failure(it) }
                }
            }

            attempt.map { report ->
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
                report.copy(updatedCookie = updatedCookie, updatedToken = rotatedToken)
            }.recoverCatching { err ->
                val clean = when (err.message) {
                    "AUTH_999999" -> "联通登录态已过期，请刷新账号或重新登录后再查已订业务"
                    "NON_JSON" -> "联通已订业务接口未返回有效数据（建议用联通 App 验证码/密码登录获取完整权限）"
                    else -> err.message ?: "查询已订业务失败"
                }
                throw IllegalStateException(clean)
            }
        }
    }
}
