package com.iosflow.monitor.network

import com.iosflow.monitor.data.FlowCalculator
import com.iosflow.monitor.model.BucketCategory
import com.iosflow.monitor.model.SubPackageItem
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * China Mobile `shop.10086.cn` `data.outParam` AES-128-CBC decryptor & `planbal` structured flow/voice parser.
 */
internal object CmccShopParser {

    private const val SHOP_AES_KEY = "043AOQGK6ykklyZA"

    private fun round4(v: Double): Double = (v * 10000.0).roundToLong() / 10000.0

    fun decryptShopOutParam(root: JSONObject): Any? {
        val dataObj = root.optJSONObject("data")
        val outParam = dataObj?.optString("outParam", "")?.takeIf { it.isNotBlank() }
            ?: root.optString("outParam", "").takeIf { it.isNotBlank() }
            ?: return null

        return try {
            val innerText = String(Base64.getMimeDecoder().decode(outParam), Charsets.UTF_8)
                .replace(Regex("\\s+"), "")
            if (innerText.isBlank()) return null

            val jsonText = CarrierCrypto.aesCbcDecryptB64(innerText, SHOP_AES_KEY, SHOP_AES_KEY)
                ?.trim()
                ?.takeIf { it.startsWith("{") || it.startsWith("[") }
                ?: innerText.takeIf { it.startsWith("{") || it.startsWith("[") }
                ?: return null

            JSONTokener(jsonText).nextValue()
        } catch (_: Exception) {
            null
        }
    }

    fun extractShopPackageName(obj: JSONObject): String {
        val curPlanName = MobileClient.optTextInternal(obj, "curPlanName", "mainProdName", "planName", "mealName")
        val brandName = MobileClient.optTextInternal(obj, "brandName")
        return when {
            brandName.isNotBlank() && curPlanName.isNotBlank() && !curPlanName.contains(brandName) ->
                "$brandName · $curPlanName"
            curPlanName.isNotBlank() -> curPlanName
            else -> ""
        }
    }

