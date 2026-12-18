package com.iosflow.monitor.network

import com.iosflow.monitor.data.FlowCalculator
import com.iosflow.monitor.model.BucketCategory
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.FlowSnapshot
import com.iosflow.monitor.model.SubPackageItem
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Multi-schema China Mobile generic JSON parser (`touch.10086.cn`, `20085`, `20062`, `20066`,
 * and captured XHR payloads) plus unified [FlowSnapshot] normalization.
 */
internal object CmccGenericFlowParser {

    private fun isLikelySubPackTitle(candidate: String): Boolean {
        return candidate.contains("流量包") ||
            candidate.contains("赠予流量") ||
            candidate.contains("赠送流量") ||
            candidate.contains("专用套餐")
    }

    fun extractPackageNameFromJson(root: JSONObject): String {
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

    fun extractMobileFlowFromJson(root: JSONObject, is20085Schema: Boolean = false): MobileClient.ParsedMobileData {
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
                    optText(flowSummary, "resourcesCode", "resCode", "resType", "flowType"),
                    is20085Schema = is20085Schema
                )

            if (hasFlowKeys || hasResSummaryKeys) {
                val unit = optText(flowSummary, "unit", "unitCode", "flowUnit", "unitName", "measureUnit")
                val uMb = parseMobileTrafficToMb(
                    firstPresentValue(flowSummary, "flowUsed", "usedFlow", "gprsUsed", "useFlow", "usedRes"),
                    unit,
                    is20085Schema = is20085Schema
                )
                val rMb = parseMobileTrafficToMb(
                    firstPresentValue(flowSummary, "flowRemain", "remainFlow", "surplusFlow", "gprsRemain", "leftFlow", "remainRes", "validRes"),
                    unit,
                    is20085Schema = is20085Schema
                )
                val tMb = parseMobileTrafficToMb(
                    firstPresentValue(flowSummary, "flowTotal", "totalFlow", "allFlow", "gprsTotal", "totalRes"),
                    unit,
                    is20085Schema = is20085Schema
                )
                if (uMb >= 0 && summaryUsed < 0) summaryUsed = uMb
                if (!FlowCalculator.isNumericUnlimitedTrafficSentinel(tMb, rMb)) {
                    if (rMb >= 0 && summaryRemain < 0) summaryRemain = rMb
                    if (tMb >= 0 && summaryTotal < 0) summaryTotal = tMb
                }
            }

            val arrayKeys = listOf(
                "arr", "secResourcesInfo", "resourcesInfo",
                "planRemain", "newPlanRemainList", "resources", "subResources",
                "flowList", "flowInfoList", "items", "itemList", "resList",
                "detailList", "flowDetailList", "mealList", "packageList"
            )
            for (k in arrayKeys) {
                val arr = obj.optJSONArray(k) ?: continue
                parseMobileResourceArray(arr, items, is20085Schema = is20085Schema)
            }

            obj.optJSONArray("curPlanTotalList")?.let { arr ->
                parseMobileResourceArray(arr, curPlanTotalItems, is20085Schema = is20085Schema)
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
            if (obj.has("secResourcesInfo") || obj.has("secResInfos")) continue
            val vTitle = optText(obj, "resConName", "resName", "secResourcesName", "resourcesName")
            if (vTitle.contains("视频") || vTitle.contains("可视")) continue
            if (obj.optString("resCode") == "01" ||
                optText(obj, "unit", "unitCode") in setOf("01", "1") ||
                (vTitle.contains("语音") || vTitle.contains("通话"))
            ) {
                val vMin = CmccShopParser.parseMobileVoiceMinutes(obj.optJSONObject("resConInfo") ?: obj)
                if (vMin >= 0.0) {
                    voiceAccum[0] = if (voiceAccum[0] < 0.0) vMin else voiceAccum[0] + vMin
                }
            }
        }
        if (voiceAccum[0] < 0.0 && (items.isNotEmpty() || summaryRemain >= 0.0 || summaryUsed >= 0.0)) {
            voiceAccum[0] = 0.0
        }

        val balFallback = MobileClient.parseShopBalanceTextInternal(root)
        val ptsFallback = MobileClient.parseShopPointsTextInternal(root)

        return MobileClient.ParsedMobileData(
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
        fallbackTitle: String = "",
        is20085Schema: Boolean = false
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

            val nonFlowUnits = if (is20085Schema) CmccPlanRemainParser.NON_FLOW_UNITS else setOf("01", "1", "02", "2", "06", "6")
            if (ownResCodeLower in setOf("01", "02", "03", "05", "06", "voice", "call", "sms", "mms", "wlan", "point", "fee") ||
                ownUnit.trim() in nonFlowUnits ||
                FlowCalculator.isNonTrafficUnit(ownUnit) ||
                (ownTitle.isNotBlank() && FlowCalculator.isNonTrafficResourceTitle(ownTitle))
            ) {
                continue
            }

            val nestedKeys = listOf(
                "arr", "resourcesInfo", "secResourcesInfo", "resConInfo",
                "resources", "subResources", "items", "itemList", "flowList", "details", "resList"
            )
            val beforeNestedCount = out.size
            for (nk in nestedKeys) {
                val sub = obj.optJSONArray(nk)
                if (sub != null && sub.length() > 0) {
                    parseMobileResourceArray(sub, out, ownTitle, is20085Schema = is20085Schema)
                }
            }
            if (out.size > beforeNestedCount) continue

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

            if (!isDataTrafficResource(title, unitCode, resCode, is20085Schema = is20085Schema)) continue

            var usedMb = parseMobileTrafficToMb(usedRaw, unitCode, is20085Schema = is20085Schema)
            var remainMb = parseMobileTrafficToMb(remainRaw, unitCode, is20085Schema = is20085Schema)
            var totalMb = parseMobileTrafficToMb(totalRaw, unitCode, is20085Schema = is20085Schema)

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

    private fun isDataTrafficResource(
        title: String,
        unitCode: String,
        resCode: String,
        is20085Schema: Boolean = false
    ): Boolean {
        val u = unitCode.trim().lowercase(Locale.ROOT)
        val nonDataUnits = if (is20085Schema) CmccPlanRemainParser.NON_FLOW_UNITS else setOf("01", "1", "02", "2", "06", "6")
        if (u in nonDataUnits || FlowCalculator.isNonTrafficUnit(u)) {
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

        val dataUnits = if (is20085Schema) setOf("03", "3", "04", "4") else setOf("03", "3", "04", "4", "05", "5")
        if (u in dataUnits ||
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

    fun isUnlimitedMobileItem(
        title: String,
        resCode: String,
        obj: JSONObject,
        totalMb: Double,
        remainMb: Double
    ): Boolean {
        val flag = optText(obj, "isUnlimited", "unlimited", "unlimitedFlag")
        if (flag == "1" || flag.equals("true", ignoreCase = true)) return true
        val unLimitType = optText(obj, "unLimitType")
        val planType = optText(obj, "plantype", "planType")
        if (unLimitType == "02" || planType == "03") return true
        if (FlowCalculator.isNumericUnlimitedTrafficSentinel(totalMb, remainMb)) return true
        val hasFiniteCap = totalMb > 0.0
        return FlowCalculator.isUnlimitedTitleForQuota("$title $resCode", hasFiniteCap = hasFiniteCap)
    }

    fun classifyMobileCategory(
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

            text.contains("套餐外") || text.contains("套外") || text.contains("超套") -> BucketCategory.OUT_OF_PLAN

            isUnlimited -> BucketCategory.UNLIMITED
            title.contains("通用") -> BucketCategory.DOMESTIC

            text.contains("省内") || text.contains("本地") || text.contains("校园") ||
                text.contains("区域") || text.contains("闲时") || text.contains("夜间") -> BucketCategory.PROVINCE

            text.contains("日租") || text.contains("日包") || text.contains("小时") -> BucketCategory.DAILY_RENT

            else -> BucketCategory.DOMESTIC
        }
    }

    fun parseMobileTrafficToMb(
        value: Any?,
        unitHint: String?,
        is20085Schema: Boolean = false
    ): Double {
        if (value == null || value === JSONObject.NULL) return -1.0
        val rawStr = value.toString().trim()
        if (rawStr.isEmpty() || rawStr.equals("null", ignoreCase = true) || rawStr == "--" || rawStr.equals("N", ignoreCase = true)) {
            return -1.0
        }
        if (FlowCalculator.isNonTrafficUnit(rawStr)) return -1.0

        val upper = rawStr.uppercase(Locale.ROOT)
        val numMatch = Regex("[-+]?\\d+(?:\\.\\d+)?").find(upper) ?: return -1.0
        val num = numMatch.value.toDoubleOrNull() ?: return -1.0
        if (num < 0.0) return -1.0

        return when {
            upper.contains("TB") || upper.endsWith("T") -> num * 1024.0 * 1024.0
            upper.contains("GB") || upper.endsWith("G") -> num * 1024.0
            upper.contains("MB") || upper.endsWith("M") -> num
            upper.contains("KB") || upper.endsWith("K") -> num / 1024.0
            upper.endsWith("B") -> num / (1024.0 * 1024.0)
            else -> {
                val hint = unitHint?.trim()?.uppercase(Locale.ROOT).orEmpty()
                if (is20085Schema) {
                    when {
                        hint.contains("TB") || hint == "T" -> num * 1024.0 * 1024.0
                        hint.contains("GB") || hint == "G" || hint == "04" || hint == "4" -> num * 1024.0
                        hint.contains("MB") || hint == "M" || hint == "03" || hint == "3" -> num
                        hint.contains("KB") || hint == "K" -> num / 1024.0
                        else -> num
                    }
                } else {
                    when {
                        hint.contains("TB") || hint == "T" -> num * 1024.0 * 1024.0
                        hint.contains("GB") || hint == "G" || hint == "05" || hint == "5" -> num * 1024.0
                        hint.contains("MB") || hint == "M" || hint == "04" || hint == "4" -> num
                        hint.contains("KB") || hint == "K" || hint == "03" || hint == "3" -> num / 1024.0
                        else -> num
                    }
                }
            }
        }
    }

    fun buildSnapshot(
        accountId: String,
        parsed: MobileClient.ParsedMobileData,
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
                    it.category == BucketCategory.DAILY_RENT ||
                    (it.category == BucketCategory.OUT_OF_PLAN && !it.title.contains("国际") && !it.title.contains("漫游")) ||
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
        val itemsQuota = meteredItems.filter { it.category != BucketCategory.OUT_OF_PLAN }.sumOf { it.totalMb }

        val totalUsed = if (items.isNotEmpty() && itemsUsed > 0.0) itemsUsed
        else if (parsed.summaryUsedMb >= 0.0) max(0.0, parsed.summaryUsedMb)
        else itemsUsed

        val safeSummaryRemain = if (FlowCalculator.isNumericUnlimitedTrafficSentinel(parsed.summaryTotalMb, parsed.summaryRemainMb)) -1.0 else parsed.summaryRemainMb
        val safeSummaryTotal = if (FlowCalculator.isNumericUnlimitedTrafficSentinel(parsed.summaryTotalMb, parsed.summaryRemainMb)) -1.0 else parsed.summaryTotalMb

        val totalRemain = when {
            meteredItems.isNotEmpty() && (itemsRemain > 0.0 || safeSummaryRemain < 0.0) -> itemsRemain
            items.isNotEmpty() && meteredItems.isEmpty() -> 0.0
            safeSummaryRemain >= 0.0 -> max(0.0, safeSummaryRemain)
            else -> itemsRemain
        }

        val totalQuota = when {
            itemsQuota > 0.0 -> max(itemsQuota, totalUsed + totalRemain)
            items.isNotEmpty() && meteredItems.isEmpty() -> totalUsed
            safeSummaryTotal >= 0.0 -> max(safeSummaryTotal, totalUsed + totalRemain)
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

    fun mergeUniqueItems(target: MutableList<SubPackageItem>, additions: List<SubPackageItem>) {
        val existingKeys = target.mapTo(HashSet()) {
            "${it.title.trim()}|${it.category}|${it.usedMb.roundToInt()}|${it.remainMb.roundToInt()}"
        }
        for (item in additions) {
            val key = "${item.title.trim()}|${item.category}|${item.usedMb.roundToInt()}|${item.remainMb.roundToInt()}"
            if (key !in existingKeys) {
                target += item
                existingKeys += key
            }
        }
    }

    fun collectObjects(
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

    fun optText(obj: JSONObject, vararg keys: String): String {
        for (k in keys) {
            if (!obj.has(k) || obj.isNull(k)) continue
            val v = obj.opt(k)?.toString()?.trim().orEmpty()
            if (v.isNotEmpty() && !v.equals("null", ignoreCase = true)) {
                return v
            }
        }
        return ""
    }

    fun firstPresentValue(obj: JSONObject, vararg keys: String): Any? {
        for (k in keys) {
            if (!obj.has(k) || obj.isNull(k)) continue
            val v = obj.opt(k)
            if (v != null && !v.toString().trim().equals("null", ignoreCase = true)) {
                return v
            }
        }
        return null
    }

    fun round2(v: Double): Double = (v * 100.0).roundToLong() / 100.0
}
