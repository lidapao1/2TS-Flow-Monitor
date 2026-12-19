package com.iosflow.monitor.data

import android.app.AppOpsManager
import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.ConnectivityManager
import android.os.Build
import android.os.Process
import android.provider.Settings
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.max

data class AppTrafficUsageItem(
    val uid: Int,
    val appName: String,
    val packageName: String,
    val rxBytes: Long,
    val txBytes: Long,
    val shareFraction: Float,
    val iconBitmap: ImageBitmap? = null
) {
    val totalBytes: Long get() = rxBytes + txBytes
    val totalMb: Double get() = totalBytes / (1024.0 * 1024.0)
}

/**
 * On-demand per-app cellular & Wi-Fi traffic ranking helper powered by [NetworkStatsManager].
 * Zero background threads or polling: executes strictly on-demand when the user views
 * "本机与排行" inside [com.iosflow.monitor.ui.screens.FlowHistorySheet] to catch background
 * apps leaking general cellular data ("流量刺客").
 */
object AppTrafficRankingHelper {

    fun hasUsageAccessPermission(context: Context): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
            ?: return false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun openUsageAccessSettings(context: Context) {
        runCatching {
            val intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    @Suppress("DEPRECATION")
    fun queryTodayTopApps(
        context: Context,
        cellular: Boolean = true,
        startMillisOverride: Long? = null,
        limit: Int = 18
    ): List<AppTrafficUsageItem> {
        val appCtx = context.applicationContext
        if (!hasUsageAccessPermission(appCtx)) return emptyList()
        val nsm = appCtx.getSystemService(Context.NETWORK_STATS_SERVICE) as? NetworkStatsManager
            ?: return emptyList()
        val nowMs = System.currentTimeMillis()
        val startMs = startMillisOverride ?: LocalDate.now()
            .atStartOfDay(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()
        val netType = if (cellular) ConnectivityManager.TYPE_MOBILE else ConnectivityManager.TYPE_WIFI

        val rxByUid = HashMap<Int, Long>()
        val txByUid = HashMap<Int, Long>()

        runCatching {
            val stats = nsm.querySummary(netType, null, startMs, nowMs) ?: return emptyList()
            try {
                val bucket = NetworkStats.Bucket()
                while (stats.hasNextBucket()) {
                    stats.getNextBucket(bucket)
                    val uid = bucket.uid
                    val rx = bucket.rxBytes.coerceAtLeast(0L)
                    val tx = bucket.txBytes.coerceAtLeast(0L)
                    if (rx == 0L && tx == 0L) continue
                    rxByUid[uid] = (rxByUid[uid] ?: 0L) + rx
                    txByUid[uid] = (txByUid[uid] ?: 0L) + tx
                }
            } finally {
                runCatching { stats.close() }
            }
        }

        if (rxByUid.isEmpty()) return emptyList()

        val sortedUids = rxByUid.keys
            .map { uid ->
                val rx = rxByUid[uid] ?: 0L
                val tx = txByUid[uid] ?: 0L
                Triple(uid, rx, tx)
            }
            .filter { (_, rx, tx) -> (rx + tx) >= 16_384L } // >= 16 KB
            .sortedByDescending { (_, rx, tx) -> rx + tx }
            .take(limit)

        if (sortedUids.isEmpty()) return emptyList()
        val maxTotal = max(1L, sortedUids.first().let { it.second + it.third })
        val pm = appCtx.packageManager

        return sortedUids.map { (uid, rx, tx) ->
            val (label, pkg, icon) = resolveUidDisplay(pm, uid)
            AppTrafficUsageItem(
                uid = uid,
                appName = label,
                packageName = pkg,
                rxBytes = rx,
                txBytes = tx,
                shareFraction = ((rx + tx).toDouble() / maxTotal.toDouble()).toFloat().coerceIn(0.02f, 1f),
                iconBitmap = icon
            )
        }
    }

    private fun resolveUidDisplay(
        pm: android.content.pm.PackageManager,
        uid: Int
    ): Triple<String, String, ImageBitmap?> {
        when (uid) {
            NetworkStats.Bucket.UID_TETHERING -> return Triple("热点与网络共享", "android.tethering", null)
            NetworkStats.Bucket.UID_REMOVED -> return Triple("已卸载应用", "android.removed", null)
            0, Process.SYSTEM_UID -> return Triple("Android 系统核心", "android", null)
        }
        val pkgs = runCatching { pm.getPackagesForUid(uid) }.getOrNull()
        val primaryPkg = pkgs?.firstOrNull { !it.isNullOrBlank() }.orEmpty()
        if (primaryPkg.isNotEmpty()) {
            val appInfo = runCatching { pm.getApplicationInfo(primaryPkg, 0) }.getOrNull()
            if (appInfo != null) {
                val rawLabel = runCatching { pm.getApplicationLabel(appInfo).toString().trim() }
                    .getOrDefault(primaryPkg)
                val label = if (pkgs != null && pkgs.size > 1 && !rawLabel.contains("共享")) {
                    rawLabel
                } else {
                    rawLabel
                }
                val iconBmp = runCatching {
                    drawableToSmallImageBitmap(pm.getApplicationIcon(appInfo), 72)
                }.getOrNull()
                return Triple(label.ifBlank { primaryPkg }, primaryPkg, iconBmp)
            }
        }
        return Triple("系统组件 (UID $uid)", primaryPkg.ifBlank { "uid:$uid" }, null)
    }

    private fun drawableToSmallImageBitmap(drawable: Drawable, sizePx: Int): ImageBitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            val src = drawable.bitmap
            if (src.width <= sizePx && src.height <= sizePx) {
                return src.asImageBitmap()
            }
            return Bitmap.createScaledBitmap(src, sizePx, sizePx, true).asImageBitmap()
        }
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, sizePx, sizePx)
        drawable.draw(canvas)
        return bmp.asImageBitmap()
    }
}
