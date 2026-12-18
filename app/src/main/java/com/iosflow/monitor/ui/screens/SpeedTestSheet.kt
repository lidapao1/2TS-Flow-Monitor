package com.iosflow.monitor.ui.screens

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.Canvas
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
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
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
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.model.FlowSnapshot
import com.iosflow.monitor.model.SpeedTestRecord
import com.iosflow.monitor.network.HostBatchParser
import com.iosflow.monitor.network.NetworkEnvInspector
import com.iosflow.monitor.service.RootController
import com.iosflow.monitor.ui.components.IosAlertDialog
import com.iosflow.monitor.ui.components.IosGroupedSection
import com.iosflow.monitor.ui.components.IosSegmentedControl
import com.iosflow.monitor.ui.theme.LiquidBackground
import com.iosflow.monitor.ui.theme.ConfigureEdgeToEdgeDialogWindow
import com.iosflow.monitor.ui.theme.LocalLiquidColors
import com.iosflow.monitor.ui.theme.rememberAdaptiveNavInset
import com.iosflow.monitor.ui.theme.rememberAdaptiveTopInset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.max

private data class SpeedTestNode(
    val label: String,
    val subtitle: String,
    val pingUrl: String,
    val downloadUrl: String,
    val uploadUrl: String,
    val useRangeHeader: Boolean,
    val maxRangeEndByte: Long
)

private data class QuotaPreset(
    val label: String,
    val maxDownloadBytes: Long,
    val maxUploadBytes: Long,
    val isUnlimited: Boolean = false
)

private data class IpEndpointInfo(
    val ip: String = "",
    val location: String = "",
    val ispOrAsn: String = "",
    val rttMs: Int? = null,
    val isChinaIp: Boolean? = null,
    val error: String? = null
)

private data class NetworkInspectResult(
    val isLoading: Boolean = true,
    val isDeferredCellularGuard: Boolean = false,
    val domestic: IpEndpointInfo = IpEndpointInfo(),
    val overseas: IpEndpointInfo = IpEndpointInfo(),
    val localIpSummary: String = "检测中...",
    val cfEdgeSummary: String = "检测中...",
    val ipv6Summary: String = "检测中...",
    val latencyTargets: List<Pair<String, Int?>> = listOf(
        "国内直连" to null,
        "腾讯免流" to null,
        "国际CF" to null,
        "Google" to null
    )
)

private enum class SpeedStage(val label: String) {
    IDLE("就绪 · 点击底部开始测速"),
    PING("正在测量延迟与抖动..."),
    DOWNLOAD("正在多线程测速下行..."),
    UPLOAD("正在多线程测速上行..."),
    DONE("测速完成"),
    STOPPED("测速已停止"),
    ERROR("测速失败")
}

private val SPEED_NODES = listOf(
    SpeedTestNode(
        label = "国内直连",
        subtitle = "小米国内 CDN · 纯直连测试真实 5G/宽带速率",
        pingUrl = "https://connect.rom.miui.com/generate_204",
        downloadUrl = "https://f1.market.xiaomi.com/download/AppStore/0b8b552a1df0a8bc417a5afae3a26b2fb1342a909/com.xiaomi.shop.apk",
        uploadUrl = "https://ug.baidu.com/mcp/pc/pcsearch",
        useRangeHeader = true,
        maxRangeEndByte = 41_943_039L
    ),
    SpeedTestNode(
        label = "腾讯系",
        subtitle = "腾讯国内 CDN · 验证腾讯系定向免流速率与跳点",
        pingUrl = "https://connect.rom.miui.com/generate_204",
        downloadUrl = "https://dldir1.qq.com/weixin/Windows/WeChatSetup.exe",
        uploadUrl = "https://cgi.connect.qq.com/qqconnectwebsite/v3/info",
        useRangeHeader = true,
        maxRangeEndByte = 104_857_599L
    ),
    SpeedTestNode(
        label = "阿里系",
        subtitle = "阿里云国内开源镜像 · 验证阿里系定向速率与跳点",
        pingUrl = "https://mirrors.aliyun.com/",
        downloadUrl = "https://mirrors.aliyun.com/ubuntu/ls-lR.gz",
        uploadUrl = "https://ug.baidu.com/mcp/pc/pcsearch",
        useRangeHeader = true,
        maxRangeEndByte = 38_000_000L
    ),
    SpeedTestNode(
        label = "国际CF",
        subtitle = "Cloudflare 全球边缘 · 测试海外代理节点速率",
        pingUrl = "https://cp.cloudflare.com/generate_204",
        downloadUrl = "https://speed.cloudflare.com/__down?bytes=15000000",
        uploadUrl = "https://speed.cloudflare.com/__up",
        useRangeHeader = false,
        maxRangeEndByte = 14_999_999L
    )
)

private val QUOTA_PRESETS = listOf(
    QuotaPreset("验跳10M", maxDownloadBytes = 10L * 1024 * 1024, maxUploadBytes = 0L),
    QuotaPreset("省流25M", maxDownloadBytes = 20L * 1024 * 1024, maxUploadBytes = 6L * 1024 * 1024),
    QuotaPreset("标准80M", maxDownloadBytes = 64L * 1024 * 1024, maxUploadBytes = 16L * 1024 * 1024),
    QuotaPreset("极速200M", maxDownloadBytes = 160L * 1024 * 1024, maxUploadBytes = 40L * 1024 * 1024),
    QuotaPreset("无上限", maxDownloadBytes = Long.MAX_VALUE / 4, maxUploadBytes = Long.MAX_VALUE / 4, isUnlimited = true)
)

private val SPEED_TEST_CLIENT: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .writeTimeout(8, TimeUnit.SECONDS)
        .cache(null)
        .build()
}

private val IP_INSPECT_CLIENT: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .cache(null)
        .build()
}

private const val SPEED_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"

private val CF_COLO_NAMES = mapOf(
    "NRT" to "日本东京",
    "KIX" to "日本大阪",
    "HKG" to "中国香港",
    "TPE" to "中国台北",
    "SIN" to "新加坡",
    "ICN" to "韩国首尔",
    "LAX" to "美国洛杉矶",
    "SJC" to "美国圣何塞",
    "SEA" to "美国西雅图",
    "ORD" to "美国芝加哥",
    "EWR" to "美国纽瓦克",
    "IAD" to "美国阿什本",
    "DFW" to "美国达拉斯",
    "FRA" to "德国法兰克福",
    "AMS" to "荷兰阿姆斯特丹",
    "LHR" to "英国伦敦",
    "CDG" to "法国巴黎",
    "SYD" to "澳大利亚悉尼",
    "BOM" to "印度孟买",
    "BKK" to "泰国曼谷",
    "KUL" to "马来西亚吉隆坡",
    "DXB" to "阿联酋迪拜",
    "YYZ" to "加拿大多伦多"
)

