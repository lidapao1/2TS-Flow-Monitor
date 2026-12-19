package com.iosflow.monitor.ui.screens

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPasteGo
import androidx.compose.material.icons.rounded.DataUsage
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SignalCellularOff
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.iosflow.monitor.data.BackupCodec
import com.iosflow.monitor.data.FlowStorage
import com.iosflow.monitor.model.AlertMode
import com.iosflow.monitor.model.MonitorSettings
import com.iosflow.monitor.network.ExitIpResolver
import com.iosflow.monitor.network.NetworkEnvInspector
import com.iosflow.monitor.ui.components.IosAlertDialog
import com.iosflow.monitor.ui.components.IosGroupedSection
import com.iosflow.monitor.ui.components.IosRow
import com.iosflow.monitor.ui.components.IosRowDivider
import com.iosflow.monitor.ui.components.IosSegmentedControl
import com.iosflow.monitor.ui.components.IosSwitch
import com.iosflow.monitor.ui.components.IosTextFieldRow
import com.iosflow.monitor.ui.components.LiquidSubPageGlassHeader
import com.iosflow.monitor.ui.theme.FullScreenSubPageHost
import com.iosflow.monitor.ui.theme.LocalLiquidColors
import com.iosflow.monitor.ui.theme.rememberAdaptiveBottomOrImeInset
import com.iosflow.monitor.ui.theme.rememberAdaptiveTopInset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val SubBlue = Color(0xFF007AFF)
internal val SubGreen = Color(0xFF34C759)
internal val SubIndigo = Color(0xFF5856D6)
internal val SubOrange = Color(0xFFFF9500)
internal val SubRed = Color(0xFFFF3B30)
internal val SubGray = Color(0xFF8E8E93)

@Composable
internal fun SettingsSubPageScaffold(
    title: String,
    tabs: List<String> = emptyList(),
    selectedTab: Int = 0,
    onSelectTab: (Int) -> Unit = {},
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    val topInset = rememberAdaptiveTopInset()
    val bottomInset = rememberAdaptiveBottomOrImeInset()
    val topHeaderHeight = if (tabs.isNotEmpty()) topInset + 96.dp else topInset + 56.dp

    FullScreenSubPageHost(
        onDismiss = onDismiss,
        overlayHeader = {
            LiquidSubPageGlassHeader(
                title = title,
                backText = "返回",
                onBack = onDismiss,
                modifier = Modifier.align(Alignment.TopCenter),
                bottomExtraContent = if (tabs.isNotEmpty()) {
                    {
                        IosSegmentedControl(
                            items = tabs,
                            selectedIndex = selectedTab.coerceIn(0, tabs.lastIndex),
                            onSelect = onSelectTab
                        )
                    }
                } else null
            )
        }
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = topHeaderHeight + 12.dp,
                bottom = bottomInset + 28.dp
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Column(
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    content = content
                )
            }
        }
    }
}

