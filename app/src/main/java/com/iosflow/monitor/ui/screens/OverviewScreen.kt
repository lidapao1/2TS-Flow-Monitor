package com.iosflow.monitor.ui.screens

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.KeyboardArrowDown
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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
import com.iosflow.monitor.ui.components.formatTimeClock
import com.iosflow.monitor.ui.theme.LocalLiquidColors
import com.iosflow.monitor.ui.theme.ThemePackCatalog
import com.iosflow.monitor.ui.theme.carrierColor
import com.iosflow.monitor.ui.theme.rememberAdaptiveNavInset
import com.iosflow.monitor.ui.theme.rememberAdaptiveTopInset
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

private fun format1TsMetric(mb: Double): String {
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

private fun format1TsPkgSize(mb: Double): String {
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
    return SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(millis))
}

private val AMBER_USED_COLOR = Color(0xFFE6931E)
private val ALERT_RED_COLOR = Color(0xFFE5484D)
private val HEALTHY_GREEN_COLOR = Color(0xFF16A34A)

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
    onToggleTheme: (() -> Unit)? = null,
    themePackId: String = "classic",
    accentPreset: Int = 0,
    mascotStickerBitmap: ImageBitmap? = null,
    onCycleAccent: (() -> Unit)? = null,
    onOpenThemeGallery: (() -> Unit)? = null,
    onOpenSpeedTest: (() -> Unit)? = null,
    onOpenOnlineRecords: (() -> Unit)? = null,
    onOpenHostProbe: (() -> Unit)? = null,
    onOpenFlowHistory: (() -> Unit)? = null,
    onOpenFreeFlowClaim: (() -> Unit)? = null,
    onOpenServicePortal: (() -> Unit)? = null,
    categoryOverrides: Map<String, BucketCategory> = emptyMap(),
    onSetPackageCategoryOverride: ((String, BucketCategory?) -> Unit)? = null,
    onShowMessage: ((String) -> Unit)? = null
) {
    val colors = LocalLiquidColors.current
    val navBottom = rememberAdaptiveNavInset()
    val accentColor = remember(themePackId, accentPreset, colors.isDark) {
        ThemePackCatalog.resolveOverviewAccent(themePackId, accentPreset, colors.isDark)
    }
    var accountMenuExpanded by remember { mutableStateOf(false) }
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

    Column(modifier = Modifier.fillMaxSize()) {
        // Full-Width 1TS Top Colored Header Bar (edge-to-edge under status bar)
        OneTsTopHeaderBar(
            accentColor = accentColor,
            activeAccount = activeAccount,
            allAccounts = allAccounts,
            latestByAccount = latestByAccount,
            isRefreshing = isRefreshing,
            isOverlayRunning = isOverlayRunning,
            lastError = lastError,
            isDark = colors.isDark,
            accountMenuExpanded = accountMenuExpanded,
            onAccountMenuExpandedChange = { accountMenuExpanded = it },
            onSelectAccount = onSelectAccount,
            onNavigateToAccounts = onNavigateToAccounts,
            mascotStickerBitmap = mascotStickerBitmap,
            onOpenThemeGallery = onOpenThemeGallery,
            onCycleAccent = onCycleAccent,
            onToggleTheme = onToggleTheme
        )

        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = onRefresh,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 12.dp, bottom = navBottom + 118.dp),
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
                    onOpenOnlineRecords = onOpenOnlineRecords,
                    onOpenHostProbe = onOpenHostProbe,
                    onOpenFlowHistory = onOpenFlowHistory,
                    onOpenFreeFlowClaim = onOpenFreeFlowClaim,
                    onOpenServicePortal = onOpenServicePortal,
                    onCopySummary = {
                        val snap = latestSnapshot
                        if (snap == null) {
                            onShowMessage?.invoke("暂无可复制的流量数据")
                        } else {
                            val label = activeAccount.name.ifBlank { snap.carrier.shortName }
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
            val allItems = latestSnapshot?.items.orEmpty()
            val rawInPlanItems = allItems.filter { item ->
                !item.isUnshared && item.category !in setOf(
                    BucketCategory.PUBLIC_FREE,
                    BucketCategory.DAILY_RENT,
                    BucketCategory.OUT_OF_PLAN
                )
            }
            val rawUnsharedItems = allItems.filter { item ->
                item.isUnshared && item.category !in setOf(
                    BucketCategory.PUBLIC_FREE,
                    BucketCategory.DAILY_RENT,
                    BucketCategory.OUT_OF_PLAN
                )
            }
            val subPkgDeltas = com.iosflow.monitor.data.FlowCalculator.computeSubPackageDeltas(
                baselineSnapshot,
                latestSnapshot
            )
            val filterSourceCount = rawInPlanItems.size + rawUnsharedItems.size
            val usedCount = (rawInPlanItems + rawUnsharedItems).count { it.usedMb > 0.001 }
            val domCount = (rawInPlanItems + rawUnsharedItems).count { it.category == BucketCategory.DOMESTIC }
            val freeCount = (rawInPlanItems + rawUnsharedItems).count { it.category == BucketCategory.DIRECT }
            val changedCount = (rawInPlanItems + rawUnsharedItems).count { item ->
                com.iosflow.monitor.data.FlowCalculator.lookupGroupSessionDeltaMb(subPkgDeltas, item.category, item.title) >= 0.01
            }
            val expiringCount = (rawInPlanItems + rawUnsharedItems).count { item ->
                val d = com.iosflow.monitor.data.FlowCalculator.parseDaysUntilExpiry(item.endDate)
                d != null && d in 0..7 && !item.isUnlimited && item.remainMb > 0.5
            }

            val cleanQuery = pkgSearchQuery.trim()
            fun applyPkgFilter(list: List<SubPackageItem>): List<SubPackageItem> {
                val byTab = when (pkgFilterTab) {
                    PkgFilterTab.USED -> list.filter { it.usedMb > 0.001 }
                    PkgFilterTab.DOMESTIC -> list.filter { it.category == BucketCategory.DOMESTIC }
                    PkgFilterTab.DIRECT -> list.filter { it.category == BucketCategory.DIRECT }
                    PkgFilterTab.CHANGED -> list.filter { item ->
                        com.iosflow.monitor.data.FlowCalculator.lookupGroupSessionDeltaMb(subPkgDeltas, item.category, item.title) >= 0.01
                    }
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
            val inPlanItems = applyPkgFilter(rawInPlanItems)
            val unsharedItems = applyPkgFilter(rawUnsharedItems)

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
            val dailyRentItems = com.iosflow.monitor.data.FlowCalculator.sortSubPackages(
                allItems.filter { item ->
                    item.category == BucketCategory.DAILY_RENT &&
                        (item.usedMb > 0.001 || item.remainMb > 0.001 || item.totalMb > 0.001) &&
                        (!pkgSearchOpen || cleanQuery.isEmpty() || item.title.contains(cleanQuery, ignoreCase = true))
                },
                pkgSortMode
            )
            val outOfPlanItems = com.iosflow.monitor.data.FlowCalculator.sortSubPackages(
                allItems.filter { item ->
                    item.category == BucketCategory.OUT_OF_PLAN &&
                        (item.usedMb > 0.001 || item.remainMb > 0.001 || item.totalMb > 0.001) &&
                        (!pkgSearchOpen || cleanQuery.isEmpty() || item.title.contains(cleanQuery, ignoreCase = true))
                },
                pkgSortMode
            )
            val publicFreeItems = com.iosflow.monitor.data.FlowCalculator.sortSubPackages(
                allItems.filter { item ->
                    item.category == BucketCategory.PUBLIC_FREE &&
                        (!pkgSearchOpen || cleanQuery.isEmpty() || item.title.contains(cleanQuery, ignoreCase = true))
                },
                pkgSortMode
            )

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
private fun OneTsTopHeaderBar(
    accentColor: Color,
    activeAccount: CarrierAccount?,
    allAccounts: List<CarrierAccount>,
    latestByAccount: Map<String, FlowSnapshot>,
    isRefreshing: Boolean,
    isOverlayRunning: Boolean,
    lastError: String?,
    isDark: Boolean,
    accountMenuExpanded: Boolean,
    onAccountMenuExpandedChange: (Boolean) -> Unit,
    onSelectAccount: (String) -> Unit,
    onNavigateToAccounts: () -> Unit,
    mascotStickerBitmap: ImageBitmap? = null,
    onOpenThemeGallery: (() -> Unit)? = null,
    onCycleAccent: (() -> Unit)?,
    onToggleTheme: (() -> Unit)?
) {
    val accountTitle = activeAccount?.let {
        com.iosflow.monitor.network.RedactedLogFormatter.redact(
            it.name.ifBlank { it.carrier.displayName }
        )
    } ?: "2TS"
    val subtitle = maskPhone(activeAccount?.phone)
        ?: activeAccount?.carrier?.displayName
        ?: "未添加账号"

    val hasError = !lastError.isNullOrBlank()
    val statusText = when {
        isRefreshing -> "刷新中..."
        hasError -> if (com.iosflow.monitor.data.FlowCalculator.isAuthExpiredErrorMessage(lastError)) "会话待重登" else "查询异常"
        isOverlayRunning -> "悬浮窗运行中"
        else -> "已连接"
    }
    val statusColor = if (hasError) Color(0xFFFDE68A) else Color(0xFFA7F3D0)

    val topInset = rememberAdaptiveTopInset()
    val headerAlpha = (0.68f + 0.32f * LocalLiquidColors.current.glassSurface.alpha).coerceIn(0.72f, 1f)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(accentColor.copy(alpha = headerAlpha))
            .padding(top = topInset)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        // Left: White circular water-drop badge + Account switcher + Masked phone/carrier
        Box(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable {
                        if (allAccounts.isNotEmpty()) {
                            onAccountMenuExpandedChange(true)
                        } else {
                            onNavigateToAccounts()
                        }
                    }
                    .padding(end = 6.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .border(1.5.dp, Color.White, CircleShape),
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
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(10.dp))

                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = accountTitle,
                            color = Color.White,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Spacer(modifier = Modifier.width(2.dp))
                        Icon(
                            imageVector = Icons.Rounded.ArrowDropDown,
                            contentDescription = "切换账号",
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Text(
                        text = subtitle,
                        color = Color.White.copy(alpha = 0.9f),
                        fontSize = 12.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            DropdownMenu(
                expanded = accountMenuExpanded,
                onDismissRequest = { onAccountMenuExpandedChange(false) }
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
                            onAccountMenuExpandedChange(false)
                            onSelectAccount(account.id)
                        }
                    )
                }
            }
        }

        // Right: Status indicator + compact theme/accent icon buttons
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = statusText,
                color = statusColor,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )

            val themeTap = onOpenThemeGallery ?: onCycleAccent
            if (themeTap != null) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .clickable(onClick = themeTap),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Palette,
                        contentDescription = "主题皮肤与图库",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            if (onToggleTheme != null) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onToggleTheme),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isDark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                        contentDescription = "切换深浅模式",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun OneTsCard(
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
    var env by remember { mutableStateOf(NetworkEnvInspector.inspect(context)) }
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
    val timeLabel = if (latestSnapshot != null) formatFullDateTime(latestSnapshot.queryTimeMillis) else "未查询"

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
                        text = if (isOverlayRunning) "关悬浮" else "悬浮窗",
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
    onOpenOnlineRecords: (() -> Unit)? = null,
    onOpenHostProbe: (() -> Unit)? = null,
    onOpenFlowHistory: (() -> Unit)? = null,
    onOpenFreeFlowClaim: (() -> Unit)? = null,
    onOpenServicePortal: (() -> Unit)? = null,
    onCopySummary: (() -> Unit)? = null
) {
    val colors = LocalLiquidColors.current
    val jumpBaselineMb = flowDiff?.jumpFromBaselineMb ?: 0.0
    val jumpPreviousMb = flowDiff?.jumpFromPreviousMb ?: 0.0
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
                    if (onOpenFreeFlowClaim != null) {
                        StripToolPill(text = "福利领包", color = accentColor, onClick = onOpenFreeFlowClaim)
                    }
                    if (onOpenServicePortal != null) {
                        StripToolPill(text = "营业厅", color = accentColor, onClick = onOpenServicePortal)
                    }
                    if (activeAccount.carrier == Carrier.UNICOM && onOpenOnlineRecords != null) {
                        StripToolPill(text = "上网记录", color = accentColor, onClick = onOpenOnlineRecords)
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

@Composable
private fun CollapsibleBreakdownCard(
    title: String,
    items: List<SubPackageItem>,
    subPkgDeltas: Map<String, Double> = emptyMap(),
    accentColor: Color,
    activeAccountId: String = "",
    categoryOverrides: Map<String, BucketCategory> = emptyMap(),
    onLongPressPackage: ((SubPackageItem) -> Unit)? = null,
    showOverrideHint: Boolean = false,
    headerUsedOverrideMb: Double? = null,
    defaultExpanded: Boolean = true,
    emptyMessage: String? = null
) {
    val colors = LocalLiquidColors.current
    var expanded by rememberSaveable(activeAccountId, title, defaultExpanded) { mutableStateOf(defaultExpanded) }
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium),
        label = "section_chevron"
    )
    val sectionUsedMb = remember(items, headerUsedOverrideMb) {
        val summed = items.sumOf { it.usedMb }
        if (summed > 0.0 || headerUsedOverrideMb == null) summed else headerUsedOverrideMb
    }
    val foldedItems = remember(items) { foldItemsForDisplay(items) }

    OneTsCard(accentColor = accentColor) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = title,
                    color = colors.textPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = buildAnnotatedString {
                            withStyle(SpanStyle(color = colors.textSecondary, fontSize = 13.sp, fontWeight = FontWeight.Normal)) {
                                append("已用 ")
                            }
                            withStyle(SpanStyle(color = AMBER_USED_COLOR, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)) {
                                append(format1TsPkgSize(sectionUsedMb))
                            }
                        },
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        maxLines = 1
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = if (expanded) "收起" else "展开",
                        tint = colors.textSecondary,
                        modifier = Modifier
                            .size(20.dp)
                            .rotate(chevronRotation)
                    )
                }
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(),
                exit = shrinkVertically()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(thickness = 0.5.dp, color = colors.dividerColor)
                    if (foldedItems.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 22.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = emptyMessage ?: "暂无数据",
                                color = colors.textSecondary,
                                fontSize = 13.5.sp
                            )
                        }
                    } else {
                        foldedItems.forEachIndexed { index, group ->
                            val rawGroupDelta = com.iosflow.monitor.data.FlowCalculator.lookupGroupSessionDeltaMb(
                                deltas = subPkgDeltas,
                                category = group.summary.category,
                                rawTitle = group.summary.title
                            )
                            val safeGroupDelta = com.iosflow.monitor.data.FlowCalculator.clampGroupSessionDeltaMb(
                                rawDeltaMb = rawGroupDelta,
                                groupUsedMb = group.summary.usedMb
                            )
                            OneTsPackageBlock(
                                group = group,
                                sessionDeltaMb = safeGroupDelta,
                                accentColor = accentColor,
                                activeAccountId = activeAccountId,
                                categoryOverrides = categoryOverrides,
                                onLongPressPackage = onLongPressPackage
                            )
                            if (index < foldedItems.lastIndex) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 14.dp),
                                    thickness = 0.5.dp,
                                    color = colors.dividerColor
                                )
                            }
                        }
                        if (showOverrideHint && onLongPressPackage != null) {
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 14.dp),
                                thickness = 0.5.dp,
                                color = colors.dividerColor
                            )
                            Text(
                                text = "提示：长按任意子套餐可手动切换「通用 / 定向 / 公免」归类",
                                color = colors.textTertiary,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

private data class FoldedPackageGroup(
    val summary: SubPackageItem,
    val children: List<SubPackageItem> = emptyList()
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun OneTsPackageBlock(
    group: FoldedPackageGroup,
    sessionDeltaMb: Double = 0.0,
    accentColor: Color,
    activeAccountId: String = "",
    categoryOverrides: Map<String, BucketCategory> = emptyMap(),
    onLongPressPackage: ((SubPackageItem) -> Unit)? = null
) {
    val item = group.summary
    var childrenExpanded by rememberSaveable(item.title, group.children.size) { mutableStateOf(false) }
    val rawTitle = group.children.firstOrNull()?.title ?: item.title
    val customOverride = if (activeAccountId.isNotBlank()) {
        categoryOverrides[com.iosflow.monitor.data.FlowStorage.overrideKey(activeAccountId, rawTitle)]
    } else {
        null
    }
    val colors = LocalLiquidColors.current
    val safeTotal = if (item.totalMb > 0.0) {
        item.totalMb
    } else {
        (item.usedMb + item.remainMb).coerceAtLeast(1.0)
    }
    val targetFraction = if (item.isUnlimited) {
        0f
    } else {
        (item.usedMb / safeTotal).toFloat().coerceIn(0f, 1f)
    }
    val animatedFraction by animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessLow),
        label = "pkg_bar_${item.title}"
    )

    val isDirectionalItem = item.category == BucketCategory.DIRECT ||
        (item.category == BucketCategory.UNLIMITED &&
            (item.title.contains("定向") || item.title.contains("免流") || item.title.contains("专属")))
    val isPublicFreeItem = item.category == BucketCategory.PUBLIC_FREE ||
        (item.category == BucketCategory.UNLIMITED && item.title.contains("公免"))

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (onLongPressPackage != null) {
                    Modifier.combinedClickable(
                        onClick = { if (group.children.size > 1) childrenExpanded = !childrenExpanded },
                        onLongClick = { onLongPressPackage(group.children.firstOrNull() ?: item) }
                    )
                } else if (group.children.size > 1) {
                    Modifier.clickable { childrenExpanded = !childrenExpanded }
                } else {
                    Modifier
                }
            )
            .padding(horizontal = 14.dp, vertical = 11.dp)
    ) {
        val hasCarryOver = item.carryOverTotalMb > 0.0
        val displayTitle = buildString {
            append(item.title.ifBlank { item.category.label })
            if (hasCarryOver && !item.title.contains("转结") && !item.title.contains("结转")) {
                append("（上月转结限本月使用）")
            }
        }

        // Full untruncated title (up to 3 lines), with subtle inline [自定义]/[定向]/[公免] tag + session delta pill
        Text(
            text = buildAnnotatedString {
                if (customOverride != null) {
                    withStyle(SpanStyle(color = Color(0xFF5856D6), fontWeight = FontWeight.Bold)) {
                        append("[自定义] ")
                    }
                }
                if (isPublicFreeItem) {
                    withStyle(SpanStyle(color = HEALTHY_GREEN_COLOR, fontWeight = FontWeight.Bold)) {
                        append("[公免] ")
                    }
                } else if (isDirectionalItem) {
                    withStyle(SpanStyle(color = Color(0xFF007AFF), fontWeight = FontWeight.Bold)) {
                        append("[定向] ")
                    }
                }
                append(displayTitle)
            },
            color = colors.textPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            lineHeight = 19.sp,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis
        )

        if (sessionDeltaMb >= 0.01) {
            Spacer(modifier = Modifier.height(4.dp))
            val isExemptDelta = isDirectionalItem || isPublicFreeItem
            val deltaColor = if (isExemptDelta) HEALTHY_GREEN_COLOR else ALERT_RED_COLOR
            val deltaLabel = if (isExemptDelta) {
                "本次免 +${format1TsMetric(sessionDeltaMb)}"
            } else {
                "本次跳 +${format1TsMetric(sessionDeltaMb)}"
            }
            Text(
                text = deltaLabel,
                color = deltaColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                style = TextStyle(fontFeatureSettings = "tnum"),
                modifier = Modifier
                    .clip(CircleShape)
                    .background(deltaColor.copy(alpha = if (colors.isDark) 0.18f else 0.11f))
                    .padding(horizontal = 8.dp, vertical = 2.dp)
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        if (hasCarryOver) {
            PackageProgressRow(
                usedMb = item.carryOverUsedMb.coerceAtLeast(0.0),
                remainMb = item.carryOverRemainMb.coerceAtLeast(0.0),
                totalMb = item.carryOverTotalMb,
                isUnlimited = false,
                isDirectOrPublic = isDirectionalItem || isPublicFreeItem,
                accentColor = accentColor,
                barLabel = "carry_${item.title}"
            )
            Spacer(modifier = Modifier.height(7.dp))
        }

        PackageProgressRow(
            usedMb = item.usedMb,
            remainMb = item.remainMb,
            totalMb = item.totalMb,
            isUnlimited = item.isUnlimited,
            isDirectOrPublic = isDirectionalItem || isPublicFreeItem,
            accentColor = accentColor,
            barLabel = "cur_${item.title}",
            animatedFractionOverride = animatedFraction
        )

        if (item.sharedCards.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            val cols = if (item.sharedCards.size >= 4) 4 else 3
            val chunkedCards = item.sharedCards.chunked(cols)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                chunkedCards.forEach { rowCards ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        rowCards.forEach { card ->
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = card.label,
                                    color = colors.textSecondary,
                                    fontSize = 10.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = format1TsPkgSize(card.usedMb),
                                    color = colors.textPrimary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    style = TextStyle(fontFeatureSettings = "tnum"),
                                    maxLines = 1
                                )
                            }
                        }
                        repeat(cols - rowCards.size) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }

        if (item.endDate.isNotBlank()) {
            Spacer(modifier = Modifier.height(5.dp))
            val daysLeft = remember(item.endDate) {
                com.iosflow.monitor.data.FlowCalculator.parseDaysUntilExpiry(item.endDate)
            }
            val expiringSoon = daysLeft != null && daysLeft in 0..3 && !item.isUnlimited && item.remainMb > 0.5
            Text(
                text = if (expiringSoon) "即将到期（余 ${daysLeft} 天）· ${item.endDate}" else "有效期：${item.endDate}",
                color = if (expiringSoon) AMBER_USED_COLOR else colors.textTertiary,
                fontSize = 11.sp,
                fontWeight = if (expiringSoon) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (group.children.size > 1) {
            var showAllChildren by rememberSaveable(item.title, group.children.size) { mutableStateOf(false) }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = if (childrenExpanded) "收起 ${group.children.size} 个子包明细 ▴" else "查看全部 ${group.children.size} 个子包明细 ▾",
                color = accentColor,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(accentColor.copy(alpha = if (colors.isDark) 0.14f else 0.08f))
                    .clickable { childrenExpanded = !childrenExpanded }
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            )
            AnimatedVisibility(visible = childrenExpanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.pillTrack)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val previewLimit = 15
                    val visibleChildren = if (showAllChildren) group.children else group.children.take(previewLimit)
                    visibleChildren.forEachIndexed { idx, child ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "#${idx + 1} ${child.title}",
                                color = colors.textSecondary,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (child.isUnlimited) "不限量" else "剩 ${format1TsPkgSize(child.remainMb)}/${format1TsPkgSize(child.totalMb)}",
                                color = colors.textPrimary,
                                fontSize = 11.sp,
                                style = TextStyle(fontFeatureSettings = "tnum"),
                                maxLines = 1
                            )
                        }
                    }
                    if (group.children.size > previewLimit) {
                        Text(
                            text = if (showAllChildren) "收起至前 $previewLimit 项 ▴" else "显示全部 ${group.children.size} 项同规格子包 ▾",
                            color = accentColor,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { showAllChildren = !showAllChildren }
                                .padding(vertical = 2.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PackageProgressRow(
    usedMb: Double,
    remainMb: Double,
    totalMb: Double,
    isUnlimited: Boolean,
    isDirectOrPublic: Boolean,
    accentColor: Color,
    barLabel: String,
    animatedFractionOverride: Float? = null
) {
    val colors = LocalLiquidColors.current
    val safeTotal = if (totalMb > 0.0) totalMb else (usedMb + remainMb).coerceAtLeast(1.0)
    val computedFraction = if (isUnlimited) 0f else (usedMb / safeTotal).toFloat().coerceIn(0f, 1f)
    val animFrac by animateFloatAsState(
        targetValue = animatedFractionOverride ?: computedFraction,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessLow),
        label = barLabel
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = buildAnnotatedString {
                withStyle(SpanStyle(color = colors.textSecondary, fontSize = 12.sp)) {
                    append("已用 ")
                }
                withStyle(SpanStyle(color = AMBER_USED_COLOR, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)) {
                    append(format1TsPkgSize(usedMb))
                }
            },
            style = TextStyle(fontFeatureSettings = "tnum"),
            maxLines = 1
        )

        if (isUnlimited) {
            Text(
                text = if (isDirectOrPublic) "专享免流" else "不限量",
                color = if (isDirectOrPublic) Color(0xFF007AFF) else colors.textSecondary,
                fontSize = 12.sp,
                maxLines = 1
            )
        } else {
            val remainColor = if (remainMb <= 1024.0) ALERT_RED_COLOR else colors.textPrimary
            Text(
                text = buildAnnotatedString {
                    withStyle(SpanStyle(color = colors.textSecondary, fontSize = 12.sp)) {
                        append("剩余 ")
                    }
                    withStyle(SpanStyle(color = remainColor, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)) {
                        append(format1TsPkgSize(remainMb))
                    }
                    withStyle(SpanStyle(color = colors.textSecondary, fontSize = 12.sp)) {
                        append("/共 ${format1TsPkgSize(totalMb)}")
                    }
                },
                style = TextStyle(fontFeatureSettings = "tnum"),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }

    Spacer(modifier = Modifier.height(6.dp))

    val barShape = RoundedCornerShape(2.5.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(4.5.dp)
            .clip(barShape)
            .background(accentColor.copy(alpha = 0.14f), barShape)
    ) {
        if (animFrac > 0.002f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(animFrac)
                    .height(4.5.dp)
                    .clip(barShape)
                    .background(accentColor, barShape)
            )
        }
    }
}

private data class FoldKey(
    val title: String,
    val category: BucketCategory,
    val isUnlimited: Boolean,
    val usedTenths: Long,
    val remainTenths: Long,
    val totalTenths: Long,
    val endDate: String
)

private fun foldItemsForDisplay(items: List<SubPackageItem>): List<FoldedPackageGroup> {
    if (items.isEmpty()) return emptyList()

    val noFold = mutableListOf<SubPackageItem>()
    val activePartial = mutableListOf<SubPackageItem>()
    val unused = mutableListOf<SubPackageItem>()
    val exhausted = mutableListOf<SubPackageItem>()

    for (item in items) {
        when {
            item.sharedCards.isNotEmpty() || item.carryOverTotalMb > 0.0 -> noFold.add(item)
            item.usedMb > 0.01 && item.remainMb > 0.01 -> activePartial.add(item)
            item.remainMb > 0.01 && item.usedMb <= 0.01 -> unused.add(item)
            else -> exhausted.add(item)
        }
    }

    fun foldGroup(group: List<SubPackageItem>): List<FoldedPackageGroup> {
        if (group.size <= 1) return group.map { FoldedPackageGroup(it) }
        val buckets = linkedMapOf<FoldKey, MutableList<SubPackageItem>>()
        for (item in group) {
            val key = FoldKey(
                title = item.title,
                category = item.category,
                isUnlimited = item.isUnlimited,
                usedTenths = (item.usedMb * 10.0).roundToLong(),
                remainTenths = (item.remainMb * 10.0).roundToLong(),
                totalTenths = (item.totalMb * 10.0).roundToLong(),
                endDate = item.endDate
            )
            buckets.getOrPut(key) { mutableListOf() }.add(item)
        }
        return buckets.values.map { list ->
            val first = list.first()
            if (list.size > 1) {
                FoldedPackageGroup(
                    summary = first.copy(
                        title = "${first.title} ×${list.size}包",
                        usedMb = list.sumOf { it.usedMb },
                        remainMb = list.sumOf { it.remainMb },
                        totalMb = list.sumOf { it.totalMb }
                    ),
                    children = list
                )
            } else {
                FoldedPackageGroup(first)
            }
        }
    }

    return noFold.map { FoldedPackageGroup(it) } +
        activePartial.map { FoldedPackageGroup(it) } +
        foldGroup(unused) +
        foldGroup(exhausted)
}

@Composable
private fun PackageCategoryOverrideDialog(
    packageTitle: String,
    currentOverride: BucketCategory?,
    accentColor: Color,
    onSelect: (BucketCategory?) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalLiquidColors.current
    val sheetBg = colors.glassSurfaceStrong
    val options: List<Pair<String, BucketCategory?>> = listOf(
        "自动识别（恢复默认）" to null,
        "归为国内通用（消耗计入跳点）" to BucketCategory.DOMESTIC,
        "归为定向免流（消耗计入本免）" to BucketCategory.DIRECT,
        "归为公免流量（消耗计入公免）" to BucketCategory.PUBLIC_FREE
    )

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = true)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(sheetBg)
                .border(0.6.dp, colors.dividerColor, RoundedCornerShape(18.dp))
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "自定义子套餐归类",
                color = colors.textPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = packageTitle,
                color = colors.textSecondary,
                fontSize = 12.5.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            HorizontalDivider(thickness = 0.5.dp, color = colors.dividerColor)

            options.forEach { (label, targetCat) ->
                val selected = currentOverride == targetCat
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (selected) accentColor.copy(alpha = if (colors.isDark) 0.20f else 0.10f)
                            else Color.Transparent
                        )
                        .clickable { onSelect(targetCat) }
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = label,
                        color = if (selected) accentColor else colors.textPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier.weight(1f)
                    )
                    if (selected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = "已选中",
                            tint = accentColor,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            HorizontalDivider(thickness = 0.5.dp, color = colors.dividerColor)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                Text(
                    text = "取消",
                    color = colors.textSecondary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                )
            }
        }
    }
}
