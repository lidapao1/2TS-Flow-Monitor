package com.iosflow.monitor.data

import com.iosflow.monitor.model.BucketCategory
import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.model.DailyFlowStat
import com.iosflow.monitor.model.FlowDiff
import com.iosflow.monitor.model.FlowSnapshot
import com.iosflow.monitor.model.SubPackageItem
import java.util.Locale
import kotlin.math.abs

object FlowCalculator {

    private val COMPOSITE_SPLIT_REGEX = Regex("""[·•\-—_/|｜:：]+""")
    private val PAREN_SUFFIX_REGEX = Regex("""[（(]([^()（）]+)[)）]\s*$""")
    private val EXPLICIT_DATA_SIZE_REGEX = Regex("""\d+(?:\.\d+)?\s*(?:tb|gb|mb|kb)\b""", RegexOption.IGNORE_CASE)
    private val EXPLICIT_NON_FLOW_QTY_REGEX = Regex("""\d+\s*(?:分钟|秒|条|天)(?:$|[^a-zA-Z])""")

    private val ALWAYS_NON_FLOW_KEYWORDS = listOf(
        "主叫", "被叫", "互拨", "短号",
        "亲情网", "家庭网", "集团v网", "集群网", "v网通话", "v网语音",
        "来电显示", "通信助理", "漏电提醒", "漏话提醒",
        "短彩信", "点对点短信", "国内短信", "网内短信", "网外短信", "国际短信", "短信包", "彩信包",
        "通话时长", "语音时长", "上网时长", "wlan时长",
        "国内通话", "省内通话", "本地通话", "国际通话", "长途通话", "漫游通话", "集团通话", "亲情通话",
        "语音通话", "视频通话", "可视通话", "可视电话", "视频电话", "新通话",
        "国内语音", "省内语音", "本地语音", "国际语音", "漫游语音", "通用语音",
        "免费语音", "免费通话", "赠送语音", "赠送通话", "结转语音", "结转通话",
        "套外语音", "套外通话", "语音包", "通话包", "语音叠加", "通话叠加",
        "工作电话", "亲情电话", "家庭电话", "固话", "volte", "hd语音"
    )

    private val LEAF_NON_FLOW_KEYWORDS = listOf(
        "通话", "语音", "分钟", "拨打", "接听", "长途", "固话",
        "短信", "彩信", "时长", "话费", "积分", "彩铃", "volte", "v网", "天数", "有效天"
    )

    fun isNonTrafficUnit(rawUnit: String): Boolean {
        val u = rawUnit.trim().lowercase(Locale.ROOT)
        if (u.isEmpty()) return false
        return u.contains("分") || u.contains("秒") || u.contains("小时") || u.contains("时长") ||
            u == "min" || u == "mins" || u.contains("minute") ||
            u == "h" || u.contains("hour") || u == "s" || u.contains("sec") ||
            u.contains("条") || u.contains("次") || u.contains("元") ||
            u.contains("天") || u == "日" || u == "day" || u == "days" ||
            u.contains("点") || u.contains("封") || u.contains("个") || u.contains("张")
    }

    fun isNumericUnlimitedTrafficSentinel(totalMb: Double, remainMb: Double): Boolean {
        return totalMb >= 9_000_000.0 ||
            remainMb >= 9_000_000.0 ||
            abs(totalMb - 999_999.0) < 1.5 ||
            abs(remainMb - 999_999.0) < 1.5
    }

    fun isUnlimitedTitleForQuota(rawText: String, hasFiniteCap: Boolean): Boolean {
        val cleaned = rawText.lowercase(Locale.ROOT)
            .replace("不限速", "")
            .replace("不限客户端", "")
            .replace("不限app", "")
            .replace("不限应用", "")
            .replace("不限时段", "")
        if (cleaned.contains("不限量") || cleaned.contains("无限量") || cleaned.contains("无限制")) {
            return true
        }
        if (hasFiniteCap) return false
        return cleaned.contains("不限") ||
            cleaned.contains("无限") ||
            cleaned.contains("畅享") ||
            cleaned.contains("达量降速")
    }

    fun isNonTrafficResourceTitle(rawTitle: String): Boolean {
        val trimmed = rawTitle.trim()
        if (trimmed.isEmpty()) return false

        PAREN_SUFFIX_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.let { parenInner ->
            if (isSegmentNonTraffic(parenInner, isCompositeLeaf = true)) return true
        }

        val withoutTrailingParen = PAREN_SUFFIX_REGEX.replace(trimmed, "").trim()
        val parts = COMPOSITE_SPLIT_REGEX.split(withoutTrailingParen)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (parts.isEmpty()) return false
        if (parts.size > 1) {
            if (isSegmentNonTraffic(parts.last(), isCompositeLeaf = true)) return true
            val lastLower = parts.last().lowercase(Locale.ROOT)
            val lastHasFlowBucketHint = lastLower.contains("流量") ||
                lastLower.contains("免流") ||
                lastLower.contains("通用") ||
                lastLower.contains("定向") ||
                lastLower.contains("专属") ||
                EXPLICIT_DATA_SIZE_REGEX.containsMatchIn(lastLower)
            if (!lastHasFlowBucketHint && parts.dropLast(1).any { isSegmentNonTraffic(it, isCompositeLeaf = false) }) {
                return true
            }
            return false
        }
        return isSegmentNonTraffic(parts.single(), isCompositeLeaf = false)
    }

