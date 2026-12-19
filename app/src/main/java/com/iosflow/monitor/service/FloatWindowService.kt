package com.iosflow.monitor.service

import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.TrafficStats
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import com.iosflow.monitor.data.DeviceTrafficTracker
import com.iosflow.monitor.data.FlowStorage
import com.iosflow.monitor.data.OverlayTemplateEngine
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.MonitorSettings
import com.iosflow.monitor.model.QueryResult
import com.iosflow.monitor.network.ExitIpResolver
import com.iosflow.monitor.network.KeepAliveCookieInspector
import com.iosflow.monitor.network.MobileClient
import com.iosflow.monitor.network.MultiCarrierRepository
import com.iosflow.monitor.network.NetworkEnvInspector
import com.iosflow.monitor.network.NetworkEnvSnapshot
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
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/**
 * Foreground overlay & carrier polling guardian service.
 *
 * View hierarchy & rendering live in [OverlayViewHolder];
 * notifications, threshold escalation & remote Webhooks live in [OverlayNotificationCoordinator].
 */
class FloatWindowService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var storage: FlowStorage
    private lateinit var windowManager: WindowManager
    private lateinit var notificationManager: NotificationManager
    private lateinit var powerManager: PowerManager
    private lateinit var notificationCoordinator: OverlayNotificationCoordinator
    private var connectivityManager: ConnectivityManager? = null
    private var unlockReceiver: BroadcastReceiver? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var lastTriggerRefreshMs = 0L
    private var lastBgMobileKeepAliveMs = 0L

    private var viewHolder: OverlayViewHolder? = null
    private var overlayRoot: LinearLayout? = null
    private var overlayParams: WindowManager.LayoutParams? = null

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

    private val refreshChannel = Channel<Unit>(Channel.CONFLATED)
    private val screenWakeChannel = Channel<Unit>(Channel.CONFLATED)
    private var pollingJob: Job? = null
    private var speedTickerJob: Job? = null
    private var ipLookupJob: Job? = null
    private var isForegroundStarted = false
    @Volatile private var liveDownBps: Long = 0L
    @Volatile private var liveUpBps: Long = 0L

    @Volatile private var lastObservedNetEnv: NetworkEnvSnapshot? = null
    private var lastVpnDropAlertMs: Long = 0L
    private var lastScreenOffMobileKeepAliveMs: Long = 0L
    private var activeEdgeAnimator: android.animation.ValueAnimator? = null
    private var isDraggingOverlay = false
    private var lastNotificationSignature: String = ""
    private var lastNotifSpeedNotifyMs: Long = 0L

    private fun syncOverlayAttachmentForMode(settings: MonitorSettings = storage.settings.value) {
        if (!settings.showsDesktopOverlay) {
            if (overlayRoot != null) {
                removeOverlaySafely()
            }
        } else if (Settings.canDrawOverlays(this)) {
            if (overlayRoot == null) {
                createAndAttachOverlay()
            }
        } else if (overlayRoot != null) {
            removeOverlaySafely()
        }
    }

    private fun currentNetEnv(): NetworkEnvSnapshot {
        return lastObservedNetEnv ?: NetworkEnvInspector.inspect(applicationContext).also {
            lastObservedNetEnv = it
        }
    }

    private fun isOverlayEffectivelyVisible(settings: MonitorSettings = storage.settings.value): Boolean {
        if (overlayRoot == null || overlayHiddenByNotification) return false
        if (settings.hideOverlayInApp && storage.isAppInForeground.value) return false
        if (settings.energySavingHideWhenScreenOff && !runCatching { powerManager.isInteractive }.getOrDefault(true)) {
            return false
        }
        return true
    }

    override fun onCreate() {
        super.onCreate()
        storage = FlowStorage.getInstance(applicationContext)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        notificationCoordinator = OverlayNotificationCoordinator(
            context = this,
            storage = storage,
            notificationManager = notificationManager,
            serviceScope = serviceScope
        )

        notificationCoordinator.createNotificationChannels()
        ensureForeground()
        KeepAliveScheduler.ensureScheduled(applicationContext)

        if (!canRunMonitor(this, storage.settings.value)) {
            storage.setOverlayRunning(false)
            stopSelf()
            return
        }

        lastCompactModeSetting = storage.settings.value.compactOverlay
        lastPollingIntervalSec = storage.settings.value.refreshIntervalSec.coerceAtLeast(5)
        serviceStartMillis = System.currentTimeMillis()
        lastTriggerRefreshMs = serviceStartMillis
        val todayKey = FlowStorage.formatDateKey(serviceStartMillis)
        lastAutoResetDateKey = storage.getLastAutoResetDate().ifBlank {
            todayKey.also { storage.setLastAutoResetDate(it) }
        }
        syncOverlayAttachmentForMode(storage.settings.value)
        storage.setOverlayRunning(true)
        storage.setOverlayDesired(true)
        QuickMonitorTileService.requestSync(applicationContext, force = true)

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
                if (!interactive) {
                    if (liveDownBps != 0L || liveUpBps != 0L) {
                        liveDownBps = 0L
                        liveUpBps = 0L
                    }
                    // True zero-wakeup screen-off sleep: suspend until ACTION_SCREEN_ON wakes us
                    withTimeoutOrNull(120_000L) { screenWakeChannel.receive() }
                    while (screenWakeChannel.tryReceive().isSuccess) { /* drain */ }
                    val pair = readDeviceRxTxBytes()
                    prevRx = pair.first
                    prevTx = pair.second
                    prevMs = android.os.SystemClock.elapsedRealtime()
                    continue
                }
                val wantsOverlaySpeed = settings.showOverlayNetSpeed && isOverlayEffectivelyVisible(settings)
                val wantsStatusBarSpeed = settings.monitorDisplayMode != MonitorSettings.DISPLAY_OVERLAY_ONLY &&
                    settings.statusBarIconMode == MonitorSettings.STATUS_ICON_SPEED
                val wantsRichNotifSpeed = settings.monitorDisplayMode != MonitorSettings.DISPLAY_OVERLAY_ONLY &&
                    settings.richNotificationCardEnabled &&
                    !settings.customNotificationEnabled
                val shouldSample = wantsOverlaySpeed || wantsStatusBarSpeed || wantsRichNotifSpeed
                if (!shouldSample) {
                    delay(15_000L)
                    val pair = readDeviceRxTxBytes()
                    prevRx = pair.first
                    prevTx = pair.second
                    prevMs = android.os.SystemClock.elapsedRealtime()
                    continue
                }
                delay(1500L)
                val nowMs = android.os.SystemClock.elapsedRealtime()
                val (curRx, curTx) = readDeviceRxTxBytes()
                val dtMs = (nowMs - prevMs).coerceAtLeast(250L)
                if (prevRx >= 0L && curRx >= prevRx && prevTx >= 0L && curTx >= prevTx) {
                    val nextDown = ((curRx - prevRx) * 1000L) / dtMs
                    val nextUp = ((curTx - prevTx) * 1000L) / dtMs
                    if (nextDown != liveDownBps || nextUp != liveUpBps) {
                        val prevNotifIdle = liveDownBps < 512L && liveUpBps < 512L
                        val nextNotifIdle = nextDown < 512L && nextUp < 512L
                        liveDownBps = nextDown
                        liveUpBps = nextUp
                        if (wantsOverlaySpeed) {
                            renderOverlay()
                        }
                        if ((wantsStatusBarSpeed || wantsRichNotifSpeed) &&
                            !(prevNotifIdle && nextNotifIdle) &&
                            nowMs - lastNotifSpeedNotifyMs >= 2000L
                        ) {
                            lastNotifSpeedNotifyMs = nowMs
                            updateNotification()
                        }
                    }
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
                        Intent.ACTION_USER_PRESENT -> {
                            screenWakeChannel.trySend(Unit)
                            triggerDebouncedRefresh()
                        }
                        Intent.ACTION_SCREEN_OFF -> {
                            if (storage.settings.value.energySavingHideWhenScreenOff) {
                                renderOverlay()
                            }
                        }
                        Intent.ACTION_SCREEN_ON -> {
                            screenWakeChannel.trySend(Unit)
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
            serviceScope.launch {
                val refined = NetworkEnvInspector.inspectAsync(applicationContext, forceProbe = true)
                if (refined != lastObservedNetEnv) {
                    lastObservedNetEnv = refined
                    withContext(Dispatchers.Main) { renderOverlay() }
                }
            }
            serviceScope.launch {
                NetworkEnvInspector.envRevision.collect {
                    val refreshed = NetworkEnvInspector.inspect(applicationContext)
                    if (refreshed != lastObservedNetEnv) {
                        lastObservedNetEnv = refreshed
                        withContext(Dispatchers.Main) { renderOverlay() }
                    }
                }
            }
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
        serviceScope.launch {
            val curr = NetworkEnvInspector.inspectAsync(applicationContext, forceProbe = true)
            val prev = lastObservedNetEnv
            lastObservedNetEnv = curr
            if (storage.settings.value.vpnDropAlertEnabled &&
                NetworkEnvInspector.didDropVpnToDirectCellular(prev, curr)
            ) {
                val now = System.currentTimeMillis()
                if (now - lastVpnDropAlertMs >= 15_000L) {
                    lastVpnDropAlertMs = now
                    notificationCoordinator.postVpnDropAlertNotification()
                }
            }
            if (curr != prev) {
                withContext(Dispatchers.Main) {
                    renderOverlay()
                }
            }
            if (triggerRefresh) {
                triggerDebouncedRefresh()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureForeground()

        val action = intent?.action
        if (action != ACTION_STOP && !canRunMonitor(this, storage.settings.value)) {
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
                notificationCoordinator.resetAlertStateAndDismiss()
                renderOverlay()
                updateNotification(force = true)
            }

            ACTION_TOGGLE_WINDOW_VISIBILITY -> {
                overlayHiddenByNotification = !overlayHiddenByNotification
                renderOverlay()
                updateNotification(force = true)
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
                syncOverlayAttachmentForMode(settings)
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
                syncOverlayAttachmentForMode(storage.settings.value)
                storage.setOverlayDesired(true)
                storage.setOverlayRunning(true)
                triggerDebouncedRefresh()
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
        QuickMonitorTileService.requestSync(applicationContext, force = true)
        unlockReceiver?.let { runCatching { unregisterReceiver(it) } }
        unlockReceiver = null
        networkCallback?.let { cb -> runCatching { connectivityManager?.unregisterNetworkCallback(cb) } }
        networkCallback = null
        pollingJob?.cancel()
        speedTickerJob?.cancel()
        ipLookupJob?.cancel()
        serviceScope.cancel()
        removeOverlaySafely()
        super.onDestroy()
    }

    private fun ensureForeground() {
        val (notification, sig) = notificationCoordinator.buildNotificationWithSignature(
            netEnv = currentNetEnv(),
            consecutiveFailCount = consecutiveFailCount,
            liveDownBps = liveDownBps,
            liveUpBps = liveUpBps,
            isRefreshingNow = isRefreshingNow,
            overlayHiddenByNotification = overlayHiddenByNotification,
            serviceStartMillis = serviceStartMillis
        )
        if (!isForegroundStarted) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    startForeground(
                        OverlayNotificationCoordinator.NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                    )
                } else {
                    startForeground(OverlayNotificationCoordinator.NOTIFICATION_ID, notification)
                }
                isForegroundStarted = true
                lastNotificationSignature = sig
            } catch (_: Throwable) {
                storage.setOverlayRunning(false)
                stopSelf()
            }
        } else if (sig != lastNotificationSignature) {
            lastNotificationSignature = sig
            runCatching { notificationManager.notify(OverlayNotificationCoordinator.NOTIFICATION_ID, notification) }
        }
    }

    private fun updateNotification(force: Boolean = false) {
        if (!isForegroundStarted) return
        val (notification, sig) = notificationCoordinator.buildNotificationWithSignature(
            netEnv = currentNetEnv(),
            consecutiveFailCount = consecutiveFailCount,
            liveDownBps = liveDownBps,
            liveUpBps = liveUpBps,
            isRefreshingNow = isRefreshingNow,
            overlayHiddenByNotification = overlayHiddenByNotification,
            serviceStartMillis = serviceStartMillis
        )
        if (force || sig != lastNotificationSignature) {
            lastNotificationSignature = sig
            runCatching { notificationManager.notify(OverlayNotificationCoordinator.NOTIFICATION_ID, notification) }
        }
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
                syncOverlayAttachmentForMode(settings)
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
                if (!isDraggingOverlay && !isMiniCollapsed) {
                    applyStoredPosition(settings.floatX, settings.floatY)
                }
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

        serviceScope.launch {
            while (isActive) {
                if (!runCatching { powerManager.isInteractive }.getOrDefault(true)) {
                    delay(60_000L)
                    continue
                }
                delay(15_000L)
                val curSettings = storage.settings.value
                val showsRelativeDuration = isExpanded ||
                    (curSettings.customOverlayTextEnabled &&
                        (curSettings.customCloseTemplate.contains("runTime", ignoreCase = true) ||
                            curSettings.customOpenTemplate.contains("runTime", ignoreCase = true)))
                if (showsRelativeDuration && isOverlayEffectivelyVisible(curSettings)) {
                    renderOverlay()
                }
            }
        }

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
            if (immediate && storage.activeAccount != null) {
                executeQueryOnce()
            }

            while (isActive) {
                val curSettings = storage.settings.value
                val intervalSec = curSettings.refreshIntervalSec.coerceAtLeast(5)
                val hasMobile = storage.activeAccount?.carrier == Carrier.MOBILE ||
                    storage.accounts.value.any { KeepAliveCookieInspector.hasMobileKeepAliveMaterial(it) }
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
                withTimeoutOrNull(finalWaitSec * 1000L) {
                    refreshChannel.receive()
                }
                while (refreshChannel.tryReceive().isSuccess) {
                    // Drain coalesced triggers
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
        val env = currentNetEnv()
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
            val todayKey = FlowStorage.formatDateKey(System.currentTimeMillis())
            val persistedKey = lastAutoResetDateKey.ifBlank { storage.getLastAutoResetDate() }
            if (persistedKey.isNotEmpty() && todayKey != persistedKey) {
                lastAutoResetDateKey = todayKey
                storage.setLastAutoResetDate(todayKey)
                storage.resetAllBaselinesToCurrent()
                MultiCarrierRepository.resetAllAssetRateLimits()
                notificationCoordinator.resetAlertStateAndDismiss()
            } else if (persistedKey.isEmpty()) {
                lastAutoResetDateKey = todayKey
                storage.setLastAutoResetDate(todayKey)
            }
        }

        if (settings.networkStateAutoPause) {
            val netEnv = currentNetEnv()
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
        serviceScope.launch(Dispatchers.IO) {
            runCatching { DeviceTrafficTracker.sampleTodayFast(applicationContext) }
        }

        val wakeLock = try {
            powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
                setReferenceCounted(false)
                acquire(38_000L)
            }
        } catch (_: Throwable) {
            null
        }

        try {
            var result = MultiCarrierRepository.queryFlow(account)
            if (result is QueryResult.Error && !result.authExpired && consecutiveFailCount == 0) {
                delay(1_200L)
                val retryAccount = storage.activeAccount?.takeIf { it.id == account.id } ?: account
                result = MultiCarrierRepository.queryFlow(retryAccount)
            }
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
                        summary = "通余 ${OverlayViewHolder.format1TsMb(result.snapshot.domesticRemainMb)} · 月用 ${OverlayViewHolder.format1TsMb(result.snapshot.totalUsedMb)} · ${result.snapshot.items.size}项",
                        detail = if (settings.cachePackageRawEnabled) result.snapshot.rawSummary else ""
                    )
                    notificationCoordinator.evaluateThresholdAlert(
                        snapshot = result.snapshot,
                        netEnv = currentNetEnv(),
                        consecutiveFailCount = consecutiveFailCount,
                        liveDownBps = liveDownBps,
                        liveUpBps = liveUpBps,
                        serviceStartMillis = serviceStartMillis
                    )
                    notificationCoordinator.evaluateLowQuotaAlert(result.snapshot)
                    notificationCoordinator.evaluateDailyUsageAlert(result.snapshot)
                }

                is QueryResult.Error -> {
                    consecutiveFailCount++
                    if (!result.updatedCookie.isNullOrBlank() || !result.updatedToken.isNullOrBlank()) {
                        storage.updateAccountCookieSilently(
                            account.id,
                            result.updatedCookie.orEmpty(),
                            result.updatedToken
                        )
                    }
                    if (result.authExpired) {
                        consecutiveAuthExpiredCount++
                        if (consecutiveAuthExpiredCount == 1) {
                            notificationCoordinator.dispatchRemoteWebhookAsync(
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
                        KeepAliveCookieInspector.hasMobileKeepAliveMaterial(it)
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
                            notificationCoordinator.dispatchRemoteWebhookAsync(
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

    private fun createAndAttachOverlay() {
        if (overlayRoot != null) return

        val holder = OverlayViewHolder(
            context = this,
            storage = storage,
            onCycleAccount = { cycleToNextAccount() },
            onRefreshClick = { refreshChannel.trySend(Unit) },
            onResetClick = {
                storage.resetBaselineToCurrent()
                notificationCoordinator.resetAlertStateAndDismiss()
                renderOverlay()
                updateNotification(force = true)
            },
            onMiniCollapseClick = { enterMiniCollapsed() }
        )
        val root = holder.root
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
            viewHolder = holder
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
            holder.clearCaches()
            viewHolder = null
            overlayRoot = null
            overlayParams = null
        }
    }

    private fun removeOverlaySafely() {
        activeEdgeAnimator?.cancel()
        activeEdgeAnimator = null
        isDraggingOverlay = false
        viewHolder?.clearCaches()
        viewHolder = null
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

    private fun renderOverlay() {
        val holder = viewHolder ?: return
        val visible = holder.render(
            isExpanded = isExpanded,
            isMiniCollapsed = isMiniCollapsed,
            overlayHiddenByNotification = overlayHiddenByNotification,
            isInteractive = runCatching { powerManager.isInteractive }.getOrDefault(true),
            isRefreshingNow = isRefreshingNow,
            consecutiveFailCount = consecutiveFailCount,
            liveDownBps = liveDownBps,
            liveUpBps = liveUpBps,
            netEnv = currentNetEnv(),
            serviceStartMillis = serviceStartMillis
        )
        if (!visible) {
            isExpanded = false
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

        root.setOnTouchListener { v, event ->
            if (storage.settings.value.touchThrough) return@setOnTouchListener false

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    activeEdgeAnimator?.cancel()
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isDragging = false
                    isDraggingOverlay = false
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (!isDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        isDragging = true
                        isDraggingOverlay = true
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
                    isDraggingOverlay = false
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
                            activeEdgeAnimator?.cancel()
                            activeEdgeAnimator = android.animation.ValueAnimator.ofInt(params.x, targetX).apply {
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
                        v.performClick()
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
                    isDraggingOverlay = false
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

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    private fun cycleToNextAccount() {
        val list = storage.accounts.value
        if (list.size < 2) return
        val activeId = storage.activeAccountId.value
        val curIdx = list.indexOfFirst { it.id == activeId }.let { if (it < 0) 0 else it }
        val next = list[(curIdx + 1) % list.size]
        storage.setActiveAccount(next.id)
        notificationCoordinator.resetAlertStateAndDismiss()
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

        const val ALERT_CHANNEL_ID = "flow_jump_alert_channel"
        const val ALERT_NOTIFICATION_ID = 2002
        private const val WAKE_LOCK_TAG = "IosFlowMonitor::PollingWakeLock"

        fun canRunMonitor(
            context: Context,
            settings: MonitorSettings = FlowStorage.getInstance(context.applicationContext).settings.value
        ): Boolean {
            return !settings.requiresOverlayPermission || Settings.canDrawOverlays(context)
        }

        fun start(context: Context) {
            sendAction(context, ACTION_START)
        }

        fun stop(context: Context) {
            val appCtx = context.applicationContext
            val storage = FlowStorage.getInstance(appCtx)
            storage.setOverlayDesired(false)
            storage.setOverlayRunning(false)
            runCatching {
                appCtx.stopService(Intent(appCtx, FloatWindowService::class.java))
            }
            QuickMonitorTileService.requestSync(appCtx, force = true)
        }

        fun sendAction(context: Context, action: String) {
            if (action == ACTION_STOP) {
                stop(context)
                return
            }
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, FloatWindowService::class.java).apply {
                this.action = action
            }
            runCatching {
                appCtx.startForegroundService(intent)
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
