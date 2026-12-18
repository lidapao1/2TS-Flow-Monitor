package com.iosflow.monitor.network

import com.iosflow.monitor.data.FlowCalculator
import com.iosflow.monitor.model.BucketCategory
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.model.FlowSnapshot
import com.iosflow.monitor.model.SubPackageItem
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure JSON parser and snapshot builder for China Telecom App v1, App v2, H5, and captured XHR payloads.
 */
internal object TelecomFlowParser {

    internal data class ParsedTelecomData(
        val packageName: String,
        val items: List<SubPackageItem>,
        val summaryUsedMb: Double,
        val summaryRemainMb: Double,
        val summaryTotalMb: Double,
        val balanceText: String = "-",
        val voiceText: String = "-",
        val pointsText: String = "-"
    )

    internal fun formatVoiceMinutesOrUnlimited(minutes: Double): String {
        return when {
            minutes < 0.0 || minutes >= 99_999.0 -> "-"
            else -> "${minutes.roundToInt()}分钟"
        }
    }

    internal fun parseCapturedExtraJson(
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

    internal fun parseTelecomV2UserPackage(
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
                    if (vRem != null && vRem in 0.0..99_998.9) {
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
                        if (vRem != null && vRem in 0.0..99_998.9) {
                            voiceRemainMins = if (voiceRemainMins < 0.0) vRem else voiceRemainMins + vRem
                        }
                    }
                    continue
                }

                val displayName = when {
                    subOfferName.isNotBlank() && subResName.isNotBlank() &&
                        subResName != subOfferName &&
                        (subResName.contains("定向") || subResName.contains("专属") || subResName.contains("免流") ||
                            subResName.contains("省内") || subResName.contains("日租") || subResName.contains("闲时") ||
                            subResName.contains("结转") || subResName.contains("共享")) &&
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

    internal fun extractTelecomAppFlow(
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
                voiceNum != null -> formatVoiceMinutesOrUnlimited(voiceNum)
                voiceClean.contains("不限") -> "不限量"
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

            val flowList = flowInfo.optJSONArray("flowList") ?: dataObj.optJSONArray("flowList")
            if (flowList != null) {
                for (i in 0 until flowList.length()) {
                    val itemObj = flowList.optJSONObject(i) ?: continue
                    parseTelecomFlowListItem(itemObj)?.let { item ->
                        mergeUniqueItems(items, listOf(item))
                    }
                }
            }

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

    internal fun extractTelecomFlowFromJson(root: JSONObject, defaultUnitIsKb: Boolean): ParsedTelecomData {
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
                        voiceText = formatVoiceMinutesOrUnlimited(num)
                    } else if (clean.contains("不限")) {
                        voiceText = "不限量"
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
                    if (rawNum != null && rawNum in 0.0..99_998.9) {
                        voiceMinSum = if (voiceMinSum < 0.0) rawNum else voiceMinSum + rawNum
                    }
                }
            }
            if (voiceMinSum >= 0.0) {
                voiceText = "${voiceMinSum.toInt()}分钟"
            }
        }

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

    internal fun buildSnapshot(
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
        else max(0.0, summaryUsedMb).takeIf { summaryUsedMb >= 0 } ?: itemsUsed

        val safeSummaryRemain = if (FlowCalculator.isNumericUnlimitedTrafficSentinel(summaryQuotaMb, summaryRemainMb)) -1.0 else summaryRemainMb
        val safeSummaryQuota = if (FlowCalculator.isNumericUnlimitedTrafficSentinel(summaryQuotaMb, summaryRemainMb)) -1.0 else summaryQuotaMb

        val totalRemain = when {
            meteredItems.isNotEmpty() && (itemsRemain > 0.0 || safeSummaryRemain < 0.0) -> itemsRemain
            items.isNotEmpty() && meteredItems.isEmpty() -> 0.0
            safeSummaryRemain >= 0.0 -> max(0.0, safeSummaryRemain)
            else -> itemsRemain
        }

        val totalQuota = when {
            itemsQuota > 0.0 -> max(itemsQuota, totalUsed + totalRemain)
            items.isNotEmpty() && meteredItems.isEmpty() -> totalUsed
            safeSummaryQuota >= 0.0 -> max(safeSummaryQuota, totalUsed + totalRemain)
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

    internal fun mergeUniqueItems(target: MutableList<SubPackageItem>, additions: List<SubPackageItem>) {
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

    internal fun optText(obj: JSONObject, vararg keys: String): String {
        for (k in keys) {
            if (!obj.has(k) || obj.isNull(k)) continue
            val v = obj.opt(k)?.toString()?.trim().orEmpty()
            if (v.isNotEmpty() && !v.equals("null", ignoreCase = true)) {
                return v
            }
        }
        return ""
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

        val hasTitleFields = optText(obj, "leftTitle").isNotBlank() || leftTitleHh.isNotBlank() ||
            optText(obj, "rightTitle").isNotBlank() || rightTitleHh.isNotBlank()

        if (!hasTitleFields) {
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
        val remainOrTotalMb = parseTitleSideToMb(remainNumStr, remainLabel, endUnit)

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

            if (isVoiceOrSmsItem(ownResName, unitText, resType, ratableType) ||
                (!ownResName.contains("流量") && !ownResName.contains("免流") &&
                    isVoiceOrSmsItem(ownTitle, unitText, resType, ratableType))
            ) {
                continue
            }

            val nestedKeys = listOf("fluxList", "flowList", "items", "resources", "subItems", "details", "ratableResources", "productInfos")
            val beforeNestedCount = out.size
            for (nk in nestedKeys) {
                val subArr = itemObj.optJSONArray(nk)
                if (subArr != null && subArr.length() > 0) {
                    parsePackageArray(subArr, defaultUnitIsKb, out)
                }
            }
            if (out.size > beforeNestedCount) continue

            val title = ownTitle.ifBlank { "流量包" }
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
                if (d >= 500_000.0) return "KB"
            }
        }
        return ""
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
        val flag = optText(obj, "isUnlimited", "unlimited", "infiniteFlag")
        if (flag == "1" || flag.equals("true", ignoreCase = true)) return true
        if (FlowCalculator.isNumericUnlimitedTrafficSentinel(totalMb, remainMb)) return true
        val hasFiniteCap = totalMb > 0.0
        return FlowCalculator.isUnlimitedTitleForQuota("$title $resType", hasFiniteCap = hasFiniteCap)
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

            text.contains("套餐外") || text.contains("套外") || text.contains("超套") -> BucketCategory.OUT_OF_PLAN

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
        if (FlowCalculator.isNonTrafficUnit(rawStr)) return -1.0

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
}