    private fun isSegmentNonTraffic(segment: String, isCompositeLeaf: Boolean): Boolean {
        val s = segment.trim().lowercase(Locale.ROOT)
        if (s.isEmpty()) return false
        val hasFlowMarker = s.contains("流量") || s.contains("免流") || EXPLICIT_DATA_SIZE_REGEX.containsMatchIn(s)
        if (hasFlowMarker) return false
        if (EXPLICIT_NON_FLOW_QTY_REGEX.containsMatchIn(s)) return true
        if (ALWAYS_NON_FLOW_KEYWORDS.any { s.contains(it) }) return true
        // Protect standalone tariff plan names like "全球通畅聊通话套餐" / "语音王卡" when used as fallback title
        if (!isCompositeLeaf && (s.endsWith("套餐") || s.endsWith("卡"))) return false
        return LEAF_NON_FLOW_KEYWORDS.any { s.contains(it) }
    }

    fun sanitizeSnapshotNonTrafficItems(snapshot: FlowSnapshot): FlowSnapshot {
        if (snapshot.items.isEmpty()) return snapshot
        val cleanItems = snapshot.items.filterNot { isNonTrafficResourceTitle(it.title) }
        if (cleanItems.size == snapshot.items.size) return snapshot
        val meteredItems = cleanItems.filterNot { it.isUnlimited }
        val domesticItems = cleanItems.filter { it.category == BucketCategory.DOMESTIC }
        val directItems = cleanItems.filter { it.category == BucketCategory.DIRECT }
        val publicFreeItems = cleanItems.filter { it.category == BucketCategory.PUBLIC_FREE }
        return snapshot.copy(
            totalUsedMb = cleanItems.sumOf { it.usedMb },
            totalRemainMb = meteredItems.sumOf { it.remainMb },
            totalQuotaMb = meteredItems.sumOf { it.totalMb },
            domesticUsedMb = domesticItems.sumOf { it.usedMb },
            domesticRemainMb = domesticItems.filterNot { it.isUnlimited }.sumOf { it.remainMb },
            directUsedMb = directItems.sumOf { it.usedMb },
            directRemainMb = directItems.filterNot { it.isUnlimited }.sumOf { it.remainMb },
            publicFreeUsedMb = publicFreeItems.sumOf { it.usedMb },
            items = cleanItems
        )
    }

    fun computeDiff(
        baseline: FlowSnapshot?,
        previous: FlowSnapshot?,
        current: FlowSnapshot?,
        unlimitedCountAsFree: Boolean = false,
        provinceCountAsFree: Boolean = false,
        includePublicFreeInDelta: Boolean = true
    ): FlowDiff? {
        if (baseline == null || current == null) return null
        if (baseline.accountId != current.accountId) return null

        val resolvedPrevious = if (previous != null && previous.accountId == current.accountId) {
            previous
        } else {
            baseline
        }

        val baselinePair = computeBucketDiff(
            base = baseline,
            curr = current,
            unlimitedCountAsFree = unlimitedCountAsFree,
            provinceCountAsFree = provinceCountAsFree
        )
        val previousPair = computeBucketDiff(
            base = resolvedPrevious,
            curr = current,
            unlimitedCountAsFree = unlimitedCountAsFree,
            provinceCountAsFree = provinceCountAsFree
        )

        fun cleanZero(v: Double): Double =
            if (v.isNaN() || v.isInfinite() || abs(v) < 0.0005) 0.0 else v

        val publicFreeDelta = if (includePublicFreeInDelta) {
            cleanZero(current.publicFreeUsedMb - baseline.publicFreeUsedMb)
        } else {
            0.0
        }
        val prevPublicFreeDelta = if (includePublicFreeInDelta) {
            cleanZero(current.publicFreeUsedMb - resolvedPrevious.publicFreeUsedMb)
        } else {
            0.0
        }

        return FlowDiff(
            baselineTimeMillis = baseline.queryTimeMillis,
            previousTimeMillis = resolvedPrevious.queryTimeMillis,
            currentTimeMillis = current.queryTimeMillis,
            jumpFromBaselineMb = cleanZero(baselinePair.first),
            jumpFromPreviousMb = cleanZero(previousPair.first),
            directDeltaFromBaselineMb = cleanZero(baselinePair.second),
            publicFreeDeltaFromBaselineMb = publicFreeDelta,
            freeDeltaFromPreviousMb = cleanZero(previousPair.second + prevPublicFreeDelta)
        )
    }

