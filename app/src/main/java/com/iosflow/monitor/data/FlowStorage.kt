package com.iosflow.monitor.data

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import com.iosflow.monitor.model.AccountKeepAliveStats
import com.iosflow.monitor.model.BucketCategory
import com.iosflow.monitor.model.CachedLogEntry
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.model.DailyFlowStat
import com.iosflow.monitor.model.FlowHistoryEntry
import com.iosflow.monitor.model.FlowSnapshot
import com.iosflow.monitor.model.MonitorSettings
import com.iosflow.monitor.model.SharedCardUsage
import com.iosflow.monitor.model.SpeedTestRecord
import com.iosflow.monitor.model.SubPackageItem
import com.iosflow.monitor.network.HttpClientProvider
import com.iosflow.monitor.network.MultiCarrierRepository
import com.iosflow.monitor.service.QuickMonitorTileService
import com.iosflow.monitor.ui.theme.ThemePackCatalog
import com.iosflow.monitor.widget.FlowAppWidgetProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

class FlowStorage private constructor(context: Context) {

    private val appContext: Context = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val lock = Any()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val pendingPrefMutations = linkedMapOf<String, Any?>()
    private val flushScheduled = AtomicBoolean(false)
    @Volatile
    private var overlayDesiredCache = false

    private fun stagePrefString(key: String, value: String?) {
        synchronized(lock) {
            pendingPrefMutations[key] = value
        }
        schedulePrefFlush()
    }

    private fun stagePrefBoolean(key: String, value: Boolean) {
        synchronized(lock) {
            pendingPrefMutations[key] = value
        }
        schedulePrefFlush()
    }

    private fun stagePrefRemovals(vararg keys: String) {
        synchronized(lock) {
            for (k in keys) pendingPrefMutations[k] = null
        }
        schedulePrefFlush()
    }

    private fun schedulePrefFlush() {
        if (flushScheduled.compareAndSet(false, true)) {
            ioScope.launch {
                delay(35L)
                flushPendingPrefsNow()
            }
        }
    }

    internal fun flushPendingPrefsNow() {
        flushScheduled.set(false)
        val batch: Map<String, Any?> = synchronized(lock) {
            if (pendingPrefMutations.isEmpty()) return
            LinkedHashMap(pendingPrefMutations).also { pendingPrefMutations.clear() }
        }
        val editor = prefs.edit()
        for ((k, v) in batch) {
            when (v) {
                null -> editor.remove(k)
                is String -> editor.putString(k, v)
                is Boolean -> editor.putBoolean(k, v)
            }
        }
        editor.apply()
        val hasMore = synchronized(lock) { pendingPrefMutations.isNotEmpty() }
        if (hasMore) {
            schedulePrefFlush()
        }
    }

    private val _accounts = MutableStateFlow<List<CarrierAccount>>(emptyList())
    val accounts: StateFlow<List<CarrierAccount>> = _accounts.asStateFlow()

    private val _activeAccountId = MutableStateFlow<String?>(null)
    val activeAccountId: StateFlow<String?> = _activeAccountId.asStateFlow()

    val activeAccount: CarrierAccount?
        get() {
            val id = _activeAccountId.value ?: return null
            return _accounts.value.firstOrNull { it.id == id }
        }

    private val _baselineSnapshot = MutableStateFlow<FlowSnapshot?>(null)
    val baselineSnapshot: StateFlow<FlowSnapshot?> = _baselineSnapshot.asStateFlow()

    private val _previousSnapshot = MutableStateFlow<FlowSnapshot?>(null)
    val previousSnapshot: StateFlow<FlowSnapshot?> = _previousSnapshot.asStateFlow()

    private val _latestSnapshot = MutableStateFlow<FlowSnapshot?>(null)
    val latestSnapshot: StateFlow<FlowSnapshot?> = _latestSnapshot.asStateFlow()

    private val _baselineByAccount = MutableStateFlow<Map<String, FlowSnapshot>>(emptyMap())
    val baselineByAccount: StateFlow<Map<String, FlowSnapshot>> = _baselineByAccount.asStateFlow()

    private val _previousByAccount = MutableStateFlow<Map<String, FlowSnapshot>>(emptyMap())

    private val _latestByAccount = MutableStateFlow<Map<String, FlowSnapshot>>(emptyMap())
    val latestByAccount: StateFlow<Map<String, FlowSnapshot>> = _latestByAccount.asStateFlow()

    private val _settings = MutableStateFlow(MonitorSettings())
    val settings: StateFlow<MonitorSettings> = _settings.asStateFlow()

    private val _lastDiagnosticLog = MutableStateFlow("")
    val lastDiagnosticLog: StateFlow<String> = _lastDiagnosticLog.asStateFlow()

    private val _isOverlayRunning = MutableStateFlow(false)
    val isOverlayRunning: StateFlow<Boolean> = _isOverlayRunning.asStateFlow()

    private val _lastQueryError = MutableStateFlow<String?>(null)
    val lastQueryError: StateFlow<String?> = _lastQueryError.asStateFlow()

    private val _lastErrorByAccount = MutableStateFlow<Map<String, String>>(emptyMap())
    val lastErrorByAccount: StateFlow<Map<String, String>> = _lastErrorByAccount.asStateFlow()

    private val _historyByAccount = MutableStateFlow<Map<String, List<FlowHistoryEntry>>>(emptyMap())
    val historyByAccount: StateFlow<Map<String, List<FlowHistoryEntry>>> = _historyByAccount.asStateFlow()

    private val _dailyStatsByAccount = MutableStateFlow<Map<String, List<DailyFlowStat>>>(emptyMap())
    val dailyStatsByAccount: StateFlow<Map<String, List<DailyFlowStat>>> = _dailyStatsByAccount.asStateFlow()

    private val _pollCountByAccount = MutableStateFlow<Map<String, Int>>(emptyMap())
    val pollCountByAccount: StateFlow<Map<String, Int>> = _pollCountByAccount.asStateFlow()

    private val _speedHistory = MutableStateFlow<List<SpeedTestRecord>>(emptyList())
    val speedHistory: StateFlow<List<SpeedTestRecord>> = _speedHistory.asStateFlow()

    private val _keepAliveStatsByAccount = MutableStateFlow<Map<String, AccountKeepAliveStats>>(emptyMap())
    val keepAliveStatsByAccount: StateFlow<Map<String, AccountKeepAliveStats>> = _keepAliveStatsByAccount.asStateFlow()

    private val _categoryOverrides = MutableStateFlow<Map<String, BucketCategory>>(emptyMap())
    val categoryOverrides: StateFlow<Map<String, BucketCategory>> = _categoryOverrides.asStateFlow()

    private val _requestCacheLogs = MutableStateFlow<List<CachedLogEntry>>(emptyList())
    val requestCacheLogs: StateFlow<List<CachedLogEntry>> = _requestCacheLogs.asStateFlow()

    private val _errorCacheLogs = MutableStateFlow<List<CachedLogEntry>>(emptyList())
    val errorCacheLogs: StateFlow<List<CachedLogEntry>> = _errorCacheLogs.asStateFlow()

    private val _themeBgRevision = MutableStateFlow(0)
    val themeBgRevision: StateFlow<Int> = _themeBgRevision.asStateFlow()

    init {
        com.iosflow.monitor.network.MobileSilentReauthHelper.init(context.applicationContext)
        loadFromPrefs()
    }

    private fun applyRuntimeSettingsPolicies(s: MonitorSettings) {
        HttpClientProvider.updateTlsPolicy(
            ignoreSsl = s.ignoreSslCertEnabled,
            ignoreHostname = s.ignoreHostnameVerifierEnabled
        )
        MultiCarrierRepository.updateAssetPolicyConfig(
            queryBalance = s.queryBalanceEnabled,
            limitBalance = s.balanceQueryLimitEnabled,
            queryPoints = s.queryPointsEnabled,
            limitPoints = s.pointsQueryLimitEnabled
        )
    }

    fun customWallpaperFile(): File = File(appContext.filesDir, "custom_theme_bg.jpg")

    fun hasCustomWallpaper(): Boolean = customWallpaperFile().let { it.exists() && it.length() > 0L }

    fun notifyCustomWallpaperChanged() {
        _themeBgRevision.value = _themeBgRevision.value + 1
    }

    fun clearCustomWallpaper() {
        runCatching { customWallpaperFile().delete() }
        updateSettings { it.copy(customAppBgEnabled = false, activeBgSource = "") }
        notifyCustomWallpaperChanged()
    }

    fun themeGalleryDir(): File {
        val dir = File(appContext.filesDir, "theme_gallery")
        if (!dir.exists()) {
            dir.mkdirs()
        }
        val legacy = customWallpaperFile()
        if (legacy.exists() && legacy.length() > 0L) {
            val migrated = File(dir, "img_legacy.jpg")
            if (!migrated.exists() && dir.listFiles().isNullOrEmpty()) {
                runCatching { legacy.copyTo(migrated, overwrite = true) }
            }
        }
        return dir
    }

    fun listGalleryImages(): List<File> {
        val dir = themeGalleryDir()
        val files = dir.listFiles() ?: return emptyList()
        return files.filter { file ->
            file.isFile && file.length() > 0L &&
                file.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp")
        }.sortedByDescending { it.lastModified() }
    }

    fun importBitmapToGallery(bitmap: Bitmap): File {
        val dir = themeGalleryDir()
        val fileName = "img_${System.currentTimeMillis()}_${(100..999).random()}.jpg"
        val outFile = File(dir, fileName)
        var targetBmp = bitmap
        val maxSide = maxOf(bitmap.width, bitmap.height)
        if (maxSide > 1440) {
            val ratio = 1440f / maxSide.toFloat()
            val nw = (bitmap.width * ratio).toInt().coerceAtLeast(1)
            val nh = (bitmap.height * ratio).toInt().coerceAtLeast(1)
            targetBmp = Bitmap.createScaledBitmap(bitmap, nw, nh, true)
        }
        try {
            outFile.outputStream().use { out ->
                targetBmp.compress(Bitmap.CompressFormat.JPEG, 88, out)
            }
        } finally {
            if (targetBmp !== bitmap) {
                targetBmp.recycle()
            }
        }
        val activeName = _settings.value.activeBgSource.removePrefix("gallery:")
        val all = listGalleryImages()
        if (all.size > 24) {
            all.drop(24).forEach { old ->
                if (old.name != fileName && old.name != activeName) {
                    runCatching { old.delete() }
                }
            }
        }
        notifyCustomWallpaperChanged()
        return outFile
    }

