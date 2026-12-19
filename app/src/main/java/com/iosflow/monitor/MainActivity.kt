package com.iosflow.monitor

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.iosflow.monitor.data.OverlayTemplateEngine
import com.iosflow.monitor.model.AlertMode
import com.iosflow.monitor.model.AuthMode
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.model.ThemePreference
import com.iosflow.monitor.network.ExitIpResolver
import com.iosflow.monitor.network.NetworkEnvInspector
import com.iosflow.monitor.service.FloatWindowService
import com.iosflow.monitor.ui.components.IosAlertDialog
import com.iosflow.monitor.ui.components.LiquidBackdropHost
import com.iosflow.monitor.ui.components.LiquidFloatingTabBar
import com.iosflow.monitor.ui.components.LiquidStatusBarGlassScrim
import com.iosflow.monitor.ui.screens.AccountEditorSheet
import com.iosflow.monitor.ui.screens.AccountsScreen
import com.iosflow.monitor.ui.screens.AdvancedSettingsHubSheet
import com.iosflow.monitor.ui.screens.AlertAndNotificationSheet
import com.iosflow.monitor.ui.screens.AppearanceSettingsSheet
import com.iosflow.monitor.ui.screens.BackupRestoreSheet
import com.iosflow.monitor.ui.screens.CacheLogViewerSheet
import com.iosflow.monitor.ui.screens.CarrierServicePortalSheet
import com.iosflow.monitor.ui.screens.FlowHistorySheet
import com.iosflow.monitor.ui.screens.HostProbeSheet
import com.iosflow.monitor.ui.screens.MonitorScreen
import com.iosflow.monitor.ui.screens.OverlayTemplateStudioSheet
import com.iosflow.monitor.ui.screens.OverviewLiquidGlassTopBar
import com.iosflow.monitor.ui.screens.OverviewScreen
import com.iosflow.monitor.ui.screens.SettingsScreen
import com.iosflow.monitor.ui.screens.SpeedTestSheet
import com.iosflow.monitor.ui.theme.LiquidBackground
import com.iosflow.monitor.ui.theme.LiquidGlassTheme
import com.iosflow.monitor.ui.theme.LocalLiquidColors
import com.iosflow.monitor.ui.theme.ThemeBitmapLoader
import com.iosflow.monitor.ui.theme.ThemePackCatalog
import com.iosflow.monitor.ui.webview.CarrierWebLoginDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()
    private val pendingFileBackupPayload = mutableStateOf<String?>(null)

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            viewModel.refreshPermissions()
        }

    private val overlaySettingsLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            viewModel.refreshPermissions()
        }

    private val batteryOptLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            viewModel.refreshPermissions()
        }

    private val exportBackupLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri != null) {
                runCatching {
                    val json = viewModel.exportBackupPrettyJson(includeSecrets = true)
                    contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(json.toByteArray(Charsets.UTF_8))
                    } ?: throw IllegalStateException("无法打开写入流")
                }.onSuccess {
                    Toast.makeText(this, "备份文件已保存", Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    Toast.makeText(this, "导出失败：${err.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }

    private val importBackupLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                runCatching {
                    contentResolver.openInputStream(uri)?.use { input ->
                        input.bufferedReader(Charsets.UTF_8).use { reader ->
                            val sb = StringBuilder()
                            val buf = CharArray(8192)
                            var totalChars = 0
                            while (true) {
                                val read = reader.read(buf)
                                if (read <= 0) break
                                totalChars += read
                                if (totalChars > 2_097_152) {
                                    throw IllegalArgumentException("文件过大，请选择有效的 2TS JSON 备份文件")
                                }
                                sb.append(buf, 0, read)
                            }
                            sb.toString()
                        }
                    } ?: throw IllegalStateException("无法读取文件")
                }.onSuccess { raw ->
                    if (com.iosflow.monitor.data.BackupCodec.buildRestorePreviewMessage(raw) == null) {
                        Toast.makeText(this, "所选文件不是有效的 2TS 备份文件", Toast.LENGTH_SHORT).show()
                    } else {
                        pendingFileBackupPayload.value = raw
                    }
                }.onFailure { err ->
                    Toast.makeText(this, "读取失败：${err.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }

    private val pickGalleryImagesLauncher =
        registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
            if (uris.isNotEmpty()) {
                importGalleryImagesFromUris(uris)
            }
        }

    private val pickStickerLauncher =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) {
                importCustomStickerFromUri(uri)
            }
        }

    override fun onStart() {
        super.onStart()
        com.iosflow.monitor.data.FlowStorage.getInstance(this).onAppActivityStarted()
    }

    override fun onStop() {
        com.iosflow.monitor.data.FlowStorage.getInstance(this).onAppActivityStopped()
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        requestNotificationPermissionIfNeeded()

        setContent {
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            val accounts by viewModel.accounts.collectAsStateWithLifecycle()
            val activeAccountId by viewModel.activeAccountId.collectAsStateWithLifecycle()
            val activeAccount by viewModel.activeAccount.collectAsStateWithLifecycle()
            val baselineSnapshot by viewModel.baselineSnapshot.collectAsStateWithLifecycle()
            val latestSnapshot by viewModel.latestSnapshot.collectAsStateWithLifecycle()
            val latestByAccount by viewModel.latestByAccount.collectAsStateWithLifecycle()
            val baselineByAccount by viewModel.baselineByAccount.collectAsStateWithLifecycle()
            val flowDiff by viewModel.flowDiff.collectAsStateWithLifecycle()
            val isRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()
            val isOverlayRunning by viewModel.isOverlayRunning.collectAsStateWithLifecycle()
            val lastError by viewModel.lastQueryError.collectAsStateWithLifecycle()
            val lastErrorByAccount by viewModel.lastErrorByAccount.collectAsStateWithLifecycle()
            val hasOverlayPermission by viewModel.hasOverlayPermission.collectAsStateWithLifecycle()
            val isRootAvailable by viewModel.isRootAvailable.collectAsStateWithLifecycle()
            val isBatteryOptIgnored by viewModel.isBatteryOptIgnored.collectAsStateWithLifecycle()
            val canUseFullScreenIntent by viewModel.canUseFullScreenIntent.collectAsStateWithLifecycle()
            val pollCountByAccount by viewModel.pollCountByAccount.collectAsStateWithLifecycle()
            val keepAliveStatsByAccount by viewModel.keepAliveStatsByAccount.collectAsStateWithLifecycle()
            val categoryOverrides by viewModel.categoryOverrides.collectAsStateWithLifecycle()
            val themeBgRevision by viewModel.themeBgRevision.collectAsStateWithLifecycle()
            val isRefreshingAll by viewModel.isRefreshingAll.collectAsStateWithLifecycle()
            val toastMsg by viewModel.toastMessage.collectAsStateWithLifecycle()

            LaunchedEffect(settings.hideFromRecents) {
                applyExcludeFromRecents(settings.hideFromRecents)
            }

            LaunchedEffect(toastMsg) {
                val msg = toastMsg
                if (!msg.isNullOrBlank()) {
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                    viewModel.clearToast()
                }
            }

            var selectedTab by rememberSaveable { mutableIntStateOf(0) }
            var showEditor by remember { mutableStateOf(false) }
            var editingAccount by remember { mutableStateOf<CarrierAccount?>(null) }
            var quickReloginTarget by remember { mutableStateOf<CarrierAccount?>(null) }
            var webLoginCarrier by remember { mutableStateOf<Carrier?>(null) }
            var webLoginInitialPhone by remember { mutableStateOf("") }
            var webLoginUrlKey by remember { mutableStateOf("") }
            var webExtractSeq by remember { mutableIntStateOf(0) }
            var prefilledCookie by remember { mutableStateOf<String?>(null) }
            var prefilledExtraJson by remember { mutableStateOf<String?>(null) }
            var prefilledPhone by remember { mutableStateOf<String?>(null) }
            var showSpeedTest by remember { mutableStateOf(false) }
            var pendingVerifySpoofHost by remember { mutableStateOf<String?>(null) }
            var speedTestReturnOrigin by remember { mutableStateOf<String?>(null) }
            var showHostProbe by remember { mutableStateOf(false) }
            var showFlowHistory by remember { mutableStateOf(false) }
            var showOverlayStudio by remember { mutableStateOf(false) }
            var showCacheViewer by remember { mutableStateOf(false) }
            var showServicePortal by remember { mutableStateOf(false) }
            var showAdvancedSettings by remember { mutableStateOf(false) }
            var showAlertSettings by remember { mutableStateOf(false) }
            var showAppearanceSettings by remember { mutableStateOf(false) }
            var showBackupSheet by remember { mutableStateOf(false) }
            var showDisclaimerDialog by remember { mutableStateOf(false) }
            var lastBackPressMs by remember { mutableLongStateOf(0L) }
            val systemIsDark = isSystemInDarkTheme()

            LaunchedEffect(Unit) {
                if (settings.randomGalleryBgOnLaunch) {
                    viewModel.rotateRandomGalleryWallpaper(silent = true)
                }
            }

            fun launchAlertPreview() {
                val carrierLabel = activeAccount?.carrier?.displayName ?: "联通测试"
                val previewCtx = OverlayTemplateEngine.OverlayTemplateContext(
                    snapshot = latestSnapshot,
                    diff = flowDiff,
                    account = activeAccount,
                    pollCount = activeAccount?.let { pollCountByAccount[it.id] } ?: 12,
                    netEnvBadge = NetworkEnvInspector.inspect(this@MainActivity).shortBadge,
                    ip = ExitIpResolver.currentCached()?.ip.orEmpty(),
                    ipCity = ExitIpResolver.currentCached()?.ipCity.orEmpty(),
                    billingCycleDay = settings.billingCycleDay,
                    alertThresholdMb = settings.alertThresholdMb.coerceAtLeast(10.0),
                    includePublicFreeInDelta = settings.includePublicFreeInDelta
                )
                val renderedTitle = OverlayTemplateEngine.renderPlainText(settings.customAlertTitleTemplate, previewCtx)
                    .replace('\n', ' ')
                    .trim()
                val renderedSub = OverlayTemplateEngine.renderPlainText(settings.customAlertSubtitleTemplate, previewCtx)
                    .replace('\n', ' ')
                    .trim()
                val intent = AlertDialogActivity.createIntent(
                    context = this@MainActivity,
                    jumpMb = settings.alertThresholdMb.coerceAtLeast(12.5),
                    thresholdMb = settings.alertThresholdMb.coerceAtLeast(10.0),
                    alertMode = AlertMode.VIBRATE,
                    rootDisabled = false,
                    carrierName = carrierLabel,
                    customTitle = renderedTitle,
                    customSubtitle = renderedSub
                )
                startActivity(intent)
            }

            BackHandler(enabled = settings.exitConfirmEnabled) {
                val now = System.currentTimeMillis()
                if (now - lastBackPressMs <= 1800L) {
                    finish()
                } else {
                    lastBackPressMs = now
                    Toast.makeText(this@MainActivity, "再按一次返回退出界面（悬浮窗继续运行）", Toast.LENGTH_SHORT).show()
                }
            }

            val baseDensity = LocalDensity.current
            val effectiveDensity = baseDensity.density * (settings.appDensityScalePermille / 1000f).coerceIn(0.85f, 1.12f)
            val effectiveFontScale = baseDensity.fontScale * (settings.appFontScalePermille / 1000f).coerceIn(0.80f, 1.35f)
            var mascotStickerBitmap by remember(
                settings.mascotStickerEnabled,
                settings.customStickerUsed,
                settings.themePackId,
                settings.activeBgSource,
                themeBgRevision
            ) {
                mutableStateOf(
                    ThemeBitmapLoader.getCachedStickerImageBitmap(settings, themeBgRevision, 192)
                )
            }

            LaunchedEffect(
                settings.mascotStickerEnabled,
                settings.customStickerUsed,
                settings.themePackId,
                settings.activeBgSource,
                themeBgRevision
            ) {
                if (!settings.mascotStickerEnabled) {
                    mascotStickerBitmap = null
                } else if (mascotStickerBitmap == null) {
                    mascotStickerBitmap = withContext(Dispatchers.Default) {
                        ThemeBitmapLoader.loadActiveStickerImageBitmap(this@MainActivity, settings, 192)
                    }
                }
            }

            CompositionLocalProvider(
                LocalDensity provides Density(density = effectiveDensity, fontScale = effectiveFontScale)
            ) {
            LiquidGlassTheme(
                themePreference = settings.themePreference,
                themePackId = settings.themePackId,
                cardAlphaPermille = settings.appCardAlphaPermille
            ) {
                val colors = LocalLiquidColors.current
                val overviewAccent = remember(settings.themePackId, settings.accentPreset, colors.isDark) {
                    ThemePackCatalog.resolveOverviewAccent(
                        settings.themePackId,
                        settings.accentPreset,
                        colors.isDark
                    )
                }
                Box(modifier = Modifier.fillMaxSize()) {
                    LiquidBackdropHost(
                        modifier = Modifier.fillMaxSize(),
                        backdropContent = {
                            LiquidBackground(modifier = Modifier.fillMaxSize()) {
                                Crossfade(
                                    targetState = selectedTab,
                                    label = "MainTabs"
                                ) { tabIndex ->
                                    when (tabIndex) {
                                        0 -> OverviewScreen(
                                            activeAccount = activeAccount,
                                            allAccounts = accounts,
                                            baselineSnapshot = baselineSnapshot,
                                            latestSnapshot = latestSnapshot,
                                            latestByAccount = latestByAccount,
                                            billingCycleDay = settings.billingCycleDay,
                                            flowDiff = flowDiff,
                                            isRefreshing = isRefreshing,
                                            isOverlayRunning = isOverlayRunning,
                                            lastError = lastError,
                                            onSelectAccount = { viewModel.selectAccount(it) },
                                            onRefresh = { viewModel.refreshActiveAccount() },
                                            onToggleOverlay = {
                                                viewModel.toggleOverlay { openOverlaySettings() }
                                            },
                                            onResetBaseline = { viewModel.resetBaseline() },
                                            onNavigateToAccounts = { selectedTab = 1 },
                                            onQuickRelogin = {
                                                val target = activeAccount
                                                if (target == null) {
                                                    selectedTab = 1
                                                } else if (target.authMode == AuthMode.WEB_COOKIE) {
                                                    quickReloginTarget = target
                                                    webLoginInitialPhone = target.phone
                                                    webLoginUrlKey = ""
                                                    webLoginCarrier = target.carrier
                                                } else {
                                                    editingAccount = target
                                                    prefilledCookie = null
                                                    prefilledExtraJson = null
                                                    prefilledPhone = null
                                                    showEditor = true
                                                }
                                            },
                                            themePackId = settings.themePackId,
                                            accentPreset = settings.accentPreset,
                                            onOpenSpeedTest = {
                                                speedTestReturnOrigin = null
                                                pendingVerifySpoofHost = null
                                                showSpeedTest = true
                                            },
                                            onOpenHostProbe = { showHostProbe = true },
                                            onOpenFlowHistory = { showFlowHistory = true },
                                            onOpenServicePortal = { showServicePortal = true },
                                            categoryOverrides = categoryOverrides,
                                            onSetPackageCategoryOverride = { title, cat ->
                                                viewModel.setPackageCategoryOverride(title, cat)
                                            },
                                            onShowMessage = { msg ->
                                                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                                            }
                                        )

                                        1 -> AccountsScreen(
                                            accounts = accounts,
                                            activeAccountId = activeAccountId,
                                            latestByAccount = latestByAccount,
                                            baselineByAccount = baselineByAccount,
                                            keepAliveStatsByAccount = keepAliveStatsByAccount,
                                            lastErrorByAccount = lastErrorByAccount,
                                            settings = settings,
                                            isBatteryOptIgnored = isBatteryOptIgnored,
                                            isRefreshingAll = isRefreshingAll,
                                            onRequestBatteryOptimization = { openBatteryOptimizationSettings() },
                                            onRefreshAllAccounts = { viewModel.refreshAllAccounts() },
                                            onSelectAccount = { viewModel.selectAccount(it) },
                                            onAddAccount = {
                                                editingAccount = null
                                                prefilledCookie = null
                                                prefilledExtraJson = null
                                                prefilledPhone = null
                                                showEditor = true
                                            },
                                            onEditAccount = { acc ->
                                                editingAccount = acc
                                                prefilledCookie = null
                                                prefilledExtraJson = null
                                                prefilledPhone = null
                                                showEditor = true
                                            },
                                            onDeleteAccount = { viewModel.deleteAccount(it) },
                                            onTestAccount = { acc ->
                                                viewModel.refreshSingleAccount(acc)
                                            },
                                            onKeepAliveAccount = { viewModel.keepAliveAccount(it) }
                                        )

                                        2 -> MonitorScreen(
                                            settings = settings,
                                            isOverlayRunning = isOverlayRunning,
                                            hasOverlayPermission = hasOverlayPermission,
                                            activeAccount = activeAccount,
                                            latestSnapshot = latestSnapshot,
                                            flowDiff = flowDiff,
                                            pollCount = activeAccount?.let { pollCountByAccount[it.id] } ?: 0,
                                            onToggleOverlay = {
                                                viewModel.toggleOverlay { openOverlaySettings() }
                                            },
                                            onRequestOverlayPermission = { openOverlaySettings() },
                                            onUpdateSettings = { viewModel.updateSettings(it) },
                                            onResetOverlayPosition = { viewModel.resetOverlayPosition() },
                                            onOpenOverlayStudio = { showOverlayStudio = true },
                                            onOpenAlertSettings = { showAlertSettings = true }
                                        )

                                        3 -> SettingsScreen(
                                            settings = settings,
                                            isBatteryOptimizationIgnored = isBatteryOptIgnored,
                                            onUpdateSettings = { viewModel.updateSettings(it) },
                                            onRequestBatteryOptimization = { openBatteryOptimizationSettings() },
                                            onCopyKeepAliveReport = {
                                                com.iosflow.monitor.network.KeepAliveCookieInspector.buildRedactedInspectionReport(
                                                    accounts = accounts,
                                                    statsMap = keepAliveStatsByAccount,
                                                    isBatteryWhitelisted = isBatteryOptIgnored,
                                                    isOverlayRunning = isOverlayRunning,
                                                    lastErrorMap = lastErrorByAccount
                                                )
                                            },
                                            onTestWebhook = { url -> viewModel.testWebhookPush(url) },
                                            onShowToast = { msg -> Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show() },
                                            onOpenAppearanceSettings = { showAppearanceSettings = true },
                                            onOpenAdvancedSettings = { showAdvancedSettings = true },
                                            onOpenCacheViewer = { showCacheViewer = true },
                                            onOpenBackupSheet = { showBackupSheet = true },
                                            onExitUiOnly = {
                                                finish()
                                            },
                                            onExitAppCompletely = {
                                                FloatWindowService.stop(this@MainActivity)
                                                finishAndRemoveTask()
                                            },
                                            onShowDisclaimer = { showDisclaimerDialog = true }
                                        )
                                    }
                                }
                            }
                        },
                        overlayContent = {
                            if (selectedTab == 0) {
                                OverviewLiquidGlassTopBar(
                                    accentColor = overviewAccent,
                                    activeAccount = activeAccount,
                                    allAccounts = accounts,
                                    latestByAccount = latestByAccount,
                                    isRefreshing = isRefreshing,
                                    isOverlayRunning = isOverlayRunning,
                                    lastError = lastError,
                                    isDark = colors.isDark,
                                    onSelectAccount = { viewModel.selectAccount(it) },
                                    onNavigateToAccounts = { selectedTab = 1 },
                                    mascotStickerBitmap = mascotStickerBitmap,
                                    onOpenThemeGallery = { showAppearanceSettings = true },
                                    onToggleTheme = {
                                        viewModel.updateSettings { cur ->
                                            val currentlyDark = when (cur.themePreference) {
                                                ThemePreference.DARK -> true
                                                ThemePreference.LIGHT -> false
                                                ThemePreference.SYSTEM -> systemIsDark
                                            }
                                            cur.copy(
                                                themePreference = if (currentlyDark) ThemePreference.LIGHT else ThemePreference.DARK
                                            )
                                        }
                                    },
                                    modifier = Modifier.align(Alignment.TopCenter)
                                )
                            } else {
                                LiquidStatusBarGlassScrim(
                                    modifier = Modifier.align(Alignment.TopCenter)
                                )
                            }

                            LiquidFloatingTabBar(
                                selectedIndex = selectedTab,
                                onSelect = { selectedTab = it },
                                modifier = Modifier.align(Alignment.BottomCenter)
                            )
                        }
                    )

                    if (showEditor) {
                        AccountEditorSheet(
                            editingAccount = editingAccount,
                            onDismiss = { showEditor = false },
                            onOpenWebLogin = { carrier, phone, urlKey ->
                                webLoginInitialPhone = phone
                                webLoginUrlKey = urlKey
                                webLoginCarrier = carrier
                            },
                            webExtractSeq = webExtractSeq,
                            prefilledCookie = prefilledCookie,
                            prefilledExtraJson = prefilledExtraJson,
                            prefilledPhone = prefilledPhone,
                            onSave = { saved ->
                                viewModel.saveAccount(saved)
                                showEditor = false
                                viewModel.testAccount(saved)
                                selectedTab = 0
                            }
                        )
                    }

                    val activeWebCarrier = webLoginCarrier
                    if (activeWebCarrier != null) {
                        CarrierWebLoginDialog(
                            carrier = activeWebCarrier,
                            initialPhone = webLoginInitialPhone,
                            initialUrlKey = webLoginUrlKey,
                            onDismiss = {
                                webLoginCarrier = null
                                webLoginUrlKey = ""
                                quickReloginTarget = null
                            },
                            onExtracted = { cookie, extraJson, detectedPhone ->
                                val reloginAcc = quickReloginTarget
                                if (reloginAcc != null && !showEditor) {
                                    val updated = reloginAcc.copy(
                                        cookie = cookie.trim(),
                                        extraJson = com.iosflow.monitor.data.FlowStorage.mergePreservedCredentialsJson(
                                            reloginAcc.extraJson,
                                            extraJson.trim()
                                        ),
                                        phone = detectedPhone.trim().ifBlank { reloginAcc.phone },
                                        statusNote = "一键重登已续期"
                                    )
                                    quickReloginTarget = null
                                    webLoginCarrier = null
                                    viewModel.saveAccount(updated)
                                    viewModel.testAccount(updated)
                                    val safeUpdatedLabel = com.iosflow.monitor.network.RedactedLogFormatter.redact(
                                        updated.name.ifBlank { updated.carrier.shortName }
                                    )
                                    Toast.makeText(
                                        this@MainActivity,
                                        "已更新 $safeUpdatedLabel 登录凭证",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                } else {
                                    quickReloginTarget = null
                                    prefilledCookie = cookie
                                    prefilledExtraJson = extraJson
                                    prefilledPhone = detectedPhone
                                    webExtractSeq++
                                    webLoginCarrier = null
                                    Toast.makeText(
                                        this@MainActivity,
                                        "已提取 ${activeWebCarrier.shortName} 登录凭证",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        )
                    }

                    if (showSpeedTest) {
                        val speedHistory by viewModel.speedHistory.collectAsStateWithLifecycle()
                        SpeedTestSheet(
                            activeAccount = activeAccount,
                            latestSnapshot = latestSnapshot,
                            isRefreshingFlow = isRefreshing,
                            speedHistory = speedHistory,
                            initialSpoofHost = pendingVerifySpoofHost,
                            onRefreshFlow = { viewModel.refreshActiveAccount() },
                            onRecordSpeedTest = { viewModel.recordSpeedTest(it) },
                            onClearSpeedHistory = { viewModel.clearSpeedHistory() },
                            onDismiss = {
                                val origin = speedTestReturnOrigin
                                speedTestReturnOrigin = null
                                pendingVerifySpoofHost = null
                                showSpeedTest = false
                                when (origin) {
                                    "host_probe" -> showHostProbe = true
                                }
                            }
                        )
                    }

                    if (showHostProbe) {
                        HostProbeSheet(
                            activeCarrier = activeAccount?.carrier,
                            onLaunchSpeedVerify = { host ->
                                showHostProbe = false
                                speedTestReturnOrigin = "host_probe"
                                pendingVerifySpoofHost = host
                                showSpeedTest = true
                            },
                            onDismiss = { showHostProbe = false }
                        )
                    }

                    if (showFlowHistory) {
                        val historyByAccount by viewModel.historyByAccount.collectAsStateWithLifecycle()
                        val dailyStatsByAccount by viewModel.dailyStatsByAccount.collectAsStateWithLifecycle()
                        val acc = activeAccount
                        val list = if (acc != null) historyByAccount[acc.id].orEmpty() else emptyList()
                        val dailyList = if (acc != null) dailyStatsByAccount[acc.id].orEmpty() else emptyList()
                        val count = if (acc != null) (pollCountByAccount[acc.id] ?: list.size) else 0
                        FlowHistorySheet(
                            account = acc,
                            history = list,
                            dailyStats = dailyList,
                            latestSnapshot = latestSnapshot,
                            billingCycleDay = settings.billingCycleDay,
                            pollCount = count,
                            onClearHistory = { viewModel.clearActiveAccountHistory() },
                            onClearDailyStats = { viewModel.clearActiveAccountDailyStats() },
                            onDismiss = { showFlowHistory = false }
                        )
                    }

                    if (showServicePortal) {
                        CarrierServicePortalSheet(
                            settings = settings,
                            accounts = accounts,
                            activeCarrier = activeAccount?.carrier ?: Carrier.UNICOM,
                            activeAccountId = activeAccountId,
                            onUpdateSettings = { viewModel.updateSettings(it) },
                            onCredentialsRefreshed = { accountId, refreshedCookie, refreshedToken ->
                                viewModel.updateAccountCookieSilently(accountId, refreshedCookie, refreshedToken)
                            },
                            onShowToast = { msg -> Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show() },
                            onDismiss = { showServicePortal = false }
                        )
                    }

                    if (showOverlayStudio) {
                        val acc = activeAccount
                        val count = if (acc != null) (pollCountByAccount[acc.id] ?: 0) else 0
                        OverlayTemplateStudioSheet(
                            settings = settings,
                            activeAccount = acc,
                            latestSnapshot = latestSnapshot,
                            flowDiff = flowDiff,
                            pollCount = count,
                            onUpdateSettings = { viewModel.updateSettings(it) },
                            onResetOverlayPosition = { viewModel.resetOverlayPosition() },
                            onShowToast = { msg -> Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show() },
                            onDismiss = { showOverlayStudio = false }
                        )
                    }

                    if (showAdvancedSettings) {
                        AdvancedSettingsHubSheet(
                            settings = settings,
                            onUpdateSettings = { viewModel.updateSettings(it) },
                            onOpenCacheViewer = { showCacheViewer = true },
                            onClearAllCaches = { viewModel.clearAllDiagnosticCaches() },
                            onShowToast = { msg -> Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show() },
                            onDismiss = { showAdvancedSettings = false }
                        )
                    }

                    if (showCacheViewer) {
                        val requestCacheLogs by viewModel.requestCacheLogs.collectAsStateWithLifecycle()
                        val errorCacheLogs by viewModel.errorCacheLogs.collectAsStateWithLifecycle()
                        val diagnosticLog by viewModel.diagnosticLog.collectAsStateWithLifecycle()
                        CacheLogViewerSheet(
                            settings = settings,
                            latestSnapshot = latestSnapshot,
                            flowDiff = flowDiff,
                            requestLogs = requestCacheLogs,
                            errorLogs = errorCacheLogs,
                            diagnosticLog = diagnosticLog,
                            onClearCaches = { viewModel.clearAllDiagnosticCaches() },
                            onShowToast = { msg -> Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show() },
                            onDismiss = { showCacheViewer = false }
                        )
                    }

                    if (showAlertSettings) {
                        AlertAndNotificationSheet(
                            settings = settings,
                            isRootAvailable = isRootAvailable,
                            canUseFullScreenIntent = canUseFullScreenIntent,
                            onRequestFullScreenIntentPermission = { openFullScreenIntentSettings() },
                            onUpdateSettings = { viewModel.updateSettings(it) },
                            onTestRoot = { viewModel.testRoot() },
                            onTestAlertPreview = ::launchAlertPreview,
                            onDismiss = { showAlertSettings = false }
                        )
                    }

                    if (showAppearanceSettings) {
                        AppearanceSettingsSheet(
                            settings = settings,
                            onUpdateSettings = { viewModel.updateSettings(it) },
                            onPickWallpaper = { pickGalleryImagesLauncher.launch("image/*") },
                            onClearWallpaper = { viewModel.clearCustomWallpaper() },
                            onImportImageUrl = { url -> viewModel.importGalleryImageFromUrl(url) },
                            onDeleteGalleryImage = { name -> viewModel.deleteGalleryImage(name) },
                            onPickRandomGalleryImage = { viewModel.rotateRandomGalleryWallpaper(silent = false) },
                            onPickCustomSticker = { pickStickerLauncher.launch("image/*") },
                            onClearCustomSticker = { viewModel.clearCustomSticker() },
                            onShowToast = { msg -> Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show() },
                            onDismiss = { showAppearanceSettings = false }
                        )
                    }

                    if (showBackupSheet) {
                        BackupRestoreSheet(
                            onExportBackupClipboard = { viewModel.exportBackupClipboard(includeSecrets = true) },
                            onExportMaskedBackupClipboard = { viewModel.exportBackupClipboard(includeSecrets = false) },
                            onImportBackupText = { raw -> viewModel.importBackup(raw) },
                            onExportBackupFile = { exportBackupLauncher.launch("2TS-backup.json") },
                            onImportBackupFile = { importBackupLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
                            onShowToast = { msg -> Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show() },
                            onDismiss = { showBackupSheet = false }
                        )
                    }

                    pendingFileBackupPayload.value?.let { filePayload ->
                        val previewMsg = remember(filePayload) {
                            com.iosflow.monitor.data.BackupCodec.buildRestorePreviewMessage(filePayload)
                                ?: "确认从备份文件恢复账号与监控配置吗？"
                        }
                        IosAlertDialog(
                            title = "从备份文件恢复",
                            message = previewMsg,
                            confirmText = "立即恢复",
                            onConfirm = {
                                pendingFileBackupPayload.value = null
                                viewModel.importBackup(filePayload)
                            },
                            dismissText = "取消",
                            onDismiss = { pendingFileBackupPayload.value = null }
                        )
                    }

                    if (!settings.disclaimerAccepted || showDisclaimerDialog) {
                        DisclaimerDialog(
                            firstLaunch = !settings.disclaimerAccepted,
                            onAgree = {
                                if (!settings.disclaimerAccepted) {
                                    viewModel.updateSettings { it.copy(disclaimerAccepted = true) }
                                }
                                showDisclaimerDialog = false
                            },
                            onExit = {
                                if (!settings.disclaimerAccepted) {
                                    finish()
                                } else {
                                    showDisclaimerDialog = false
                                }
                            }
                        )
                    }
                }
            }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.ensureOverlayAndKeepAliveArmed()
        viewModel.refreshIfStale()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun openOverlaySettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        try {
            overlaySettingsLauncher.launch(intent)
        } catch (_: Exception) {
            runCatching {
                overlaySettingsLauncher.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
            }
        }
    }

    private fun openFullScreenIntentSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val intent = Intent(
                Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                Uri.parse("package:$packageName")
            )
            runCatching { startActivity(intent) }.onFailure {
                runCatching {
                    startActivity(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                            putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                        }
                    )
                }
            }
        }
    }

    @SuppressLint("BatteryLife")
    private fun openBatteryOptimizationSettings() {
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            batteryOptLauncher.launch(intent)
        } catch (_: Exception) {
            val fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            batteryOptLauncher.launch(fallback)
        }
    }

    private fun applyExcludeFromRecents(exclude: Boolean) {
        try {
            val am = getSystemService(ActivityManager::class.java)
            am?.appTasks?.forEach { task ->
                task.setExcludeFromRecents(exclude)
            }
        } catch (_: Exception) {
        }
    }

    private fun importGalleryImagesFromUris(uris: List<Uri>) {
        lifecycleScope.launch(Dispatchers.IO) {
            var importedCount = 0
            var lastFileName: String? = null
            var lastErr: String? = null
            val storage = com.iosflow.monitor.data.FlowStorage.getInstance(applicationContext)
            for (uri in uris.take(12)) {
                runCatching {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    contentResolver.openInputStream(uri)?.use { stream ->
                        BitmapFactory.decodeStream(stream, null, bounds)
                    } ?: throw IllegalStateException("无法读取图片")
                    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                        throw IllegalStateException("非有效图片格式")
                    }
                    val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
                    var sampleSize = 1
                    while (maxDim / (sampleSize * 2) >= 1440) {
                        sampleSize *= 2
                    }
                    val decodeOpts = BitmapFactory.Options().apply {
                        inSampleSize = sampleSize
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                    }
                    val bitmap = contentResolver.openInputStream(uri)?.use { stream ->
                        BitmapFactory.decodeStream(stream, null, decodeOpts)
                    } ?: throw IllegalStateException("无法解码该图片格式")
                    val saved = try {
                        storage.importBitmapToGallery(bitmap)
                    } finally {
                        if (!bitmap.isRecycled) bitmap.recycle()
                    }
                    lastFileName = saved.name
                    importedCount++
                }.onFailure { err ->
                    lastErr = err.message
                }
            }
            withContext(Dispatchers.Main) {
                val chosenName = lastFileName
                if (importedCount > 0 && chosenName != null) {
                    viewModel.updateSettings { cur ->
                        cur.copy(
                            customAppBgEnabled = true,
                            activeBgSource = "gallery:$chosenName",
                            appCardAlphaPermille = cur.appCardAlphaPermille.coerceAtMost(880)
                        )
                    }
                    val msg = if (importedCount == 1) {
                        "已添加图片到图库并设为当前壁纸"
                    } else {
                        "已批量导入 $importedCount 张图片到图库"
                    }
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(
                        this@MainActivity,
                        "图片导入失败：${lastErr ?: "不支持的格式"}",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun importCustomStickerFromUri(uri: Uri) {
        lifecycleScope.launch(Dispatchers.IO) {
            val result = runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, bounds)
                } ?: throw IllegalStateException("无法读取图片")
                val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
                var sampleSize = 1
                while (maxDim / (sampleSize * 2) >= 320) {
                    sampleSize *= 2
                }
                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val bitmap = contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, decodeOpts)
                } ?: throw IllegalStateException("无法解码贴纸格式")
                val storage = com.iosflow.monitor.data.FlowStorage.getInstance(applicationContext)
                try {
                    storage.saveCustomStickerBitmap(bitmap)
                } finally {
                    if (!bitmap.isRecycled) bitmap.recycle()
                }
            }
            withContext(Dispatchers.Main) {
                result.onSuccess {
                    if (viewModel.isOverlayRunning.value) {
                        FloatWindowService.sendAction(
                            this@MainActivity,
                            FloatWindowService.ACTION_APPLY_SETTINGS
                        )
                    }
                    Toast.makeText(this@MainActivity, "已设置自定义萌宠贴纸/头像", Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    Toast.makeText(this@MainActivity, "贴纸导入失败：${err.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}

@Composable
private fun DisclaimerDialog(
    firstLaunch: Boolean,
    onAgree: () -> Unit,
    onExit: () -> Unit
) {
    IosAlertDialog(
        title = "使用说明与免责声明",
        message = "1. 本应用仅供个人学习交流与流量余量监控，与三大运营商官方无任何关联，套餐数据以官方营业厅为准。\n\n" +
            "2. 您的 Cookie、Token 及账号信息仅存储在本地设备，本应用已彻底移除第三方广告与远程控制接口。\n\n" +
            "3. 启用 Root 自动断网功能前请确认已授权，阈值触发时将中断当前移动网络连接。\n\n" +
            "4. 后台定时查询会消耗极少电量与流量，请合理设置刷新间隔。",
        confirmText = if (firstLaunch) "同意并继续" else "知道了",
        onConfirm = onAgree,
        dismissText = if (firstLaunch) "退出" else null,
        onDismiss = onExit
    )
}