    /**
     * Matches original APK (x0.x1.b) jump/exempt delta calculation with optional 1TS overrides:
     * - PUBLIC_FREE: ignored for both jump and direct
     * - DIRECT: added to direct ("免")
     * - DAILY_RENT / OUT_OF_PLAN: max(0.0, delta) added to jump ("跳")
     * - PROVINCE: added to direct when provinceCountAsFree, else jump
     * - DOMESTIC: added to jump ("跳")
     * - UNLIMITED: 公免 -> ignored, 定向 -> direct, otherwise direct if unlimitedCountAsFree else jump
     */
    private fun computeBucketDiff(
        base: FlowSnapshot,
        curr: FlowSnapshot,
        unlimitedCountAsFree: Boolean = false,
        provinceCountAsFree: Boolean = false
    ): Pair<Double, Double> {
        if (base.items.isEmpty() || curr.items.isEmpty()) {
            return (curr.domesticUsedMb - base.domesticUsedMb) to (curr.directUsedMb - base.directUsedMb)
        }

        val baseMap = LinkedHashMap<String, Double>()
        for (item in base.items) {
            if (isNonTrafficResourceTitle(item.title)) continue
            val key = "${item.category.name}|${item.title}"
            baseMap[key] = (baseMap[key] ?: 0.0) + item.usedMb
        }

        val currMap = LinkedHashMap<String, Pair<BucketCategory, Double>>()
        val titleMap = LinkedHashMap<String, String>()
        for (item in curr.items) {
            if (isNonTrafficResourceTitle(item.title)) continue
            val key = "${item.category.name}|${item.title}"
            val prevVal = currMap[key]?.second ?: 0.0
            currMap[key] = item.category to (prevVal + item.usedMb)
            titleMap[key] = item.title
        }

        var jumpMb = 0.0
        var directMb = 0.0
        val elapsedFromBaseMs = curr.queryTimeMillis - base.queryTimeMillis
        for ((key, pair) in currMap) {
            val (category, currUsed) = pair
            val isLateLoadedExistingBucket = !baseMap.containsKey(key) &&
                base.items.isNotEmpty() &&
                currUsed >= 500.0 &&
                curr.totalQuotaMb > base.totalQuotaMb + 256.0 &&
                elapsedFromBaseMs in 0L..300_000L
            val baseUsed = if (isLateLoadedExistingBucket) currUsed else (baseMap[key] ?: 0.0)
            val delta = currUsed - baseUsed
            val title = titleMap[key].orEmpty()

            when (category) {
                BucketCategory.PUBLIC_FREE -> Unit
                BucketCategory.DIRECT -> directMb += delta
                BucketCategory.DAILY_RENT, BucketCategory.OUT_OF_PLAN -> jumpMb += delta.coerceAtLeast(0.0)
                BucketCategory.DOMESTIC -> jumpMb += delta
                BucketCategory.PROVINCE -> if (provinceCountAsFree) directMb += delta else jumpMb += delta
                BucketCategory.UNLIMITED -> {
                    when {
                        title.contains("公免") -> Unit
                        title.contains("定向") || unlimitedCountAsFree -> directMb += delta
                        else -> jumpMb += delta
                    }
                }
            }
        }

        return jumpMb to directMb
    }

    fun formatMb(mb: Double): String {
        if (mb.isNaN() || mb.isInfinite()) return "0.0 MB"
        val absMb = abs(mb)
        return if (absMb >= 1024.0) {
            String.format(Locale.US, "%.2f GB", mb / 1024.0)
        } else {
            String.format(Locale.US, "%.1f MB", mb)
        }
    }

    fun formatSignedMb(mb: Double): String {
        if (mb.isNaN() || mb.isInfinite()) return "+0.00 MB"
        val sign = if (mb >= 0.0) "+" else "-"
        val absMb = abs(mb)
        return if (absMb >= 1024.0) {
            String.format(Locale.US, "%s%.2f GB", sign, absMb / 1024.0)
        } else {
            String.format(Locale.US, "%s%.2f MB", sign, absMb)
        }
    }

    fun formatCompactMb(mb: Double): String {
        if (mb.isNaN() || mb.isInfinite()) return "0M"
        val absMb = abs(mb)
        return when {
            absMb >= 1024.0 -> String.format(Locale.US, "%.1fG", mb / 1024.0)
            absMb >= 100.0 -> String.format(Locale.US, "%.0fM", mb)
            absMb >= 0.001 && absMb < 0.1 -> {
                val sign = if (mb < 0.0) "-" else ""
                val kb = (absMb * 1024.0).toInt().coerceAtLeast(1)
                "$sign${kb}K"
            }
            else -> String.format(Locale.US, "%.1fM", mb)
        }
    }

    fun formatCompactSignedMb(mb: Double): String {
        if (mb.isNaN() || mb.isInfinite()) return "+0.00M"
        val sign = if (mb >= 0.0) "+" else "-"
        val absMb = abs(mb)
        return if (absMb >= 1024.0) {
            String.format(Locale.US, "%s%.2fG", sign, absMb / 1024.0)
        } else {
            String.format(Locale.US, "%s%.2fM", sign, absMb)
        }
    }

    fun formatDurationSince(timeMillis: Long): String {
        if (timeMillis <= 0L) return "尚未刷新"
        val diffSec = ((System.currentTimeMillis() - timeMillis) / 1000L).coerceAtLeast(0L)
        return when {
            diffSec < 5L -> "刚刚"
            diffSec < 60L -> "${diffSec}秒前"
            diffSec < 3600L -> "${diffSec / 60L}分钟前"
            diffSec < 86400L -> "${diffSec / 3600L}小时前"
            else -> "${diffSec / 86400L}天前"
        }
    }

    fun computeDaysLeftInBillingCycle(
        billingDay: Int,
        nowCal: java.util.Calendar = java.util.Calendar.getInstance()
    ): Int {
        val target = billingDay.coerceIn(1, 31)
        val today = nowCal.get(java.util.Calendar.DAY_OF_MONTH)
        val maxDay = nowCal.getActualMaximum(java.util.Calendar.DAY_OF_MONTH)
        val effectiveThisMonth = minOf(target, maxDay)
        return when {
            today < effectiveThisMonth -> (effectiveThisMonth - today).coerceAtLeast(1)
            target == 1 -> (maxDay - today + 1).coerceAtLeast(1)
            else -> {
                val nextCal = (nowCal.clone() as java.util.Calendar).apply {
                    set(java.util.Calendar.DAY_OF_MONTH, 1)
                    add(java.util.Calendar.MONTH, 1)
                }
                val nextMaxDay = nextCal.getActualMaximum(java.util.Calendar.DAY_OF_MONTH)
                val effectiveNextMonth = minOf(target, nextMaxDay)
                ((maxDay - today) + effectiveNextMonth).coerceAtLeast(1)
            }
        }
    }