    fun deleteGalleryImage(fileName: String) {
        val cleanName = File(fileName).name
        val target = File(themeGalleryDir(), cleanName)
        runCatching { if (target.exists()) target.delete() }
        val remaining = listGalleryImages()
        val current = _settings.value
        if (current.activeBgSource == "gallery:$cleanName") {
            val pack = ThemePackCatalog.findById(current.themePackId)
            val nextSource = when {
                remaining.isNotEmpty() -> "gallery:${remaining.first().name}"
                pack.assetPath != null -> "asset:${pack.assetPath}"
                else -> ""
            }
            val nextEnabled = nextSource.isNotEmpty() && current.customAppBgEnabled
            updateSettings {
                it.copy(
                    activeBgSource = nextSource,
                    customAppBgEnabled = nextEnabled
                )
            }
        }
        notifyCustomWallpaperChanged()
    }

    fun pickRandomGalleryImage(): String? {
        val list = listGalleryImages()
        if (list.isEmpty()) return null
        val currentName = _settings.value.activeBgSource.removePrefix("gallery:")
        val candidates = if (list.size >= 2) {
            list.filter { it.name != currentName }.ifEmpty { list }
        } else {
            list
        }
        val picked = candidates.random()
        updateSettings {
            it.copy(
                customAppBgEnabled = true,
                activeBgSource = "gallery:${picked.name}"
            )
        }
        notifyCustomWallpaperChanged()
        return picked.name
    }

    fun customStickerFile(): File = File(appContext.filesDir, "custom_sticker.png")

    fun hasCustomSticker(): Boolean = customStickerFile().let { it.exists() && it.length() > 0L }

    fun saveCustomStickerBitmap(bitmap: Bitmap) {
        val maxSide = maxOf(bitmap.width, bitmap.height)
        val scaled = if (maxSide > 320) {
            val ratio = 320f / maxSide.toFloat()
            val nw = (bitmap.width * ratio).toInt().coerceAtLeast(1)
            val nh = (bitmap.height * ratio).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(bitmap, nw, nh, true)
        } else {
            bitmap
        }
        val finalBmp = if (scaled.config != Bitmap.Config.ARGB_8888) {
            scaled.copy(Bitmap.Config.ARGB_8888, false).also {
                if (scaled !== bitmap) scaled.recycle()
            }
        } else {
            scaled
        }
        try {
            customStickerFile().outputStream().use { out ->
                finalBmp.compress(Bitmap.CompressFormat.PNG, 95, out)
            }
        } finally {
            if (finalBmp !== bitmap) {
                finalBmp.recycle()
            }
        }
        updateSettings { it.copy(mascotStickerEnabled = true, customStickerUsed = true) }
        notifyCustomWallpaperChanged()
    }

    fun clearCustomSticker() {
        runCatching { customStickerFile().delete() }
        updateSettings { it.copy(customStickerUsed = false) }
        notifyCustomWallpaperChanged()
    }

    fun appendRequestCacheLog(
        carrierName: String,
        accountLabel: String,
        summary: String,
        detail: String = ""
    ) {
        if (!_settings.value.cacheRequestLogEnabled) return
        val entry = CachedLogEntry(
            timestampMillis = System.currentTimeMillis(),
            carrierName = carrierName.trim().ifBlank { "流量" },
            accountLabel = accountLabel.trim(),
            summary = summary.trim().take(240),
            detail = detail.trim().take(1200),
            isError = false
        )
        synchronized(lock) {
            val next = (listOf(entry) + _requestCacheLogs.value).take(MAX_CACHE_LOG_ENTRIES)
            _requestCacheLogs.value = next
            persistCacheLogs(KEY_REQUEST_CACHE_LOGS, next)
        }
    }

    fun appendErrorCacheLog(
        carrierName: String,
        accountLabel: String,
        summary: String,
        detail: String = ""
    ) {
        if (!_settings.value.cacheErrorLogEnabled) return
        val entry = CachedLogEntry(
            timestampMillis = System.currentTimeMillis(),
            carrierName = carrierName.trim().ifBlank { "流量" },
            accountLabel = accountLabel.trim(),
            summary = summary.trim().take(240),
            detail = detail.trim().take(1600),
            isError = true
        )
        synchronized(lock) {
            val next = (listOf(entry) + _errorCacheLogs.value).take(MAX_CACHE_LOG_ENTRIES)
            _errorCacheLogs.value = next
            persistCacheLogs(KEY_ERROR_CACHE_LOGS, next)
        }
    }

    fun clearAllDiagnosticCaches() {
        synchronized(lock) {
            _requestCacheLogs.value = emptyList()
            _errorCacheLogs.value = emptyList()
            _lastDiagnosticLog.value = ""
            stagePrefRemovals(KEY_REQUEST_CACHE_LOGS, KEY_ERROR_CACHE_LOGS, KEY_DIAGNOSTIC_LOG)
        }
    }

    private var cachedDailySignMap: MutableMap<String, String> = mutableMapOf()
    private var lastAutoResetDateCache: String = ""

    fun hasSignedInOnDate(accountId: String, dateKey: String): Boolean {
        if (accountId.isBlank() || dateKey.isBlank()) return false
        synchronized(lock) {
            return cachedDailySignMap[accountId] == dateKey
        }
    }

    fun markSignedInOnDate(accountId: String, dateKey: String) {
        if (accountId.isBlank() || dateKey.isBlank()) return
        synchronized(lock) {
            cachedDailySignMap[accountId] = dateKey
            val root = JSONObject()
            cachedDailySignMap.forEach { (k, v) -> root.put(k, v) }
            stagePrefString(KEY_DAILY_SIGN_DATE_MAP, root.toString())
        }
    }

    fun clearDailySignMarks() {
        synchronized(lock) {
            cachedDailySignMap.clear()
            stagePrefRemovals(KEY_DAILY_SIGN_DATE_MAP)
        }
    }

    fun getLastAutoResetDate(): String {
        synchronized(lock) {
            return lastAutoResetDateCache
        }
    }

    fun setLastAutoResetDate(dateKey: String) {
        synchronized(lock) {
            if (lastAutoResetDateCache != dateKey) {
                lastAutoResetDateCache = dateKey
                stagePrefString(KEY_LAST_AUTO_RESET_DATE, dateKey)
            }
        }
    }

    private fun syncExternalSurfaces() {
        FlowAppWidgetProvider.updateAll(appContext)
        QuickMonitorTileService.requestSync(appContext)
    }

    fun updateAccountCookieSilently(
        accountId: String,
        newCookie: String,
        newToken: String? = null
    ) {
        val cleanCookie = newCookie.trim()
        val cleanToken = newToken?.trim().orEmpty()
        if (cleanCookie.isEmpty() && cleanToken.isEmpty()) return
        synchronized(lock) {
            val current = _accounts.value.toMutableList()
            val idx = current.indexOfFirst { it.id == accountId }
            if (idx >= 0) {
                val existing = current[idx]
                val rotated = applyRotatedCredentialsToAccount(existing, cleanCookie, cleanToken)
                if (rotated != existing) {
                    current[idx] = rotated
                    _accounts.value = current
                    persistAccounts(current)
                    com.iosflow.monitor.network.MultiCarrierRepository.recordCredentialRotation(
                        accountId = existing.id,
                        previousCookie = existing.cookie,
                        updatedCookie = rotated.cookie.takeIf { cleanCookie.isNotEmpty() },
                        previousToken = existing.token,
                        updatedToken = rotated.token.takeIf { cleanToken.isNotEmpty() }
                    )
                }
            }
        }
    }

    fun saveAccount(account: CarrierAccount) {
        synchronized(lock) {
            val current = _accounts.value.toMutableList()
            val index = current.indexOfFirst { it.id == account.id }
            val oldPhone = if (index >= 0) current[index].phone else ""
            if (index >= 0) {
                val mergedExtra = if (current[index].carrier == account.carrier) {
                    mergePreservedCredentialsJson(current[index].extraJson, account.extraJson)
                } else {
                    account.extraJson
                }
                current[index] = account.copy(extraJson = mergedExtra)
            } else {
                current.add(account)
            }
            _accounts.value = current
            persistAccounts(current)

            if (_activeAccountId.value == null || current.none { it.id == _activeAccountId.value }) {
                _activeAccountId.value = account.id
                stagePrefString(KEY_ACTIVE_ACCOUNT_ID, account.id)
            }
            if (_lastErrorByAccount.value.containsKey(account.id)) {
                val nextErr = _lastErrorByAccount.value.toMutableMap().apply { remove(account.id) }
                _lastErrorByAccount.value = nextErr
                persistLastErrors(nextErr)
            }
            if (_activeAccountId.value == account.id) {
                _lastQueryError.value = null
            }
            if (oldPhone.isNotBlank() && oldPhone != account.phone) {
                MultiCarrierRepository.invalidateAccount(account.id, oldPhone)
            }
            MultiCarrierRepository.invalidateAccount(account.id, account.phone)
        }
        runCatching { com.iosflow.monitor.service.KeepAliveScheduler.ensureScheduled(appContext, storageOverride = this) }
    }

