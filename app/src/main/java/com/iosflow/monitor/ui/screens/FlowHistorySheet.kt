package com.iosflow.monitor.ui.screens

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Timeline
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.iosflow.monitor.data.AppTrafficRankingHelper
import com.iosflow.monitor.data.AppTrafficUsageItem
import com.iosflow.monitor.data.DeviceDailyTraffic
import com.iosflow.monitor.data.DeviceTrafficTracker
import com.iosflow.monitor.data.FlowCalculator
import com.iosflow.monitor.data.FlowStorage
import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.model.DailyFlowStat
import com.iosflow.monitor.model.FlowHistoryEntry
import com.iosflow.monitor.model.FlowSnapshot
import com.iosflow.monitor.ui.components.IosAlertDialog
import com.iosflow.monitor.ui.components.IosSegmentedControl
import com.iosflow.monitor.ui.components.LiquidGlassCard
import com.iosflow.monitor.ui.components.LiquidPillButton
import com.iosflow.monitor.ui.components.LiquidRealGlassBox
import com.iosflow.monitor.ui.components.LiquidSubPageGlassHeader
import com.iosflow.monitor.ui.theme.FullScreenSubPageHost
import com.iosflow.monitor.ui.theme.LocalLiquidColors
import com.iosflow.monitor.ui.theme.rememberAdaptiveNavInset
import com.iosflow.monitor.ui.theme.rememberAdaptiveTopInset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

@Composable
private fun rememberTodayKey(): String {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    fun currentKey() = FlowStorage.formatDateKey(System.currentTimeMillis())
    var day by remember { mutableStateOf(currentKey()) }
    DisposableEffect(context, owner) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { day = currentKey() }
        }
        val filter = IntentFilter(Intent.ACTION_DATE_CHANGED).apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) day = currentKey()
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            context.unregisterReceiver(receiver)
        }
    }
    return day
}

