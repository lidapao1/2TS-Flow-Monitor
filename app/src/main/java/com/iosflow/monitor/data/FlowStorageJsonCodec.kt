package com.iosflow.monitor.data

import com.iosflow.monitor.model.AccountKeepAliveStats
import com.iosflow.monitor.model.BucketCategory
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.DailyFlowStat
import com.iosflow.monitor.model.FlowHistoryEntry
import com.iosflow.monitor.model.FlowSnapshot
import com.iosflow.monitor.model.SharedCardUsage
import com.iosflow.monitor.model.SpeedTestRecord
import com.iosflow.monitor.model.SubPackageItem
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure JSON serialization and deserialization helpers for [FlowStorage] persisted snapshots,
 * poll history, daily flow trends, keep-alive stats, and speed-test records.
 */
internal object FlowStorageJsonCodec {

    fun serializeKeepAliveStats(map: Map<String, AccountKeepAliveStats>): String {
        val root = JSONObject()
        map.forEach { (accId, st) ->
            root.put(
                accId,
                JSONObject().apply {
                    put("ss", st.sessionStartMillis)
                    put("ls", st.lastSuccessMillis)
                    put("lh", st.lastHeartbeatMillis)
                    put("sr", st.ssoRenewCount)
                    put("wh", st.webViewHealCount)
                    put("bh", st.bgHeartbeatCount)
                    put("cs", st.consecutiveSuccessCount)
                    put("lc", st.lastChannel)
                }
            )
        }
        return root.toString()
    }

