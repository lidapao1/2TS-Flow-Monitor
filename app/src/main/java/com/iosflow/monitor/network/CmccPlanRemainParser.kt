package com.iosflow.monitor.network

import com.iosflow.monitor.data.FlowCalculator
import com.iosflow.monitor.model.BucketCategory
import com.iosflow.monitor.model.SubPackageItem
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * China Mobile Official `newPlanRemainQry` (`20085` unit schema) structured flow & voice parser,
 * shared across China Mobile App 12.5.6 (`clientaccess.10086.cn`) and WeChat H5 Gateway (`h.app.coc.10086.cn`).
 *
 * Official unit table (Module 58735):
 * - `01` = 分钟, `02` = 条, `03` = MB, `04` = GB, `05` = 次, `06` = 天
 */
internal object CmccPlanRemainParser {

    val NON_FLOW_UNITS = setOf("01", "1", "02", "2", "05", "5", "06", "6")
    private val EXPLICIT_NON_FLOW_CODES = setOf("01", "02", "05", "06", "voice", "call", "sms", "mms", "point", "fee")

    private fun round4(v: Double): Double = (v * 10000.0).roundToLong() / 10000.0

    fun parseUnitAmountToMb(rawVal: Any?, unitCode: String): Double {
        if (rawVal == null) return -1.0
        val str = when (rawVal) {
            is JSONObject -> MobileClient.optTextInternal(rawVal, "value", "num", "amount")
            else -> rawVal.toString().trim()
        }
        if (str.isEmpty() || str.equals("null", ignoreCase = true) || str == "--" || str.equals("N", ignoreCase = true)) {
            return -1.0
        }
        if (FlowCalculator.isNonTrafficUnit(str)) return -1.0
        val effectiveUnit = when {
            rawVal is JSONObject && MobileClient.optTextInternal(rawVal, "unit").isNotBlank() ->
                MobileClient.optTextInternal(rawVal, "unit")
            else -> unitCode
        }.trim().uppercase(Locale.ROOT)
        if (effectiveUnit in NON_FLOW_UNITS || FlowCalculator.isNonTrafficUnit(effectiveUnit)) {
            return -1.0
        }
        val numMatch = Regex("[-+]?\\d+(?:\\.\\d+)?").find(str) ?: return -1.0
        val num = numMatch.value.toDoubleOrNull() ?: return -1.0
        if (num < 0.0) return -1.0
        val upperStr = str.uppercase(Locale.ROOT)
        return when {
            upperStr.endsWith("TB") || effectiveUnit == "TB" -> num * 1024.0 * 1024.0
            upperStr.endsWith("GB") || upperStr.endsWith("G") || effectiveUnit == "04" || effectiveUnit == "GB" || effectiveUnit == "G" -> num * 1024.0
            upperStr.endsWith("KB") || upperStr.endsWith("K") || effectiveUnit == "KB" || effectiveUnit == "K" -> num / 1024.0
            upperStr.endsWith("MB") || upperStr.endsWith("M") || effectiveUnit == "03" || effectiveUnit == "MB" || effectiveUnit == "M" -> num
            else -> num
        }
    }

    private fun resolveFlowTypeLabel(flowType: String): String = when (flowType.trim()) {
        "0" -> "国内通用流量"
        "1" -> "国内定向流量"
        "2" -> "国内其他流量"
        "3" -> "WLAN流量"
        else -> flowType.trim()
    }

    private fun resolveFlowCategory(title: String, flowType: String, isUnlimited: Boolean): BucketCategory {
        val ft = flowType.trim()
        if (title.contains("定向") || title.contains("专属") || title.contains("免流")) return BucketCategory.DIRECT
        if (ft == "1" && !title.contains("通用")) return BucketCategory.DIRECT
        val base = MobileClient.classifyMobileCategoryInternal(title, ft, isUnlimited)
        if (base == BucketCategory.DIRECT || base == BucketCategory.PUBLIC_FREE || base == BucketCategory.OUT_OF_PLAN) {
            return base
        }
        if (isUnlimited) return BucketCategory.UNLIMITED
        return base
    }