    fun computeZeroJumpStreak(history: List<com.iosflow.monitor.model.FlowHistoryEntry>): Int {
        var streak = 0
        for (entry in history.asReversed()) {
            if (entry.stepJumpMb <= 0.01) {
                streak++
            } else {
                break
            }
        }
        return streak
    }

    fun parseDaysUntilExpiry(
        endDateRaw: String,
        nowMillis: Long = System.currentTimeMillis()
    ): Int? {
        val raw = endDateRaw.trim()
        if (raw.isEmpty()) return null
        val m = Regex("(20\\d{2})[-./]?(\\d{2})[-./]?(\\d{2})").find(raw) ?: return null
        val year = m.groupValues[1].toIntOrNull() ?: return null
        val month = m.groupValues[2].toIntOrNull()?.takeIf { it in 1..12 } ?: return null
        val day = m.groupValues[3].toIntOrNull()?.takeIf { it in 1..31 } ?: return null
        val endCal = java.util.Calendar.getInstance().apply {
            set(year, month - 1, day, 23, 59, 59)
            set(java.util.Calendar.MILLISECOND, 999)
        }
        val diffMs = endCal.timeInMillis - nowMillis
        if (diffMs < -86_400_000L) return null
        return if (diffMs < 0L) -1 else (diffMs / 86_400_000L).toInt()
    }

    private val FOLD_SUFFIX_REGEX = Regex("""\s×\d+包$""")

    fun computeSubPackageDeltas(baseline: FlowSnapshot?, current: FlowSnapshot?): Map<String, Double> {
        if (baseline == null || current == null) return emptyMap()
        if (baseline.accountId != current.accountId) return emptyMap()
        if (baseline.items.isEmpty() || current.items.isEmpty()) return emptyMap()

        val baseMap = HashMap<String, Double>(baseline.items.size)
        for (item in baseline.items) {
            if (isNonTrafficResourceTitle(item.title)) continue
            val key = "${item.category.name}|${item.title.trim()}"
            baseMap[key] = (baseMap[key] ?: 0.0) + item.usedMb
        }

        val currMap = LinkedHashMap<String, Double>(current.items.size)
        for (item in current.items) {
            if (isNonTrafficResourceTitle(item.title)) continue
            val key = "${item.category.name}|${item.title.trim()}"
            currMap[key] = (currMap[key] ?: 0.0) + item.usedMb
        }

        val deltas = LinkedHashMap<String, Double>()
        for ((key, currUsed) in currMap) {
            val delta = currUsed - (baseMap[key] ?: 0.0)
            if (delta >= 0.01 && !delta.isNaN() && !delta.isInfinite()) {
                deltas[key] = delta
            }
        }
        return deltas
    }

    data class BucketValueDelta(
        val totalDeltaMb: Double,
        val changedItemCount: Int
    )

    /**
     * Computes value-keyed per-[SubPackageItem] session deltas by pairing baseline and current items
     * within each `(category, title)` bucket in descending `(totalMb, usedMb)` order.
     *
     * Keying by [SubPackageItem] structural value equality (rather than Java object reference identity)
     * stays 100% invariant across Jetpack Compose `remember(allItems)` cache reuse when `latestSnapshot`
     * refreshes its timestamp without changing sub-package values, while keeping untouched (`0 MB`) and
     * pre-exhausted (`30 GB -> 30 GB`) sibling packs at zero delta.
     */
    fun computeValueBucketSessionDeltas(
        baseline: FlowSnapshot?,
        current: FlowSnapshot?
    ): Map<SubPackageItem, BucketValueDelta> {
        if (baseline == null || current == null) return emptyMap()
        if (baseline.accountId != current.accountId) return emptyMap()
        if (baseline.items.isEmpty() || current.items.isEmpty()) return emptyMap()

        val rankComparator = compareByDescending<SubPackageItem> { it.totalMb }
            .thenByDescending { it.usedMb }

        val baseGroups = HashMap<String, MutableList<SubPackageItem>>()
        for (item in baseline.items) {
            if (isNonTrafficResourceTitle(item.title)) continue
            val key = "${item.category.name}|${item.title.trim()}"
            baseGroups.getOrPut(key) { mutableListOf() }.add(item)
        }
        baseGroups.values.forEach { it.sortWith(rankComparator) }

        val currGroups = LinkedHashMap<String, MutableList<SubPackageItem>>()
        for (item in current.items) {
            if (isNonTrafficResourceTitle(item.title)) continue
            val key = "${item.category.name}|${item.title.trim()}"
            currGroups.getOrPut(key) { mutableListOf() }.add(item)
        }

        val valueDeltas = LinkedHashMap<SubPackageItem, BucketValueDelta>()
        for ((key, currList) in currGroups) {
            currList.sortWith(rankComparator)
            val baseList = baseGroups[key].orEmpty()
            currList.forEachIndexed { idx, currItem ->
                val baseUsed = baseList.getOrNull(idx)?.usedMb ?: 0.0
                val delta = currItem.usedMb - baseUsed
                if (delta >= 0.01 && !delta.isNaN() && !delta.isInfinite()) {
                    val prev = valueDeltas[currItem]
                    valueDeltas[currItem] = if (prev == null) {
                        BucketValueDelta(totalDeltaMb = delta, changedItemCount = 1)
                    } else {
                        BucketValueDelta(
                            totalDeltaMb = prev.totalDeltaMb + delta,
                            changedItemCount = prev.changedItemCount + 1
                        )
                    }
                }
            }
        }
        return valueDeltas
    }