    fun deleteAccount(id: String) {
        synchronized(lock) {
            val oldPhone = _accounts.value.firstOrNull { it.id == id }?.phone.orEmpty()
            MultiCarrierRepository.invalidateAccount(id, oldPhone)
            val updated = _accounts.value.filterNot { it.id == id }
            _accounts.value = updated
            persistAccounts(updated)

            if (_activeAccountId.value == id) {
                val nextId = updated.firstOrNull()?.id
                _activeAccountId.value = nextId
                stagePrefString(KEY_ACTIVE_ACCOUNT_ID, nextId)
                _lastQueryError.value = null
            }
            val nextBaseMap = _baselineByAccount.value.toMutableMap().apply { remove(id) }
            val nextPrevMap = _previousByAccount.value.toMutableMap().apply { remove(id) }
            val nextLatestMap = _latestByAccount.value.toMutableMap().apply { remove(id) }
            _baselineByAccount.value = nextBaseMap
            _previousByAccount.value = nextPrevMap
            _latestByAccount.value = nextLatestMap
            persistSnapshotsByAccount(nextBaseMap, nextPrevMap, nextLatestMap)

            val resolvedActive = _activeAccountId.value
            if (resolvedActive != null) {
                syncActiveSnapshotsFromMapsLocked(resolvedActive)
            } else {
                clearSnapshotsLocked()
            }
            val nextHistory = _historyByAccount.value.toMutableMap().apply { remove(id) }
            val nextDaily = _dailyStatsByAccount.value.toMutableMap().apply { remove(id) }
            val nextCounts = _pollCountByAccount.value.toMutableMap().apply { remove(id) }
            val nextKeepAlive = _keepAliveStatsByAccount.value.toMutableMap().apply { remove(id) }
            val nextErrors = _lastErrorByAccount.value.toMutableMap().apply { remove(id) }
            val nextOverrides = _categoryOverrides.value.filterKeys { !it.startsWith("${id}::") }
            if (nextOverrides.size != _categoryOverrides.value.size) {
                _categoryOverrides.value = nextOverrides
                persistCategoryOverrides(nextOverrides)
            }
            if (cachedDailySignMap.remove(id) != null) {
                val signRoot = JSONObject()
                cachedDailySignMap.forEach { (k, v) -> signRoot.put(k, v) }
                stagePrefString(KEY_DAILY_SIGN_DATE_MAP, signRoot.toString())
            }
            _historyByAccount.value = nextHistory
            _dailyStatsByAccount.value = nextDaily
            _pollCountByAccount.value = nextCounts
            _keepAliveStatsByAccount.value = nextKeepAlive
            _lastErrorByAccount.value = nextErrors
            persistHistoryAndCounts(nextHistory, nextCounts)
            persistDailyStats(nextDaily)
            persistKeepAliveStats(nextKeepAlive)
            persistLastErrors(nextErrors)
        }
        runCatching { com.iosflow.monitor.service.KeepAliveScheduler.ensureScheduled(appContext, storageOverride = this) }
        syncExternalSurfaces()
    }

    fun historyFor(accountId: String?): List<FlowHistoryEntry> {
        if (accountId.isNullOrBlank()) return emptyList()
        return _historyByAccount.value[accountId].orEmpty()
    }

    fun pollCountFor(accountId: String?): Int {
        if (accountId.isNullOrBlank()) return 0
        return _pollCountByAccount.value[accountId] ?: 0
    }

    fun clearHistory(accountId: String) {
        synchronized(lock) {
            val nextHistory = _historyByAccount.value.toMutableMap().apply { remove(accountId) }
            val nextCounts = _pollCountByAccount.value.toMutableMap().apply { remove(accountId) }
            _historyByAccount.value = nextHistory
            _pollCountByAccount.value = nextCounts
            persistHistoryAndCounts(nextHistory, nextCounts)
        }
    }

    fun clearDailyStats(accountId: String) {
        synchronized(lock) {
            val nextDaily = _dailyStatsByAccount.value.toMutableMap().apply { remove(accountId) }
            _dailyStatsByAccount.value = nextDaily
            persistDailyStats(nextDaily)
        }
    }

    fun setActiveAccount(id: String) {
        synchronized(lock) {
            if (_accounts.value.none { it.id == id }) return
            val previousId = _activeAccountId.value
            if (previousId != id) {
                _activeAccountId.value = id
                stagePrefString(KEY_ACTIVE_ACCOUNT_ID, id)
                syncActiveSnapshotsFromMapsLocked(id)
                _lastQueryError.value = _lastErrorByAccount.value[id]
            }
        }
        syncExternalSurfaces()
    }

