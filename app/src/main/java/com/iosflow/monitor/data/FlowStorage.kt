package com.iosflow.monitor.data

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import com.iosflow.monitor.model.AccountKeepAliveStats
import com.iosflow.monitor.model.AlertMode
import com.iosflow.monitor.model.AuthMode
import com.iosflow.monitor.model.BucketCategory
import com.iosflow.monitor.model.CachedLogEntry
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.model.CustomServiceLink
import com.iosflow.monitor.model.DailyFlowStat
import com.iosflow.monitor.model.FlowHistoryEntry
import com.iosflow.monitor.model.FlowSnapshot
import com.iosflow.monitor.model.MonitorSettings
import com.iosflow.monitor.model.SharedCardUsage
import com.iosflow.monitor.model.SpeedTestRecord
import com.iosflow.monitor.model.SubPackageItem
import com.iosflow.monitor.model.ThemePreference
import com.iosflow.monitor.network.HttpClientProvider
import com.iosflow.monitor.network.MultiCarrierRepository
import com.iosflow.monitor.service.QuickMonitorTileService
import com.iosflow.monitor.ui.theme.ThemePackCatalog
import com.iosflow.monitor.widget.FlowAppWidgetProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.max

class FlowStorage private constructor(context: Context) {

    private val appContext: Context = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val lock = Any()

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
        runCatching {
            com.iosflow.monitor.service.KeepAliveScheduler.ensureScheduled(context.applicationContext)
        }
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
            prefs.edit()
                .remove(KEY_REQUEST_CACHE_LOGS)
                .remove(KEY_ERROR_CACHE_LOGS)
                .remove(KEY_DIAGNOSTIC_LOG)
                .apply()
        }
    }

    fun hasSignedInOnDate(accountId: String, dateKey: String): Boolean {
        if (accountId.isBlank() || dateKey.isBlank()) return false
        synchronized(lock) {
            return parseSignDateMap(prefs.getString(KEY_DAILY_SIGN_DATE_MAP, null))[accountId] == dateKey
        }
    }

    fun markSignedInOnDate(accountId: String, dateKey: String) {
        if (accountId.isBlank() || dateKey.isBlank()) return
        synchronized(lock) {
            val map = parseSignDateMap(prefs.getString(KEY_DAILY_SIGN_DATE_MAP, null)).toMutableMap()
            map[accountId] = dateKey
            val root = JSONObject()
            map.forEach { (k, v) -> root.put(k, v) }
            prefs.edit().putString(KEY_DAILY_SIGN_DATE_MAP, root.toString()).apply()
        }
    }

    fun clearDailySignMarks() {
        synchronized(lock) {
            prefs.edit().remove(KEY_DAILY_SIGN_DATE_MAP).apply()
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
                prefs.edit().putString(KEY_ACTIVE_ACCOUNT_ID, account.id).apply()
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
                prefs.edit().putString(KEY_ACTIVE_ACCOUNT_ID, nextId).apply()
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
                prefs.edit().putString(KEY_ACTIVE_ACCOUNT_ID, id).apply()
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
                persistSnapshot(KEY_BASELINE_SNAPSHOT, newBaseline)
                persistSnapshot(KEY_PREVIOUS_SNAPSHOT, newPrevious)
                persistSnapshot(KEY_LATEST_SNAPSHOT, finalSnapshot)
            }

            // Record poll count + timeline entry (max 60 per account)
            val nextPollCount = (_pollCountByAccount.value[finalSnapshot.accountId] ?: 0) + 1
            val nextCounts = _pollCountByAccount.value.toMutableMap().apply {
                put(finalSnapshot.accountId, nextPollCount)
            }
            val rawStepJump = if (!resetBaseline && !autoRebase && newPrevious.accountId == finalSnapshot.accountId && newPrevious !== finalSnapshot) {
                max(0.0, finalSnapshot.domesticUsedMb - newPrevious.domesticUsedMb)
            } else 0.0
            val rawStepFree = if (!resetBaseline && !autoRebase && newPrevious.accountId == finalSnapshot.accountId && newPrevious !== finalSnapshot) {
                max(0.0, (finalSnapshot.directUsedMb - newPrevious.directUsedMb) +
                    (finalSnapshot.publicFreeUsedMb - newPrevious.publicFreeUsedMb))
            } else 0.0
            val stepJump = sanitizeSinglePollStepDelta(rawStepJump, MAX_PLAUSIBLE_SINGLE_POLL_JUMP_MB)
            val stepFree = sanitizeSinglePollStepDelta(rawStepFree, MAX_PLAUSIBLE_SINGLE_POLL_FREE_MB)
            val totalJump = max(0.0, finalSnapshot.domesticUsedMb - newBaseline.domesticUsedMb)
            val totalFree = max(
                0.0,
                (finalSnapshot.directUsedMb - newBaseline.directUsedMb) +
                    (finalSnapshot.publicFreeUsedMb - newBaseline.publicFreeUsedMb)
            )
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
            val isSsoRenew = shouldCountSnapshotAsSsoRenewal(finalSnapshot.rawSummary, finalSnapshot.updatedCookie)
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
            persistSnapshot(KEY_BASELINE_SNAPSHOT, latest)
            persistSnapshot(KEY_PREVIOUS_SNAPSHOT, latest)
            val nextBaseMap = _baselineByAccount.value.toMutableMap().apply { put(latest.accountId, latest) }
            val nextPrevMap = _previousByAccount.value.toMutableMap().apply { put(latest.accountId, latest) }
            _baselineByAccount.value = nextBaseMap
            _previousByAccount.value = nextPrevMap
            persistSnapshotsByAccount(nextBaseMap, nextPrevMap, _latestByAccount.value)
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
        prefs.edit().putString(KEY_DIAGNOSTIC_LOG, trimmed).apply()
    }

    fun setOverlayRunning(running: Boolean) {
        _isOverlayRunning.value = running
    }

    fun setOverlayDesired(desired: Boolean) {
        prefs.edit().putBoolean(KEY_OVERLAY_DESIRED, desired).apply()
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

    fun isOverlayDesired(): Boolean {
        return prefs.getBoolean(KEY_OVERLAY_DESIRED, false)
    }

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
            prefs.edit().remove(KEY_SPEED_HISTORY).apply()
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
        val (accs, curSettings) = synchronized(lock) { _accounts.value to _settings.value }
        return BackupCodec.encodeClipboardPayload(accs, curSettings, includeSecrets)
    }

    fun exportBackupPrettyJson(includeSecrets: Boolean = true): String {
        val (accs, curSettings) = synchronized(lock) { _accounts.value to _settings.value }
        return BackupCodec.buildBackupJson(accs, curSettings, includeSecrets).toString(2)
    }

    fun importBackupPayload(raw: String): Result<Int> {
        return runCatching {
            val decoded = BackupCodec.decodeBackup(raw)
                ?: throw IllegalArgumentException("备份格式无法识别或已损坏")
            val (importedAccounts, importedSettings) = decoded
            synchronized(lock) {
                val merged = _accounts.value.toMutableList()
                val touchedIds = mutableSetOf<String>()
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
                    prefs.edit().putString(KEY_ACTIVE_ACCOUNT_ID, merged.first().id).apply()
                }
                if (importedSettings != null) {
                    val preserved = importedSettings.copy(
                        disclaimerAccepted = true,
                        webhookUrl = if (importedSettings.webhookUrl == BackupCodec.MASKED_SECRET) {
                            _settings.value.webhookUrl
                        } else {
                            importedSettings.webhookUrl
                        }
                    )
                    _settings.value = preserved
                    persistSettings(preserved)
                    applyRuntimeSettingsPolicies(preserved)
                }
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
        persistSnapshot(KEY_BASELINE_SNAPSHOT, nextBase)
        persistSnapshot(KEY_PREVIOUS_SNAPSHOT, nextPrev)
        persistSnapshot(KEY_LATEST_SNAPSHOT, nextLatest)
    }

    private fun clearSnapshotsLocked() {
        _baselineSnapshot.value = null
        _previousSnapshot.value = null
        _latestSnapshot.value = null
        prefs.edit()
            .remove(KEY_BASELINE_SNAPSHOT)
            .remove(KEY_PREVIOUS_SNAPSHOT)
            .remove(KEY_LATEST_SNAPSHOT)
            .apply()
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
        prefs.edit().putString(key, arr.toString()).apply()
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
        prefs.edit().putString(KEY_LAST_ERROR_MAP, root.toString()).apply()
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
        prefs.edit().putString(KEY_CATEGORY_OVERRIDES, root.toString()).apply()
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
        val root = JSONObject()
        map.forEach { (accId, st) ->
            root.put(
                accId,
                JSONObject().apply {
                    put("ss", st.sessionStartMillis)
                    put("ls", st.lastSuccessMillis)
                    put("lh", st.lastHeartbeatMillis)
                    put("sr", st.ssoRenewCount)
                    put("wh", st.webViewHealCount)
                    put("bh", st.bgHeartbeatCount)
                    put("cs", st.consecutiveSuccessCount)
                    put("lc", st.lastChannel)
                }
            )
        }
        prefs.edit().putString(KEY_KEEP_ALIVE_STATS, root.toString()).apply()
    }

    private fun parseKeepAliveStats(raw: String): Map<String, AccountKeepAliveStats> {
        return runCatching {
            val root = JSONObject(raw)
            val out = mutableMapOf<String, AccountKeepAliveStats>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val accId = keys.next()
                val o = root.optJSONObject(accId) ?: continue
                out[accId] = AccountKeepAliveStats(
                    accountId = accId,
                    sessionStartMillis = o.optLong("ss", 0L),
                    lastSuccessMillis = o.optLong("ls", 0L),
                    lastHeartbeatMillis = o.optLong("lh", 0L),
                    ssoRenewCount = o.optInt("sr", 0),
                    webViewHealCount = o.optInt("wh", 0),
                    bgHeartbeatCount = o.optInt("bh", 0),
                    consecutiveSuccessCount = o.optInt("cs", 0),
                    lastChannel = o.optString("lc", "")
                )
            }
            out
        }.getOrDefault(emptyMap())
    }

    private fun persistSpeedHistory(list: List<SpeedTestRecord>) {
        val arr = JSONArray()
        for (r in list) {
            arr.put(
                JSONObject().apply {
                    put("ts", r.timestampMillis)
                    put("node", r.nodeName)
                    put("dl", safeDouble(r.downloadMbps))
                    put("ul", safeDouble(r.uploadMbps))
                    put("ping", r.pingMs)
                    put("used", safeDouble(r.usedMb))
                    put("ip", r.exitIp)
                }
            )
        }
        prefs.edit().putString(KEY_SPEED_HISTORY, arr.toString()).apply()
    }

    private fun parseSpeedHistory(raw: String): List<SpeedTestRecord> {
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    add(
                        SpeedTestRecord(
                            timestampMillis = o.optLong("ts", 0L),
                            nodeName = o.optString("node", ""),
                            downloadMbps = safeDouble(o.optDouble("dl", 0.0)),
                            uploadMbps = safeDouble(o.optDouble("ul", 0.0)),
                            pingMs = o.optInt("ping", 0),
                            usedMb = safeDouble(o.optDouble("used", 0.0)),
                            exitIp = o.optString("ip", "")
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun persistSnapshotsByAccount(
        baseMap: Map<String, FlowSnapshot>,
        prevMap: Map<String, FlowSnapshot>,
        latestMap: Map<String, FlowSnapshot>
    ) {
        val allIds = (baseMap.keys + prevMap.keys + latestMap.keys).distinct()
        val root = JSONObject()
        for (accId in allIds) {
            val bucket = JSONObject()
            baseMap[accId]?.let { bucket.put("base", snapshotToJson(it)) }
            prevMap[accId]?.let { bucket.put("prev", snapshotToJson(it)) }
            latestMap[accId]?.let { bucket.put("latest", snapshotToJson(it)) }
            if (bucket.length() > 0) {
                root.put(accId, bucket)
            }
        }
        prefs.edit().putString(KEY_SNAPSHOTS_BY_ACCOUNT, root.toString()).apply()
    }

    private fun parseSnapshotsByAccount(
        raw: String
    ): Triple<MutableMap<String, FlowSnapshot>, MutableMap<String, FlowSnapshot>, MutableMap<String, FlowSnapshot>> {
        val baseMap = mutableMapOf<String, FlowSnapshot>()
        val prevMap = mutableMapOf<String, FlowSnapshot>()
        val latestMap = mutableMapOf<String, FlowSnapshot>()
        runCatching {
            val root = JSONObject(raw)
            val keys = root.keys()
            while (keys.hasNext()) {
                val accId = keys.next()
                val bucket = root.optJSONObject(accId) ?: continue
                bucket.optJSONObject("base")?.toString()?.let(::parseSnapshot)?.let { baseMap[accId] = it }
                bucket.optJSONObject("prev")?.toString()?.let(::parseSnapshot)?.let { prevMap[accId] = it }
                bucket.optJSONObject("latest")?.toString()?.let(::parseSnapshot)?.let { latestMap[accId] = it }
            }
        }
        return Triple(baseMap, prevMap, latestMap)
    }

    private fun persistAccounts(list: List<CarrierAccount>) {
        val arr = JSONArray()
        for (acc in list) {
            arr.put(accountToJson(acc))
        }
        prefs.edit().putString(KEY_ACCOUNTS, arr.toString()).apply()
    }

    private fun persistSnapshot(key: String, snapshot: FlowSnapshot?) {
        val editor = prefs.edit()
        if (snapshot == null) {
            editor.remove(key)
        } else {
            editor.putString(key, snapshotToJson(snapshot).toString())
        }
        editor.apply()
    }

    private fun settingsToJson(s: MonitorSettings): JSONObject = BackupCodec.settingsToJson(s)

    private fun persistSettings(s: MonitorSettings) {
        prefs.edit().putString(KEY_SETTINGS, settingsToJson(s).toString()).apply()
    }

    private fun persistHistoryAndCounts(
        historyMap: Map<String, List<FlowHistoryEntry>>,
        countsMap: Map<String, Int>
    ) {
        val histRoot = JSONObject()
        historyMap.forEach { (accId, list) ->
            val arr = JSONArray()
            for (e in list) {
                arr.put(
                    JSONObject().apply {
                        put("ts", e.timestampMillis)
                        put("tu", safeDouble(e.totalUsedMb))
                        put("du", safeDouble(e.domesticUsedMb))
                        put("ru", safeDouble(e.directUsedMb))
                        put("pu", safeDouble(e.publicFreeUsedMb))
                        put("sj", safeDouble(e.stepJumpMb))
                        put("sf", safeDouble(e.stepFreeMb))
                        put("tj", safeDouble(e.totalJumpMb))
                        put("tf", safeDouble(e.totalFreeMb))
                        put("pi", e.pollIndex)
                    }
                )
            }
            histRoot.put(accId, arr)
        }
        val countsRoot = JSONObject()
        countsMap.forEach { (accId, cnt) -> countsRoot.put(accId, cnt) }
        prefs.edit()
            .putString(KEY_HISTORY_MAP, histRoot.toString())
            .putString(KEY_POLL_COUNTS, countsRoot.toString())
            .apply()
    }

    private fun parseHistoryMap(raw: String): Map<String, List<FlowHistoryEntry>> {
        return runCatching {
            val root = JSONObject(raw)
            val result = mutableMapOf<String, List<FlowHistoryEntry>>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val accId = keys.next()
                val arr = root.optJSONArray(accId) ?: continue
                val list = buildList(arr.length()) {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        add(
                            FlowHistoryEntry(
                                timestampMillis = o.optLong("ts", 0L),
                                totalUsedMb = safeDouble(o.optDouble("tu", 0.0)),
                                domesticUsedMb = safeDouble(o.optDouble("du", 0.0)),
                                directUsedMb = safeDouble(o.optDouble("ru", 0.0)),
                                publicFreeUsedMb = safeDouble(o.optDouble("pu", 0.0)),
                                stepJumpMb = safeDouble(o.optDouble("sj", 0.0)),
                                stepFreeMb = safeDouble(o.optDouble("sf", 0.0)),
                                totalJumpMb = safeDouble(o.optDouble("tj", 0.0)),
                                totalFreeMb = safeDouble(o.optDouble("tf", 0.0)),
                                pollIndex = o.optInt("pi", i + 1)
                            )
                        )
                    }
                }
                result[accId] = list
            }
            result
        }.getOrDefault(emptyMap())
    }

    private fun parsePollCounts(raw: String): Map<String, Int> {
        return runCatching {
            val root = JSONObject(raw)
            val result = mutableMapOf<String, Int>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val accId = keys.next()
                result[accId] = root.optInt(accId, 0)
            }
            result
        }.getOrDefault(emptyMap())
    }

    private fun persistDailyStats(dailyMap: Map<String, List<DailyFlowStat>>) {
        val root = JSONObject()
        dailyMap.forEach { (accId, list) ->
            val arr = JSONArray()
            for (d in list) {
                arr.put(
                    JSONObject().apply {
                        put("dk", d.dateKey)
                        put("dd", safeDouble(d.domesticDeltaMb))
                        put("fd", safeDouble(d.freeDeltaMb))
                        put("ed", safeDouble(d.endDomesticUsedMb))
                        put("ef", safeDouble(d.endFreeUsedMb))
                        put("sc", d.sampleCount)
                    }
                )
            }
            root.put(accId, arr)
        }
        prefs.edit().putString(KEY_DAILY_STATS_MAP, root.toString()).apply()
    }

    private fun parseDailyStatsMap(raw: String): Map<String, List<DailyFlowStat>> {
        return runCatching {
            val root = JSONObject(raw)
            val result = mutableMapOf<String, List<DailyFlowStat>>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val accId = keys.next()
                val arr = root.optJSONArray(accId) ?: continue
                val list = buildList(arr.length()) {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val dk = o.optString("dk", "")
                        if (dk.isNotBlank()) {
                            add(
                                DailyFlowStat(
                                    dateKey = dk,
                                    domesticDeltaMb = safeDouble(o.optDouble("dd", 0.0)),
                                    freeDeltaMb = safeDouble(o.optDouble("fd", 0.0)),
                                    endDomesticUsedMb = safeDouble(o.optDouble("ed", 0.0)),
                                    endFreeUsedMb = safeDouble(o.optDouble("ef", 0.0)),
                                    sampleCount = o.optInt("sc", 1)
                                )
                            )
                        }
                    }
                }
                result[accId] = list
            }
            result
        }.getOrDefault(emptyMap())
    }

    private fun accountToJson(acc: CarrierAccount): JSONObject = BackupCodec.accountToJson(acc)

    private fun parseAccounts(raw: String): List<CarrierAccount> = BackupCodec.parseAccounts(raw)

    private fun snapshotToJson(s: FlowSnapshot): JSONObject = JSONObject().apply {
        put("accountId", s.accountId)
        put("carrier", s.carrier.name)
        put("packageName", s.packageName)
        put("queryTimeMillis", s.queryTimeMillis)
        put("totalUsedMb", safeDouble(s.totalUsedMb))
        put("totalRemainMb", safeDouble(s.totalRemainMb))
        put("totalQuotaMb", safeDouble(s.totalQuotaMb))
        put("domesticUsedMb", safeDouble(s.domesticUsedMb))
        put("domesticRemainMb", safeDouble(s.domesticRemainMb))
        put("directUsedMb", safeDouble(s.directUsedMb))
        put("directRemainMb", safeDouble(s.directRemainMb))
        put("publicFreeUsedMb", safeDouble(s.publicFreeUsedMb))
        put("updatedCookie", s.updatedCookie ?: JSONObject.NULL)
        put("rawSummary", s.rawSummary)
        put("balanceText", s.balanceText)
        put("voiceText", s.voiceText)
        put("pointsText", s.pointsText)
        put("networkMetaText", s.networkMetaText)
        val itemsArr = JSONArray()
        for (item in s.items) {
            val sharedArr = JSONArray()
            for (sc in item.sharedCards) {
                sharedArr.put(
                    JSONObject().apply {
                        put("label", sc.label)
                        put("usedMb", safeDouble(sc.usedMb))
                    }
                )
            }
            itemsArr.put(
                JSONObject().apply {
                    put("title", item.title)
                    put("category", item.category.name)
                    put("usedMb", safeDouble(item.usedMb))
                    put("remainMb", safeDouble(item.remainMb))
                    put("totalMb", safeDouble(item.totalMb))
                    put("isUnlimited", item.isUnlimited)
                    put("endDate", item.endDate)
                    put("isUnshared", item.isUnshared)
                    put("sharedCards", sharedArr)
                    if (item.carryOverTotalMb >= 0.0) {
                        put("carryOverUsedMb", safeDouble(item.carryOverUsedMb))
                        put("carryOverRemainMb", safeDouble(item.carryOverRemainMb))
                        put("carryOverTotalMb", safeDouble(item.carryOverTotalMb))
                    }
                    item.originalCategory?.let { put("origCategory", it.name) }
                }
            )
        }
        put("items", itemsArr)
    }

    private fun parseSnapshot(raw: String): FlowSnapshot? {
        return try {
            val obj = JSONObject(raw)
            val accountId = obj.optString("accountId", "")
            if (accountId.isBlank()) return null

            val itemsArr = obj.optJSONArray("items") ?: JSONArray()
            val rawItems = buildList(itemsArr.length()) {
                for (i in 0 until itemsArr.length()) {
                    val itemObj = itemsArr.optJSONObject(i) ?: continue
                    val sharedArr = itemObj.optJSONArray("sharedCards")
                    val sharedCards = if (sharedArr != null) {
                        buildList(sharedArr.length()) {
                            for (j in 0 until sharedArr.length()) {
                                val scObj = sharedArr.optJSONObject(j) ?: continue
                                val lbl = scObj.optString("label", "")
                                if (lbl.isNotBlank()) {
                                    add(
                                        SharedCardUsage(
                                            label = lbl,
                                            usedMb = safeDouble(scObj.optDouble("usedMb", 0.0))
                                        )
                                    )
                                }
                            }
                        }
                    } else {
                        emptyList()
                    }
                    val origCategory = itemObj.optString("origCategory", "")
                        .takeIf { it.isNotBlank() }
                        ?.let { enumValueOrDefault(it, BucketCategory.DOMESTIC) }
                    add(
                        SubPackageItem(
                            title = itemObj.optString("title", ""),
                            category = enumValueOrDefault(itemObj.optString("category"), BucketCategory.DOMESTIC),
                            usedMb = safeDouble(itemObj.optDouble("usedMb", 0.0)),
                            remainMb = safeDouble(itemObj.optDouble("remainMb", 0.0)),
                            totalMb = safeDouble(itemObj.optDouble("totalMb", 0.0)),
                            isUnlimited = itemObj.optBoolean("isUnlimited", false),
                            endDate = itemObj.optString("endDate", ""),
                            isUnshared = itemObj.optBoolean("isUnshared", false),
                            sharedCards = sharedCards,
                            carryOverUsedMb = itemObj.optDouble("carryOverUsedMb", -1.0),
                            carryOverRemainMb = itemObj.optDouble("carryOverRemainMb", -1.0),
                            carryOverTotalMb = itemObj.optDouble("carryOverTotalMb", -1.0),
                            originalCategory = origCategory
                        )
                    )
                }
            }

            val updatedCookie = if (obj.has("updatedCookie") && !obj.isNull("updatedCookie")) {
                obj.optString("updatedCookie", "").takeIf { it.isNotEmpty() }
            } else {
                null
            }

            val rawSnapshot = FlowSnapshot(
                accountId = accountId,
                carrier = enumValueOrDefault(obj.optString("carrier"), Carrier.UNICOM),
                packageName = obj.optString("packageName", ""),
                queryTimeMillis = obj.optLong("queryTimeMillis", 0L),
                totalUsedMb = safeDouble(obj.optDouble("totalUsedMb", 0.0)),
                totalRemainMb = safeDouble(obj.optDouble("totalRemainMb", 0.0)),
                totalQuotaMb = safeDouble(obj.optDouble("totalQuotaMb", 0.0)),
                domesticUsedMb = safeDouble(obj.optDouble("domesticUsedMb", 0.0)),
                domesticRemainMb = safeDouble(obj.optDouble("domesticRemainMb", 0.0)),
                directUsedMb = safeDouble(obj.optDouble("directUsedMb", 0.0)),
                directRemainMb = safeDouble(obj.optDouble("directRemainMb", 0.0)),
                publicFreeUsedMb = safeDouble(obj.optDouble("publicFreeUsedMb", 0.0)),
                items = rawItems,
                updatedCookie = updatedCookie,
                rawSummary = obj.optString("rawSummary", ""),
                balanceText = obj.optString("balanceText", "-"),
                voiceText = obj.optString("voiceText", "-"),
                pointsText = obj.optString("pointsText", "-"),
                networkMetaText = obj.optString("networkMetaText", "")
            )
            FlowCalculator.sanitizeSnapshotNonTrafficItems(rawSnapshot)
        } catch (_: Exception) {
            null
        }
    }

    private fun parseSettings(raw: String): MonitorSettings = BackupCodec.parseSettings(raw)

    private fun safeDouble(value: Double): Double =
        if (value.isNaN() || value.isInfinite()) 0.0 else value

    private inline fun <reified T : Enum<T>> enumValueOrDefault(name: String?, default: T): T {
        if (name.isNullOrBlank()) return default
        return try {
            enumValueOf<T>(name)
        } catch (_: IllegalArgumentException) {
            default
        }
    }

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

        fun formatDateKey(timestampMillis: Long): String {
            val ts = if (timestampMillis > 0L) timestampMillis else System.currentTimeMillis()
            return java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(ts))
        }

        fun sanitizeSinglePollStepDelta(rawMb: Double, maxPlausibleMb: Double): Double {
            if (rawMb.isNaN() || rawMb.isInfinite() || rawMb <= 0.0 || rawMb >= maxPlausibleMb) return 0.0
            return rawMb
        }

        fun shouldCountSnapshotAsSsoRenewal(rawSummary: String, updatedCookie: String?): Boolean {
            return rawSummary.contains("[SSO续期]") ||
                rawSummary.contains("[WebView自愈]") ||
                rawSummary.contains("[蜂窝免密自愈]") ||
                (rawSummary.contains("App长效") && !updatedCookie.isNullOrBlank())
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
            val itemCountDiff = kotlin.math.abs(current.items.size - baseline.items.size)
            val quotaDiffMb = kotlin.math.abs(current.totalQuotaMb - baseline.totalQuotaMb)
            return itemCountDiff >= 5 && quotaDiffMb >= 10_240.0
        }

        private val PRESERVED_EXTRA_KEYS = listOf(
            "mobilePassword", "telecomPassword", "password",
            "token_online", "token", "provinceCode", "cityCode", "v2",
            "deviceId", "cmccLoginPath", "cmccUserAgent",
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
            var modified = false
            for (key in PRESERVED_EXTRA_KEYS) {
                if (isSwitchingAwayFromH5Gateway && (key == "mobileH5Gateway" || key == "mobileH5Xk")) {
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
            return instance ?: synchronized(this) {
                instance ?: FlowStorage(context.applicationContext).also { instance = it }
            }
        }
    }
}