    fun filterChangedSubPackages(
        items: List<SubPackageItem>,
        valueDeltas: Map<SubPackageItem, BucketValueDelta>
    ): List<SubPackageItem> {
        if (items.isEmpty() || valueDeltas.isEmpty()) return emptyList()
        val remaining = HashMap<SubPackageItem, Int>(valueDeltas.size)
        for ((k, v) in valueDeltas) {
            if (v.changedItemCount > 0 && v.totalDeltaMb >= 0.01) {
                remaining[k] = v.changedItemCount
            }
        }
        if (remaining.isEmpty()) return emptyList()
        return items.filter { item ->
            val quota = remaining[item] ?: 0
            if (quota > 0) {
                remaining[item] = quota - 1
                true
            } else {
                false
            }
        }
    }

    fun lookupGroupSessionDeltaMb(
        deltas: Map<String, Double>,
        category: BucketCategory,
        rawTitle: String
    ): Double {
        if (deltas.isEmpty()) return 0.0
        val clean = FOLD_SUFFIX_REGEX.replace(rawTitle.trim(), "").trim()
        return deltas["${category.name}|$clean"] ?: 0.0
    }

    fun clampGroupSessionDeltaMb(rawDeltaMb: Double, groupUsedMb: Double): Double {
        if (rawDeltaMb.isNaN() || rawDeltaMb.isInfinite() || rawDeltaMb <= 0.0) return 0.0
        if (groupUsedMb.isNaN() || groupUsedMb.isInfinite() || groupUsedMb <= 0.005) return 0.0
        return minOf(rawDeltaMb, groupUsedMb)
    }

    fun formatSessionBurnRate(
        baselineMillis: Long,
        currentMillis: Long,
        deltaMb: Double
    ): String? {
        if (baselineMillis <= 0L || currentMillis <= baselineMillis) return null
        if (deltaMb.isNaN() || deltaMb.isInfinite() || deltaMb < 1.0) return null
        val elapsedMs = currentMillis - baselineMillis
        if (elapsedMs < 120_000L) return null
        val perHourMb = deltaMb * 3_600_000.0 / elapsedMs.toDouble()
        return if (perHourMb.isNaN() || perHourMb.isInfinite() || perHourMb < 0.1) {
            null
        } else {
            "${formatCompactMb(perHourMb)}/h"
        }
    }

    fun shouldTriggerLowQuotaAlert(
        domesticRemainMb: Double,
        domesticUsedMb: Double,
        thresholdMb: Double
    ): Boolean {
        if (thresholdMb <= 0.0 || domesticRemainMb.isNaN() || domesticRemainMb.isInfinite()) return false
        if (domesticRemainMb <= 0.0 && domesticUsedMb <= 0.0) return false
        return domesticRemainMb <= thresholdMb
    }

    fun parseYuanAmount(balanceText: String): Double? {
        val clean = balanceText.trim()
        if (clean.isEmpty() || clean == "-") return null
        val m = Regex("(-?\\d+(?:\\.\\d+)?)").find(clean) ?: return null
        return m.groupValues[1].toDoubleOrNull()?.takeIf { !it.isNaN() && !it.isInfinite() }
    }

    fun buildCycleForecastSummary(
        snapshot: FlowSnapshot?,
        billingCycleDay: Int,
        dailyStats: List<DailyFlowStat>,
        daysLeftOverride: Int? = null
    ): String {
        if (snapshot == null) return "等待首次刷新套餐数据后生成账期预测"
        val daysLeft = (daysLeftOverride ?: computeDaysLeftInBillingCycle(billingCycleDay)).coerceAtLeast(1)
        val remainMb = snapshot.domesticRemainMb
        if (remainMb <= 0.0) {
            val quota = resolvePrimaryQuotaDisplay(snapshot)
            return if (quota.label == "通用" && !quota.isDepleted) {
                "不限量套餐生效中 · 账期余 ${daysLeft} 天（本期已用通用 ${formatCompactMb(snapshot.domesticUsedMb)}）"
            } else {
                "⚠️ 本期国内通用余量已耗尽（账期余 ${daysLeft} 天，请注意防套餐外扣费）"
            }
        }
        val safeAllowancePerDay = remainMb / daysLeft.toDouble()
        val recent = dailyStats.takeLast(7)
        if (recent.isEmpty()) {
            return "暂无每日账单 · 账期余 ${daysLeft} 天，日均可用 ${formatCompactMb(safeAllowancePerDay)}"
        }
        val avgDailyDom = recent.sumOf { it.domesticDeltaMb } / recent.size.toDouble()
        return when {
            avgDailyDom <= 0.05 ->
                "零跳点稳态 · 账期余 ${daysLeft} 天（日均可用 ${formatCompactMb(safeAllowancePerDay)}，当前通用余量充裕）"
            remainMb / avgDailyDom >= daysLeft.toDouble() -> {
                val projectedRemain = (remainMb - avgDailyDom * daysLeft.toDouble()).coerceAtLeast(0.0)
                "日均通用 ${formatCompactMb(avgDailyDom)} · 预计账期结算仍余 ${formatCompactMb(projectedRemain)}（余 ${daysLeft} 天）"
            }
            else -> {
                val estDays = remainMb / avgDailyDom
                String.format(
                    Locale.US,
                    "⚠️ 日均通用 %s · 按此消耗预计 %.1f 天耗尽（距结算尚有 %d 天）",
                    formatCompactMb(avgDailyDom),
                    estDays,
                    daysLeft
                )
            }
        }
    }