    fun parsePlanRemainRows(rspBody: JSONObject, out: MutableList<SubPackageItem>): Double {
        val qryRes = rspBody.optJSONObject("newPlanRemainQryRes") ?: rspBody
        val listSections = mutableListOf<JSONObject>()
        when (val listNode = qryRes.opt("planRemianFlowListRes")) {
            is JSONObject -> listSections += listNode
            is JSONArray -> {
                for (sIdx in 0 until listNode.length()) {
                    listNode.optJSONObject(sIdx)?.let { listSections += it }
                }
            }
        }

        val added = mutableListOf<SubPackageItem>()
        for (section in listSections) {
            val sectionUnit = MobileClient.optTextInternal(section, "unit")
            val rows = section.optJSONArray("planRemianFlowRes") ?: continue
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val flowType = MobileClient.optTextInternal(row, "flowtype", "flowType", "resourcesCode")
                if (flowType.trim() == "3") continue
                val rowResCode = MobileClient.optTextInternal(row, "resourcesCode", "resCode", "resType").trim().lowercase(Locale.ROOT)
                if (rowResCode in EXPLICIT_NON_FLOW_CODES) continue
                val groupUnit = MobileClient.optTextInternal(row, "unit").ifBlank { sectionUnit }
                val groupDesc = MobileClient.optTextInternal(
                    row,
                    "mealTypeDesc", "flowTypeDesc", "flowName", "secResourcesName", "resourcesName", "resName", "mealName"
                )
                val defaultGroupLabel = resolveFlowTypeLabel(flowType).ifBlank { "移动套餐流量" }

                val countBeforeGroup = added.size
                val planInfoArr = row.optJSONArray("planRemianFlowInfoRes")
                if (planInfoArr != null && planInfoArr.length() > 0) {
                    for (pIdx in 0 until planInfoArr.length()) {
                        val planObj = planInfoArr.optJSONObject(pIdx) ?: continue
                        val planName = MobileClient.optTextInternal(planObj, "planName", "mealName", "resName")
                        val planUnit = MobileClient.optTextInternal(planObj, "unit").ifBlank { groupUnit }
                        val flowInfoArr = planObj.optJSONArray("flowInfoRes")
                        if (flowInfoArr != null && flowInfoArr.length() > 0) {
                            for (fIdx in 0 until flowInfoArr.length()) {
                                val flowObj = flowInfoArr.optJSONObject(fIdx) ?: continue
                                val flowName = MobileClient.optTextInternal(flowObj, "flowName", "resName", "title")
                                val leafTitle = when {
                                    planName.isNotBlank() && flowName.isNotBlank() && flowName != planName -> "$planName · $flowName"
                                    planName.isNotBlank() -> planName
                                    flowName.isNotBlank() -> flowName
                                    groupDesc.isNotBlank() -> groupDesc
                                    else -> defaultGroupLabel
                                }
                                val leafUnit = MobileClient.optTextInternal(flowObj, "unit").ifBlank { planUnit }
                                val flowResCode = MobileClient.optTextInternal(flowObj, "resourcesCode", "resCode", "resType").trim().lowercase(Locale.ROOT)
                                val flowHasTrafficWord = flowName.contains("流量") || flowName.contains("免流")
                                if (leafUnit.trim() in NON_FLOW_UNITS ||
                                    FlowCalculator.isNonTrafficUnit(leafUnit) ||
                                    flowResCode in EXPLICIT_NON_FLOW_CODES ||
                                    FlowCalculator.isNonTrafficResourceTitle(flowName) ||
                                    FlowCalculator.isNonTrafficResourceTitle(leafTitle) ||
                                    (!flowHasTrafficWord && FlowCalculator.isNonTrafficResourceTitle(planName))
                                ) {
                                    continue
                                }
                                val totalRaw = MobileClient.firstPresentValueInternal(flowObj, "totalRes", "flowSumNum")
                                val usedRaw = MobileClient.firstPresentValueInternal(flowObj, "usedRes", "flowUsdNum")
                                val remainRaw = MobileClient.firstPresentValueInternal(flowObj, "remainRes", "flowRemainNum")
                                val unlimitedToken = listOf(totalRaw, remainRaw).any {
                                    it?.toString()?.trim().equals("N", ignoreCase = true)
                                }
                                val totalMbRaw = parseUnitAmountToMb(totalRaw, leafUnit)
                                val usedMbRaw = parseUnitAmountToMb(usedRaw, leafUnit)
                                val remainMbRaw = parseUnitAmountToMb(remainRaw, leafUnit)
                                if (totalMbRaw < 0.0 && usedMbRaw < 0.0 && remainMbRaw < 0.0 && !unlimitedToken) continue
                                val usedMb = usedMbRaw.coerceAtLeast(0.0)
                                val totalMb = if (totalMbRaw >= 0.0) totalMbRaw else 0.0
                                val remainMb = when {
                                    unlimitedToken -> 0.0
                                    remainMbRaw >= 0.0 -> remainMbRaw
                                    totalMb > 0.0 -> max(0.0, totalMb - usedMb)
                                    else -> 0.0
                                }
                                val isUnlimited = unlimitedToken || MobileClient.isUnlimitedMobileItemInternal(leafTitle, flowType, flowObj, totalMb, remainMb)
                                val cat = resolveFlowCategory(leafTitle, flowType, isUnlimited)
                                added += SubPackageItem(
                                    title = leafTitle,
                                    category = cat,
                                    usedMb = round4(usedMb),
                                    remainMb = round4(if (isUnlimited) 0.0 else remainMb),
                                    totalMb = round4(if (isUnlimited) usedMb else max(totalMb, usedMb + remainMb)),
                                    isUnlimited = isUnlimited
                                )
                            }
                        } else {
                            val planTitle = planName.ifBlank { groupDesc }.ifBlank { defaultGroupLabel }
                            val planResCode = MobileClient.optTextInternal(planObj, "resourcesCode", "resCode", "resType").trim().lowercase(Locale.ROOT)
                            if (planUnit.trim() in NON_FLOW_UNITS ||
                                FlowCalculator.isNonTrafficUnit(planUnit) ||
                                planResCode in EXPLICIT_NON_FLOW_CODES ||
                                FlowCalculator.isNonTrafficResourceTitle(planName) ||
                                FlowCalculator.isNonTrafficResourceTitle(planTitle)
                            ) {
                                continue
                            }
                            val totalRaw = MobileClient.firstPresentValueInternal(planObj, "totalRes", "flowSumNum")
                            val usedRaw = MobileClient.firstPresentValueInternal(planObj, "usedRes", "flowUsdNum")
                            val remainRaw = MobileClient.firstPresentValueInternal(planObj, "remainRes", "flowRemainNum")
                            val unlimitedToken = listOf(totalRaw, remainRaw).any {
                                it?.toString()?.trim().equals("N", ignoreCase = true)
                            }
                            val totalMbRaw = parseUnitAmountToMb(totalRaw, planUnit)
                            val usedMbRaw = parseUnitAmountToMb(usedRaw, planUnit)
                            val remainMbRaw = parseUnitAmountToMb(remainRaw, planUnit)
                            if (totalMbRaw < 0.0 && usedMbRaw < 0.0 && remainMbRaw < 0.0 && !unlimitedToken) continue
                            val usedMb = usedMbRaw.coerceAtLeast(0.0)
                            val totalMb = if (totalMbRaw >= 0.0) totalMbRaw else 0.0
                            val remainMb = when {
                                unlimitedToken -> 0.0
                                remainMbRaw >= 0.0 -> remainMbRaw
                                totalMb > 0.0 -> max(0.0, totalMb - usedMb)
                                else -> 0.0
                            }
                            val isUnlimited = unlimitedToken || MobileClient.isUnlimitedMobileItemInternal(planTitle, flowType, planObj, totalMb, remainMb)
                            val cat = resolveFlowCategory(planTitle, flowType, isUnlimited)
                            added += SubPackageItem(
                                title = planTitle,
                                category = cat,
                                usedMb = round4(usedMb),
                                remainMb = round4(if (isUnlimited) 0.0 else remainMb),
                                totalMb = round4(if (isUnlimited) usedMb else max(totalMb, usedMb + remainMb)),
                                isUnlimited = isUnlimited
                            )
                        }
                    }
                }

                // Only emit group summary when no child plan/flow leaves were produced
                if (added.size == countBeforeGroup) {
                    val title = when {
                        groupDesc.isNotBlank() && flowType.isNotBlank() && !groupDesc.contains(flowType) -> "$groupDesc ($flowType)"
                        groupDesc.isNotBlank() -> groupDesc
                        else -> defaultGroupLabel
                    }
                    if (groupUnit.trim() in NON_FLOW_UNITS ||
                        FlowCalculator.isNonTrafficUnit(groupUnit) ||
                        rowResCode in EXPLICIT_NON_FLOW_CODES ||
                        FlowCalculator.isNonTrafficResourceTitle(groupDesc) ||
                        FlowCalculator.isNonTrafficResourceTitle(title)
                    ) {
                        continue
                    }
                    val totalMbRaw = parseUnitAmountToMb(MobileClient.firstPresentValueInternal(row, "flowSumNum", "totalRes"), groupUnit)
                    val usedMbRaw = parseUnitAmountToMb(MobileClient.firstPresentValueInternal(row, "flowUsdNum", "usedRes"), groupUnit)
                    val remainMbRaw = parseUnitAmountToMb(MobileClient.firstPresentValueInternal(row, "flowRemainNum", "remainRes"), groupUnit)
                    if (totalMbRaw < 0.0 && usedMbRaw < 0.0 && remainMbRaw < 0.0) continue
                    val totalMb = totalMbRaw.coerceAtLeast(0.0)
                    val usedMb = usedMbRaw.coerceAtLeast(0.0)
                    val remainMb = if (remainMbRaw >= 0.0) remainMbRaw else max(0.0, totalMb - usedMb)
                    val isUnlimited = MobileClient.isUnlimitedMobileItemInternal(title, flowType, row, totalMb, remainMb)
                    val cat = resolveFlowCategory(title, flowType, isUnlimited)
                    added += SubPackageItem(
                        title = title,
                        category = cat,
                        usedMb = round4(usedMb),
                        remainMb = round4(if (isUnlimited) 0.0 else remainMb),
                        totalMb = round4(if (isUnlimited) usedMb else max(totalMb, usedMb + remainMb)),
                        isUnlimited = isUnlimited
                    )
                }
            }
        }
        if (added.isNotEmpty()) {
            out.addAll(added)
        }