private fun defaultSpoofHostFor(carrier: Carrier?): String = when (carrier) {
    Carrier.UNICOM -> "m.client.10010.com"
    Carrier.TELECOM -> "ltetp.tv189.com"
    Carrier.MOBILE, null -> "pull.free.video.10086.cn"
}

internal fun sanitizeSpoofHostInput(raw: String): String {
    return HostBatchParser.parseHosts(raw, maxHosts = 1).firstOrNull().orEmpty()
}

internal fun shouldPromptMeteredSpeedTestConfirmation(
    hasWifi: Boolean,
    isDirectCellularWarning: Boolean,
    spoofModeEnabled: Boolean,
    maxTotalQuotaBytes: Long,
    isUnlimitedQuota: Boolean
): Boolean {
    if (hasWifi) return false
    if (isUnlimitedQuota || maxTotalQuotaBytes > 30L * 1024L * 1024L) return true
    return isDirectCellularWarning && !spoofModeEnabled
}

internal fun formatSpeedTestIpTransitionNotice(
    beforeIp: String,
    afterIp: String,
    maskIp: Boolean
): String {
    val shownAfter = if (maskIp) FlowCalculator.maskIpForShare(afterIp) else afterIp
    if (afterIp.isBlank()) return "切 IP 后重检完成"
    return if (beforeIp.isNotBlank() && afterIp != beforeIp) {
        val shownBefore = if (maskIp) FlowCalculator.maskIpForShare(beforeIp) else beforeIp
        "已切换 IP：$shownBefore → $shownAfter"
    } else {
        "IP 未变化（仍为 $shownAfter）"
    }
}