@Composable
fun FlowHistorySheet(
    account: CarrierAccount?,
    history: List<FlowHistoryEntry>,
    dailyStats: List<DailyFlowStat> = emptyList(),
    latestSnapshot: FlowSnapshot? = null,
    billingCycleDay: Int = 1,
    pollCount: Int,
    onClearHistory: () -> Unit,
    onClearDailyStats: () -> Unit = onClearHistory,
    onDismiss: () -> Unit
) {
    val colors = LocalLiquidColors.current
    val clipboard = LocalClipboardManager.current

    var copiedTip by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(copiedTip) {
        if (copiedTip != null) {
            delay(1800L)
            copiedTip = null
        }
    }

    val accountDisplayTitle = account?.let { acc ->
        val masked = FlowCalculator.maskPhoneForDisplay(acc.phone)
        com.iosflow.monitor.network.RedactedLogFormatter.redact(
            acc.name.ifBlank { masked }.ifBlank { acc.carrier.shortName }
        )
    } ?: "未选择账号"

    val latest = history.lastOrNull()
    val totalJumpMb = latest?.totalJumpMb ?: 0.0
    val totalFreeMb = latest?.totalFreeMb ?: 0.0
    val freeRatePct = if (totalJumpMb + totalFreeMb > 0.001) {
        (totalFreeMb / (totalJumpMb + totalFreeMb)) * 100.0
    } else 0.0
    val zeroJumpStreak = remember(history) { FlowCalculator.computeZeroJumpStreak(history) }
    var filterIdx by remember { mutableIntStateOf(0) }
    var tabMode by remember(account?.id) { mutableIntStateOf(if (account == null) 2 else 0) }
    var showClearConfirm by remember(account?.id, tabMode) { mutableStateOf(false) }
    val todayKey = rememberTodayKey()
    val todayBill = dailyStats.lastOrNull { it.dateKey == todayKey }
    val jumpCount = remember(history) { history.count { it.stepJumpMb > 0.01 } }
    val freeCount = remember(history) { history.count { it.stepFreeMb > 0.01 } }
    val filteredHistory = remember(history, filterIdx) {
        when (filterIdx) {
            1 -> history.filter { it.stepJumpMb > 0.01 }
            2 -> history.filter { it.stepFreeMb > 0.01 }
            else -> history
        }
    }

    val topInset = rememberAdaptiveTopInset()
    val navInset = rememberAdaptiveNavInset()
    val canClearCurrentTab = when (tabMode) {
        1 -> dailyStats.isNotEmpty()
        0 -> history.isNotEmpty()
        else -> false
    }

    FullScreenSubPageHost(
        onDismiss = onDismiss,
        overlayHeader = {
            LiquidSubPageGlassHeader(
                title = if (account == null) "本机流量与排行" else "跳点与免流历史",
                subtitle = if (account == null) todayKey else accountDisplayTitle,
                backText = "关闭",
                onBack = onDismiss,
                modifier = Modifier.align(Alignment.TopCenter),
                trailingContent = {
                    if (tabMode != 2) LiquidRealGlassBox(
                        shape = CircleShape,
                        blurRadius = 18.dp,
                        tintColor = if (colors.isDark) Color.White.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.56f),
                        modifier = Modifier.clickable(enabled = canClearCurrentTab) {
                            showClearConfirm = true
                        }
                    ) {
                        Text(
                            text = "清空",
                            color = if (canClearCurrentTab) colors.accentRed else colors.textTertiary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            )
        }
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = topInset + 64.dp,
                bottom = navInset + 24.dp
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (account != null) item {
                IosSegmentedControl(
                    items = listOf("实时轮询", "每日账单", "本机与排行"),
                    selectedIndex = tabMode,
                    onSelect = { tabMode = it }
                )
            }

                if (tabMode == 2) {
                    item {
                        DeviceAndAppTrafficTabContent(
                            todayKey = todayKey,
                            todayBill = todayBill,
                            hasAccount = account != null
                        )
                    }
                } else if (tabMode == 1) {
                    val exactTodayStat = todayBill
                    val displayStat = exactTodayStat ?: dailyStats.lastOrNull()
                    val statDayPrefix = if (exactTodayStat != null || displayStat == null) {
                        "今日"
                    } else {
                        "${displayStat.dateKey.takeLast(5)} "
                    }
                    val todayDom = displayStat?.domesticDeltaMb ?: 0.0
                    val todayFree = displayStat?.freeDeltaMb ?: 0.0
                    val todayRate = if (todayDom + todayFree > 0.001) {
                        (todayFree / (todayDom + todayFree)) * 100.0
                    } else 0.0
                    val forecastText = FlowCalculator.buildCycleForecastSummary(
                        snapshot = latestSnapshot,
                        billingCycleDay = billingCycleDay,
                        dailyStats = dailyStats
                    )

                    item {
                        LiquidGlassCard(cornerRadius = 18.dp, strong = true) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "账期趋势预测",
                                        color = colors.textPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = if (copiedTip == "DAILY") "已复制日账单" else "复制日账单",
                                        color = if (copiedTip == "DAILY") colors.accentGreen else colors.accentBlue,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(colors.accentBlue.copy(alpha = 0.12f))
                                            .clickable(enabled = dailyStats.isNotEmpty()) {
                                                val csv = buildString {
                                                    appendLine("日期,通用跳点(MB),免流消耗(MB),采样次数")
                                                    dailyStats.forEach { d ->
                                                        appendLine(
                                                            "${d.dateKey},${String.format(Locale.US, "%.2f,%.2f", d.domesticDeltaMb, d.freeDeltaMb)},${d.sampleCount}"
                                                        )
                                                    }
                                                }.trim()
                                                clipboard.setText(AnnotatedString(csv))
                                                copiedTip = "DAILY"
                                            }
                                            .padding(horizontal = 10.dp, vertical = 4.dp)
                                    )
                                }
                                Text(
                                    text = forecastText,
                                    color = if (forecastText.contains("⚠️")) colors.accentOrange else colors.textSecondary,
                                    fontSize = 12.5.sp,
                                    lineHeight = 18.sp
                                )
                                HorizontalDivider(thickness = 0.5.dp, color = colors.dividerColor)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    HistoryMetricCol(
                                        label = "${statDayPrefix}通用",
                                        value = if (displayStat == null) "—" else formatHistoryMb(todayDom),
                                        valueColor = if (todayDom > 0.01) colors.accentRed else colors.accentGreen,
                                        modifier = Modifier.weight(1f)
                                    )
                                    HistoryMetricCol(
                                        label = "${statDayPrefix}免流",
                                        value = if (displayStat == null) "—" else formatHistoryMb(todayFree),
                                        valueColor = colors.accentGreen,
                                        modifier = Modifier.weight(1f)
                                    )
                                    HistoryMetricCol(
                                        label = "${statDayPrefix}免流率",
                                        value = if (todayDom + todayFree <= 0.001) "—" else String.format(Locale.US, "%.1f%%", todayRate),
                                        valueColor = colors.accentBlue,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }

                    if (dailyStats.isNotEmpty()) {
                        item {
                            DailyLedgerBarChartCard(stats = dailyStats.takeLast(14))
                        }
                        items(dailyStats.asReversed(), key = { "daily_${it.dateKey}" }) { stat ->
                            DailyLedgerRowCard(stat = stat, isToday = stat.dateKey == todayKey)
                        }
                    } else {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 44.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "暂无每日账单数据，每次刷新流量后将自动按日归档",
                                    color = colors.textSecondary,
                                    fontSize = 13.sp
                                )
                            }
                        }
                    }
                } else {
                item {
                    LiquidGlassCard(cornerRadius = 18.dp, strong = true) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "累计统计 · ${pollCount}次",
                                    color = colors.textPrimary,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(colors.accentBlue.copy(alpha = 0.12f))
                                            .clickable(enabled = history.isNotEmpty()) {
                                                val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
                                                val csv = buildString {
                                                    appendLine("pollIndex,timestamp,domesticUsedMb,directUsedMb,publicFreeUsedMb,stepJumpMb,stepFreeMb,totalJumpMb,totalFreeMb")
                                                    history.forEach { e ->
                                                        appendLine(
                                                            "${e.pollIndex},${fmt.format(Date(e.timestampMillis))}," +
                                                                String.format(
                                                                    Locale.US,
                                                                    "%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f",
                                                                    e.domesticUsedMb,
                                                                    e.directUsedMb,
                                                                    e.publicFreeUsedMb,
                                                                    e.stepJumpMb,
                                                                    e.stepFreeMb,
                                                                    e.totalJumpMb,
                                                                    e.totalFreeMb
                                                                )
                                                        )
                                                    }
                                                }.trim()
                                                clipboard.setText(AnnotatedString(csv))
                                                copiedTip = "CSV"
                                            }
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                    ) {
                                        Text(
                                            text = if (copiedTip == "CSV") "已复制CSV" else "CSV",
                                            color = if (copiedTip == "CSV") colors.accentGreen else colors.accentBlue,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1
                                        )
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(colors.accentBlue.copy(alpha = 0.12f))
                                            .clickable(enabled = history.isNotEmpty()) {
                                                val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                                                val summary = buildString {
                                                    appendLine("【${accountDisplayTitle}】累计查询 $pollCount 次")
                                                    appendLine("累计跳点: ${formatHistoryMb(totalJumpMb)} | 累计免流: ${formatHistoryMb(totalFreeMb)} | 免流占比: ${String.format(Locale.US, "%.1f%%", freeRatePct)}")
                                                    history.takeLast(10).reversed().forEach { e ->
                                                        appendLine("#${e.pollIndex} ${fmt.format(Date(e.timestampMillis))} 跳+${formatHistoryMb(e.stepJumpMb)} 免+${formatHistoryMb(e.stepFreeMb)}")
                                                    }
                                                }.trim()
                                                clipboard.setText(AnnotatedString(summary))
                                                copiedTip = "SUMMARY"
                                            }
                                            .padding(horizontal = 9.dp, vertical = 4.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.ContentCopy,
                                            contentDescription = "复制摘要",
                                            tint = colors.accentBlue,
                                            modifier = Modifier.size(12.dp)
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            text = if (copiedTip == "SUMMARY") "已复制" else "复制摘要",
                                            color = if (copiedTip == "SUMMARY") colors.accentGreen else colors.accentBlue,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }

                            Spacer(Modifier.height(10.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                HistoryStatPill(
                                    label = "累计通用跳点",
                                    value = formatHistoryMb(totalJumpMb),
                                    valueColor = if (totalJumpMb > 0.5) colors.accentRed else colors.accentGreen,
                                    modifier = Modifier.weight(1f)
                                )
                                HistoryStatPill(
                                    label = "累计免流消耗",
                                    value = formatHistoryMb(totalFreeMb),
                                    valueColor = colors.accentGreen,
                                    modifier = Modifier.weight(1f)
                                )
                                HistoryStatPill(
                                    label = "免流占比",
                                    value = String.format(Locale.US, "%.1f%%", freeRatePct),
                                    valueColor = colors.accentBlue,
                                    modifier = Modifier.weight(1f)
                                )
                            }

                            if (history.isNotEmpty()) {
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    text = "连续零跳 ${zeroJumpStreak} 次 · 仅跳点 ${jumpCount} 次 · 含免流 ${freeCount} 次",
                                    color = if (zeroJumpStreak > 0) colors.accentGreen else colors.textSecondary,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(colors.pillTrack)
                                        .padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                        }
                    }
                }

                if (history.size >= 2) {
                    item {
                        HistoryTrendChartCard(entries = history.takeLast(24))
                    }
                }

                if (history.isEmpty()) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 44.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Timeline,
                                    contentDescription = null,
                                    tint = colors.textTertiary,
                                    modifier = Modifier.size(36.dp)
                                )
                                Text(
                                    text = "暂无轮询记录，请在「概览」刷新一次流量后查看",
                                    color = colors.textSecondary,
                                    fontSize = 13.sp
                                )
                            }
                        }
                    }
                } else {
                    item {
                        val chipLabels = listOf(
                            "全部 (${history.size})",
                            "仅跳点 ($jumpCount)",
                            "有免流 ($freeCount)"
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            chipLabels.forEachIndexed { idx, label ->
                                val selected = filterIdx == idx
                                Text(
                                    text = label,
                                    color = if (selected) Color.White else colors.textSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(if (selected) colors.accentBlue else colors.glassSurfaceStrong)
                                        .border(
                                            width = 0.6.dp,
                                            color = if (selected) colors.accentBlue else colors.dividerColor,
                                            shape = CircleShape
                                        )
                                        .clickable { filterIdx = idx }
                                        .padding(horizontal = 12.dp, vertical = 5.dp)
                                )
                            }
                        }
                    }
                    items(filteredHistory.asReversed(), key = { "${it.pollIndex}_${it.timestampMillis}" }) { entry ->
                        HistoryTimelineCard(entry)
                    }
                }
                }

        }
    }

    if (showClearConfirm) {
        val clearingDaily = tabMode == 1
        IosAlertDialog(
            title = if (clearingDaily) "清空每日账单趋势" else "清空实时轮询明细",
            message = if (clearingDaily) {
                "确认清空当前账号的历史每日通用与免流统计吗？清空后不可恢复。"
            } else {
                "确认清空当前账号的实时跳点与免流轮询时间轴记录吗？清空后不可恢复。"
            },
            confirmText = "确认清空",
            isDestructive = true,
            onConfirm = {
                showClearConfirm = false
                if (clearingDaily) onClearDailyStats() else onClearHistory()
            },
            dismissText = "取消",
            onDismiss = { showClearConfirm = false }
        )
    }
}

