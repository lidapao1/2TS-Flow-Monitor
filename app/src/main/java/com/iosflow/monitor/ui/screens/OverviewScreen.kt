package com.iosflow.monitor.ui.screens

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SimCard
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.iosflow.monitor.model.BucketCategory
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.model.FlowDiff
import com.iosflow.monitor.model.FlowSnapshot
import com.iosflow.monitor.model.SubPackageItem
import com.iosflow.monitor.network.NetworkEnvInspector
import com.iosflow.monitor.network.NetworkEnvSnapshot
import com.iosflow.monitor.ui.components.IosAlertDialog
import com.iosflow.monitor.ui.components.LiquidPillButton
import com.iosflow.monitor.ui.components.LiquidProgressiveTopBar
import com.iosflow.monitor.ui.components.LiquidRealGlassBox
import com.iosflow.monitor.ui.components.formatTimeClock
import com.iosflow.monitor.ui.theme.LocalLiquidColors
import com.iosflow.monitor.ui.theme.ThemePackCatalog
import com.iosflow.monitor.ui.theme.carrierColor
import com.iosflow.monitor.ui.theme.rememberAdaptiveNavInset
import com.iosflow.monitor.ui.theme.rememberAdaptiveTopInset
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

private val OVERVIEW_DATE_FMT: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)

internal fun format1TsMetric(mb: Double): String {
    if (mb.isNaN() || mb.isInfinite()) return "0.00M"
    val absMb = abs(mb)
    val sign = if (mb < -0.0005) "-" else ""
    return when {
        absMb < 0.0005 -> "0.00M"
        absMb < 1.0 -> String.format(Locale.US, "%s%.0fK", sign, absMb * 1024.0)
        absMb < 1024.0 -> String.format(Locale.US, "%s%.2fM", sign, absMb)
        absMb < 1024.0 * 1000.0 -> String.format(Locale.US, "%s%.2fG", sign, absMb / 1024.0)
        else -> String.format(Locale.US, "%s%.1fG", sign, absMb / 1024.0)
    }
}

internal fun format1TsPkgSize(mb: Double): String {
    if (mb.isNaN() || mb.isInfinite()) return "0.00MB"
    val absMb = abs(mb)
    val sign = if (mb < -0.0005) "-" else ""
    return when {
        absMb < 0.0005 -> "0.00MB"
        absMb < 1.0 -> String.format(Locale.US, "%s%.0fKB", sign, absMb * 1024.0)
        absMb < 1024.0 -> String.format(Locale.US, "%s%.2fMB", sign, absMb)
        else -> String.format(Locale.US, "%s%.2fGB", sign, absMb / 1024.0)
    }
}

private fun formatFullDateTime(millis: Long): String {
    if (millis <= 0L) return "未查询"
    return Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).format(OVERVIEW_DATE_FMT)
}

internal val OVERVIEW_AMBER_USED_COLOR = Color(0xFFE6931E)
internal val OVERVIEW_ALERT_RED_COLOR = Color(0xFFE5484D)
internal val OVERVIEW_HEALTHY_GREEN_COLOR = Color(0xFF16A34A)
private val AMBER_USED_COLOR = OVERVIEW_AMBER_USED_COLOR
private val ALERT_RED_COLOR = OVERVIEW_ALERT_RED_COLOR
private val HEALTHY_GREEN_COLOR = OVERVIEW_HEALTHY_GREEN_COLOR

private fun maskPhone(phone: String?): String? =
    phone?.let { com.iosflow.monitor.data.FlowCalculator.maskPhoneForDisplay(it) }?.takeIf { it.isNotEmpty() }