    fun parseShopPlanBalJson(decrypted: Any, packageNameHint: String): MobileClient.ParsedMobileData {
        val rootArray: JSONArray = when (decrypted) {
            is JSONArray -> decrypted
            is JSONObject -> {
                decrypted.optJSONArray("planRemain")
                    ?: decrypted.optJSONArray("arr")
                    ?: JSONArray().put(decrypted)
            }
            else -> return MobileClient.ParsedMobileData(packageNameHint, emptyList(), -1.0, -1.0, -1.0)
        }

        val items = mutableListOf<SubPackageItem>()
        var totalVoiceRemain = -1.0

        for (i in 0 until rootArray.length()) {
            val section = rootArray.optJSONObject(i) ?: continue
            val sectionType = MobileClient.optTextInternal(section, "type")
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

        return MobileClient.ParsedMobileData(
            packageName = packageNameHint,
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
            val mealName = MobileClient.optTextInternal(mealObj, "mealName", "planName", "offerName").trim()
            val resInfos = mealObj.optJSONArray("resInfos") ?: continue

            for (j in 0 until resInfos.length()) {
                val resObj = resInfos.optJSONObject(j) ?: continue
                val resCode = MobileClient.optTextInternal(resObj, "resCode", "resourcesCode").trim()
                val resUnit = MobileClient.optTextInternal(resObj, "unit", "unitCode", "unitName", "measureUnit").trim()
                val topResName = MobileClient.optTextInternal(resObj, "resConName", "resName", "resourcesName").trim()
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
                        val secResCode = MobileClient.optTextInternal(sec, "resCode", "resourcesCode").trim()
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
                        val rawConName = MobileClient.optTextInternal(sec, "resConName", "resName", "secResourcesName")
                        val secUnit = MobileClient.optTextInternal(sec, "unit", "unitCode", "unitName", "measureUnit").ifBlank { resUnit }
                        val conInfo = sec.optJSONObject("resConInfo") ?: sec
                        addShopMealItem(mealName, rawConName, conInfo, out, secUnit, resCode.ifBlank { secResCode })
                    }
                } else {
                    val rawConName = MobileClient.optTextInternal(resObj, "resConName", "resName", "secResourcesName")
                    val conInfo = resObj.optJSONObject("resConInfo") ?: resObj
                    addShopMealItem(mealName, rawConName, conInfo, out, resUnit, resCode)
                }
            }
        }
        return if (sawVoice) voiceRemainAcc else -1.0
    }

    fun parseMobileVoiceMinutes(conInfo: JSONObject): Double {
        val balRaw = MobileClient.firstPresentValueInternal(
            conInfo,
            "balMeal", "remainRes", "validRes", "remain", "surplus",
            "leftRes", "canUse", "remained", "voiceRemain"
        ) ?: return -1.0
        val str = balRaw.toString().trim()
        if (str.isEmpty() || str.equals("null", ignoreCase = true) || str == "--") return -1.0
        val numMatch = Regex("[-+]?\\d+(?:\\.\\d+)?").find(str) ?: return -1.0
        val num = numMatch.value.toDoubleOrNull() ?: return -1.0
        if (num < 0.0) return -1.0
        val unit = MobileClient.optTextInternal(conInfo, "unit", "unitCode").ifBlank { "01" }
        val mins = when {
            str.contains("秒") -> num / 60.0
            str.contains("小时") -> num * 60.0
            unit in setOf("01", "1") || unit.contains("分") || unit.contains("min", ignoreCase = true) -> num
            else -> num
        }
        return if (mins >= 99_999.0) -1.0 else mins
    }

    private fun addShopMealItem(
        mealName: String,
        rawConName: String,
        conInfo: JSONObject,
        out: MutableList<SubPackageItem>,
        parentUnit: String = "",
        effectiveResCode: String = ""
    ) {
        val useRaw = MobileClient.firstPresentValueInternal(conInfo, "useMeal", "usedRes", "use")
        val balRaw = MobileClient.firstPresentValueInternal(conInfo, "balMeal", "remainRes", "remain")
        val totalRaw = MobileClient.firstPresentValueInternal(conInfo, "totalMeal", "totalRes", "total")
        if (useRaw == null && balRaw == null && totalRaw == null) return

        val unit = MobileClient.optTextInternal(conInfo, "unit", "unitCode", "unitName", "measureUnit")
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
        val balStr = balRaw?.toString()?.trim().orEmpty()
        val totalNumeric = totalStr.toDoubleOrNull()
        val nonNumericUnlimited = listOf(totalStr, balStr).any { s ->
            s.equals("N", ignoreCase = true) ||
                s.contains("不限") ||
                s.contains("无限") ||
                (s.isNotBlank() && s != "--" && !s.equals("null", true) &&
                    s.toDoubleOrNull() == null &&
                    !s.contains("MB", true) && !s.contains("GB", true) &&
                    !s.contains("KB", true) && !s.contains("TB", true))
        }

        var usedMb = MobileClient.parseMobileTrafficToMbInternal(useRaw, unit)
        var remainMb = MobileClient.parseMobileTrafficToMbInternal(balRaw, unit)
        var totalMb = MobileClient.parseMobileTrafficToMbInternal(totalRaw, unit)

        val isUnlimited = nonNumericUnlimited ||
            (totalNumeric == null && totalMb < 0.0 && remainMb < 0.0 && FlowCalculator.isUnlimitedTitleForQuota(displayTitle, hasFiniteCap = false)) ||
            MobileClient.isUnlimitedMobileItemInternal(displayTitle, effectiveResCode, conInfo, totalMb, remainMb)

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

        val endDate = cleanShopEndDate(MobileClient.optTextInternal(conInfo, "expireDate", "endDate", "validDate"))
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

        out += SubPackageItem(
            title = displayTitle,
            category = category,
            usedMb = round4(usedMb),
            remainMb = round4(remainMb),
            totalMb = round4(totalMb),
            isUnlimited = isUnlimited,
            endDate = endDate
        )
    }

    fun parseShopOutOfPlanArray(arr: JSONArray, out: MutableList<SubPackageItem>) {
        for (i in 0 until arr.length()) {
            val section = arr.optJSONObject(i) ?: continue
            val code = MobileClient.optTextInternal(section, "code")
            if (code.isNotBlank() && code != "04") continue
            val sources = section.optJSONArray("sources") ?: continue
            for (j in 0 until sources.length()) {
                val src = sources.optJSONObject(j) ?: continue
                val unit = MobileClient.optTextInternal(src, "unit").ifBlank { "03" }
                if (unit.trim() in setOf("01", "1", "02", "2", "06", "6") || FlowCalculator.isNonTrafficUnit(unit)) continue
                val usageMb = MobileClient.parseMobileTrafficToMbInternal(
                    MobileClient.firstPresentValueInternal(src, "usageAmount"),
                    unit
                )
                if (usageMb <= 0.0) continue

                val classify = MobileClient.optTextInternal(src, "classify")
                val label = when (classify) {
                    "03" -> "套餐外国际流量"
                    else -> "套餐外国内流量"
                }
                out += SubPackageItem(
                    title = label,
                    category = BucketCategory.OUT_OF_PLAN,
                    usedMb = round4(usageMb),
                    remainMb = 0.0,
                    totalMb = 0.0,
                    isUnlimited = false
                )
            }
        }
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
}