internal object BackupCodec {
    const val BACKUP_PREFIX = "2TS_BACKUP_V2:"
    const val MASKED_SECRET = "[MASKED]"

    fun encodeClipboardPayload(
        accounts: List<CarrierAccount>,
        settings: MonitorSettings,
        includeSecrets: Boolean = true
    ): String {
        val raw = buildBackupJson(accounts, settings, includeSecrets).toString()
        val encoded = java.util.Base64.getEncoder().encodeToString(raw.toByteArray(Charsets.UTF_8))
        return "$BACKUP_PREFIX$encoded"
    }

    fun buildBackupJson(
        accounts: List<CarrierAccount>,
        settings: MonitorSettings,
        includeSecrets: Boolean = true
    ): JSONObject {
        val accArray = JSONArray()
        for (acc in accounts) {
            val sanitized = if (includeSecrets) acc else maskAccountSecrets(acc)
            accArray.put(accountToJson(sanitized))
        }
        val exportSettings = if (includeSecrets || settings.webhookUrl.isBlank()) {
            settings
        } else {
            settings.copy(webhookUrl = MASKED_SECRET)
        }
        return JSONObject().apply {
            put("schema", 2)
            put("app", "2TS")
            put("exportedAt", System.currentTimeMillis())
            put("includeSecrets", includeSecrets)
            put("settings", settingsToJson(exportSettings))
            put("accounts", accArray)
        }
    }