    enum class FreeFlowVerdictLevel { WIFI_INVALID, PENDING_REFRESH, EXEMPT_PASS, JUMP_FAIL, BILLING_DELAY }

    data class FreeFlowVerdict(
        val level: FreeFlowVerdictLevel,
        val summary: String
    )

    fun evaluateFreeFlowVerification(
        consumedMb: Double,
        hasPostTestSnapshot: Boolean,
        deltaDomesticMb: Double,
        deltaFreeMb: Double,
        isWifi: Boolean
    ): FreeFlowVerdict {
        val safeConsumed = if (consumedMb.isNaN() || consumedMb.isInfinite()) 0.0 else consumedMb.coerceAtLeast(0.0)
        val safeDom = if (deltaDomesticMb.isNaN() || deltaDomesticMb.isInfinite()) 0.0 else deltaDomesticMb.coerceAtLeast(0.0)
        val safeFree = if (deltaFreeMb.isNaN() || deltaFreeMb.isInfinite()) 0.0 else deltaFreeMb.coerceAtLeast(0.0)
        return when {
            isWifi -> FreeFlowVerdict(
                level = FreeFlowVerdictLevel.WIFI_INVALID,
                summary = "⚠️ 当前连接 Wi-Fi，测速流量未走移动数据，无法核验流量卡免流跳点（请先关闭 Wi-Fi）"
            )
            !hasPostTestSnapshot -> FreeFlowVerdict(
                level = FreeFlowVerdictLevel.PENDING_REFRESH,
                summary = "请点击「立即刷新核验」或等待 15 秒自动复核，对比测速前后运营商账单"
            )
            safeDom > 0.25 -> FreeFlowVerdict(
                level = FreeFlowVerdictLevel.JUMP_FAIL,
                summary = String.format(
                    Locale.US,
                    "⚠️ 发生通用跳点：实测耗流 %.1fMB · 通用 +%.2fMB · 免流 +%.2fMB",
                    safeConsumed, safeDom, safeFree
                )
            )
            safeDom <= 0.10 && (safeFree >= 0.5 || (safeConsumed >= 5.0 && safeFree >= 0.2)) -> FreeFlowVerdict(
                level = FreeFlowVerdictLevel.EXEMPT_PASS,
                summary = String.format(
                    Locale.US,
                    "✅ 免流实测有效：实测耗流 %.1fMB · 通用 +%.2fMB · 免流 +%.2fMB",
                    safeConsumed, safeDom, safeFree
                )
            )
            else -> FreeFlowVerdict(
                level = FreeFlowVerdictLevel.BILLING_DELAY,
                summary = String.format(
                    Locale.US,
                    "⏳ 账单暂未跳变（通用 +%.2fMB / 免流 +%.2fMB），运营商话单通常延迟 15~60 秒，可再次点击复核",
                    safeDom, safeFree
                )
            )
        }
    }

    enum class SubPackageSortMode(val label: String) {
        DEFAULT("排序"),
        USED_DESC("消耗↓"),
        REMAIN_ASC("余量↑"),
        EXPIRY_ASC("到期↑");

        fun next(): SubPackageSortMode {
            val all = entries
            return all[(ordinal + 1) % all.size]
        }
    }

    fun sortSubPackages(
        items: List<SubPackageItem>,
        mode: SubPackageSortMode,
        nowMillis: Long = System.currentTimeMillis()
    ): List<SubPackageItem> {
        return when (mode) {
            SubPackageSortMode.DEFAULT -> items
            SubPackageSortMode.USED_DESC -> items.sortedWith(
                compareByDescending<SubPackageItem> { it.usedMb }
                    .thenByDescending { it.totalMb }
            )
            SubPackageSortMode.REMAIN_ASC -> items.sortedWith(
                compareBy<SubPackageItem>({ it.isUnlimited }, { it.remainMb })
            )
            SubPackageSortMode.EXPIRY_ASC -> items.sortedWith(
                compareBy<SubPackageItem>(
                    { parseDaysUntilExpiry(it.endDate, nowMillis)?.takeIf { d -> d >= 0 } == null },
                    { parseDaysUntilExpiry(it.endDate, nowMillis)?.takeIf { d -> d >= 0 } ?: Int.MAX_VALUE },
                    { it.remainMb }
                )
            )
        }
    }