@Composable
fun AdvancedSettingsHubSheet(
    settings: MonitorSettings,
    onUpdateSettings: ((MonitorSettings) -> MonitorSettings) -> Unit,
    onOpenCacheViewer: () -> Unit,
    onClearAllCaches: () -> Unit,
    onShowToast: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalLiquidColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selectedTab by remember { mutableIntStateOf(0) }
    var ipTestStatus by remember { mutableStateOf<String?>(null) }
    var testingIp by remember { mutableStateOf(false) }

    SettingsSubPageScaffold(
        title = "高级设置 (1TS 完整扩展)",
        tabs = remember { listOf("计跳与轮询", "IP与省电", "抓包与缓存") },
        selectedTab = selectedTab,
        onSelectTab = { selectedTab = it },
        onDismiss = onDismiss
    ) {
        when (selectedTab) {
            0 -> {
                IosGroupedSection(
                    title = "高级流量计跳规则",
                    footer = "适配各类不限量神卡、省内流量包与公免混算场景，实时生效于主页与悬浮窗。"
                ) {
                    IosRow(
                        icon = Icons.Rounded.DataUsage,
                        iconTint = SubGreen,
                        title = "不限量套餐计入免流",
                        subtitle = "开启后非公免的不限量包消耗计入「免」，不计入跳点",
                        trailingContent = {
                            IosSwitch(
                                checked = settings.unlimitedCountAsFree,
                                onCheckedChange = { checked ->
                                    onUpdateSettings { it.copy(unlimitedCountAsFree = checked) }
                                }
                            )
                        }
                    )
                    IosRowDivider()
                    IosRow(
                        icon = Icons.Rounded.DataUsage,
                        iconTint = SubBlue,
                        title = "省内流量计入免流",
                        subtitle = "将省内专属流量消耗归入「免」而非通用跳点",
                        trailingContent = {
                            IosSwitch(
                                checked = settings.provinceCountAsFree,
                                onCheckedChange = { checked ->
                                    onUpdateSettings { it.copy(provinceCountAsFree = checked) }
                                }
                            )
                        }
                    )
                    IosRowDivider()
                    IosRow(
                        icon = Icons.Rounded.DataUsage,
                        iconTint = SubIndigo,
                        title = "本免统计包含公免增量",
                        subtitle = "关闭后本免([FU])仅统计定向免流增量（默认含定向+公免）",
                        trailingContent = {
                            IosSwitch(
                                checked = settings.includePublicFreeInDelta,
                                onCheckedChange = { checked ->
                                    onUpdateSettings { it.copy(includePublicFreeInDelta = checked) }
                                }
                            )
                        }
                    )
                }

                IosGroupedSection(
                    title = "话费与积分查询限频",
                    footer = "开启限频后，后台轮询每 30 分钟顺带查一次话费与积分（手动点「刷新」不受限）。"
                ) {
                    IosRow(
                        icon = Icons.Rounded.AutoAwesome,
                        iconTint = SubBlue,
                        title = "监控查询账户话费余额",
                        subtitle = "关闭后可显著减少后台接口请求并更省电",
                        trailingContent = {
                            IosSwitch(
                                checked = settings.queryBalanceEnabled,
                                onCheckedChange = { checked ->
                                    onUpdateSettings { it.copy(queryBalanceEnabled = checked) }
                                }
                            )
                        }
                    )
                    if (settings.queryBalanceEnabled) {
                        IosRowDivider()
                        IosRow(
                            icon = Icons.Rounded.Tune,
                            iconTint = SubGreen,
                            title = "账户余额查询限频",
                            subtitle = "后台轮询每 30 分钟更新一次话费，模板 [yve.curntbalancecust] 可用",
                            trailingContent = {
                                IosSwitch(
                                    checked = settings.balanceQueryLimitEnabled,
                                    onCheckedChange = { checked ->
                                        onUpdateSettings { it.copy(balanceQueryLimitEnabled = checked) }
                                    }
                                )
                            }
                        )
                    }
                    IosRowDivider()
                    IosRow(
                        icon = Icons.Rounded.AutoAwesome,
                        iconTint = SubIndigo,
                        title = "监控查询用户积分",
                        subtitle = "开启后轮询附带查积分（无积分套餐可关闭提速）",
                        trailingContent = {
                            IosSwitch(
                                checked = settings.queryPointsEnabled,
                                onCheckedChange = { checked ->
                                    onUpdateSettings { it.copy(queryPointsEnabled = checked) }
                                }
                            )
                        }
                    )
                    if (settings.queryPointsEnabled) {
                        IosRowDivider()
                        IosRow(
                            icon = Icons.Rounded.Tune,
                            iconTint = SubGreen,
                            title = "积分查询限频",
                            subtitle = "后台每 30 分钟仅查一次积分，降低风控与功耗",
                            trailingContent = {
                                IosSwitch(
                                    checked = settings.pointsQueryLimitEnabled,
                                    onCheckedChange = { checked ->
                                        onUpdateSettings { it.copy(pointsQueryLimitEnabled = checked) }
                                    }
                                )
                            }
                        )
                    }
                }
            }

            1 -> {
                IosGroupedSection(
                    title = "出口 IP 多源查询",
                    footer = "开启后可在悬浮窗/通知模板使用 [ip] 与 [ipCity] 变量，同网络限频仅在网络变化时刷新。"
                ) {
                    IosRow(
                        icon = Icons.Rounded.Public,
                        iconTint = SubBlue,
                        title = "开启出口 IP 查询",
                        subtitle = "查询当前落地出口 IPv4 与 ASN 城市归属地",
                        trailingContent = {
                            IosSwitch(
                                checked = settings.queryIpEnabled,
                                onCheckedChange = { checked ->
                                    onUpdateSettings { it.copy(queryIpEnabled = checked) }
                                }
                            )
                        }
                    )
                    IosRowDivider()
                    IosRow(
                        icon = Icons.Rounded.Public,
                        iconTint = SubGreen,
                        title = "出口 IP 查询限频",
                        subtitle = "仅在切换网络时刷新，避免每次轮询重复请求外部 IP",
                        trailingContent = {
                            IosSwitch(
                                checked = settings.ipQueryLimitOncePerNet,
                                onCheckedChange = { checked ->
                                    onUpdateSettings { it.copy(ipQueryLimitOncePerNet = checked) }
                                }
                            )
                        }
                    )
                    IosRowDivider()
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "IP 查询源 (4 源 JSON 极速容灾)",
                            color = colors.textPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium
                        )
                        val normalizedIpIdx = when (settings.ipSourceIndex) {
                            1 -> 1 // 太平洋
                            2 -> 2 // B站
                            3 -> 3 // IPIP
                            4 -> 2 // 兼容旧版 B站 索引
                            else -> 0
                        }
                        IosSegmentedControl(
                            items = remember { listOf("自动", "太平洋", "B站", "IPIP") },
                            selectedIndex = normalizedIpIdx,
                            onSelect = { idx ->
                                ExitIpResolver.invalidateCache()
                                onUpdateSettings { it.copy(ipSourceIndex = idx) }
                                onShowToast("已切换 IP 查询源")
                            }
                        )
                    }
                    IosRowDivider()
                    IosRow(
                        icon = Icons.Rounded.Public,
                        iconTint = SubIndigo,
                        title = if (testingIp) "正在查询当前出口 IP…" else "立即测试当前出口 IP",
                        subtitle = ipTestStatus ?: "验证当前网络落地 IP、归属地与查询源是否畅通",
                        trailingText = if (testingIp) "查询中" else "实测",
                        showChevron = !testingIp,
                        onClick = {
                            if (testingIp) return@IosRow
                            testingIp = true
                            scope.launch {
                                val t0 = System.currentTimeMillis()
                                val res = withContext(Dispatchers.IO) {
                                    val env = NetworkEnvInspector.inspect(context)
                                    val netSig = "${env.hasCellular}|${env.hasWifi}|${env.hasVpn}"
                                    ExitIpResolver.resolveIfNeeded(
                                        sourceIndex = settings.ipSourceIndex,
                                        netSignature = netSig,
                                        limitOncePerNet = false,
                                        force = true
                                    )
                                }
                                val costMs = System.currentTimeMillis() - t0
                                testingIp = false
                                if (res != null) {
                                    ipTestStatus = "${res.ip} · ${res.ipCity} (${res.sourceLabel}, ${costMs}ms)"
                                    onShowToast("出口 IP: ${res.ip}")
                                } else {
                                    ipTestStatus = "查询失败 (${costMs}ms)，请检查网络或切换查询源"
                                    onShowToast("IP 查询失败，请尝试切换查询源")
                                }
                            }
                        }
                    )
                }

                IosGroupedSection(
                    title = "网络与每日自动重置",
                    footer = "息屏轮询策略已统一整合至「监控 → 显示与交互细节 → 息屏省电策略」。"
                ) {
                    IosRow(
                        icon = Icons.Rounded.WifiOff,
                        iconTint = SubOrange,
                        title = "无网络时自动暂停查询",
                        subtitle = "断网期间跳过轮询，避免清零或误报超时错误",
                        trailingContent = {
                            IosSwitch(
                                checked = settings.networkStateAutoPause,
                                onCheckedChange = { checked ->
                                    onUpdateSettings { it.copy(networkStateAutoPause = checked) }
                                }
                            )
                        }
                    )
                    IosRowDivider()
                    IosRow(
                        icon = Icons.Rounded.Refresh,
                        iconTint = SubIndigo,
                        title = "每日零点自动重置跳值基准",
                        subtitle = "跨天首次刷新自动重建今日跳点基准与余额积分限频状态",
                        trailingContent = {
                            IosSwitch(
                                checked = settings.dailyAutoResetBaseline,
                                onCheckedChange = { checked ->
                                    onUpdateSettings { it.copy(dailyAutoResetBaseline = checked) }
                                }
                            )
                        }
                    )
                }
            }

            else -> {
                IosGroupedSection(
                    title = "抓包与免流代理 TLS 兼容",
                    footer = "仅在 HttpCanary / Reqable 抓包或特殊自签代理环境时开启；日常环境建议保持关闭。"
                ) {
                    IosRow(
                        icon = Icons.Rounded.Security,
                        iconTint = SubOrange,
                        title = "信任任意 TLS/SSL 证书链",
                        subtitle = "抓包调试或自签代理证书下跳过系统证书校验",
                        trailingContent = {
                            IosSwitch(
                                checked = settings.ignoreSslCertEnabled,
                                onCheckedChange = { checked ->
                                    onUpdateSettings { it.copy(ignoreSslCertEnabled = checked) }
                                }
                            )
                        }
                    )
                    IosRowDivider()
                    IosRow(
                        icon = Icons.Rounded.VerifiedUser,
                        iconTint = SubOrange,
                        title = "忽略 TLS 主机名校验",
                        subtitle = "允许通过 IP 直连或 SNI 混淆节点建立 HTTPS 请求",
                        trailingContent = {
                            IosSwitch(
                                checked = settings.ignoreHostnameVerifierEnabled,
                                onCheckedChange = { checked ->
                                    onUpdateSettings { it.copy(ignoreHostnameVerifierEnabled = checked) }
                                }
                            )
                        }
                    )
                }

                IosGroupedSection(title = "本地缓存与诊断日志") {
                    IosRow(
                        icon = Icons.Rounded.BugReport,
                        iconTint = SubBlue,
                        title = "打开本地缓存与错误日志中心",
                        subtitle = "查看流量快照、请求流水与接口报错（支持一键脱敏复制）",
                        showChevron = true,
                        onClick = onOpenCacheViewer
                    )
                    IosRowDivider()
                    IosRow(
                        icon = Icons.Rounded.DataUsage,
                        iconTint = SubGreen,
                        title = "缓存计算后流量摘要",
                        trailingContent = {
                            IosSwitch(
                                checked = settings.cacheFlowSummaryEnabled,
                                onCheckedChange = { checked ->
                                    onUpdateSettings { it.copy(cacheFlowSummaryEnabled = checked) }
                                }
                            )
                        }
                    )
                    IosRowDivider()
                    IosRow(
                        icon = Icons.Rounded.DataUsage,
                        iconTint = SubIndigo,
                        title = "缓存原始套餐报文摘要",
                        trailingContent = {
                            IosSwitch(
                                checked = settings.cachePackageRawEnabled,
                                onCheckedChange = { checked ->
                                    onUpdateSettings { it.copy(cachePackageRawEnabled = checked) }
                                }
                            )
                        }
                    )
                    IosRowDivider()
                    IosRow(
                        icon = Icons.Rounded.BugReport,
                        iconTint = SubBlue,
                        title = "记录成功请求日志",
                        subtitle = "保留最近 30 条成功请求流水",
                        trailingContent = {
                            IosSwitch(
                                checked = settings.cacheRequestLogEnabled,
                                onCheckedChange = { checked ->
                                    onUpdateSettings { it.copy(cacheRequestLogEnabled = checked) }
                                }
                            )
                        }
                    )
                    IosRowDivider()
                    IosRow(
                        icon = Icons.Rounded.WarningAmber,
                        iconTint = SubOrange,
                        title = "记录异常与错误日志",
                        subtitle = "保留最近 30 条接口报错记录",
                        trailingContent = {
                            IosSwitch(
                                checked = settings.cacheErrorLogEnabled,
                                onCheckedChange = { checked ->
                                    onUpdateSettings { it.copy(cacheErrorLogEnabled = checked) }
                                }
                            )
                        }
                    )
                    IosRowDivider()
                    IosRow(
                        icon = Icons.Rounded.DeleteOutline,
                        iconTint = SubRed,
                        title = "一键清除全部缓存日志",
                        showChevron = true,
                        onClick = onClearAllCaches
                    )
                }
            }
        }
    }
}

