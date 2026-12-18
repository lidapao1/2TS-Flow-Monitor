package com.iosflow.monitor

import android.app.Application
import android.app.NotificationManager
import android.graphics.BitmapFactory
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.iosflow.monitor.data.FlowCalculator
import com.iosflow.monitor.data.FlowStorage
import com.iosflow.monitor.model.AccountKeepAliveStats
import com.iosflow.monitor.model.BucketCategory
import com.iosflow.monitor.model.CachedLogEntry
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.model.DailyFlowStat
import com.iosflow.monitor.model.FlowDiff
import com.iosflow.monitor.model.FlowHistoryEntry
import com.iosflow.monitor.model.FlowSnapshot
import com.iosflow.monitor.model.MonitorSettings
import com.iosflow.monitor.model.QueryResult
import com.iosflow.monitor.model.SpeedTestRecord
import com.iosflow.monitor.network.HttpClientProvider
import com.iosflow.monitor.network.KeepAliveCookieInspector
import com.iosflow.monitor.network.MobileClient
import com.iosflow.monitor.network.MultiCarrierRepository
import com.iosflow.monitor.network.RedactedLogFormatter
import com.iosflow.monitor.network.UnicomClient
import com.iosflow.monitor.service.FloatWindowService
import com.iosflow.monitor.service.KeepAliveScheduler
import com.iosflow.monitor.service.RootController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.ByteArrayOutputStream

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val storage = FlowStorage.getInstance(appContext)

    val accounts: StateFlow<List<CarrierAccount>> = storage.accounts
    val activeAccountId: StateFlow<String?> = storage.activeAccountId
    val baselineSnapshot: StateFlow<FlowSnapshot?> = storage.baselineSnapshot
    val latestSnapshot: StateFlow<FlowSnapshot?> = storage.latestSnapshot
    val latestByAccount: StateFlow<Map<String, FlowSnapshot>> = storage.latestByAccount
    val baselineByAccount: StateFlow<Map<String, FlowSnapshot>> = storage.baselineByAccount
    val settings: StateFlow<MonitorSettings> = storage.settings
    val diagnosticLog: StateFlow<String> = storage.lastDiagnosticLog
    val isOverlayRunning: StateFlow<Boolean> = storage.isOverlayRunning
    val lastQueryError: StateFlow<String?> = storage.lastQueryError
    val lastErrorByAccount: StateFlow<Map<String, String>> = storage.lastErrorByAccount
    val historyByAccount: StateFlow<Map<String, List<FlowHistoryEntry>>> = storage.historyByAccount
    val dailyStatsByAccount: StateFlow<Map<String, List<DailyFlowStat>>> = storage.dailyStatsByAccount
    val pollCountByAccount: StateFlow<Map<String, Int>> = storage.pollCountByAccount
    val speedHistory: StateFlow<List<SpeedTestRecord>> = storage.speedHistory
    val keepAliveStatsByAccount: StateFlow<Map<String, AccountKeepAliveStats>> = storage.keepAliveStatsByAccount
    val categoryOverrides: StateFlow<Map<String, BucketCategory>> = storage.categoryOverrides
    val requestCacheLogs: StateFlow<List<CachedLogEntry>> = storage.requestCacheLogs
    val errorCacheLogs: StateFlow<List<CachedLogEntry>> = storage.errorCacheLogs
    val themeBgRevision: StateFlow<Int> = storage.themeBgRevision

    val activeAccount: StateFlow<CarrierAccount?> = combine(
        storage.accounts,
        storage.activeAccountId
    ) { list, activeId ->
        if (activeId == null) list.firstOrNull() else list.firstOrNull { it.id == activeId }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), storage.activeAccount)

    val flowDiff: StateFlow<FlowDiff?> = combine(
        storage.baselineSnapshot,
        storage.previousSnapshot,
        storage.latestSnapshot,
        storage.settings
    ) { base, prev, curr, curSettings ->
        FlowCalculator.computeDiff(
            baseline = base,
            previous = prev,
            current = curr,
            unlimitedCountAsFree = curSettings.unlimitedCountAsFree,
            provinceCountAsFree = curSettings.provinceCountAsFree,
            includePublicFreeInDelta = curSettings.includePublicFreeInDelta
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), null)

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    private val _isRefreshingAll = MutableStateFlow(false)
    val isRefreshingAll: StateFlow<Boolean> = _isRefreshingAll.asStateFlow()

    private val _isRootAvailable = MutableStateFlow<Boolean?>(null)
    val isRootAvailable: StateFlow<Boolean?> = _isRootAvailable.asStateFlow()

    private val _hasOverlayPermission = MutableStateFlow(checkOverlayPermission())
    val hasOverlayPermission: StateFlow<Boolean> = _hasOverlayPermission.asStateFlow()

    private val _isBatteryOptIgnored = MutableStateFlow(checkBatteryOptimizationIgnored())
    val isBatteryOptIgnored: StateFlow<Boolean> = _isBatteryOptIgnored.asStateFlow()

    private val _canUseFullScreenIntent = MutableStateFlow(checkCanUseFullScreenIntent())
    val canUseFullScreenIntent: StateFlow<Boolean> = _canUseFullScreenIntent.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private var refreshJob: Job? = null
    private var refreshSeq: Int = 0

    init {
        val overlayOwnsInitialPoll = ensureOverlayAndKeepAliveArmed()
        if (storage.activeAccount != null && !overlayOwnsInitialPoll) {
            refreshActiveAccount()
        }
        viewModelScope.launch {
            delay(2500L)
            val activeId = storage.activeAccountId.value
            storage.accounts.value
                .filter { it.id != activeId && storage.latestByAccount.value[it.id] == null }
                .forEach { secondary ->
                    runCatching {
                        val res = MultiCarrierRepository.queryFlow(secondary)
                        if (res is QueryResult.Success) {
                            storage.recordSnapshot(res.snapshot)
                            storage.setAccountQueryError(secondary.id, null)
                        } else if (res is QueryResult.Error) {
                            if (!res.updatedCookie.isNullOrBlank() || !res.updatedToken.isNullOrBlank()) {
                                storage.updateAccountCookieSilently(
                                    secondary.id,
                                    res.updatedCookie.orEmpty(),
                                    res.updatedToken
                                )
                            }
                        }
                    }
                }
        }
        viewModelScope.launch {
            while (true) {
                delay(3 * 60_000L)
                // When FloatWindowService is running, it already handles active polling and secondary keep-alive
                if (storage.isOverlayRunning.value) continue
                val activeId = storage.activeAccount?.id
                if (!_isRefreshing.value) {
                    storage.activeAccount?.let { acc ->
                        silentKeepAlive(acc)
                    }
                }
                // Keep all non-active China Mobile sessions warm while app is open without overlay
                storage.accounts.value
                    .filter { it.id != activeId && KeepAliveCookieInspector.hasMobileKeepAliveMaterial(it) }
                    .forEach { acc ->
                        runCatching {
                            val outcome = MultiCarrierRepository.withAccountLock(acc.id) {
                                val resolved = MultiCarrierRepository.resolveEffectiveAccount(acc)
                                val res = MobileClient.keepAliveSession(resolved)
                                if (!res.updatedCookie.isNullOrBlank() || !res.updatedToken.isNullOrBlank()) {
                                    MultiCarrierRepository.recordCredentialRotation(
                                        accountId = acc.id,
                                        previousCookie = resolved.cookie,
                                        updatedCookie = res.updatedCookie,
                                        previousToken = resolved.token,
                                        updatedToken = res.updatedToken
                                    )
                                }
                                res
                            }
                            if (!outcome.updatedCookie.isNullOrBlank() || !outcome.updatedToken.isNullOrBlank()) {
                                storage.updateAccountCookieSilently(
                                    acc.id,
                                    outcome.updatedCookie.orEmpty(),
                                    outcome.updatedToken
                                )
                            }
                            if (outcome.alive) {
                                storage.recordBackgroundHeartbeat(acc.id, ssoRenewed = outcome.ssoRenewed)
                                storage.setAccountQueryError(acc.id, null)
                            } else if (outcome.authExpired) {
                                storage.setAccountQueryError(acc.id, "后台会话已过期（${outcome.channelNote}），请点击编辑/重登续期")
                            }
                        }
                    }
            }
        }
    }

    fun refreshIfStale(maxAgeMs: Long = 3 * 60_000L) {
        val acc = storage.activeAccount ?: return
        if (storage.isOverlayRunning.value || _isRefreshing.value) return
        val snap = storage.latestSnapshot.value
        val stale = snap == null ||
            snap.accountId != acc.id ||
            (System.currentTimeMillis() - snap.queryTimeMillis >= maxAgeMs) ||
            !storage.lastQueryError.value.isNullOrBlank()
        if (stale) {
            refreshAccount(acc)
        }
    }

    private suspend fun silentKeepAlive(account: CarrierAccount) {
        try {
            when (val result = MultiCarrierRepository.queryFlow(account)) {
                is QueryResult.Success -> {
                    storage.recordSnapshot(result.snapshot)
                    storage.setAccountQueryError(account.id, null)
                    storage.setDiagnosticLog(
                        "[${account.carrier.displayName}] 后台自动保活成功\n${result.snapshot.rawSummary}"
                    )
                }
                is QueryResult.Error -> {
                    if (!result.updatedCookie.isNullOrBlank() || !result.updatedToken.isNullOrBlank()) {
                        storage.updateAccountCookieSilently(
                            account.id,
                            result.updatedCookie.orEmpty(),
                            result.updatedToken
                        )
                    }
                    if (result.authExpired) {
                        storage.setAccountQueryError(account.id, result.message)
                    }
                    storage.setDiagnosticLog(
                        "[${account.carrier.displayName}] 后台保活: ${result.message}\n${result.rawDiagnostic}"
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    fun refreshPermissions() {
        _hasOverlayPermission.value = checkOverlayPermission()
        _isBatteryOptIgnored.value = checkBatteryOptimizationIgnored()
        _canUseFullScreenIntent.value = checkCanUseFullScreenIntent()
    }

    fun ensureOverlayAndKeepAliveArmed(): Boolean {
        KeepAliveScheduler.ensureScheduled(appContext)
        refreshPermissions()
        if (storage.isOverlayRunning.value) return true
        if (storage.isOverlayDesired() &&
            _hasOverlayPermission.value &&
            storage.activeAccount != null
        ) {
            return runCatching { FloatWindowService.start(appContext) }.isSuccess
        }
        return false
    }

    private fun checkOverlayPermission(): Boolean {
        return Settings.canDrawOverlays(appContext)
    }

    private fun checkBatteryOptimizationIgnored(): Boolean {
        val pm = appContext.getSystemService(PowerManager::class.java)
        return pm?.isIgnoringBatteryOptimizations(appContext.packageName) ?: false
    }

    private fun checkCanUseFullScreenIntent(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val nm = appContext.getSystemService(NotificationManager::class.java)
            nm?.canUseFullScreenIntent() ?: true
        } else {
            true
        }
    }

    fun clearToast() {
        _toastMessage.value = null
    }

    fun selectAccount(id: String) {
        storage.setActiveAccount(id)
        val cached = storage.latestByAccount.value[id]
        val isStale = cached == null || (System.currentTimeMillis() - cached.queryTimeMillis >= 45_000L)
        if (storage.isOverlayRunning.value) {
            if (isStale) {
                FloatWindowService.sendAction(appContext, FloatWindowService.ACTION_REFRESH_NOW)
            }
        } else if (isStale) {
            refreshActiveAccount()
        }
    }

    fun saveAccount(account: CarrierAccount) {
        val isNewOrActive = storage.accounts.value.none { it.id == account.id } ||
            storage.activeAccountId.value == account.id
        storage.saveAccount(account)
        if (isNewOrActive) {
            storage.setActiveAccount(account.id)
        }
        KeepAliveScheduler.ensureScheduled(appContext)
        val safeName = RedactedLogFormatter.redact(account.name.ifBlank { account.carrier.shortName })
        _toastMessage.value = "已保存账号「$safeName」"
    }

    fun deleteAccount(account: CarrierAccount) {
        storage.deleteAccount(account.id)
        if (storage.isOverlayRunning.value) {
            if (storage.accounts.value.isEmpty()) {
                FloatWindowService.stop(appContext)
            } else {
                FloatWindowService.sendAction(appContext, FloatWindowService.ACTION_APPLY_SETTINGS)
            }
        }
        val safeName = RedactedLogFormatter.redact(account.name.ifBlank { account.carrier.shortName })
        _toastMessage.value = "已删除账号「$safeName」"
    }

    fun testAccount(account: CarrierAccount) {
        storage.setActiveAccount(account.id)
        if (storage.isOverlayRunning.value) {
            FloatWindowService.sendAction(appContext, FloatWindowService.ACTION_REFRESH_NOW)
        } else {
            refreshAccount(account)
        }
    }

    fun refreshSingleAccount(account: CarrierAccount) {
        if (storage.activeAccountId.value == account.id && storage.isOverlayRunning.value) {
            FloatWindowService.sendAction(appContext, FloatWindowService.ACTION_REFRESH_NOW)
        } else {
            refreshAccount(account)
        }
    }

    fun keepAliveAccount(account: CarrierAccount) {
        viewModelScope.launch {
            val displayTitle = RedactedLogFormatter.redact(account.name.ifBlank { account.carrier.shortName })
            _toastMessage.value = "正在检测「$displayTitle」长效会话…"
            try {
                if (KeepAliveCookieInspector.hasMobileKeepAliveMaterial(account)) {
                    val outcome = MultiCarrierRepository.withAccountLock(account.id) {
                        val resolved = MultiCarrierRepository.resolveEffectiveAccount(account)
                        val res = MobileClient.keepAliveSession(resolved)
                        if (!res.updatedCookie.isNullOrBlank() || !res.updatedToken.isNullOrBlank()) {
                            MultiCarrierRepository.recordCredentialRotation(
                                accountId = account.id,
                                previousCookie = resolved.cookie,
                                updatedCookie = res.updatedCookie,
                                previousToken = resolved.token,
                                updatedToken = res.updatedToken
                            )
                        }
                        res
                    }
                    if (!outcome.updatedCookie.isNullOrBlank() || !outcome.updatedToken.isNullOrBlank()) {
                        storage.updateAccountCookieSilently(
                            account.id,
                            outcome.updatedCookie.orEmpty(),
                            outcome.updatedToken
                        )
                    }
                    if (outcome.alive) {
                        storage.recordBackgroundHeartbeat(account.id, ssoRenewed = outcome.ssoRenewed)
                        storage.setAccountQueryError(account.id, null)
                        val note = outcome.channelNote.ifBlank { "在线" }
                        _toastMessage.value = "「$displayTitle」长效保活检测通过 ($note)"
                        return@launch
                    }
                }
                when (val result = MultiCarrierRepository.queryFlow(account)) {
                    is QueryResult.Success -> {
                        storage.recordSnapshot(result.snapshot)
                        storage.setAccountQueryError(account.id, null)
                        _toastMessage.value = "「$displayTitle」长效保活检测通过"
                    }
                    is QueryResult.Error -> {
                        if (!result.updatedCookie.isNullOrBlank() || !result.updatedToken.isNullOrBlank()) {
                            storage.updateAccountCookieSilently(
                                account.id,
                                result.updatedCookie.orEmpty(),
                                result.updatedToken
                            )
                        }
                        storage.setAccountQueryError(account.id, result.message)
                        _toastMessage.value = "保活检测失败：${RedactedLogFormatter.redact(result.message)}"
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _toastMessage.value = "保活异常：${RedactedLogFormatter.redact(e.message ?: e.javaClass.simpleName)}"
            }
        }
    }

    fun refreshActiveAccount() {
        val acc = storage.activeAccount
        if (acc == null) {
            storage.setLastQueryError("请先添加运营商账号")
            return
        }
        refreshAccount(acc)
    }

    fun refreshAllAccounts() {
        if (_isRefreshingAll.value) return
        val list = storage.accounts.value
        if (list.isEmpty()) {
            _toastMessage.value = "请先添加运营商账号"
            return
        }
        viewModelScope.launch {
            _isRefreshingAll.value = true
            var okCount = 0
            try {
                for (acc in list) {
                    MultiCarrierRepository.markForceFreshAssets(acc.id)
                    runCatching {
                        when (val res = MultiCarrierRepository.queryFlow(acc)) {
                            is QueryResult.Success -> {
                                storage.recordSnapshot(res.snapshot)
                                storage.setAccountQueryError(acc.id, null)
                                storage.appendRequestCacheLog(
                                    carrierName = res.snapshot.carrier.shortName,
                                    accountLabel = acc.name.ifBlank { acc.carrier.shortName },
                                    summary = "全量刷新成功 (${res.snapshot.items.size}项)",
                                    detail = if (storage.settings.value.cachePackageRawEnabled) res.snapshot.rawSummary else ""
                                )
                                okCount++
                            }
                            is QueryResult.Error -> {
                                if (!res.updatedCookie.isNullOrBlank() || !res.updatedToken.isNullOrBlank()) {
                                    storage.updateAccountCookieSilently(
                                        acc.id,
                                        res.updatedCookie.orEmpty(),
                                        res.updatedToken
                                    )
                                }
                                storage.setAccountQueryError(acc.id, res.message)
                                storage.appendErrorCacheLog(
                                    carrierName = acc.carrier.shortName,
                                    accountLabel = acc.name.ifBlank { acc.carrier.shortName },
                                    summary = res.message,
                                    detail = res.rawDiagnostic
                                )
                            }
                        }
                    }
                }
                com.iosflow.monitor.widget.FlowAppWidgetProvider.updateAll(appContext)
                com.iosflow.monitor.service.QuickMonitorTileService.requestSync(appContext)
                _toastMessage.value = "已刷新全部账号（$okCount/${list.size} 成功）"
            } finally {
                _isRefreshingAll.value = false
            }
        }
    }

    private fun refreshAccount(account: CarrierAccount) {
        val mySeq = ++refreshSeq
        refreshJob?.cancel()
        MultiCarrierRepository.markForceFreshAssets(account.id)
        refreshJob = viewModelScope.launch {
            _isRefreshing.value = true
            storage.setAccountQueryError(account.id, null)
            try {
                when (val result = MultiCarrierRepository.queryFlow(account)) {
                    is QueryResult.Success -> {
                        storage.recordSnapshot(result.snapshot)
                        storage.setAccountQueryError(account.id, null)
                        val logText = "[${account.carrier.displayName}] 查询成功\n${result.snapshot.rawSummary}"
                        storage.setDiagnosticLog(logText)
                        storage.appendRequestCacheLog(
                            carrierName = result.snapshot.carrier.shortName,
                            accountLabel = account.name.ifBlank { account.carrier.shortName },
                            summary = "手动刷新成功 · ${result.snapshot.items.size}项",
                            detail = if (storage.settings.value.cachePackageRawEnabled) result.snapshot.rawSummary else ""
                        )
                    }
                    is QueryResult.Error -> {
                        if (!result.updatedCookie.isNullOrBlank() || !result.updatedToken.isNullOrBlank()) {
                            storage.updateAccountCookieSilently(
                                account.id,
                                result.updatedCookie.orEmpty(),
                                result.updatedToken
                            )
                        }
                        storage.setAccountQueryError(account.id, result.message)
                        storage.setDiagnosticLog(
                            "[${account.carrier.displayName}] 查询失败: ${result.message}\n${result.rawDiagnostic}"
                        )
                        storage.appendErrorCacheLog(
                            carrierName = account.carrier.shortName,
                            accountLabel = account.name.ifBlank { account.carrier.shortName },
                            summary = result.message,
                            detail = result.rawDiagnostic
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = "查询异常：${e.message ?: e.javaClass.simpleName}"
                storage.setAccountQueryError(account.id, msg)
                storage.setDiagnosticLog(msg)
                storage.appendErrorCacheLog(
                    carrierName = account.carrier.shortName,
                    accountLabel = account.name.ifBlank { account.carrier.shortName },
                    summary = msg
                )
            } finally {
                if (refreshSeq == mySeq) {
                    _isRefreshing.value = false
                }
            }
        }
    }

    fun resetBaseline() {
        storage.resetBaselineToCurrent()
        if (storage.isOverlayRunning.value) {
            FloatWindowService.sendAction(appContext, FloatWindowService.ACTION_RESET_BASELINE)
        }
        _toastMessage.value = "已重置跳值基准"
    }

    fun clearActiveAccountHistory() {
        val accId = storage.activeAccount?.id ?: return
        storage.clearHistory(accId)
        _toastMessage.value = "已清空该账号历史记录"
    }

    fun clearActiveAccountDailyStats() {
        val accId = storage.activeAccount?.id ?: return
        storage.clearDailyStats(accId)
        _toastMessage.value = "已清空该账号每日账单趋势"
    }

    fun testWebhookPush(rawUrl: String) {
        viewModelScope.launch {
            val res = com.iosflow.monitor.network.WebhookNotifier.sendAlert(
                rawUrl = rawUrl,
                title = "2TS 测试推送",
                body = "来自 2TS 流量监控（v${com.iosflow.monitor.BuildConfig.VERSION_NAME}）的远程告警通道连通性测试。"
            )
            _toastMessage.value = res.fold(
                onSuccess = { msg -> "测试推送成功：$msg" },
                onFailure = { err -> "推送失败：${RedactedLogFormatter.redact(err.message ?: "网络异常")}" }
            )
        }
    }

    fun recordSpeedTest(record: SpeedTestRecord) {
        storage.recordSpeedTest(record)
    }

    fun clearSpeedHistory() {
        storage.clearSpeedHistory()
        _toastMessage.value = "已清空测速历史记录"
    }

    fun exportBackupClipboard(includeSecrets: Boolean = true): String {
        return storage.exportBackupPayload(includeSecrets)
    }

    fun exportBackupPrettyJson(includeSecrets: Boolean = true): String {
        return storage.exportBackupPrettyJson(includeSecrets)
    }

    fun importBackup(raw: String): Result<Int> {
        val res = storage.importBackupPayload(raw)
        res.onSuccess { count ->
            _toastMessage.value = if (count > 0) {
                "已导入 $count 个账号与监控配置"
            } else {
                "已恢复悬浮窗与监控设置（本机账号保持不变）"
            }
            if (storage.activeAccount != null) {
                refreshIfStale(maxAgeMs = 15_000L)
            }
        }.onFailure { err ->
            _toastMessage.value = "恢复失败：${RedactedLogFormatter.redact(err.message ?: "格式无效")}"
        }
        return res
    }

    fun toggleOverlay(onNeedPermission: () -> Unit) {
        refreshPermissions()
        if (storage.isOverlayRunning.value) {
            FloatWindowService.stop(appContext)
            return
        }
        if (!_hasOverlayPermission.value) {
            onNeedPermission()
            return
        }
        if (storage.activeAccount == null) {
            _toastMessage.value = "请先添加并选择一个运营商账号"
            return
        }
        FloatWindowService.start(appContext)
    }

    fun updateSettings(transform: (MonitorSettings) -> MonitorSettings) {
        storage.updateSettings(transform)
    }

    fun resetOverlayPosition() {
        updateSettings { it.copy(floatX = 40, floatY = 220) }
        if (storage.isOverlayRunning.value) {
            FloatWindowService.sendAction(appContext, FloatWindowService.ACTION_APPLY_SETTINGS)
        }
        _toastMessage.value = "已重置悬浮窗位置"
    }

    fun setPackageCategoryOverride(rawTitle: String, category: BucketCategory?) {
        val accId = storage.activeAccountId.value ?: storage.activeAccount?.id ?: return
        storage.setPackageCategoryOverride(accId, rawTitle, category)
        if (storage.isOverlayRunning.value) {
            FloatWindowService.sendAction(appContext, FloatWindowService.ACTION_APPLY_SETTINGS)
        }
    }

    fun updateAccountCookieSilently(accountId: String, newCookie: String, newToken: String? = null) {
        storage.updateAccountCookieSilently(accountId, newCookie, newToken)
    }

    fun testRoot() {
        viewModelScope.launch {
            val ok = RootController.checkRoot()
            _isRootAvailable.value = ok
            _toastMessage.value = if (ok) "Root 权限可用" else "未检测到 Root 授权"
        }
    }

    fun clearAllDiagnosticCaches() {
        storage.clearAllDiagnosticCaches()
        _toastMessage.value = "已清空全部缓存与诊断日志"
    }

    fun clearCustomWallpaper() {
        storage.clearCustomWallpaper()
        _toastMessage.value = "已清除自定义主题壁纸"
    }

    fun deleteGalleryImage(fileName: String) {
        storage.deleteGalleryImage(fileName)
        _toastMessage.value = "已从图库移除图片"
    }

    fun rotateRandomGalleryWallpaper(silent: Boolean = false) {
        val picked = storage.pickRandomGalleryImage()
        if (picked != null) {
            if (!silent) {
                _toastMessage.value = "已随机切换图库壁纸"
            }
        } else if (!silent) {
            _toastMessage.value = "图库暂无图片，请先从相册或链接添加"
        }
    }

    fun clearCustomSticker() {
        storage.clearCustomSticker()
        _toastMessage.value = "已恢复主题默认挂件"
    }

    fun importGalleryImageFromUrl(rawUrl: String) {
        val url = rawUrl.trim()
        if (!url.startsWith("http://", ignoreCase = true) &&
            !url.startsWith("https://", ignoreCase = true)
        ) {
            _toastMessage.value = "请输入以 http:// 或 https:// 开头的图片链接"
            return
        }
        viewModelScope.launch {
            _toastMessage.value = "正在下载并导入图片…"
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val req = Request.Builder()
                        .url(url)
                        .header(
                            "User-Agent",
                            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36"
                        )
                        .get()
                        .build()
                    val bytes = HttpClientProvider.client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            throw IllegalStateException("下载失败 HTTP ${resp.code}")
                        }
                        val body = resp.body ?: throw IllegalStateException("响应为空")
                        val declared = body.contentLength()
                        val maxBytes = 10L * 1024L * 1024L
                        if (declared > maxBytes) {
                            throw IllegalArgumentException("图片超过 10MB 限制")
                        }
                        val out = ByteArrayOutputStream()
                        body.byteStream().use { input ->
                            val buf = ByteArray(16 * 1024)
                            var total = 0L
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                total += read
                                if (total > maxBytes) {
                                    throw IllegalArgumentException("图片超过 10MB 限制")
                                }
                                out.write(buf, 0, read)
                            }
                        }
                        out.toByteArray()
                    }
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                        throw IllegalArgumentException("链接内容不是有效图片格式")
                    }
                    val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
                    var sample = 1
                    while (maxDim / (sample * 2) >= 1440) {
                        sample *= 2
                    }
                    val opts = BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
                    }
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
                        ?: throw IllegalStateException("无法解码该图片")
                    val saved = try {
                        storage.importBitmapToGallery(bmp)
                    } finally {
                        if (!bmp.isRecycled) bmp.recycle()
                    }
                    storage.updateSettings { cur ->
                        cur.copy(
                            customAppBgEnabled = true,
                            activeBgSource = "gallery:${saved.name}"
                        )
                    }
                    saved.name
                }
            }
            result.onSuccess { name ->
                if (storage.isOverlayRunning.value) {
                    FloatWindowService.sendAction(appContext, FloatWindowService.ACTION_APPLY_SETTINGS)
                }
                _toastMessage.value = "已添加到我的图库：$name"
            }.onFailure { err ->
                _toastMessage.value = RedactedLogFormatter.redact("导入失败：${err.message ?: "网络异常"}")
            }
        }
    }

    fun runManualDailySignIn() {
        val target = storage.activeAccount?.takeIf { it.carrier == Carrier.UNICOM }
            ?: storage.accounts.value.firstOrNull { it.carrier == Carrier.UNICOM }
        if (target == null) {
            _toastMessage.value = "请先添加一个中国联通账号后再执行签到"
            return
        }
        viewModelScope.launch {
            _toastMessage.value = "正在执行联通每日签到…"
            val label = target.name.ifBlank { target.carrier.shortName }
            UnicomClient.performDailySignIn(target).onSuccess { (msg, creds) ->
                val (newCookie, newToken) = creds
                if (!newCookie.isNullOrBlank() || !newToken.isNullOrBlank()) {
                    storage.updateAccountCookieSilently(target.id, newCookie.orEmpty(), newToken)
                }
                val todayKey = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
                    .format(java.util.Date())
                storage.markSignedInOnDate(target.id, todayKey)
                storage.appendRequestCacheLog("联通签到", label, msg)
                _toastMessage.value = msg
            }.onFailure { err ->
                val msg = RedactedLogFormatter.redact(err.message ?: "联通签到失败")
                storage.appendErrorCacheLog("联通签到", label, msg)
                _toastMessage.value = msg
            }
        }
    }
}
