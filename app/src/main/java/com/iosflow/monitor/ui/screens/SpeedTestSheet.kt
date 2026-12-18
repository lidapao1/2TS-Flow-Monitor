package com.iosflow.monitor.ui.screens

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.iosflow.monitor.data.FlowCalculator
import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.model.FlowSnapshot
import com.iosflow.monitor.model.SpeedTestRecord
import com.iosflow.monitor.network.DualExitIpInspector
import com.iosflow.monitor.network.NetworkEnvInspector
import com.iosflow.monitor.network.NetworkInspectResult
import com.iosflow.monitor.network.SpeedBenchmarkEngine
import com.iosflow.monitor.network.SpeedBenchmarkEngine.QUOTA_PRESETS
import com.iosflow.monitor.network.SpeedBenchmarkEngine.SPEED_NODES
import com.iosflow.monitor.network.SpeedStage
import com.iosflow.monitor.service.RootController
import com.iosflow.monitor.ui.components.IosAlertDialog
import com.iosflow.monitor.ui.components.IosGroupedSection
import com.iosflow.monitor.ui.components.IosSegmentedControl
import com.iosflow.monitor.ui.components.LiquidGlassCard
import com.iosflow.monitor.ui.theme.ConfigureEdgeToEdgeDialogWindow
import com.iosflow.monitor.ui.theme.LiquidBackground
import com.iosflow.monitor.ui.theme.LocalLiquidColors
import com.iosflow.monitor.ui.theme.rememberAdaptiveNavInset
import com.iosflow.monitor.ui.theme.rememberAdaptiveTopInset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.Call
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Collections
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.max

private val HIST_DATE_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.US)

internal fun sanitizeSpoofHostInput(raw: String): String =
    SpeedBenchmarkEngine.sanitizeSpoofHostInput(raw)

internal fun shouldPromptMeteredSpeedTestConfirmation(
    hasWifi: Boolean,
    isDirectCellularWarning: Boolean,
    spoofModeEnabled: Boolean,
    maxTotalQuotaBytes: Long,
    isUnlimitedQuota: Boolean
): Boolean = SpeedBenchmarkEngine.shouldPromptMeteredConfirmation(
    hasWifi = hasWifi,
    isDirectCellularWarning = isDirectCellularWarning,
    spoofModeEnabled = spoofModeEnabled,
    maxTotalQuotaBytes = maxTotalQuotaBytes,
    isUnlimitedQuota = isUnlimitedQuota
)

