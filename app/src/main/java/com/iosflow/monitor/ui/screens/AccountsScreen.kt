package com.iosflow.monitor.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SimCard
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.iosflow.monitor.data.FlowCalculator
import com.iosflow.monitor.model.AccountKeepAliveStats
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.model.FlowSnapshot
import com.iosflow.monitor.model.MonitorSettings
import com.iosflow.monitor.network.KeepAliveCookieInspector
import com.iosflow.monitor.network.RedactedLogFormatter
import com.iosflow.monitor.network.SessionHealthAnalyzer
import kotlinx.coroutines.delay
import com.iosflow.monitor.ui.components.IosAlertDialog
import com.iosflow.monitor.ui.components.IosSegmentedControl
import com.iosflow.monitor.ui.components.LiquidGlassCard
import com.iosflow.monitor.ui.components.formatTimeClock
import com.iosflow.monitor.ui.theme.LocalLiquidColors
import com.iosflow.monitor.ui.theme.carrierColor
import com.iosflow.monitor.ui.theme.rememberAdaptiveNavInset
import com.iosflow.monitor.ui.theme.rememberAdaptiveTopInset

import java.util.Locale

private val IOS_SYSTEM_BLUE = Color(0xFF007AFF)

private fun maskPhone(phone: String): String = FlowCalculator.maskPhoneForDisplay(phone)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AccountsScreen(
    accounts: List<CarrierAccount>,
    activeAccountId: String?,
    latestByAccount: Map<String, FlowSnapshot> = emptyMap(),
    baselineByAccount: Map<String, FlowSnapshot> = emptyMap(),
    keepAliveStatsByAccount: Map<String, AccountKeepAliveStats> = emptyMap(),
    lastErrorByAccount: Map<String, String> = emptyMap(),
    settings: MonitorSettings = MonitorSettings(),
    isBatteryOptIgnored: Boolean = true,
    isRefreshingAll: Boolean = false,
    onRequestBatteryOptimization: () -> Unit = {},
    onRefreshAllAccounts: () -> Unit = {},
    onSelectAccount: (String) -> Unit,
    onAddAccount: () -> Unit,
    onEditAccount: (CarrierAccount) -> Unit,
    onDeleteAccount: (CarrierAccount) -> Unit,
    onTestAccount: (CarrierAccount) -> Unit,
    onKeepAliveAccount: (CarrierAccount) -> Unit = {}
) {
    val colors = LocalLiquidColors.current
    var selectedFilter by remember { mutableStateOf<Carrier?>(null) }
    var pendingDeleteAccount by remember { mutableStateOf<CarrierAccount?>(null) }
    var dismissBatteryTip by remember { mutableStateOf(false) }

    val filteredAccounts = remember(accounts, selectedFilter) {
        if (selectedFilter == null) accounts
        else accounts.filter { it.carrier == selectedFilter }
    }

    val filterOptions = remember { listOf("全部", "联通", "电信", "移动") }
    val selectedFilterIndex = when (selectedFilter) {
        null -> 0
        Carrier.UNICOM -> 1
        Carrier.TELECOM -> 2
        Carrier.MOBILE -> 3
    }

    val topInset = rememberAdaptiveTopInset()
    val navBottom = rememberAdaptiveNavInset()

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = topInset),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = navBottom + 118.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // iOS Large Title + circular #007AFF "+" button
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "账号",
                    color = colors.textPrimary,
                    fontSize = 34.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.8).sp
                )

                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(IOS_SYSTEM_BLUE)
                        .clickable(onClick = onAddAccount),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "添加账号",
                        tint = Color.White,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        // Clean iOS Segmented Control filter
        item {
            IosSegmentedControl(
                items = filterOptions,
                selectedIndex = selectedFilterIndex,
                onSelect = { index ->
                    selectedFilter = when (index) {
                        1 -> Carrier.UNICOM
                        2 -> Carrier.TELECOM
                        3 -> Carrier.MOBILE
                        else -> null
                    }
                }
            )
        }

        if (!isBatteryOptIgnored && !dismissBatteryTip && accounts.any { it.carrier == Carrier.MOBILE }) {
            item {
                LiquidGlassCard(cornerRadius = 16.dp, strong = false) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "移动 24h 保活增强建议",
                                color = colors.accentOrange,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = "开启「忽略电池优化」，配合内置 3~4 分钟高频保活心跳可避免熄屏后系统清理守护进程。",
                                color = colors.textSecondary,
                                fontSize = 11.5.sp,
                                lineHeight = 16.sp
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(
                            horizontalAlignment = Alignment.End,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "一键开启",
                                color = Color.White,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(IOS_SYSTEM_BLUE)
                                    .clickable(onClick = onRequestBatteryOptimization)
                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                            Text(
                                text = "稍后",
                                color = colors.textTertiary,
                                fontSize = 11.sp,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { dismissBatteryTip = true }
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }
        }

        if (accounts.size >= 2) {
            item(key = "multi_sim_summary") {
                MultiAccountSummaryCard(
                    accounts = accounts,
                    latestByAccount = latestByAccount,
                    baselineByAccount = baselineByAccount,
                    lastErrorByAccount = lastErrorByAccount,
                    settings = settings,
                    isRefreshingAll = isRefreshingAll,
                    onRefreshAllAccounts = onRefreshAllAccounts
                )
            }
        }

        if (filteredAccounts.isEmpty()) {
            item {
                LiquidGlassCard(strong = true, cornerRadius = 16.dp) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(IOS_SYSTEM_BLUE.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SimCard,
                                contentDescription = null,
                                tint = IOS_SYSTEM_BLUE,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = if (accounts.isEmpty()) "尚未添加监测账号" else "该运营商下暂无账号",
                            color = colors.textPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "支持验证码直连、网页提取 Cookie 或手动导入凭证，点击下方按钮立即添加。",
                            color = colors.textSecondary,
                            fontSize = 13.sp,
                            lineHeight = 18.sp
                        )
                        Spacer(modifier = Modifier.height(18.dp))
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(IOS_SYSTEM_BLUE)
                                .clickable(onClick = onAddAccount),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "添加账号",
                                color = Color.White,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        } else {
            items(filteredAccounts, key = { it.id }) { account ->
                AccountCardItem(
                    account = account,
                    isActive = account.id == activeAccountId,
                    latestSnapshot = latestByAccount[account.id],
                    baselineSnapshot = baselineByAccount[account.id],
                    keepAliveStats = keepAliveStatsByAccount[account.id],
                    lastAccountError = lastErrorByAccount[account.id],
                    settings = settings,
                    onSelect = { onSelectAccount(account.id) },
                    onTest = { onTestAccount(account) },
                    onKeepAlive = { onKeepAliveAccount(account) },
                    onEdit = { onEditAccount(account) },
                    onDelete = { pendingDeleteAccount = account }
                )
            }
        }
    }

    pendingDeleteAccount?.let { target ->
        IosAlertDialog(
            title = "删除账号",
            message = "确定要删除「${target.name.ifBlank { target.carrier.displayName }}」吗？本地保存的 Cookie 与历史基准也将移除。",
            confirmText = "删除",
            onConfirm = {
                pendingDeleteAccount = null
                onDeleteAccount(target)
            },
            dismissText = "取消",
            onDismiss = { pendingDeleteAccount = null },
            isDestructive = true
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccountCardItem(
    account: CarrierAccount,
    isActive: Boolean,
    latestSnapshot: FlowSnapshot?,
    baselineSnapshot: FlowSnapshot?,
    keepAliveStats: AccountKeepAliveStats?,
    lastAccountError: String? = null,
    settings: MonitorSettings = MonitorSettings(),
    onSelect: () -> Unit,
    onTest: () -> Unit,
    onKeepAlive: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val colors = LocalLiquidColors.current
    val accent = carrierColor(account.carrier)
    val healthInfo = remember(account.carrier, account.cookie, account.token, account.extraJson, account.appId) {
        SessionHealthAnalyzer.analyze(account)
    }
    val presentKeys = remember(account.carrier, account.cookie, account.token, account.extraJson, account.appId) {
        KeepAliveCookieInspector.inspectPresentKeys(
            account.carrier,
            account.cookie,
            account.token,
            account.extraJson,
            appId = account.appId
        )
    }

    LiquidGlassCard(
        cornerRadius = 16.dp,
        strong = isActive,
        onClick = onSelect
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Solid 36dp RoundedCornerShape(10dp) carrier badge
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(accent),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = account.carrier.shortName.take(1),
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = RedactedLogFormatter.redact(account.name.ifBlank { account.carrier.displayName }),
                        color = colors.textPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    val displayRefreshMs = maxOf(account.lastRefreshTime, latestSnapshot?.queryTimeMillis ?: 0L)
                    val infoParts = buildList {
                        if (account.phone.isNotBlank()) add(maskPhone(account.phone))
                        add(account.authMode.label)
                        if (displayRefreshMs > 0L) add(formatTimeClock(displayRefreshMs))
                    }
                    Text(
                        text = infoParts.joinToString(" · "),
                        color = colors.textSecondary,
                        fontSize = 12.sp,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val hideStaleSuccessNote = !lastAccountError.isNullOrBlank() &&
                        Regex("成功|已写入|已激活|就绪").containsMatchIn(account.statusNote)
                    if (account.statusNote.isNotBlank() && !hideStaleSuccessNote) {
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = RedactedLogFormatter.redact(account.statusNote),
                            color = colors.textTertiary,
                            fontSize = 11.sp,
                            lineHeight = 14.5.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.height(5.dp))
                    val isAuthError = FlowCalculator.isAuthExpiredErrorMessage(lastAccountError)
                    val chipText = when {
                        isAuthError -> "会话已过期 · 待重登"
                        !lastAccountError.isNullOrBlank() -> "查询异常 · 待检查"
                        else -> healthInfo.badgeText
                    }
                    val chipColor = when {
                        isAuthError -> colors.accentRed
                        !lastAccountError.isNullOrBlank() -> colors.accentOrange
                        healthInfo.isLongLived -> colors.accentGreen
                        else -> colors.accentOrange
                    }
                    AccountMetricChip(
                        text = chipText,
                        fg = chipColor,
                        bg = chipColor.copy(alpha = 0.12f)
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = healthInfo.detailText,
                        color = colors.textTertiary,
                        fontSize = 10.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (presentKeys.isNotEmpty() || (keepAliveStats != null && keepAliveStats.sessionStartMillis > 0L)) {
                        Spacer(modifier = Modifier.height(3.dp))
                        val telemetryText = buildString {
                            if (keepAliveStats != null && keepAliveStats.sessionStartMillis > 0L) {
                                val anchorEnd = maxOf(keepAliveStats.lastSuccessMillis, keepAliveStats.lastHeartbeatMillis)
                                    .takeIf { it > 0L } ?: System.currentTimeMillis()
                                val uptime = KeepAliveCookieInspector.formatUptime((anchorEnd - keepAliveStats.sessionStartMillis).coerceAtLeast(0L))
                                val activityMetric = if (keepAliveStats.bgHeartbeatCount > 0) {
                                    "心跳 ${keepAliveStats.bgHeartbeatCount}次"
                                } else {
                                    "查询 ${keepAliveStats.consecutiveSuccessCount}次"
                                }
                                append("连续在线 $uptime · 续期 ${keepAliveStats.ssoRenewCount}次 · $activityMetric")
                                if (keepAliveStats.lastChannel.isNotBlank()) {
                                    append(" · ${RedactedLogFormatter.redact(keepAliveStats.lastChannel)}")
                                }
                            }
                            if (presentKeys.isNotEmpty()) {
                                if (isNotEmpty()) append("\n")
                                append("凭证要素: ${presentKeys.joinToString(" · ")}")
                            }
                        }
                        Text(
                            text = telemetryText,
                            color = colors.textSecondary,
                            fontSize = 10.5.sp,
                            lineHeight = 14.sp,
                            maxLines = 5,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (!lastAccountError.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(5.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(colors.accentRed.copy(alpha = 0.12f))
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "⚠️ ${RedactedLogFormatter.redact(lastAccountError)}",
                                color = colors.accentRed,
                                fontSize = 11.sp,
                                lineHeight = 14.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "去重登",
                                color = IOS_SYSTEM_BLUE,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable(onClick = onEdit)
                                    .padding(horizontal = 4.dp, vertical = 2.dp)
                            )
                        }
                    }
                    if (latestSnapshot != null) {
                        Spacer(modifier = Modifier.height(5.dp))
                        val jumpMb = remember(
                            baselineSnapshot,
                            latestSnapshot,
                            settings.unlimitedCountAsFree,
                            settings.provinceCountAsFree,
                            settings.includePublicFreeInDelta
                        ) {
                            (
                                FlowCalculator.computeDiff(
                                    baseline = baselineSnapshot,
                                    previous = baselineSnapshot,
                                    current = latestSnapshot,
                                    unlimitedCountAsFree = settings.unlimitedCountAsFree,
                                    provinceCountAsFree = settings.provinceCountAsFree,
                                    includePublicFreeInDelta = settings.includePublicFreeInDelta
                                )?.jumpFromBaselineMb ?: 0.0
                            ).coerceAtLeast(0.0)
                        }
                        val quotaDisplay = remember(latestSnapshot) {
                            FlowCalculator.resolvePrimaryQuotaDisplay(latestSnapshot)
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            AccountMetricChip(
                                text = "${quotaDisplay.label} ${quotaDisplay.valueText}",
                                fg = if (quotaDisplay.isDepleted) colors.accentRed else colors.accentBlue,
                                bg = (if (quotaDisplay.isDepleted) colors.accentRed else colors.accentBlue).copy(alpha = 0.11f)
                            )
                            if (latestSnapshot.balanceText != "-" && latestSnapshot.balanceText.isNotBlank()) {
                                AccountMetricChip(
                                    text = "余额 ${latestSnapshot.balanceText}",
                                    fg = colors.textSecondary,
                                    bg = colors.pillTrack
                                )
                            }
                            AccountMetricChip(
                                text = "跳 ${FlowCalculator.formatCompactMb(jumpMb)}",
                                fg = if (jumpMb <= 0.01) colors.accentGreen else colors.accentOrange,
                                bg = (if (jumpMb <= 0.01) colors.accentGreen else colors.accentOrange).copy(alpha = 0.12f)
                            )
                            val publicPart = if (settings.includePublicFreeInDelta) latestSnapshot.publicFreeUsedMb else 0.0
                            val monthFreeMb = (latestSnapshot.directUsedMb + publicPart).coerceAtLeast(0.0)
                            if (monthFreeMb > 0.01) {
                                AccountMetricChip(
                                    text = "月免 ${FlowCalculator.formatCompactMb(monthFreeMb)}",
                                    fg = colors.accentGreen,
                                    bg = colors.accentGreen.copy(alpha = 0.11f)
                                )
                            }
                        }
                    }
                }

                if (isActive) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "当前使用",
                        tint = IOS_SYSTEM_BLUE,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            HorizontalDivider(
                thickness = 0.5.dp,
                color = colors.dividerColor
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AccountInlineAction(
                    label = "刷新",
                    icon = Icons.Rounded.Refresh,
                    tint = IOS_SYSTEM_BLUE,
                    modifier = Modifier.weight(1f),
                    onClick = onTest
                )
                Box(
                    modifier = Modifier
                        .width(0.5.dp)
                        .height(18.dp)
                        .background(colors.dividerColor)
                )
                AccountInlineAction(
                    label = "保活",
                    icon = Icons.Rounded.Security,
                    tint = colors.accentGreen,
                    modifier = Modifier.weight(1f),
                    onClick = onKeepAlive
                )
                Box(
                    modifier = Modifier
                        .width(0.5.dp)
                        .height(18.dp)
                        .background(colors.dividerColor)
                )
                AccountInlineAction(
                    label = "编辑",
                    icon = Icons.Rounded.Edit,
                    tint = colors.textSecondary,
                    modifier = Modifier.weight(1f),
                    onClick = onEdit
                )
                Box(
                    modifier = Modifier
                        .width(0.5.dp)
                        .height(18.dp)
                        .background(colors.dividerColor)
                )
                AccountInlineAction(
                    label = "删除",
                    icon = Icons.Rounded.DeleteOutline,
                    tint = colors.accentRed,
                    modifier = Modifier.weight(1f),
                    onClick = onDelete
                )
            }
        }
    }
}

@Composable
private fun AccountInlineAction(
    label: String,
    icon: ImageVector,
    tint: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Row(
        modifier = modifier
            .height(40.dp)
            .clickable(onClick = onClick),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(15.dp)
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = label,
            color = tint,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun AccountMetricChip(
    text: String,
    fg: Color,
    bg: Color
) {
    Text(
        text = text,
        color = fg,
        fontSize = 10.5.sp,
        fontWeight = FontWeight.SemiBold,
        style = TextStyle(fontFeatureSettings = "tnum"),
        maxLines = 1,
        softWrap = false,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .padding(horizontal = 6.dp, vertical = 2.dp)
    )
}

@Composable
private fun MultiAccountSummaryCard(
    accounts: List<CarrierAccount>,
    latestByAccount: Map<String, FlowSnapshot>,
    baselineByAccount: Map<String, FlowSnapshot>,
    lastErrorByAccount: Map<String, String> = emptyMap(),
    settings: MonitorSettings = MonitorSettings(),
    isRefreshingAll: Boolean,
    onRefreshAllAccounts: () -> Unit
) {
    val colors = LocalLiquidColors.current
    val clipboard = LocalClipboardManager.current
    var copiedSummary by remember { mutableStateOf(false) }
    LaunchedEffect(copiedSummary) {
        if (copiedSummary) {
            delay(1800L)
            copiedSummary = false
        }
    }
    val longLivedCount = remember(accounts, lastErrorByAccount) {
        accounts.count { SessionHealthAnalyzer.analyze(it).isLongLived && lastErrorByAccount[it.id].isNullOrBlank() }
    }
    val errorCardCount = remember(accounts, lastErrorByAccount) {
        accounts.count { !lastErrorByAccount[it.id].isNullOrBlank() }
    }
    val (totalBalanceLabel, totalRemainLabel, totalJumpMb, totalMonthFreeMb) = remember(
        accounts,
        latestByAccount,
        baselineByAccount,
        settings.unlimitedCountAsFree,
        settings.provinceCountAsFree,
        settings.includePublicFreeInDelta
    ) {
        var balanceSum = 0.0
        var balanceCount = 0
        var jumpSum = 0.0
        var monthFreeSum = 0.0
        val snaps = ArrayList<FlowSnapshot>(accounts.size)

        for (acc in accounts) {
            val snap = latestByAccount[acc.id] ?: continue
            snaps += snap
            FlowCalculator.parseYuanAmount(snap.balanceText)?.let {
                balanceSum += it
                balanceCount++
            }
            val publicFree = if (settings.includePublicFreeInDelta) snap.publicFreeUsedMb else 0.0
            monthFreeSum += (snap.directUsedMb + publicFree).coerceAtLeast(0.0)
            val base = baselineByAccount[acc.id]
            val diff = FlowCalculator.computeDiff(
                baseline = base,
                previous = base,
                current = snap,
                unlimitedCountAsFree = settings.unlimitedCountAsFree,
                provinceCountAsFree = settings.provinceCountAsFree,
                includePublicFreeInDelta = settings.includePublicFreeInDelta
            )
            jumpSum += (diff?.jumpFromBaselineMb ?: 0.0).coerceAtLeast(0.0)
        }

        val balLabel = if (balanceCount > 0) {
            String.format(Locale.US, "%.2f元", balanceSum)
        } else {
            "-"
        }
        val remLabel = FlowCalculator.formatAggregateDomesticRemainText(snaps)
        MultiCardAggregates(balLabel, remLabel, jumpSum, monthFreeSum)
    }

    LiquidGlassCard(cornerRadius = 16.dp, strong = false) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "多卡聚合总览 · ${accounts.size} 张卡",
                        color = colors.textPrimary,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (copiedSummary) "已复制" else "复制",
                            color = if (copiedSummary) colors.accentGreen else IOS_SYSTEM_BLUE,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(
                                    (if (copiedSummary) colors.accentGreen else IOS_SYSTEM_BLUE).copy(alpha = 0.13f)
                                )
                                .clickable {
                                    val text = FlowCalculator.buildMultiAccountShareSummary(
                                        accounts = accounts,
                                        latestByAccount = latestByAccount,
                                        baselineByAccount = baselineByAccount,
                                        unlimitedCountAsFree = settings.unlimitedCountAsFree,
                                        provinceCountAsFree = settings.provinceCountAsFree,
                                        includePublicFreeInDelta = settings.includePublicFreeInDelta
                                    )
                                    clipboard.setText(AnnotatedString(text))
                                    copiedSummary = true
                                }
                                .padding(horizontal = 9.dp, vertical = 6.dp)
                        )
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(IOS_SYSTEM_BLUE.copy(alpha = if (isRefreshingAll) 0.55f else 1f))
                                .clickable(enabled = !isRefreshingAll, onClick = onRefreshAllAccounts)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "全部刷新",
                                tint = Color.White,
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = if (isRefreshingAll) "刷新中…" else "全部刷新",
                                color = Color.White,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
                Text(
                    text = if (errorCardCount > 0) {
                        "长效保活就绪 $longLivedCount/${accounts.size} · ${errorCardCount}张卡待重登"
                    } else {
                        "长效保活就绪 $longLivedCount/${accounts.size}"
                    },
                    color = if (errorCardCount > 0) Color(0xFFFF9500) else colors.textSecondary,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            HorizontalDivider(thickness = 0.5.dp, color = colors.dividerColor)

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AggregateStatCol(
                    label = "总话费",
                    value = totalBalanceLabel,
                    valueColor = colors.textPrimary,
                    modifier = Modifier.weight(1f)
                )
                AggregateStatCol(
                    label = "通用总余",
                    value = totalRemainLabel,
                    valueColor = IOS_SYSTEM_BLUE,
                    modifier = Modifier.weight(1f)
                )
                AggregateStatCol(
                    label = "合计跳点",
                    value = FlowCalculator.formatCompactMb(totalJumpMb),
                    valueColor = if (totalJumpMb > 0.001) Color(0xFFFF3B30) else Color(0xFF34C759),
                    modifier = Modifier.weight(1f)
                )
                AggregateStatCol(
                    label = "合计月免",
                    value = FlowCalculator.formatCompactMb(totalMonthFreeMb),
                    valueColor = colors.textPrimary,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

private data class MultiCardAggregates(
    val balanceLabel: String,
    val remainLabel: String,
    val jumpMb: Double,
    val monthFreeMb: Double
)

@Composable
private fun AggregateStatCol(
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
        Spacer(modifier = Modifier.height(3.dp))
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