    fun buildShareableSnapshotSummary(
        accountLabel: String,
        snapshot: FlowSnapshot,
        flowDiff: FlowDiff?
    ): String {
        val jumpMb = flowDiff?.jumpFromBaselineMb ?: 0.0
        val freeDeltaMb = ((flowDiff?.directDeltaFromBaselineMb ?: 0.0) +
            (flowDiff?.publicFreeDeltaFromBaselineMb ?: 0.0)).coerceAtLeast(0.0)
        val monthFreeMb = snapshot.directUsedMb + snapshot.publicFreeUsedMb
        val topActiveItems = snapshot.items
            .filter { it.usedMb > 0.01 }
            .sortedByDescending { it.usedMb }
            .take(5)
        val quotaDisplay = resolvePrimaryQuotaDisplay(snapshot)
        val remainText = if (quotaDisplay.label == "通用" && !quotaDisplay.isDepleted) {
            "不限量"
        } else {
            formatCompactMb(snapshot.domesticRemainMb)
        }
        val safeLabel = accountLabel.ifBlank { snapshot.carrier.shortName }
        val rawOut = buildString {
            appendLine("【$safeLabel · ${snapshot.carrier.shortName}】${snapshot.packageName}")
            appendLine("余额 ${snapshot.balanceText} | 余量 $remainText | 语音 ${snapshot.voiceText} | 积分 ${snapshot.pointsText}")
            append("跳点 ${formatCompactMb(jumpMb)} | 本免 ${formatCompactMb(freeDeltaMb)} | 通用 ${formatCompactMb(snapshot.domesticUsedMb)} | 合计 ${formatCompactMb(snapshot.totalUsedMb)} | 月免 ${formatCompactMb(monthFreeMb)}")
            if (snapshot.publicFreeUsedMb > 0.0) {
                append(" (含公免 ${formatCompactMb(snapshot.publicFreeUsedMb)})")
            }
            if (snapshot.networkMetaText.isNotBlank()) {
                append("\n${snapshot.networkMetaText}")
            }
            if (topActiveItems.isNotEmpty()) {
                append("\n活跃明细：")
                topActiveItems.forEach { item ->
                    val remainPart = if (item.isUnlimited) " (不限量)" else " / 剩 ${formatMb(item.remainMb)}"
                    append("\n  · ${item.title}: 已用 ${formatMb(item.usedMb)}$remainPart")
                }
            }
        }.trim()
        return EMBEDDED_CN_PHONE_REGEX.replace(rawOut) { m ->
            "${m.groupValues[1]}****${m.groupValues[2]}"
        }
    }

    /**
     * Privacy-friendly IP masking helper for screenshots and clipboard sharing.
     * IPv4 `a.b.c.d` -> `a.b.*.*`; IPv6 `x:y:...` -> `x:y::*`.
     */
    fun maskIpForShare(rawIp: String): String {
        val trimmed = rawIp.trim()
        if (trimmed.isEmpty() || trimmed == "-") return trimmed.ifEmpty { "-" }
        val ipv4Parts = trimmed.split('.')
        if (ipv4Parts.size == 4 && ipv4Parts.all { part ->
                part.isNotEmpty() && part.all { it.isDigit() } && (part.toIntOrNull() in 0..255)
            }
        ) {
            return "${ipv4Parts[0]}.${ipv4Parts[1]}.*.*"
        }
        if (trimmed.contains(':')) {
            val segments = trimmed.split(':').filter { it.isNotBlank() }
            return when {
                segments.size >= 2 -> "${segments[0]}:${segments[1]}::*"
                segments.size == 1 -> "${segments[0]}::*"
                else -> "::*"
            }
        }
        return if (trimmed.length > 4) {
            "${trimmed.take(2)}***${trimmed.takeLast(1)}"
        } else {
            "***"
        }
    }

    data class PrimaryQuotaDisplay(
        val label: String,
        val valueText: String,
        val isDepleted: Boolean
    )

    fun resolvePrimaryQuotaDisplay(snapshot: FlowSnapshot): PrimaryQuotaDisplay {
        val hasCappedDomestic = snapshot.domesticRemainMb > 0.0 || snapshot.items.any {
            it.category == BucketCategory.DOMESTIC &&
                !it.isUnlimited &&
                !isNonTrafficResourceTitle(it.title) &&
                it.totalMb > 0.0
        }
        return when {
            snapshot.domesticRemainMb > 0.0 -> PrimaryQuotaDisplay(
                label = "通余",
                valueText = formatCompactMb(snapshot.domesticRemainMb),
                isDepleted = false
            )
            hasCappedDomestic -> PrimaryQuotaDisplay(
                label = "通余",
                valueText = "0.00M",
                isDepleted = true
            )
            else -> PrimaryQuotaDisplay(
                label = "通用",
                valueText = formatCompactMb(snapshot.domesticUsedMb),
                isDepleted = false
            )
        }
    }

    private val EMBEDDED_CN_PHONE_REGEX = Regex("""(?<!\d)(1[3-9]\d)\d{4}(\d{4})(?!\d)""")

    fun maskPhoneForDisplay(rawPhone: String): String {
        val trimmed = rawPhone.trim()
        if (trimmed.isEmpty()) return ""
        val digits = trimmed.filter { it.isDigit() }
        val core = if (digits.length == 13 && digits.startsWith("86") && digits[2] == '1') {
            digits.substring(2)
        } else {
            digits
        }
        return when {
            core.length == 11 && core.startsWith("1") -> "${core.take(3)}****${core.takeLast(4)}"
            trimmed.contains("*") -> trimmed
            trimmed.length >= 7 -> "${trimmed.take(3)}****${trimmed.takeLast(4)}"
            trimmed.length >= 4 -> "${trimmed.take(1)}***${trimmed.takeLast(1)}"
            else -> "***"
        }
    }