private fun buildDeferredCellularInspectState(): NetworkInspectResult = NetworkInspectResult(
    isLoading = false,
    isDeferredCellularGuard = true,
    domestic = IpEndpointInfo(error = "待点击检测"),
    overseas = IpEndpointInfo(error = "待点击检测"),
    localIpSummary = detectLocalInterfaceIps(),
    cfEdgeSummary = "点右上「刷新IP」按需检测",
    ipv6Summary = "待检测"
)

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

    var selectedNodeIdx by remember { mutableIntStateOf(0) }
    var selectedQuotaIdx by remember(initialSpoofHost) {
        mutableIntStateOf(if (!initialSpoofHost.isNullOrBlank()) 0 else 1)
    }
    var liveNetEnv by remember { mutableStateOf(NetworkEnvInspector.inspect(context)) }
    var spoofModeEnabled by remember(initialSpoofHost) {
        mutableStateOf(!initialSpoofHost.isNullOrBlank())
    }
    var spoofHostText by remember(activeAccount?.carrier, initialSpoofHost) {
        mutableStateOf(
            initialSpoofHost?.takeIf { it.isNotBlank() } ?: defaultSpoofHostFor(activeAccount?.carrier)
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
            if (liveNetEnv.isDirectCellularWarning) buildDeferredCellularInspectState()
            else NetworkInspectResult(isLoading = true)
        )
    }
    var maskIpEnabled by remember { mutableStateOf(false) }
    var copiedTip by remember { mutableStateOf<String?>(null) }
    var isSwitchingIp by remember { mutableStateOf(false) }
    var awaitSwitchIpOnResume by remember { mutableStateOf(false) }
    var previousSwitchIp by remember { mutableStateOf("") }
    var switchIpComparePair by remember { mutableStateOf<Pair<String, String>?>(null) }
    var switchIpNotice by remember { mutableStateOf<String?>(null) }
    var showMeteredConfirmDialog by remember { mutableStateOf(false) }
    var showClearHistoryConfirm by remember { mutableStateOf(false) }
    var preTestSnapshot by remember { mutableStateOf<FlowSnapshot?>(null) }
    var preTestAccountId by remember { mutableStateOf<String?>(null) }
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
            val res = runComprehensiveIpInspect(inspectCalls)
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
        stopFlag.set(false)
        didRecordRun = false
        recheckCountdownSec = 0
        preTestSnapshot = latestSnapshot
        preTestAccountId = activeAccount?.id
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
                // Stage 1: Ping & Jitter
                stage = SpeedStage.PING
                val rtts = mutableListOf<Double>()
                launchPingSamples(node.pingUrl, activeCalls, stopFlag, rtts)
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

                // Stage 2: Multi-stream Steady-State Download
                stage = SpeedStage.DOWNLOAD
                val sanitizedSpoof = if (spoofModeEnabled) sanitizeSpoofHostInput(spoofHostText) else ""
                val dlMbps = runDownloadPhase(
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
                    progress = 0.16f + frac * 0.46f
                }
                if (stopFlag.get()) {
                    stage = SpeedStage.STOPPED
                    return@launch
                }
                downloadMbps = dlMbps
                if (dlMbps > peakMbps) peakMbps = dlMbps
                totalUsedBytes = downCounter.get() + upCounter.get()
                liveMbps = 0.0
                progress = if (quota.maxUploadBytes <= 0L) 1f else 0.64f

                if (quota.maxUploadBytes > 0L) {
                    // Stage 3: Multi-stream Steady-State Upload
                    stage = SpeedStage.UPLOAD
                    val ulMbps = runUploadPhase(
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

    val barBg = colors.glassSurfaceStrong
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
            // Top bar with adaptive safe top inset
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
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "测速与网络检测",
                            color = colors.textPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                        Text(
                            text = "${SPEED_NODES[selectedNodeIdx].label} · 双出口IP与精准测速",
                            color = colors.textSecondary,
                            fontSize = 11.sp,
                            maxLines = 1
                        )
                    }

                    Text(
                        text = if (isRunning) "停止" else "重测",
                        color = if (isRunning) iosRed else iosBlue,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable {
                                if (isRunning) {
                                    cancelRunningTest()
                                    stage = SpeedStage.STOPPED
                                } else {
                                    requestStartTest()
                                }
                            }
                            .padding(vertical = 6.dp, horizontal = 2.dp)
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

            // Middle Scrollable Content
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Pre-flight Network Environment Guard for Zero-Leak Verification
                val isUnspoofedDirectCellular = liveNetEnv.isDirectCellularWarning && !spoofModeEnabled
                val guardColor = when {
                    liveNetEnv.hasWifi || isUnspoofedDirectCellular -> iosOrange
                    liveNetEnv.hasVpn && liveNetEnv.hasCellular -> iosBlue
                    else -> iosGreen
                }
                val guardText = when {
                    liveNetEnv.hasWifi ->
                        "⚠️ 当前处于 Wi-Fi 环境，测速不经过流量卡计费；如需实测免流防跳点请先关闭 Wi-Fi 切换蜂窝数据"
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

                // Card 1: Comprehensive Network & Dual-Exit IP Dashboard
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

                // Card 2: Big Speedometer Gauge Card
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(colors.glassSurfaceStrong)
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier.size(136.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        val trackColor = colors.dividerColor.copy(alpha = 0.45f)
                        val sweep = (progress.coerceIn(0f, 1f)) * 270f
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val strokeW = 12.dp.toPx()
                            val inset = strokeW / 2f
                            val arcSize = Size(size.width - strokeW, size.height - strokeW)
                            drawArc(
                                color = trackColor,
                                startAngle = 135f,
                                sweepAngle = 270f,
                                useCenter = false,
                                topLeft = Offset(inset, inset),
                                size = arcSize,
                                style = Stroke(width = strokeW, cap = StrokeCap.Round)
                            )
                            if (sweep > 0.5f) {
                                drawArc(
                                    color = activeColor,
                                    startAngle = 135f,
                                    sweepAngle = sweep,
                                    useCenter = false,
                                    topLeft = Offset(inset, inset),
                                    size = arcSize,
                                    style = Stroke(width = strokeW, cap = StrokeCap.Round)
                                )
                            }
                        }

                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            val bigVal = when {
                                stage == SpeedStage.DOWNLOAD || stage == SpeedStage.UPLOAD -> liveMbps
                                stage == SpeedStage.DONE -> downloadMbps
                                else -> downloadMbps
                            }
                            Text(
                                text = String.format(Locale.US, "%.1f", bigVal),
                                color = colors.textPrimary,
                                fontSize = 34.sp,
                                fontWeight = FontWeight.Bold,
                                style = TextStyle(fontFeatureSettings = "tnum")
                            )
                            Text(
                                text = "Mbps (${String.format(Locale.US, "%.1f", bigVal / 8.0)} MB/s)",
                                color = colors.textSecondary,
                                fontSize = 11.5.sp,
                                style = TextStyle(fontFeatureSettings = "tnum")
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    val isDownloadOnlyStage = stage == SpeedStage.DONE &&
                        QUOTA_PRESETS[selectedQuotaIdx].maxUploadBytes <= 0L
                    Text(
                        text = if (isDownloadOnlyStage) "测速完成 · 仅下行验跳" else stage.label,
                        color = activeColor,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!errorMsg.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = errorMsg!!,
                            color = iosRed,
                            fontSize = 12.sp
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SpeedMetricTile(
                            label = "下行速率",
                            value = if (downloadMbps > 0.0) "${String.format(Locale.US, "%.1f", downloadMbps)} Mbps" else "--",
                            sub = if (downloadMbps > 0.0) "${String.format(Locale.US, "%.2f", downloadMbps / 8.0)} MB/s" else "",
                            accent = iosBlue,
                            modifier = Modifier.weight(1f)
                        )
                        val isDownloadOnlyPreset = QUOTA_PRESETS[selectedQuotaIdx].maxUploadBytes <= 0L
                        SpeedMetricTile(
                            label = "上行速率",
                            value = when {
                                isDownloadOnlyPreset && (stage == SpeedStage.DONE || isRunning) -> "仅下行验跳"
                                uploadMbps > 0.0 -> "${String.format(Locale.US, "%.1f", uploadMbps)} Mbps"
                                else -> "--"
                            },
                            sub = if (uploadMbps > 0.0) "${String.format(Locale.US, "%.2f", uploadMbps / 8.0)} MB/s" else "",
                            accent = iosGreen,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SpeedMetricTile(
                            label = "延迟 / 抖动",
                            value = if (pingMs > 0.0) "${pingMs.toInt()} ms" else "--",
                            sub = if (jitterMs > 0.0) "抖动 ${String.format(Locale.US, "%.1f", jitterMs)} ms" else "",
                            accent = iosOrange,
                            modifier = Modifier.weight(1f)
                        )
                        SpeedMetricTile(
                            label = "峰值 / 耗流",
                            value = if (peakMbps > 0.0) "${String.format(Locale.US, "%.1f", peakMbps)} Mbps" else "--",
                            sub = if (totalUsedBytes > 0L) {
                                "消耗 ${String.format(Locale.US, "%.1f", totalUsedBytes / (1024.0 * 1024.0))} MB"
                            } else "",
                            accent = colors.textPrimary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                // Card 2B: Pre/Post Free-Flow Jump Verification Loop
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
                    val verdictText = verdict.summary
                    val verdictColor = when (verdict.level) {
                        FlowCalculator.FreeFlowVerdictLevel.EXEMPT_PASS -> iosGreen
                        FlowCalculator.FreeFlowVerdictLevel.JUMP_FAIL -> iosRed
                        FlowCalculator.FreeFlowVerdictLevel.WIFI_INVALID -> iosOrange
                        FlowCalculator.FreeFlowVerdictLevel.BILLING_DELAY -> iosOrange
                        FlowCalculator.FreeFlowVerdictLevel.PENDING_REFRESH -> iosBlue
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(colors.glassSurfaceStrong)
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
                            text = verdictText,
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

                // Card 3: Node & Quota Controls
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
                            items = SPEED_NODES.map { it.label },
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
                            items = listOf("标准直连测速", "HTTP免流混淆头"),
                            selectedIndex = if (spoofModeEnabled) 1 else 0,
                            onSelect = { if (!isRunning) spoofModeEnabled = (it == 1) }
                        )

                        if (spoofModeEnabled) {
                            val spoofPresets = listOf(
                                "移动视频" to "pull.free.video.10086.cn",
                                "联通手厅" to "m.client.10010.com",
                                "电信视讯" to "ltetp.tv189.com",
                                "阿里系" to "gw.alicdn.com"
                            )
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

                // Card 4: Persistent Speed Test History
                if (speedHistory.isNotEmpty()) {
                    val histTimeFmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(colors.glassSurfaceStrong)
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
                                        text = "${rec.nodeName} · ${histTimeFmt.format(Date(rec.timestampMillis))}",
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
                                        fontSize = 10.5.sp,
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

            // Fixed Bottom CTA Bar anchored with adaptive navigation bar clearance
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
        }
        }

        if (showMeteredConfirmDialog) {
            val quota = QUOTA_PRESETS[selectedQuotaIdx]
            val estimatedMb = (quota.maxDownloadBytes + quota.maxUploadBytes) / (1024L * 1024L)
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

@Composable
private fun NetworkIpDashboardCard(
    state: NetworkInspectResult,
    copiedTip: String?,
    maskIpEnabled: Boolean,
    isSwitchingIp: Boolean,
    switchIpNotice: String?,
    onToggleMaskIp: () -> Unit,
    onSwitchIp: () -> Unit,
    onRefresh: () -> Unit,
    onCopyEndpoint: (String, IpEndpointInfo) -> Unit
) {
    val colors = LocalLiquidColors.current

    val routeBadge = remember(state) {
        val dom = state.domestic
        val ovs = state.overseas
        when {
            state.isDeferredCellularGuard ->
                "蜂窝直连防跳保护 · 点右上「刷新IP」按需检测" to colors.accentOrange
            state.isLoading && dom.ip.isBlank() && ovs.ip.isBlank() ->
                "正在检测出口线路..." to colors.textSecondary
            dom.ip.isNotBlank() && ovs.ip.isNotBlank() && dom.ip != ovs.ip && dom.isChinaIp == true ->
                "分流代理 · 国内直连 / 国外走代理" to colors.accentBlue
            dom.ip.isNotBlank() && dom.ip == ovs.ip && dom.isChinaIp == true ->
                "全局直连 · 未开启海外分流" to colors.accentGreen
            dom.isChinaIp == false ->
                "全局代理 · 国内流量亦经代理(注意跳点)" to colors.accentOrange
            ovs.ip.isNotBlank() && dom.ip.isBlank() ->
                "海外/代理连通 · 国内接口超时" to colors.accentOrange
            dom.ip.isNotBlank() && ovs.ip.isBlank() ->
                "纯国内直连 · 国际出口不可达" to colors.accentGreen
            else ->
                "网络异常 · 请检查网络连接" to colors.accentRed
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(colors.glassSurfaceStrong)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Header + Refresh + Routing Pill
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = "出口 IP 与分流诊断",
                    color = colors.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!copiedTip.isNullOrBlank()) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = copiedTip,
                        color = colors.accentGreen,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(colors.accentGreen.copy(alpha = 0.14f))
                            .padding(horizontal = 7.dp, vertical = 2.dp)
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text(
                    text = if (maskIpEnabled) "显IP" else "隐IP",
                    color = if (maskIpEnabled) colors.accentGreen else colors.textSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (maskIpEnabled) colors.accentGreen.copy(alpha = 0.16f) else colors.pillTrack)
                        .clickable(onClick = onToggleMaskIp)
                        .padding(horizontal = 7.dp, vertical = 4.dp)
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(colors.accentOrange.copy(alpha = 0.14f))
                        .clickable(enabled = !isSwitchingIp && !state.isLoading, onClick = onSwitchIp)
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    if (isSwitchingIp) {
                        CircularProgressIndicator(
                            color = colors.accentOrange,
                            strokeWidth = 1.6.dp,
                            modifier = Modifier.size(12.dp)
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.SwapHoriz,
                            contentDescription = "切IP",
                            tint = colors.accentOrange,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                    Spacer(Modifier.width(3.dp))
                    Text(
                        text = if (isSwitchingIp) "切换中" else "切IP",
                        color = colors.accentOrange,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(colors.accentBlue.copy(alpha = 0.12f))
                        .clickable(enabled = !state.isLoading, onClick = onRefresh)
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                ) {
                    if (state.isLoading) {
                        CircularProgressIndicator(
                            color = colors.accentBlue,
                            strokeWidth = 1.6.dp,
                            modifier = Modifier.size(12.dp)
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "刷新IP",
                            tint = colors.accentBlue,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = if (state.isLoading) "检测中" else "刷新IP",
                        color = colors.accentBlue,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        if (!switchIpNotice.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.accentOrange.copy(alpha = if (colors.isDark) 0.18f else 0.10f))
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text(
                    text = switchIpNotice,
                    color = colors.accentOrange,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // Route status banner pill
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(routeBadge.second.copy(alpha = if (colors.isDark) 0.16f else 0.10f))
                .padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Text(
                text = routeBadge.first,
                color = routeBadge.second,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        // Two-column Domestic vs Overseas IP Cards
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            IpExitTile(
                title = "国内直连出口",
                iconTint = colors.accentGreen,
                isGlobalIcon = false,
                info = state.domestic,
                maskIpEnabled = maskIpEnabled,
                isLoading = state.isLoading,
                isDeferred = state.isDeferredCellularGuard,
                modifier = Modifier.weight(1f),
                onClick = { onCopyEndpoint("国内IP", state.domestic) }
            )
            IpExitTile(
                title = "国外 / 代理出口",
                iconTint = colors.accentBlue,
                isGlobalIcon = true,
                info = state.overseas,
                maskIpEnabled = maskIpEnabled,
                isLoading = state.isLoading,
                isDeferred = state.isDeferredCellularGuard,
                modifier = Modifier.weight(1f),
                onClick = { onCopyEndpoint("国外IP", state.overseas) }
            )
        }

        // Local NIC IP, CF CDN node & IPv6 row
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(colors.pillTrack)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "本机网卡 IP",
                    color = colors.textSecondary,
                    fontSize = 11.sp
                )
                Text(
                    text = if (maskIpEnabled && state.localIpSummary.isNotBlank() && state.localIpSummary != "-") {
                        "已脱敏隐藏"
                    } else {
                        state.localIpSummary
                    },
                    color = colors.textPrimary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 8.dp)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "CF 边缘节点",
                    color = colors.textSecondary,
                    fontSize = 11.sp
                )
                Text(
                    text = state.cfEdgeSummary,
                    color = colors.textPrimary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 8.dp)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "IPv6 协议支持",
                    color = colors.textSecondary,
                    fontSize = 11.sp
                )
                Text(
                    text = if (maskIpEnabled && state.ipv6Summary.contains(":")) {
                        "已启用 (地址已脱敏)"
                    } else {
                        state.ipv6Summary
                    },
                    color = if (state.ipv6Summary.startsWith("已启用")) colors.accentGreen else colors.textSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 8.dp)
                )
            }
        }

        // 4-Target Warmed Latency Strip
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            state.latencyTargets.forEach { (name, rtt) ->
                val rttColor = when {
                    rtt == null -> colors.textTertiary
                    rtt < 90 -> colors.accentGreen
                    rtt < 250 -> colors.accentOrange
                    else -> colors.accentRed
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(9.dp))
                        .background(colors.pillTrack)
                        .padding(vertical = 6.dp, horizontal = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = name,
                        color = colors.textSecondary,
                        fontSize = 10.5.sp,
                        maxLines = 1
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = rtt?.let { "${it} ms" } ?: when {
                            state.isLoading -> "..."
                            state.isDeferredCellularGuard -> "待测"
                            else -> "超时"
                        },
                        color = rttColor,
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

@Composable
private fun IpExitTile(
    title: String,
    iconTint: Color,
    isGlobalIcon: Boolean,
    info: IpEndpointInfo,
    maskIpEnabled: Boolean,
    isLoading: Boolean,
    isDeferred: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = LocalLiquidColors.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(colors.pillTrack)
            .clickable(enabled = info.ip.isNotBlank(), onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (isGlobalIcon) Icons.Rounded.Public else Icons.Rounded.Language,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(13.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = title,
                    color = colors.textSecondary,
                    fontSize = 11.sp,
                    maxLines = 1
                )
            }
            if (info.ip.isNotBlank()) {
                Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = "复制IP",
                    tint = colors.textTertiary,
                    modifier = Modifier.size(11.dp)
                )
            }
        }

        Text(
            text = when {
                info.ip.isNotBlank() -> if (maskIpEnabled) FlowCalculator.maskIpForShare(info.ip) else info.ip
                isLoading -> "查询中..."
                else -> info.error ?: "不可达"
            },
            color = if (info.ip.isNotBlank()) colors.textPrimary else colors.textTertiary,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Bold,
            style = TextStyle(fontFeatureSettings = "tnum"),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        val subLine = buildString {
            if (info.location.isNotBlank()) append(info.location)
            if (info.ispOrAsn.isNotBlank()) {
                if (isNotEmpty()) append(" · ")
                append(info.ispOrAsn)
            }
            if (isEmpty() && info.rttMs != null) {
                append("${info.rttMs} ms")
            }
        }
        Text(
            text = subLine.ifBlank {
                when {
                    isLoading -> "等待响应"
                    isDeferred -> "点右上刷新IP"
                    else -> "点击刷新重试"
                }
            },
            color = colors.textSecondary,
            fontSize = 10.5.sp,
            lineHeight = 14.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SpeedMetricTile(
    label: String,
    value: String,
    sub: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    val colors = LocalLiquidColors.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(colors.pillTrack)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Text(
            text = label,
            color = colors.textSecondary,
            fontSize = 11.sp,
            maxLines = 1
        )
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = value,
            color = accent,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            style = TextStyle(fontFeatureSettings = "tnum"),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (sub.isNotBlank()) {
            Spacer(modifier = Modifier.height(1.dp))
            Text(
                text = sub,
                color = colors.textTertiary,
                fontSize = 10.5.sp,
                style = TextStyle(fontFeatureSettings = "tnum"),
                maxLines = 1
            )
        }
    }
}

private suspend fun runComprehensiveIpInspect(
    inspectCalls: MutableList<Call>
): NetworkInspectResult = withContext(Dispatchers.IO) {
    val domDeferred = async { fetchDomesticExitInfo(inspectCalls) }
    val ovsDeferred = async { fetchOverseasExitInfo(inspectCalls) }
    val cfDeferred = async { fetchCloudflareTraceSummary(inspectCalls) }
    val v6Deferred = async { fetchIpv6Status(inspectCalls) }
    val latDeferred = async {
        listOf(
            async { "国内直连" to measureWarmedHttpRtt("https://connect.rom.miui.com/generate_204", inspectCalls) },
            async {
                "腾讯免流" to measureWarmedHttpRtt(
                    "https://dldir1.qq.com/weixin/Windows/WeChatSetup.exe",
                    inspectCalls,
                    byteZeroOnly = true
                )
            },
            async { "国际CF" to measureWarmedHttpRtt("https://cp.cloudflare.com/generate_204", inspectCalls) },
            async { "Google" to measureWarmedHttpRtt("https://www.gstatic.com/generate_204", inspectCalls) }
        ).map { it.await() }
    }

    NetworkInspectResult(
        isLoading = false,
        domestic = domDeferred.await(),
        overseas = ovsDeferred.await(),
        localIpSummary = detectLocalInterfaceIps(),
        cfEdgeSummary = cfDeferred.await(),
        ipv6Summary = v6Deferred.await(),
        latencyTargets = latDeferred.await()
    )
}

private fun detectLocalInterfaceIps(): String {
    val ips = runCatching {
        val list = mutableListOf<String>()
        val ifaces = NetworkInterface.getNetworkInterfaces()
        if (ifaces != null) {
            while (ifaces.hasMoreElements()) {
                val nif = ifaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val hostAddr = addr.hostAddress?.trim().orEmpty()
                        if (hostAddr.isNotBlank() && hostAddr !in list) {
                            list += hostAddr
                        }
                    }
                }
            }
        }
        list
    }.getOrDefault(emptyList())
    return if (ips.isEmpty()) "未获取到内网 IP" else ips.take(2).joinToString(" / ")
}

private fun executeGetString(url: String, calls: MutableList<Call>, byteZeroOnly: Boolean = false): Pair<Int, String>? {
    val req = Request.Builder()
        .url(url)
        .get()
        .header("User-Agent", SPEED_UA)
        .header("Cache-Control", "no-store")
        .apply {
            if (byteZeroOnly) header("Range", "bytes=0-0")
        }
        .build()
    val call = IP_INSPECT_CLIENT.newCall(req)
    calls += call
    return try {
        call.execute().use { resp ->
            resp.code to resp.body?.string().orEmpty().trim()
        }
    } catch (_: Exception) {
        null
    } finally {
        calls -= call
    }
}

private fun fetchDomesticExitInfo(calls: MutableList<Call>): IpEndpointInfo {
    val t0 = System.nanoTime()
    // Primary: myip.ipip.net/json
    executeGetString("https://myip.ipip.net/json", calls)?.let { (code, body) ->
        if (code in 200..299 && body.startsWith("{")) {
            val rtt = ((System.nanoTime() - t0) / 1_000_000L).toInt()
            runCatching {
                val obj = JSONObject(body)
                if (obj.optString("ret") == "ok") {
                    val data = obj.optJSONObject("data")
                    val ip = data?.optString("ip", "").orEmpty().trim()
                    val locArr = data?.optJSONArray("location")
                    val parts = buildList {
                        if (locArr != null) {
                            for (i in 0 until locArr.length()) {
                                val s = locArr.optString(i, "").trim()
                                if (s.isNotEmpty()) add(s)
                            }
                        }
                    }
                    if (ip.isNotBlank()) {
                        val country = parts.firstOrNull().orEmpty()
                        val isp = if (parts.size >= 4) parts.last() else ""
                        val geo = parts.drop(1).let { if (isp.isNotBlank() && it.size > 1) it.dropLast(1) else it }
                            .distinct().joinToString(" ")
                        val finalGeo = listOf(country, geo).filter { it.isNotBlank() }.distinct().joinToString(" · ")
                        return IpEndpointInfo(
                            ip = ip,
                            location = finalGeo.ifBlank { country },
                            ispOrAsn = isp,
                            rttMs = rtt,
                            isChinaIp = country.contains("中国")
                        )
                    }
                }
            }
        }
    }

    // Fallback 1: Tencent News ip2city
    val t1 = System.nanoTime()
    executeGetString("https://r.inews.qq.com/api/ip2city", calls)?.let { (code, body) ->
        if (code in 200..299 && body.startsWith("{")) {
            val rtt = ((System.nanoTime() - t1) / 1_000_000L).toInt()
            runCatching {
                val obj = JSONObject(body)
                val ip = obj.optString("ip", "").trim()
                if (ip.isNotBlank()) {
                    val country = obj.optString("country", "").trim()
                    val prov = obj.optString("province", "").trim()
                    val city = obj.optString("city", "").trim()
                    val isp = obj.optString("isp", "").trim()
                    val geo = listOf(country, prov, city).filter { it.isNotBlank() }.distinct().joinToString(" ")
                    return IpEndpointInfo(
                        ip = ip,
                        location = geo,
                        ispOrAsn = isp,
                        rttMs = rtt,
                        isChinaIp = country.contains("中国") || country.equals("China", ignoreCase = true)
                    )
                }
            }
        }
    }

    // Fallback 2: plain IPv4
    val t2 = System.nanoTime()
    executeGetString("https://4.ipw.cn", calls)?.let { (code, body) ->
        if (code in 200..299 && body.count { it == '.' } == 3) {
            return IpEndpointInfo(
                ip = body,
                location = "中国直连",
                rttMs = ((System.nanoTime() - t2) / 1_000_000L).toInt(),
                isChinaIp = true
            )
        }
    }

    return IpEndpointInfo(error = "国内接口超时")
}

private fun fetchOverseasExitInfo(calls: MutableList<Call>): IpEndpointInfo {
    val t0 = System.nanoTime()
    // Primary: ipwho.is Chinese localization + full ASN/ISP
    executeGetString("https://ipwho.is/?lang=zh-CN", calls)?.let { (code, body) ->
        if (code in 200..299 && body.startsWith("{")) {
            val rtt = ((System.nanoTime() - t0) / 1_000_000L).toInt()
            runCatching {
                val obj = JSONObject(body)
                val ip = obj.optString("ip", "").trim()
                if (obj.optBoolean("success", true) && ip.isNotBlank()) {
                    val country = obj.optString("country", "").trim()
                    val region = obj.optString("region", "").trim()
                    val city = obj.optString("city", "").trim()
                    val conn = obj.optJSONObject("connection")
                    val asn = conn?.optInt("asn", 0) ?: 0
                    val isp = conn?.optString("isp", "").orEmpty()
                        .ifBlank { conn?.optString("org", "").orEmpty() }
                        .trim()
                    val geo = listOf(country, region, city)
                        .filter { it.isNotBlank() }
                        .distinct()
                        .take(3)
                        .joinToString(" ")
                    val asnText = buildString {
                        if (asn > 0) append("AS$asn")
                        if (isp.isNotBlank()) {
                            if (isNotEmpty()) append(" ")
                            append(isp)
                        }
                    }
                    val countryCode = obj.optString("country_code", "").uppercase(Locale.US)
                    return IpEndpointInfo(
                        ip = ip,
                        location = geo,
                        ispOrAsn = asnText,
                        rttMs = rtt,
                        isChinaIp = countryCode == "CN" || country.contains("中国")
                    )
                }
            }
        }
    }

    // Fallback: ipinfo.io/json
    val t1 = System.nanoTime()
    executeGetString("https://ipinfo.io/json", calls)?.let { (code, body) ->
        if (code in 200..299 && body.startsWith("{")) {
            val rtt = ((System.nanoTime() - t1) / 1_000_000L).toInt()
            runCatching {
                val obj = JSONObject(body)
                val ip = obj.optString("ip", "").trim()
                if (ip.isNotBlank()) {
                    val country = obj.optString("country", "").trim()
                    val region = obj.optString("region", "").trim()
                    val city = obj.optString("city", "").trim()
                    val org = obj.optString("org", "").trim()
                    val geo = listOf(country, region, city).filter { it.isNotBlank() }.distinct().joinToString(" ")
                    return IpEndpointInfo(
                        ip = ip,
                        location = geo,
                        ispOrAsn = org,
                        rttMs = rtt,
                        isChinaIp = country.equals("CN", ignoreCase = true)
                    )
                }
            }
        }
    }

    return IpEndpointInfo(error = "国外出口不可达")
}

private fun fetchCloudflareTraceSummary(calls: MutableList<Call>): String {
    val resp = executeGetString("https://www.cloudflare.com/cdn-cgi/trace", calls) ?: return "未连接"
    if (resp.first !in 200..299 || resp.second.isBlank()) return "不可用"
    val map = LinkedHashMap<String, String>()
    resp.second.lines().forEach { line ->
        val idx = line.indexOf('=')
        if (idx > 0) {
            map[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
        }
    }
    val colo = map["colo"].orEmpty().uppercase(Locale.US)
    val loc = map["loc"].orEmpty().uppercase(Locale.US)
    val tls = map["tls"].orEmpty()
    val warp = map["warp"].orEmpty()
    val cityCn = CF_COLO_NAMES[colo]
    return buildString {
        if (colo.isNotBlank()) append(colo) else append("Edge")
        if (!cityCn.isNullOrBlank()) append(" $cityCn") else if (loc.isNotBlank()) append(" ($loc)")
        if (tls.isNotBlank()) append(" · $tls")
        if (warp == "on" || warp == "plus") append(" · WARP")
    }
}

private fun fetchIpv6Status(calls: MutableList<Call>): String {
    for (url in listOf("https://6.ipw.cn", "https://api6.ipify.org")) {
        val res = executeGetString(url, calls)
        val ip = res?.second.orEmpty().trim()
        if (res != null && res.first in 200..299 && ip.contains(':') && ip.length in 4..46) {
            return "已启用 ($ip)"
        }
    }
    return "未启用 (仅 IPv4)"
}

private fun measureWarmedHttpRtt(
    url: String,
    calls: MutableList<Call>,
    byteZeroOnly: Boolean = false
): Int? {
    // 1 warmup + 1 timed keep-alive HTTP RTT
    repeat(2) { round ->
        val req = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", SPEED_UA)
            .header("Cache-Control", "no-store")
            .apply { if (byteZeroOnly) header("Range", "bytes=0-0") }
            .build()
        val call = IP_INSPECT_CLIENT.newCall(req)
        calls += call
        val t0 = System.nanoTime()
        val ok = try {
            call.execute().use { resp ->
                resp.body?.close()
                resp.code in 200..399
            }
        } catch (_: Exception) {
            false
        } finally {
            calls -= call
        }
        if (round == 1 && ok) {
            return ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
        }
        if (!ok) return null
    }
    return null
}

private suspend fun launchPingSamples(
    url: String,
    activeCalls: MutableList<Call>,
    stopFlag: AtomicBoolean,
    outSamplesMs: MutableList<Double>
) = withContext(Dispatchers.IO) {
    for (i in 0 until 7) {
        if (stopFlag.get()) break
        val req = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", SPEED_UA)
            .header("Cache-Control", "no-store")
            .build()
        val call = SPEED_TEST_CLIENT.newCall(req)
        activeCalls += call
        val t0 = System.nanoTime()
        val ok = runCatching {
            call.execute().use { resp ->
                resp.body?.close()
                resp.code in 200..399
            }
        }.getOrDefault(false)
        activeCalls -= call
        val rttMs = (System.nanoTime() - t0) / 1_000_000.0
        if (i > 0 && ok) {
            outSamplesMs += rttMs
        }
    }
}

private suspend fun runDownloadPhase(
    node: SpeedTestNode,
    maxBytes: Long,
    isUnlimited: Boolean,
    spoofOnlineHost: String = "",
    counter: AtomicLong,
    stopFlag: AtomicBoolean,
    activeCalls: MutableList<Call>,
    onTick: (instMbps: Double, fraction: Float) -> Unit
): Double = withContext(Dispatchers.IO) {
    val startNs = System.nanoTime()
    val durationMs = if (isUnlimited) 12_000L else 5500L
    val warmupThresholdNs = 700_000_000L

    val phaseDone = AtomicBoolean(false)
    val warmupCaptured = AtomicBoolean(false)
    val warmupBytes = AtomicLong(0L)
    val warmupNs = AtomicLong(startNs)
    val endBytes = AtomicLong(0L)
    val endNs = AtomicLong(startNs)
    val phaseCalls = Collections.synchronizedList(mutableListOf<Call>())

    fun finishPhase() {
        if (phaseDone.compareAndSet(false, true)) {
            endBytes.set(counter.get())
            endNs.set(System.nanoTime())
            synchronized(phaseCalls) {
                phaseCalls.forEach { runCatching { it.cancel() } }
                phaseCalls.clear()
            }
        }
    }

    val samplerJob = launch(Dispatchers.Main) {
        var prevBytes = 0L
        var prevNs = startNs
        var emaMbps = 0.0
        while (isActive && !phaseDone.get() && !stopFlag.get()) {
            delay(150L)
            val curBytes = counter.get()
            val nowNs = System.nanoTime()
            if (!warmupCaptured.get() && (nowNs - startNs) >= warmupThresholdNs) {
                if (warmupCaptured.compareAndSet(false, true)) {
                    warmupBytes.set(curBytes)
                    warmupNs.set(nowNs)
                }
            }
            val dtSec = ((nowNs - prevNs) / 1_000_000_000.0).coerceAtLeast(0.05)
            val instMbps = ((curBytes - prevBytes) * 8.0) / (dtSec * 1_000_000.0)
            emaMbps = if (emaMbps <= 0.0) instMbps else (emaMbps * 0.45 + instMbps * 0.55)
            prevBytes = curBytes
            prevNs = nowNs

            val timeFrac = ((nowNs - startNs) / 1_000_000.0 / durationMs).toFloat()
            val byteFrac = if (isUnlimited) 0f else (curBytes.toFloat() / maxBytes.toFloat())
            onTick(emaMbps.coerceAtLeast(0.0), maxOf(timeFrac, byteFrac).coerceIn(0f, 1f))
        }
    }

    val watchdogJob = launch {
        while (isActive && !phaseDone.get()) {
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            if (stopFlag.get() || counter.get() >= maxBytes || elapsedMs >= durationMs) {
                finishPhase()
                break
            }
            delay(50L)
        }
    }

    val cleanSpoofHost = sanitizeSpoofHostInput(spoofOnlineHost)
    val effectiveDownloadUrl = if (cleanSpoofHost.isNotEmpty()) {
        "http://mirrors.aliyun.com/ubuntu/ls-lR.gz"
    } else {
        node.downloadUrl
    }
    val effectiveUseRange = if (cleanSpoofHost.isNotEmpty()) true else node.useRangeHeader
    val effectiveMaxRange = if (cleanSpoofHost.isNotEmpty()) 38_000_000L else node.maxRangeEndByte

    coroutineScope {
        repeat(6) { streamIdx ->
            launch {
                val buf = ByteArray(64 * 1024)
                var iter = 0
                while (!phaseDone.get() && !stopFlag.get() && counter.get() < maxBytes) {
                    val reqBuilder = Request.Builder()
                        .url(effectiveDownloadUrl)
                        .get()
                        .header("User-Agent", SPEED_UA)
                        .header("Accept-Encoding", "identity")
                        .header("Cache-Control", "no-store")
                    if (cleanSpoofHost.isNotEmpty()) {
                        reqBuilder.header("X-Online-Host", cleanSpoofHost)
                        reqBuilder.header("X-Forwarded-Host", cleanSpoofHost)
                    }
                    if (effectiveUseRange) {
                        val half = (effectiveMaxRange / 2L).coerceAtLeast(1L)
                        val rangeStart = ((streamIdx + iter * 6) * 4_194_304L) % half
                        val rangeEnd = minOf(rangeStart + 8_388_607L, effectiveMaxRange)
                        reqBuilder.header("Range", "bytes=$rangeStart-$rangeEnd")
                    }
                    val builtReq = runCatching { reqBuilder.build() }.getOrNull() ?: break
                    val call = SPEED_TEST_CLIENT.newCall(builtReq)
                    phaseCalls += call
                    activeCalls += call
                    runCatching {
                        call.execute().use { resp ->
                            if (resp.code !in 200..299) return@use
                            val stream = resp.body?.byteStream() ?: return@use
                            while (!phaseDone.get() && !stopFlag.get() && counter.get() < maxBytes) {
                                val n = stream.read(buf)
                                if (n <= 0) break
                                counter.addAndGet(n.toLong())
                                if (counter.get() >= maxBytes) {
                                    finishPhase()
                                    break
                                }
                            }
                        }
                    }
                    phaseCalls -= call
                    activeCalls -= call
                    iter++
                }
            }
        }
    }

    finishPhase()
    watchdogJob.cancel()
    samplerJob.cancel()

    val finalBytes = endBytes.get().coerceAtLeast(counter.get())
    val finalNs = endNs.get().coerceAtLeast(startNs + 100_000_000L)
    val postWarmupNs = finalNs - warmupNs.get()
    val postWarmupBytes = finalBytes - warmupBytes.get()
    if (warmupCaptured.get() && postWarmupNs >= 800_000_000L && postWarmupBytes > 0L) {
        (postWarmupBytes * 8.0) / ((postWarmupNs / 1_000_000_000.0) * 1_000_000.0)
    } else {
        val totalSec = ((finalNs - startNs) / 1_000_000_000.0).coerceAtLeast(0.1)
        (finalBytes * 8.0) / (totalSec * 1_000_000.0)
    }
}

private suspend fun runUploadPhase(
    node: SpeedTestNode,
    maxBytes: Long,
    isUnlimited: Boolean,
    upCounter: AtomicLong,
    stopFlag: AtomicBoolean,
    activeCalls: MutableList<Call>,
    onTick: (instMbps: Double, fraction: Float) -> Unit
): Double = withContext(Dispatchers.IO) {
    val startNs = System.nanoTime()
    val durationMs = if (isUnlimited) 8_000L else 4500L
    val warmupThresholdNs = 700_000_000L
    val octetsType = "application/octet-stream".toMediaType()
    val chunkSizeBytes = 16 * 1024
    val bodyPerPostBytes = 512L * 1024L
    val payloadChunk = rememberUploadChunk(chunkSizeBytes)

    val phaseDone = AtomicBoolean(false)
    val warmupCaptured = AtomicBoolean(false)
    val warmupBytes = AtomicLong(0L)
    val warmupNs = AtomicLong(startNs)
    val endBytes = AtomicLong(0L)
    val endNs = AtomicLong(startNs)
    val phaseCalls = Collections.synchronizedList(mutableListOf<Call>())

    fun finishPhase() {
        if (phaseDone.compareAndSet(false, true)) {
            endBytes.set(upCounter.get())
            endNs.set(System.nanoTime())
            synchronized(phaseCalls) {
                phaseCalls.forEach { runCatching { it.cancel() } }
                phaseCalls.clear()
            }
        }
    }

    val samplerJob = launch(Dispatchers.Main) {
        var prevBytes = 0L
        var prevNs = startNs
        var emaMbps = 0.0
        while (isActive && !phaseDone.get() && !stopFlag.get()) {
            delay(150L)
            val curBytes = upCounter.get()
            val nowNs = System.nanoTime()
            if (!warmupCaptured.get() && (nowNs - startNs) >= warmupThresholdNs) {
                if (warmupCaptured.compareAndSet(false, true)) {
                    warmupBytes.set(curBytes)
                    warmupNs.set(nowNs)
                }
            }
            val dtSec = ((nowNs - prevNs) / 1_000_000_000.0).coerceAtLeast(0.05)
            val instMbps = ((curBytes - prevBytes) * 8.0) / (dtSec * 1_000_000.0)
            emaMbps = if (emaMbps <= 0.0) instMbps else (emaMbps * 0.45 + instMbps * 0.55)
            prevBytes = curBytes
            prevNs = nowNs

            val timeFrac = ((nowNs - startNs) / 1_000_000.0 / durationMs).toFloat()
            val byteFrac = if (isUnlimited) 0f else (curBytes.toFloat() / maxBytes.toFloat())
            onTick(emaMbps.coerceAtLeast(0.0), maxOf(timeFrac, byteFrac).coerceIn(0f, 1f))
        }
    }

    val watchdogJob = launch {
        while (isActive && !phaseDone.get()) {
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            if (stopFlag.get() || upCounter.get() >= maxBytes || elapsedMs >= durationMs) {
                finishPhase()
                break
            }
            delay(50L)
        }
    }

    coroutineScope {
        repeat(4) {
            launch {
                while (!phaseDone.get() && !stopFlag.get() && upCounter.get() < maxBytes) {
                    val body = object : RequestBody() {
                        override fun contentType() = octetsType
                        override fun writeTo(sink: BufferedSink) {
                            var sent = 0L
                            while (sent < bodyPerPostBytes &&
                                !phaseDone.get() &&
                                !stopFlag.get() &&
                                upCounter.get() < maxBytes
                            ) {
                                sink.write(payloadChunk, 0, payloadChunk.size)
                                sink.flush()
                                sent += payloadChunk.size
                                val total = upCounter.addAndGet(payloadChunk.size.toLong())
                                if (total >= maxBytes) {
                                    finishPhase()
                                    break
                                }
                            }
                        }
                    }
                    val req = Request.Builder()
                        .url(node.uploadUrl)
                        .post(body)
                        .header("User-Agent", SPEED_UA)
                        .header("Cache-Control", "no-store")
                        .build()
                    val call = SPEED_TEST_CLIENT.newCall(req)
                    phaseCalls += call
                    activeCalls += call
                    runCatching {
                        call.execute().use { resp -> resp.body?.close() }
                    }
                    phaseCalls -= call
                    activeCalls -= call
                }
            }
        }
    }

    finishPhase()
    watchdogJob.cancel()
    samplerJob.cancel()

    val finalBytes = endBytes.get().coerceAtLeast(upCounter.get())
    val finalNs = endNs.get().coerceAtLeast(startNs + 100_000_000L)
    val postWarmupNs = finalNs - warmupNs.get()
    val postWarmupBytes = finalBytes - warmupBytes.get()
    if (warmupCaptured.get() && postWarmupNs >= 800_000_000L && postWarmupBytes > 0L) {
        (postWarmupBytes * 8.0) / ((postWarmupNs / 1_000_000_000.0) * 1_000_000.0)
    } else {
        val totalSec = ((finalNs - startNs) / 1_000_000_000.0).coerceAtLeast(0.1)
        (finalBytes * 8.0) / (totalSec * 1_000_000.0)
    }
}

private fun rememberUploadChunk(size: Int): ByteArray =
    ByteArray(size) { ((it * 31 + 17) and 0xFF).toByte() }