@Composable
private fun DeviceAndAppTrafficTabContent(
    todayKey: String,
    todayBill: DailyFlowStat?,
    hasAccount: Boolean
) {
    val colors = LocalLiquidColors.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var refreshSeq by remember { mutableIntStateOf(0) }
    var rankNetworkTab by remember { mutableIntStateOf(0) }
    var hasUsageAccess by remember { mutableStateOf(false) }
    var todayDeviceTraffic by remember(todayKey) { mutableStateOf<DeviceDailyTraffic?>(null) }
    var appRankingList by remember(todayKey, rankNetworkTab, refreshSeq) {
        mutableStateOf<List<AppTrafficUsageItem>?>(null)
    }
    var isLoadingApps by remember(todayKey, rankNetworkTab, refreshSeq) { mutableStateOf(true) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasUsageAccess = AppTrafficRankingHelper.hasUsageAccessPermission(context)
                refreshSeq++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(todayKey, refreshSeq) {
        if (refreshSeq == 0) return@LaunchedEffect
        todayDeviceTraffic = withContext(Dispatchers.IO) {
            DeviceTrafficTracker.sampleTodayAndHistory(context).first
        }.takeIf { it.dateKey == todayKey }
    }

    LaunchedEffect(todayKey, refreshSeq, rankNetworkTab, hasUsageAccess) {
        if (!hasUsageAccess) return@LaunchedEffect
        val cellular = rankNetworkTab == 0
        // Publish on the main dispatcher only after the cancellable IO call returns.
        appRankingList = withContext(Dispatchers.IO) {
            AppTrafficRankingHelper.queryTodayTopApps(context, cellular)
        }
        isLoadingApps = false
    }

    val apps = appRankingList
    val cellMb = todayDeviceTraffic?.cellularMb ?: 0.0
    val wifiMb = todayDeviceTraffic?.wifiMb ?: 0.0
    val totalLocalMb = (cellMb + wifiMb).coerceAtLeast(0.001)
    val cellFraction = (cellMb / totalLocalMb).toFloat().coerceIn(0f, 1f)
    val comparison = remember(todayKey, todayDeviceTraffic, todayBill) {
        DeviceTrafficTracker.compareToday(todayKey, todayDeviceTraffic, todayBill)
    }
    val summary = when {
        todayDeviceTraffic == null -> "正在读取本机流量…"
        !hasAccount -> "添加运营商账号后，可对比今日蜂窝用量和通用流量扣费。"
        todayBill == null -> "暂无今日账单，刷新套餐后可对比本机蜂窝用量和通用流量扣费。"
        cellMb < 0.05 -> "今日暂无明显蜂窝消耗，使用移动数据后可查看省流率。"
        comparison == null -> "等待下一次套餐刷新后估算省流率。"
        else -> comparison.summaryText
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Card 1: 本机今日蜂窝与 Wi-Fi 用量
        LiquidGlassCard(cornerRadius = 18.dp, strong = true) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "今日网络用量",
                        color = colors.textPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(colors.accentBlue.copy(alpha = 0.12f))
                            .clickable { refreshSeq++ }
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            tint = colors.accentBlue,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = "刷新",
                            color = colors.accentBlue,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HistoryStatPill(
                        label = "本机蜂窝",
                        value = if (todayDeviceTraffic == null) "—" else formatHistoryMb(cellMb),
                        valueColor = colors.accentBlue,
                        modifier = Modifier.weight(1f)
                    )
                    HistoryStatPill(
                        label = "本机 Wi-Fi",
                        value = if (todayDeviceTraffic == null) "—" else formatHistoryMb(wifiMb),
                        valueColor = colors.accentCyan,
                        modifier = Modifier.weight(1f)
                    )
                    HistoryStatPill(
                        label = "估算省流率",
                        value = comparison?.let { String.format(Locale.US, "%.1f%%", it.realFreeRatePct) } ?: "—",
                        valueColor = if (comparison == null) colors.textTertiary else colors.accentGreen,
                        modifier = Modifier.weight(1f)
                    )
                }

                // Dual cellular vs Wi-Fi proportion bar
                if (cellMb + wifiMb >= 0.05) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(7.dp)
                            .clip(CircleShape)
                            .background(colors.accentCyan.copy(alpha = 0.35f))
                    ) {
                        if (cellFraction > 0.01f) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(cellFraction)
                                    .height(7.dp)
                                    .background(colors.accentBlue)
                            )
                        }
                    }
                }

                Text(
                    text = summary,
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
            }
        }

        // Card 2: 今日应用流量消耗排行 (按需查询，零后台耗电)
        LiquidGlassCard(cornerRadius = 18.dp, strong = true) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "今日应用流量排行",
                    color = colors.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold
                )

                IosSegmentedControl(
                    items = listOf("蜂窝移动数据", "Wi-Fi 网络"),
                    selectedIndex = rankNetworkTab,
                    onSelect = { rankNetworkTab = it }
                )

                if (!hasUsageAccess) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "授权「使用情况访问」后，可按需读取系统今日各应用蜂窝与 Wi-Fi 消耗排行，精准定位后台偷跑通用流量的应用（仅打开本页时读取，零后台常驻耗电）。",
                            color = colors.textSecondary,
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp
                        )
                        LiquidPillButton(
                            text = "授权查看应用流量排行",
                            tint = colors.accentBlue,
                            filled = true,
                            onClick = { AppTrafficRankingHelper.openUsageAccessSettings(context) }
                        )
                    }
                } else if (isLoadingApps) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "正在汇总今日应用流量消耗…",
                            color = colors.textSecondary,
                            fontSize = 12.5.sp
                        )
                    }
                } else if (apps.isNullOrEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = when {
                                apps == null -> "暂时无法读取系统统计，请检查使用情况访问权限后刷新。"
                                rankNetworkTab == 0 -> "今日暂无蜂窝用量达到 16 KB 的应用"
                                else -> "今日暂无 Wi-Fi 用量达到 16 KB 的应用"
                            },
                            color = colors.textSecondary,
                            fontSize = 12.5.sp
                        )
                    }
                } else {
                    Text(
                        text = "按系统统计的全部应用用量计算占比，显示用量达到 16 KB 的前 18 项。",
                        color = colors.textSecondary,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                    apps.forEachIndexed { index, item ->
                        if (index > 0) {
                            HorizontalDivider(thickness = 0.5.dp, color = colors.dividerColor)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (item.iconBitmap != null) {
                                Image(
                                    bitmap = item.iconBitmap,
                                    contentDescription = null,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(RoundedCornerShape(9.dp))
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(RoundedCornerShape(9.dp))
                                        .background(colors.accentBlue.copy(alpha = 0.14f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Apps,
                                        contentDescription = null,
                                        tint = colors.accentBlue,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "${index + 1}. ${item.appName}",
                                        color = colors.textPrimary,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = formatHistoryMb(item.totalMb) + " · " +
                                            if (item.shareFraction < 0.001f) "<0.1%"
                                            else String.format(Locale.US, "%.1f%%", item.shareFraction * 100),
                                        color = if (rankNetworkTab == 0) colors.accentBlue else colors.accentCyan,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        style = TextStyle(fontFeatureSettings = "tnum")
                                    )
                                }
                                Spacer(modifier = Modifier.height(3.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(5.dp)
                                            .clip(CircleShape)
                                            .background(colors.pillTrack)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth(item.shareFraction)
                                                .height(5.dp)
                                                .clip(CircleShape)
                                                .background(
                                                    if (rankNetworkTab == 0) colors.accentBlue else colors.accentCyan
                                                )
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text(
                                        text = "↓${formatHistoryMb(item.rxBytes / 1048576.0)} ↑${formatHistoryMb(item.txBytes / 1048576.0)}",
                                        color = colors.textTertiary,
                                        fontSize = 10.5.sp,
                                        style = TextStyle(fontFeatureSettings = "tnum")
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryTrendChartCard(entries: List<FlowHistoryEntry>) {
    val colors = LocalLiquidColors.current
    var selectedIdx by remember(entries) { mutableIntStateOf(entries.lastIndex.coerceAtLeast(0)) }
    val safeIdx = selectedIdx.coerceIn(0, entries.lastIndex.coerceAtLeast(0))
    val selected = entries.getOrNull(safeIdx)
    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

    LiquidGlassCard(cornerRadius = 18.dp, strong = true) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "近 ${entries.size} 次增量趋势 (点按柱状查看)",
                    color = colors.textPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChartLegendDot(color = colors.accentRed, label = "跳点")
                    ChartLegendDot(color = colors.accentGreen, label = "免流")
                }
            }

            if (selected != null) {
                Text(
                    text = "#${selected.pollIndex} · ${timeFmt.format(Date(selected.timestampMillis))} · 跳+${formatHistoryMb(selected.stepJumpMb)} · 免+${formatHistoryMb(selected.stepFreeMb)}",
                    color = colors.textSecondary,
                    fontSize = 11.5.sp,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.pillTrack)
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }

            val rawMax = remember(entries) {
                entries.maxOfOrNull { max(it.stepFreeMb, it.stepJumpMb) } ?: 0.0
            }
            val allZero = entries.isNotEmpty() && rawMax <= 0.005
            val maxVal = rawMax.coerceAtLeast(1.0)
            val gridColor = colors.dividerColor.copy(alpha = 0.55f)
            val freeColor = colors.accentGreen
            val jumpColor = colors.accentRed
            val highlightBg = colors.accentBlue.copy(alpha = 0.14f)

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(128.dp),
                contentAlignment = Alignment.Center
            ) {
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(entries) {
                            detectTapGestures { offset ->
                                if (entries.isNotEmpty() && size.width > 0) {
                                    val step = size.width.toFloat() / entries.size
                                    val tapped = (offset.x / step).toInt().coerceIn(0, entries.lastIndex)
                                    selectedIdx = tapped
                                }
                            }
                        }
                ) {
                    val w = size.width
                    val h = size.height
                    val bottomPad = 6.dp.toPx()
                    val usableH = (h - bottomPad).coerceAtLeast(10f)

                    drawLine(
                        color = gridColor,
                        start = Offset(0f, usableH * 0.5f),
                        end = Offset(w, usableH * 0.5f),
                        strokeWidth = 1.dp.toPx()
                    )
                    drawLine(
                        color = gridColor,
                        start = Offset(0f, usableH),
                        end = Offset(w, usableH),
                        strokeWidth = 1.dp.toPx()
                    )

                    val slotW = w / entries.size
                    val barPairW = (slotW * 0.72f).coerceAtMost(24.dp.toPx())
                    val singleBarW = (barPairW * 0.44f).coerceAtLeast(2.dp.toPx())
                    val gap = (barPairW - 2f * singleBarW).coerceAtLeast(1.dp.toPx())

                    entries.forEachIndexed { idx, e ->
                        val slotLeft = idx * slotW
                        if (idx == safeIdx) {
                            drawRoundRect(
                                color = highlightBg,
                                topLeft = Offset(slotLeft + 1f, 0f),
                                size = Size((slotW - 2f).coerceAtLeast(2f), usableH),
                                cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
                            )
                        }
                        val startX = slotLeft + (slotW - barPairW) / 2f
                        val freeH = ((e.stepFreeMb / maxVal).toFloat().coerceIn(0f, 1f) * usableH)
                            .let { if (e.stepFreeMb > 0.01) max(it, 4.dp.toPx()) else 2.dp.toPx() }
                        val jumpH = ((e.stepJumpMb / maxVal).toFloat().coerceIn(0f, 1f) * usableH)
                            .let { if (e.stepJumpMb > 0.01) max(it, 4.dp.toPx()) else 2.dp.toPx() }

                        drawRoundRect(
                            color = freeColor.copy(alpha = if (idx == safeIdx) 1f else 0.75f),
                            topLeft = Offset(startX, usableH - freeH),
                            size = Size(singleBarW, freeH),
                            cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                        )
                        drawRoundRect(
                            color = jumpColor.copy(alpha = if (idx == safeIdx) 1f else 0.85f),
                            topLeft = Offset(startX + singleBarW + gap, usableH - jumpH),
                            size = Size(singleBarW, jumpH),
                            cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                        )
                    }
                }
                if (allZero) {
                    Text(
                        text = "近 ${entries.size} 次轮询零跳点 · 稳态运行中",
                        color = freeColor,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(freeColor.copy(alpha = if (colors.isDark) 0.16f else 0.11f))
                            .padding(horizontal = 12.dp, vertical = 5.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ChartLegendDot(color: Color, label: String) {
    val colors = LocalLiquidColors.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(color)
        )
        Text(text = label, color = colors.textSecondary, fontSize = 11.sp)
    }
}

@Composable
private fun HistoryStatPill(
    label: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier
) {
    val colors = LocalLiquidColors.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(11.dp))
            .background(colors.pillTrack)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(
            text = label,
            color = colors.textSecondary,
            fontSize = 10.5.sp,
            maxLines = 1
        )
        Text(
            text = value,
            color = valueColor,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            style = TextStyle(fontFeatureSettings = "tnum"),
            maxLines = 1
        )
    }
}

@Composable
private fun HistoryTimelineCard(entry: FlowHistoryEntry) {
    val colors = LocalLiquidColors.current
    val fmt = remember { SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()) }

    LiquidGlassCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 15.dp,
        strong = true
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "#${entry.pollIndex}",
                    color = colors.accentBlue,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(colors.accentBlue.copy(alpha = 0.12f))
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                )
                Text(
                    text = fmt.format(Date(entry.timestampMillis)),
                    color = colors.textSecondary,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(fontFeatureSettings = "tnum")
                )
            }
            Spacer(Modifier.width(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "跳+${formatHistoryMb(entry.stepJumpMb)}",
                    color = if (entry.stepJumpMb > 0.01) colors.accentRed else colors.textSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    style = TextStyle(fontFeatureSettings = "tnum")
                )
                Text(
                    text = "免+${formatHistoryMb(entry.stepFreeMb)}",
                    color = if (entry.stepFreeMb > 0.01) colors.accentGreen else colors.textSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    style = TextStyle(fontFeatureSettings = "tnum")
                )
            }
        }

        Text(
            text = "通用已用 ${formatHistoryMb(entry.domesticUsedMb)} · 定向 ${formatHistoryMb(entry.directUsedMb)} · 公免 ${formatHistoryMb(entry.publicFreeUsedMb)}",
            color = colors.textTertiary,
            fontSize = 11.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(fontFeatureSettings = "tnum")
        )
        }
    }
}