    fun buildMultiAccountShareSummary(
        accounts: List<CarrierAccount>,
        latestByAccount: Map<String, FlowSnapshot>,
        baselineByAccount: Map<String, FlowSnapshot>,
        unlimitedCountAsFree: Boolean = false,
        provinceCountAsFree: Boolean = false,
        includePublicFreeInDelta: Boolean = true
    ): String {
        if (accounts.isEmpty()) return "【2TS 多卡聚合总览】暂无账号"
        var balanceSum = 0.0
        var balanceCount = 0
        var totalJumpMb = 0.0
        var totalMonthFreeMb = 0.0

        for (acc in accounts) {
            val snap = latestByAccount[acc.id] ?: continue
            parseYuanAmount(snap.balanceText)?.let {
                balanceSum += it
                balanceCount++
            }
            val publicFree = if (includePublicFreeInDelta) snap.publicFreeUsedMb else 0.0
            totalMonthFreeMb += (snap.directUsedMb + publicFree).coerceAtLeast(0.0)
            val base = baselineByAccount[acc.id]
            val diff = computeDiff(
                baseline = base,
                previous = base,
                current = snap,
                unlimitedCountAsFree = unlimitedCountAsFree,
                provinceCountAsFree = provinceCountAsFree,
                includePublicFreeInDelta = includePublicFreeInDelta
            )
            totalJumpMb += (diff?.jumpFromBaselineMb ?: 0.0).coerceAtLeast(0.0)
        }

        val balStr = if (balanceCount > 0) String.format(Locale.US, "%.2f元", balanceSum) else "-"
        val totalRemainLabel = formatAggregateDomesticRemainText(accounts.mapNotNull { latestByAccount[it.id] })
        return buildString {
            appendLine("【2TS 多卡聚合总览 · ${accounts.size}张卡】")
            append("总话费 $balStr | 通用总余 $totalRemainLabel | 合计跳点 ${formatCompactMb(totalJumpMb)} | 合计月免 ${formatCompactMb(totalMonthFreeMb)}")
            accounts.forEachIndexed { idx, acc ->
                val rawTitle = acc.name.ifBlank { acc.carrier.displayName }
                val safeTitle = EMBEDDED_CN_PHONE_REGEX.replace(rawTitle) { m ->
                    "${m.groupValues[1]}****${m.groupValues[2]}"
                }
                val maskedPhone = maskPhoneForDisplay(acc.phone)
                val header = buildString {
                    append("[${idx + 1}] $safeTitle (${acc.carrier.shortName}")
                    if (maskedPhone.isNotEmpty()) append(" · $maskedPhone")
                    append(")")
                }
                val snap = latestByAccount[acc.id]
                if (snap == null) {
                    append("\n$header: 暂未刷新")
                } else {
                    val q = resolvePrimaryQuotaDisplay(snap)
                    val base = baselineByAccount[acc.id]
                    val cardJump = (
                        computeDiff(
                            baseline = base,
                            previous = base,
                            current = snap,
                            unlimitedCountAsFree = unlimitedCountAsFree,
                            provinceCountAsFree = provinceCountAsFree,
                            includePublicFreeInDelta = includePublicFreeInDelta
                        )?.jumpFromBaselineMb ?: 0.0
                    ).coerceAtLeast(0.0)
                    val publicFree = if (includePublicFreeInDelta) snap.publicFreeUsedMb else 0.0
                    val cardMonthFree = (snap.directUsedMb + publicFree).coerceAtLeast(0.0)
                    append("\n$header: ${q.label} ${q.valueText} | 跳 ${formatCompactMb(cardJump)} | 月免 ${formatCompactMb(cardMonthFree)} | 余额 ${snap.balanceText}")
                }
            }
        }.trim()
    }

    fun formatAggregateDomesticRemainText(snapshots: Collection<FlowSnapshot>): String {
        var meteredRemainMb = 0.0
        var uncappedCount = 0
        for (snap in snapshots) {
            meteredRemainMb += snap.domesticRemainMb.coerceAtLeast(0.0)
            val q = resolvePrimaryQuotaDisplay(snap)
            if (q.label == "通用" && !q.isDepleted) {
                uncappedCount++
            }
        }
        return when {
            uncappedCount > 0 && meteredRemainMb > 0.0 -> "${formatCompactMb(meteredRemainMb)}+不限"
            uncappedCount > 0 -> "不限量"
            else -> formatCompactMb(meteredRemainMb)
        }
    }

    fun isAuthExpiredErrorMessage(err: String?): Boolean {
        if (err.isNullOrBlank()) return false
        return Regex(
            "过期|失效|重新登录|重登|未配置.*(?:Cookie|Token)|缺少.*(?:Cookie|Token)|410000|420000|400001|ECS99999",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(err)
    }

    fun buildWidgetTitle(account: CarrierAccount?, snapshot: FlowSnapshot?): String {
        if (account != null) {
            val rawName = account.name.trim().ifBlank {
                val tail = account.phone.filter { it.isDigit() }.takeLast(4)
                if (tail.length == 4) "${account.carrier.shortName} $tail" else account.carrier.displayName
            }
            val safeName = EMBEDDED_CN_PHONE_REGEX.replace(rawName) { m ->
                "${m.groupValues[1]}****${m.groupValues[2]}"
            }
            val plan = snapshot?.packageName?.trim().orEmpty()
            return if (plan.isNotEmpty() && !plan.equals(safeName, ignoreCase = true)) {
                "$safeName · $plan"
            } else {
                safeName
            }
        }
        if (snapshot != null && snapshot.packageName.isNotBlank()) {
            return "${snapshot.carrier.shortName} · ${snapshot.packageName.trim()}"
        }
        return "2TS 免流监控 · 未配置账号"
    }
}
