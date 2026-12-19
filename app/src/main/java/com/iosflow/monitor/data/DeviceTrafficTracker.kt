package com.iosflow.monitor.data

import android.app.usage.NetworkStatsManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.TrafficStats
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

data class DeviceDailyTraffic(
    val dateKey: String,
    val cellularBytes: Long,
    val wifiBytes: Long
) {
    val cellularMb: Double get() = cellularBytes / (1024.0 * 1024.0)
    val wifiMb: Double get() = wifiBytes / (1024.0 * 1024.0)
    val totalMb: Double get() = (cellularBytes + wifiBytes) / (1024.0 * 1024.0)
}

data class RealFreeFlowComparison(
    val localCellularMb: Double,
    val carrierJumpMb: Double,
    val savedCellularMb: Double,
    val realFreeRatePct: Double,
    val summaryText: String
)

/**
 * Lightweight, reboot-safe local cellular vs Wi-Fi daily traffic tracker inspired by DataMonitor.
 * Requires zero special permissions (uses [TrafficStats] monotonic boot counters with midnight
 * rollover archiving, optionally seeded on first run from [NetworkStatsManager.querySummaryForDevice]).
 */
object DeviceTrafficTracker {

    private const val PREFS_NAME = "2ts_device_traffic_v1"
    private const val KEY_DATE = "cur_date"
    private const val KEY_LAST_BOOT_MOB = "last_boot_mob"
    private const val KEY_LAST_BOOT_WIFI = "last_boot_wifi"
    private const val KEY_ACCUM_MOB = "accum_mob"
    private const val KEY_ACCUM_WIFI = "accum_wifi"
    private const val KEY_HISTORY_JSON = "history_json"

    private const val PERSIST_INTERVAL_MS = 3 * 60_000L

    private val lock = Any()

    @Volatile
    private var cachedTodayTraffic: DeviceDailyTraffic? = null

    private var loadedFromPrefs = false
    private var memDateKey = ""
    private var memLastBootMob = 0L
    private var memLastBootWifi = 0L
    private var memAccumMob = 0L
    private var memAccumWifi = 0L
    private var memHistory: List<DeviceDailyTraffic> = emptyList()
    private var lastReconcileAndPersistMs = 0L

    fun currentCachedToday(): DeviceDailyTraffic? = cachedTodayTraffic

    /**
     * Ultra-low-overhead background sampler for 5s–30s polling loops: updates live RAM counters
     * via kernel [TrafficStats] immediately while coalescing [NetworkStatsManager] Binder IPC and
     * [android.content.SharedPreferences] flash writes to at most once every 3 minutes.
     */
    fun sampleTodayFast(context: Context): DeviceDailyTraffic {
        return sampleInternal(context, forceReconcileAndPersist = false).first
    }

    fun sampleTodayAndHistory(context: Context): Pair<DeviceDailyTraffic, List<DeviceDailyTraffic>> {
        return sampleInternal(context, forceReconcileAndPersist = true)
    }

