package com.iosflow.monitor.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.TrafficStats
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.iosflow.monitor.AlertDialogActivity
import com.iosflow.monitor.R
import com.iosflow.monitor.data.FlowCalculator
import com.iosflow.monitor.data.FlowStorage
import com.iosflow.monitor.data.OverlayTemplateEngine
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.FlowDiff
import com.iosflow.monitor.model.FlowSnapshot
import com.iosflow.monitor.model.MonitorSettings
import com.iosflow.monitor.model.QueryResult
import com.iosflow.monitor.network.ExitIpResolver
import com.iosflow.monitor.network.MobileClient
import com.iosflow.monitor.network.MultiCarrierRepository
import com.iosflow.monitor.network.NetworkEnvInspector
import com.iosflow.monitor.network.NetworkEnvSnapshot
import com.iosflow.monitor.network.RedactedLogFormatter
import com.iosflow.monitor.network.UnicomClient
import com.iosflow.monitor.network.WebhookNotifier
import com.iosflow.monitor.ui.theme.ThemeBitmapLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class FloatWindowService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var storage: FlowStorage
    private lateinit var windowManager: WindowManager
    private lateinit var notificationManager: NotificationManager
    private lateinit var powerManager: PowerManager
    private var connectivityManager: ConnectivityManager? = null
    private var unlockReceiver: BroadcastReceiver? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var lastTriggerRefreshMs = 0L
    private var lastBgMobileKeepAliveMs = 0L

    private var overlayRoot: LinearLayout? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private lateinit var overlayMascotView: ImageView
    private lateinit var contentColumn: LinearLayout
    private var cachedOverlayBgBitmap: Bitmap? = null
    private var cachedOverlayBgKey: String = ""
    private var cachedOverlayStickerBitmap: Bitmap? = null
    private var cachedOverlayStickerKey: String = ""

    // Compact / 1TS standard views
    private lateinit var compactContainer: LinearLayout
    private lateinit var compactRow: LinearLayout
    private lateinit var carrierDotView: View
    private lateinit var compactMainText: TextView
    private lateinit var compactJumpText: TextView
    private lateinit var compactFreeText: TextView
    private lateinit var standardDividerView: View
    private lateinit var standardGridContainer: LinearLayout
    private lateinit var row2LeftText: TextView
    private lateinit var row2RightText: TextView
    private lateinit var row3LeftText: TextView
    private lateinit var row3RightText: TextView
    private lateinit var row4LeftText: TextView
    private lateinit var row4RightText: TextView
    private lateinit var compactSubText: TextView
    private lateinit var customLinesContainer: LinearLayout

    // Expanded views
    private lateinit var expandedContainer: LinearLayout
    private lateinit var expandedDefaultContainer: LinearLayout
    private lateinit var expandedCustomLinesContainer: LinearLayout
    private lateinit var expandedActionsRow: LinearLayout
    private lateinit var expandedDotView: View
    private lateinit var expandedTitleText: TextView
    private lateinit var expandedBadgeText: TextView
    private lateinit var monthTotalValueText: TextView
    private lateinit var domesticValueText: TextView
    private lateinit var directValueText: TextView
    private lateinit var jumpValueText: TextView
    private lateinit var freeDeltaValueText: TextView
    private lateinit var netEnvValueText: TextView
    private lateinit var refreshTimeText: TextView
    private lateinit var errorBannerText: TextView
    private lateinit var refreshBtn: TextView
    private lateinit var resetBtn: TextView
    private lateinit var miniCollapseBtn: TextView

    private var isExpanded = false
    private var isMiniCollapsed = false
    private var overlayHiddenByNotification = false
    private var preMiniCollapseX: Int? = null
    private var isRefreshingNow = false
    private var lastCompactModeSetting = false
    private var lastPollingIntervalSec = -1
    private var consecutiveAuthExpiredCount = 0
    private var consecutiveFailCount = 0
    private var lastAutoResetDateKey = ""
    private var serviceStartMillis = 0L
    private var alertSeq = 0
    private val lastSignAttemptMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private val refreshChannel = Channel<Unit>(Channel.CONFLATED)
    private var pollingJob: Job? = null
    private var speedTickerJob: Job? = null
    private var ipLookupJob: Job? = null
    private var isForegroundStarted = false
    @Volatile private var liveDownBps: Long = 0L
    @Volatile private var liveUpBps: Long = 0L

    // Alert state tracking: alert once per threshold crossing until reset or drops below threshold
    private var hasAlertedForCrossing = false
    private var lastTrackedBaselineTime = 0L
    private var lastTrackedThreshold = 0.0
    private var dynamicThresholdOffsetMb = 0.0
    private var hasAlertedLowQuota = false
    private var lastLowQuotaAccountId = ""
    private var lastLowQuotaThreshold = 0.0
    private var lastObservedNetEnv: NetworkEnvSnapshot? = null
    private var lastVpnDropAlertMs: Long = 0L
    private var lastScreenOffMobileKeepAliveMs: Long = 0L
    private val lastWebhookPushByKey = java.util.concurrent.ConcurrentHashMap<String, Long>()

    override fun onCreate() {
        super.onCreate()
        storage = FlowStorage.getInstance(applicationContext)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager

        createNotificationChannel()
        ensureForeground()
        KeepAliveScheduler.ensureScheduled(applicationContext)

        if (!Settings.canDrawOverlays(this)) {
            storage.setOverlayRunning(false)
            stopSelf()
            return
        }

        lastCompactModeSetting = storage.settings.value.compactOverlay
        lastPollingIntervalSec = storage.settings.value.refreshIntervalSec.coerceAtLeast(5)
        serviceStartMillis = System.currentTimeMillis()
        lastAutoResetDateKey = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        createAndAttachOverlay()
        storage.setOverlayRunning(true)
        storage.setOverlayDesired(true)
        QuickMonitorTileService.requestSync(applicationContext)

        observeStateAndSettings()
        registerSystemRefreshTriggers()
        startPollingLoop(immediate = true)
        startNetSpeedLoop()
    }

    private fun readDeviceRxTxBytes(): Pair<Long, Long> {
        val totalRx = TrafficStats.getTotalRxBytes()
        val totalTx = TrafficStats.getTotalTxBytes()
        return if (totalRx >= 0L && totalTx >= 0L) {
            totalRx to totalTx
        } else {
            TrafficStats.getMobileRxBytes() to TrafficStats.getMobileTxBytes()
        }
    }

    private fun startNetSpeedLoop() {
        speedTickerJob?.cancel()
        speedTickerJob = serviceScope.launch {
            var (prevRx, prevTx) = readDeviceRxTxBytes()
            var prevMs = android.os.SystemClock.elapsedRealtime()
            while (isActive) {
                val settings = storage.settings.value
                val interactive = runCatching { powerManager.isInteractive }.getOrDefault(true)
                delay(if (interactive && settings.showOverlayNetSpeed) 1500L else 4000L)
                val nowMs = android.os.SystemClock.elapsedRealtime()
                val (curRx, curTx) = readDeviceRxTxBytes()
                val dtMs = (nowMs - prevMs).coerceAtLeast(250L)
                if (interactive && settings.showOverlayNetSpeed &&
                    prevRx >= 0L && curRx >= prevRx && prevTx >= 0L && curTx >= prevTx
                ) {
                    liveDownBps = ((curRx - prevRx) * 1000L) / dtMs
                    liveUpBps = ((curTx - prevTx) * 1000L) / dtMs
                    renderOverlay()
                }
                prevRx = curRx
                prevTx = curTx
                prevMs = nowMs
            }
        }
    }

    private fun triggerDebouncedRefresh() {
        val now = System.currentTimeMillis()
        if (now - lastTriggerRefreshMs >= 8_000L) {
            lastTriggerRefreshMs = now
            refreshChannel.trySend(Unit)
        }
    }

    private fun registerSystemRefreshTriggers() {
        runCatching {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    when (intent?.action) {
                        Intent.ACTION_USER_PRESENT -> triggerDebouncedRefresh()
                        Intent.ACTION_SCREEN_OFF -> {
                            if (storage.settings.value.energySavingHideWhenScreenOff) {
                                renderOverlay()
                            }
                        }
                        Intent.ACTION_SCREEN_ON -> {
                            if (storage.settings.value.energySavingHideWhenScreenOff) {
                                renderOverlay()
                                triggerDebouncedRefresh()
                            }
                        }
                    }
                }
            }
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(receiver, filter)
            }
            unlockReceiver = receiver
        }

        runCatching {
            lastObservedNetEnv = NetworkEnvInspector.inspect(applicationContext)
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                val cb = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        handleNetworkEnvironmentChanged(triggerRefresh = true)
                    }

                    override fun onLost(network: Network) {
                        handleNetworkEnvironmentChanged(triggerRefresh = false)
                    }

                    override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                        handleNetworkEnvironmentChanged(triggerRefresh = false)
                    }
                }
                val req = NetworkRequest.Builder()
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .build()
                runCatching {
                    cm.registerNetworkCallback(req, cb)
                }.onFailure {
                    cm.registerDefaultNetworkCallback(cb)
                }
                connectivityManager = cm
                networkCallback = cb
            }
        }
    }

    private fun handleNetworkEnvironmentChanged(triggerRefresh: Boolean) {
        val curr = NetworkEnvInspector.inspect(applicationContext)
        val prev = lastObservedNetEnv
        lastObservedNetEnv = curr
        if (storage.settings.value.vpnDropAlertEnabled &&
            NetworkEnvInspector.didDropVpnToDirectCellular(prev, curr)
        ) {
            val now = System.currentTimeMillis()
            if (now - lastVpnDropAlertMs >= 15_000L) {
                lastVpnDropAlertMs = now
                postVpnDropAlertNotification()
            }
        }
        serviceScope.launch(Dispatchers.Main) {
            renderOverlay()
        }
        if (triggerRefresh) {
            triggerDebouncedRefresh()
        }
    }

    private fun postVpnDropAlertNotification() {
        val openPi = PendingIntent.getActivity(
            this,
            207,
            Intent(this, com.iosflow.monitor.MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(this, ALERT_CHANNEL_ID)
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

    private fun dispatchRemoteWebhookAsync(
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

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureForeground()

        val action = intent?.action
        if (action != ACTION_STOP && !Settings.canDrawOverlays(this)) {
            storage.setOverlayRunning(false)
            stopSelf()
            return START_NOT_STICKY
        }

        when (action) {
            ACTION_STOP -> {
                storage.setOverlayDesired(false)
                storage.setOverlayRunning(false)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_REFRESH_NOW -> {
                consecutiveAuthExpiredCount = 0
                storage.activeAccount?.id?.let { MultiCarrierRepository.markForceFreshAssets(it) }
                refreshChannel.trySend(Unit)
            }

            ACTION_RESET_BASELINE -> {
                storage.resetBaselineToCurrent()
                hasAlertedForCrossing = false
                dynamicThresholdOffsetMb = 0.0
                notificationManager.cancel(ALERT_NOTIFICATION_ID)
                renderOverlay()
                updateNotification()
            }

            ACTION_TOGGLE_WINDOW_VISIBILITY -> {
                overlayHiddenByNotification = !overlayHiddenByNotification
                renderOverlay()
                updateNotification()
            }

            ACTION_TOGGLE_TOUCH_THROUGH -> {
                storage.updateSettings { current ->
                    current.copy(touchThrough = !current.touchThrough)
                }
            }

            ACTION_SWITCH_ACCOUNT -> {
                consecutiveAuthExpiredCount = 0
                cycleToNextAccount()
            }

            ACTION_APPLY_SETTINGS -> {
                val settings = storage.settings.value
                applyTouchThroughFlag(settings.touchThrough)
                applyStoredPosition(settings.floatX, settings.floatY)
                if (settings.compactOverlay != lastCompactModeSetting) {
                    isExpanded = false
                    lastCompactModeSetting = settings.compactOverlay
                    renderOverlay()
                    overlayRoot?.let { r ->
                        overlayParams?.let { p ->
                            runCatching { windowManager.updateViewLayout(r, p) }
                        }
                    }
                } else {
                    renderOverlay()
                }
                updateNotification()
            }

            ACTION_START, null -> {
                if (overlayRoot == null && Settings.canDrawOverlays(this)) {
                    createAndAttachOverlay()
                }
                storage.setOverlayDesired(true)
                storage.setOverlayRunning(true)
                refreshChannel.trySend(Unit)
            }
        }

        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (storage.isOverlayDesired()) {
            KeepAliveScheduler.scheduleNextAlarm(applicationContext, delayMs = 2_000L)
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val root = overlayRoot ?: return
        root.post {
            clampActiveOverlayToScreen(
                snapToEdge = isMiniCollapsed || storage.settings.value.overlayEdgeSnap,
                persistSettings = !isMiniCollapsed
            )
        }
    }

    override fun onDestroy() {
        storage.setOverlayRunning(false)
        QuickMonitorTileService.requestSync(applicationContext)
        unlockReceiver?.let { runCatching { unregisterReceiver(it) } }
        unlockReceiver = null
        networkCallback?.let { cb -> runCatching { connectivityManager?.unregisterNetworkCallback(cb) } }
        networkCallback = null
        pollingJob?.cancel()
        speedTickerJob?.cancel()
        ipLookupJob?.cancel()
        serviceScope.cancel()
        removeOverlaySafely()
        cachedOverlayBgBitmap = null
        cachedOverlayBgKey = ""
        cachedOverlayStickerBitmap = null
        cachedOverlayStickerKey = ""
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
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
                ALERT_CHANNEL_ID,
                "2TS 跳值超额告警",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "通用流量超出设定阈值时弹出强提醒与快捷重置按钮"
                enableLights(true)
                enableVibration(true)
            }
            notificationManager.createNotificationChannel(alertChannel)
        }
    }

    private fun ensureForeground() {
        val notification = buildNotification()
        if (!isForegroundStarted) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            isForegroundStarted = true
        } else {
            notificationManager.notify(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification() {
        if (isForegroundStarted) {
            notificationManager.notify(NOTIFICATION_ID, buildNotification())
        }
        QuickMonitorTileService.requestSync(applicationContext)
        com.iosflow.monitor.widget.FlowAppWidgetProvider.updateAll(applicationContext)
    }

    private fun buildNotification(): Notification {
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
            val env = NetworkEnvInspector.inspect(this)
            val ipInfo = ExitIpResolver.currentCached()
            OverlayTemplateEngine.OverlayTemplateContext(
                snapshot = snapshot,
                diff = diff,
                account = account,
                pollCount = pollCount,
                failCount = consecutiveFailCount,
                downBps = liveDownBps,
                upBps = liveUpBps,
                netEnvBadge = env.shortBadge,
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

        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val contentPendingIntent = launchIntent?.let {
            PendingIntent.getActivity(
                this,
                100,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        val refreshNowIntent = PendingIntent.getService(
            this,
            104,
            Intent(this, FloatWindowService::class.java).apply { action = ACTION_REFRESH_NOW },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val resetIntent = PendingIntent.getService(
            this,
            101,
            Intent(this, FloatWindowService::class.java).apply { action = ACTION_RESET_BASELINE },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleWindowIntent = PendingIntent.getService(
            this,
            105,
            Intent(this, FloatWindowService::class.java).apply { action = ACTION_TOGGLE_WINDOW_VISIBILITY },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            103,
            Intent(this, FloatWindowService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val resolvedChannelId = if (settings.notificationHighPriority) CHANNEL_ID_HIGH else CHANNEL_ID
        val resolvedPriority = if (settings.notificationHighPriority) {
            NotificationCompat.PRIORITY_DEFAULT
        } else {
            NotificationCompat.PRIORITY_LOW
        }

        val builder = NotificationCompat.Builder(this, resolvedChannelId)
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
        return builder.build()
    }

    private fun observeStateAndSettings() {
        serviceScope.launch {
            combine(
                storage.settings,
                storage.latestSnapshot,
                storage.baselineSnapshot,
                storage.lastQueryError,
                storage.activeAccountId
            ) { settings, _, _, _, activeId ->
                settings to activeId
            }.collect { (settings, _) ->
                val compactModeChanged = settings.compactOverlay != lastCompactModeSetting
                if (compactModeChanged) {
                    isExpanded = false
                    lastCompactModeSetting = settings.compactOverlay
                }

                val newInterval = settings.refreshIntervalSec.coerceAtLeast(5)
                if (lastPollingIntervalSec > 0 && newInterval != lastPollingIntervalSec) {
                    lastPollingIntervalSec = newInterval
                    startPollingLoop(immediate = false)
                }

                applyTouchThroughFlag(settings.touchThrough)
                renderOverlay()
                if (compactModeChanged) {
                    overlayRoot?.let { r ->
                        overlayParams?.let { p ->
                            runCatching { windowManager.updateViewLayout(r, p) }
                        }
                    }
                }
                updateNotification()
            }
        }

        // Keep "last refresh" relative duration fresh while running
        serviceScope.launch {
            while (isActive) {
                delay(15_000L)
                if (overlayRoot != null && storage.latestSnapshot.value != null) {
                    renderOverlay()
                }
            }
        }

        // Hide system overlay inside 2TS foreground activities and restore immediately outside
        serviceScope.launch {
            storage.isAppInForeground.collect {
                renderOverlay()
            }
        }

        serviceScope.launch {
            storage.themeBgRevision.collect {
                renderOverlay()
            }
        }
    }

    private fun startPollingLoop(immediate: Boolean = true) {
        pollingJob?.cancel()
        pollingJob = serviceScope.launch {
            // Trigger an immediate refresh when service starts if an account exists
            if (immediate && storage.activeAccount != null) {
                executeQueryOnce()
            }

            while (isActive) {
                val curSettings = storage.settings.value
                val intervalSec = curSettings.refreshIntervalSec.coerceAtLeast(5)
                val hasMobile = storage.activeAccount?.carrier == Carrier.MOBILE ||
                    storage.accounts.value.any {
                        com.iosflow.monitor.network.KeepAliveCookieInspector.hasMobileKeepAliveMaterial(it)
                    }
                val effectiveIntervalSec = computeEffectivePollIntervalSec(
                    intervalSec = intervalSec,
                    isInteractive = powerManager.isInteractive,
                    screenOffSlowPoll = curSettings.screenOffSlowPoll,
                    hasMobileAccount = hasMobile
                )
                val finalWaitSec = if (consecutiveAuthExpiredCount >= 2) {
                    maxOf(effectiveIntervalSec, 300)
                } else {
                    effectiveIntervalSec
                }
                // Wait either for the configured (screen-aware + expiry backoff) interval or an explicit refresh trigger
                withTimeoutOrNull(finalWaitSec * 1000L) {
                    refreshChannel.receive()
                }
                // Drain any buffered duplicate triggers
                while (refreshChannel.tryReceive().isSuccess) {
                    // no-op
                }
                if (!isActive) break
                val loopSettings = storage.settings.value
                val nowLoopMs = System.currentTimeMillis()
                if (loopSettings.energySavingHideWhenScreenOff && !powerManager.isInteractive) {
                    val runMobileKeepAlive = shouldRunScreenOffMobileKeepAlive(
                        energySavingHideWhenScreenOff = true,
                        isInteractive = false,
                        hasMobileAccount = hasMobile,
                        nowMillis = nowLoopMs,
                        lastKeepAliveMillis = lastScreenOffMobileKeepAliveMs
                    )
                    if (!runMobileKeepAlive) {
                        renderOverlay()
                        continue
                    }
                    lastScreenOffMobileKeepAliveMs = nowLoopMs
                }
                executeQueryOnce()
            }
        }
    }

    private fun refreshExitIpAsync(settings: MonitorSettings) {
        val needsIp = settings.queryIpEnabled || OverlayTemplateEngine.needsIpLookup(
            if (settings.customOverlayTextEnabled) settings.customCloseTemplate else "",
            if (settings.customOverlayTextEnabled) settings.customOpenTemplate else "",
            if (settings.customOverlayTextEnabled) settings.customSuccinctTemplate else "",
            if (settings.customNotificationEnabled) settings.notificationTitleTemplate else "",
            if (settings.customNotificationEnabled) settings.notificationBodyTemplate else ""
        )
        if (!needsIp) return
        val env = NetworkEnvInspector.inspect(this)
        if (!env.hasCellular && !env.hasWifi && !env.hasVpn) return
        val netSig = "${env.hasCellular}|${env.hasWifi}|${env.hasVpn}"
        val prevIp = ExitIpResolver.currentCached()?.ip
        ipLookupJob?.cancel()
        ipLookupJob = serviceScope.launch(Dispatchers.IO) {
            val resolved = ExitIpResolver.resolveIfNeeded(
                sourceIndex = settings.ipSourceIndex,
                netSignature = netSig,
                limitOncePerNet = settings.ipQueryLimitOncePerNet
            )
            if (resolved != null && resolved.ip != prevIp) {
                serviceScope.launch(Dispatchers.Main) {
                    renderOverlay()
                    updateNotification()
                }
            }
        }
    }

    private suspend fun executeQueryOnce() {
        val settings = storage.settings.value
        if (settings.dailyAutoResetBaseline) {
            val todayKey = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
            if (lastAutoResetDateKey.isNotEmpty() && todayKey != lastAutoResetDateKey) {
                lastAutoResetDateKey = todayKey
                storage.resetBaselineToCurrent()
                storage.clearDailySignMarks()
                MultiCarrierRepository.resetAllAssetRateLimits()
                hasAlertedForCrossing = false
                dynamicThresholdOffsetMb = 0.0
                notificationManager.cancel(ALERT_NOTIFICATION_ID)
            } else if (lastAutoResetDateKey.isEmpty()) {
                lastAutoResetDateKey = todayKey
            }
        }

        if (settings.networkStateAutoPause) {
            val netEnv = NetworkEnvInspector.inspect(this)
            if (!netEnv.hasCellular && !netEnv.hasWifi && !netEnv.hasVpn) {
                renderOverlay()
                return
            }
        }

        val account = storage.activeAccount ?: run {
            storage.setLastQueryError("请先添加并启用运营商账号")
            renderOverlay()
            return
        }

        isRefreshingNow = true
        renderOverlay()
        refreshExitIpAsync(settings)

        val wakeLock = try {
            powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
                setReferenceCounted(false)
                acquire(38_000L)
            }
        } catch (_: Throwable) {
            null
        }

        try {
            val result = MultiCarrierRepository.queryFlow(account)
            when (result) {
                is QueryResult.Success -> {
                    consecutiveAuthExpiredCount = 0
                    consecutiveFailCount = 0
                    storage.setLastQueryError(null)
                    storage.recordSnapshot(result.snapshot)
                    val accLabel = account.name.ifBlank { account.carrier.shortName }
                    storage.appendRequestCacheLog(
                        carrierName = result.snapshot.carrier.shortName,
                        accountLabel = accLabel,
                        summary = "通余 ${format1TsMb(result.snapshot.domesticRemainMb)} · 月用 ${format1TsMb(result.snapshot.totalUsedMb)} · ${result.snapshot.items.size}项",
                        detail = if (settings.cachePackageRawEnabled) result.snapshot.rawSummary else ""
                    )
                    evaluateThresholdAlert(result.snapshot)
                    evaluateLowQuotaAlert(result.snapshot)
                    val now = System.currentTimeMillis()
                    if (settings.autoDailySignEnabled && account.carrier == Carrier.UNICOM) {
                        val todayKey = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(now))
                        val lastAttempt = lastSignAttemptMs[account.id] ?: 0L
                        if (!storage.hasSignedInOnDate(account.id, todayKey) && now - lastAttempt >= 2 * 3600_000L) {
                            lastSignAttemptMs[account.id] = now
                            serviceScope.launch(Dispatchers.IO) {
                                UnicomClient.performDailySignIn(account).onSuccess { (msg, creds) ->
                                    val (newCookie, newToken) = creds
                                    if (!newCookie.isNullOrBlank() || !newToken.isNullOrBlank()) {
                                        storage.updateAccountCookieSilently(account.id, newCookie.orEmpty(), newToken)
                                    }
                                    storage.markSignedInOnDate(account.id, todayKey)
                                    storage.appendRequestCacheLog("联通签到", accLabel, msg, "")
                                }.onFailure { err ->
                                    storage.appendErrorCacheLog("联通签到", accLabel, err.message ?: "自动签到失败", "")
                                }
                            }
                        }
                    }
                }

                is QueryResult.Error -> {
                    consecutiveFailCount++
                    if (result.authExpired) {
                        consecutiveAuthExpiredCount++
                        if (consecutiveAuthExpiredCount == 1) {
                            dispatchRemoteWebhookAsync(
                                eventKey = "auth_expired_${account.id}",
                                title = "${account.name.ifBlank { account.carrier.shortName }} 会话已过期",
                                body = "查询提示凭证失效：${result.message}，请打开 2TS 账号页重新登录。",
                                cooldownMs = 6 * 3600_000L
                            )
                        }
                    } else {
                        consecutiveAuthExpiredCount = 0
                    }
                    storage.setAccountQueryError(account.id, result.message)
                    storage.appendErrorCacheLog(
                        carrierName = account.carrier.shortName,
                        accountLabel = account.name.ifBlank { account.carrier.shortName },
                        summary = result.message,
                        detail = result.rawDiagnostic
                    )
                    if (result.rawDiagnostic.isNotBlank()) {
                        storage.setDiagnosticLog(result.rawDiagnostic)
                    }
                }
            }
            runSecondaryMobileKeepAliveIfDue(account.id)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            storage.setLastQueryError(t.message ?: "流量查询异常")
        } finally {
            isRefreshingNow = false
            try {
                if (wakeLock != null && wakeLock.isHeld) {
                    wakeLock.release()
                }
            } catch (_: Throwable) {
            }
            renderOverlay()
            updateNotification()
        }
    }

    private fun runSecondaryMobileKeepAliveIfDue(activeAccountId: String) {
        val now = System.currentTimeMillis()
        if (now - lastBgMobileKeepAliveMs < 3 * 60_000L) return
        lastBgMobileKeepAliveMs = now
        serviceScope.launch(Dispatchers.IO) {
            storage.accounts.value
                .filter {
                    it.id != activeAccountId &&
                        com.iosflow.monitor.network.KeepAliveCookieInspector.hasMobileKeepAliveMaterial(it)
                }
                .forEach { otherMobile ->
                    runCatching {
                        val outcome = MultiCarrierRepository.withAccountLock(otherMobile.id) {
                            val resolvedMobile = MultiCarrierRepository.resolveEffectiveAccount(otherMobile)
                            val res = MobileClient.keepAliveSession(resolvedMobile)
                            if (!res.updatedCookie.isNullOrBlank() || !res.updatedToken.isNullOrBlank()) {
                                MultiCarrierRepository.recordCredentialRotation(
                                    accountId = otherMobile.id,
                                    previousCookie = resolvedMobile.cookie,
                                    updatedCookie = res.updatedCookie,
                                    previousToken = resolvedMobile.token,
                                    updatedToken = res.updatedToken
                                )
                            }
                            res
                        }
                        if (!outcome.updatedCookie.isNullOrBlank() || !outcome.updatedToken.isNullOrBlank()) {
                            storage.updateAccountCookieSilently(
                                otherMobile.id,
                                outcome.updatedCookie.orEmpty(),
                                outcome.updatedToken
                            )
                        }
                        if (outcome.alive) {
                            storage.recordBackgroundHeartbeat(otherMobile.id, ssoRenewed = outcome.ssoRenewed)
                            storage.setAccountQueryError(otherMobile.id, null)
                        } else if (outcome.authExpired) {
                            val errMsg = "后台会话已过期（${outcome.channelNote}），请点击编辑/重登续期"
                            storage.setAccountQueryError(otherMobile.id, errMsg)
                            dispatchRemoteWebhookAsync(
                                eventKey = "auth_expired_${otherMobile.id}",
                                title = "${otherMobile.name.ifBlank { otherMobile.carrier.shortName }} 会话已过期",
                                body = "$errMsg，请打开 2TS 账号页点击去重登。",
                                cooldownMs = 6 * 3600_000L
                            )
                        }
                    }
                }
        }
    }

    private suspend fun evaluateThresholdAlert(snapshot: FlowSnapshot) {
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

        val baselineTime = baseline?.queryTimeMillis ?: 0L
        if (baselineTime != lastTrackedBaselineTime || settings.alertThresholdMb != lastTrackedThreshold) {
            lastTrackedBaselineTime = baselineTime
            lastTrackedThreshold = settings.alertThresholdMb
            dynamicThresholdOffsetMb = 0.0
            hasAlertedForCrossing = false
        }

        val baseThreshold = settings.alertThresholdMb
        if (baseThreshold <= 0.0) {
            dynamicThresholdOffsetMb = 0.0
            hasAlertedForCrossing = false
            return
        }

        val effectiveThreshold = baseThreshold + dynamicThresholdOffsetMb
        if (diff.jumpFromBaselineMb < effectiveThreshold) {
            if (settings.alertThresholdStepMb <= 0.0 && !settings.alertOnceOnly) {
                hasAlertedForCrossing = false
            }
            return
        }

        if (hasAlertedForCrossing && (settings.alertOnceOnly || settings.alertThresholdStepMb <= 0.0)) {
            return
        }

        if (settings.alertThresholdStepMb > 0.0 && !settings.alertOnceOnly) {
            while (diff.jumpFromBaselineMb >= baseThreshold + dynamicThresholdOffsetMb) {
                dynamicThresholdOffsetMb += settings.alertThresholdStepMb
            }
        } else {
            hasAlertedForCrossing = true
        }

        val rootDisabled = if (settings.rootAutoDisableData) {
            RootController.disableMobileData()
        } else {
            false
        }

        val account = storage.activeAccount
        val pollCount = storage.pollCountFor(account?.id ?: snapshot.accountId)
        val env = NetworkEnvInspector.inspect(this)
        val ipInfo = ExitIpResolver.currentCached()
        val tplCtx = OverlayTemplateEngine.OverlayTemplateContext(
            snapshot = snapshot,
            diff = diff,
            account = account,
            pollCount = pollCount,
            failCount = consecutiveFailCount,
            downBps = liveDownBps,
            upBps = liveUpBps,
            netEnvBadge = env.shortBadge,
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
            context = this,
            jumpMb = diff.jumpFromBaselineMb,
            thresholdMb = effectiveThreshold,
            alertMode = settings.alertMode,
            rootDisabled = rootDisabled,
            carrierName = snapshot.carrier.displayName,
            customTitle = renderedTitle,
            customSubtitle = renderedSub
        )
        val alertPi = PendingIntent.getActivity(
            this,
            205,
            alertIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val resetPi = PendingIntent.getService(
            this,
            206,
            Intent(this, FloatWindowService::class.java).apply { action = ACTION_RESET_BASELINE },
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
        val alertNotification = NotificationCompat.Builder(this, ALERT_CHANNEL_ID)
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
            ALERT_NOTIFICATION_ID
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
            try {
                startActivity(alertIntent)
            } catch (_: Throwable) {
            }
        }
    }

    private fun evaluateLowQuotaAlert(snapshot: FlowSnapshot) {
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
            this,
            208,
            Intent(this, com.iosflow.monitor.MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(this, ALERT_CHANNEL_ID)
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

    private fun createAndAttachOverlay() {
        if (overlayRoot != null) return

        val root = buildDynamicIslandView()
        val settings = storage.settings.value

        val touchThroughFlag = if (settings.touchThrough) {
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            0
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or touchThroughFlag,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = settings.floatX
            y = settings.floatY
        }

        attachDragAndTapHandler(root, params)

        try {
            windowManager.addView(root, params)
            overlayRoot = root
            overlayParams = params
            renderOverlay()
            root.post {
                clampActiveOverlayToScreen(
                    snapToEdge = storage.settings.value.overlayEdgeSnap,
                    persistSettings = true
                )
            }
        } catch (_: Throwable) {
            overlayRoot = null
            overlayParams = null
        }
    }

    private fun removeOverlaySafely() {
        val view = overlayRoot ?: return
        try {
            windowManager.removeView(view)
        } catch (_: Throwable) {
        } finally {
            overlayRoot = null
            overlayParams = null
        }
    }

    private fun applyTouchThroughFlag(touchThrough: Boolean) {
        val view = overlayRoot ?: return
        val params = overlayParams ?: return
        val desiredFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            if (touchThrough) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else 0

        if (params.flags != desiredFlags) {
            params.flags = desiredFlags
            try {
                windowManager.updateViewLayout(view, params)
            } catch (_: Throwable) {
            }
        }
    }

    private fun applyStoredPosition(x: Int, y: Int) {
        val view = overlayRoot ?: return
        val params = overlayParams ?: return
        val (screenW, screenH) = getScreenBounds()
        val (clampedX, clampedY) = if (screenW > 0 && screenH > 0) {
            clampOverlayCoordinates(
                x = x,
                y = y,
                viewWidth = view.width.takeIf { it > 0 } ?: dp(208),
                viewHeight = view.height.takeIf { it > 0 } ?: dp(48),
                screenWidth = screenW,
                screenHeight = screenH,
                edgeSnap = false,
                edgeMarginPx = 0
            )
        } else {
            x to y
        }
        if (params.x != clampedX || params.y != clampedY) {
            params.x = clampedX
            params.y = clampedY
            try {
                windowManager.updateViewLayout(view, params)
            } catch (_: Throwable) {
            }
        }
    }

    private fun clampActiveOverlayToScreen(snapToEdge: Boolean, persistSettings: Boolean = false) {
        val view = overlayRoot ?: return
        val params = overlayParams ?: return
        val (screenW, screenH) = getScreenBounds()
        if (screenW <= 0 || screenH <= 0) return
        val vw = view.width.takeIf { it > 0 } ?: dp(if (isMiniCollapsed) 96 else 208)
        val vh = view.height.takeIf { it > 0 } ?: dp(48)
        val edgeMargin = dp(if (isMiniCollapsed) 6 else 8)
        val (targetX, targetY) = clampOverlayCoordinates(
            x = params.x,
            y = params.y,
            viewWidth = vw,
            viewHeight = vh,
            screenWidth = screenW,
            screenHeight = screenH,
            edgeSnap = snapToEdge,
            edgeMarginPx = edgeMargin
        )
        if (params.x != targetX || params.y != targetY) {
            params.x = targetX
            params.y = targetY
            runCatching { windowManager.updateViewLayout(view, params) }
            if (persistSettings && !isMiniCollapsed) {
                storage.updateSettings { it.copy(floatX = targetX, floatY = targetY) }
            }
        }
    }

    private fun buildDynamicIslandView(): LinearLayout {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = createGlassBackground(
                fillColor = Color.parseColor("#F2000000"),
                strokeColor = Color.parseColor("#29FFFFFF"),
                radiusDp = 28f,
                strokeWidthDp = 0.6f
            )
            elevation = dp(12).toFloat()
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }

        overlayMascotView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dpF(8f))
                }
            }
            visibility = View.GONE
        }
        root.addView(
            overlayMascotView,
            LinearLayout.LayoutParams(dp(28), dp(28)).apply {
                marginEnd = dp(8)
            }
        )

        contentColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        // Compact / Standard Capsule Container
        compactContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        // Top Row
        compactRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        carrierDotView = View(this).apply {
            background = createCircleDrawable(Color.parseColor("#0A84FF"))
        }
        val dotParams = LinearLayout.LayoutParams(dp(7), dp(7)).apply {
            marginEnd = dp(6)
        }
        compactRow.addView(carrierDotView, dotParams)

        compactMainText = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        compactRow.addView(
            compactMainText,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )

        compactJumpText = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(Color.parseColor("#30D158"))
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            background = createGlassBackground(
                fillColor = Color.parseColor("#2430D158"),
                strokeColor = Color.TRANSPARENT,
                radiusDp = 12f,
                strokeWidthDp = 0f
            )
            setPadding(dp(7), dp(2), dp(7), dp(2))
            maxLines = 1
        }
        compactRow.addView(
            compactJumpText,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(6)
            }
        )

        compactFreeText = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(Color.parseColor("#64D2FF"))
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            background = createGlassBackground(
                fillColor = Color.parseColor("#2464D2FF"),
                strokeColor = Color.TRANSPARENT,
                radiusDp = 12f,
                strokeWidthDp = 0f
            )
            setPadding(dp(7), dp(2), dp(7), dp(2))
            maxLines = 1
            visibility = View.GONE
        }
        compactRow.addView(
            compactFreeText,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(5)
            }
        )

        compactContainer.addView(compactRow)

        standardDividerView = View(this).apply {
            setBackgroundColor(Color.parseColor("#24FFFFFF"))
        }
        compactContainer.addView(
            standardDividerView,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
                topMargin = dp(4)
                bottomMargin = dp(4)
            }
        )

        // 1TS Standard 3x2 Data Rows (月用/月免, 通用/通余, 跳点/本免)
        standardGridContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        fun buildGridCell(textColor: Int, bold: Boolean = false): TextView {
            return TextView(this).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTextColor(textColor)
                typeface = Typeface.create("sans-serif-medium", if (bold) Typeface.BOLD else Typeface.NORMAL)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
        }

        fun addGridRow(left: TextView, right: TextView) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(1), 0, dp(1))
            }
            row.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            })
            row.addView(right, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            standardGridContainer.addView(row)
        }

        row2LeftText = buildGridCell(Color.parseColor("#E5E7EB"))
        row2RightText = buildGridCell(Color.parseColor("#FF9EC6"), bold = true)
        addGridRow(row2LeftText, row2RightText)

        row3LeftText = buildGridCell(Color.parseColor("#E5E7EB"))
        row3RightText = buildGridCell(Color.parseColor("#87CEFA"), bold = true)
        addGridRow(row3LeftText, row3RightText)

        row4LeftText = buildGridCell(Color.parseColor("#30D158"), bold = true)
        row4RightText = buildGridCell(Color.parseColor("#30D158"), bold = true)
        addGridRow(row4LeftText, row4RightText)

        compactContainer.addView(standardGridContainer)

        compactSubText = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(Color.parseColor("#B8C4D9"))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        compactContainer.addView(
            compactSubText,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(3)
            }
        )

        customLinesContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        compactContainer.addView(
            customLinesContainer,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        contentColumn.addView(compactContainer)

        // Expanded Card Container
        expandedContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            minimumWidth = dp(248)
        }

        expandedDefaultContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        // Header
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        expandedDotView = View(this).apply {
            background = createCircleDrawable(Color.parseColor("#0A84FF"))
        }
        headerRow.addView(expandedDotView, LinearLayout.LayoutParams(dp(9), dp(9)).apply {
            marginEnd = dp(8)
        })

        expandedTitleText = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        headerRow.addView(
            expandedTitleText,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )

        expandedBadgeText = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(Color.parseColor("#B8C4D9"))
            background = createGlassBackground(
                fillColor = Color.parseColor("#24FFFFFF"),
                strokeColor = Color.parseColor("#33FFFFFF"),
                radiusDp = 12f,
                strokeWidthDp = 0.8f
            )
            setPadding(dp(8), dp(2), dp(8), dp(2))
            maxLines = 1
            isClickable = true
            isFocusable = false
            setOnClickListener {
                cycleToNextAccount()
            }
        }
        headerRow.addView(expandedBadgeText, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            marginStart = dp(8)
        })
        expandedDefaultContainer.addView(headerRow)

        // Divider
        val divider = View(this).apply {
            setBackgroundColor(Color.parseColor("#24FFFFFF"))
        }
        expandedDefaultContainer.addView(divider, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(1)
        ).apply {
            topMargin = dp(8)
            bottomMargin = dp(8)
        })

        monthTotalValueText = createDetailRow(expandedDefaultContainer, "本月用/免")
        domesticValueText = createDetailRow(expandedDefaultContainer, "国内通用")
        directValueText = createDetailRow(expandedDefaultContainer, "定向免流")
        jumpValueText = createDetailRow(expandedDefaultContainer, "本次跳点").apply {
            setPadding(dp(8), dp(2), dp(8), dp(2))
            background = createGlassBackground(
                fillColor = Color.parseColor("#2430D158"),
                strokeColor = Color.TRANSPARENT,
                radiusDp = 10f,
                strokeWidthDp = 0f
            )
        }
        freeDeltaValueText = createDetailRow(expandedDefaultContainer, "本次免流").apply {
            setPadding(dp(8), dp(2), dp(8), dp(2))
            setTextColor(Color.parseColor("#64D2FF"))
            background = createGlassBackground(
                fillColor = Color.parseColor("#2464D2FF"),
                strokeColor = Color.TRANSPARENT,
                radiusDp = 10f,
                strokeWidthDp = 0f
            )
        }
        netEnvValueText = createDetailRow(expandedDefaultContainer, "网络环境")
        refreshTimeText = createDetailRow(expandedDefaultContainer, "上次刷新")

        errorBannerText = TextView(this).apply {
            visibility = View.GONE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(Color.parseColor("#FF8A80"))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(4), 0, dp(2))
        }
        expandedDefaultContainer.addView(errorBannerText)
        expandedContainer.addView(expandedDefaultContainer)

        expandedCustomLinesContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        expandedContainer.addView(
            expandedCustomLinesContainer,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        // Action Pills Row
        expandedActionsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }

        refreshBtn = createMiniPillButton("刷新", "#290A84FF", "#660A84FF").apply {
            setOnClickListener {
                refreshChannel.trySend(Unit)
            }
        }
        resetBtn = createMiniPillButton("重置", "#24FFFFFF", "#44FFFFFF").apply {
            setOnClickListener {
                storage.resetBaselineToCurrent()
                hasAlertedForCrossing = false
                dynamicThresholdOffsetMb = 0.0
                renderOverlay()
                updateNotification()
            }
        }
        miniCollapseBtn = createMiniPillButton("微胶囊", "#2464D2FF", "#4D64D2FF").apply {
            setOnClickListener {
                enterMiniCollapsed()
            }
        }

        expandedActionsRow.addView(refreshBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(6)
        })
        expandedActionsRow.addView(resetBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(6)
        })
        expandedActionsRow.addView(miniCollapseBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        expandedContainer.addView(expandedActionsRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = dp(10)
        })

        contentColumn.addView(expandedContainer)
        root.addView(
            contentColumn,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        return root
    }

    private fun createDetailRow(parent: LinearLayout, label: String): TextView {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(2))
        }
        val labelView = TextView(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(Color.parseColor("#9AA7BD"))
        }
        val valueView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.parseColor("#F3F6FC"))
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.END
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        row.addView(labelView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(valueView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            marginStart = dp(12)
        })
        parent.addView(row)
        return valueView
    }

    private fun createMiniPillButton(text: String, fillHex: String, strokeHex: String): TextView {
        return TextView(this).apply {
            this.text = text
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            background = createGlassBackground(
                fillColor = Color.parseColor(fillHex),
                strokeColor = Color.parseColor(strokeHex),
                radiusDp = 16f,
                strokeWidthDp = 1f
            )
            setPadding(dp(12), dp(6), dp(12), dp(6))
            isClickable = true
            isFocusable = false
        }
    }

    private fun renderOverlay() {
        val root = overlayRoot ?: return
        val settings = storage.settings.value
        val hiddenByInApp = settings.hideOverlayInApp && storage.isAppInForeground.value
        val hiddenByScreenOff = settings.energySavingHideWhenScreenOff && !powerManager.isInteractive
        if (hiddenByInApp || hiddenByScreenOff || overlayHiddenByNotification) {
            if (root.visibility != View.GONE) {
                isExpanded = false
                root.visibility = View.GONE
            }
            return
        }
        if (root.visibility != View.VISIBLE) {
            root.visibility = View.VISIBLE
        }
        val snapshot = storage.latestSnapshot.value
        val baseline = storage.baselineSnapshot.value
        val previous = storage.previousSnapshot.value
        val diff = FlowCalculator.computeDiff(
            baseline = baseline,
            previous = previous,
            current = snapshot,
            unlimitedCountAsFree = settings.unlimitedCountAsFree,
            provinceCountAsFree = settings.provinceCountAsFree,
            includePublicFreeInDelta = settings.includePublicFreeInDelta
        )
        val account = storage.activeAccount
        val lastError = storage.lastQueryError.value
        val pollCount = storage.pollCountFor(account?.id ?: snapshot?.accountId)

        val carrier = snapshot?.carrier ?: account?.carrier
        val dotColor = carrierDotColor(carrier)
        carrierDotView.background = createCircleDrawable(dotColor)
        expandedDotView.background = createCircleDrawable(dotColor)

        val jumpMb = diff?.jumpFromBaselineMb ?: 0.0
        val freeDeltaMb = ((diff?.directDeltaFromBaselineMb ?: 0.0) +
            (if (settings.includePublicFreeInDelta) (diff?.publicFreeDeltaFromBaselineMb ?: 0.0) else 0.0))
            .coerceAtLeast(0.0)
        val monthFreeMb = (snapshot?.directUsedMb ?: 0.0) + (snapshot?.publicFreeUsedMb ?: 0.0)
        val totalUsedMb = snapshot?.totalUsedMb ?: 0.0
        val domUsedMb = snapshot?.domesticUsedMb ?: 0.0
        val domRemainMb = snapshot?.domesticRemainMb ?: 0.0
        val jumpColor = resolveJumpColor(jumpMb, settings.alertThresholdMb)
        val jumpBgColor = resolveJumpBgColor(jumpMb, settings.alertThresholdMb)

        val baseAlpha = (settings.overlayAlphaPermille / 1000f).coerceIn(0.55f, 1.0f)
        root.alpha = if (settings.touchThrough) (baseAlpha * 0.86f).coerceIn(0.45f, 1.0f) else baseAlpha

        val stickerBmp = resolveOverlayStickerBitmap(settings)
        if (settings.mascotStickerEnabled && !isMiniCollapsed && stickerBmp != null) {
            overlayMascotView.scaleType = if (settings.customStickerUsed) {
                ImageView.ScaleType.FIT_CENTER
            } else {
                ImageView.ScaleType.CENTER_CROP
            }
            overlayMascotView.setImageBitmap(stickerBmp)
            overlayMascotView.visibility = View.VISIBLE
        } else {
            overlayMascotView.visibility = View.GONE
        }

        if (settings.customOverlayTextEnabled) {
            val defaultBgArgb = Color.parseColor("#EB101216")
            val bgArgb = OverlayTemplateEngine.parseHexColorArgb(settings.overlayBgColorHex, defaultBgArgb) ?: defaultBgArgb
            val bgAlpha = android.graphics.Color.alpha(bgArgb)
            val strokeColor = when {
                !settings.overlayBorderEnabled -> Color.TRANSPARENT
                settings.touchThrough -> Color.parseColor("#4D64D2FF")
                bgAlpha == 0 -> Color.TRANSPARENT
                else -> Color.parseColor("#2EFFFFFF")
            }
            val strokeW = if (strokeColor == Color.TRANSPARENT) 0f else 0.6f
            val cornerRadius = settings.overlayCornerRadiusDp.coerceIn(0, 32).toFloat()
            val overlayBgBmp = resolveOverlayBgBitmap(settings)
            root.background = if (overlayBgBmp != null && bgAlpha > 0) {
                ThemedGlassDrawable(
                    bitmap = overlayBgBmp,
                    imageAlphaPermille = settings.overlayBgImageAlphaPermille,
                    baseFillColor = bgArgb,
                    strokeColor = strokeColor,
                    cornerRadiusPx = dpF(cornerRadius),
                    strokeWidthPx = dpF(strokeW)
                )
            } else {
                createGlassBackground(
                    fillColor = bgArgb,
                    strokeColor = strokeColor,
                    radiusDp = cornerRadius,
                    strokeWidthDp = strokeW
                )
            }
            root.elevation = if (bgAlpha == 0) 0f else dp(12).toFloat()
            val pad = OverlayTemplateEngine.parsePaddingDpCsv(settings.overlayPaddingCsv)
            if (isMiniCollapsed) {
                root.setPadding(dp(pad[0].coerceAtMost(8)), dp(pad[1].coerceAtMost(5)), dp(pad[2].coerceAtMost(8)), dp(pad[3].coerceAtMost(5)))
            } else {
                root.setPadding(dp(pad[0]), dp(pad[1]), dp(pad[2]), dp(pad[3]))
            }

            val env = NetworkEnvInspector.inspect(this)
            val ipInfo = ExitIpResolver.currentCached()
            val tplCtx = OverlayTemplateEngine.OverlayTemplateContext(
                snapshot = snapshot,
                diff = diff,
                account = account,
                pollCount = pollCount,
                failCount = consecutiveFailCount,
                downBps = liveDownBps,
                upBps = liveUpBps,
                netEnvBadge = env.shortBadge,
                ip = ipInfo?.ip.orEmpty(),
                ipCity = ipInfo?.ipCity.orEmpty(),
                billingCycleDay = settings.billingCycleDay,
                alertThresholdMb = settings.alertThresholdMb,
                includePublicFreeInDelta = settings.includePublicFreeInDelta,
                isRefreshing = isRefreshingNow,
                baselineTimeMillis = baseline?.queryTimeMillis ?: serviceStartMillis,
                serviceStartMillis = serviceStartMillis
            )
            val textSp = settings.overlayTextSizeSp.coerceIn(8, 30).toFloat()
            val lineMult = (settings.overlayLineSpacingPermille / 1000f).coerceIn(0.70f, 1.60f)
            val defaultTextColor = OverlayTemplateEngine.parseHexColorArgb(settings.overlayTextColorHex, Color.WHITE) ?: Color.WHITE

            if (isExpanded) {
                compactContainer.visibility = View.GONE
                expandedContainer.visibility = View.VISIBLE
                expandedContainer.minimumWidth = dp(220)
                expandedDefaultContainer.visibility = View.GONE
                expandedCustomLinesContainer.visibility = View.VISIBLE
                expandedActionsRow.visibility = if (settings.showExpandedActionButtons) View.VISIBLE else View.GONE
                val lines = OverlayTemplateEngine.render(settings.customOpenTemplate, tplCtx)
                populateCustomLinesContainer(expandedCustomLinesContainer, lines, textSp, defaultTextColor, lineMult)
                refreshBtn.text = if (isRefreshingNow) "刷新中…" else "刷新"
                refreshBtn.isEnabled = !isRefreshingNow
            } else {
                compactContainer.visibility = View.VISIBLE
                compactContainer.minimumWidth = 0
                expandedContainer.visibility = View.GONE
                compactRow.visibility = View.GONE
                standardDividerView.visibility = View.GONE
                standardGridContainer.visibility = View.GONE
                compactSubText.visibility = View.GONE
                customLinesContainer.visibility = View.VISIBLE
                val tpl = if (isMiniCollapsed) settings.customSuccinctTemplate else settings.customCloseTemplate
                val lines = OverlayTemplateEngine.render(tpl, tplCtx)
                populateCustomLinesContainer(customLinesContainer, lines, textSp, defaultTextColor, lineMult)
            }
            return
        }

        // Standard / Built-in 1TS mode
        compactRow.visibility = View.VISIBLE
        customLinesContainer.visibility = View.GONE
        expandedDefaultContainer.visibility = View.VISIBLE
        expandedCustomLinesContainer.visibility = View.GONE
        expandedActionsRow.visibility = View.VISIBLE
        root.elevation = dp(12).toFloat()

        // Sleek frosted dark surface: Dynamic Island pill in compact, 1TS card in standard
        val strokeHex = if (settings.touchThrough) "#4D64D2FF" else "#2EFFFFFF"
        val radiusDp = when {
            isExpanded -> 20f
            settings.compactOverlay -> 20f
            else -> 14f
        }
        val fillHex = if (settings.compactOverlay) "#F2000000" else "#EB101216"
        val fillArgb = Color.parseColor(fillHex)
        val strokeArgb = Color.parseColor(strokeHex)
        val overlayBgBmp = resolveOverlayBgBitmap(settings)
        root.background = if (overlayBgBmp != null) {
            ThemedGlassDrawable(
                bitmap = overlayBgBmp,
                imageAlphaPermille = settings.overlayBgImageAlphaPermille,
                baseFillColor = fillArgb,
                strokeColor = strokeArgb,
                cornerRadiusPx = dpF(radiusDp),
                strokeWidthPx = dpF(0.6f)
            )
        } else {
            createGlassBackground(
                fillColor = fillArgb,
                strokeColor = strokeArgb,
                radiusDp = radiusDp,
                strokeWidthDp = 0.6f
            )
        }

        if (isExpanded) {
            // State C: Expanded Detail Control Card
            root.setPadding(dp(14), dp(12), dp(14), dp(12))
            compactContainer.visibility = View.GONE
            expandedContainer.visibility = View.VISIBLE
            expandedContainer.minimumWidth = dp(248)

            val pkgName = snapshot?.packageName?.takeIf { it.isNotBlank() }
                ?: account?.name?.takeIf { it.isNotBlank() }
                ?: "2TS 免流监控"
            expandedTitleText.text = RedactedLogFormatter.redact(pkgName)
            val multiSim = storage.accounts.value.size >= 2
            expandedBadgeText.text = buildString {
                append(carrier?.shortName ?: "未连接")
                if (multiSim) append(" ⇄ 切卡")
                if (settings.touchThrough) append(" · 穿透")
            }

            if (snapshot != null) {
                monthTotalValueText.text = "用 ${format1TsMb(totalUsedMb)} / 月免 ${format1TsMb(monthFreeMb)}"
                val expandedQuotaDisplay = FlowCalculator.resolvePrimaryQuotaDisplay(snapshot)
                val isUncappedExpandedDom = expandedQuotaDisplay.label == "通用" && !expandedQuotaDisplay.isDepleted
                domesticValueText.text = if (isUncappedExpandedDom) {
                    "用 ${format1TsMb(domUsedMb)} (不限量)"
                } else {
                    "用 ${format1TsMb(domUsedMb)} / 剩 ${format1TsMb(domRemainMb)}"
                }
                val hasUnlimitedDirect = snapshot.items.any {
                    it.category == com.iosflow.monitor.model.BucketCategory.DIRECT && it.isUnlimited
                }
                val pubExtra = if (snapshot.publicFreeUsedMb > 0.0) {
                    " · 公免 ${format1TsMb(snapshot.publicFreeUsedMb)}"
                } else ""
                directValueText.text = when {
                    snapshot.directRemainMb > 0.0 ->
                        "用 ${format1TsMb(snapshot.directUsedMb)} / 剩 ${format1TsMb(snapshot.directRemainMb)}$pubExtra"
                    hasUnlimitedDirect ->
                        "用 ${format1TsMb(snapshot.directUsedMb)} (不限量)$pubExtra"
                    monthFreeMb > 0.0 ->
                        "已免 ${format1TsMb(monthFreeMb)}$pubExtra"
                    else -> "0.00M"
                }
                jumpValueText.text = FlowCalculator.formatSignedMb(jumpMb)
                jumpValueText.setTextColor(jumpColor)
                jumpValueText.background = createGlassBackground(
                    fillColor = jumpBgColor,
                    strokeColor = Color.TRANSPARENT,
                    radiusDp = 10f,
                    strokeWidthDp = 0f
                )
                freeDeltaValueText.text = FlowCalculator.formatSignedMb(freeDeltaMb)
                refreshTimeText.text = buildString {
                    if (isRefreshingNow) {
                        append("刷新中…")
                    } else {
                        append("${formatClock(snapshot.queryTimeMillis)} (${FlowCalculator.formatDurationSince(snapshot.queryTimeMillis)})")
                    }
                    if (settings.showOverlayPollCount && pollCount > 0) append(" · #$pollCount")
                    if (settings.showOverlayNetSpeed) append(" · ↓${formatNetRate(liveDownBps)}")
                }
            } else {
                monthTotalValueText.text = "-- / --"
                domesticValueText.text = "-- / --"
                directValueText.text = "--"
                jumpValueText.text = "+0.00 MB"
                jumpValueText.setTextColor(Color.parseColor("#30D158"))
                jumpValueText.background = createGlassBackground(
                    fillColor = Color.parseColor("#2430D158"),
                    strokeColor = Color.TRANSPARENT,
                    radiusDp = 10f,
                    strokeWidthDp = 0f
                )
                freeDeltaValueText.text = "+0.00 MB"
                refreshTimeText.text = if (isRefreshingNow) "刷新中…" else "尚未刷新"
            }

            if (!lastError.isNullOrBlank()) {
                errorBannerText.visibility = View.VISIBLE
                errorBannerText.text = "异常: ${RedactedLogFormatter.redact(lastError)}"
            } else {
                errorBannerText.visibility = View.GONE
            }

            val env = NetworkEnvInspector.inspect(this)
            netEnvValueText.text = env.shortBadge
            netEnvValueText.setTextColor(
                when {
                    env.isSafeCellularVpn -> Color.parseColor("#30D158")
                    env.isDirectCellularWarning -> Color.parseColor("#FF9F0A")
                    else -> Color.parseColor("#F3F6FC")
                }
            )

            refreshBtn.text = if (isRefreshingNow) "刷新中…" else "刷新"
            refreshBtn.isEnabled = !isRefreshingNow
        } else if (isMiniCollapsed) {
            root.setPadding(dp(8), dp(4), dp(8), dp(4))
            compactContainer.visibility = View.VISIBLE
            compactContainer.minimumWidth = 0
            expandedContainer.visibility = View.GONE
            standardDividerView.visibility = View.GONE
            standardGridContainer.visibility = View.GONE
            compactSubText.visibility = View.GONE
            compactFreeText.visibility = View.GONE
            compactMainText.visibility = View.GONE
            root.alpha = 0.80f
        } else if (settings.compactOverlay) {
            // State A: 1TS Single-Line Free-Flow Pill: 剩:[TS] 跳:[TD] 免:[FU]
            root.setPadding(dp(10), dp(5), dp(10), dp(5))
            compactContainer.visibility = View.VISIBLE
            compactContainer.minimumWidth = 0
            expandedContainer.visibility = View.GONE
            standardDividerView.visibility = View.GONE
            standardGridContainer.visibility = View.GONE
            compactSubText.visibility = View.GONE
            compactMainText.visibility = View.VISIBLE
            compactFreeText.visibility = View.VISIBLE

            (carrierDotView.layoutParams as LinearLayout.LayoutParams).let { lp ->
                lp.width = dp(6)
                lp.height = dp(6)
                lp.marginEnd = dp(5)
                carrierDotView.layoutParams = lp
            }

            (compactMainText.layoutParams as LinearLayout.LayoutParams).let { lp ->
                lp.width = LinearLayout.LayoutParams.WRAP_CONTENT
                lp.weight = 0f
                compactMainText.layoutParams = lp
            }
            val quotaDisplay = snapshot?.let { FlowCalculator.resolvePrimaryQuotaDisplay(it) }
            compactMainText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            compactMainText.setTextColor(
                if (quotaDisplay?.isDepleted == true) Color.parseColor("#FF6961") else Color.WHITE
            )
            compactMainText.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            compactMainText.maxWidth = Int.MAX_VALUE
            compactMainText.text = when {
                quotaDisplay != null ->
                    "${if (quotaDisplay.label == "通余") "剩" else "用"}:${quotaDisplay.valueText}"
                isRefreshingNow -> "刷新中…"
                account != null -> "等待刷新"
                else -> "未配置"
            }

            (compactJumpText.layoutParams as LinearLayout.LayoutParams).let { lp ->
                lp.marginStart = dp(6)
                compactJumpText.layoutParams = lp
            }
            compactJumpText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            compactJumpText.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            compactJumpText.setPadding(dp(6), dp(2), dp(6), dp(2))
            compactJumpText.text = "跳:${FlowCalculator.formatCompactMb(jumpMb)}"
            compactJumpText.setTextColor(jumpColor)
            compactJumpText.background = createGlassBackground(
                fillColor = jumpBgColor,
                strokeColor = Color.TRANSPARENT,
                radiusDp = 12f,
                strokeWidthDp = 0f
            )

            compactFreeText.text = buildString {
                append("免:${FlowCalculator.formatCompactMb(freeDeltaMb)}")
                if (settings.showOverlayNetSpeed) {
                    append(" ↓${formatNetRateCompact(liveDownBps)}")
                }
                if (settings.showOverlayPollCount && pollCount > 0) {
                    append(" #$pollCount")
                }
            }
        } else {
            // State B: 1TS Classic 4-Row x 2-Column Free-Flow Monitor Card
            root.setPadding(dp(11), dp(8), dp(11), dp(8))
            compactContainer.visibility = View.VISIBLE
            compactContainer.minimumWidth = dp(208)
            expandedContainer.visibility = View.GONE
            compactMainText.visibility = View.VISIBLE
            compactFreeText.visibility = View.GONE

            (carrierDotView.layoutParams as LinearLayout.LayoutParams).let { lp ->
                lp.width = dp(7)
                lp.height = dp(7)
                lp.marginEnd = dp(6)
                carrierDotView.layoutParams = lp
            }

            (compactMainText.layoutParams as LinearLayout.LayoutParams).let { lp ->
                lp.width = 0
                lp.weight = 1f
                compactMainText.layoutParams = lp
            }
            val shortCarrier = carrier?.shortName ?: "流量"
            val pkgTitle = snapshot?.packageName?.takeIf { it.isNotBlank() }
                ?: account?.name?.takeIf { it.isNotBlank() }
            compactMainText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            compactMainText.setTextColor(Color.WHITE)
            compactMainText.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            compactMainText.maxWidth = dp(150)
            compactMainText.text = when {
                pkgTitle != null -> "$shortCarrier · ${RedactedLogFormatter.redact(pkgTitle)}"
                account == null -> "$shortCarrier · 未配置账号"
                else -> "$shortCarrier · 流量监控"
            }

            (compactJumpText.layoutParams as LinearLayout.LayoutParams).let { lp ->
                lp.marginStart = dp(6)
                compactJumpText.layoutParams = lp
            }
            compactJumpText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            compactJumpText.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            compactJumpText.setPadding(dp(2), 0, dp(2), 0)
            compactJumpText.setTextColor(Color.parseColor("#9AA7BD"))
            compactJumpText.background = null
            compactJumpText.text = buildString {
                append(
                    when {
                        isRefreshingNow -> "刷新中…"
                        snapshot != null -> formatClock(snapshot.queryTimeMillis)
                        else -> "待刷新"
                    }
                )
                if (settings.touchThrough) append(" · 穿透")
            }

            standardDividerView.visibility = View.VISIBLE
            if (snapshot != null) {
                standardGridContainer.visibility = View.VISIBLE
                row2LeftText.text = "月用 ${format1TsMb(totalUsedMb)}"
                row2RightText.text = "月免 ${format1TsMb(monthFreeMb)}"
                row3LeftText.text = "通用 ${format1TsMb(domUsedMb)}"
                val cardQuotaDisplay = FlowCalculator.resolvePrimaryQuotaDisplay(snapshot)
                val isUncappedCardDom = cardQuotaDisplay.label == "通用" && !cardQuotaDisplay.isDepleted
                row3RightText.text = if (isUncappedCardDom) "通余 不限量" else "通余 ${format1TsMb(domRemainMb)}"
                row3RightText.setTextColor(
                    Color.parseColor(if (cardQuotaDisplay.isDepleted) "#FF6961" else "#87CEFA")
                )
                row4LeftText.text = "跳点 ${format1TsMb(jumpMb)}"
                row4LeftText.setTextColor(jumpColor)
                row4RightText.text = "本免 ${format1TsMb(freeDeltaMb)}"
                if (!lastError.isNullOrBlank()) {
                    compactSubText.visibility = View.VISIBLE
                    compactSubText.setTextColor(Color.parseColor("#FF8A80"))
                    compactSubText.text = "异常: ${RedactedLogFormatter.redact(lastError).take(26)}"
                } else if (settings.showOverlayNetSpeed || (settings.showOverlayPollCount && pollCount > 0)) {
                    compactSubText.visibility = View.VISIBLE
                    compactSubText.setTextColor(Color.parseColor("#9AA7BD"))
                    compactSubText.text = buildString {
                        if (settings.showOverlayNetSpeed) {
                            append("↓${formatNetRate(liveDownBps)} ↑${formatNetRate(liveUpBps)}")
                        }
                        if (settings.showOverlayPollCount && pollCount > 0) {
                            if (isNotEmpty()) append(" · ")
                            append("第${pollCount}次查询")
                        }
                    }
                } else {
                    compactSubText.visibility = View.GONE
                }
            } else {
                standardGridContainer.visibility = View.GONE
                compactSubText.visibility = View.VISIBLE
                compactSubText.setTextColor(
                    if (!lastError.isNullOrBlank()) Color.parseColor("#FF8A80") else Color.parseColor("#B8C4D9")
                )
                compactSubText.text = when {
                    !lastError.isNullOrBlank() -> "异常: ${RedactedLogFormatter.redact(lastError).take(26)}"
                    isRefreshingNow -> "正在查询实时流量与定向明细…"
                    account != null -> "等待刷新 · 点击展开详情"
                    else -> "请先添加并启用运营商账号"
                }
            }
        }
    }

    private fun populateCustomLinesContainer(
        container: LinearLayout,
        lines: List<OverlayTemplateEngine.ParsedOverlayLine>,
        textSizeSp: Float,
        defaultTextColor: Int,
        lineSpacingMult: Float
    ) {
        container.removeAllViews()
        val extraPadPx = ((lineSpacingMult - 1.0f) * dp(6)).toInt().coerceAtLeast(0)
        val compactGapPx = if (lineSpacingMult < 0.98f) -dp(1) else extraPadPx
        for ((idx, line) in lines.withIndex()) {
            if (line.isDivider) {
                val div = View(this).apply {
                    setBackgroundColor(Color.parseColor("#33FFFFFF"))
                }
                container.addView(
                    div,
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
                        topMargin = dp(3)
                        bottomMargin = dp(3)
                    }
                )
                continue
            }
            if (line.columns.size <= 1) {
                val segs = line.columns.firstOrNull()?.segments.orEmpty()
                val tv = TextView(this).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
                    setTextColor(defaultTextColor)
                    setLineSpacing(0f, lineSpacingMult)
                    text = buildSpannableFromSegments(segs)
                    includeFontPadding = false
                    if (idx < lines.lastIndex && compactGapPx != 0) {
                        setPadding(0, 0, 0, compactGapPx.coerceAtLeast(0))
                    }
                }
                container.addView(tv)
            } else {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    if (idx < lines.lastIndex && compactGapPx > 0) {
                        setPadding(0, 0, 0, compactGapPx)
                    }
                }
                line.columns.forEachIndexed { colIdx, col ->
                    val tv = TextView(this).apply {
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
                        setTextColor(defaultTextColor)
                        setLineSpacing(0f, lineSpacingMult)
                        text = buildSpannableFromSegments(col.segments)
                        includeFontPadding = false
                    }
                    val lp = if (col.isSeparatorColumn) {
                        LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply {
                            marginStart = dp(4)
                            marginEnd = dp(4)
                        }
                    } else {
                        LinearLayout.LayoutParams(
                            0,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            1f
                        ).apply {
                            if (colIdx < line.columns.lastIndex) marginEnd = dp(6)
                        }
                    }
                    row.addView(tv, lp)
                }
                container.addView(
                    row,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                )
            }
        }
    }

    private fun buildSpannableFromSegments(segments: List<OverlayTemplateEngine.StyledSegment>): SpannableStringBuilder {
        val sb = SpannableStringBuilder()
        for (seg in segments) {
            if (seg.text.isEmpty()) continue
            val start = sb.length
            sb.append(seg.text)
            val end = sb.length
            seg.fgColorArgb?.let {
                sb.setSpan(ForegroundColorSpan(it), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            seg.bgColorArgb?.let {
                sb.setSpan(BackgroundColorSpan(it), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            val styleFlag = when {
                seg.bold && seg.italic -> Typeface.BOLD_ITALIC
                seg.bold -> Typeface.BOLD
                seg.italic -> Typeface.ITALIC
                else -> Typeface.NORMAL
            }
            if (styleFlag != Typeface.NORMAL) {
                sb.setSpan(StyleSpan(styleFlag), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (seg.underline) {
                sb.setSpan(UnderlineSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (seg.strike) {
                sb.setSpan(StrikethroughSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (seg.monospace) {
                sb.setSpan(TypefaceSpan("monospace"), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        return sb
    }

    private fun format1TsMb(mb: Double): String {
        if (mb.isNaN() || mb.isInfinite()) return "0.00M"
        val absMb = abs(mb)
        return if (absMb >= 1024.0) {
            String.format(Locale.US, "%.2fG", mb / 1024.0)
        } else {
            String.format(Locale.US, "%.2fM", mb)
        }
    }

    private fun formatClock(timeMillis: Long): String {
        if (timeMillis <= 0L) return "--:--:--"
        return SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(timeMillis))
    }

    private fun formatNetRate(bps: Long): String {
        val safe = bps.coerceAtLeast(0L)
        return when {
            safe < 1024L -> "${safe}B/s"
            safe < 1024L * 1024L -> "${safe / 1024L}K/s"
            else -> String.format(Locale.US, "%.1fM/s", safe / (1024.0 * 1024.0))
        }
    }

    private fun formatNetRateCompact(bps: Long): String {
        val safe = bps.coerceAtLeast(0L)
        return when {
            safe < 1024L -> "${safe}B"
            safe < 1024L * 1024L -> "${safe / 1024L}K"
            else -> String.format(Locale.US, "%.1fM", safe / (1024.0 * 1024.0))
        }
    }

    private fun attachDragAndTapHandler(root: View, params: WindowManager.LayoutParams) {
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var isDragging = false
        var lastTapAtMs = 0L
        var edgeAnimator: android.animation.ValueAnimator? = null

        root.setOnTouchListener { _, event ->
            if (storage.settings.value.touchThrough) return@setOnTouchListener false

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    edgeAnimator?.cancel()
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isDragging = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (!isDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        isDragging = true
                    }
                    if (isDragging) {
                        val (screenW, screenH) = getScreenBounds()
                        val maxX = (screenW - root.width).coerceAtLeast(0)
                        val maxY = (screenH - root.height).coerceAtLeast(0)
                        params.x = (initialX + dx).coerceIn(0, maxX)
                        params.y = (initialY + dy).coerceIn(0, maxY)
                        try {
                            windowManager.updateViewLayout(root, params)
                        } catch (_: Throwable) {
                        }
                    }
                    true
                }

                MotionEvent.ACTION_UP -> {
                    if (isDragging) {
                        preMiniCollapseX = null
                        val finalY = params.y
                        val snapEnabled = storage.settings.value.overlayEdgeSnap
                        if (snapEnabled) {
                            val (screenW, _) = getScreenBounds()
                            val edgeMargin = dp(8)
                            val maxEdgeX = (screenW - root.width - edgeMargin).coerceAtLeast(edgeMargin)
                            val centerX = params.x + root.width / 2
                            val targetX = if (centerX <= screenW / 2) edgeMargin else maxEdgeX
                            storage.updateSettings { it.copy(floatX = targetX, floatY = finalY) }
                            edgeAnimator?.cancel()
                            edgeAnimator = android.animation.ValueAnimator.ofInt(params.x, targetX).apply {
                                duration = 160L
                                addUpdateListener { anim ->
                                    params.x = anim.animatedValue as Int
                                    runCatching { windowManager.updateViewLayout(root, params) }
                                }
                                start()
                            }
                        } else {
                            val finalX = params.x
                            storage.updateSettings { it.copy(floatX = finalX, floatY = finalY) }
                        }
                    } else {
                        val nowTapMs = android.os.SystemClock.elapsedRealtime()
                        val allowDoubleTap = storage.settings.value.doubleTapMiniCapsule
                        if (allowDoubleTap && nowTapMs - lastTapAtMs <= 280L) {
                            lastTapAtMs = 0L
                            if (isMiniCollapsed) {
                                exitMiniCollapsed()
                            } else {
                                enterMiniCollapsed()
                            }
                        } else {
                            lastTapAtMs = nowTapMs
                            if (isMiniCollapsed) {
                                exitMiniCollapsed()
                            } else {
                                isExpanded = !isExpanded
                                renderOverlay()
                                overlayRoot?.let { r ->
                                    overlayParams?.let { p ->
                                        runCatching { windowManager.updateViewLayout(r, p) }
                                    }
                                }
                            }
                        }
                    }
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    isDragging = false
                    true
                }

                else -> false
            }
        }
    }

    private fun enterMiniCollapsed() {
        val p = overlayParams
        if (!isMiniCollapsed) {
            preMiniCollapseX = p?.x
        }
        isExpanded = false
        isMiniCollapsed = true
        renderOverlay()
        overlayRoot?.let { r ->
            if (p != null) {
                runCatching { windowManager.updateViewLayout(r, p) }
                r.post {
                    val currentRoot = overlayRoot ?: return@post
                    val currentParams = overlayParams ?: return@post
                    if (!isMiniCollapsed) return@post
                    val w = currentRoot.width.takeIf { it > 0 } ?: dp(96)
                    val screenW = getScreenBounds().first
                    val anchorX = preMiniCollapseX ?: currentParams.x
                    currentParams.x = if (anchorX + w / 2 <= screenW / 2) {
                        dp(6)
                    } else {
                        (screenW - w - dp(6)).coerceAtLeast(dp(6))
                    }
                    runCatching { windowManager.updateViewLayout(currentRoot, currentParams) }
                }
            }
        }
    }

    private fun exitMiniCollapsed() {
        isMiniCollapsed = false
        isExpanded = false
        overlayParams?.let { p ->
            p.x = preMiniCollapseX ?: storage.settings.value.floatX
        }
        preMiniCollapseX = null
        renderOverlay()
        overlayRoot?.let { r ->
            overlayParams?.let { p ->
                runCatching { windowManager.updateViewLayout(r, p) }
                r.post { clampActiveOverlayToScreen(snapToEdge = storage.settings.value.overlayEdgeSnap) }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun getScreenBounds(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val dm = DisplayMetrics()
            windowManager.defaultDisplay.getMetrics(dm)
            dm.widthPixels to dm.heightPixels
        }
    }

    private fun carrierDotColor(carrier: Carrier?): Int {
        return when (carrier) {
            Carrier.UNICOM -> Color.parseColor("#FF5E3A")
            Carrier.TELECOM -> Color.parseColor("#0A84FF")
            Carrier.MOBILE -> Color.parseColor("#30D158")
            null -> Color.parseColor("#8E8E93")
        }
    }

    private fun resolveJumpColor(jumpMb: Double, thresholdMb: Double): Int {
        return when {
            thresholdMb > 0.0 && jumpMb >= thresholdMb -> Color.parseColor("#FF453A")
            (thresholdMb > 0.0 && jumpMb >= thresholdMb * 0.75) || jumpMb > 0.01 -> Color.parseColor("#FF9F0A")
            else -> Color.parseColor("#30D158")
        }
    }

    private fun resolveJumpBgColor(jumpMb: Double, thresholdMb: Double): Int {
        return when {
            thresholdMb > 0.0 && jumpMb >= thresholdMb -> Color.parseColor("#33FF453A")
            (thresholdMb > 0.0 && jumpMb >= thresholdMb * 0.75) || jumpMb > 0.01 -> Color.parseColor("#29FF9F0A")
            else -> Color.parseColor("#2430D158")
        }
    }

    private fun resolveOverlayBgBitmap(settings: MonitorSettings): Bitmap? {
        if (!settings.overlayBgImageEnabled) return null
        val key = "${settings.themePackId}|${settings.activeBgSource}|${storage.themeBgRevision.value}"
        if (key != cachedOverlayBgKey) {
            cachedOverlayBgKey = key
            cachedOverlayBgBitmap = ThemeBitmapLoader.loadActiveBackgroundBitmap(this, settings, 360)
        }
        return cachedOverlayBgBitmap
    }

    private fun resolveOverlayStickerBitmap(settings: MonitorSettings): Bitmap? {
        if (!settings.mascotStickerEnabled) return null
        val key = "${settings.mascotStickerEnabled}|${settings.customStickerUsed}|${settings.themePackId}|${settings.activeBgSource}|${storage.themeBgRevision.value}"
        if (key != cachedOverlayStickerKey) {
            cachedOverlayStickerKey = key
            cachedOverlayStickerBitmap = ThemeBitmapLoader.loadActiveStickerBitmap(this, settings, 128)
        }
        return cachedOverlayStickerBitmap
    }

    private class ThemedGlassDrawable(
        private val bitmap: Bitmap,
        imageAlphaPermille: Int,
        private val baseFillColor: Int,
        private val strokeColor: Int,
        private val cornerRadiusPx: Float,
        private val strokeWidthPx: Float
    ) : Drawable() {
        private val rect = RectF()
        private val shaderMatrix = Matrix()
        private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = baseFillColor
        }
        private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#33000000")
        }
        private val shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            this.shader = this@ThemedGlassDrawable.shader
            alpha = (imageAlphaPermille * 255 / 1000).coerceIn(25, 235)
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = strokeColor
            strokeWidth = strokeWidthPx
        }

        override fun onBoundsChange(bounds: android.graphics.Rect) {
            super.onBoundsChange(bounds)
            val w = bounds.width().toFloat().coerceAtLeast(1f)
            val h = bounds.height().toFloat().coerceAtLeast(1f)
            val bw = bitmap.width.toFloat().coerceAtLeast(1f)
            val bh = bitmap.height.toFloat().coerceAtLeast(1f)
            val scale = maxOf(w / bw, h / bh)
            val dx = bounds.left + (w - bw * scale) / 2f
            val dy = bounds.top + (h - bh * scale) / 2f
            shaderMatrix.setScale(scale, scale)
            shaderMatrix.postTranslate(dx, dy)
            shader.setLocalMatrix(shaderMatrix)
            val inset = if (strokeWidthPx > 0f) strokeWidthPx / 2f else 0f
            rect.set(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset)
        }

        override fun draw(canvas: Canvas) {
            if (bitmap.isRecycled) {
                canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, basePaint)
                return
            }
            canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, basePaint)
            canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, bitmapPaint)
            canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, scrimPaint)
            if (strokeWidthPx > 0f && Color.alpha(strokeColor) > 0) {
                canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, strokePaint)
            }
        }

        override fun setAlpha(alpha: Int) {
            bitmapPaint.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            bitmapPaint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private fun createGlassBackground(
        fillColor: Int,
        strokeColor: Int,
        radiusDp: Float,
        strokeWidthDp: Float
    ): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpF(radiusDp)
            setColor(fillColor)
            if (strokeWidthDp > 0f) {
                setStroke(dpF(strokeWidthDp).toInt().coerceAtLeast(1), strokeColor)
            }
        }
    }

    private fun createCircleDrawable(color: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    private fun dpF(value: Float): Float {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            resources.displayMetrics
        )
    }

    private fun cycleToNextAccount() {
        val list = storage.accounts.value
        if (list.size < 2) return
        val activeId = storage.activeAccountId.value
        val curIdx = list.indexOfFirst { it.id == activeId }.let { if (it < 0) 0 else it }
        val next = list[(curIdx + 1) % list.size]
        storage.setActiveAccount(next.id)
        hasAlertedForCrossing = false
        notificationManager.cancel(ALERT_NOTIFICATION_ID)
        renderOverlay()
        overlayRoot?.let { r ->
            overlayParams?.let { p ->
                runCatching { windowManager.updateViewLayout(r, p) }
            }
        }
        updateNotification()
        val snap = storage.latestByAccount.value[next.id]
        if (snap == null || (System.currentTimeMillis() - snap.queryTimeMillis >= 45_000L)) {
            refreshChannel.trySend(Unit)
        }
    }

    companion object {
        const val ACTION_START = "com.iosflow.monitor.action.START"
        const val ACTION_STOP = "com.iosflow.monitor.action.STOP"
        const val ACTION_REFRESH_NOW = "com.iosflow.monitor.action.REFRESH_NOW"
        const val ACTION_RESET_BASELINE = "com.iosflow.monitor.action.RESET_BASELINE"
        const val ACTION_TOGGLE_TOUCH_THROUGH = "com.iosflow.monitor.action.TOGGLE_TOUCH_THROUGH"
        const val ACTION_APPLY_SETTINGS = "com.iosflow.monitor.action.APPLY_SETTINGS"
        const val ACTION_SWITCH_ACCOUNT = "com.iosflow.monitor.action.SWITCH_ACCOUNT"
        const val ACTION_TOGGLE_WINDOW_VISIBILITY = "com.iosflow.monitor.action.TOGGLE_WINDOW_VISIBILITY"

        private const val CHANNEL_ID = "flow_overlay_channel"
        private const val CHANNEL_ID_HIGH = "flow_overlay_high_channel"
        private const val NOTIFICATION_ID = 2001
        const val ALERT_CHANNEL_ID = "flow_jump_alert_channel"
        const val ALERT_NOTIFICATION_ID = 2002
        private const val VPN_DROP_NOTIFICATION_ID = 2012
        private const val LOW_QUOTA_NOTIFICATION_ID = 2013
        private const val WAKE_LOCK_TAG = "IosFlowMonitor::PollingWakeLock"

        fun start(context: Context) {
            sendAction(context, ACTION_START)
        }

        fun stop(context: Context) {
            sendAction(context, ACTION_STOP)
        }

        fun sendAction(context: Context, action: String) {
            val intent = Intent(context, FloatWindowService::class.java).apply {
                this.action = action
            }
            if (action == ACTION_STOP) {
                context.startService(intent)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun computeEffectivePollIntervalSec(
            intervalSec: Int,
            isInteractive: Boolean,
            screenOffSlowPoll: Boolean,
            hasMobileAccount: Boolean
        ): Int {
            val safeInterval = intervalSec.coerceAtLeast(5)
            if (isInteractive || !screenOffSlowPoll) return safeInterval
            val rawSlow = maxOf(safeInterval * 4, 120)
            return if (hasMobileAccount) rawSlow.coerceAtMost(360) else rawSlow
        }

        internal fun shouldRunScreenOffMobileKeepAlive(
            energySavingHideWhenScreenOff: Boolean,
            isInteractive: Boolean,
            hasMobileAccount: Boolean,
            nowMillis: Long,
            lastKeepAliveMillis: Long
        ): Boolean {
            if (!energySavingHideWhenScreenOff || isInteractive || !hasMobileAccount) return false
            return (nowMillis - lastKeepAliveMillis) >= 3 * 60_000L
        }

        internal fun clampOverlayCoordinates(
            x: Int,
            y: Int,
            viewWidth: Int,
            viewHeight: Int,
            screenWidth: Int,
            screenHeight: Int,
            edgeSnap: Boolean,
            edgeMarginPx: Int
        ): Pair<Int, Int> {
            val safeW = viewWidth.coerceAtLeast(0)
            val safeH = viewHeight.coerceAtLeast(0)
            val maxX = (screenWidth - safeW).coerceAtLeast(0)
            val maxY = (screenHeight - safeH).coerceAtLeast(0)
            val clampedX = x.coerceIn(0, maxX)
            val clampedY = y.coerceIn(0, maxY)
            if (!edgeSnap || screenWidth <= 0) {
                return clampedX to clampedY
            }
            val margin = edgeMarginPx.coerceAtLeast(0)
            val leftEdge = margin.coerceAtMost(maxX)
            val rightEdge = (screenWidth - safeW - margin).coerceAtLeast(leftEdge)
            val snappedX = if (clampedX + safeW / 2 <= screenWidth / 2) leftEdge else rightEdge
            return snappedX to clampedY
        }
    }
}