internal fun formatSpeedTestIpTransitionNotice(
    beforeIp: String,
    afterIp: String,
    maskIp: Boolean
): String = DualExitIpInspector.formatIpTransitionNotice(beforeIp, afterIp, maskIp)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SpeedTestSheet(
    activeAccount: CarrierAccount? = null,
    latestSnapshot: FlowSnapshot? = null,
    isRefreshingFlow: Boolean = false,
    speedHistory: List<SpeedTestRecord> = emptyList(),
    initialSpoofHost: String? = null,
    onRefreshFlow: () -> Unit = {},
    onRecordSpeedTest: (SpeedTestRecord) -> Unit = {},
    onClearSpeedHistory: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val colors = LocalLiquidColors.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val clipboardManager = LocalClipboardManager.current

    val iosBlue = colors.accentBlue
    val iosGreen = colors.accentGreen
    val iosOrange = colors.accentOrange
    val iosRed = colors.accentRed
    val scope = rememberCoroutineScope()

    var activeSheetTab by rememberSaveable { mutableIntStateOf(0) }
    var selectedNodeIdx by rememberSaveable { mutableIntStateOf(0) }
    var selectedQuotaIdx by remember(initialSpoofHost) {
        mutableIntStateOf(if (!initialSpoofHost.isNullOrBlank()) 0 else 1)
    }
    var liveNetEnv by remember { mutableStateOf(NetworkEnvInspector.inspect(context)) }
    var spoofModeEnabled by remember(initialSpoofHost) {
        mutableStateOf(!initialSpoofHost.isNullOrBlank())
    }
    var spoofHostText by remember(activeAccount?.carrier, initialSpoofHost) {
        mutableStateOf(
            initialSpoofHost?.takeIf { it.isNotBlank() }
                ?: SpeedBenchmarkEngine.defaultSpoofHostFor(activeAccount?.carrier)
        )
    }
    var stage by remember { mutableStateOf(SpeedStage.IDLE) }
    var progress by remember { mutableFloatStateOf(0f) }

    var liveMbps by remember { mutableDoubleStateOf(0.0) }
    var downloadMbps by remember { mutableDoubleStateOf(0.0) }
    var uploadMbps by remember { mutableDoubleStateOf(0.0) }
    var peakMbps by remember { mutableDoubleStateOf(0.0) }
    var pingMs by remember { mutableDoubleStateOf(0.0) }
    var jitterMs by remember { mutableDoubleStateOf(0.0) }
    var totalUsedBytes by remember { mutableLongStateOf(0L) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    var ipInspect by remember {
        mutableStateOf(
            if (liveNetEnv.isDirectCellularWarning) DualExitIpInspector.buildDeferredCellularInspectState()
            else NetworkInspectResult(isLoading = true)
        )
    }
    var maskIpEnabled by rememberSaveable { mutableStateOf(false) }
    var copiedTip by remember { mutableStateOf<String?>(null) }
    var isSwitchingIp by remember { mutableStateOf(false) }
    var awaitSwitchIpOnResume by remember { mutableStateOf(false) }
    var previousSwitchIp by remember { mutableStateOf("") }
    var switchIpComparePair by remember { mutableStateOf<Pair<String, String>?>(null) }
    var switchIpNotice by remember { mutableStateOf<String?>(null) }
    var showMeteredConfirmDialog by remember { mutableStateOf(false) }
    var showClearHistoryConfirm by remember { mutableStateOf(false) }
    var preTestSnapshot by remember { mutableStateOf<FlowSnapshot?>(null) }
    var didRecordRun by remember { mutableStateOf(false) }
    var recheckCountdownSec by remember { mutableIntStateOf(0) }

    var activeJob by remember { mutableStateOf<Job?>(null) }
    var inspectJob by remember { mutableStateOf<Job?>(null) }
    val activeCalls = remember { Collections.synchronizedList(mutableListOf<Call>()) }
    val inspectCalls = remember { Collections.synchronizedList(mutableListOf<Call>()) }
    val stopFlag = remember { AtomicBoolean(false) }

    fun cancelRunningTest() {
        stopFlag.set(true)
        activeJob?.cancel()
        activeJob = null
        synchronized(activeCalls) {
            activeCalls.forEach { runCatching { it.cancel() } }
            activeCalls.clear()
        }
    }

    fun cancelInspectCalls() {
        inspectJob?.cancel()
        inspectJob = null
        synchronized(inspectCalls) {
            inspectCalls.forEach { runCatching { it.cancel() } }
            inspectCalls.clear()
        }
    }

    fun refreshIpInspection(compareWithPrevious: String? = null) {
        cancelInspectCalls()
        liveNetEnv = NetworkEnvInspector.inspect(context)
        switchIpComparePair = null
        ipInspect = NetworkInspectResult(isLoading = true)
        inspectJob = scope.launch {
            val res = DualExitIpInspector.inspectAll(inspectCalls)
            ipInspect = res
            if (!compareWithPrevious.isNullOrBlank()) {
                val nowIp = res.domestic.ip
                if (nowIp.isNotBlank()) {
                    switchIpComparePair = compareWithPrevious to nowIp
                    switchIpNotice = null
                } else {
                    switchIpNotice = "切 IP 后重检完成"
                }
            }
        }
    }

    fun handleSwitchIp() {
        val beforeIp = ipInspect.domestic.ip.ifBlank { ipInspect.overseas.ip }
        previousSwitchIp = beforeIp
        switchIpComparePair = null
        switchIpNotice = "正在尝试切换基站出口 IP..."
        isSwitchingIp = true
        scope.launch {
            val rootOk = RootController.cycleAirplaneModeForNewIp(holdSeconds = 2)
            if (rootOk) {
                delay(1500L)
                isSwitchingIp = false
                refreshIpInspection(compareWithPrevious = beforeIp)
            } else {
                isSwitchingIp = false
                awaitSwitchIpOnResume = true
                switchIpNotice = "请开关一次飞行模式后返回，将自动重检对比 IP"
                val launched = runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    true
                }.getOrDefault(false)
                if (!launched) {
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_WIRELESS_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        if (!liveNetEnv.isDirectCellularWarning) {
            refreshIpInspection()
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && awaitSwitchIpOnResume) {
                awaitSwitchIpOnResume = false
                scope.launch {
                    delay(800L)
                    refreshIpInspection(compareWithPrevious = previousSwitchIp)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(copiedTip) {
        if (copiedTip != null) {
            delay(1800L)
            copiedTip = null
        }
    }

    LaunchedEffect(recheckCountdownSec) {
        if (recheckCountdownSec > 0) {
            delay(1000L)
            if (recheckCountdownSec == 1) {
                recheckCountdownSec = 0
                onRefreshFlow()
            } else {
                recheckCountdownSec--
            }
        }
    }

    LaunchedEffect(stage) {
        if (stage == SpeedStage.DONE && !didRecordRun) {
            didRecordRun = true
            val exitLabel = ipInspect.domestic.ip.ifBlank { ipInspect.overseas.ip }.ifBlank { "-" }
            val cleanSpoof = sanitizeSpoofHostInput(spoofHostText)
            val resolvedNodeName = if (spoofModeEnabled && cleanSpoof.isNotEmpty()) {
                "免流(${cleanSpoof.take(18)})"
            } else {
                SPEED_NODES[selectedNodeIdx].label
            }
            onRecordSpeedTest(
                SpeedTestRecord(
                    timestampMillis = System.currentTimeMillis(),
                    nodeName = resolvedNodeName,
                    downloadMbps = downloadMbps,
                    uploadMbps = uploadMbps,
                    pingMs = pingMs.toInt(),
                    usedMb = totalUsedBytes / (1024.0 * 1024.0),
                    exitIp = exitLabel
                )
            )
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            cancelRunningTest()
            cancelInspectCalls()
        }
    }

    val isRunning = stage == SpeedStage.PING || stage == SpeedStage.DOWNLOAD || stage == SpeedStage.UPLOAD

    fun startTest() {
        cancelRunningTest()
        activeSheetTab = 0
        stopFlag.set(false)
        didRecordRun = false
        recheckCountdownSec = 0
        preTestSnapshot = latestSnapshot
        liveNetEnv = NetworkEnvInspector.inspect(context)
        errorMsg = null
        liveMbps = 0.0
        downloadMbps = 0.0
        uploadMbps = 0.0
        peakMbps = 0.0
        pingMs = 0.0
        jitterMs = 0.0
        totalUsedBytes = 0L
        progress = 0.03f

        val node = SPEED_NODES[selectedNodeIdx]
        val quota = QUOTA_PRESETS[selectedQuotaIdx]

        activeJob = scope.launch {
            val downCounter = AtomicLong(0L)
            val upCounter = AtomicLong(0L)
            try {
                val sanitizedSpoof = if (spoofModeEnabled) sanitizeSpoofHostInput(spoofHostText) else ""
                val runUpload = SpeedBenchmarkEngine.shouldRunUploadPhase(
                    maxUploadBytes = quota.maxUploadBytes,
                    spoofModeEnabled = sanitizedSpoof.isNotEmpty()
                )
                stage = SpeedStage.PING
                val rtts = mutableListOf<Double>()
                SpeedBenchmarkEngine.launchPingSamples(
                    url = node.pingUrl,
                    activeCalls = activeCalls,
                    stopFlag = stopFlag,
                    outSamplesMs = rtts,
                    spoofOnlineHost = sanitizedSpoof
                )
                if (stopFlag.get()) {
                    stage = SpeedStage.STOPPED
                    return@launch
                }
                if (rtts.isNotEmpty()) {
                    val sorted = rtts.sorted()
                    pingMs = sorted[sorted.size / 2]
                    if (rtts.size >= 2) {
                        var diffSum = 0.0
                        for (i in 1 until rtts.size) {
                            diffSum += abs(rtts[i] - rtts[i - 1])
                        }
                        jitterMs = diffSum / (rtts.size - 1)
                    }
                }
                progress = 0.16f

                stage = SpeedStage.DOWNLOAD
                val dlMbps = SpeedBenchmarkEngine.runDownloadPhase(
                    node = node,
                    maxBytes = quota.maxDownloadBytes,
                    isUnlimited = quota.isUnlimited,
                    spoofOnlineHost = sanitizedSpoof,
                    counter = downCounter,
                    stopFlag = stopFlag,
                    activeCalls = activeCalls
                ) { instMbps, frac ->
                    liveMbps = instMbps
                    if (instMbps > peakMbps) peakMbps = instMbps
                    totalUsedBytes = downCounter.get() + upCounter.get()
                    progress = 0.16f + frac * (if (runUpload) 0.46f else 0.84f)
                }
                if (stopFlag.get()) {
                    stage = SpeedStage.STOPPED
                    return@launch
                }
                downloadMbps = dlMbps
                if (dlMbps > peakMbps) peakMbps = dlMbps
                totalUsedBytes = downCounter.get() + upCounter.get()
                liveMbps = 0.0
                progress = if (!runUpload) 1f else 0.64f

                if (runUpload) {
                    stage = SpeedStage.UPLOAD
                    val ulMbps = SpeedBenchmarkEngine.runUploadPhase(
                        node = node,
                        maxBytes = quota.maxUploadBytes,
                        isUnlimited = quota.isUnlimited,
                        upCounter = upCounter,
                        stopFlag = stopFlag,
                        activeCalls = activeCalls
                    ) { instMbps, frac ->
                        liveMbps = instMbps
                        totalUsedBytes = downCounter.get() + upCounter.get()
                        progress = 0.64f + frac * 0.36f
                    }
                    if (stopFlag.get()) {
                        stage = SpeedStage.STOPPED
                        return@launch
                    }
                    uploadMbps = ulMbps
                    totalUsedBytes = downCounter.get() + upCounter.get()
                    liveMbps = dlMbps
                } else {
                    uploadMbps = 0.0
                    liveMbps = dlMbps
                    if (activeAccount != null && !liveNetEnv.hasWifi) {
                        recheckCountdownSec = 15
                    }
                }
                progress = 1f
                stage = SpeedStage.DONE
            } catch (ce: CancellationException) {
                if (stage != SpeedStage.IDLE) {
                    stage = SpeedStage.STOPPED
                }
                throw ce
            } catch (e: Exception) {
                errorMsg = e.message ?: e.javaClass.simpleName
                stage = SpeedStage.ERROR
            } finally {
                synchronized(activeCalls) {
                    activeCalls.forEach { runCatching { it.cancel() } }
                    activeCalls.clear()
                }
            }
        }
    }

    fun requestStartTest() {
        liveNetEnv = NetworkEnvInspector.inspect(context)
        if (spoofModeEnabled) {
            val cleanSpoof = sanitizeSpoofHostInput(spoofHostText)
            if (cleanSpoof.isEmpty()) {
                errorMsg = "请输入有效的免流混淆域名（如 pull.free.video.10086.cn）"
                stage = SpeedStage.ERROR
                return
            }
            spoofHostText = cleanSpoof
        }
        val quota = QUOTA_PRESETS[selectedQuotaIdx]
        val maxTotalBytes = if (quota.isUnlimited) {
            Long.MAX_VALUE
        } else {
            quota.maxDownloadBytes + quota.maxUploadBytes
        }
        if (shouldPromptMeteredSpeedTestConfirmation(
                hasWifi = liveNetEnv.hasWifi,
                isDirectCellularWarning = liveNetEnv.isDirectCellularWarning,
                spoofModeEnabled = spoofModeEnabled,
                maxTotalQuotaBytes = maxTotalBytes,
                isUnlimitedQuota = quota.isUnlimited
            )
        ) {
            showMeteredConfirmDialog = true
        } else {
            startTest()
        }
    }

    val barBg = colors.glassSurfaceStrong.copy(
        alpha = colors.glassSurfaceStrong.alpha.coerceAtLeast(0.88f)
    )
    val activeColor = when (stage) {
        SpeedStage.PING -> iosOrange
        SpeedStage.DOWNLOAD -> iosBlue
        SpeedStage.UPLOAD -> iosGreen
        SpeedStage.DONE -> iosGreen
        SpeedStage.ERROR -> iosRed
        else -> iosBlue
    }

    Dialog(
        onDismissRequest = {
            cancelRunningTest()
            cancelInspectCalls()
            onDismiss()
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        ConfigureEdgeToEdgeDialogWindow(allowImeResize = false)
        val topInset = rememberAdaptiveTopInset()
        val navBottom = rememberAdaptiveNavInset()
        LiquidBackground(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(barBg)
                        .padding(top = topInset)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .padding(horizontal = 16.dp)
                    ) {
                        Text(
                            text = "关闭",
                            color = iosBlue,
                            fontSize = 16.sp,
                            modifier = Modifier
                                .align(Alignment.CenterStart)
                                .clip(RoundedCornerShape(6.dp))
                                .clickable {
                                    cancelRunningTest()
                                    cancelInspectCalls()
                                    onDismiss()
                                }
                                .padding(vertical = 6.dp, horizontal = 2.dp)
                        )

                        Column(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(horizontal = 72.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "测速与网络检测",
                                color = colors.textPrimary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${SPEED_NODES[selectedNodeIdx].label} · ${liveNetEnv.shortBadge}",
                                color = colors.textSecondary,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Text(
                            text = if (activeSheetTab == 1) {
                                if (ipInspect.isLoading) "检测中" else "刷新IP"
                            } else {
                                if (isRunning) "停止" else "重测"
                            },
                            color = if (activeSheetTab == 0 && isRunning) iosRed else iosBlue,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .align(Alignment.CenterEnd)
                                .clip(RoundedCornerShape(6.dp))
                                .clickable {
                                    if (activeSheetTab == 1) {
                                        if (!ipInspect.isLoading) refreshIpInspection()
                                    } else if (isRunning) {
                                        cancelRunningTest()
                                        stage = SpeedStage.STOPPED
                                    } else {
                                        requestStartTest()
                                    }
                                }
                                .padding(vertical = 6.dp, horizontal = 2.dp)
                        )
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 10.dp)
                    ) {
                        IosSegmentedControl(
                            items = remember { listOf("测速与验跳", "出口IP与分流") },
                            selectedIndex = activeSheetTab,
                            onSelect = { activeSheetTab = it }
                        )
                    }

                    if (isRunning) {
                        LinearProgressIndicator(
                            progress = { progress.coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(2.dp),
                            color = activeColor,
                            trackColor = Color.Transparent
                        )
                    } else {
                        HorizontalDivider(thickness = 0.5.dp, color = colors.dividerColor)
                    }
                }

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    val isUnspoofedDirectCellular = liveNetEnv.isDirectCellularWarning && !spoofModeEnabled
                    val guardColor = when {
                        liveNetEnv.hasWifi || isUnspoofedDirectCellular -> iosOrange
                        liveNetEnv.hasVpn && liveNetEnv.hasCellular -> iosBlue
                        else -> iosGreen
                    }
                    val guardText = when {
                        liveNetEnv.hasWifi ->
                            "⚠️ 当前处于 Wi-Fi 环境，测速不经过流量卡计费；实测免流防跳点请先切换蜂窝数据"
                        isUnspoofedDirectCellular ->
                            "⚠️ 当前为蜂窝直连（无VPN且未开混淆头），直接测速将消耗通用流量；测免流请先开启代理或切换「HTTP免流混淆头」"
                        else ->
                            "当前计费环境：${liveNetEnv.shortBadge} · 选「验跳10M」仅测下行并自动15秒核验"
                    }
                    Text(
                        text = guardText,
                        color = guardColor,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        lineHeight = 16.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(guardColor.copy(alpha = if (colors.isDark) 0.16f else 0.10f))
                            .padding(horizontal = 12.dp, vertical = 9.dp)
                    )

                    val displayedSwitchIpNotice = switchIpComparePair?.let { (beforeIp, afterIp) ->
                        formatSpeedTestIpTransitionNotice(beforeIp, afterIp, maskIpEnabled)
                    } ?: switchIpNotice

                    if (activeSheetTab == 1) {
                        NetworkIpDashboardCard(
                            state = ipInspect,
                            copiedTip = copiedTip,
                            maskIpEnabled = maskIpEnabled,
                            isSwitchingIp = isSwitchingIp,
                            switchIpNotice = displayedSwitchIpNotice,
                            onToggleMaskIp = { maskIpEnabled = !maskIpEnabled },
                            onSwitchIp = { handleSwitchIp() },
                            onRefresh = { refreshIpInspection() },
                            onCopyEndpoint = { label, info ->
                                if (info.ip.isNotBlank()) {
                                    val ipOut = if (maskIpEnabled) FlowCalculator.maskIpForShare(info.ip) else info.ip
                                    val text = "$ipOut (${info.location.ifBlank { info.ispOrAsn }})"
                                    clipboardManager.setText(AnnotatedString(text))
                                    copiedTip = "已复制${if (maskIpEnabled) "脱敏" else ""}$label"
                                }
                            }
                        )
                    } else {
                        // Compact 1-line Exit IP summary pill -> tap jumps to Tab 1
                        CompactExitIpSummaryRow(
                            state = ipInspect,
                            maskIpEnabled = maskIpEnabled,
                            onOpenIpTab = { activeSheetTab = 1 }
                        )

                        LiveSpeedometerCard(
                            stage = stage,
                            isRunning = isRunning,
                            activeColor = activeColor,
                            isDownloadOnlyPreset = !SpeedBenchmarkEngine.shouldRunUploadPhase(
                                maxUploadBytes = QUOTA_PRESETS[selectedQuotaIdx].maxUploadBytes,
                                spoofModeEnabled = spoofModeEnabled
                            ),
                            errorMsg = errorMsg,
                            downloadMbps = downloadMbps,
                            uploadMbps = uploadMbps,
                            peakMbps = peakMbps,
                            pingMs = pingMs,
                            jitterMs = jitterMs,
                            liveMbpsProvider = { liveMbps },
                            progressProvider = { progress },
                            totalUsedBytesProvider = { totalUsedBytes }
                        )

                        if (stage == SpeedStage.DONE && activeAccount != null) {
                            val usedMb = totalUsedBytes / (1024.0 * 1024.0)
                            val baseSnap = preTestSnapshot
                            val curSnap = latestSnapshot
                            val sameAcc = baseSnap != null && curSnap != null &&
                                baseSnap.accountId == activeAccount.id &&
                                curSnap.accountId == activeAccount.id &&
                                curSnap.queryTimeMillis > baseSnap.queryTimeMillis
                            val deltaDom = if (sameAcc) max(0.0, curSnap!!.domesticUsedMb - baseSnap!!.domesticUsedMb) else 0.0
                            val deltaFree = if (sameAcc) {
                                max(
                                    0.0,
                                    (curSnap!!.directUsedMb - baseSnap!!.directUsedMb) +
                                        (curSnap.publicFreeUsedMb - baseSnap.publicFreeUsedMb)
                                )
                            } else 0.0

                            val verdict = FlowCalculator.evaluateFreeFlowVerification(
                                consumedMb = usedMb,
                                hasPostTestSnapshot = sameAcc,
                                deltaDomesticMb = deltaDom,
                                deltaFreeMb = deltaFree,
                                isWifi = liveNetEnv.hasWifi
                            )
                            val verdictColor = when (verdict.level) {
                                FlowCalculator.FreeFlowVerdictLevel.EXEMPT_PASS -> iosGreen
                                FlowCalculator.FreeFlowVerdictLevel.JUMP_FAIL -> iosRed
                                FlowCalculator.FreeFlowVerdictLevel.WIFI_INVALID -> iosOrange
                                FlowCalculator.FreeFlowVerdictLevel.BILLING_DELAY -> iosOrange
                                FlowCalculator.FreeFlowVerdictLevel.PENDING_REFRESH -> iosBlue
                            }

                            LiquidGlassCard(cornerRadius = 18.dp, strong = true) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "免流跳点实测核验 · 耗流 ${String.format(Locale.US, "%.1f", usedMb)} MB",
                                            color = colors.textPrimary,
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            text = activeAccount.carrier.shortName,
                                            color = iosBlue,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(iosBlue.copy(alpha = 0.12f))
                                                .padding(horizontal = 7.dp, vertical = 2.dp)
                                        )
                                    }
                                    Text(
                                        text = verdict.summary,
                                        color = verdictColor,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(9.dp))
                                            .background(verdictColor.copy(alpha = if (colors.isDark) 0.16f else 0.09f))
                                            .padding(horizontal = 10.dp, vertical = 7.dp)
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(iosBlue.copy(alpha = 0.13f))
                                                .clickable(enabled = !isRefreshingFlow) { onRefreshFlow() }
                                                .padding(vertical = 8.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = if (isRefreshingFlow) "核验刷新中..." else "立即刷新核验",
                                                color = iosBlue,
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(iosGreen.copy(alpha = 0.13f))
                                                .clickable(enabled = recheckCountdownSec == 0 && !isRefreshingFlow) {
                                                    recheckCountdownSec = 15
                                                }
                                                .padding(vertical = 8.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = if (recheckCountdownSec > 0) "${recheckCountdownSec}s 后自动复核" else "15秒倒计时复核",
                                                color = iosGreen,
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        IosGroupedSection(
                            title = "测速配置",
                            footer = "${SPEED_NODES[selectedNodeIdx].subtitle}。采用稳态窗口采样，已排除建连慢启动与超时尾部误差；测完可回「概览」观察跳点。"
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Text(
                                    text = "测速节点",
                                    color = colors.textSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                IosSegmentedControl(
                                    items = remember { SPEED_NODES.map { it.label } },
                                    selectedIndex = selectedNodeIdx,
                                    onSelect = { if (!isRunning) selectedNodeIdx = it }
                                )

                                Text(
                                    text = "流量上限保护",
                                    color = colors.textSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                                    verticalArrangement = Arrangement.spacedBy(7.dp)
                                ) {
                                    QUOTA_PRESETS.forEachIndexed { idx, preset ->
                                        val selected = idx == selectedQuotaIdx
                                        val pillColor = if (idx == 0) iosGreen else iosBlue
                                        Text(
                                            text = preset.label,
                                            color = if (selected) Color.White else colors.textSecondary,
                                            fontSize = 12.sp,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                            maxLines = 1,
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(if (selected) pillColor else colors.pillTrack)
                                                .clickable(enabled = !isRunning) { selectedQuotaIdx = idx }
                                                .padding(horizontal = 11.dp, vertical = 6.dp)
                                        )
                                    }
                                }

                                Text(
                                    text = "免流混淆头测速模式",
                                    color = colors.textSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                IosSegmentedControl(
                                    items = remember { listOf("标准直连测速", "HTTP免流混淆头") },
                                    selectedIndex = if (spoofModeEnabled) 1 else 0,
                                    onSelect = { if (!isRunning) spoofModeEnabled = (it == 1) }
                                )

                                if (spoofModeEnabled) {
                                    val spoofPresets = remember {
                                        listOf(
                                            "移动视频" to "pull.free.video.10086.cn",
                                            "联通手厅" to "m.client.10010.com",
                                            "电信视讯" to "ltetp.tv189.com",
                                            "阿里系" to "gw.alicdn.com"
                                        )
                                    }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        spoofPresets.forEach { (label, host) ->
                                            val chosen = spoofHostText.trim().equals(host, ignoreCase = true)
                                            Text(
                                                text = label,
                                                color = if (chosen) Color.White else colors.textSecondary,
                                                fontSize = 11.5.sp,
                                                fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Medium,
                                                maxLines = 1,
                                                modifier = Modifier
                                                    .clip(CircleShape)
                                                    .background(if (chosen) iosBlue else colors.pillTrack)
                                                    .clickable(enabled = !isRunning) { spoofHostText = host }
                                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                                            )
                                        }
                                    }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(colors.pillTrack)
                                            .border(0.6.dp, colors.dividerColor, RoundedCornerShape(10.dp))
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "X-Online-Host",
                                            color = colors.textSecondary,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Box(modifier = Modifier.weight(1f)) {
                                            if (spoofHostText.isEmpty()) {
                                                Text(
                                                    text = "输入混淆域名（如 pull.free.video.10086.cn）",
                                                    color = colors.textTertiary,
                                                    fontSize = 12.sp,
                                                    maxLines = 1
                                                )
                                            }
                                            BasicTextField(
                                                value = spoofHostText,
                                                onValueChange = { if (!isRunning) spoofHostText = it },
                                                singleLine = true,
                                                textStyle = TextStyle(
                                                    color = colors.textPrimary,
                                                    fontSize = 12.5.sp
                                                ),
                                                cursorBrush = SolidColor(iosBlue),
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                        }
                                    }
                                    Text(
                                        text = "走 HTTP 80 端口向阿里云镜像注入 X-Online-Host / X-Forwarded-Host，实测免流混淆吞吐率与跳点",
                                        color = colors.textTertiary,
                                        fontSize = 11.sp,
                                        lineHeight = 15.sp
                                    )
                                }
                            }
                        }

                        if (speedHistory.isNotEmpty()) {
                            LiquidGlassCard(cornerRadius = 18.dp, strong = true) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "历史测速记录 (${speedHistory.size})",
                                            color = colors.textPrimary,
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = "清空",
                                            color = iosRed,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .clickable { showClearHistoryConfirm = true }
                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                    speedHistory.take(8).forEach { rec ->
                                        val timeLabel = remember(rec.timestampMillis) {
                                            Instant.ofEpochMilli(rec.timestampMillis)
                                                .atZone(ZoneId.systemDefault())
                                                .format(HIST_DATE_FMT)
                                        }
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(colors.pillTrack)
                                                .padding(horizontal = 10.dp, vertical = 7.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = "${rec.nodeName} · $timeLabel",
                                                    color = colors.textPrimary,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                val shownExitIp = if (maskIpEnabled) FlowCalculator.maskIpForShare(rec.exitIp) else rec.exitIp
                                                Text(
                                                    text = "IP $shownExitIp · ${rec.pingMs}ms · 耗 ${String.format(Locale.US, "%.1f", rec.usedMb)}MB",
                                                    color = colors.textSecondary,
                                                    fontSize = 11.sp,
                                                    style = TextStyle(fontFeatureSettings = "tnum"),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            val speedSummary = if (rec.uploadMbps > 0.0) {
                                                "↓${String.format(Locale.US, "%.1f", rec.downloadMbps)} / ↑${String.format(Locale.US, "%.1f", rec.uploadMbps)}M"
                                            } else {
                                                "↓${String.format(Locale.US, "%.1f", rec.downloadMbps)}M · 仅下行"
                                            }
                                            Text(
                                                text = speedSummary,
                                                color = iosBlue,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold,
                                                style = TextStyle(fontFeatureSettings = "tnum"),
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (activeSheetTab == 0) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(barBg)
                    ) {
                        HorizontalDivider(thickness = 0.5.dp, color = colors.dividerColor)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    start = 16.dp,
                                    end = 16.dp,
                                    top = 10.dp,
                                    bottom = navBottom + 16.dp
                                )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(50.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (isRunning) iosRed else iosBlue)
                                    .clickable {
                                        if (isRunning) {
                                            cancelRunningTest()
                                            stage = SpeedStage.STOPPED
                                        } else {
                                            requestStartTest()
                                        }
                                    },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    imageVector = if (isRunning) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (isRunning) "停止测速" else "开始测速",
                                    color = Color.White,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                } else {
                    Spacer(modifier = Modifier.height(navBottom))
                }
            }
        }

        if (showMeteredConfirmDialog) {
            val quota = QUOTA_PRESETS[selectedQuotaIdx]
            val effectiveUploadBytes = if (spoofModeEnabled) 0L else quota.maxUploadBytes
            val estimatedMb = (quota.maxDownloadBytes + effectiveUploadBytes) / (1024L * 1024L)
            val quotaDesc = if (quota.isUnlimited) {
                "当前选择「${quota.label}」，将全速持续约 20 秒"
            } else {
                "当前选择「${quota.label}」，预计最多消耗约 ${estimatedMb} MB 流量"
            }
            val remainHint = latestSnapshot?.let { snap ->
                "\n（当前通用余量 ${FlowCalculator.formatMb(snap.domesticRemainMb)}）"
            }.orEmpty()
            val billingWarning = if (liveNetEnv.isDirectCellularWarning && !spoofModeEnabled) {
                "当前处于「${liveNetEnv.shortBadge}」且未开启 HTTP 免流混淆头，本次测速将直接消耗通用流量！"
            } else {
                "当前处于「${liveNetEnv.shortBadge}」环境。"
            }
            IosAlertDialog(
                title = "蜂窝流量测速确认",
                message = "$billingWarning\n$quotaDesc$remainHint",
                confirmText = "继续测速",
                dismissText = "取消",
                isDestructive = quota.isUnlimited || (liveNetEnv.isDirectCellularWarning && !spoofModeEnabled),
                onConfirm = {
                    showMeteredConfirmDialog = false
                    startTest()
                },
                onDismiss = { showMeteredConfirmDialog = false }
            )
        }

        if (showClearHistoryConfirm) {
            IosAlertDialog(
                title = "清空测速记录",
                message = "确定清空全部 ${speedHistory.size} 条历史测速记录吗？",
                confirmText = "确认清空",
                dismissText = "取消",
                isDestructive = true,
                onConfirm = {
                    showClearHistoryConfirm = false
                    onClearSpeedHistory()
                },
                onDismiss = { showClearHistoryConfirm = false }
            )
        }
    }
}