    private fun sampleInternal(
        context: Context,
        forceReconcileAndPersist: Boolean
    ): Pair<DeviceDailyTraffic, List<DeviceDailyTraffic>> {
        val appCtx = context.applicationContext
        val nowMs = System.currentTimeMillis()
        val todayKey = FlowStorage.formatDateKey(nowMs)

        val rawMobRx = TrafficStats.getMobileRxBytes().coerceAtLeast(0L)
        val rawMobTx = TrafficStats.getMobileTxBytes().coerceAtLeast(0L)
        val curMob = rawMobRx + rawMobTx

        val rawTotRx = TrafficStats.getTotalRxBytes().coerceAtLeast(0L)
        val rawTotTx = TrafficStats.getTotalTxBytes().coerceAtLeast(0L)
        val curTotal = (rawTotRx + rawTotTx).coerceAtLeast(curMob)
        val curWifi = (curTotal - curMob).coerceAtLeast(0L)

        synchronized(lock) {
            val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            if (!loadedFromPrefs) {
                memDateKey = prefs.getString(KEY_DATE, "").orEmpty()
                memHistory = parseHistory(prefs.getString(KEY_HISTORY_JSON, "[]").orEmpty())
                memAccumMob = prefs.getLong(KEY_ACCUM_MOB, 0L).coerceAtLeast(0L)
                memAccumWifi = prefs.getLong(KEY_ACCUM_WIFI, 0L).coerceAtLeast(0L)
                memLastBootMob = prefs.getLong(KEY_LAST_BOOT_MOB, curMob)
                memLastBootWifi = prefs.getLong(KEY_LAST_BOOT_WIFI, curWifi)
                loadedFromPrefs = true
            }

            if (memDateKey.isEmpty()) {
                val (seedMob, seedWifi) = tryQuerySystemDeviceTodayBytes(appCtx, nowMs)
                memDateKey = todayKey
                memLastBootMob = curMob
                memLastBootWifi = curWifi
                memAccumMob = seedMob
                memAccumWifi = seedWifi
                lastReconcileAndPersistMs = nowMs
                prefs.edit()
                    .putString(KEY_DATE, todayKey)
                    .putLong(KEY_LAST_BOOT_MOB, curMob)
                    .putLong(KEY_LAST_BOOT_WIFI, curWifi)
                    .putLong(KEY_ACCUM_MOB, seedMob)
                    .putLong(KEY_ACCUM_WIFI, seedWifi)
                    .apply()
                val today = DeviceDailyTraffic(todayKey, seedMob, seedWifi)
                cachedTodayTraffic = today
                return today to (memHistory.filterNot { it.dateKey == todayKey } + today)
            }

            if (memDateKey != todayKey) {
                if (memAccumMob > 0L || memAccumWifi > 0L) {
                    memHistory = (memHistory.filterNot { it.dateKey == memDateKey } +
                        DeviceDailyTraffic(memDateKey, memAccumMob, memAccumWifi)).takeLast(14)
                }
                val (seedMob, seedWifi) = tryQuerySystemDeviceTodayBytes(appCtx, nowMs)
                memDateKey = todayKey
                memLastBootMob = curMob
                memLastBootWifi = curWifi
                memAccumMob = seedMob
                memAccumWifi = seedWifi
                lastReconcileAndPersistMs = nowMs
                prefs.edit()
                    .putString(KEY_DATE, todayKey)
                    .putLong(KEY_LAST_BOOT_MOB, curMob)
                    .putLong(KEY_LAST_BOOT_WIFI, curWifi)
                    .putLong(KEY_ACCUM_MOB, seedMob)
                    .putLong(KEY_ACCUM_WIFI, seedWifi)
                    .putString(KEY_HISTORY_JSON, encodeHistory(memHistory))
                    .apply()
                val today = DeviceDailyTraffic(todayKey, seedMob, seedWifi)
                cachedTodayTraffic = today
                return today to (memHistory + today)
            }

            val deltaMob = computeCounterDelta(previousBootBytes = memLastBootMob, currentBootBytes = curMob)
            val deltaWifi = computeCounterDelta(previousBootBytes = memLastBootWifi, currentBootBytes = curWifi)
            memAccumMob += deltaMob
            memAccumWifi += deltaWifi
            memLastBootMob = curMob
            memLastBootWifi = curWifi

            val shouldReconcile = forceReconcileAndPersist ||
                (nowMs - lastReconcileAndPersistMs >= PERSIST_INTERVAL_MS)
            if (shouldReconcile) {
                val (sysMob, sysWifi) = tryQuerySystemDeviceTodayBytes(appCtx, nowMs)
                if (sysMob > memAccumMob) memAccumMob = sysMob
                if (sysWifi > memAccumWifi) memAccumWifi = sysWifi
                lastReconcileAndPersistMs = nowMs
                prefs.edit()
                    .putLong(KEY_LAST_BOOT_MOB, memLastBootMob)
                    .putLong(KEY_LAST_BOOT_WIFI, memLastBootWifi)
                    .putLong(KEY_ACCUM_MOB, memAccumMob)
                    .putLong(KEY_ACCUM_WIFI, memAccumWifi)
                    .apply()
            }

            val today = DeviceDailyTraffic(todayKey, memAccumMob, memAccumWifi)
            cachedTodayTraffic = today
            return today to (memHistory.filterNot { it.dateKey == todayKey } + today)
        }
    }

    internal fun computeCounterDelta(previousBootBytes: Long, currentBootBytes: Long): Long {
        val safeCur = currentBootBytes.coerceAtLeast(0L)
        val safePrev = previousBootBytes.coerceAtLeast(0L)
        return if (safeCur >= safePrev) {
            safeCur - safePrev
        } else {
            // Device rebooted since last sample: boot counter restarted from 0
            safeCur
        }
    }

