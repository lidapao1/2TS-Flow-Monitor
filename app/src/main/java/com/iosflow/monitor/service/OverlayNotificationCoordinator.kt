package com.iosflow.monitor.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.iosflow.monitor.AlertDialogActivity
import com.iosflow.monitor.MainActivity
import com.iosflow.monitor.R
import com.iosflow.monitor.data.FlowCalculator
import com.iosflow.monitor.data.FlowStorage
import com.iosflow.monitor.data.OverlayTemplateEngine
import com.iosflow.monitor.model.FlowSnapshot
import com.iosflow.monitor.model.MonitorSettings
import com.iosflow.monitor.network.ExitIpResolver
import com.iosflow.monitor.network.NetworkEnvSnapshot
import com.iosflow.monitor.network.RedactedLogFormatter
import com.iosflow.monitor.network.WebhookNotifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Manages foreground service notifications, jump-threshold alerts (single-shot & step-escalating),
 * low-quota alerts, VPN-drop warnings, and rate-limited remote webhook pushes for [FloatWindowService].
 */
internal class OverlayNotificationCoordinator(
    private val context: Context,
    private val storage: FlowStorage,
    private val notificationManager: NotificationManager,
    private val serviceScope: CoroutineScope
) {

    private var alertSeq = 0
    private var hasAlertedForCrossing = false
    private var lastTrackedAlertAccountId = ""
    private var lastTrackedBaselineTime = 0L
    private var lastTrackedThreshold = 0.0
    private var dynamicThresholdOffsetMb = 0.0

    private var hasAlertedLowQuota = false
    private var lastLowQuotaAccountId = ""
    private var lastLowQuotaThreshold = 0.0
    private val lastWebhookPushByKey = ConcurrentHashMap<String, Long>()

    fun createNotificationChannels() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "2TS 悬浮窗",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "实时监控运营商流量跳值并展示免流悬浮窗"
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
        }
        notificationManager.createNotificationChannel(channel)

        val highChannel = NotificationChannel(
            CHANNEL_ID_HIGH,
            "2TS 悬浮窗(置顶优先级)",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "保持悬浮窗监控通知在状态栏靠前位置，静音不震动"
            setShowBadge(false)
            setSound(null, null)
            enableLights(false)
            enableVibration(false)
        }
        notificationManager.createNotificationChannel(highChannel)

        val alertChannel = NotificationChannel(
            FloatWindowService.ALERT_CHANNEL_ID,
            "2TS 跳值超额告警",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "通用流量超出设定阈值时弹出强提醒与快捷重置按钮"
            enableLights(true)
            enableVibration(true)
        }
        notificationManager.createNotificationChannel(alertChannel)
    }

    fun cancelAllAlertNotifications() {
        notificationManager.cancel(FloatWindowService.ALERT_NOTIFICATION_ID)
        for (id in 2200..2249) {
            notificationManager.cancel(id)
        }
    }

    fun resetAlertStateAndDismiss() {
        hasAlertedForCrossing = false
        dynamicThresholdOffsetMb = 0.0
        cancelAllAlertNotifications()
    }

    fun dispatchRemoteWebhookAsync(
        eventKey: String,
        title: String,
        body: String,
        cooldownMs: Long = 120_000L
    ) {
        val rawUrl = storage.settings.value.webhookUrl.trim()
        if (rawUrl.isBlank() || rawUrl.contains("[MASKED]")) return
        val now = System.currentTimeMillis()
        val lastAt = lastWebhookPushByKey[eventKey] ?: 0L
        if (now - lastAt < cooldownMs) return
        val retryFloor = now - (cooldownMs - 15_000L).coerceAtLeast(0L)
        lastWebhookPushByKey[eventKey] = retryFloor
        serviceScope.launch(Dispatchers.IO) {
            val res = WebhookNotifier.sendAlert(rawUrl, title, body)
            if (res.isSuccess) {
                lastWebhookPushByKey[eventKey] = System.currentTimeMillis()
            }
        }
    }

    fun postVpnDropAlertNotification() {
        val openPi = PendingIntent.getActivity(
            context,
            207,
            Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(context, FloatWindowService.ALERT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_2ts)
            .setContentTitle("⚠️ VPN 代理已断开（当前蜂窝直连）")
            .setContentText("检测到代理隧道掉线并回落蜂窝移动数据，请注意免流防跳点！")
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(openPi)
            .build()
        runCatching { notificationManager.notify(VPN_DROP_NOTIFICATION_ID, notif) }
        dispatchRemoteWebhookAsync(
            eventKey = "vpn_drop",
            title = "VPN 代理已断开（蜂窝直连）",
            body = "2TS 检测到代理隧道掉线并已回落蜂窝移动数据，请注意防跳点！",
            cooldownMs = 30_000L
        )
    }

    fun buildNotificationWithSignature(
        netEnv: NetworkEnvSnapshot,
        consecutiveFailCount: Int,
        liveDownBps: Long,
        liveUpBps: Long,
        isRefreshingNow: Boolean,
        overlayHiddenByNotification: Boolean,
        serviceStartMillis: Long
    ): Pair<Notification, String> {
        val snapshot = storage.latestSnapshot.value
        val baseline = storage.baselineSnapshot.value
        val previous = storage.previousSnapshot.value
        val settings = storage.settings.value
        val account = storage.activeAccount
        val pollCount = storage.pollCountFor(account?.id ?: snapshot?.accountId)
        val diff = FlowCalculator.computeDiff(
            baseline = baseline,
            previous = previous,
            current = snapshot,
            unlimitedCountAsFree = settings.unlimitedCountAsFree,
            provinceCountAsFree = settings.provinceCountAsFree,
            includePublicFreeInDelta = settings.includePublicFreeInDelta
        )

        val tplCtx = if (settings.customNotificationEnabled) {
            val ipInfo = ExitIpResolver.currentCached()
            OverlayTemplateEngine.OverlayTemplateContext(
                snapshot = snapshot,
                diff = diff,
                account = account,
                pollCount = pollCount,
                failCount = consecutiveFailCount,
                downBps = liveDownBps,
                upBps = liveUpBps,
                netEnvBadge = netEnv.shortBadge,
                ip = ipInfo?.ip.orEmpty(),
                ipCity = ipInfo?.ipCity.orEmpty(),
                billingCycleDay = settings.billingCycleDay,
                alertThresholdMb = settings.alertThresholdMb,
                includePublicFreeInDelta = settings.includePublicFreeInDelta,
                isRefreshing = isRefreshingNow,
                baselineTimeMillis = baseline?.queryTimeMillis ?: serviceStartMillis,
                serviceStartMillis = serviceStartMillis
            )
        } else {
            null
        }

        val title = if (settings.customNotificationEnabled && tplCtx != null && settings.notificationTitleTemplate.isNotBlank()) {
            OverlayTemplateEngine.renderPlainText(settings.notificationTitleTemplate, tplCtx)
                .replace('\n', ' ')
                .ifBlank { "2TS 悬浮窗运行中" }
        } else if (snapshot != null) {
            val quotaDisplay = FlowCalculator.resolvePrimaryQuotaDisplay(snapshot)
            val remainStr = "${quotaDisplay.label} ${quotaDisplay.valueText}"
            val jumpMb = diff?.jumpFromBaselineMb ?: 0.0
            val directDelta = diff?.directDeltaFromBaselineMb ?: 0.0
            val pubDelta = if (settings.includePublicFreeInDelta) (diff?.publicFreeDeltaFromBaselineMb ?: 0.0) else 0.0
            val freeDeltaMb = (directDelta + pubDelta).coerceAtLeast(0.0)
            "${snapshot.carrier.shortName} · $remainStr · 跳 ${FlowCalculator.formatCompactMb(jumpMb)} · 免 ${FlowCalculator.formatCompactMb(freeDeltaMb)}"
        } else {
            account?.let { "${it.carrier.shortName} · 等待流量数据刷新" } ?: "2TS 悬浮窗运行中"
        }

        val contentText = if (settings.customNotificationEnabled && tplCtx != null && settings.notificationBodyTemplate.isNotBlank()) {
            OverlayTemplateEngine.renderPlainText(settings.notificationBodyTemplate, tplCtx)
                .replace('\n', ' ')
                .ifBlank { "2TS 实时监测中" }
        } else {
            buildString {
                append(if (settings.touchThrough) "防误触穿透已开启" else "点击悬浮胶囊可展开详情")
                val err = storage.lastQueryError.value
                if (!err.isNullOrBlank()) {
                    append(" · ")
                    append(RedactedLogFormatter.redact(err).take(28))
                } else if (snapshot != null) {
                    append(" · 更新于 ")
                    append(FlowCalculator.formatDurationSince(snapshot.queryTimeMillis))
                }
            }
        }

        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val contentPendingIntent = launchIntent?.let {
            PendingIntent.getActivity(
                context,
                100,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        val refreshNowIntent = PendingIntent.getService(
            context,
            104,
            Intent(context, FloatWindowService::class.java).apply { action = FloatWindowService.ACTION_REFRESH_NOW },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val resetIntent = PendingIntent.getService(
            context,
            101,
            Intent(context, FloatWindowService::class.java).apply { action = FloatWindowService.ACTION_RESET_BASELINE },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleWindowIntent = PendingIntent.getService(
            context,
            105,
            Intent(context, FloatWindowService::class.java).apply { action = FloatWindowService.ACTION_TOGGLE_WINDOW_VISIBILITY },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            context,
            103,
            Intent(context, FloatWindowService::class.java).apply { action = FloatWindowService.ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val resolvedChannelId = if (settings.notificationHighPriority) CHANNEL_ID_HIGH else CHANNEL_ID
        val resolvedPriority = if (settings.notificationHighPriority) {
            NotificationCompat.PRIORITY_DEFAULT
        } else {
            NotificationCompat.PRIORITY_LOW
        }

        val builder = NotificationCompat.Builder(context, resolvedChannelId)
            .setSmallIcon(R.drawable.ic_stat_2ts)
            .setContentTitle(title)
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(resolvedPriority)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .apply {
                if (contentPendingIntent != null) {
                    setContentIntent(contentPendingIntent)
                }
            }

        var actionCount = 0
        if (settings.notificationShowRefreshBtn && actionCount < 3) {
            builder.addAction(0, "立即刷新", refreshNowIntent)
            actionCount++
        }
        if (settings.notificationShowResetBtn && actionCount < 3) {
            builder.addAction(0, "重置跳值", resetIntent)
            actionCount++
        }
        if (settings.notificationShowWindowBtn && actionCount < 3) {
            builder.addAction(0, if (overlayHiddenByNotification) "显示悬浮窗" else "隐藏悬浮窗", toggleWindowIntent)
            actionCount++
        }
        if (settings.notificationShowStopBtn && actionCount < 3) {
            builder.addAction(0, "关闭悬浮窗", stopIntent)
            actionCount++
        }
        val actionsSig = "${settings.notificationShowRefreshBtn}|${settings.notificationShowResetBtn}|" +
            "${settings.notificationShowWindowBtn}|${settings.notificationShowStopBtn}|$overlayHiddenByNotification"
        val signature = "$resolvedChannelId|$title|$contentText|$actionsSig"
        return builder.build() to signature
    }

    suspend fun evaluateThresholdAlert(
        snapshot: FlowSnapshot,
        netEnv: NetworkEnvSnapshot,
        consecutiveFailCount: Int,
        liveDownBps: Long,
        liveUpBps: Long,
        serviceStartMillis: Long
    ) {
        val settings = storage.settings.value
        val baseline = storage.baselineSnapshot.value
        val previous = storage.previousSnapshot.value
        val diff = FlowCalculator.computeDiff(
            baseline = baseline,
            previous = previous,
            current = snapshot,
            unlimitedCountAsFree = settings.unlimitedCountAsFree,
            provinceCountAsFree = settings.provinceCountAsFree,
            includePublicFreeInDelta = settings.includePublicFreeInDelta
        ) ?: return

        val decision = computeThresholdDecision(
            accountId = snapshot.accountId,
            baselineTime = baseline?.queryTimeMillis ?: 0L,
            jumpMb = diff.jumpFromBaselineMb,
            baseThresholdMb = settings.alertThresholdMb,
            stepMb = settings.alertThresholdStepMb,
            alertOnceOnly = settings.alertOnceOnly,
            prevState = ThresholdTrackerState(
                accountId = lastTrackedAlertAccountId,
                baselineTime = lastTrackedBaselineTime,
                baseThresholdMb = lastTrackedThreshold,
                dynamicOffsetMb = dynamicThresholdOffsetMb,
                hasAlertedForCrossing = hasAlertedForCrossing
            )
        )
        lastTrackedAlertAccountId = decision.nextState.accountId
        lastTrackedBaselineTime = decision.nextState.baselineTime
        lastTrackedThreshold = decision.nextState.baseThresholdMb
        dynamicThresholdOffsetMb = decision.nextState.dynamicOffsetMb
        hasAlertedForCrossing = decision.nextState.hasAlertedForCrossing

        val effectiveThreshold = decision.triggeredThresholdMb ?: return

        val rootDisabled = if (settings.rootAutoDisableData) {
            RootController.disableMobileData()
        } else {
            false
        }

        val account = storage.activeAccount
        val pollCount = storage.pollCountFor(account?.id ?: snapshot.accountId)
        val ipInfo = ExitIpResolver.currentCached()
        val tplCtx = OverlayTemplateEngine.OverlayTemplateContext(
            snapshot = snapshot,
            diff = diff,
            account = account,
            pollCount = pollCount,
            failCount = consecutiveFailCount,
            downBps = liveDownBps,
            upBps = liveUpBps,
            netEnvBadge = netEnv.shortBadge,
            ip = ipInfo?.ip.orEmpty(),
            ipCity = ipInfo?.ipCity.orEmpty(),
            billingCycleDay = settings.billingCycleDay,
            alertThresholdMb = effectiveThreshold,
            includePublicFreeInDelta = settings.includePublicFreeInDelta,
            isRefreshing = false,
            baselineTimeMillis = baseline?.queryTimeMillis ?: serviceStartMillis,
            serviceStartMillis = serviceStartMillis
        )
        val renderedTitle = OverlayTemplateEngine.renderPlainText(settings.customAlertTitleTemplate, tplCtx)
            .replace('\n', ' ')
            .trim()
        val renderedSub = OverlayTemplateEngine.renderPlainText(settings.customAlertSubtitleTemplate, tplCtx)
            .replace('\n', ' ')
            .trim()

        val alertIntent = AlertDialogActivity.createIntent(
            context = context,
            jumpMb = diff.jumpFromBaselineMb,
            thresholdMb = effectiveThreshold,
            alertMode = settings.alertMode,
            rootDisabled = rootDisabled,
            carrierName = snapshot.carrier.displayName,
            customTitle = renderedTitle,
            customSubtitle = renderedSub
        )
        val alertPi = PendingIntent.getActivity(
            context,
            205,
            alertIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val resetPi = PendingIntent.getService(
            context,
            206,
            Intent(context, FloatWindowService::class.java).apply { action = FloatWindowService.ACTION_RESET_BASELINE },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notifTitle = if (renderedTitle.isNotBlank() && renderedTitle != "流量跳点告警") {
            renderedTitle
        } else {
            "${snapshot.carrier.shortName} 通用跳值告警 (+${FlowCalculator.formatMb(diff.jumpFromBaselineMb)})"
        }
        val notifBody = if (renderedSub.isNotBlank() && settings.customAlertSubtitleTemplate != MonitorSettings().customAlertSubtitleTemplate) {
            renderedSub + if (rootDisabled) " · 已自动断网保护" else ""
        } else {
            "已达阈值 ${FlowCalculator.formatMb(effectiveThreshold)}" +
                if (rootDisabled) " · 已自动断网保护" else " · 点击查看或重置基准"
        }
        val alertNotification = NotificationCompat.Builder(context, FloatWindowService.ALERT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_2ts)
            .setContentTitle(notifTitle)
            .setContentText(notifBody)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(alertPi)
            .apply {
                if (settings.alertPopupDialogEnabled) {
                    setFullScreenIntent(alertPi, true)
                }
            }
            .addAction(0, "重置跳值", resetPi)
            .build()
        val notifId = if (settings.alertSeparateNotifications) {
            2200 + (alertSeq++ % 50)
        } else {
            FloatWindowService.ALERT_NOTIFICATION_ID
        }
        if (settings.alertNotificationEnabled) {
            runCatching { notificationManager.notify(notifId, alertNotification) }
        }
        dispatchRemoteWebhookAsync(
            eventKey = "jump_${snapshot.accountId}",
            title = notifTitle,
            body = "当前相对基准已跳值 ${FlowCalculator.formatMb(diff.jumpFromBaselineMb)}，超出设定阈值 ${FlowCalculator.formatMb(effectiveThreshold)}" +
                if (rootDisabled) "（已触发 Root 自动断网保护）。" else "。",
            cooldownMs = if (settings.alertThresholdStepMb > 0.0) 15_000L else 120_000L
        )

        if (settings.alertPopupDialogEnabled) {
            runCatching { context.startActivity(alertIntent) }
        }
    }

    fun evaluateLowQuotaAlert(snapshot: FlowSnapshot) {
        val settings = storage.settings.value
        val threshold = settings.lowQuotaAlertMb
        if (snapshot.accountId != lastLowQuotaAccountId || threshold != lastLowQuotaThreshold) {
            lastLowQuotaAccountId = snapshot.accountId
            lastLowQuotaThreshold = threshold
            hasAlertedLowQuota = false
        }
        val shouldAlert = FlowCalculator.shouldTriggerLowQuotaAlert(
            domesticRemainMb = snapshot.domesticRemainMb,
            domesticUsedMb = snapshot.domesticUsedMb,
            thresholdMb = threshold
        )
        if (!shouldAlert) {
            hasAlertedLowQuota = false
            return
        }
        if (hasAlertedLowQuota) return
        hasAlertedLowQuota = true

        val openPi = PendingIntent.getActivity(
            context,
            208,
            Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(context, FloatWindowService.ALERT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_2ts)
            .setContentTitle("${snapshot.carrier.shortName} 通用余量不足预警")
            .setContentText("当前通用剩余 ${FlowCalculator.formatMb(snapshot.domesticRemainMb)}（低于预警线 ${FlowCalculator.formatMb(threshold)}）")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openPi)
            .build()
        runCatching { notificationManager.notify(LOW_QUOTA_NOTIFICATION_ID, notif) }
        dispatchRemoteWebhookAsync(
            eventKey = "low_quota_${snapshot.accountId}",
            title = "${snapshot.carrier.shortName} 通用余量不足预警",
            body = "当前通用剩余 ${FlowCalculator.formatMb(snapshot.domesticRemainMb)}，已低于预警线 ${FlowCalculator.formatMb(threshold)}。",
            cooldownMs = 3600_000L
        )
    }

    internal data class ThresholdTrackerState(
        val accountId: String,
        val baselineTime: Long,
        val baseThresholdMb: Double,
        val dynamicOffsetMb: Double,
        val hasAlertedForCrossing: Boolean
    )

    internal data class ThresholdDecision(
        val triggeredThresholdMb: Double?,
        val nextState: ThresholdTrackerState
    )

    companion object {
        const val CHANNEL_ID = "flow_overlay_channel"
        const val CHANNEL_ID_HIGH = "flow_overlay_high_channel"
        const val NOTIFICATION_ID = 2001
        private const val VPN_DROP_NOTIFICATION_ID = 2012
        private const val LOW_QUOTA_NOTIFICATION_ID = 2013

        internal fun computeThresholdDecision(
            accountId: String,
            baselineTime: Long,
            jumpMb: Double,
            baseThresholdMb: Double,
            stepMb: Double,
            alertOnceOnly: Boolean,
            prevState: ThresholdTrackerState
        ): ThresholdDecision {
            var offset = prevState.dynamicOffsetMb
            var alerted = prevState.hasAlertedForCrossing
            if (accountId != prevState.accountId ||
                baselineTime != prevState.baselineTime ||
                baseThresholdMb != prevState.baseThresholdMb
            ) {
                offset = 0.0
                alerted = false
            }

            if (baseThresholdMb <= 0.0) {
                return ThresholdDecision(
                    triggeredThresholdMb = null,
                    nextState = ThresholdTrackerState(accountId, baselineTime, baseThresholdMb, 0.0, false)
                )
            }

            val effectiveThreshold = baseThresholdMb + offset
            if (jumpMb < effectiveThreshold) {
                if (stepMb <= 0.0 && !alertOnceOnly) {
                    alerted = false
                }
                return ThresholdDecision(
                    triggeredThresholdMb = null,
                    nextState = ThresholdTrackerState(accountId, baselineTime, baseThresholdMb, offset, alerted)
                )
            }

            if (alerted && (alertOnceOnly || stepMb <= 0.0)) {
                return ThresholdDecision(
                    triggeredThresholdMb = null,
                    nextState = ThresholdTrackerState(accountId, baselineTime, baseThresholdMb, offset, true)
                )
            }

            if (stepMb > 0.0 && !alertOnceOnly) {
                while (jumpMb >= baseThresholdMb + offset) {
                    offset += stepMb
                }
            } else {
                alerted = true
            }

            return ThresholdDecision(
                triggeredThresholdMb = effectiveThreshold,
                nextState = ThresholdTrackerState(accountId, baselineTime, baseThresholdMb, offset, alerted)
            )
        }
    }
}
