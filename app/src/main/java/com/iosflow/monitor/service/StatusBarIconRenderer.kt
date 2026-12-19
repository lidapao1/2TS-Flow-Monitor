package com.iosflow.monitor.service

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.LruCache
import androidx.core.graphics.drawable.IconCompat
import com.iosflow.monitor.data.FlowCalculator
import com.iosflow.monitor.model.FlowDiff
import com.iosflow.monitor.model.FlowSnapshot
import com.iosflow.monitor.model.MonitorSettings
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Renders ultra-crisp 2-line monochrome status-bar metric icons (Live Speed, Jump, Remaining Quota,
 * Free Flow Delta) using pure white alpha silhouettes so Android SystemUI automatically tints them
 * dark on light status bars and white on dark status bars.
 *
 * Uses a thread-safe [LruCache] of 28 small `72x72` bitmaps (~560 KB max) so idle or steady metrics
 * allocate zero bitmaps and incur zero GC churn across Binder IPC.
 */
internal object StatusBarIconRenderer {

    private const val ICON_SIZE_PX = 72

    private val iconCache = object : LruCache<String, IconCompat>(28) {}

    private val condensedBoldTypeface: Typeface by lazy {
        runCatching {
            Typeface.create("sans-serif-condensed", Typeface.BOLD)
        }.getOrDefault(Typeface.DEFAULT_BOLD)
    }

    internal fun formatTwoLineMetric(
        mode: Int,
        downBps: Long,
        upBps: Long,
        snapshot: FlowSnapshot?,
        diff: FlowDiff?,
        includePublicFree: Boolean
    ): Pair<String, String>? {
        return when (mode) {
            MonitorSettings.STATUS_ICON_SPEED -> {
                val totalBps = (downBps.coerceAtLeast(0L) + upBps.coerceAtLeast(0L))
                formatSpeedTwoLines(totalBps)
            }

            MonitorSettings.STATUS_ICON_JUMP -> {
                val jumpMb = (diff?.jumpFromBaselineMb ?: 0.0).coerceAtLeast(0.0)
                formatMbWithSuffix(jumpMb, "跳")
            }

            MonitorSettings.STATUS_ICON_REMAIN -> {
                if (snapshot == null) {
                    "--" to "余量"
                } else {
                    val primary = FlowCalculator.resolvePrimaryQuotaDisplay(snapshot)
                    val isUncappedUsed = primary.label == "通用" && !primary.isDepleted
                    if (isUncappedUsed) {
                        formatMbWithSuffix(snapshot.domesticUsedMb.coerceAtLeast(0.0), "用")
                    } else {
                        formatMbWithSuffix(snapshot.domesticRemainMb.coerceAtLeast(0.0), "剩")
                    }
                }
            }

            MonitorSettings.STATUS_ICON_FREE -> {
                val directDelta = diff?.directDeltaFromBaselineMb ?: 0.0
                val pubDelta = if (includePublicFree) (diff?.publicFreeDeltaFromBaselineMb ?: 0.0) else 0.0
                val freeMb = (directDelta + pubDelta).coerceAtLeast(0.0)
                formatMbWithSuffix(freeMb, "免")
            }

            else -> null
        }
    }

    internal fun formatSpeedTwoLines(bytesPerSec: Long): Pair<String, String> {
        val safeBps = bytesPerSec.coerceAtLeast(0L)
        if (safeBps < 512L) {
            return "0" to "KB/s"
        }
        val kb = safeBps / 1024.0
        if (kb < 1000.0) {
            val roundedKb = kb.roundToInt().coerceIn(1, 999)
            return roundedKb.toString() to "KB/s"
        }
        val mb = kb / 1024.0
        return if (mb < 10.0) {
            String.format(Locale.US, "%.1f", mb) to "MB/s"
        } else if (mb < 100.0) {
            String.format(Locale.US, "%.1f", mb) to "MB/s"
        } else {
            mb.roundToInt().toString() to "MB/s"
        }
    }

    internal fun formatMbWithSuffix(mbRaw: Double, tag: String): Pair<String, String> {
        if (mbRaw.isNaN() || mbRaw.isInfinite() || mbRaw < 0.005) {
            return "0" to "M$tag"
        }
        return when {
            mbRaw < 1.0 -> {
                val kb = (mbRaw * 1024.0).roundToInt().coerceIn(1, 999)
                kb.toString() to "K$tag"
            }

            mbRaw < 100.0 -> {
                String.format(Locale.US, "%.1f", mbRaw) to "M$tag"
            }

            mbRaw < 1024.0 -> {
                mbRaw.roundToInt().toString() to "M$tag"
            }

            else -> {
                val gb = mbRaw / 1024.0
                when {
                    gb < 100.0 -> String.format(Locale.US, "%.1f", gb) to "G$tag"
                    gb < 10000.0 -> gb.roundToInt().toString() to "G$tag"
                    else -> "9999" to "G$tag"
                }
            }
        }
    }

    fun getOrCreateIcon(
        mode: Int,
        downBps: Long,
        upBps: Long,
        snapshot: FlowSnapshot?,
        diff: FlowDiff?,
        includePublicFree: Boolean
    ): Pair<IconCompat, String>? {
        val lines = formatTwoLineMetric(
            mode = mode,
            downBps = downBps,
            upBps = upBps,
            snapshot = snapshot,
            diff = diff,
            includePublicFree = includePublicFree
        ) ?: return null
        val (topLine, bottomLine) = lines
        val cacheKey = "$topLine|$bottomLine"
        synchronized(iconCache) {
            iconCache.get(cacheKey)?.let { return it to cacheKey }
        }
        val rendered = renderTwoLineBitmapIcon(topLine, bottomLine)
        synchronized(iconCache) {
            iconCache.put(cacheKey, rendered)
        }
        return rendered to cacheKey
    }

    private fun renderTwoLineBitmapIcon(topLine: String, bottomLine: String): IconCompat {
        val bitmap = Bitmap.createBitmap(ICON_SIZE_PX, ICON_SIZE_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val centerX = ICON_SIZE_PX / 2f

        val topPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = condensedBoldTypeface
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
            textSize = when {
                topLine.length <= 2 -> 40f
                topLine.length == 3 -> 36f
                topLine.length == 4 -> 30f
                else -> 26f
            }
        }

        val bottomPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = condensedBoldTypeface
            isFakeBoldText = true
            textAlign = Paint.Align.CENTER
            textSize = if (bottomLine.length <= 2) 23f else 21f
        }

        // Fit horizontally if unusually wide
        val maxWidth = ICON_SIZE_PX - 4f
        val measuredTop = topPaint.measureText(topLine)
        if (measuredTop > maxWidth && measuredTop > 0f) {
            topPaint.textSize *= (maxWidth / measuredTop)
        }
        val measuredBottom = bottomPaint.measureText(bottomLine)
        if (measuredBottom > maxWidth && measuredBottom > 0f) {
            bottomPaint.textSize *= (maxWidth / measuredBottom)
        }

        val topMetrics = topPaint.fontMetrics
        val topBaseline = 24f - (topMetrics.ascent + topMetrics.descent) / 2f
        canvas.drawText(topLine, centerX, topBaseline, topPaint)

        val bottomMetrics = bottomPaint.fontMetrics
        val bottomBaseline = 56f - (bottomMetrics.ascent + bottomMetrics.descent) / 2f
        canvas.drawText(bottomLine, centerX, bottomBaseline, bottomPaint)

        return IconCompat.createWithBitmap(bitmap)
    }
}