@Composable
fun AlertAndNotificationSheet(
    settings: MonitorSettings,
    isRootAvailable: Boolean?,
    canUseFullScreenIntent: Boolean = true,
    onRequestFullScreenIntentPermission: (() -> Unit)? = null,
    onUpdateSettings: ((MonitorSettings) -> MonitorSettings) -> Unit,
    onTestRoot: () -> Unit,
    onTestAlertPreview: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalLiquidColors.current
    var selectedTab by remember { mutableIntStateOf(0) }
    var thresholdText by remember { mutableStateOf(formatMonitorDecimalSetting(settings.alertThresholdMb)) }
    var stepText by remember { mutableStateOf(formatMonitorDecimalSetting(settings.alertThresholdStepMb)) }
    var lowQuotaText by remember { mutableStateOf(formatMonitorDecimalSetting(settings.lowQuotaAlertMb)) }
    var dailyLimitText by remember { mutableStateOf(formatMonitorDecimalSetting(settings.dailyUsageLimitMb)) }

    LaunchedEffect(settings.alertThresholdMb) {
        val parsed = if (thresholdText.isEmpty()) 0.0 else thresholdText.toDoubleOrNull()
        if (parsed != settings.alertThresholdMb) {
            thresholdText = formatMonitorDecimalSetting(settings.alertThresholdMb)
        }
    }
    LaunchedEffect(settings.alertThresholdStepMb) {
        val parsed = if (stepText.isEmpty()) 0.0 else stepText.toDoubleOrNull()
        if (parsed != settings.alertThresholdStepMb) {
            stepText = formatMonitorDecimalSetting(settings.alertThresholdStepMb)
        }
    }
    LaunchedEffect(settings.lowQuotaAlertMb) {
        val parsed = if (lowQuotaText.isEmpty()) 0.0 else lowQuotaText.toDoubleOrNull()
        if (parsed != settings.lowQuotaAlertMb) {
            lowQuotaText = formatMonitorDecimalSetting(settings.lowQuotaAlertMb)
        }
    }
    LaunchedEffect(settings.dailyUsageLimitMb) {
        val parsed = if (dailyLimitText.isEmpty()) 0.0 else dailyLimitText.toDoubleOrNull()
        if (parsed != settings.dailyUsageLimitMb) {
            dailyLimitText = formatMonitorDecimalSetting(settings.dailyUsageLimitMb)
        }
    }

    SettingsSubPageScaffold(
        title = "弹窗告警与通知栏",
        tabs = remember { listOf("跳点告警与弹窗", "常驻通知栏") },
        selectedTab = selectedTab,
        onSelectTab = { selectedTab = it },
        onDismiss = onDismiss
    ) {
        if (selectedTab == 0) {
            IosGroupedSection(
                title = "跳点阈值与递增",
                footer = "达到阈值时自动提醒；设置递增步长后，每次达标自动把下一档阈值抬高对应 MB。"
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("告警阈值 (MB, 0=关闭)", color = colors.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0.0 to "关闭", 10.0 to "10M", 50.0 to "50M", 100.0 to "100M").forEach { (value, label) ->
                            val selected = settings.alertThresholdMb == value
                            Text(
                                text = label,
                                color = if (selected) Color.White else SubBlue,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) SubBlue else SubBlue.copy(alpha = 0.12f))
                                    .clickable {
                                        thresholdText = if (value == 0.0) "0" else value.toInt().toString()
                                        onUpdateSettings { it.copy(alertThresholdMb = value) }
                                    }
                                    .padding(vertical = 7.dp),
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
                IosRowDivider()
                IosTextFieldRow(
                    label = "自定义阈值",
                    value = thresholdText,
                    onValueChange = { raw ->
                        val filtered = raw.filter { it.isDigit() || it == '.' }.take(7)
                        thresholdText = filtered
                        val parsed = if (filtered.isEmpty()) 0.0 else filtered.toDoubleOrNull()
                        if (parsed != null) onUpdateSettings { it.copy(alertThresholdMb = parsed.coerceAtLeast(0.0)) }
                    },
                    placeholder = "0 表示关闭",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    trailing = { Text("MB", color = colors.textSecondary, fontSize = 14.sp) }
                )
                IosRowDivider()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("阈值自动递增步长 (0=不递增)", color = colors.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0.0 to "关闭", 10.0 to "+10M", 50.0 to "+50M", 100.0 to "+100M").forEach { (valMb, lbl) ->
                            val sel = settings.alertThresholdStepMb == valMb
                            Text(
                                text = lbl,
                                color = if (sel) Color.White else SubBlue,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (sel) SubBlue else SubBlue.copy(alpha = 0.12f))
                                    .clickable {
                                        stepText = if (valMb == 0.0) "0" else valMb.toInt().toString()
                                        onUpdateSettings { it.copy(alertThresholdStepMb = valMb) }
                                    }
                                    .padding(vertical = 7.dp),
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
                IosRowDivider()
                IosTextFieldRow(
                    label = "自定义步长",
                    value = stepText,
                    onValueChange = { raw ->
                        val filtered = raw.filter { it.isDigit() || it == '.' }.take(7)
                        stepText = filtered
                        val parsed = if (filtered.isEmpty()) 0.0 else filtered.toDoubleOrNull()
                        if (parsed != null) onUpdateSettings { it.copy(alertThresholdStepMb = parsed.coerceAtLeast(0.0)) }
                    },
                    placeholder = "0 表示固定单次阈值",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    trailing = { Text("MB", color = colors.textSecondary, fontSize = 14.sp) }
                )
            }

            IosGroupedSection(title = "提醒方式与自定义弹窗文案") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("提醒方式", color = colors.textSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    IosSegmentedControl(
                        items = AlertMode.entries.map { it.label },
                        selectedIndex = AlertMode.entries.indexOf(settings.alertMode).coerceAtLeast(0),
                        onSelect = { idx ->
                            onUpdateSettings { it.copy(alertMode = AlertMode.entries[idx]) }
                        }
                    )
                }
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.WarningAmber,
                    iconTint = SubRed,
                    title = "超阈值弹出全屏告警弹窗",
                    trailingContent = {
                        IosSwitch(
                            checked = settings.alertPopupDialogEnabled,
                            onCheckedChange = { checked -> onUpdateSettings { it.copy(alertPopupDialogEnabled = checked) } }
                        )
                    }
                )
                if (settings.alertPopupDialogEnabled && !canUseFullScreenIntent && onRequestFullScreenIntentPermission != null) {
                    IosRowDivider()
                    IosRow(
                        icon = Icons.Rounded.NotificationsActive,
                        iconTint = SubOrange,
                        title = "授权锁屏全屏弹窗权限",
                        subtitle = "Android 14+ 需开启全屏通知权限，才能在锁屏时自动亮屏弹出告警",
                        trailingText = "去开启",
                        showChevron = true,
                        onClick = onRequestFullScreenIntentPermission
                    )
                }
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.NotificationsActive,
                    iconTint = SubBlue,
                    title = "超阈值发送状态栏通知",
                    trailingContent = {
                        IosSwitch(
                            checked = settings.alertNotificationEnabled,
                            onCheckedChange = { checked -> onUpdateSettings { it.copy(alertNotificationEnabled = checked) } }
                        )
                    }
                )
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.NotificationsActive,
                    iconTint = SubOrange,
                    title = "仅提醒一次",
                    subtitle = "每次重置基准后只告警一次，开启每日重置次日恢复",
                    trailingContent = {
                        IosSwitch(
                            checked = settings.alertOnceOnly,
                            onCheckedChange = { checked -> onUpdateSettings { it.copy(alertOnceOnly = checked) } }
                        )
                    }
                )
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.NotificationsActive,
                    iconTint = SubIndigo,
                    title = "分开通知发送告警",
                    subtitle = "多次告警生成独立通知条目而不覆盖上一条提醒",
                    trailingContent = {
                        IosSwitch(
                            checked = settings.alertSeparateNotifications,
                            onCheckedChange = { checked -> onUpdateSettings { it.copy(alertSeparateNotifications = checked) } }
                        )
                    }
                )
                IosRowDivider()
                IosTextFieldRow(
                    label = "弹窗标题模板",
                    value = settings.customAlertTitleTemplate,
                    onValueChange = { raw -> onUpdateSettings { it.copy(customAlertTitleTemplate = raw.take(80)) } },
                    placeholder = "如：⚠️ [carrier] 跳点已达 [TD]",
                    singleLine = true
                )
                IosRowDivider()
                IosTextFieldRow(
                    label = "弹窗副标模板",
                    value = settings.customAlertSubtitleTemplate,
                    onValueChange = { raw -> onUpdateSettings { it.copy(customAlertSubtitleTemplate = raw.take(120)) } },
                    placeholder = "支持 [carrier]/[TD]/[TS]/[FU]/[env]/[ip] 变量",
                    singleLine = true
                )
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.WarningAmber,
                    iconTint = SubOrange,
                    title = "预览当前告警弹窗效果",
                    subtitle = "按上方自定义标题/副标题立即弹出测试弹窗",
                    showChevron = true,
                    onClick = onTestAlertPreview
                )
            }

            IosGroupedSection(title = "防翻车预警与 Root 自动断网") {
                IosRow(
                    icon = Icons.Rounded.Security,
                    iconTint = SubIndigo,
                    title = "VPN 掉线防翻车提醒",
                    subtitle = "蜂窝数据下检测到代理断开时立即弹出高优通知",
                    trailingContent = {
                        IosSwitch(
                            checked = settings.vpnDropAlertEnabled,
                            onCheckedChange = { checked -> onUpdateSettings { it.copy(vpnDropAlertEnabled = checked) } }
                        )
                    }
                )
                IosRowDivider()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("通用余量不足预警 (MB, 0=关闭)", color = colors.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0.0 to "关闭", 100.0 to "100M", 300.0 to "300M", 1024.0 to "1G").forEach { (value, label) ->
                            val selected = settings.lowQuotaAlertMb == value
                            Text(
                                text = label,
                                color = if (selected) Color.White else SubBlue,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) SubBlue else SubBlue.copy(alpha = 0.12f))
                                    .clickable {
                                        lowQuotaText = if (value == 0.0) "0" else value.toInt().toString()
                                        onUpdateSettings { it.copy(lowQuotaAlertMb = value) }
                                    }
                                    .padding(vertical = 7.dp),
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
                IosRowDivider()
                IosTextFieldRow(
                    label = "余量预警",
                    value = lowQuotaText,
                    onValueChange = { raw ->
                        val filtered = raw.filter { it.isDigit() || it == '.' }.take(7)
                        lowQuotaText = filtered
                        val parsed = if (filtered.isEmpty()) 0.0 else filtered.toDoubleOrNull()
                        if (parsed != null) onUpdateSettings { it.copy(lowQuotaAlertMb = parsed.coerceAtLeast(0.0)) }
                    },
                    placeholder = "0 表示关闭",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    trailing = { Text("MB", color = colors.textSecondary, fontSize = 14.sp) }
                )
                IosRowDivider()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("每日通用流量红线预警 (MB, 0=关闭)", color = colors.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0.0 to "关闭", 500.0 to "500M", 1024.0 to "1G", 3072.0 to "3G").forEach { (value, label) ->
                            val selected = settings.dailyUsageLimitMb == value
                            Text(
                                text = label,
                                color = if (selected) Color.White else SubBlue,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) SubBlue else SubBlue.copy(alpha = 0.12f))
                                    .clickable {
                                        dailyLimitText = if (value == 0.0) "0" else value.toInt().toString()
                                        onUpdateSettings { it.copy(dailyUsageLimitMb = value) }
                                    }
                                    .padding(vertical = 7.dp),
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
                IosRowDivider()
                IosTextFieldRow(
                    label = "日预算上限",
                    value = dailyLimitText,
                    onValueChange = { raw ->
                        val filtered = raw.filter { it.isDigit() || it == '.' }.take(7)
                        dailyLimitText = filtered
                        val parsed = if (filtered.isEmpty()) 0.0 else filtered.toDoubleOrNull()
                        if (parsed != null) onUpdateSettings { it.copy(dailyUsageLimitMb = parsed.coerceAtLeast(0.0)) }
                    },
                    placeholder = "0 表示关闭",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    trailing = { Text("MB", color = colors.textSecondary, fontSize = 14.sp) }
                )
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.SignalCellularOff,
                    iconTint = SubRed,
                    title = "超阈值自动断网 (需Root)",
                    subtitle = "跳值触发阈值时自动关闭蜂窝数据防止超额扣费",
                    trailingContent = {
                        IosSwitch(
                            checked = settings.rootAutoDisableData,
                            onCheckedChange = { checked -> onUpdateSettings { it.copy(rootAutoDisableData = checked) } }
                        )
                    }
                )
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.Security,
                    iconTint = when (isRootAvailable) {
                        true -> SubGreen
                        false -> SubRed
                        null -> SubGray
                    },
                    title = "检测 Root 权限",
                    trailingText = when (isRootAvailable) {
                        true -> "可用"
                        false -> "不可用"
                        null -> "未检测"
                    },
                    showChevron = true,
                    onClick = onTestRoot
                )
            }
        } else {
            IosGroupedSection(
                title = "状态栏与通知中心仪表盘",
                footer = "四宫格流量仪表盘支持全部 4 个快捷按钮，且自动适配系统深浅色模式；开启「自定义通知栏流量文案」后将切换为纯文本模板。"
            ) {
                IosRow(
                    icon = Icons.Rounded.NotificationsActive,
                    iconTint = SubGreen,
                    title = "通知中心四宫格流量仪表盘",
                    subtitle = "展开通知中心直接展示余量/跳点/免流/网速四宫格卡片",
                    trailingContent = {
                        IosSwitch(
                            checked = settings.richNotificationCardEnabled && !settings.customNotificationEnabled,
                            onCheckedChange = { checked ->
                                onUpdateSettings {
                                    if (checked) {
                                        it.copy(richNotificationCardEnabled = true, customNotificationEnabled = false)
                                    } else {
                                        it.copy(richNotificationCardEnabled = false)
                                    }
                                }
                            }
                        )
                    }
                )
                IosRowDivider()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("状态栏实时图标数值", color = colors.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    IosSegmentedControl(
                        items = listOf("网速", "跳点", "余量", "免流", "图标"),
                        selectedIndex = settings.statusBarIconMode.coerceIn(0, 4),
                        onSelect = { idx ->
                            onUpdateSettings { it.copy(statusBarIconMode = idx) }
                        }
                    )
                }
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.NotificationsActive,
                    iconTint = SubBlue,
                    title = "自定义通知栏流量文案",
                    subtitle = "使用 [TS]/[TD]/[FU]/[sum]/[free]/[time]/[ip] 等变量模板",
                    trailingContent = {
                        IosSwitch(
                            checked = settings.customNotificationEnabled,
                            onCheckedChange = { checked -> onUpdateSettings { it.copy(customNotificationEnabled = checked) } }
                        )
                    }
                )
                AnimatedVisibility(visible = settings.customNotificationEnabled) {
                    Column {
                        IosRowDivider()
                        IosTextFieldRow(
                            label = "通知标题",
                            value = settings.notificationTitleTemplate,
                            onValueChange = { raw -> onUpdateSettings { it.copy(notificationTitleTemplate = raw.take(120)) } },
                            placeholder = "[carrier] · 剩:[TS] · 跳:[TD] · 免:[FU]",
                            singleLine = true
                        )
                        IosRowDivider()
                        IosTextFieldRow(
                            label = "通知正文",
                            value = settings.notificationBodyTemplate,
                            onValueChange = { raw -> onUpdateSettings { it.copy(notificationBodyTemplate = raw.take(160)) } },
                            placeholder = "月用:[sum] 月免:[free] · 更新:[time] #[number]",
                            singleLine = true
                        )
                    }
                }
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.NotificationsActive,
                    iconTint = SubGreen,
                    title = "通知高优先级置顶",
                    subtitle = "提高服务常驻通知显示顺位（静音无震动）",
                    trailingContent = {
                        IosSwitch(
                            checked = settings.notificationHighPriority,
                            onCheckedChange = { checked -> onUpdateSettings { it.copy(notificationHighPriority = checked) } }
                        )
                    }
                )
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.Refresh,
                    iconTint = SubBlue,
                    title = "通知栏按钮：立即刷新",
                    trailingContent = {
                        IosSwitch(
                            checked = settings.notificationShowRefreshBtn,
                            onCheckedChange = { checked -> onUpdateSettings { it.copy(notificationShowRefreshBtn = checked) } }
                        )
                    }
                )
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.Refresh,
                    iconTint = SubOrange,
                    title = "通知栏按钮：重置跳值",
                    trailingContent = {
                        IosSwitch(
                            checked = settings.notificationShowResetBtn,
                            onCheckedChange = { checked -> onUpdateSettings { it.copy(notificationShowResetBtn = checked) } }
                        )
                    }
                )
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.Tune,
                    iconTint = SubIndigo,
                    title = "通知栏按钮：显隐悬浮窗",
                    trailingContent = {
                        IosSwitch(
                            checked = settings.notificationShowWindowBtn,
                            onCheckedChange = { checked -> onUpdateSettings { it.copy(notificationShowWindowBtn = checked) } }
                        )
                    }
                )
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.DeleteOutline,
                    iconTint = SubRed,
                    title = "通知栏按钮：停止监控",
                    trailingContent = {
                        IosSwitch(
                            checked = settings.notificationShowStopBtn,
                            onCheckedChange = { checked -> onUpdateSettings { it.copy(notificationShowStopBtn = checked) } }
                        )
                    }
                )
            }
        }
    }
}