    internal fun computeRealFreeFlowComparison(
        localCellularMb: Double,
        carrierDomesticJumpMb: Double
    ): RealFreeFlowComparison {
        val cellMb = localCellularMb.takeIf { !it.isNaN() && !it.isInfinite() }?.coerceAtLeast(0.0) ?: 0.0
        val jumpMb = carrierDomesticJumpMb.takeIf { !it.isNaN() && !it.isInfinite() }?.coerceAtLeast(0.0) ?: 0.0
        val savedMb = (cellMb - jumpMb).coerceAtLeast(0.0)
        val ratePct = when {
            cellMb < 0.05 -> 0.0
            jumpMb >= cellMb -> 0.0
            else -> ((savedMb / cellMb) * 100.0).coerceIn(0.0, 100.0)
        }
        val summary = when {
            cellMb < 0.5 && jumpMb < 0.5 ->
                "今日暂无明显蜂窝消耗，使用移动数据后自动对比本机网卡流量与运营商计费差额"
            cellMb >= jumpMb + 1.0 ->
                String.format(
                    Locale.US,
                    "本机蜂窝实际收发 %s，运营商仅计通用 %s，真实省流 %s（实测免流率 %.1f%%）",
                    FlowCalculator.formatMb(cellMb),
                    FlowCalculator.formatMb(jumpMb),
                    FlowCalculator.formatMb(savedMb),
                    ratePct
                )
            jumpMb > cellMb + 5.0 ->
                String.format(
                    Locale.US,
                    "运营商今日通用跳点 %s 高于本机统计 %s（可能含热点共享、副机消耗或账单延迟入账）",
                    FlowCalculator.formatMb(jumpMb),
                    FlowCalculator.formatMb(cellMb)
                )
            else ->
                String.format(
                    Locale.US,
                    "本机蜂窝消耗 %s 与运营商通用计费 %s 基本一致（当前接近全额计入通用流量）",
                    FlowCalculator.formatMb(cellMb),
                    FlowCalculator.formatMb(jumpMb)
                )
        }
        return RealFreeFlowComparison(
            localCellularMb = cellMb,
            carrierJumpMb = jumpMb,
            savedCellularMb = savedMb,
            realFreeRatePct = ratePct,
            summaryText = summary
        )
    }

    @Suppress("DEPRECATION")
    private fun tryQuerySystemDeviceTodayBytes(context: Context, nowMs: Long): Pair<Long, Long> {
        val nsm = context.getSystemService(Context.NETWORK_STATS_SERVICE) as? NetworkStatsManager
            ?: return 0L to 0L
        val startOfDayMs = LocalDate.now()
            .atStartOfDay(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()
        val wifiBytes = runCatching {
            val bucket = nsm.querySummaryForDevice(ConnectivityManager.TYPE_WIFI, null, startOfDayMs, nowMs)
            (bucket.rxBytes.coerceAtLeast(0L) + bucket.txBytes.coerceAtLeast(0L))
        }.getOrDefault(0L)
        val mobBytes = runCatching {
            val bucket = nsm.querySummaryForDevice(ConnectivityManager.TYPE_MOBILE, null, startOfDayMs, nowMs)
            (bucket.rxBytes.coerceAtLeast(0L) + bucket.txBytes.coerceAtLeast(0L))
        }.getOrDefault(0L)
        return mobBytes to wifiBytes
    }

    private fun parseHistory(raw: String): List<DeviceDailyTraffic> {
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val key = o.optString("d", "")
                    if (key.isNotBlank()) {
                        add(
                            DeviceDailyTraffic(
                                dateKey = key,
                                cellularBytes = o.optLong("m", 0L).coerceAtLeast(0L),
                                wifiBytes = o.optLong("w", 0L).coerceAtLeast(0L)
                            )
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun encodeHistory(list: List<DeviceDailyTraffic>): String {
        val arr = JSONArray()
        for (item in list.takeLast(14)) {
            arr.put(
                JSONObject().apply {
                    put("d", item.dateKey)
                    put("m", item.cellularBytes)
                    put("w", item.wifiBytes)
                }
            )
        }
        return arr.toString()
    }
}
