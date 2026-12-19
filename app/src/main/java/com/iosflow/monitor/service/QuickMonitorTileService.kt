package com.iosflow.monitor.service

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.iosflow.monitor.MainActivity
import com.iosflow.monitor.data.FlowCalculator
import com.iosflow.monitor.data.FlowStorage

class QuickMonitorTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        syncTile()
    }

    override fun onTileAdded() {
        super.onTileAdded()
        syncTile()
    }

    override fun onClick() {
        super.onClick()
        val storage = FlowStorage.getInstance(applicationContext)
        val canRun = FloatWindowService.canRunMonitor(this, storage.settings.value)
        if (!canRun || storage.activeAccount == null) {
            val launchIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pi = PendingIntent.getActivity(
                    this,
                    201,
                    launchIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                startActivityAndCollapse(pi)
            } else {
                @Suppress("DEPRECATION")
                @SuppressLint("StartActivityAndCollapseDeprecated")
                startActivityAndCollapse(launchIntent)
            }
            return
        }

        val running = storage.isOverlayRunning.value
        if (running) {
            FloatWindowService.stop(applicationContext)
        } else {
            FloatWindowService.start(applicationContext)
        }
        syncTile(overrideRunning = !running)
    }

    private fun syncTile(overrideRunning: Boolean? = null) {
        val tile = qsTile ?: return
        val storage = FlowStorage.getInstance(applicationContext)
        val curSettings = storage.settings.value
        val running = overrideRunning ?: storage.isOverlayRunning.value
        val activeAcc = storage.activeAccount
        val snapshot = storage.latestSnapshot.value?.takeIf { activeAcc != null && it.accountId == activeAcc.id }
        val baseline = storage.baselineSnapshot.value?.takeIf { activeAcc != null && it.accountId == activeAcc.id }
        val previous = storage.previousSnapshot.value?.takeIf { activeAcc != null && it.accountId == activeAcc.id }
        val diff = FlowCalculator.computeDiff(
            baseline = baseline,
            previous = previous,
            current = snapshot,
            unlimitedCountAsFree = curSettings.unlimitedCountAsFree,
            provinceCountAsFree = curSettings.provinceCountAsFree,
            includePublicFreeInDelta = curSettings.includePublicFreeInDelta
        )

        val canRun = FloatWindowService.canRunMonitor(this, curSettings)
        tile.label = if (curSettings.showsDesktopOverlay) "2TS 监控" else "2TS 状态栏"
        tile.state = when {
            !canRun || activeAcc == null -> Tile.STATE_INACTIVE
            running -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val activeErr = storage.lastErrorByAccount.value[activeAcc?.id]
            tile.subtitle = when {
                !canRun -> "需授权悬浮"
                activeAcc == null -> "未选账号"
                !activeErr.isNullOrBlank() -> if (FlowCalculator.isAuthExpiredErrorMessage(activeErr)) "⚠️ 会话待重登" else "⚠️ 查询异常"
                running && snapshot != null -> FlowCalculator.resolvePrimaryQuotaDisplay(snapshot).let { q ->
                    "${if (q.label == "通余") "余" else "用"}${q.valueText}·跳${FlowCalculator.formatCompactMb(diff?.jumpFromBaselineMb ?: 0.0)}"
                }
                running -> "监测中"
                else -> "点击开启"
            }
        }
        runCatching { tile.updateTile() }
    }

    companion object {
        @Volatile
        private var lastRequestAtMs: Long = 0L

        fun requestSync(context: Context, force: Boolean = false) {
            val now = System.currentTimeMillis()
            if (!force && now - lastRequestAtMs < 1_500L) return
            lastRequestAtMs = now
            runCatching {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, QuickMonitorTileService::class.java)
                )
            }
        }
    }
}