internal fun formatHistoryMb(mb: Double): String {
    if (mb.isNaN() || mb.isInfinite() || mb <= 0.0) return "0.00MB"
    return if (mb >= 1024.0) {
        String.format(Locale.US, "%.2fGB", mb / 1024.0)
    } else {
        String.format(Locale.US, "%.2fMB", mb)
    }
}

@Composable
private fun HistoryMetricCol(
    label: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier
) {
    val colors = LocalLiquidColors.current
    Column(
        modifier = modifier.padding(horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = label,
            color = colors.textSecondary,
            fontSize = 11.sp,
            maxLines = 1
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = value,
            color = valueColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            style = TextStyle(fontFeatureSettings = "tnum"),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun DailyLedgerBarChartCard(stats: List<DailyFlowStat>) {
    val colors = LocalLiquidColors.current
    val rawMax = remember(stats) {
        stats.maxOfOrNull { it.domesticDeltaMb + it.freeDeltaMb } ?: 0.0
    }
    val allZero = stats.isNotEmpty() && rawMax <= 0.005
    val maxVal = rawMax.coerceAtLeast(1.0)
    val gridColor = colors.dividerColor.copy(alpha = 0.55f)
    val freeColor = colors.accentGreen
    val domColor = colors.accentOrange

    LiquidGlassCard(cornerRadius = 18.dp, strong = true) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "近 ${stats.size} 日流量柱状趋势",
                    color = colors.textPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChartLegendDot(color = domColor, label = "通用")
                    ChartLegendDot(color = freeColor, label = "免流")
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(120.dp),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val w = size.width
                    val h = size.height
                    drawLine(
                        color = gridColor,
                        start = Offset(0f, h * 0.5f),
                        end = Offset(w, h * 0.5f),
                        strokeWidth = 1.dp.toPx()
                    )
                    drawLine(
                        color = gridColor,
                        start = Offset(0f, h - 2.dp.toPx()),
                        end = Offset(w, h - 2.dp.toPx()),
                        strokeWidth = 1.dp.toPx()
                    )
                    val step = w / stats.size.coerceAtLeast(1).toFloat()
                    val barW = (step * 0.52f).coerceIn(6.dp.toPx(), 20.dp.toPx())
                    stats.forEachIndexed { idx, s ->
                        val cx = idx * step + step * 0.5f
                        val freeH = ((s.freeDeltaMb / maxVal).toFloat().coerceIn(0f, 1f) * (h - 8.dp.toPx()))
                        val domH = ((s.domesticDeltaMb / maxVal).toFloat().coerceIn(0f, 1f) * (h - 8.dp.toPx()))
                        var topY = h - 2.dp.toPx()
                        if (freeH <= 0.5f && domH <= 0.5f) {
                            val tickH = 3.dp.toPx()
                            drawRoundRect(
                                color = freeColor.copy(alpha = 0.45f),
                                topLeft = Offset(cx - barW / 2f, h - 2.dp.toPx() - tickH),
                                size = Size(barW, tickH),
                                cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                            )
                        }
                        if (freeH > 0.5f) {
                            val hPart = freeH.coerceAtLeast(3.dp.toPx())
                            topY -= hPart
                            drawRoundRect(
                                color = freeColor,
                                topLeft = Offset(cx - barW / 2f, topY),
                                size = Size(barW, hPart),
                                cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                            )
                        }
                        if (domH > 0.5f) {
                            val hPart = domH.coerceAtLeast(3.dp.toPx())
                            topY = (topY - hPart).coerceAtLeast(2.dp.toPx())
                            drawRoundRect(
                                color = domColor,
                                topLeft = Offset(cx - barW / 2f, topY),
                                size = Size(barW, hPart),
                                cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                            )
                        }
                    }
                }
                if (allZero) {
                    Text(
                        text = "连续 ${stats.size} 日零消耗 · 零跳点稳态",
                        color = freeColor,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(freeColor.copy(alpha = if (colors.isDark) 0.16f else 0.11f))
                            .padding(horizontal = 12.dp, vertical = 5.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = if (stats.size <= 1) Arrangement.Center else Arrangement.SpaceBetween
            ) {
                Text(
                    text = stats.firstOrNull()?.dateKey?.takeLast(5).orEmpty(),
                    color = colors.textTertiary,
                    fontSize = 10.5.sp
                )
                if (stats.size > 2) {
                    Text(
                        text = stats[stats.size / 2].dateKey.takeLast(5),
                        color = colors.textTertiary,
                        fontSize = 10.5.sp
                    )
                }
                if (stats.size > 1) {
                    Text(
                        text = stats.lastOrNull()?.dateKey?.takeLast(5).orEmpty(),
                        color = colors.textTertiary,
                        fontSize = 10.5.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun DailyLedgerRowCard(
    stat: DailyFlowStat,
    isToday: Boolean
) {
    val colors = LocalLiquidColors.current
    val totalDay = stat.domesticDeltaMb + stat.freeDeltaMb
    val ratePct = if (totalDay > 0.001) (stat.freeDeltaMb / totalDay) * 100.0 else 0.0

    LiquidGlassCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 15.dp,
        strong = true
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = stat.dateKey,
                    color = colors.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    style = TextStyle(fontFeatureSettings = "tnum")
                )
                if (isToday) {
                    Text(
                        text = "今日",
                        color = colors.accentBlue,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(colors.accentBlue.copy(alpha = 0.13f))
                            .padding(horizontal = 7.dp, vertical = 1.dp)
                    )
                }
            }
            Text(
                text = "采样 ${stat.sampleCount} 次",
                color = colors.textTertiary,
                fontSize = 11.5.sp
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "通用 +${formatHistoryMb(stat.domesticDeltaMb)} · 免流 +${formatHistoryMb(stat.freeDeltaMb)}",
                color = colors.textSecondary,
                fontSize = 12.sp,
                style = TextStyle(fontFeatureSettings = "tnum")
            )
            Text(
                text = "免流率 ${String.format(Locale.US, "%.1f%%", ratePct)}",
                color = if (ratePct >= 80.0 || stat.domesticDeltaMb <= 0.01) colors.accentGreen else colors.accentOrange,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                style = TextStyle(fontFeatureSettings = "tnum")
            )
        }
        }
    }
}