@Composable
fun BackupRestoreSheet(
    onExportBackupClipboard: () -> String,
    onExportMaskedBackupClipboard: () -> String,
    onImportBackupText: (String) -> Result<Int>,
    onExportBackupFile: () -> Unit,
    onImportBackupFile: () -> Unit,
    onShowToast: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    var pendingRestorePayload by remember { mutableStateOf<String?>(null) }

    SettingsSubPageScaffold(
        title = "数据备份与迁移",
        onDismiss = onDismiss
    ) {
        IosGroupedSection(
            title = "剪贴板口令备份",
            footer = "可将三网账号配置与自定义悬浮窗/高级参数导出为加密口令或本地 .json 文件，支持换机无损还原。"
        ) {
            IosRow(
                icon = Icons.Rounded.ContentCopy,
                iconTint = SubBlue,
                title = "导出完整备份到剪贴板",
                subtitle = "复制含账号凭证的 2TS_BACKUP_V2 口令",
                showChevron = true,
                onClick = {
                    val payload = onExportBackupClipboard()
                    if (payload.isNotBlank()) {
                        clipboard.setText(AnnotatedString(payload))
                        onShowToast("已复制完整备份（含登录凭证），请妥善保管")
                    }
                }
            )
            IosRowDivider()
            IosRow(
                icon = Icons.Rounded.ContentCopy,
                iconTint = SubIndigo,
                title = "导出脱敏配置 (不含Cookie)",
                subtitle = "仅分享悬浮窗模板、阈值与高级设置，自动抹除账号密钥",
                showChevron = true,
                onClick = {
                    val payload = onExportMaskedBackupClipboard()
                    if (payload.isNotBlank()) {
                        clipboard.setText(AnnotatedString(payload))
                        onShowToast("已复制脱敏配置口令（已隐藏所有密钥）")
                    }
                }
            )
            IosRowDivider()
            IosRow(
                icon = Icons.Rounded.ContentPasteGo,
                iconTint = SubGreen,
                title = "从剪贴板恢复备份",
                subtitle = "识别剪贴板中的口令或 JSON 并合并导入",
                showChevron = true,
                onClick = {
                    val clip = clipboard.getText()?.text?.trim().orEmpty()
                    if (clip.isBlank()) {
                        onShowToast("剪贴板为空，请先复制备份内容")
                    } else if (BackupCodec.buildRestorePreviewMessage(clip) == null) {
                        onShowToast("剪贴板未识别到有效的 2TS 备份口令或 JSON")
                    } else {
                        pendingRestorePayload = clip
                    }
                }
            )
        }

        IosGroupedSection(title = "本地 .json 备份文件") {
            IosRow(
                icon = Icons.Rounded.SaveAlt,
                iconTint = SubIndigo,
                title = "导出备份文件 (.json)",
                subtitle = "保存完整配置文件到手机存储",
                showChevron = true,
                onClick = onExportBackupFile
            )
            IosRowDivider()
            IosRow(
                icon = Icons.Rounded.FolderOpen,
                iconTint = SubOrange,
                title = "从备份文件导入 (.json)",
                subtitle = "从本地 .json 备份文件还原账号与设置",
                showChevron = true,
                onClick = onImportBackupFile
            )
        }
    }

    pendingRestorePayload?.let { payload ->
        val previewMsg = remember(payload) {
            BackupCodec.buildRestorePreviewMessage(payload) ?: "确认从剪贴板内容恢复账号与监控配置吗？"
        }
        IosAlertDialog(
            title = "恢复账号与设置",
            message = previewMsg,
            confirmText = "立即恢复",
            onConfirm = {
                pendingRestorePayload = null
                onImportBackupText(payload)
            },
            dismissText = "取消",
            onDismiss = { pendingRestorePayload = null }
        )
    }
}