    fun decodeBackup(raw: String): Pair<List<CarrierAccount>, MonitorSettings?>? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val jsonText = if (trimmed.startsWith(BACKUP_PREFIX)) {
            val payload = trimmed.removePrefix(BACKUP_PREFIX).trim()
            runCatching {
                String(java.util.Base64.getDecoder().decode(payload), Charsets.UTF_8)
            }.getOrNull() ?: return null
        } else {
            trimmed
        }
        return runCatching {
            val root = JSONObject(jsonText)
            val accArr = root.optJSONArray("accounts") ?: return null
            val accounts = parseAccounts(accArr.toString())
            val settingsObj = root.optJSONObject("settings")
            val parsedSettings = settingsObj?.let { parseSettings(it.toString()) }
            accounts to parsedSettings
        }.getOrNull()
    }

    fun isMaskedAccount(acc: CarrierAccount): Boolean {
        return acc.cookie == MASKED_SECRET ||
            acc.token == MASKED_SECRET ||
            acc.appId == MASKED_SECRET ||
            acc.phone == MASKED_SECRET ||
            acc.phone.contains("****") ||
            acc.extraJson.contains(MASKED_SECRET)
    }

    fun buildRestorePreviewMessage(raw: String): String? {
        val (accounts, parsedSettings) = decodeBackup(raw) ?: return null
        val credentialAccounts = accounts.filterNot { isMaskedAccount(it) }
        if (credentialAccounts.isEmpty()) {
            if (parsedSettings == null) return null
            return "识别到脱敏配置分享：仅恢复悬浮窗样式、阈值与月结日配置（自动跳过不含密钥的脱敏账号，本机现有账号不受影响）。"
        }
        val summary = credentialAccounts.groupingBy { it.carrier.shortName }.eachCount().entries
            .joinToString("、") { "${it.key}×${it.value}" }
        return "识别到完整备份：包含 ${credentialAccounts.size} 个账号（$summary）" +
            (if (parsedSettings != null) "及监控配置" else "") +
            "。\n相同手机号的账号将自动合并更新，其余本机账号保留。"
    }

    private fun maskAccountSecrets(acc: CarrierAccount): CarrierAccount {
        val maskedExtra = if (acc.extraJson.trim().startsWith("{")) {
            runCatching {
                val obj = JSONObject(acc.extraJson)
                if (obj.has("mobilePassword")) obj.put("mobilePassword", MASKED_SECRET)
                if (obj.has("telecomPassword")) obj.put("telecomPassword", MASKED_SECRET)
                if (obj.has("password")) obj.put("password", MASKED_SECRET)
                if (obj.has("token")) obj.put("token", MASKED_SECRET)
                if (obj.has("token_online")) obj.put("token_online", MASKED_SECRET)
                if (obj.has("mobileH5Xk")) obj.put("mobileH5Xk", MASKED_SECRET)
                if (obj.has("xk")) obj.put("xk", MASKED_SECRET)
                if (obj.has("cellNum")) obj.put("cellNum", MASKED_SECRET)
                obj.toString()
            }.getOrDefault(acc.extraJson)
        } else {
            acc.extraJson
        }
        val maskedPhone = when {
            acc.phone.length >= 7 -> "${acc.phone.take(3)}****${acc.phone.takeLast(4)}"
            acc.phone.isNotBlank() -> MASKED_SECRET
            else -> ""
        }
        return acc.copy(
            phone = maskedPhone,
            cookie = if (acc.cookie.isNotBlank()) MASKED_SECRET else "",
            token = if (acc.token.isNotBlank()) MASKED_SECRET else "",
            appId = if (acc.appId.isNotBlank()) MASKED_SECRET else "",
            extraJson = maskedExtra
        )
    }

    fun accountToJson(acc: CarrierAccount): JSONObject = JSONObject().apply {
        put("id", acc.id)
        put("name", acc.name)
        put("carrier", acc.carrier.name)
        put("authMode", acc.authMode.name)
        put("phone", acc.phone)
        put("cookie", acc.cookie)
        put("token", acc.token)
        put("appId", acc.appId)
        put("extraJson", acc.extraJson)
        put("lastRefreshTime", acc.lastRefreshTime)
        put("statusNote", acc.statusNote)
    }

    fun parseAccounts(raw: String): List<CarrierAccount> {
        return try {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "")
                    if (id.isBlank()) continue
                    add(
                        CarrierAccount(
                            id = id,
                            name = obj.optString("name", ""),
                            carrier = enumOrDefault(obj.optString("carrier"), Carrier.UNICOM),
                            authMode = enumOrDefault(obj.optString("authMode"), AuthMode.MANUAL_COOKIE),
                            phone = obj.optString("phone", ""),
                            cookie = obj.optString("cookie", ""),
                            token = obj.optString("token", ""),
                            appId = obj.optString("appId", ""),
                            extraJson = obj.optString("extraJson", ""),
                            lastRefreshTime = obj.optLong("lastRefreshTime", 0L),
                            statusNote = obj.optString("statusNote", "")
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun settingsToJson(s: MonitorSettings): JSONObject = JSONObject().apply {
        put("refreshIntervalSec", s.refreshIntervalSec)
        put("touchThrough", s.touchThrough)
        put("compactOverlay", s.compactOverlay)
        put("floatX", s.floatX)
        put("floatY", s.floatY)
        put("alertThresholdMb", if (s.alertThresholdMb.isNaN() || s.alertThresholdMb.isInfinite()) 0.0 else s.alertThresholdMb)
        put("alertMode", s.alertMode.name)
        put("rootAutoDisableData", s.rootAutoDisableData)
        put("hideFromRecents", s.hideFromRecents)
        put("themePreference", s.themePreference.name)
        put("disclaimerAccepted", s.disclaimerAccepted)
        put("accentPreset", s.accentPreset)
        put("showOverlayNetSpeed", s.showOverlayNetSpeed)
        put("showOverlayPollCount", s.showOverlayPollCount)
        put("overlayEdgeSnap", s.overlayEdgeSnap)
        put("overlayAlphaPermille", s.overlayAlphaPermille)
        put("autoStartOnBoot", s.autoStartOnBoot)
        put("billingCycleDay", s.billingCycleDay)
        put("screenOffSlowPoll", s.screenOffSlowPoll)
        put("doubleTapMiniCapsule", s.doubleTapMiniCapsule)
        put("vpnDropAlertEnabled", s.vpnDropAlertEnabled)
        put("lowQuotaAlertMb", if (s.lowQuotaAlertMb.isNaN() || s.lowQuotaAlertMb.isInfinite()) 0.0 else s.lowQuotaAlertMb)
        put("webhookUrl", s.webhookUrl.trim())
        put("hideOverlayInApp", s.hideOverlayInApp)
        put("customOverlayTextEnabled", s.customOverlayTextEnabled)
        put("customCloseTemplate", s.customCloseTemplate)
        put("customOpenTemplate", s.customOpenTemplate)
        put("customSuccinctTemplate", s.customSuccinctTemplate)
        put("showExpandedActionButtons", s.showExpandedActionButtons)
        put("overlayTextColorHex", s.overlayTextColorHex)
        put("overlayTextSizeSp", s.overlayTextSizeSp)
        put("overlayLineSpacingPermille", s.overlayLineSpacingPermille)
        put("overlayBgColorHex", s.overlayBgColorHex)
        put("overlayBorderEnabled", s.overlayBorderEnabled)
        put("overlayCornerRadiusDp", s.overlayCornerRadiusDp)
        put("overlayPaddingCsv", s.overlayPaddingCsv)
        put("customNotificationEnabled", s.customNotificationEnabled)
        put("notificationTitleTemplate", s.notificationTitleTemplate)
        put("notificationBodyTemplate", s.notificationBodyTemplate)
        put("notificationHighPriority", s.notificationHighPriority)
        put("notificationShowRefreshBtn", s.notificationShowRefreshBtn)
        put("notificationShowResetBtn", s.notificationShowResetBtn)
        put("notificationShowWindowBtn", s.notificationShowWindowBtn)
        put("notificationShowStopBtn", s.notificationShowStopBtn)
        put("alertThresholdStepMb", if (s.alertThresholdStepMb.isNaN() || s.alertThresholdStepMb.isInfinite()) 0.0 else s.alertThresholdStepMb)
        put("alertPopupDialogEnabled", s.alertPopupDialogEnabled)
        put("alertOnceOnly", s.alertOnceOnly)
        put("alertSeparateNotifications", s.alertSeparateNotifications)
        put("customAlertTitleTemplate", s.customAlertTitleTemplate)
        put("customAlertSubtitleTemplate", s.customAlertSubtitleTemplate)
        put("unlimitedCountAsFree", s.unlimitedCountAsFree)
        put("provinceCountAsFree", s.provinceCountAsFree)
        put("includePublicFreeInDelta", s.includePublicFreeInDelta)
        put("energySavingHideWhenScreenOff", s.energySavingHideWhenScreenOff)
        put("networkStateAutoPause", s.networkStateAutoPause)
        put("dailyAutoResetBaseline", s.dailyAutoResetBaseline)
        put("queryIpEnabled", s.queryIpEnabled)
        put("ipQueryLimitOncePerNet", s.ipQueryLimitOncePerNet)
        put("ipSourceIndex", s.ipSourceIndex)
        put("appFontScalePermille", s.appFontScalePermille)
        put("exitConfirmEnabled", s.exitConfirmEnabled)
        put("alertNotificationEnabled", s.alertNotificationEnabled)
        put("queryBalanceEnabled", s.queryBalanceEnabled)
        put("balanceQueryLimitEnabled", s.balanceQueryLimitEnabled)
        put("queryPointsEnabled", s.queryPointsEnabled)
        put("pointsQueryLimitEnabled", s.pointsQueryLimitEnabled)
        put("autoDailySignEnabled", s.autoDailySignEnabled)
        put("ignoreSslCertEnabled", s.ignoreSslCertEnabled)
        put("ignoreHostnameVerifierEnabled", s.ignoreHostnameVerifierEnabled)
        put("cacheFlowSummaryEnabled", s.cacheFlowSummaryEnabled)
        put("cachePackageRawEnabled", s.cachePackageRawEnabled)
        put("cacheRequestLogEnabled", s.cacheRequestLogEnabled)
        put("cacheErrorLogEnabled", s.cacheErrorLogEnabled)
        put("customAppBgEnabled", s.customAppBgEnabled)
        put("customAppBgAlphaPermille", s.customAppBgAlphaPermille)
        put("customAppBgNightAlphaPermille", s.customAppBgNightAlphaPermille)
        put("customAppBgBlurDp", s.customAppBgBlurDp)
        put("appCardAlphaPermille", s.appCardAlphaPermille)
        put("appDensityScalePermille", s.appDensityScalePermille)
        put("customServiceLinksJson", s.customServiceLinksJson)
        put("themePackId", s.themePackId)
        put("activeBgSource", s.activeBgSource)
        put("randomGalleryBgOnLaunch", s.randomGalleryBgOnLaunch)
        put("overlayBgImageEnabled", s.overlayBgImageEnabled)
        put("overlayBgImageAlphaPermille", s.overlayBgImageAlphaPermille)
        put("mascotStickerEnabled", s.mascotStickerEnabled)
        put("customStickerUsed", s.customStickerUsed)
    }

    fun parseSettings(raw: String): MonitorSettings {
        return try {
            val obj = JSONObject(raw)
            val thresholdRaw = obj.optDouble("alertThresholdMb", 0.0)
            val safeThreshold = if (thresholdRaw.isNaN() || thresholdRaw.isInfinite()) 0.0 else thresholdRaw
            val lowQuotaRaw = obj.optDouble("lowQuotaAlertMb", 0.0)
            val safeLowQuota = if (lowQuotaRaw.isNaN() || lowQuotaRaw.isInfinite()) 0.0 else lowQuotaRaw
            val stepRaw = obj.optDouble("alertThresholdStepMb", 0.0)
            val safeStep = if (stepRaw.isNaN() || stepRaw.isInfinite()) 0.0 else stepRaw
            val defaults = MonitorSettings()
            MonitorSettings(
                refreshIntervalSec = obj.optInt("refreshIntervalSec", 30).coerceAtLeast(5),
                touchThrough = obj.optBoolean("touchThrough", false),
                compactOverlay = obj.optBoolean("compactOverlay", false),
                floatX = obj.optInt("floatX", 40),
                floatY = obj.optInt("floatY", 220),
                alertThresholdMb = safeThreshold.coerceAtLeast(0.0),
                alertMode = enumOrDefault(obj.optString("alertMode"), AlertMode.SOUND_AND_VIBRATE),
                rootAutoDisableData = obj.optBoolean("rootAutoDisableData", false),
                hideFromRecents = obj.optBoolean("hideFromRecents", false),
                themePreference = enumOrDefault(obj.optString("themePreference"), ThemePreference.LIGHT),
                disclaimerAccepted = obj.optBoolean("disclaimerAccepted", false),
                accentPreset = obj.optInt("accentPreset", 0).coerceIn(0, 7),
                showOverlayNetSpeed = obj.optBoolean("showOverlayNetSpeed", true),
                showOverlayPollCount = obj.optBoolean("showOverlayPollCount", true),
                overlayEdgeSnap = obj.optBoolean("overlayEdgeSnap", true),
                overlayAlphaPermille = obj.optInt("overlayAlphaPermille", 920).coerceIn(550, 1000),
                autoStartOnBoot = obj.optBoolean("autoStartOnBoot", false),
                billingCycleDay = obj.optInt("billingCycleDay", 1).coerceIn(1, 31),
                screenOffSlowPoll = obj.optBoolean("screenOffSlowPoll", true),
                doubleTapMiniCapsule = obj.optBoolean("doubleTapMiniCapsule", true),
                vpnDropAlertEnabled = obj.optBoolean("vpnDropAlertEnabled", false),
                lowQuotaAlertMb = safeLowQuota.coerceAtLeast(0.0),
                webhookUrl = obj.optString("webhookUrl", "").trim(),
                hideOverlayInApp = obj.optBoolean("hideOverlayInApp", true),
                customOverlayTextEnabled = obj.optBoolean("customOverlayTextEnabled", defaults.customOverlayTextEnabled),
                customCloseTemplate = obj.optString("customCloseTemplate", defaults.customCloseTemplate),
                customOpenTemplate = obj.optString("customOpenTemplate", defaults.customOpenTemplate),
                customSuccinctTemplate = obj.optString("customSuccinctTemplate", defaults.customSuccinctTemplate),
                showExpandedActionButtons = obj.optBoolean("showExpandedActionButtons", defaults.showExpandedActionButtons),
                overlayTextColorHex = obj.optString("overlayTextColorHex", defaults.overlayTextColorHex).trim().ifBlank { defaults.overlayTextColorHex },
                overlayTextSizeSp = obj.optInt("overlayTextSizeSp", defaults.overlayTextSizeSp).coerceIn(8, 30),
                overlayLineSpacingPermille = obj.optInt("overlayLineSpacingPermille", defaults.overlayLineSpacingPermille).coerceIn(700, 1600),
                overlayBgColorHex = obj.optString("overlayBgColorHex", defaults.overlayBgColorHex).trim().ifBlank { defaults.overlayBgColorHex },
                overlayBorderEnabled = obj.optBoolean("overlayBorderEnabled", defaults.overlayBorderEnabled),
                overlayCornerRadiusDp = obj.optInt("overlayCornerRadiusDp", defaults.overlayCornerRadiusDp).coerceIn(0, 32),
                overlayPaddingCsv = obj.optString("overlayPaddingCsv", defaults.overlayPaddingCsv).trim().ifBlank { defaults.overlayPaddingCsv },
                customNotificationEnabled = obj.optBoolean("customNotificationEnabled", defaults.customNotificationEnabled),
                notificationTitleTemplate = obj.optString("notificationTitleTemplate", defaults.notificationTitleTemplate),
                notificationBodyTemplate = obj.optString("notificationBodyTemplate", defaults.notificationBodyTemplate),
                notificationHighPriority = obj.optBoolean("notificationHighPriority", defaults.notificationHighPriority),
                notificationShowRefreshBtn = obj.optBoolean("notificationShowRefreshBtn", defaults.notificationShowRefreshBtn),
                notificationShowResetBtn = obj.optBoolean("notificationShowResetBtn", defaults.notificationShowResetBtn),
                notificationShowWindowBtn = obj.optBoolean("notificationShowWindowBtn", defaults.notificationShowWindowBtn),
                notificationShowStopBtn = obj.optBoolean("notificationShowStopBtn", defaults.notificationShowStopBtn),
                alertThresholdStepMb = safeStep.coerceAtLeast(0.0),
                alertPopupDialogEnabled = obj.optBoolean("alertPopupDialogEnabled", defaults.alertPopupDialogEnabled),
                alertOnceOnly = obj.optBoolean("alertOnceOnly", defaults.alertOnceOnly),
                alertSeparateNotifications = obj.optBoolean("alertSeparateNotifications", defaults.alertSeparateNotifications),
                customAlertTitleTemplate = obj.optString("customAlertTitleTemplate", defaults.customAlertTitleTemplate),
                customAlertSubtitleTemplate = obj.optString("customAlertSubtitleTemplate", defaults.customAlertSubtitleTemplate),
                unlimitedCountAsFree = obj.optBoolean("unlimitedCountAsFree", defaults.unlimitedCountAsFree),
                provinceCountAsFree = obj.optBoolean("provinceCountAsFree", defaults.provinceCountAsFree),
                includePublicFreeInDelta = obj.optBoolean("includePublicFreeInDelta", defaults.includePublicFreeInDelta),
                energySavingHideWhenScreenOff = obj.optBoolean("energySavingHideWhenScreenOff", defaults.energySavingHideWhenScreenOff),
                networkStateAutoPause = obj.optBoolean("networkStateAutoPause", defaults.networkStateAutoPause),
                dailyAutoResetBaseline = obj.optBoolean("dailyAutoResetBaseline", defaults.dailyAutoResetBaseline),
                queryIpEnabled = obj.optBoolean("queryIpEnabled", defaults.queryIpEnabled),
                ipQueryLimitOncePerNet = obj.optBoolean("ipQueryLimitOncePerNet", defaults.ipQueryLimitOncePerNet),
                ipSourceIndex = obj.optInt("ipSourceIndex", defaults.ipSourceIndex).coerceIn(0, 4),
                appFontScalePermille = obj.optInt("appFontScalePermille", defaults.appFontScalePermille).coerceIn(800, 1350),
                exitConfirmEnabled = obj.optBoolean("exitConfirmEnabled", defaults.exitConfirmEnabled),
                alertNotificationEnabled = obj.optBoolean("alertNotificationEnabled", defaults.alertNotificationEnabled),
                queryBalanceEnabled = obj.optBoolean("queryBalanceEnabled", defaults.queryBalanceEnabled),
                balanceQueryLimitEnabled = obj.optBoolean("balanceQueryLimitEnabled", defaults.balanceQueryLimitEnabled),
                queryPointsEnabled = obj.optBoolean("queryPointsEnabled", defaults.queryPointsEnabled),
                pointsQueryLimitEnabled = obj.optBoolean("pointsQueryLimitEnabled", defaults.pointsQueryLimitEnabled),
                autoDailySignEnabled = obj.optBoolean("autoDailySignEnabled", defaults.autoDailySignEnabled),
                ignoreSslCertEnabled = obj.optBoolean("ignoreSslCertEnabled", defaults.ignoreSslCertEnabled),
                ignoreHostnameVerifierEnabled = obj.optBoolean("ignoreHostnameVerifierEnabled", defaults.ignoreHostnameVerifierEnabled),
                cacheFlowSummaryEnabled = obj.optBoolean("cacheFlowSummaryEnabled", defaults.cacheFlowSummaryEnabled),
                cachePackageRawEnabled = obj.optBoolean("cachePackageRawEnabled", defaults.cachePackageRawEnabled),
                cacheRequestLogEnabled = obj.optBoolean("cacheRequestLogEnabled", defaults.cacheRequestLogEnabled),
                cacheErrorLogEnabled = obj.optBoolean("cacheErrorLogEnabled", defaults.cacheErrorLogEnabled),
                customAppBgEnabled = obj.optBoolean("customAppBgEnabled", defaults.customAppBgEnabled),
                customAppBgAlphaPermille = obj.optInt("customAppBgAlphaPermille", defaults.customAppBgAlphaPermille).coerceIn(50, 950),
                customAppBgNightAlphaPermille = obj.optInt("customAppBgNightAlphaPermille", defaults.customAppBgNightAlphaPermille).coerceIn(50, 950),
                customAppBgBlurDp = obj.optInt("customAppBgBlurDp", defaults.customAppBgBlurDp).coerceIn(0, 25),
                appCardAlphaPermille = obj.optInt("appCardAlphaPermille", defaults.appCardAlphaPermille).coerceIn(200, 1000),
                appDensityScalePermille = obj.optInt("appDensityScalePermille", defaults.appDensityScalePermille).coerceIn(850, 1120),
                customServiceLinksJson = obj.optString("customServiceLinksJson", defaults.customServiceLinksJson).ifBlank { "[]" },
                themePackId = obj.optString("themePackId", defaults.themePackId).trim().ifBlank { defaults.themePackId },
                activeBgSource = obj.optString("activeBgSource", defaults.activeBgSource).trim(),
                randomGalleryBgOnLaunch = obj.optBoolean("randomGalleryBgOnLaunch", defaults.randomGalleryBgOnLaunch),
                overlayBgImageEnabled = obj.optBoolean("overlayBgImageEnabled", defaults.overlayBgImageEnabled),
                overlayBgImageAlphaPermille = obj.optInt("overlayBgImageAlphaPermille", defaults.overlayBgImageAlphaPermille).coerceIn(100, 850),
                mascotStickerEnabled = obj.optBoolean("mascotStickerEnabled", defaults.mascotStickerEnabled),
                customStickerUsed = obj.optBoolean("customStickerUsed", defaults.customStickerUsed)
            )
        } catch (_: Exception) {
            MonitorSettings()
        }
    }

    fun parseCustomServiceLinks(raw: String): List<CustomServiceLink> {
        return runCatching {
            val arr = JSONArray(raw.ifBlank { "[]" })
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id", "").trim()
                    val title = o.optString("title", "").trim()
                    val url = o.optString("url", "").trim()
                    if (title.isNotEmpty() && url.isNotEmpty()) {
                        add(
                            CustomServiceLink(
                                id = id.ifBlank { "srv_${i}_$title".hashCode().toString() },
                                title = title,
                                url = url,
                                carrierName = o.optString("carrier", "ALL").ifBlank { "ALL" }
                            )
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    fun encodeCustomServiceLinks(list: List<CustomServiceLink>): String {
        val arr = JSONArray()
        for (item in list) {
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("title", item.title.trim())
                    put("url", item.url.trim())
                    put("carrier", item.carrierName)
                }
            )
        }
        return arr.toString()
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(name: String?, default: T): T {
        if (name.isNullOrBlank()) return default
        return try {
            enumValueOf<T>(name)
        } catch (_: IllegalArgumentException) {
            default
        }
    }
}
