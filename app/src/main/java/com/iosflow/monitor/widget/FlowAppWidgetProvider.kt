package com.iosflow.monitor.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.view.View
import android.widget.RemoteViews
import com.iosflow.monitor.MainActivity
import com.iosflow.monitor.R
import com.iosflow.monitor.data.FlowCalculator
import com.iosflow.monitor.data.FlowStorage
import com.iosflow.monitor.model.QueryResult
import com.iosflow.monitor.network.KeepAliveCookieInspector
import com.iosflow.monitor.network.MultiCarrierRepository
import com.iosflow.monitor.network.RedactedLogFormatter
import com.iosflow.monitor.service.FloatWindowService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class FlowAppWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        updateAll(context, appWidgetManager, appWidgetIds)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_WIDGET_REFRESH) {
            val pendingResult = goAsync()
            val appContext = context.applicationContext
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            scope.launch {
                try {
                    val storage = FlowStorage.getInstance(appContext)
                    val acc = storage.activeAccount
                    if (acc != null) {
                        when (val res = withTimeoutOrNull(8_500L) { MultiCarrierRepository.queryFlow(acc) }) {
                            is QueryResult.Success -> {
                                storage.recordSnapshot(res.snapshot)
                                storage.setAccountQueryError(acc.id, null)
                                storage.setDiagnosticLog("[桌面小组件][${acc.carrier.displayName}] 刷新成功\n${res.snapshot.rawSummary}")
                            }
                            is QueryResult.Error -> {
                                if (!res.updatedCookie.isNullOrBlank() || !res.updatedToken.isNullOrBlank()) {
                                    storage.updateAccountCookieSilently(acc.id, res.updatedCookie.orEmpty(), res.updatedToken)
                                }
                                storage.setAccountQueryError(acc.id, res.message)
                            }
                            null -> Unit
                        }
                    }
                    updateAll(appContext)
                } finally {
                    runCatching { pendingResult.finish() }
                    scope.cancel()
                }
            }
        } else if (intent.action == ACTION_WIDGET_SWITCH_ACCOUNT) {
            val appContext = context.applicationContext
            val storage = FlowStorage.getInstance(appContext)
            val list = storage.accounts.value
            if (list.size >= 2) {
                val curIdx = list.indexOfFirst { it.id == storage.activeAccountId.value }.let { if (it < 0) 0 else it }
                val next = list[(curIdx + 1) % list.size]
                storage.setActiveAccount(next.id)
                val cached = storage.latestByAccount.value[next.id]
                val isStale = cached == null || (System.currentTimeMillis() - cached.queryTimeMillis >= 45_000L)
                updateAll(appContext)
                if (storage.isOverlayRunning.value) {
                    if (isStale) {
                        FloatWindowService.sendAction(appContext, FloatWindowService.ACTION_REFRESH_NOW)
                    }
                } else if (isStale) {
                    val pendingResult = goAsync()
                    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                    scope.launch {
                        try {
                            when (val res = withTimeoutOrNull(8_500L) { MultiCarrierRepository.queryFlow(next) }) {
                                is QueryResult.Success -> {
                                    storage.recordSnapshot(res.snapshot)
                                    storage.setAccountQueryError(next.id, null)
                                }
                                is QueryResult.Error -> {
                                    if (!res.updatedCookie.isNullOrBlank() || !res.updatedToken.isNullOrBlank()) {
                                        storage.updateAccountCookieSilently(next.id, res.updatedCookie.orEmpty(), res.updatedToken)
                                    }
                                    if (res.authExpired) {
                                        storage.setAccountQueryError(next.id, res.message)
                                    }
                                }
                                null -> Unit
                            }
                            updateAll(appContext)
                        } finally {
                            runCatching { pendingResult.finish() }
                            scope.cancel()
                        }
                    }
                }
            }
        }
    }

    companion object {
        const val ACTION_WIDGET_REFRESH = "com.iosflow.monitor.action.WIDGET_REFRESH"
        const val ACTION_WIDGET_SWITCH_ACCOUNT = "com.iosflow.monitor.action.WIDGET_SWITCH_ACCOUNT"

        fun updateAll(
            context: Context,
            manager: AppWidgetManager = AppWidgetManager.getInstance(context),
            explicitIds: IntArray? = null
        ) {
            runCatching {
                val appContext = context.applicationContext
                val ids = explicitIds ?: manager.getAppWidgetIds(
                    ComponentName(appContext, FlowAppWidgetProvider::class.java)
                )
                if (ids.isEmpty()) return

                val storage = FlowStorage.getInstance(appContext)
                val curSettings = storage.settings.value
                val account = storage.activeAccount
                val snapshot = storage.latestSnapshot.value?.takeIf { account != null && it.accountId == account.id }
                val baseSnap = storage.baselineSnapshot.value?.takeIf { account != null && it.accountId == account.id }
                val prevSnap = storage.previousSnapshot.value?.takeIf { account != null && it.accountId == account.id }
                val diff = FlowCalculator.computeDiff(
                    baseline = baseSnap,
                    previous = prevSnap,
                    current = snapshot,
                    unlimitedCountAsFree = curSettings.unlimitedCountAsFree,
                    provinceCountAsFree = curSettings.provinceCountAsFree,
                    includePublicFreeInDelta = curSettings.includePublicFreeInDelta
                )

                val views = RemoteViews(appContext.packageName, R.layout.widget_flow_card)
                val titleText = FlowCalculator.buildWidgetTitle(account, snapshot)
                views.setTextViewText(R.id.widget_title, titleText)

                val stats = storage.keepAliveStatsByAccount.value[account?.id]
                val uptimeLabel = if (stats != null && stats.sessionStartMillis > 0L) {
                    val anchor = maxOf(stats.lastSuccessMillis, stats.lastHeartbeatMillis)
                        .takeIf { it > 0L } ?: System.currentTimeMillis()
                    " · 在线${KeepAliveCookieInspector.formatUptime((anchor - stats.sessionStartMillis).coerceAtLeast(0L))}"
                } else {
                    ""
                }
                val timeStr = if (snapshot != null && snapshot.queryTimeMillis > 0L) {
                    SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(snapshot.queryTimeMillis)) + uptimeLabel
                } else {
                    "--:--"
                }
                views.setTextViewText(R.id.widget_time, timeStr)

                if (snapshot != null) {
                    val quotaDisplay = FlowCalculator.resolvePrimaryQuotaDisplay(snapshot)
                    val jumpMb = diff?.jumpFromBaselineMb ?: 0.0
                    val pubFreeDelta = if (curSettings.includePublicFreeInDelta) {
                        diff?.publicFreeDeltaFromBaselineMb ?: 0.0
                    } else {
                        0.0
                    }
                    val freeMb = ((diff?.directDeltaFromBaselineMb ?: 0.0) + pubFreeDelta).coerceAtLeast(0.0)
                    views.setTextViewText(R.id.widget_remain_label, quotaDisplay.label)
                    views.setTextViewText(R.id.widget_remain_val, quotaDisplay.valueText)
                    views.setTextColor(
                        R.id.widget_remain_val,
                        if (quotaDisplay.isDepleted) Color.parseColor("#FF6961") else Color.parseColor("#87CEFA")
                    )
                    views.setTextViewText(R.id.widget_jump_val, FlowCalculator.formatCompactMb(jumpMb))
                    views.setTextColor(
                        R.id.widget_jump_val,
                        if (jumpMb > 0.01) Color.parseColor("#FF9F0A") else Color.parseColor("#30D158")
                    )
                    views.setTextViewText(R.id.widget_free_val, FlowCalculator.formatCompactMb(freeMb))
                    views.setTextViewText(R.id.widget_balance_val, snapshot.balanceText.ifBlank { "-" })

                    val accErr = account?.id?.let { storage.lastErrorByAccount.value[it] }
                    if (!accErr.isNullOrBlank()) {
                        views.setTextViewText(R.id.widget_footer_summary, "⚠️ ${RedactedLogFormatter.redact(accErr)}")
                        views.setTextColor(R.id.widget_footer_summary, Color.parseColor("#FF6961"))
                    } else {
                        val daysLeft = FlowCalculator.computeDaysLeftInBillingCycle(storage.settings.value.billingCycleDay)
                        val isUncappedDom = quotaDisplay.label == "通用" && !quotaDisplay.isDepleted
                        val dailyAllow = when {
                            snapshot.domesticRemainMb > 0.0 ->
                                FlowCalculator.formatCompactMb(snapshot.domesticRemainMb / daysLeft.toDouble())
                            isUncappedDom -> "不限量"
                            else -> "-"
                        }
                        val freeRateStr = if (jumpMb + freeMb > 0.001) {
                            String.format(Locale.US, "%.1f%%", (freeMb / (jumpMb + freeMb)) * 100.0)
                        } else {
                            "100%"
                        }
                        views.setTextViewText(
                            R.id.widget_footer_summary,
                            "账期余${daysLeft}天 · 日均可用 $dailyAllow · 免流率 $freeRateStr"
                        )
                        views.setTextColor(R.id.widget_footer_summary, Color.parseColor("#9AA7BD"))
                    }
                } else {
                    views.setTextViewText(R.id.widget_remain_label, "通余")
                    views.setTextViewText(R.id.widget_remain_val, "--")
                    views.setTextColor(R.id.widget_remain_val, Color.parseColor("#87CEFA"))
                    views.setTextViewText(R.id.widget_jump_val, "0.00M")
                    views.setTextColor(R.id.widget_jump_val, Color.parseColor("#30D158"))
                    views.setTextViewText(R.id.widget_free_val, "0.00M")
                    views.setTextViewText(R.id.widget_balance_val, "-")
                    val accErr = account?.id?.let { storage.lastErrorByAccount.value[it] }
                    if (!accErr.isNullOrBlank()) {
                        views.setTextViewText(R.id.widget_footer_summary, "⚠️ ${RedactedLogFormatter.redact(accErr)}")
                        views.setTextColor(R.id.widget_footer_summary, Color.parseColor("#FF6961"))
                    } else {
                        views.setTextViewText(R.id.widget_footer_summary, "点击卡片打开 2TS 查看套餐详情")
                        views.setTextColor(R.id.widget_footer_summary, Color.parseColor("#9AA7BD"))
                    }
                }

                val launchIntent = Intent(appContext, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                val rootPi = PendingIntent.getActivity(
                    appContext,
                    301,
                    launchIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                views.setOnClickPendingIntent(R.id.widget_root, rootPi)

                val refreshIntent = Intent(appContext, FlowAppWidgetProvider::class.java).apply {
                    action = ACTION_WIDGET_REFRESH
                }
                val refreshPi = PendingIntent.getBroadcast(
                    appContext,
                    302,
                    refreshIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                views.setOnClickPendingIntent(R.id.widget_refresh_btn, refreshPi)

                val multiSim = storage.accounts.value.size >= 2
                views.setViewVisibility(R.id.widget_switch_btn, if (multiSim) View.VISIBLE else View.GONE)
                if (multiSim) {
                    val switchIntent = Intent(appContext, FlowAppWidgetProvider::class.java).apply {
                        action = ACTION_WIDGET_SWITCH_ACCOUNT
                    }
                    val switchPi = PendingIntent.getBroadcast(
                        appContext,
                        303,
                        switchIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    views.setOnClickPendingIntent(R.id.widget_switch_btn, switchPi)
                }

                for (id in ids) {
                    manager.updateAppWidget(id, views)
                }
            }
        }
    }
}