    fun parseKeepAliveStats(raw: String): Map<String, AccountKeepAliveStats> {
        return runCatching {
            val root = JSONObject(raw)
            val out = mutableMapOf<String, AccountKeepAliveStats>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val accId = keys.next()
                val o = root.optJSONObject(accId) ?: continue
                out[accId] = AccountKeepAliveStats(
                    accountId = accId,
                    sessionStartMillis = o.optLong("ss", 0L),
                    lastSuccessMillis = o.optLong("ls", 0L),
                    lastHeartbeatMillis = o.optLong("lh", 0L),
                    ssoRenewCount = o.optInt("sr", 0),
                    webViewHealCount = o.optInt("wh", 0),
                    bgHeartbeatCount = o.optInt("bh", 0),
                    consecutiveSuccessCount = o.optInt("cs", 0),
                    lastChannel = o.optString("lc", "")
                )
            }
            out
        }.getOrDefault(emptyMap())
    }

    fun serializeSpeedHistory(list: List<SpeedTestRecord>): String {
        val arr = JSONArray()
        for (r in list) {
            arr.put(
                JSONObject().apply {
                    put("ts", r.timestampMillis)
                    put("node", r.nodeName)
                    put("dl", safeDouble(r.downloadMbps))
                    put("ul", safeDouble(r.uploadMbps))
                    put("ping", r.pingMs)
                    put("used", safeDouble(r.usedMb))
                    put("ip", r.exitIp)
                }
            )
        }
        return arr.toString()
    }

    fun parseSpeedHistory(raw: String): List<SpeedTestRecord> {
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    add(
                        SpeedTestRecord(
                            timestampMillis = o.optLong("ts", 0L),
                            nodeName = o.optString("node", ""),
                            downloadMbps = safeDouble(o.optDouble("dl", 0.0)),
                            uploadMbps = safeDouble(o.optDouble("ul", 0.0)),
                            pingMs = o.optInt("ping", 0),
                            usedMb = safeDouble(o.optDouble("used", 0.0)),
                            exitIp = o.optString("ip", "")
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun serializeSnapshotsByAccount(
        baseMap: Map<String, FlowSnapshot>,
        prevMap: Map<String, FlowSnapshot>,
        latestMap: Map<String, FlowSnapshot>,
        keepRawInHistory: Boolean
    ): String {
        val allIds = (baseMap.keys + prevMap.keys + latestMap.keys).distinct()
        val root = JSONObject()
        for (accId in allIds) {
            val bucket = JSONObject()
            baseMap[accId]?.let { bucket.put("base", snapshotToJson(it, includeRawSummary = keepRawInHistory)) }
            prevMap[accId]?.let { bucket.put("prev", snapshotToJson(it, includeRawSummary = keepRawInHistory)) }
            latestMap[accId]?.let { bucket.put("latest", snapshotToJson(it, includeRawSummary = true)) }
            if (bucket.length() > 0) {
                root.put(accId, bucket)
            }
        }
        return root.toString()
    }

    fun parseSnapshotsByAccount(
        raw: String
    ): Triple<MutableMap<String, FlowSnapshot>, MutableMap<String, FlowSnapshot>, MutableMap<String, FlowSnapshot>> {
        val baseMap = mutableMapOf<String, FlowSnapshot>()
        val prevMap = mutableMapOf<String, FlowSnapshot>()
        val latestMap = mutableMapOf<String, FlowSnapshot>()
        runCatching {
            val root = JSONObject(raw)
            val keys = root.keys()
            while (keys.hasNext()) {
                val accId = keys.next()
                val bucket = root.optJSONObject(accId) ?: continue
                bucket.optJSONObject("base")?.let(::parseSnapshotObject)?.let { baseMap[accId] = it }
                bucket.optJSONObject("prev")?.let(::parseSnapshotObject)?.let { prevMap[accId] = it }
                bucket.optJSONObject("latest")?.let(::parseSnapshotObject)?.let { latestMap[accId] = it }
            }
        }
        return Triple(baseMap, prevMap, latestMap)
    }

    fun serializeHistoryAndCounts(
        historyMap: Map<String, List<FlowHistoryEntry>>,
        countsMap: Map<String, Int>
    ): Pair<String, String> {
        val histRoot = JSONObject()
        historyMap.forEach { (accId, list) ->
            val arr = JSONArray()
            for (e in list) {
                arr.put(
                    JSONObject().apply {
                        put("ts", e.timestampMillis)
                        put("tu", safeDouble(e.totalUsedMb))
                        put("du", safeDouble(e.domesticUsedMb))
                        put("ru", safeDouble(e.directUsedMb))
                        put("pu", safeDouble(e.publicFreeUsedMb))
                        put("sj", safeDouble(e.stepJumpMb))
                        put("sf", safeDouble(e.stepFreeMb))
                        put("tj", safeDouble(e.totalJumpMb))
                        put("tf", safeDouble(e.totalFreeMb))
                        put("pi", e.pollIndex)
                    }
                )
            }
            histRoot.put(accId, arr)
        }
        val countsRoot = JSONObject()
        countsMap.forEach { (accId, cnt) -> countsRoot.put(accId, cnt) }
        return histRoot.toString() to countsRoot.toString()
    }

    fun parseHistoryMap(raw: String): Map<String, List<FlowHistoryEntry>> {
        return runCatching {
            val root = JSONObject(raw)
            val result = mutableMapOf<String, List<FlowHistoryEntry>>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val accId = keys.next()
                val arr = root.optJSONArray(accId) ?: continue
                val list = buildList(arr.length()) {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        add(
                            FlowHistoryEntry(
                                timestampMillis = o.optLong("ts", 0L),
                                totalUsedMb = safeDouble(o.optDouble("tu", 0.0)),
                                domesticUsedMb = safeDouble(o.optDouble("du", 0.0)),
                                directUsedMb = safeDouble(o.optDouble("ru", 0.0)),
                                publicFreeUsedMb = safeDouble(o.optDouble("pu", 0.0)),
                                stepJumpMb = safeDouble(o.optDouble("sj", 0.0)),
                                stepFreeMb = safeDouble(o.optDouble("sf", 0.0)),
                                totalJumpMb = safeDouble(o.optDouble("tj", 0.0)),
                                totalFreeMb = safeDouble(o.optDouble("tf", 0.0)),
                                pollIndex = o.optInt("pi", i + 1)
                            )
                        )
                    }
                }
                result[accId] = list
            }
            result
        }.getOrDefault(emptyMap())
    }

    fun parsePollCounts(raw: String): Map<String, Int> {
        return runCatching {
            val root = JSONObject(raw)
            val result = mutableMapOf<String, Int>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val accId = keys.next()
                result[accId] = root.optInt(accId, 0)
            }
            result
        }.getOrDefault(emptyMap())
    }

    fun serializeDailyStats(dailyMap: Map<String, List<DailyFlowStat>>): String {
        val root = JSONObject()
        dailyMap.forEach { (accId, list) ->
            val arr = JSONArray()
            for (d in list) {
                arr.put(
                    JSONObject().apply {
                        put("dk", d.dateKey)
                        put("dd", safeDouble(d.domesticDeltaMb))
                        put("fd", safeDouble(d.freeDeltaMb))
                        put("ed", safeDouble(d.endDomesticUsedMb))
                        put("ef", safeDouble(d.endFreeUsedMb))
                        put("sc", d.sampleCount)
                    }
                )
            }
            root.put(accId, arr)
        }
        return root.toString()
    }

    fun parseDailyStatsMap(raw: String): Map<String, List<DailyFlowStat>> {
        return runCatching {
            val root = JSONObject(raw)
            val result = mutableMapOf<String, List<DailyFlowStat>>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val accId = keys.next()
                val arr = root.optJSONArray(accId) ?: continue
                val list = buildList(arr.length()) {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val dk = o.optString("dk", "")
                        if (dk.isNotBlank()) {
                            add(
                                DailyFlowStat(
                                    dateKey = dk,
                                    domesticDeltaMb = safeDouble(o.optDouble("dd", 0.0)),
                                    freeDeltaMb = safeDouble(o.optDouble("fd", 0.0)),
                                    endDomesticUsedMb = safeDouble(o.optDouble("ed", 0.0)),
                                    endFreeUsedMb = safeDouble(o.optDouble("ef", 0.0)),
                                    sampleCount = o.optInt("sc", 1)
                                )
                            )
                        }
                    }
                }
                result[accId] = list
            }
            result
        }.getOrDefault(emptyMap())
    }

    fun snapshotToJson(s: FlowSnapshot, includeRawSummary: Boolean = true): JSONObject = JSONObject().apply {
        put("accountId", s.accountId)
        put("carrier", s.carrier.name)
        put("packageName", s.packageName)
        put("queryTimeMillis", s.queryTimeMillis)
        put("totalUsedMb", safeDouble(s.totalUsedMb))
        put("totalRemainMb", safeDouble(s.totalRemainMb))
        put("totalQuotaMb", safeDouble(s.totalQuotaMb))
        put("domesticUsedMb", safeDouble(s.domesticUsedMb))
        put("domesticRemainMb", safeDouble(s.domesticRemainMb))
        put("directUsedMb", safeDouble(s.directUsedMb))
        put("directRemainMb", safeDouble(s.directRemainMb))
        put("publicFreeUsedMb", safeDouble(s.publicFreeUsedMb))
        put("updatedCookie", s.updatedCookie ?: JSONObject.NULL)
        put("updatedToken", s.updatedToken ?: JSONObject.NULL)
        put("rawSummary", if (includeRawSummary) s.rawSummary else "")
        put("balanceText", s.balanceText)
        put("voiceText", s.voiceText)
        put("pointsText", s.pointsText)
        put("networkMetaText", s.networkMetaText)
        val itemsArr = JSONArray()
        for (item in s.items) {
            val sharedArr = JSONArray()
            for (sc in item.sharedCards) {
                sharedArr.put(
                    JSONObject().apply {
                        put("label", sc.label)
                        put("usedMb", safeDouble(sc.usedMb))
                    }
                )
            }
            itemsArr.put(
                JSONObject().apply {
                    put("title", item.title)
                    put("category", item.category.name)
                    put("usedMb", safeDouble(item.usedMb))
                    put("remainMb", safeDouble(item.remainMb))
                    put("totalMb", safeDouble(item.totalMb))
                    put("isUnlimited", item.isUnlimited)
                    put("endDate", item.endDate)
                    put("isUnshared", item.isUnshared)
                    put("sharedCards", sharedArr)
                    if (item.carryOverTotalMb >= 0.0) {
                        put("carryOverUsedMb", safeDouble(item.carryOverUsedMb))
                        put("carryOverRemainMb", safeDouble(item.carryOverRemainMb))
                        put("carryOverTotalMb", safeDouble(item.carryOverTotalMb))
                    }
                    item.originalCategory?.let { put("origCategory", it.name) }
                }
            )
        }
        put("items", itemsArr)
    }

    fun parseSnapshot(raw: String): FlowSnapshot? {
        return try {
            parseSnapshotObject(JSONObject(raw))
        } catch (_: Exception) {
            null
        }
    }

    fun parseSnapshotObject(obj: JSONObject): FlowSnapshot? {
        return try {
            val accountId = obj.optString("accountId", "")
            if (accountId.isBlank()) return null

            val itemsArr = obj.optJSONArray("items") ?: JSONArray()
            val rawItems = buildList(itemsArr.length()) {
                for (i in 0 until itemsArr.length()) {
                    val itemObj = itemsArr.optJSONObject(i) ?: continue
                    val sharedArr = itemObj.optJSONArray("sharedCards")
                    val sharedCards = if (sharedArr != null) {
                        buildList(sharedArr.length()) {
                            for (j in 0 until sharedArr.length()) {
                                val scObj = sharedArr.optJSONObject(j) ?: continue
                                val lbl = scObj.optString("label", "")
                                if (lbl.isNotBlank()) {
                                    add(
                                        SharedCardUsage(
                                            label = lbl,
                                            usedMb = safeDouble(scObj.optDouble("usedMb", 0.0))
                                        )
                                    )
                                }
                            }
                        }
                    } else {
                        emptyList()
                    }
                    val origCategory = itemObj.optString("origCategory", "")
                        .takeIf { it.isNotBlank() }
                        ?.let { enumValueOrDefault(it, BucketCategory.DOMESTIC) }
                    add(
                        SubPackageItem(
                            title = itemObj.optString("title", ""),
                            category = enumValueOrDefault(itemObj.optString("category"), BucketCategory.DOMESTIC),
                            usedMb = safeDouble(itemObj.optDouble("usedMb", 0.0)),
                            remainMb = safeDouble(itemObj.optDouble("remainMb", 0.0)),
                            totalMb = safeDouble(itemObj.optDouble("totalMb", 0.0)),
                            isUnlimited = itemObj.optBoolean("isUnlimited", false),
                            endDate = itemObj.optString("endDate", ""),
                            isUnshared = itemObj.optBoolean("isUnshared", false),
                            sharedCards = sharedCards,
                            carryOverUsedMb = itemObj.optDouble("carryOverUsedMb", -1.0),
                            carryOverRemainMb = itemObj.optDouble("carryOverRemainMb", -1.0),
                            carryOverTotalMb = itemObj.optDouble("carryOverTotalMb", -1.0),
                            originalCategory = origCategory
                        )
                    )
                }
            }

            val updatedCookie = if (obj.has("updatedCookie") && !obj.isNull("updatedCookie")) {
                obj.optString("updatedCookie", "").takeIf { it.isNotEmpty() }
            } else {
                null
            }
            val updatedToken = if (obj.has("updatedToken") && !obj.isNull("updatedToken")) {
                obj.optString("updatedToken", "").takeIf { it.isNotEmpty() }
            } else {
                null
            }

            val rawSnapshot = FlowSnapshot(
                accountId = accountId,
                carrier = enumValueOrDefault(obj.optString("carrier"), Carrier.UNICOM),
                packageName = obj.optString("packageName", ""),
                queryTimeMillis = obj.optLong("queryTimeMillis", 0L),
                totalUsedMb = safeDouble(obj.optDouble("totalUsedMb", 0.0)),
                totalRemainMb = safeDouble(obj.optDouble("totalRemainMb", 0.0)),
                totalQuotaMb = safeDouble(obj.optDouble("totalQuotaMb", 0.0)),
                domesticUsedMb = safeDouble(obj.optDouble("domesticUsedMb", 0.0)),
                domesticRemainMb = safeDouble(obj.optDouble("domesticRemainMb", 0.0)),
                directUsedMb = safeDouble(obj.optDouble("directUsedMb", 0.0)),
                directRemainMb = safeDouble(obj.optDouble("directRemainMb", 0.0)),
                publicFreeUsedMb = safeDouble(obj.optDouble("publicFreeUsedMb", 0.0)),
                items = rawItems,
                updatedCookie = updatedCookie,
                updatedToken = updatedToken,
                rawSummary = obj.optString("rawSummary", ""),
                balanceText = obj.optString("balanceText", "-"),
                voiceText = obj.optString("voiceText", "-"),
                pointsText = obj.optString("pointsText", "-"),
                networkMetaText = obj.optString("networkMetaText", "")
            )
            FlowCalculator.sanitizeSnapshotNonTrafficItems(rawSnapshot)
        } catch (_: Exception) {
            null
        }
    }

    private fun safeDouble(value: Double): Double =
        if (value.isNaN() || value.isInfinite()) 0.0 else value

    private inline fun <reified T : Enum<T>> enumValueOrDefault(name: String?, default: T): T {
        if (name.isNullOrBlank()) return default
        return try {
            enumValueOf<T>(name)
        } catch (_: IllegalArgumentException) {
            default
        }
    }
}