private enum class PkgFilterTab {
    ALL, USED, DOMESTIC, DIRECT, CHANGED, EXPIRING
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OverviewScreen(
    activeAccount: CarrierAccount?,
    allAccounts: List<CarrierAccount>,
    baselineSnapshot: FlowSnapshot? = null,
    latestSnapshot: FlowSnapshot?,
    latestByAccount: Map<String, FlowSnapshot> = emptyMap(),
    billingCycleDay: Int = 1,
    flowDiff: FlowDiff?,
    isRefreshing: Boolean,
    isOverlayRunning: Boolean,
    lastError: String?,
    onSelectAccount: (String) -> Unit,
    onRefresh: () -> Unit,
    onToggleOverlay: () -> Unit,
    onResetBaseline: () -> Unit,
    onNavigateToAccounts: () -> Unit,
    onQuickRelogin: (() -> Unit)? = null,
    themePackId: String = "classic",
    accentPreset: Int = 0,
    onOpenSpeedTest: (() -> Unit)? = null,
    onOpenHostProbe: (() -> Unit)? = null,
    onOpenFlowHistory: (() -> Unit)? = null,
    onOpenServicePortal: (() -> Unit)? = null,
    categoryOverrides: Map<String, BucketCategory> = emptyMap(),
    onSetPackageCategoryOverride: ((String, BucketCategory?) -> Unit)? = null,
    onShowMessage: ((String) -> Unit)? = null
) {
    val colors = LocalLiquidColors.current
    val topInset = rememberAdaptiveTopInset()
    val navBottom = rememberAdaptiveNavInset()
    val accentColor = remember(themePackId, accentPreset, colors.isDark) {
        ThemePackCatalog.resolveOverviewAccent(themePackId, accentPreset, colors.isDark)
    }
    var pkgFilterTab by rememberSaveable(activeAccount?.id) { mutableStateOf(PkgFilterTab.ALL) }
    var pkgSortMode by rememberSaveable(activeAccount?.id) {
        mutableStateOf(com.iosflow.monitor.data.FlowCalculator.SubPackageSortMode.DEFAULT)
    }
    var pkgSearchOpen by rememberSaveable(activeAccount?.id) { mutableStateOf(false) }
    var pkgSearchQuery by rememberSaveable(activeAccount?.id) { mutableStateOf("") }
    var overridingPkgItem by remember { mutableStateOf<SubPackageItem?>(null) }
    var showResetBaselineConfirm by remember { mutableStateOf(false) }
    val networkEnv = rememberLiveNetworkEnv()
    val clipboardManager = LocalClipboardManager.current

    val allItems = latestSnapshot?.items.orEmpty()
    val (rawInPlanItems, rawUnsharedItems) = remember(allItems) {
        val special = setOf(
            BucketCategory.PUBLIC_FREE,
            BucketCategory.DAILY_RENT,
            BucketCategory.OUT_OF_PLAN
        )
        val inPlan = allItems.filter { !it.isUnshared && it.category !in special }
        val unshared = allItems.filter { it.isUnshared && it.category !in special }
        inPlan to unshared
    }
    val subPkgDeltas = remember(baselineSnapshot, latestSnapshot) {
        com.iosflow.monitor.data.FlowCalculator.computeSubPackageDeltas(
            baselineSnapshot,
            latestSnapshot
        )
    }
    val valueBucketDeltas = remember(baselineSnapshot, latestSnapshot) {
        com.iosflow.monitor.data.FlowCalculator.computeValueBucketSessionDeltas(
            baselineSnapshot,
            latestSnapshot
        )
    }
    val combinedPlanItems = remember(rawInPlanItems, rawUnsharedItems) {
        rawInPlanItems + rawUnsharedItems
    }
    val filterSourceCount = combinedPlanItems.size
    val (usedCount, domCount, freeCount) = remember(combinedPlanItems) {
        Triple(
            combinedPlanItems.count { it.usedMb > 0.001 },
            combinedPlanItems.count { it.category == BucketCategory.DOMESTIC },
            combinedPlanItems.count { it.category == BucketCategory.DIRECT }
        )
    }
    val (changedCount, expiringCount) = remember(combinedPlanItems, valueBucketDeltas) {
        val changed = combinedPlanItems.distinct().sumOf { item ->
            valueBucketDeltas[item]?.changedItemCount ?: 0
        }
        val expiring = combinedPlanItems.count { item ->
            val d = com.iosflow.monitor.data.FlowCalculator.parseDaysUntilExpiry(item.endDate)
            d != null && d in 0..7 && !item.isUnlimited && item.remainMb > 0.5
        }
        changed to expiring
    }
    val cleanQuery = pkgSearchQuery.trim()
    val (inPlanItems, unsharedItems) = remember(
        rawInPlanItems,
        rawUnsharedItems,
        pkgFilterTab,
        pkgSearchOpen,
        cleanQuery,
        pkgSortMode,
        valueBucketDeltas
    ) {
        fun applyPkgFilter(list: List<SubPackageItem>): List<SubPackageItem> {
            val byTab = when (pkgFilterTab) {
                PkgFilterTab.USED -> list.filter { it.usedMb > 0.001 }
                PkgFilterTab.DOMESTIC -> list.filter { it.category == BucketCategory.DOMESTIC }
                PkgFilterTab.DIRECT -> list.filter { it.category == BucketCategory.DIRECT }
                PkgFilterTab.CHANGED -> com.iosflow.monitor.data.FlowCalculator.filterChangedSubPackages(
                    list,
                    valueBucketDeltas
                )
                PkgFilterTab.EXPIRING -> list.filter { item ->
                    val d = com.iosflow.monitor.data.FlowCalculator.parseDaysUntilExpiry(item.endDate)
                    d != null && d in 0..7 && !item.isUnlimited && item.remainMb > 0.5
                }
                PkgFilterTab.ALL -> list
            }
            val searched = if (pkgSearchOpen && cleanQuery.isNotEmpty()) {
                byTab.filter { it.title.contains(cleanQuery, ignoreCase = true) }
            } else {
                byTab
            }
            return com.iosflow.monitor.data.FlowCalculator.sortSubPackages(searched, pkgSortMode)
        }
        applyPkgFilter(rawInPlanItems) to applyPkgFilter(rawUnsharedItems)
    }
    val (dailyRentItems, outOfPlanItems, publicFreeItems) = remember(allItems, pkgSearchOpen, cleanQuery, pkgSortMode) {
        val daily = com.iosflow.monitor.data.FlowCalculator.sortSubPackages(
            allItems.filter { item ->
                item.category == BucketCategory.DAILY_RENT &&
                    (item.usedMb > 0.001 || item.remainMb > 0.001 || item.totalMb > 0.001) &&
                    (!pkgSearchOpen || cleanQuery.isEmpty() || item.title.contains(cleanQuery, ignoreCase = true))
            },
            pkgSortMode
        )
        val outPlan = com.iosflow.monitor.data.FlowCalculator.sortSubPackages(
            allItems.filter { item ->
                item.category == BucketCategory.OUT_OF_PLAN &&
                    (item.usedMb > 0.001 || item.remainMb > 0.001 || item.totalMb > 0.001) &&
                    (!pkgSearchOpen || cleanQuery.isEmpty() || item.title.contains(cleanQuery, ignoreCase = true))
            },
            pkgSortMode
        )
        val pubFree = com.iosflow.monitor.data.FlowCalculator.sortSubPackages(
            allItems.filter { item ->
                item.category == BucketCategory.PUBLIC_FREE &&
                    (!pkgSearchOpen || cleanQuery.isEmpty() || item.title.contains(cleanQuery, ignoreCase = true))
            },
            pkgSortMode
        )
        Triple(daily, outPlan, pubFree)
    }

    val pullRefreshState = rememberPullToRefreshState()

    PullToRefreshBox(
        state = pullRefreshState,
        isRefreshing = isRefreshing,
        onRefresh = onRefresh,
        indicator = {
            PullToRefreshDefaults.Indicator(
                state = pullRefreshState,
                isRefreshing = isRefreshing,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = topInset + 58.dp)
            )
        },
        modifier = Modifier.fillMaxSize()
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 14.dp,
                end = 14.dp,
                top = topInset + 66.dp,
                bottom = navBottom + 96.dp
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Error Banner
            if (!lastError.isNullOrBlank()) {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(ALERT_RED_COLOR.copy(alpha = if (colors.isDark) 0.18f else 0.10f))
                            .border(
                                width = 0.6.dp,
                                color = ALERT_RED_COLOR.copy(alpha = 0.30f),
                                shape = RoundedCornerShape(12.dp)
                            )
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = ALERT_RED_COLOR,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = com.iosflow.monitor.network.RedactedLogFormatter.redact(lastError),
                            color = ALERT_RED_COLOR,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            lineHeight = 18.sp,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        val isLongLiveHint = activeAccount?.carrier == com.iosflow.monitor.model.Carrier.MOBILE &&
                            (lastError.contains("长效") || lastError.contains("2小时"))
                        val isAuthErr = com.iosflow.monitor.data.FlowCalculator.isAuthExpiredErrorMessage(lastError) || isLongLiveHint
                        val bannerAction: Pair<String, () -> Unit>? = when {
                            isAuthErr && activeAccount != null && onQuickRelogin != null ->
                                (if (isLongLiveHint) "配置长效" else "一键重登") to onQuickRelogin
                            !isAuthErr && !isRefreshing ->
                                "重试" to onRefresh
                            else -> null
                        }
                        if (bannerAction != null) {
                            Text(
                                text = bannerAction.first,
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(ALERT_RED_COLOR)
                                    .clickable(onClick = bannerAction.second)
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                        }
                        Text(
                            text = if (bannerAction != null) "账号" else "管理账号",
                            color = accentColor,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(onClick = onNavigateToAccounts)
                                .padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            // Onboarding Card when activeAccount == null
            if (activeAccount == null) {
                item {
                    OneTsCard(accentColor = accentColor) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 26.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(54.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(accentColor),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.SimCard,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                            Spacer(modifier = Modifier.height(14.dp))
                            Text(
                                text = "开启实时免流监测",
                                color = colors.textPrimary,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "支持中国联通、中国电信、中国移动。网页提取凭证或粘贴 Cookie，实时监测通用跳值与免流消耗。",
                                color = colors.textSecondary,
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(18.dp))
                            LiquidPillButton(
                                text = "添加账号",
                                icon = Icons.Rounded.Add,
                                tint = accentColor,
                                filled = true,
                                onClick = onNavigateToAccounts
                            )
                            if (onOpenFlowHistory != null) {
                                Spacer(modifier = Modifier.height(12.dp))
                                LiquidPillButton(
                                    text = "查看本机流量与排行",
                                    tint = accentColor,
                                    filled = false,
                                    onClick = onOpenFlowHistory
                                )
                            }
                        }
                    }
                }
                return@LazyColumn
            }

            // Card 1 — 1TS Top Package & 4-Column Summary Card
            item {
                PackageSummaryCard(
                    latestSnapshot = latestSnapshot,
                    billingCycleDay = billingCycleDay,
                    isRefreshing = isRefreshing,
                    isOverlayRunning = isOverlayRunning,
                    accentColor = accentColor,
                    networkEnv = networkEnv,
                    onShowMessage = onShowMessage,
                    onRefresh = onRefresh,
                    onToggleOverlay = onToggleOverlay
                )
            }

            // Card 2 — 1TS 5-Column 免流与跳值条
            item {
                JumpAndFreeFlowStripCard(
                    activeAccount = activeAccount,
                    latestSnapshot = latestSnapshot,
                    flowDiff = flowDiff,
                    accentColor = accentColor,
                    onResetBaseline = { showResetBaselineConfirm = true },
                    onOpenSpeedTest = onOpenSpeedTest,
                    onOpenHostProbe = onOpenHostProbe,
                    onOpenFlowHistory = onOpenFlowHistory,
                    onOpenServicePortal = onOpenServicePortal,
                    onCopySummary = {
                        val snap = latestSnapshot
                        if (snap == null) {
                            onShowMessage?.invoke("暂无可复制的流量数据")
                        } else {
                            val label = com.iosflow.monitor.network.RedactedLogFormatter.redact(
                                activeAccount.name.ifBlank { snap.carrier.shortName }
                            )
                            val text = com.iosflow.monitor.data.FlowCalculator.buildShareableSnapshotSummary(
                                accountLabel = label,
                                snapshot = snap,
                                flowDiff = flowDiff
                            )
                            clipboardManager.setText(AnnotatedString(text))
                            onShowMessage?.invoke("已复制脱敏流量账单摘要")
                        }
                    }
                )
            }

            // Cards 3+ — 1:1 1TS Breakdown Sections across Unicom, Mobile & Telecom

            if (latestSnapshot != null && filterSourceCount >= 4) {
                item(key = "pkg_filter_bar") {
                    val filterOptions = buildList {
                        add(PkgFilterTab.ALL to "全部 ($filterSourceCount)")
                        add(PkgFilterTab.USED to "有消耗 ($usedCount)")
                        add(PkgFilterTab.DOMESTIC to "通用 ($domCount)")
                        add(PkgFilterTab.DIRECT to "定向 ($freeCount)")
                        if (changedCount > 0) {
                            add(PkgFilterTab.CHANGED to "本次变动 ($changedCount)")
                        }
                        if (expiringCount > 0) {
                            add(PkgFilterTab.EXPIRING to "即将到期 ($expiringCount)")
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            filterOptions.forEach { (tab, label) ->
                                val selected = pkgFilterTab == tab
                                Text(
                                    text = label,
                                    color = if (selected) Color.White else colors.textSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(
                                            if (selected) accentColor
                                            else colors.glassSurface
                                        )
                                        .border(
                                            width = 0.6.dp,
                                            color = if (selected) accentColor else colors.dividerColor,
                                            shape = CircleShape
                                        )
                                        .clickable { pkgFilterTab = tab }
                                        .padding(horizontal = 11.dp, vertical = 5.dp)
                                )
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(
                                        if (pkgSearchOpen) accentColor.copy(alpha = 0.16f)
                                        else colors.glassSurface
                                    )
                                    .border(
                                        width = 0.6.dp,
                                        color = if (pkgSearchOpen) accentColor else colors.dividerColor,
                                        shape = CircleShape
                                    )
                                    .clickable {
                                        pkgSearchOpen = !pkgSearchOpen
                                        if (!pkgSearchOpen) pkgSearchQuery = ""
                                    }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Search,
                                    contentDescription = "搜索",
                                    tint = if (pkgSearchOpen) accentColor else colors.textSecondary,
                                    modifier = Modifier.size(13.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "搜索",
                                    color = if (pkgSearchOpen) accentColor else colors.textSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = if (pkgSearchOpen) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1
                                )
                            }
                            val isSortActive = pkgSortMode != com.iosflow.monitor.data.FlowCalculator.SubPackageSortMode.DEFAULT
                            Text(
                                text = pkgSortMode.label,
                                color = if (isSortActive) accentColor else colors.textSecondary,
                                fontSize = 12.sp,
                                fontWeight = if (isSortActive) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(
                                        if (isSortActive) accentColor.copy(alpha = 0.16f)
                                        else colors.glassSurface
                                    )
                                    .border(
                                        width = 0.6.dp,
                                        color = if (isSortActive) accentColor else colors.dividerColor,
                                        shape = CircleShape
                                    )
                                    .clickable { pkgSortMode = pkgSortMode.next() }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }

                        if (pkgSearchOpen) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(colors.glassSurface)
                                    .border(0.6.dp, colors.dividerColor, RoundedCornerShape(12.dp))
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Search,
                                    contentDescription = null,
                                    tint = colors.textTertiary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Box(modifier = Modifier.weight(1f)) {
                                    if (pkgSearchQuery.isEmpty()) {
                                        Text(
                                            text = "输入关键词筛选子包（如：结转、定向、280）",
                                            color = colors.textTertiary,
                                            fontSize = 12.5.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    BasicTextField(
                                        value = pkgSearchQuery,
                                        onValueChange = { pkgSearchQuery = it },
                                        singleLine = true,
                                        textStyle = TextStyle(
                                            color = colors.textPrimary,
                                            fontSize = 13.sp
                                        ),
                                        cursorBrush = SolidColor(accentColor),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                if (pkgSearchQuery.isNotEmpty()) {
                                    Text(
                                        text = "清空",
                                        color = accentColor,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable { pkgSearchQuery = "" }
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
            val allSectionsEmpty = inPlanItems.isEmpty() &&
                unsharedItems.isEmpty() &&
                dailyRentItems.isEmpty() &&
                outOfPlanItems.isEmpty()

            if (inPlanItems.isNotEmpty() || allSectionsEmpty) {
                item(key = "section_inplan") {
                    CollapsibleBreakdownCard(
                        title = "套餐内流量&流量包",
                        items = inPlanItems,
                        subPkgDeltas = subPkgDeltas,
                        valueBucketDeltas = valueBucketDeltas,
                        accentColor = accentColor,
                        activeAccountId = activeAccount.id,
                        categoryOverrides = categoryOverrides,
                        onLongPressPackage = { overridingPkgItem = it },
                        showOverrideHint = onSetPackageCategoryOverride != null,
                        emptyMessage = if (latestSnapshot == null) {
                            "点击「刷新」获取套餐明细"
                        } else {
                            "暂无细分子套餐数据"
                        }
                    )
                }
            }

            if (unsharedItems.isNotEmpty()) {
                item(key = "section_unshared") {
                    CollapsibleBreakdownCard(
                        title = "未共享流量",
                        items = unsharedItems,
                        subPkgDeltas = subPkgDeltas,
                        valueBucketDeltas = valueBucketDeltas,
                        accentColor = accentColor,
                        activeAccountId = activeAccount.id,
                        categoryOverrides = categoryOverrides,
                        onLongPressPackage = { overridingPkgItem = it }
                    )
                }
            }

            if (dailyRentItems.isNotEmpty()) {
                item(key = "section_daily_rent") {
                    CollapsibleBreakdownCard(
                        title = "日租宝",
                        items = dailyRentItems,
                        subPkgDeltas = subPkgDeltas,
                        valueBucketDeltas = valueBucketDeltas,
                        accentColor = accentColor,
                        activeAccountId = activeAccount.id,
                        categoryOverrides = categoryOverrides,
                        onLongPressPackage = { overridingPkgItem = it }
                    )
                }
            }

            if (outOfPlanItems.isNotEmpty()) {
                item(key = "section_out_of_plan") {
                    CollapsibleBreakdownCard(
                        title = "套餐外流量",
                        items = outOfPlanItems,
                        subPkgDeltas = subPkgDeltas,
                        valueBucketDeltas = valueBucketDeltas,
                        accentColor = accentColor,
                        activeAccountId = activeAccount.id,
                        categoryOverrides = categoryOverrides,
                        onLongPressPackage = { overridingPkgItem = it }
                    )
                }
            }

            // Always render 公免 section like 1TS so user can inspect 公免 anytime
            item(key = "section_public_free") {
                val publicFreeTitle = if (activeAccount.carrier == Carrier.UNICOM) {
                    "联通公免流量"
                } else {
                    "公免&免流流量"
                }
                CollapsibleBreakdownCard(
                    title = publicFreeTitle,
                    items = publicFreeItems,
                    subPkgDeltas = subPkgDeltas,
                    valueBucketDeltas = valueBucketDeltas,
                    accentColor = accentColor,
                    activeAccountId = activeAccount.id,
                    categoryOverrides = categoryOverrides,
                    onLongPressPackage = { overridingPkgItem = it },
                    headerUsedOverrideMb = latestSnapshot?.publicFreeUsedMb,
                    defaultExpanded = publicFreeItems.isNotEmpty() || (latestSnapshot?.publicFreeUsedMb ?: 0.0) > 0.001,
                    emptyMessage = "本月暂无公免消耗记录"
                )
            }
        }
    }

    val targetPkg = overridingPkgItem
    if (targetPkg != null && activeAccount != null) {
        val normTitle = com.iosflow.monitor.data.FlowStorage.normalizeCategoryOverrideTitle(targetPkg.title)
        val curOverride = categoryOverrides[com.iosflow.monitor.data.FlowStorage.overrideKey(activeAccount.id, targetPkg.title)]
        PackageCategoryOverrideDialog(
            packageTitle = normTitle.ifBlank { targetPkg.title },
            currentOverride = curOverride,
            accentColor = accentColor,
            onSelect = { chosen ->
                onSetPackageCategoryOverride?.invoke(targetPkg.title, chosen)
                val label = when (chosen) {
                    null -> "已恢复自动识别"
                    BucketCategory.DOMESTIC -> "已归为国内通用（计入跳点）"
                    BucketCategory.DIRECT -> "已归为定向免流（计入本免）"
                    BucketCategory.PUBLIC_FREE -> "已归为公免流量（计入公免）"
                    else -> "已更新分类"
                }
                onShowMessage?.invoke("$normTitle：$label")
                overridingPkgItem = null
            },
            onDismiss = { overridingPkgItem = null }
        )
    }

    if (showResetBaselineConfirm) {
        val baseClock = formatTimeClock(flowDiff?.baselineTimeMillis ?: 0L)
        IosAlertDialog(
            title = "重置跳值基准",
            message = "确定将当前流量快照设为新的跳点计算起点吗？（原基准 $baseClock 将被更新）",
            confirmText = "确认重置",
            onConfirm = {
                showResetBaselineConfirm = false
                onResetBaseline()
            },
            dismissText = "取消",
            onDismiss = { showResetBaselineConfirm = false },
            isDestructive = true
        )
    }
}

@Composable
fun OverviewLiquidGlassTopBar(
    accentColor: Color,
    activeAccount: CarrierAccount?,
    allAccounts: List<CarrierAccount>,
    latestByAccount: Map<String, FlowSnapshot>,
    isRefreshing: Boolean,
    isOverlayRunning: Boolean,
    lastError: String?,
    isDark: Boolean,
    onSelectAccount: (String) -> Unit,
    onNavigateToAccounts: () -> Unit,
    mascotStickerBitmap: ImageBitmap? = null,
    onOpenThemeGallery: (() -> Unit)? = null,
    onToggleTheme: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val colors = LocalLiquidColors.current
    var accountMenuExpanded by remember { mutableStateOf(false) }
    val accountTitle = activeAccount?.let {
        com.iosflow.monitor.network.RedactedLogFormatter.redact(
            it.name.ifBlank { it.carrier.displayName }
        )
    } ?: "2TS"
    val subtitle = maskPhone(activeAccount?.phone)
        ?: activeAccount?.carrier?.displayName
        ?: "点此添加账号"

    val hasError = !lastError.isNullOrBlank()
    val statusText = when {
        isRefreshing -> "刷新中"
        hasError -> if (com.iosflow.monitor.data.FlowCalculator.isAuthExpiredErrorMessage(lastError)) "待重登" else "异常"
        isOverlayRunning -> "监控中"
        else -> "在线"
    }
    val statusDotColor = when {
        hasError -> OVERVIEW_AMBER_USED_COLOR
        isOverlayRunning -> OVERVIEW_HEALTHY_GREEN_COLOR
        else -> accentColor
    }

    val topInset = rememberAdaptiveTopInset()
    val pillTint = if (isDark) Color(0xFF1A1A20).copy(alpha = 0.42f) else Color.White.copy(alpha = 0.56f)

    LiquidProgressiveTopBar(
        modifier = modifier,
        blurRadius = 26.dp,
        featherBottomDp = 16.dp,
        accentGlow = accentColor
    ) {
        Spacer(modifier = Modifier.height(topInset + 4.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            // Left: Floating Liquid Glass Account Switcher Capsule
            Box(modifier = Modifier.weight(1f, fill = false)) {
                LiquidRealGlassBox(
                    shape = CircleShape,
                    blurRadius = 22.dp,
                    tintColor = pillTint,
                    modifier = Modifier.clickable {
                        if (allAccounts.isNotEmpty()) {
                            accountMenuExpanded = true
                        } else {
                            onNavigateToAccounts()
                        }
                    }
                ) {
                    Row(
                        modifier = Modifier.padding(start = 6.dp, end = 10.dp, top = 5.dp, bottom = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(accentColor.copy(alpha = if (isDark) 0.24f else 0.16f))
                                .border(1.2.dp, accentColor.copy(alpha = 0.65f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            if (mascotStickerBitmap != null) {
                                Image(
                                    bitmap = mascotStickerBitmap,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.WaterDrop,
                                    contentDescription = null,
                                    tint = accentColor,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(8.dp))

                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = accountTitle,
                                    color = colors.textPrimary,
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Icon(
                                    imageVector = Icons.Rounded.ArrowDropDown,
                                    contentDescription = "切换账号",
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Text(
                                text = subtitle,
                                color = colors.textSecondary,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                val menuBg = colors.glassSurfaceStrong.let {
                    it.copy(alpha = it.alpha.coerceAtLeast(0.94f))
                }
                DropdownMenu(
                    expanded = accountMenuExpanded,
                    onDismissRequest = { accountMenuExpanded = false },
                    modifier = Modifier.background(menuBg)
                ) {
                    allAccounts.forEach { account ->
                        val isSelected = account.id == activeAccount?.id
                        val snap = latestByAccount[account.id]
                        val remainHint = if (snap != null) {
                            com.iosflow.monitor.data.FlowCalculator.resolvePrimaryQuotaDisplay(snap)
                                .let { " · ${it.label} ${it.valueText}" }
                        } else ""
                        DropdownMenuItem(
                            text = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(carrierColor(account.carrier))
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    val safeAccName = com.iosflow.monitor.network.RedactedLogFormatter.redact(
                                        account.name.ifBlank { account.carrier.displayName }
                                    )
                                    Text(
                                        text = "${account.carrier.shortName} · $safeAccName$remainHint",
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            },
                            onClick = {
                                accountMenuExpanded = false
                                onSelectAccount(account.id)
                            }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            // Right: Floating Liquid Glass Status Pill + Theme Actions
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                LiquidRealGlassBox(
                    shape = CircleShape,
                    blurRadius = 20.dp,
                    tintColor = pillTint
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.5.dp)
                                .clip(CircleShape)
                                .background(statusDotColor)
                        )
                        Text(
                            text = statusText,
                            color = colors.textPrimary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }
                }

                if (onOpenThemeGallery != null) {
                    LiquidRealGlassBox(
                        shape = CircleShape,
                        blurRadius = 20.dp,
                        tintColor = pillTint,
                        modifier = Modifier
                            .size(34.dp)
                            .clickable(onClick = onOpenThemeGallery)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Palette,
                            contentDescription = "主题皮肤与图库",
                            tint = accentColor,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                }

                if (onToggleTheme != null) {
                    LiquidRealGlassBox(
                        shape = CircleShape,
                        blurRadius = 20.dp,
                        tintColor = pillTint,
                        modifier = Modifier
                            .size(34.dp)
                            .clickable(onClick = onToggleTheme)
                    ) {
                        Icon(
                            imageVector = if (isDark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                            contentDescription = "切换深浅模式",
                            tint = colors.textPrimary,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun OneTsCard(
    accentColor: Color,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = LocalLiquidColors.current
    val cardBg = colors.glassSurface
    val shape = RoundedCornerShape(12.dp)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(cardBg, shape)
            .border(0.8.dp, accentColor.copy(alpha = 0.25f), shape),
        content = content
    )
}

@Composable
private fun rememberLiveNetworkEnv(): NetworkEnvSnapshot {
    val context = LocalContext.current
    val envRevision by NetworkEnvInspector.envRevision.collectAsState()
    var env by remember { mutableStateOf(NetworkEnvInspector.inspect(context)) }
    LaunchedEffect(context, envRevision) {
        env = NetworkEnvInspector.inspectAsync(context, forceProbe = envRevision == 0)
    }
    DisposableEffect(context) {
        val cm = runCatching {
            context.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        }.getOrNull()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                env = NetworkEnvInspector.inspect(context)
            }

            override fun onLost(network: Network) {
                env = NetworkEnvInspector.inspect(context)
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                env = NetworkEnvInspector.inspect(context)
            }
        }
        if (cm != null) {
            runCatching {
                val req = NetworkRequest.Builder()
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .build()
                cm.registerNetworkCallback(req, cb)
            }
        }
        onDispose {
            if (cm != null) {
                runCatching { cm.unregisterNetworkCallback(cb) }
            }
        }
    }
    return env
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PackageSummaryCard(
    latestSnapshot: FlowSnapshot?,
    billingCycleDay: Int = 1,
    isRefreshing: Boolean,
    isOverlayRunning: Boolean,
    accentColor: Color,
    networkEnv: NetworkEnvSnapshot,
    onShowMessage: ((String) -> Unit)? = null,
    onRefresh: () -> Unit,
    onToggleOverlay: () -> Unit
) {
    val colors = LocalLiquidColors.current
    val packageLabel = latestSnapshot?.packageName?.ifBlank { "等待查询" } ?: "等待查询"
    val timeLabel = remember(latestSnapshot?.queryTimeMillis) {
        if (latestSnapshot != null) formatFullDateTime(latestSnapshot.queryTimeMillis) else "未查询"
    }

    OneTsCard(accentColor = accentColor) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            // Top Row: Package info + two mini action buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "套餐名称：$packageLabel",
                        color = colors.textPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        lineHeight = 18.sp
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "查询时间：$timeLabel",
                        color = colors.textSecondary,
                        fontSize = 13.sp,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val summaryQuota = remember(latestSnapshot) {
                        latestSnapshot?.let { com.iosflow.monitor.data.FlowCalculator.resolvePrimaryQuotaDisplay(it) }
                    }
                    val isUncappedDom = summaryQuota != null && summaryQuota.label == "通用" && !summaryQuota.isDepleted
                    val netMeta = latestSnapshot?.networkMetaText.orEmpty()
                    val dailyRemainingHint = remember(latestSnapshot?.domesticRemainMb, isUncappedDom, billingCycleDay) {
                        val remainMb = latestSnapshot?.domesticRemainMb ?: 0.0
                        val daysLeft = com.iosflow.monitor.data.FlowCalculator.computeDaysLeftInBillingCycle(billingCycleDay)
                        when {
                            remainMb > 0.0 -> "本账期余 ${daysLeft} 天 · 日均可用 ${format1TsMetric(remainMb / daysLeft)}"
                            isUncappedDom -> "本账期余 ${daysLeft} 天 · 通用不限量"
                            else -> ""
                        }
                    }
                    Spacer(modifier = Modifier.height(5.dp))
                    val envColor = when {
                        networkEnv.isSafeCellularVpn -> HEALTHY_GREEN_COLOR
                        networkEnv.isDirectCellularWarning -> AMBER_USED_COLOR
                        else -> accentColor
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (netMeta.isNotBlank()) {
                            val hasLimitWarn = netMeta.contains("限速")
                            val pillColor = if (hasLimitWarn) ALERT_RED_COLOR else accentColor
                            Text(
                                text = netMeta,
                                color = pillColor,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(pillColor.copy(alpha = if (colors.isDark) 0.16f else 0.09f))
                                    .padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                        if (dailyRemainingHint.isNotBlank()) {
                            Text(
                                text = dailyRemainingHint,
                                color = accentColor,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(accentColor.copy(alpha = if (colors.isDark) 0.16f else 0.09f))
                                    .padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                        Text(
                            text = "环境：${networkEnv.shortBadge}",
                            color = envColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(envColor.copy(alpha = if (colors.isDark) 0.16f else 0.09f))
                                .clickable { onShowMessage?.invoke(networkEnv.detailTip) }
                                .padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(10.dp))

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OneTsMiniActionButton(
                        text = if (isRefreshing) "刷新中" else "刷新",
                        accentColor = accentColor,
                        enabled = !isRefreshing,
                        onClick = onRefresh
                    )
                    OneTsMiniActionButton(
                        text = if (isOverlayRunning) "关监控" else "开监控",
                        accentColor = if (isOverlayRunning) HEALTHY_GREEN_COLOR else accentColor,
                        onClick = onToggleOverlay
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(thickness = 0.5.dp, color = colors.dividerColor)
            Spacer(modifier = Modifier.height(11.dp))

            // Bottom 4-Column Row (1TS Style): 余额 | 余量 | 语音 | 积分
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FourColumnMetric(
                    label = "余额",
                    value = latestSnapshot?.balanceText?.ifBlank { "-" } ?: "-",
                    modifier = Modifier.weight(1f)
                )
                val rowSummaryQuota = remember(latestSnapshot) {
                    latestSnapshot?.let { com.iosflow.monitor.data.FlowCalculator.resolvePrimaryQuotaDisplay(it) }
                }
                val isUncappedRemain = rowSummaryQuota != null && rowSummaryQuota.label == "通用" && !rowSummaryQuota.isDepleted
                FourColumnMetric(
                    label = "余量",
                    value = when {
                        latestSnapshot == null -> "-"
                        isUncappedRemain -> "不限量"
                        else -> format1TsMetric(latestSnapshot.domesticRemainMb)
                    },
                    modifier = Modifier.weight(1f)
                )
                FourColumnMetric(
                    label = "语音",
                    value = latestSnapshot?.voiceText?.ifBlank { "-" } ?: "-",
                    modifier = Modifier.weight(1f)
                )
                FourColumnMetric(
                    label = "积分",
                    value = latestSnapshot?.pointsText?.ifBlank { "-" } ?: "-",
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun OneTsMiniActionButton(
    text: String,
    accentColor: Color,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val colors = LocalLiquidColors.current
    val shape = RoundedCornerShape(8.dp)
    val fill = accentColor.copy(alpha = if (colors.isDark) 0.16f else 0.08f)
    val border = accentColor.copy(alpha = 0.45f)

    Box(
        modifier = Modifier
            .width(68.dp)
            .height(30.dp)
            .alpha(if (enabled) 1f else 0.55f)
            .clip(shape)
            .background(fill, shape)
            .border(0.8.dp, border, shape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = accentColor,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
private fun FourColumnMetric(
    label: String,
    value: String,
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
            fontSize = 12.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = value,
            color = colors.textPrimary,
            fontSize = 14.5.sp,
            fontWeight = FontWeight.SemiBold,
            style = TextStyle(fontFeatureSettings = "tnum"),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun JumpAndFreeFlowStripCard(
    activeAccount: CarrierAccount,
    latestSnapshot: FlowSnapshot?,
    flowDiff: FlowDiff?,
    accentColor: Color,
    onResetBaseline: () -> Unit,
    onOpenSpeedTest: (() -> Unit)? = null,
    onOpenHostProbe: (() -> Unit)? = null,
    onOpenFlowHistory: (() -> Unit)? = null,
    onOpenServicePortal: (() -> Unit)? = null,
    onCopySummary: (() -> Unit)? = null
) {
    val colors = LocalLiquidColors.current
    val jumpBaselineMb = flowDiff?.jumpFromBaselineMb ?: 0.0
    val freeDeltaMb = ((flowDiff?.directDeltaFromBaselineMb ?: 0.0) +
        (flowDiff?.publicFreeDeltaFromBaselineMb ?: 0.0)).coerceAtLeast(0.0)
    val domesticUsedMb = latestSnapshot?.domesticUsedMb ?: 0.0
    val freeAndDirectUsedMb = (latestSnapshot?.directUsedMb ?: 0.0) + (latestSnapshot?.publicFreeUsedMb ?: 0.0)
    val totalUsedMb = latestSnapshot?.totalUsedMb ?: (domesticUsedMb + freeAndDirectUsedMb)
    val hasUnlimitedDirect = latestSnapshot?.items?.any {
        it.category == BucketCategory.DIRECT && it.isUnlimited
    } == true
    val directRemainLabel = when {
        latestSnapshot == null -> "-"
        latestSnapshot.directRemainMb > 0.0 -> format1TsMetric(latestSnapshot.directRemainMb)
        hasUnlimitedDirect -> "不限量"
        else -> "0.00M"
    }

    OneTsCard(accentColor = accentColor) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FiveColumnMetric(
                    label = "跳点",
                    value = format1TsMetric(jumpBaselineMb),
                    valueColor = if (jumpBaselineMb > 0.001) ALERT_RED_COLOR else HEALTHY_GREEN_COLOR,
                    modifier = Modifier.weight(1f)
                )
                FiveColumnMetric(
                    label = "本免",
                    value = format1TsMetric(freeDeltaMb),
                    valueColor = if (freeDeltaMb > 0.001) HEALTHY_GREEN_COLOR else colors.textPrimary,
                    modifier = Modifier.weight(1f)
                )
                FiveColumnMetric(
                    label = "通用",
                    value = format1TsMetric(domesticUsedMb),
                    valueColor = colors.textPrimary,
                    modifier = Modifier.weight(1f)
                )
                FiveColumnMetric(
                    label = "合计",
                    value = format1TsMetric(totalUsedMb),
                    valueColor = accentColor,
                    modifier = Modifier.weight(1f)
                )
                FiveColumnMetric(
                    label = "月免",
                    value = format1TsMetric(freeAndDirectUsedMb),
                    valueColor = accentColor,
                    modifier = Modifier.weight(1f)
                )
            }

            HorizontalDivider(thickness = 0.5.dp, color = colors.dividerColor)

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    val hasMeaningfulDirectRemain = latestSnapshot != null && (latestSnapshot.directRemainMb > 0.0 || hasUnlimitedDirect)
                    val sessionTotalDelta = jumpBaselineMb + freeDeltaMb
                    val burnRate = com.iosflow.monitor.data.FlowCalculator.formatSessionBurnRate(
                        baselineMillis = flowDiff?.baselineTimeMillis ?: 0L,
                        currentMillis = flowDiff?.currentTimeMillis ?: 0L,
                        deltaMb = sessionTotalDelta
                    )
                    val freeRateText = when {
                        sessionTotalDelta >= 0.05 ->
                            " · 免流率 ${String.format(Locale.US, "%.1f%%", (freeDeltaMb / sessionTotalDelta) * 100.0)}"
                        (domesticUsedMb + freeAndDirectUsedMb) >= 0.1 && freeAndDirectUsedMb > 0.0 ->
                            " · 月免率 ${String.format(Locale.US, "%.1f%%", (freeAndDirectUsedMb / (domesticUsedMb + freeAndDirectUsedMb)) * 100.0)}"
                        else -> ""
                    }
                    val rateTail = if (burnRate != null && freeRateText.isEmpty()) " · 速率 $burnRate" else ""
                    val footerCaption = if (hasMeaningfulDirectRemain) {
                        "定余 $directRemainLabel · 基准 ${formatTimeClock(flowDiff?.baselineTimeMillis ?: 0L)}$freeRateText$rateTail"
                    } else {
                        "基准 ${formatTimeClock(flowDiff?.baselineTimeMillis ?: 0L)}$freeRateText$rateTail"
                    }
                    Text(
                        text = footerCaption,
                        color = colors.textSecondary,
                        fontSize = 11.sp,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (onCopySummary != null) {
                            StripFooterAction(text = "复制", color = colors.textSecondary, onClick = onCopySummary)
                        }
                        StripFooterAction(text = "重置跳点", color = accentColor, onClick = onResetBaseline)
                    }
                }

                // Second row: single-line scrollable tool capsules
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (onOpenFlowHistory != null) {
                        StripToolPill(text = "跳点记录", color = accentColor, onClick = onOpenFlowHistory)
                    }
                    if (onOpenHostProbe != null) {
                        StripToolPill(text = "免流Host", color = accentColor, onClick = onOpenHostProbe)
                    }
                    if (onOpenSpeedTest != null) {
                        StripToolPill(text = "测速", color = accentColor, onClick = onOpenSpeedTest)
                    }
                    if (onOpenServicePortal != null) {
                        StripToolPill(text = "营业厅&福利", color = accentColor, onClick = onOpenServicePortal)
                    }
                }
            }
        }
    }
}

@Composable
private fun StripToolPill(
    text: String,
    color: Color,
    onClick: () -> Unit
) {
    Text(
        text = text,
        color = color,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        modifier = Modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.11f))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.5.dp, vertical = 4.dp)
    )
}

@Composable
private fun StripFooterAction(
    text: String,
    color: Color,
    onClick: () -> Unit
) {
    Text(
        text = text,
        color = color,
        fontSize = 11.5.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 2.dp)
    )
}

@Composable
private fun FiveColumnMetric(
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
            fontSize = 11.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = value,
            color = valueColor,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            style = TextStyle(fontFeatureSettings = "tnum"),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