        // Parse voice minutes from planRemianVoiceListRes.planRemianVoiceInfoRes[] (object or array section)
        val voiceSections = mutableListOf<JSONObject>()
        when (val voiceNode = qryRes.opt("planRemianVoiceListRes")) {
            is JSONObject -> voiceSections += voiceNode
            is JSONArray -> {
                for (vSecIdx in 0 until voiceNode.length()) {
                    voiceNode.optJSONObject(vSecIdx)?.let { voiceSections += it }
                }
            }
        }
        if (voiceSections.isEmpty()) return -1.0
        var voiceRemainSum = -1.0
        for (vSec in voiceSections) {
            val voiceRows = vSec.optJSONArray("planRemianVoiceInfoRes") ?: continue
            for (i in 0 until voiceRows.length()) {
                val vRow = voiceRows.optJSONObject(i) ?: continue
                val rem = vRow.optString("voiceRemainNum", "").toDoubleOrNull()
                    ?: run {
                        val sum = vRow.optString("voiceSumNum", "").toDoubleOrNull()
                        val usd = vRow.optString("voiceUsdNum", "").toDoubleOrNull()
                        if (sum != null && usd != null) max(0.0, sum - usd) else null
                    }
                if (rem != null && rem in 0.0..99_998.9) {
                    voiceRemainSum = if (voiceRemainSum < 0.0) rem else voiceRemainSum + rem
                }
            }
        }
        return voiceRemainSum
    }
}