    private fun isValidTariffPlanName(name: String, items: List<SubPackageItem>): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed in INVALID_PLAN_NAMES) return false
        if (items.any { it.title.trim().equals(trimmed, ignoreCase = true) }) return false
        return true
    }

    fun recordSnapshot(snapshot: FlowSnapshot, resetBaseline: Boolean = false) {
        synchronized(lock) {
            val cleanSnapshot = FlowCalculator.sanitizeSnapshotNonTrafficItems(snapshot)
            val currentBaseline = _baselineByAccount.value[cleanSnapshot.accountId]
                ?: _baselineSnapshot.value?.takeIf { it.accountId == cleanSnapshot.accountId }
            val oldLatest = _latestByAccount.value[cleanSnapshot.accountId]
                ?: _latestSnapshot.value?.takeIf { it.accountId == cleanSnapshot.accountId }

            val sanitizedOwnPlanName = if (isValidTariffPlanName(cleanSnapshot.packageName, cleanSnapshot.items)) {
                cleanSnapshot.packageName
            } else if (oldLatest != null && isValidTariffPlanName(oldLatest.packageName, cleanSnapshot.items)) {
                oldLatest.packageName
            } else {
                cleanSnapshot.packageName
            }

            val rawFinalSnapshot = cleanSnapshot.copy(
                packageName = sanitizedOwnPlanName,
                balanceText = if (cleanSnapshot.balanceText == "-" && oldLatest != null && oldLatest.balanceText != "-") {
                    oldLatest.balanceText
                } else {
                    cleanSnapshot.balanceText
                },
                voiceText = if (cleanSnapshot.voiceText == "-" && oldLatest != null && oldLatest.voiceText != "-") {
                    oldLatest.voiceText
                } else {
                    cleanSnapshot.voiceText
                },
                pointsText = if (cleanSnapshot.pointsText == "-" && oldLatest != null && oldLatest.pointsText != "-") {
                    oldLatest.pointsText
                } else {
                    cleanSnapshot.pointsText
                },
                networkMetaText = if (cleanSnapshot.networkMetaText.isBlank() && oldLatest != null && oldLatest.networkMetaText.isNotBlank()) {
                    oldLatest.networkMetaText
                } else {
                    cleanSnapshot.networkMetaText
                }
            )
            val finalSnapshot = applyCategoryOverridesToSnapshot(
                rawFinalSnapshot,
                overridesForAccount(_categoryOverrides.value, rawFinalSnapshot.accountId)
            )

            val autoRebase = !resetBaseline &&
                currentBaseline != null &&
                shouldAutoRebaseBaseline(currentBaseline, finalSnapshot)
            val newBaseline = if (currentBaseline == null || resetBaseline || autoRebase) {
                finalSnapshot
            } else {
                currentBaseline
            }

            val newPrevious = if (resetBaseline || autoRebase || oldLatest == null) {
                finalSnapshot
            } else {
                oldLatest
            }

            val nextBaseMap = _baselineByAccount.value.toMutableMap().apply { put(finalSnapshot.accountId, newBaseline) }
            val nextPrevMap = _previousByAccount.value.toMutableMap().apply { put(finalSnapshot.accountId, newPrevious) }
            val nextLatestMap = _latestByAccount.value.toMutableMap().apply { put(finalSnapshot.accountId, finalSnapshot) }
            _baselineByAccount.value = nextBaseMap
            _previousByAccount.value = nextPrevMap
            _latestByAccount.value = nextLatestMap
            persistSnapshotsByAccount(nextBaseMap, nextPrevMap, nextLatestMap)

            if (_activeAccountId.value == null || _activeAccountId.value == finalSnapshot.accountId) {
                _baselineSnapshot.value = newBaseline
                _previousSnapshot.value = newPrevious
                _latestSnapshot.value = finalSnapshot
            }

            // Record poll count + timeline entry (max 60 per account) using unified traffic rules
            val curSettings = _settings.value
            val computedDiff = FlowCalculator.computeDiff(
                baseline = newBaseline,
                previous = newPrevious,
                current = finalSnapshot,
                unlimitedCountAsFree = curSettings.unlimitedCountAsFree,
                provinceCountAsFree = curSettings.provinceCountAsFree,
                includePublicFreeInDelta = curSettings.includePublicFreeInDelta
            )
            val nextPollCount = (_pollCountByAccount.value[finalSnapshot.accountId] ?: 0) + 1
            val nextCounts = _pollCountByAccount.value.toMutableMap().apply {
                put(finalSnapshot.accountId, nextPollCount)
            }
            val hasStepPrev = !resetBaseline && !autoRebase &&
                newPrevious.accountId == finalSnapshot.accountId && newPrevious !== finalSnapshot
            val rawStepJump = if (hasStepPrev) (computedDiff?.jumpFromPreviousMb ?: 0.0) else 0.0
            val rawStepFree = if (hasStepPrev) (computedDiff?.freeDeltaFromPreviousMb ?: 0.0) else 0.0
            val stepJump = sanitizeSinglePollStepDelta(rawStepJump, MAX_PLAUSIBLE_SINGLE_POLL_JUMP_MB)
            val stepFree = sanitizeSinglePollStepDelta(rawStepFree, MAX_PLAUSIBLE_SINGLE_POLL_FREE_MB)
            val totalJump = if (resetBaseline || autoRebase) 0.0 else max(0.0, computedDiff?.jumpFromBaselineMb ?: 0.0)
            val totalFree = if (resetBaseline || autoRebase) {
                0.0
            } else {
                max(
                    0.0,
                    (computedDiff?.directDeltaFromBaselineMb ?: 0.0) +
                        if (curSettings.includePublicFreeInDelta) (computedDiff?.publicFreeDeltaFromBaselineMb ?: 0.0) else 0.0
                )
            }
            val entry = FlowHistoryEntry(
                timestampMillis = finalSnapshot.queryTimeMillis,
                totalUsedMb = safeDouble(finalSnapshot.totalUsedMb),
                domesticUsedMb = safeDouble(finalSnapshot.domesticUsedMb),
                directUsedMb = safeDouble(finalSnapshot.directUsedMb),
                publicFreeUsedMb = safeDouble(finalSnapshot.publicFreeUsedMb),
                stepJumpMb = safeDouble(stepJump),
                stepFreeMb = safeDouble(stepFree),
                totalJumpMb = safeDouble(totalJump),
                totalFreeMb = safeDouble(totalFree),
                pollIndex = nextPollCount
            )
            val existingList = _historyByAccount.value[finalSnapshot.accountId].orEmpty()
            val updatedList = (existingList + entry).takeLast(MAX_HISTORY_PER_ACCOUNT)
            val nextHistory = _historyByAccount.value.toMutableMap().apply {
                put(finalSnapshot.accountId, updatedList)
            }
            _pollCountByAccount.value = nextCounts
            _historyByAccount.value = nextHistory
            persistHistoryAndCounts(nextHistory, nextCounts)

            val dateKey = formatDateKey(finalSnapshot.queryTimeMillis)
            val curDaily = _dailyStatsByAccount.value[finalSnapshot.accountId].orEmpty()
            val updatedDaily = updateDailyStatsList(
                existing = curDaily,
                dateKey = dateKey,
                stepJumpMb = if (resetBaseline || autoRebase) 0.0 else stepJump,
                stepFreeMb = if (resetBaseline || autoRebase) 0.0 else stepFree,
                endDomesticUsedMb = finalSnapshot.domesticUsedMb,
                endFreeUsedMb = finalSnapshot.directUsedMb + finalSnapshot.publicFreeUsedMb
            )
            val nextDailyMap = _dailyStatsByAccount.value.toMutableMap().apply {
                put(finalSnapshot.accountId, updatedDaily)
            }
            _dailyStatsByAccount.value = nextDailyMap
            persistDailyStats(nextDailyMap)

            val nextErrMap = _lastErrorByAccount.value.toMutableMap().apply { remove(finalSnapshot.accountId) }
            _lastErrorByAccount.value = nextErrMap
            persistLastErrors(nextErrMap)
            if (_activeAccountId.value == finalSnapshot.accountId) {
                _lastQueryError.value = null
            }

            val prevStats = _keepAliveStatsByAccount.value[finalSnapshot.accountId]
            val baseAnchor = newBaseline.queryTimeMillis.takeIf { it > 0L } ?: finalSnapshot.queryTimeMillis
            val resolvedStart = prevStats?.sessionStartMillis?.takeIf { it > 0L } ?: baseAnchor
            val isWebViewHeal = finalSnapshot.rawSummary.contains("[WebView自愈]")
            val isSsoRenew = shouldCountSnapshotAsSsoRenewal(
                rawSummary = finalSnapshot.rawSummary,
                updatedCookie = finalSnapshot.updatedCookie,
                updatedToken = finalSnapshot.updatedToken
            )
            val nextStats = AccountKeepAliveStats(
                accountId = finalSnapshot.accountId,
                sessionStartMillis = resolvedStart,
                lastSuccessMillis = finalSnapshot.queryTimeMillis,
                lastHeartbeatMillis = prevStats?.lastHeartbeatMillis ?: 0L,
                ssoRenewCount = (prevStats?.ssoRenewCount ?: 0) + if (isSsoRenew) 1 else 0,
                webViewHealCount = (prevStats?.webViewHealCount ?: 0) + if (isWebViewHeal) 1 else 0,
                bgHeartbeatCount = prevStats?.bgHeartbeatCount ?: 0,
                consecutiveSuccessCount = (prevStats?.consecutiveSuccessCount ?: 0) + 1,
                lastChannel = com.iosflow.monitor.network.KeepAliveCookieInspector.classifyChannelLabel(
                    finalSnapshot.carrier,
                    finalSnapshot.rawSummary
                )
            )
            val nextKeepAliveMap = _keepAliveStatsByAccount.value.toMutableMap().apply {
                put(finalSnapshot.accountId, nextStats)
            }
            _keepAliveStatsByAccount.value = nextKeepAliveMap
            persistKeepAliveStats(nextKeepAliveMap)

            // Persist refreshed cookie, rotated token, and refresh timestamp back to the owning account
            val accountsList = _accounts.value.toMutableList()
            val idx = accountsList.indexOfFirst { it.id == finalSnapshot.accountId }
            if (idx >= 0) {
                val existing = accountsList[idx]
                val clearTelecomV2 = finalSnapshot.carrier == Carrier.TELECOM &&
                    finalSnapshot.rawSummary.startsWith("Telecom App API")
                val updatedAccount = applyRotatedCredentialsToAccount(
                    existing = existing,
                    updatedCookieRaw = finalSnapshot.updatedCookie,
                    updatedTokenRaw = finalSnapshot.updatedToken,
                    clearTelecomV2Flag = clearTelecomV2
                ).copy(lastRefreshTime = finalSnapshot.queryTimeMillis)
                accountsList[idx] = updatedAccount
                _accounts.value = accountsList
                persistAccounts(accountsList)
            }
        }
        syncExternalSurfaces()
    }

    fun resetBaselineToCurrent() {
        synchronized(lock) {
            val latest = _latestSnapshot.value ?: return
            _baselineSnapshot.value = latest
            _previousSnapshot.value = latest
            val nextBaseMap = _baselineByAccount.value.toMutableMap().apply { put(latest.accountId, latest) }
            val nextPrevMap = _previousByAccount.value.toMutableMap().apply { put(latest.accountId, latest) }
            _baselineByAccount.value = nextBaseMap
            _previousByAccount.value = nextPrevMap
            persistSnapshotsByAccount(nextBaseMap, nextPrevMap, _latestByAccount.value)
        }
        syncExternalSurfaces()
    }

    fun resetAllBaselinesToCurrent() {
        synchronized(lock) {
            val latestMap = _latestByAccount.value
            if (latestMap.isEmpty()) {
                val activeLatest = _latestSnapshot.value ?: return
                _baselineSnapshot.value = activeLatest
                _previousSnapshot.value = activeLatest
                val singleMap = mapOf(activeLatest.accountId to activeLatest)
                _baselineByAccount.value = singleMap
                _previousByAccount.value = singleMap
                persistSnapshotsByAccount(singleMap, singleMap, singleMap)
            } else {
                val nextBaseMap = _baselineByAccount.value.toMutableMap()
                val nextPrevMap = _previousByAccount.value.toMutableMap()
                for ((accId, snap) in latestMap) {
                    nextBaseMap[accId] = snap
                    nextPrevMap[accId] = snap
                }
                _baselineByAccount.value = nextBaseMap
                _previousByAccount.value = nextPrevMap
                _activeAccountId.value?.let { activeId ->
                    latestMap[activeId]?.let { activeSnap ->
                        _baselineSnapshot.value = activeSnap
                        _previousSnapshot.value = activeSnap
                    }
                }
                persistSnapshotsByAccount(nextBaseMap, nextPrevMap, latestMap)
            }
        }
        syncExternalSurfaces()
    }

    fun clearSnapshots() {
        synchronized(lock) {
            clearSnapshotsLocked()
        }
    }

    fun updateSettings(transform: (MonitorSettings) -> MonitorSettings) {
        val updated = synchronized(lock) {
            val next = transform(_settings.value)
            _settings.value = next
            persistSettings(next)
            next
        }
        applyRuntimeSettingsPolicies(updated)
    }

    fun setDiagnosticLog(log: String) {
        val trimmed = if (log.length > MAX_LOG_LENGTH) log.takeLast(MAX_LOG_LENGTH) else log
        _lastDiagnosticLog.value = trimmed
        stagePrefString(KEY_DIAGNOSTIC_LOG, trimmed)
    }

    fun setOverlayRunning(running: Boolean) {
        _isOverlayRunning.value = running
    }

    fun setOverlayDesired(desired: Boolean) {
        overlayDesiredCache = desired
        stagePrefBoolean(KEY_OVERLAY_DESIRED, desired)
        runCatching { com.iosflow.monitor.service.KeepAliveScheduler.ensureScheduled(appContext, storageOverride = this) }
    }

    private var foregroundActivityCount = 0
    private val _isAppInForeground = MutableStateFlow(false)
    val isAppInForeground: StateFlow<Boolean> = _isAppInForeground.asStateFlow()

    fun onAppActivityStarted() {
        synchronized(lock) {
            foregroundActivityCount = (foregroundActivityCount + 1).coerceAtLeast(1)
            _isAppInForeground.value = true
        }
    }

    fun onAppActivityStopped() {
        synchronized(lock) {
            foregroundActivityCount = (foregroundActivityCount - 1).coerceAtLeast(0)
            _isAppInForeground.value = foregroundActivityCount > 0
        }
    }

    fun isOverlayDesired(): Boolean = overlayDesiredCache

    fun recordSpeedTest(record: SpeedTestRecord) {
        synchronized(lock) {
            val updated = (listOf(record) + _speedHistory.value).take(MAX_SPEED_HISTORY)
            _speedHistory.value = updated
            persistSpeedHistory(updated)
        }
    }

    fun clearSpeedHistory() {
        synchronized(lock) {
            _speedHistory.value = emptyList()
            stagePrefRemovals(KEY_SPEED_HISTORY)
        }
    }

    fun recordBackgroundHeartbeat(accountId: String, ssoRenewed: Boolean = false) {
        if (accountId.isBlank()) return
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val prev = _keepAliveStatsByAccount.value[accountId]
            val fallbackStart = _baselineByAccount.value[accountId]?.queryTimeMillis?.takeIf { it > 0L } ?: now
            val next = AccountKeepAliveStats(
                accountId = accountId,
                sessionStartMillis = prev?.sessionStartMillis?.takeIf { it > 0L } ?: fallbackStart,
                lastSuccessMillis = prev?.lastSuccessMillis ?: 0L,
                lastHeartbeatMillis = now,
                ssoRenewCount = (prev?.ssoRenewCount ?: 0) + if (ssoRenewed) 1 else 0,
                webViewHealCount = prev?.webViewHealCount ?: 0,
                bgHeartbeatCount = (prev?.bgHeartbeatCount ?: 0) + 1,
                consecutiveSuccessCount = prev?.consecutiveSuccessCount ?: 0,
                lastChannel = prev?.lastChannel?.ifBlank { "后台心跳" } ?: "后台心跳"
            )
            val nextMap = _keepAliveStatsByAccount.value.toMutableMap().apply { put(accountId, next) }
            _keepAliveStatsByAccount.value = nextMap
            persistKeepAliveStats(nextMap)
        }
    }

    fun exportBackupPayload(includeSecrets: Boolean = true): String {
        val (accs, curSettings, curOverrides) = synchronized(lock) {
            Triple(_accounts.value, _settings.value, _categoryOverrides.value)
        }
        return BackupCodec.encodeClipboardPayload(accs, curSettings, includeSecrets, curOverrides)
    }

    fun exportBackupPrettyJson(includeSecrets: Boolean = true): String {
        val (accs, curSettings, curOverrides) = synchronized(lock) {
            Triple(_accounts.value, _settings.value, _categoryOverrides.value)
        }
        return BackupCodec.buildBackupJson(accs, curSettings, includeSecrets, curOverrides).toString(2)
    }

    fun importBackupPayload(raw: String): Result<Int> {
        return runCatching {
            val decoded = BackupCodec.decodeBackupFull(raw)
                ?: throw IllegalArgumentException("备份格式无法识别或已损坏")
            val importedAccounts = decoded.accounts
            val importedSettings = decoded.settings
            val importedOverrides = decoded.categoryOverrides
            synchronized(lock) {
                val merged = _accounts.value.toMutableList()
                val touchedIds = mutableSetOf<String>()
                val remappedAccountIds = mutableMapOf<String, String>()
                var importedAccountCount = 0
                for (incoming in importedAccounts) {
                    val incomingMasked = BackupCodec.isMaskedAccount(incoming)
                    val existingIdx = merged.indexOfFirst { cur ->
                        cur.id == incoming.id ||
                            (incoming.phone.isNotBlank() && !incoming.phone.contains("*") && cur.carrier == incoming.carrier && cur.phone == incoming.phone)
                    }
                    if (incomingMasked) {
                        continue
                    }
                    importedAccountCount++
                    if (existingIdx >= 0) {
                        val existing = merged[existingIdx]
                        touchedIds += existing.id
                        remappedAccountIds[incoming.id] = existing.id
                        merged[existingIdx] = incoming.copy(
                            id = existing.id,
                            cookie = if (incoming.cookie == BackupCodec.MASKED_SECRET) existing.cookie else incoming.cookie,
                            token = if (incoming.token == BackupCodec.MASKED_SECRET) existing.token else incoming.token,
                            appId = if (incoming.appId == BackupCodec.MASKED_SECRET) existing.appId else incoming.appId,
                            extraJson = if (incoming.extraJson.contains(BackupCodec.MASKED_SECRET)) {
                                existing.extraJson
                            } else {
                                mergePreservedCredentialsJson(existing.extraJson, incoming.extraJson)
                            }
                        )
                    } else {
                        touchedIds += incoming.id
                        remappedAccountIds[incoming.id] = incoming.id
                        merged.add(
                            incoming.copy(
                                cookie = if (incoming.cookie == BackupCodec.MASKED_SECRET) "" else incoming.cookie,
                                token = if (incoming.token == BackupCodec.MASKED_SECRET) "" else incoming.token,
                                appId = if (incoming.appId == BackupCodec.MASKED_SECRET) "" else incoming.appId
                            )
                        )
                    }
                }
                _accounts.value = merged
                persistAccounts(merged)
                merged.forEach { MultiCarrierRepository.invalidateAccount(it.id, it.phone) }
                if (importedOverrides.isNotEmpty() && importedAccountCount > 0) {
                    val nextOverrides = _categoryOverrides.value.toMutableMap()
                    for ((rawKey, cat) in importedOverrides) {
                        val sepIdx = rawKey.indexOf("::")
                        if (sepIdx > 0) {
                            val srcId = rawKey.substring(0, sepIdx)
                            val titlePart = rawKey.substring(sepIdx + 2)
                            val targetId = remappedAccountIds[srcId] ?: srcId
                            if (merged.any { it.id == targetId } && titlePart.isNotEmpty()) {
                                nextOverrides[overrideKey(targetId, titlePart)] = cat
                            }
                        }
                    }
                    _categoryOverrides.value = nextOverrides
                    persistCategoryOverrides(nextOverrides)
                }
                if (touchedIds.isNotEmpty()) {
                    val nextErr = _lastErrorByAccount.value.toMutableMap()
                    var errChanged = false
                    for (id in touchedIds) {
                        if (nextErr.remove(id) != null) errChanged = true
                    }
                    if (errChanged) {
                        _lastErrorByAccount.value = nextErr
                        persistLastErrors(nextErr)
                    }
                    if (_activeAccountId.value in touchedIds) {
                        _lastQueryError.value = null
                    }
                }
                if (_activeAccountId.value == null && merged.isNotEmpty()) {
                    _activeAccountId.value = merged.first().id
                    stagePrefString(KEY_ACTIVE_ACCOUNT_ID, merged.first().id)
                }
                if (importedSettings != null) {
                    val curLocal = _settings.value
                    val isConfigOnlyImport = importedAccountCount == 0
                    val sanitizedBgSource = if (importedSettings.activeBgSource.startsWith("gallery:")) {
                        val fileName = File(importedSettings.activeBgSource.removePrefix("gallery:")).name
                        if (File(themeGalleryDir(), fileName).isFile) {
                            "gallery:$fileName"
                        } else {
                            ThemePackCatalog.findById(importedSettings.themePackId).assetPath?.let { "asset:$it" } ?: ""
                        }
                    } else {
                        importedSettings.activeBgSource
                    }
                    val preserved = importedSettings.copy(
                        disclaimerAccepted = if (isConfigOnlyImport) curLocal.disclaimerAccepted else true,
                        ignoreSslCertEnabled = if (isConfigOnlyImport) curLocal.ignoreSslCertEnabled else importedSettings.ignoreSslCertEnabled,
                        ignoreHostnameVerifierEnabled = if (isConfigOnlyImport) curLocal.ignoreHostnameVerifierEnabled else importedSettings.ignoreHostnameVerifierEnabled,
                        webhookUrl = if (importedSettings.webhookUrl == BackupCodec.MASKED_SECRET) {
                            curLocal.webhookUrl
                        } else {
                            importedSettings.webhookUrl
                        },
                        activeBgSource = sanitizedBgSource,
                        customAppBgEnabled = importedSettings.customAppBgEnabled && sanitizedBgSource.isNotEmpty(),
                        customStickerUsed = importedSettings.customStickerUsed && hasCustomSticker()
                    )
                    _settings.value = preserved
                    persistSettings(preserved)
                    applyRuntimeSettingsPolicies(preserved)
                }
                runCatching { com.iosflow.monitor.service.KeepAliveScheduler.ensureScheduled(appContext, storageOverride = this) }
                syncExternalSurfaces()
                importedAccountCount
            }
        }
    }

    fun setPackageCategoryOverride(accountId: String, rawTitle: String, category: BucketCategory?) {
        val normTitle = normalizeCategoryOverrideTitle(rawTitle)
        if (accountId.isBlank() || normTitle.isEmpty()) return
        synchronized(lock) {
            val key = overrideKey(accountId, normTitle)
            val nextOverrides = _categoryOverrides.value.toMutableMap()
            if (category == null) {
                nextOverrides.remove(key)
            } else {
                nextOverrides[key] = category
            }
            _categoryOverrides.value = nextOverrides
            persistCategoryOverrides(nextOverrides)

            val accOverrides = overridesForAccount(nextOverrides, accountId)
            val nextBaseMap = _baselineByAccount.value.toMutableMap()
            val nextPrevMap = _previousByAccount.value.toMutableMap()
            val nextLatestMap = _latestByAccount.value.toMutableMap()
            nextBaseMap[accountId]?.let { nextBaseMap[accountId] = applyCategoryOverridesToSnapshot(it, accOverrides) }
            nextPrevMap[accountId]?.let { nextPrevMap[accountId] = applyCategoryOverridesToSnapshot(it, accOverrides) }
            nextLatestMap[accountId]?.let { nextLatestMap[accountId] = applyCategoryOverridesToSnapshot(it, accOverrides) }

            _baselineByAccount.value = nextBaseMap
            _previousByAccount.value = nextPrevMap
            _latestByAccount.value = nextLatestMap
            persistSnapshotsByAccount(nextBaseMap, nextPrevMap, nextLatestMap)

            if (_activeAccountId.value == null || _activeAccountId.value == accountId) {
                syncActiveSnapshotsFromMapsLocked(accountId)
            }
        }
        syncExternalSurfaces()
    }

    fun setLastQueryError(err: String?) {
        val clean = err?.trim()?.takeIf { it.isNotEmpty() }
        synchronized(lock) {
            _lastQueryError.value = clean
            val activeId = _activeAccountId.value
            if (!activeId.isNullOrBlank()) {
                val nextMap = _lastErrorByAccount.value.toMutableMap()
                if (clean == null) nextMap.remove(activeId) else nextMap[activeId] = clean
                _lastErrorByAccount.value = nextMap
                persistLastErrors(nextMap)
            }
        }
    }

    fun setAccountQueryError(accountId: String, err: String?) {
        if (accountId.isBlank()) return
        val clean = err?.trim()?.takeIf { it.isNotEmpty() }
        synchronized(lock) {
            val nextMap = _lastErrorByAccount.value.toMutableMap()
            if (clean == null) nextMap.remove(accountId) else nextMap[accountId] = clean
            _lastErrorByAccount.value = nextMap
            persistLastErrors(nextMap)
            if (_activeAccountId.value == accountId) {
                _lastQueryError.value = clean
            }
        }
        syncExternalSurfaces()
    }

    private fun syncActiveSnapshotsFromMapsLocked(accountId: String) {
        val nextBase = _baselineByAccount.value[accountId]
        val nextPrev = _previousByAccount.value[accountId]
        val nextLatest = _latestByAccount.value[accountId]
        _baselineSnapshot.value = nextBase
        _previousSnapshot.value = nextPrev
        _latestSnapshot.value = nextLatest
    }

    private fun clearSnapshotsLocked() {
        _baselineSnapshot.value = null
        _previousSnapshot.value = null
        _latestSnapshot.value = null
        stagePrefRemovals(KEY_BASELINE_SNAPSHOT, KEY_PREVIOUS_SNAPSHOT, KEY_LATEST_SNAPSHOT)
    }

    private fun loadFromPrefs() {
        synchronized(lock) {
            val accountsJson = prefs.getString(KEY_ACCOUNTS, null)
            val loadedAccounts = if (accountsJson.isNullOrBlank()) {
                emptyList()
            } else {
                parseAccounts(accountsJson)
            }
            _accounts.value = loadedAccounts

            val savedActiveId = prefs.getString(KEY_ACTIVE_ACCOUNT_ID, null)
            val resolvedActiveId = when {
                savedActiveId != null && loadedAccounts.any { it.id == savedActiveId } -> savedActiveId
                loadedAccounts.isNotEmpty() -> loadedAccounts.first().id
                else -> null
            }
            _activeAccountId.value = resolvedActiveId

            val legacyBase = prefs.getString(KEY_BASELINE_SNAPSHOT, null)?.let(::parseSnapshot)
            val legacyPrev = prefs.getString(KEY_PREVIOUS_SNAPSHOT, null)?.let(::parseSnapshot)
            val legacyLatest = prefs.getString(KEY_LATEST_SNAPSHOT, null)?.let(::parseSnapshot)

            val (baseMap, prevMap, latestMap) = prefs.getString(KEY_SNAPSHOTS_BY_ACCOUNT, null)
                ?.let(::parseSnapshotsByAccount)
                ?: Triple(mutableMapOf(), mutableMapOf(), mutableMapOf())

            if (legacyBase != null && !baseMap.containsKey(legacyBase.accountId)) {
                baseMap[legacyBase.accountId] = legacyBase
            }
            if (legacyPrev != null && !prevMap.containsKey(legacyPrev.accountId)) {
                prevMap[legacyPrev.accountId] = legacyPrev
            }
            if (legacyLatest != null && !latestMap.containsKey(legacyLatest.accountId)) {
                latestMap[legacyLatest.accountId] = legacyLatest
            }

            val loadedOverrides = prefs.getString(KEY_CATEGORY_OVERRIDES, null)?.let(::parseCategoryOverrides) ?: emptyMap()
            _categoryOverrides.value = loadedOverrides
            if (loadedOverrides.isNotEmpty()) {
                baseMap.keys.toList().forEach { accId ->
                    val accOverrides = overridesForAccount(loadedOverrides, accId)
                    if (accOverrides.isNotEmpty()) {
                        baseMap[accId]?.let { baseMap[accId] = applyCategoryOverridesToSnapshot(it, accOverrides) }
                    }
                }
                prevMap.keys.toList().forEach { accId ->
                    val accOverrides = overridesForAccount(loadedOverrides, accId)
                    if (accOverrides.isNotEmpty()) {
                        prevMap[accId]?.let { prevMap[accId] = applyCategoryOverridesToSnapshot(it, accOverrides) }
                    }
                }
                latestMap.keys.toList().forEach { accId ->
                    val accOverrides = overridesForAccount(loadedOverrides, accId)
                    if (accOverrides.isNotEmpty()) {
                        latestMap[accId]?.let { latestMap[accId] = applyCategoryOverridesToSnapshot(it, accOverrides) }
                    }
                }
            }

            _baselineByAccount.value = baseMap
            _previousByAccount.value = prevMap
            _latestByAccount.value = latestMap

            val resolvedBase = resolvedActiveId?.let { baseMap[it] } ?: legacyBase?.takeIf { it.accountId == resolvedActiveId }
            val resolvedPrev = resolvedActiveId?.let { prevMap[it] } ?: legacyPrev?.takeIf { it.accountId == resolvedActiveId }
            val resolvedLatest = resolvedActiveId?.let { latestMap[it] } ?: legacyLatest?.takeIf { it.accountId == resolvedActiveId }
            val activeOverrides = resolvedActiveId?.let { overridesForAccount(loadedOverrides, it) }.orEmpty()
            _baselineSnapshot.value = resolvedBase?.let { if (activeOverrides.isNotEmpty()) applyCategoryOverridesToSnapshot(it, activeOverrides) else it }
            _previousSnapshot.value = resolvedPrev?.let { if (activeOverrides.isNotEmpty()) applyCategoryOverridesToSnapshot(it, activeOverrides) else it }
            _latestSnapshot.value = resolvedLatest?.let { if (activeOverrides.isNotEmpty()) applyCategoryOverridesToSnapshot(it, activeOverrides) else it }
            val loadedSettings = prefs.getString(KEY_SETTINGS, null)?.let(::parseSettings) ?: MonitorSettings()
            _settings.value = loadedSettings
            applyRuntimeSettingsPolicies(loadedSettings)
            _lastDiagnosticLog.value = prefs.getString(KEY_DIAGNOSTIC_LOG, "") ?: ""
            _requestCacheLogs.value = prefs.getString(KEY_REQUEST_CACHE_LOGS, null)?.let(::parseCacheLogs) ?: emptyList()
            _errorCacheLogs.value = prefs.getString(KEY_ERROR_CACHE_LOGS, null)?.let(::parseCacheLogs) ?: emptyList()
            val loadedHistory = prefs.getString(KEY_HISTORY_MAP, null)?.let(::parseHistoryMap) ?: emptyMap()
            _historyByAccount.value = loadedHistory
            val loadedDaily = (prefs.getString(KEY_DAILY_STATS_MAP, null)?.let(::parseDailyStatsMap) ?: emptyMap()).toMutableMap()
            var backfilledDaily = false
            val allAccIds = (loadedHistory.keys + loadedDaily.keys).toSet()
            for (accId in allAccIds) {
                val histList = loadedHistory[accId].orEmpty()
                val existingDaily = loadedDaily[accId].orEmpty()
                val hasStructuralSpike = existingDaily.any {
                    it.domesticDeltaMb >= MAX_PLAUSIBLE_SINGLE_POLL_JUMP_MB ||
                        it.freeDeltaMb >= MAX_PLAUSIBLE_SINGLE_POLL_FREE_MB
                }
                if ((existingDaily.isEmpty() && histList.isNotEmpty()) || hasStructuralSpike) {
                    val computed = backfillDailyStatsFromHistory(histList)
                    if (computed.isNotEmpty()) {
                        loadedDaily[accId] = computed
                    } else {
                        loadedDaily.remove(accId)
                    }
                    backfilledDaily = true
                }
            }
            _dailyStatsByAccount.value = loadedDaily
            if (backfilledDaily) {
                persistDailyStats(loadedDaily)
            }
            _pollCountByAccount.value = prefs.getString(KEY_POLL_COUNTS, null)?.let(::parsePollCounts) ?: emptyMap()
            _speedHistory.value = prefs.getString(KEY_SPEED_HISTORY, null)?.let(::parseSpeedHistory) ?: emptyList()
            _keepAliveStatsByAccount.value = prefs.getString(KEY_KEEP_ALIVE_STATS, null)?.let(::parseKeepAliveStats) ?: emptyMap()
            val loadedErrors = prefs.getString(KEY_LAST_ERROR_MAP, null)?.let(::parseLastErrors) ?: emptyMap()
            _lastErrorByAccount.value = loadedErrors
            _lastQueryError.value = resolvedActiveId?.let { loadedErrors[it] }
            overlayDesiredCache = prefs.getBoolean(KEY_OVERLAY_DESIRED, false)
            cachedDailySignMap = parseSignDateMap(prefs.getString(KEY_DAILY_SIGN_DATE_MAP, null)).toMutableMap()
            lastAutoResetDateCache = prefs.getString(KEY_LAST_AUTO_RESET_DATE, "") ?: ""
            if (prefs.contains(KEY_BASELINE_SNAPSHOT) ||
                prefs.contains(KEY_PREVIOUS_SNAPSHOT) ||
                prefs.contains(KEY_LATEST_SNAPSHOT)
            ) {
                persistSnapshotsByAccount(baseMap, prevMap, latestMap)
                stagePrefRemovals(KEY_BASELINE_SNAPSHOT, KEY_PREVIOUS_SNAPSHOT, KEY_LATEST_SNAPSHOT)
            }
        }
    }

    private fun persistCacheLogs(key: String, list: List<CachedLogEntry>) {
        val arr = JSONArray()
        for (e in list) {
            arr.put(
                JSONObject().apply {
                    put("ts", e.timestampMillis)
                    put("cn", e.carrierName)
                    put("al", e.accountLabel)
                    put("sm", e.summary)
                    put("dt", e.detail)
                    put("er", e.isError)
                }
            )
        }
        stagePrefString(key, arr.toString())
    }

    private fun parseCacheLogs(raw: String): List<CachedLogEntry> {
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    add(
                        CachedLogEntry(
                            timestampMillis = o.optLong("ts", 0L),
                            carrierName = o.optString("cn", ""),
                            accountLabel = o.optString("al", ""),
                            summary = o.optString("sm", ""),
                            detail = o.optString("dt", ""),
                            isError = o.optBoolean("er", false)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun parseSignDateMap(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            val out = mutableMapOf<String, String>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = root.optString(k, "").trim()
                if (k.isNotBlank() && v.isNotBlank()) out[k] = v
            }
            out
        }.getOrDefault(emptyMap())
    }

    private fun persistLastErrors(map: Map<String, String>) {
        val root = JSONObject()
        map.forEach { (accId, msg) ->
            if (accId.isNotBlank() && msg.isNotBlank()) {
                root.put(accId, msg)
            }
        }
        stagePrefString(KEY_LAST_ERROR_MAP, root.toString())
    }

    private fun parseLastErrors(raw: String): Map<String, String> {
        return runCatching {
            val root = JSONObject(raw)
            val out = mutableMapOf<String, String>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val accId = keys.next()
                val msg = root.optString(accId, "").trim()
                if (accId.isNotBlank() && msg.isNotEmpty()) {
                    out[accId] = msg
                }
            }
            out
        }.getOrDefault(emptyMap())
    }

    private fun persistCategoryOverrides(map: Map<String, BucketCategory>) {
        val root = JSONObject()
        map.forEach { (key, cat) -> root.put(key, cat.name) }
        stagePrefString(KEY_CATEGORY_OVERRIDES, root.toString())
    }

    private fun parseCategoryOverrides(raw: String): Map<String, BucketCategory> {
        return runCatching {
            val root = JSONObject(raw)
            val out = mutableMapOf<String, BucketCategory>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val name = root.optString(key, "")
                if (key.isNotBlank() && name.isNotBlank()) {
                    runCatching { BucketCategory.valueOf(name) }.getOrNull()?.let { out[key] = it }
                }
            }
            out
        }.getOrDefault(emptyMap())
    }

    private fun persistKeepAliveStats(map: Map<String, AccountKeepAliveStats>) {
        stagePrefString(KEY_KEEP_ALIVE_STATS, FlowStorageJsonCodec.serializeKeepAliveStats(map))
    }

    private fun parseKeepAliveStats(raw: String): Map<String, AccountKeepAliveStats> =
        FlowStorageJsonCodec.parseKeepAliveStats(raw)

    private fun persistSpeedHistory(list: List<SpeedTestRecord>) {
        stagePrefString(KEY_SPEED_HISTORY, FlowStorageJsonCodec.serializeSpeedHistory(list))
    }

    private fun parseSpeedHistory(raw: String): List<SpeedTestRecord> =
        FlowStorageJsonCodec.parseSpeedHistory(raw)

    private fun persistSnapshotsByAccount(
        baseMap: Map<String, FlowSnapshot>,
        prevMap: Map<String, FlowSnapshot>,
        latestMap: Map<String, FlowSnapshot>
    ) {
        val serialized = FlowStorageJsonCodec.serializeSnapshotsByAccount(
            baseMap = baseMap,
            prevMap = prevMap,
            latestMap = latestMap,
            keepRawInHistory = _settings.value.cachePackageRawEnabled
        )
        stagePrefString(KEY_SNAPSHOTS_BY_ACCOUNT, serialized)
    }

    private fun parseSnapshotsByAccount(
        raw: String
    ): Triple<MutableMap<String, FlowSnapshot>, MutableMap<String, FlowSnapshot>, MutableMap<String, FlowSnapshot>> =
        FlowStorageJsonCodec.parseSnapshotsByAccount(raw)

    private fun persistAccounts(list: List<CarrierAccount>) {
        val arr = JSONArray()
        for (acc in list) {
            arr.put(accountToJson(acc))
        }
        stagePrefString(KEY_ACCOUNTS, arr.toString())
    }

    private fun settingsToJson(s: MonitorSettings): JSONObject = BackupCodec.settingsToJson(s)

    private fun persistSettings(s: MonitorSettings) {
        stagePrefString(KEY_SETTINGS, settingsToJson(s).toString())
    }

    private fun persistHistoryAndCounts(
        historyMap: Map<String, List<FlowHistoryEntry>>,
        countsMap: Map<String, Int>
    ) {
        val (histJson, countsJson) = FlowStorageJsonCodec.serializeHistoryAndCounts(historyMap, countsMap)
        synchronized(lock) {
            pendingPrefMutations[KEY_HISTORY_MAP] = histJson
            pendingPrefMutations[KEY_POLL_COUNTS] = countsJson
        }
        schedulePrefFlush()
    }

    private fun parseHistoryMap(raw: String): Map<String, List<FlowHistoryEntry>> =
        FlowStorageJsonCodec.parseHistoryMap(raw)

    private fun parsePollCounts(raw: String): Map<String, Int> =
        FlowStorageJsonCodec.parsePollCounts(raw)

    private fun persistDailyStats(dailyMap: Map<String, List<DailyFlowStat>>) {
        stagePrefString(KEY_DAILY_STATS_MAP, FlowStorageJsonCodec.serializeDailyStats(dailyMap))
    }

    private fun parseDailyStatsMap(raw: String): Map<String, List<DailyFlowStat>> =
        FlowStorageJsonCodec.parseDailyStatsMap(raw)

    private fun accountToJson(acc: CarrierAccount): JSONObject = BackupCodec.accountToJson(acc)

    private fun parseAccounts(raw: String): List<CarrierAccount> = BackupCodec.parseAccounts(raw)

    private fun parseSnapshot(raw: String): FlowSnapshot? = FlowStorageJsonCodec.parseSnapshot(raw)

    private fun parseSettings(raw: String): MonitorSettings = BackupCodec.parseSettings(raw)

    private fun safeDouble(value: Double): Double =
        if (value.isNaN() || value.isInfinite()) 0.0 else value

    companion object {
        private val FOLDED_PKG_SUFFIX_REGEX = Regex("\\s*×\\d+包$")

        fun normalizeCategoryOverrideTitle(rawTitle: String): String =
            rawTitle.trim()
                .replace(FOLDED_PKG_SUFFIX_REGEX, "")
                .removeSuffix("（上月转结限本月使用）")
                .trim()

        fun overrideKey(accountId: String, rawTitle: String): String =
            "${accountId.trim()}::${normalizeCategoryOverrideTitle(rawTitle)}"

        fun overridesForAccount(
            allOverrides: Map<String, BucketCategory>,
            accountId: String
        ): Map<String, BucketCategory> {
            val prefix = "${accountId.trim()}::"
            if (allOverrides.isEmpty()) return emptyMap()
            val out = mutableMapOf<String, BucketCategory>()
            for ((k, v) in allOverrides) {
                if (k.startsWith(prefix)) {
                    val title = k.removePrefix(prefix)
                    if (title.isNotEmpty()) out[title] = v
                }
            }
            return out
        }

        fun applyCategoryOverridesToSnapshot(
            snapshot: FlowSnapshot,
            accountOverrides: Map<String, BucketCategory>
        ): FlowSnapshot {
            if (snapshot.items.isEmpty()) return snapshot
            var anyChanged = false
            var deltaDomUsed = 0.0
            var deltaDomRem = 0.0
            var deltaDirUsed = 0.0
            var deltaDirRem = 0.0
            var deltaPubUsed = 0.0

            val updatedItems = snapshot.items.map { item ->
                val baseCat = item.originalCategory ?: item.category
                val normTitle = normalizeCategoryOverrideTitle(item.title)
                val targetCat = accountOverrides[normTitle] ?: baseCat
                val oldCat = item.category
                if (oldCat != targetCat || item.originalCategory != baseCat) {
                    anyChanged = true
                }
                if (oldCat != targetCat) {
                    val rem = if (item.isUnlimited) 0.0 else item.remainMb
                    when (oldCat) {
                        BucketCategory.DOMESTIC -> {
                            deltaDomUsed -= item.usedMb
                            deltaDomRem -= rem
                        }
                        BucketCategory.DIRECT -> {
                            deltaDirUsed -= item.usedMb
                            deltaDirRem -= rem
                        }
                        BucketCategory.PUBLIC_FREE -> {
                            deltaPubUsed -= item.usedMb
                        }
                        else -> Unit
                    }
                    when (targetCat) {
                        BucketCategory.DOMESTIC -> {
                            deltaDomUsed += item.usedMb
                            deltaDomRem += rem
                        }
                        BucketCategory.DIRECT -> {
                            deltaDirUsed += item.usedMb
                            deltaDirRem += rem
                        }
                        BucketCategory.PUBLIC_FREE -> {
                            deltaPubUsed += item.usedMb
                        }
                        else -> Unit
                    }
                }
                if (oldCat == targetCat && item.originalCategory == baseCat) {
                    item
                } else {
                    item.copy(category = targetCat, originalCategory = baseCat)
                }
            }
            if (!anyChanged) return snapshot
            return snapshot.copy(
                domesticUsedMb = safeDoubleStatic((snapshot.domesticUsedMb + deltaDomUsed).coerceAtLeast(0.0)),
                domesticRemainMb = safeDoubleStatic((snapshot.domesticRemainMb + deltaDomRem).coerceAtLeast(0.0)),
                directUsedMb = safeDoubleStatic((snapshot.directUsedMb + deltaDirUsed).coerceAtLeast(0.0)),
                directRemainMb = safeDoubleStatic((snapshot.directRemainMb + deltaDirRem).coerceAtLeast(0.0)),
                publicFreeUsedMb = safeDoubleStatic((snapshot.publicFreeUsedMb + deltaPubUsed).coerceAtLeast(0.0)),
                items = updatedItems
            )
        }

        private fun safeDoubleStatic(value: Double): Double =
            if (value.isNaN() || value.isInfinite()) 0.0 else value

        private val DATE_KEY_FMT: java.time.format.DateTimeFormatter =
            java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd", java.util.Locale.US)

        fun formatDateKey(timestampMillis: Long): String {
            val ts = if (timestampMillis > 0L) timestampMillis else System.currentTimeMillis()
            return java.time.Instant.ofEpochMilli(ts)
                .atZone(java.time.ZoneId.systemDefault())
                .format(DATE_KEY_FMT)
        }

        fun sanitizeSinglePollStepDelta(rawMb: Double, maxPlausibleMb: Double): Double {
            if (rawMb.isNaN() || rawMb.isInfinite() || rawMb <= 0.0 || rawMb >= maxPlausibleMb) return 0.0
            return rawMb
        }

        fun shouldCountSnapshotAsSsoRenewal(
            rawSummary: String,
            updatedCookie: String?,
            updatedToken: String? = null
        ): Boolean {
            return rawSummary.contains("[SSO续期]") ||
                rawSummary.contains("[WebView自愈]") ||
                rawSummary.contains("[蜂窝免密自愈]") ||
                rawSummary.contains("[自动换票]") ||
                (rawSummary.contains("App长效") && (!updatedCookie.isNullOrBlank() || !updatedToken.isNullOrBlank()))
        }

        fun updateDailyStatsList(
            existing: List<DailyFlowStat>,
            dateKey: String,
            stepJumpMb: Double,
            stepFreeMb: Double,
            endDomesticUsedMb: Double,
            endFreeUsedMb: Double
        ): List<DailyFlowStat> {
            if (dateKey.isBlank()) return existing
            val safeJump = sanitizeSinglePollStepDelta(stepJumpMb, MAX_PLAUSIBLE_SINGLE_POLL_JUMP_MB)
            val safeFree = sanitizeSinglePollStepDelta(stepFreeMb, MAX_PLAUSIBLE_SINGLE_POLL_FREE_MB)
            val safeEndDom = safeDoubleStatic(endDomesticUsedMb.coerceAtLeast(0.0))
            val safeEndFree = safeDoubleStatic(endFreeUsedMb.coerceAtLeast(0.0))
            val mutable = existing.toMutableList()
            val idx = mutable.indexOfFirst { it.dateKey == dateKey }
            if (idx >= 0) {
                val cur = mutable[idx]
                mutable[idx] = cur.copy(
                    domesticDeltaMb = safeDoubleStatic(cur.domesticDeltaMb + safeJump),
                    freeDeltaMb = safeDoubleStatic(cur.freeDeltaMb + safeFree),
                    endDomesticUsedMb = safeEndDom,
                    endFreeUsedMb = safeEndFree,
                    sampleCount = cur.sampleCount + 1
                )
            } else {
                mutable.add(
                    DailyFlowStat(
                        dateKey = dateKey,
                        domesticDeltaMb = safeJump,
                        freeDeltaMb = safeFree,
                        endDomesticUsedMb = safeEndDom,
                        endFreeUsedMb = safeEndFree,
                        sampleCount = 1
                    )
                )
            }
            return mutable.sortedBy { it.dateKey }.takeLast(MAX_DAILY_STATS_DAYS)
        }

        fun backfillDailyStatsFromHistory(history: List<FlowHistoryEntry>): List<DailyFlowStat> {
            var acc = emptyList<DailyFlowStat>()
            for (e in history) {
                if (e.timestampMillis <= 0L) continue
                acc = updateDailyStatsList(
                    existing = acc,
                    dateKey = formatDateKey(e.timestampMillis),
                    stepJumpMb = e.stepJumpMb,
                    stepFreeMb = e.stepFreeMb,
                    endDomesticUsedMb = e.domesticUsedMb,
                    endFreeUsedMb = e.directUsedMb + e.publicFreeUsedMb
                )
            }
            return acc
        }

        fun applyRotatedCredentialsToAccount(
            existing: CarrierAccount,
            updatedCookieRaw: String?,
            updatedTokenRaw: String?,
            clearTelecomV2Flag: Boolean = false
        ): CarrierAccount {
            val cleanCookie = updatedCookieRaw?.trim().orEmpty()
            val cleanToken = updatedTokenRaw?.trim().orEmpty()
            val nextCookie = cleanCookie.ifBlank { existing.cookie }
            val appSuffix = if (existing.carrier == Carrier.UNICOM && existing.token.contains("#")) {
                existing.token.substringAfter("#").trim()
            } else {
                ""
            }
            val nextToken = when {
                cleanToken.isEmpty() -> existing.token
                appSuffix.isNotEmpty() && !cleanToken.contains("#") -> "$cleanToken#$appSuffix"
                else -> cleanToken
            }
            val nextAppId = existing.appId.ifBlank { appSuffix }
            var nextExtraJson = existing.extraJson
            if ((cleanToken.isNotEmpty() || clearTelecomV2Flag) && existing.extraJson.trim().startsWith("{")) {
                runCatching {
                    val obj = JSONObject(existing.extraJson)
                    var touched = false
                    val bareToken = cleanToken.substringBefore("#").trim()
                    if (bareToken.isNotEmpty()) {
                        if (obj.has("token")) {
                            obj.put("token", bareToken)
                            touched = true
                        }
                        if (obj.has("token_online")) {
                            obj.put("token_online", bareToken)
                            touched = true
                        }
                    }
                    if (clearTelecomV2Flag && obj.optBoolean("v2", false)) {
                        obj.put("v2", false)
                        touched = true
                    }
                    if (touched) nextExtraJson = obj.toString()
                }
            }
            return existing.copy(
                cookie = nextCookie,
                token = nextToken,
                appId = nextAppId,
                extraJson = nextExtraJson
            )
        }

        fun shouldAutoRebaseBaseline(baseline: FlowSnapshot, current: FlowSnapshot): Boolean {
            if (baseline.accountId != current.accountId) return false
            if (baseline.items.isEmpty() || current.items.isEmpty()) return false
            // 1. Structural expansion (e.g., partial 4-pack bootstrap replaced by full 95-pack snapshot).
            // Never rebase onto a partial shrinkage where sub-endpoints temporarily dropped items & quota.
            val itemExpansion = current.items.size - baseline.items.size
            val quotaDiffMb = kotlin.math.abs(current.totalQuotaMb - baseline.totalQuotaMb)
            if (itemExpansion >= 5 && quotaDiffMb >= 10_240.0) {
                return true
            }
            // 2. Monthly billing-cycle rollover: item count stays intact and remaining quota replenishes
            // while cumulative usage drops sharply (>= 100 MB drop to < 25% of previous usage).
            val minIntactItems = ((baseline.items.size * 3) / 4).coerceAtLeast(1)
            val itemsIntact = current.items.size >= minIntactItems
            val remainReplenishedOrStable = current.totalRemainMb + 1.0 >= baseline.totalRemainMb ||
                current.domesticRemainMb + 1.0 >= baseline.domesticRemainMb
            val totalRolledOver = baseline.totalUsedMb >= 150.0 &&
                current.totalUsedMb <= baseline.totalUsedMb * 0.25 &&
                (baseline.totalUsedMb - current.totalUsedMb) >= 100.0
            val domesticRolledOver = baseline.domesticUsedMb >= 150.0 &&
                current.domesticUsedMb <= baseline.domesticUsedMb * 0.25 &&
                (baseline.domesticUsedMb - current.domesticUsedMb) >= 100.0
            return itemsIntact && remainReplenishedOrStable && (totalRolledOver || domesticRolledOver)
        }

        private val PRESERVED_EXTRA_KEYS = listOf(
            "mobilePassword", "telecomPassword", "password",
            "token_online", "token", "provinceCode", "cityCode", "v2",
            "deviceId", "deviceCode", "appId", "desmobile", "version", "userId",
            "cmccLoginPath", "cmccUserAgent",
            "mobileH5Gateway", "mobileH5Xk",
            "cmccAppDirect", "cmccAppDeviceId"
        )

        fun mergePreservedCredentialsJson(oldExtraJson: String, newExtraJson: String): String {
            val cleanOld = oldExtraJson.trim()
            val cleanNew = newExtraJson.trim()
            if (!cleanOld.startsWith("{")) return newExtraJson
            val oldObj = runCatching { JSONObject(cleanOld) }.getOrNull() ?: return newExtraJson
            if (cleanNew.isEmpty()) return oldExtraJson
            if (!cleanNew.startsWith("{")) return newExtraJson
            val newObj = runCatching { JSONObject(cleanNew) }.getOrNull() ?: return newExtraJson
            val isSwitchingAwayFromH5Gateway = newObj.has("deviceId") ||
                newObj.has("cmccLoginPath") ||
                newObj.optBoolean("cmccAppDirect", false) ||
                (newObj.has("mobileH5Gateway") && !newObj.optBoolean("mobileH5Gateway", false))
            val isSwitchingAwayFromAppDirect = newObj.has("deviceId") ||
                newObj.has("cmccLoginPath") ||
                newObj.optBoolean("mobileH5Gateway", false) ||
                (newObj.has("cmccAppDirect") && !newObj.optBoolean("cmccAppDirect", false))
            var modified = false
            for (key in PRESERVED_EXTRA_KEYS) {
                if (isSwitchingAwayFromH5Gateway && (key == "mobileH5Gateway" || key == "mobileH5Xk")) {
                    continue
                }
                if (isSwitchingAwayFromAppDirect && (key == "cmccAppDirect" || key == "cmccAppDeviceId")) {
                    continue
                }
                if (!newObj.has(key) && oldObj.has(key)) {
                    if (key == "v2" || key == "mobileH5Gateway" || key == "cmccAppDirect") {
                        newObj.put(key, oldObj.optBoolean(key, false))
                        modified = true
                    } else {
                        val oldVal = oldObj.optString(key, "").trim()
                        if (oldVal.isNotEmpty()) {
                            newObj.put(key, oldVal)
                            modified = true
                        }
                    }
                }
            }
            return if (modified) newObj.toString() else newExtraJson
        }

        private val INVALID_PLAN_NAMES = setOf("未知", "等待查询", "中国移动套餐", "中国联通套餐", "中国电信套餐")
        private const val PREFS_NAME = "ios_flow_monitor_storage"
        private const val KEY_ACCOUNTS = "accounts_json"
        private const val KEY_ACTIVE_ACCOUNT_ID = "active_account_id"
        private const val KEY_BASELINE_SNAPSHOT = "baseline_snapshot_json"
        private const val KEY_PREVIOUS_SNAPSHOT = "previous_snapshot_json"
        private const val KEY_LATEST_SNAPSHOT = "latest_snapshot_json"
        private const val KEY_SNAPSHOTS_BY_ACCOUNT = "snapshots_by_account_json"
        private const val KEY_SETTINGS = "monitor_settings_json"
        private const val KEY_DIAGNOSTIC_LOG = "last_diagnostic_log"
        private const val KEY_HISTORY_MAP = "flow_history_map_json"
        private const val KEY_POLL_COUNTS = "flow_poll_counts_json"
        private const val KEY_OVERLAY_DESIRED = "overlay_desired_running"
        private const val KEY_SPEED_HISTORY = "speed_history_json"
        private const val KEY_KEEP_ALIVE_STATS = "keep_alive_stats_json"
        private const val KEY_CATEGORY_OVERRIDES = "pkg_category_overrides_json"
        private const val KEY_DAILY_STATS_MAP = "daily_flow_stats_map_json"
        private const val KEY_LAST_ERROR_MAP = "last_error_by_account_json"
        private const val KEY_REQUEST_CACHE_LOGS = "request_cache_logs_json"
        private const val KEY_ERROR_CACHE_LOGS = "error_cache_logs_json"
        private const val KEY_DAILY_SIGN_DATE_MAP = "daily_sign_date_map_json"
        private const val KEY_LAST_AUTO_RESET_DATE = "last_auto_reset_date_key"
        private const val MAX_HISTORY_PER_ACCOUNT = 60
        private const val MAX_CACHE_LOG_ENTRIES = 30
        private const val MAX_DAILY_STATS_DAYS = 35
        const val MAX_PLAUSIBLE_SINGLE_POLL_JUMP_MB = 20_480.0
        const val MAX_PLAUSIBLE_SINGLE_POLL_FREE_MB = 51_200.0
        private const val MAX_SPEED_HISTORY = 15
        private const val MAX_LOG_LENGTH = 16 * 1024

        @Volatile
        private var instance: FlowStorage? = null

        fun getInstance(context: Context): FlowStorage {
            instance?.let { return it }
            var newlyCreated: FlowStorage? = null
            val resolved = synchronized(this) {
                instance ?: FlowStorage(context.applicationContext).also {
                    instance = it
                    newlyCreated = it
                }
            }
            if (newlyCreated != null) {
                runCatching {
                    com.iosflow.monitor.service.KeepAliveScheduler.ensureScheduled(
                        context.applicationContext,
                        storageOverride = resolved
                    )
                }
            }
            return resolved
        }
    }
}
