package com.iosflow.monitor.ui.screens

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPasteGo
import androidx.compose.material.icons.rounded.DataUsage
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Pets
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SignalCellularOff
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.iosflow.monitor.data.BackupCodec
import com.iosflow.monitor.data.FlowStorage
import com.iosflow.monitor.model.AlertMode
import com.iosflow.monitor.model.MonitorSettings
import com.iosflow.monitor.model.ThemePreference
import com.iosflow.monitor.network.ExitIpResolver
import com.iosflow.monitor.network.NetworkEnvInspector
import com.iosflow.monitor.ui.components.IosAlertDialog
import com.iosflow.monitor.ui.theme.ThemeBitmapLoader
import com.iosflow.monitor.ui.theme.ThemePackCatalog
import java.io.File
import com.iosflow.monitor.ui.components.IosGroupedSection
import com.iosflow.monitor.ui.components.IosRow
import com.iosflow.monitor.ui.components.IosRowDivider
import com.iosflow.monitor.ui.components.IosSegmentedControl
import com.iosflow.monitor.ui.components.IosSwitch
import com.iosflow.monitor.ui.components.IosTextFieldRow
import com.iosflow.monitor.ui.theme.LiquidBackground
import com.iosflow.monitor.ui.theme.ConfigureEdgeToEdgeDialogWindow
import com.iosflow.monitor.ui.theme.LocalLiquidColors
import com.iosflow.monitor.ui.theme.rememberAdaptiveBottomOrImeInset
import com.iosflow.monitor.ui.theme.rememberAdaptiveTopInset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val SubBlue = Color(0xFF007AFF)
private val SubGreen = Color(0xFF34C759)
private val SubIndigo = Color(0xFF5856D6)
private val SubOrange = Color(0xFFFF9500)
private val SubRed = Color(0xFFFF3B30)
private val SubGray = Color(0xFF8E8E93)

@Composable
private fun SettingsSubPageScaffold(
    title: String,
    tabs: List<String> = emptyList(),
    selectedTab: Int = 0,
    onSelectTab: (Int) -> Unit = {},
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = LocalLiquidColors.current
    val barBg = colors.glassSurfaceStrong

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        ConfigureEdgeToEdgeDialogWindow(allowImeResize = true)
        val topInset = rememberAdaptiveTopInset()
        val bottomInset = rememberAdaptiveBottomOrImeInset()

        LiquidBackground(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier.fillMaxSize()
            ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(barBg)
                    .padding(top = topInset)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .padding(horizontal = 16.dp)
                ) {
                    Text(
                        text = "返回",
                        color = SubBlue,
                        fontSize = 16.sp,
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onDismiss)
                            .padding(vertical = 6.dp, horizontal = 4.dp)
                    )
                    Text(
                        text = title,
                        color = colors.textPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.align(Alignment.Center)
                    )
                }
                if (tabs.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 10.dp)
                    ) {
                        IosSegmentedControl(
                            items = tabs,
                            selectedIndex = selectedTab.coerceIn(0, tabs.lastIndex),
                            onSelect = onSelectTab
                        )
                    }
                }
                HorizontalDivider(thickness = 0.5.dp, color = colors.dividerColor)
            }

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 14.dp,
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
    }
}

@Composable
fun AdvancedSettingsHubSheet(
    settings: MonitorSettings,
    onUpdateSettings: ((MonitorSettings) -> MonitorSettings) -> Unit,
    onRunManualSignIn: () -> Unit,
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
                        title = "本免([FU])统计包含公免增量",
                        subtitle = "关闭后仅统计定向免流增量（默认含定向 + 公免）",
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
                    title = "话费/积分限频与每日签到",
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
                    IosRowDivider()
                    IosRow(
                        icon = Icons.Rounded.Refresh,
                        iconTint = SubOrange,
                        title = "联通每日自动签到",
                        subtitle = "每日首次刷新联通账号时自动执行一次手厅签到",
                        trailingContent = {
                            IosSwitch(
                                checked = settings.autoDailySignEnabled,
                                onCheckedChange = { checked ->
                                    onUpdateSettings { it.copy(autoDailySignEnabled = checked) }
                                }
                            )
                        }
                    )
                    IosRowDivider()
                    IosRow(
                        icon = Icons.Rounded.AutoAwesome,
                        iconTint = SubGreen,
                        title = "立即执行一次联通签到",
                        subtitle = "直接调用联通官方 daySign 接口并弹出今日结果",
                        showChevron = true,
                        onClick = onRunManualSignIn
                    )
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
                        title = "IP 查询限频 (切换网络时刷新)",
                        subtitle = "避免每次轮询流量都重复请求外部 IP 接口",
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
                            text = "IP 查询源 (5 源自动容灾)",
                            color = colors.textPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium
                        )
                        IosSegmentedControl(
                            items = remember { listOf("自动", "IP138", "太平洋", "IPIP", "B站") },
                            selectedIndex = settings.ipSourceIndex.coerceIn(0, 4),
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

                IosGroupedSection(title = "省电与每日重置") {
                    IosRow(
                        icon = Icons.Rounded.BatterySaver,
                        iconTint = SubGreen,
                        title = "息屏隐藏悬浮窗并暂停轮询",
                        subtitle = "锁屏期间不消耗后台流量与电量，亮屏后立即恢复并刷新",
                        trailingContent = {
                            IosSwitch(
                                checked = settings.energySavingHideWhenScreenOff,
                                onCheckedChange = { checked ->
                                    onUpdateSettings { it.copy(energySavingHideWhenScreenOff = checked) }
                                }
                            )
                        }
                    )
                    IosRowDivider()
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
                        subtitle = "跨天首次刷新自动重建今日跳点基准、限频与签到状态",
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
                        title = "记录成功请求日志 (最多30条)",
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
                        title = "记录异常与错误日志 (最多30条)",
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
                title = "常驻通知栏文案与按钮",
                footer = "通知栏最多显示 3 个快捷动作按钮；开启「高优先级置顶」使用独立静音渠道，不会每次刷新响铃震动。"
            ) {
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppearanceSettingsSheet(
    settings: MonitorSettings,
    hasCustomWallpaper: Boolean,
    onUpdateSettings: ((MonitorSettings) -> MonitorSettings) -> Unit,
    onPickWallpaper: () -> Unit,
    onClearWallpaper: () -> Unit,
    onImportImageUrl: (String) -> Unit = {},
    onDeleteGalleryImage: (String) -> Unit = {},
    onPickRandomGalleryImage: () -> Unit = {},
    onPickCustomSticker: () -> Unit = {},
    onClearCustomSticker: () -> Unit = {},
    onShowToast: (String) -> Unit = {},
    onDismiss: () -> Unit
) {
    val colors = LocalLiquidColors.current
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val storage = remember(context) { FlowStorage.getInstance(context) }
    val bgRevision by storage.themeBgRevision.collectAsStateWithLifecycle()

    var selectedTab by remember { mutableIntStateOf(0) }
    var galleryFiles by remember { mutableStateOf(storage.listGalleryImages()) }
    var themeThumbnails by remember { mutableStateOf<Map<String, ImageBitmap>>(emptyMap()) }
    var galleryThumbnails by remember { mutableStateOf<Map<String, ImageBitmap>>(emptyMap()) }
    var showUrlImportDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val loaded = withContext(Dispatchers.Default) {
            ThemePackCatalog.packs.mapNotNull { pack ->
                val asset = pack.assetPath ?: return@mapNotNull null
                val bmp = ThemeBitmapLoader.loadAssetThumbnail(context, asset, 260)?.asImageBitmap()
                    ?: return@mapNotNull null
                pack.id to bmp
            }.toMap()
        }
        themeThumbnails = loaded
    }

    LaunchedEffect(bgRevision) {
        val files = withContext(Dispatchers.IO) { storage.listGalleryImages() }
        val thumbs = withContext(Dispatchers.Default) {
            files.mapNotNull { file ->
                ThemeBitmapLoader.loadFileThumbnail(file, 260)?.asImageBitmap()?.let { file.name to it }
            }.toMap()
        }
        galleryFiles = files
        galleryThumbnails = thumbs
    }

    val themeLabels = remember { listOf("跟随系统", "浅色", "深色") }
    val activePack = remember(settings.themePackId) { ThemePackCatalog.findById(settings.themePackId) }

    SettingsSubPageScaffold(
        title = "主题皮肤与自定义图库",
        tabs = remember { listOf("主题与自定义图库", "毛玻璃、字号与账期") },
        selectedTab = selectedTab,
        onSelectTab = { selectedTab = it },
        onDismiss = onDismiss
    ) {
        if (selectedTab == 0) {
            // Card 1: 精选主题皮肤 (经典 / 奶龙 / 奶娃 / 二次元樱花 / 二次元星穹)
            IosGroupedSection(
                title = "精选主题皮肤",
                footer = "点击主题卡立即应用对应主题色、内置萌系/二次元插画壁纸、通透毛玻璃卡片与萌宠挂件。"
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    val chunkedPacks = remember { ThemePackCatalog.packs.chunked(2) }
                    chunkedPacks.forEach { rowPacks ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            rowPacks.forEach { pack ->
                                val isSelected = settings.themePackId == pack.id
                                val thumb = themeThumbnails[pack.id]
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(
                                            if (isSelected) pack.accentColor.copy(alpha = 0.12f)
                                            else colors.pillTrack
                                        )
                                        .border(
                                            width = if (isSelected) 1.8.dp else 0.6.dp,
                                            color = if (isSelected) pack.accentColor else colors.dividerColor,
                                            shape = RoundedCornerShape(14.dp)
                                        )
                                        .clickable {
                                            onUpdateSettings { cur ->
                                                if (pack.id == "classic" || pack.assetPath == null) {
                                                    cur.copy(
                                                        themePackId = "classic",
                                                        customAppBgEnabled = false,
                                                        activeBgSource = "",
                                                        appCardAlphaPermille = pack.recommendedCardAlphaPermille,
                                                        mascotStickerEnabled = false
                                                    )
                                                } else {
                                                    cur.copy(
                                                        themePackId = pack.id,
                                                        customAppBgEnabled = true,
                                                        activeBgSource = "asset:${pack.assetPath}",
                                                        customAppBgBlurDp = 0,
                                                        customAppBgAlphaPermille = pack.recommendedLightBgAlphaPermille,
                                                        customAppBgNightAlphaPermille = pack.recommendedDarkBgAlphaPermille,
                                                        appCardAlphaPermille = pack.recommendedCardAlphaPermille,
                                                        mascotStickerEnabled = true
                                                    )
                                                }
                                            }
                                            onShowToast("已切换主题：${pack.emoji} ${pack.name}")
                                        }
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(88.dp)
                                            .background(
                                                Brush.linearGradient(
                                                    colors = listOf(
                                                        pack.accentColor.copy(alpha = 0.78f),
                                                        pack.lightAmbientBlob2.copy(alpha = 0.90f)
                                                    )
                                                )
                                            )
                                    ) {
                                        if (thumb != null) {
                                            Image(
                                                bitmap = thumb,
                                                contentDescription = pack.name,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize()
                                            )
                                        }
                                        if (isSelected) {
                                            Box(
                                                modifier = Modifier
                                                    .align(Alignment.TopEnd)
                                                    .padding(6.dp)
                                                    .size(22.dp)
                                                    .clip(CircleShape)
                                                    .background(pack.accentColor),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Check,
                                                    contentDescription = null,
                                                    tint = Color.White,
                                                    modifier = Modifier.size(14.dp)
                                                )
                                            }
                                        }
                                    }
                                    Column(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text(
                                            text = "${pack.emoji} ${pack.name}",
                                            color = colors.textPrimary,
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = pack.subtitle,
                                            color = colors.textSecondary,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                            if (rowPacks.size == 1) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "仅换配色(留自选图)",
                            color = activePack.accentColor,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(activePack.accentColor.copy(alpha = 0.14f))
                                .clickable {
                                    val idx = ThemePackCatalog.packs.indexOfFirst { it.id == settings.themePackId }
                                    val next = ThemePackCatalog.packs[(idx + 1) % ThemePackCatalog.packs.size]
                                    onUpdateSettings { it.copy(themePackId = next.id) }
                                    onShowToast("已切换主题配色为：${next.emoji} ${next.name}（保留当前图片）")
                                }
                                .padding(horizontal = 11.dp, vertical = 6.dp)
                        )
                        Text(
                            text = "同步配色与底图到悬浮窗",
                            color = SubBlue,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(SubBlue.copy(alpha = 0.12f))
                                .clickable {
                                    onUpdateSettings { cur ->
                                        cur.copy(
                                            customOverlayTextEnabled = true,
                                            overlayBgColorHex = activePack.overlayBgHex,
                                            overlayTextColorHex = activePack.overlayTextColorHex,
                                            overlayBgImageEnabled = true
                                        )
                                    }
                                    onShowToast("已将「${activePack.name}」配色与底图同步到桌面悬浮窗")
                                }
                                .padding(horizontal = 11.dp, vertical = 6.dp)
                        )
                    }

                    if (settings.themePackId == "classic") {
                        val accentSwatches = remember {
                            listOf(
                                Color(0xFFEC6D8E),
                                Color(0xFF007AFF),
                                Color(0xFF0D9488),
                                Color(0xFF6366F1),
                                Color(0xFFE58A00),
                                Color(0xFFEC5B8C),
                                Color(0xFFC048E8),
                                Color(0xFF5B5CE6)
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "经典顶栏色调",
                                color = colors.textSecondary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                accentSwatches.forEachIndexed { idx, swatchColor ->
                                    val selected = settings.accentPreset == idx
                                    Box(
                                        modifier = Modifier
                                            .size(24.dp)
                                            .clip(CircleShape)
                                            .background(swatchColor)
                                            .then(
                                                if (selected) Modifier.border(2.dp, colors.textPrimary, CircleShape)
                                                else Modifier
                                            )
                                            .clickable {
                                                onUpdateSettings { it.copy(accentPreset = idx) }
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (selected) {
                                            Icon(
                                                imageVector = Icons.Rounded.Check,
                                                contentDescription = null,
                                                tint = Color.White,
                                                modifier = Modifier.size(14.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Card 2: 我的图片库 (自己往里面放图片)
            IosGroupedSection(
                title = "我的图片库 (自己塞图片)",
                footer = "支持从手机相册多选或粘贴网络图片链接，图片经压缩存放在本机私有图库中；点击缩略图即可设为当前壁纸与悬浮窗底图。"
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    val tiles: List<File?> = remember(galleryFiles) { listOf(null) + galleryFiles }
                    tiles.chunked(3).forEach { rowTiles ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            rowTiles.forEach { fileOrNull ->
                                if (fileOrNull == null) {
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .aspectRatio(0.85f)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(SubBlue.copy(alpha = 0.10f))
                                            .border(1.dp, SubBlue.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                                            .clickable(onClick = onPickWallpaper),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                            modifier = Modifier.padding(6.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.AddPhotoAlternate,
                                                contentDescription = "相册塞图",
                                                tint = SubBlue,
                                                modifier = Modifier.size(26.dp)
                                            )
                                            Text(
                                                text = "相册塞图",
                                                color = SubBlue,
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                            Text(
                                                text = "可多选",
                                                color = colors.textSecondary,
                                                fontSize = 10.sp
                                            )
                                        }
                                    }
                                } else {
                                    val isCurrent = settings.activeBgSource == "gallery:${fileOrNull.name}"
                                    val thumbBmp = galleryThumbnails[fileOrNull.name]
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .aspectRatio(0.85f)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(colors.pillTrack)
                                            .border(
                                                width = if (isCurrent) 2.dp else 0.6.dp,
                                                color = if (isCurrent) SubBlue else colors.dividerColor,
                                                shape = RoundedCornerShape(12.dp)
                                            )
                                            .clickable {
                                                onUpdateSettings {
                                                    it.copy(
                                                        customAppBgEnabled = true,
                                                        activeBgSource = "gallery:${fileOrNull.name}",
                                                        appCardAlphaPermille = it.appCardAlphaPermille.coerceAtMost(880)
                                                    )
                                                }
                                                onShowToast("已应用图片：${fileOrNull.name}")
                                            }
                                    ) {
                                        if (thumbBmp != null) {
                                            Image(
                                                bitmap = thumbBmp,
                                                contentDescription = fileOrNull.name,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize()
                                            )
                                        }
                                        if (isCurrent) {
                                            Box(
                                                modifier = Modifier
                                                    .align(Alignment.BottomStart)
                                                    .padding(6.dp)
                                                    .size(20.dp)
                                                    .clip(CircleShape)
                                                    .background(SubBlue),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Check,
                                                    contentDescription = null,
                                                    tint = Color.White,
                                                    modifier = Modifier.size(13.dp)
                                                )
                                            }
                                        }
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .padding(5.dp)
                                                .size(20.dp)
                                                .clip(CircleShape)
                                                .background(Color(0x99000000))
                                                .clickable { onDeleteGalleryImage(fileOrNull.name) },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Close,
                                                contentDescription = "删除图片",
                                                tint = Color.White,
                                                modifier = Modifier.size(12.dp)
                                            )
                                        }
                                    }
                                }
                            }
                            repeat(3 - rowTiles.size) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.PhotoLibrary,
                    iconTint = SubIndigo,
                    title = "从相册批量添加图片",
                    subtitle = "最多保存 24 张至本机图库，零存储权限弹窗",
                    showChevron = true,
                    onClick = onPickWallpaper
                )
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.Link,
                    iconTint = SubBlue,
                    title = "粘贴图片链接 (URL) 导入",
                    subtitle = "直接输入或粘贴网络二次元/萌图直链存入我的图库",
                    showChevron = true,
                    onClick = { showUrlImportDialog = true }
                )
                if (galleryFiles.isNotEmpty()) {
                    IosRowDivider()
                    IosRow(
                        icon = Icons.Rounded.Casino,
                        iconTint = SubOrange,
                        title = "🎲 随机换一张图库图片",
                        subtitle = "当前图库共收藏 ${galleryFiles.size} 张图片",
                        trailingText = "换一张",
                        showChevron = true,
                        onClick = onPickRandomGalleryImage
                    )
                    IosRowDivider()
                    IosRow(
                        icon = Icons.Rounded.AutoAwesome,
                        iconTint = SubGreen,
                        title = "每次打开应用随机切换图库图片",
                        subtitle = "冷启动主页时自动抽选一张图库壁纸",
                        trailingContent = {
                            IosSwitch(
                                checked = settings.randomGalleryBgOnLaunch,
                                onCheckedChange = { checked ->
                                    onUpdateSettings { it.copy(randomGalleryBgOnLaunch = checked) }
                                }
                            )
                        }
                    )
                }
                if (hasCustomWallpaper) {
                    IosRowDivider()
                    IosRow(
                        icon = Icons.Rounded.DeleteOutline,
                        iconTint = SubRed,
                        title = "关闭并清除旧版单张壁纸缓存",
                        showChevron = true,
                        onClick = onClearWallpaper
                    )
                }
            }

            // Card 3: 图片放到哪里 (主界面 / 悬浮窗 / 萌宠挂件)
            IosGroupedSection(
                title = "图片放到哪里 (主界面 / 悬浮窗 / 萌宠挂件)",
                footer = "可将同一张萌图/二次元角色同时用作 App 背景、桌面悬浮窗底图与左上角可爱小挂件。"
            ) {
                IosRow(
                    icon = Icons.Rounded.Wallpaper,
                    iconTint = SubBlue,
                    title = "主界面全局背景壁纸",
                    subtitle = if (settings.customAppBgEnabled) "已开启 · 在全部页面底层毛玻璃呈现" else "已关闭 · 使用纯色液态玻璃底色",
                    trailingContent = {
                        IosSwitch(
                            checked = settings.customAppBgEnabled,
                            onCheckedChange = { checked ->
                                if (checked && settings.activeBgSource.isBlank() &&
                                    activePack.assetPath == null && galleryFiles.isEmpty() && !hasCustomWallpaper
                                ) {
                                    onPickWallpaper()
                                } else {
                                    onUpdateSettings { it.copy(customAppBgEnabled = checked) }
                                }
                            }
                        )
                    }
                )
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.PictureInPictureAlt,
                    iconTint = SubIndigo,
                    title = "悬浮窗同步显示主题/自定义底图",
                    subtitle = "在桌面悬浮窗玻璃背后透出当前壁纸图案",
                    trailingContent = {
                        IosSwitch(
                            checked = settings.overlayBgImageEnabled,
                            onCheckedChange = { checked ->
                                onUpdateSettings { it.copy(overlayBgImageEnabled = checked) }
                            }
                        )
                    }
                )
                AnimatedVisibility(visible = settings.overlayBgImageEnabled) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("悬浮窗底图浓度", color = colors.textPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                        val overlayImgAlphaOpts = remember {
                            listOf(220 to "22% 淡雅", 380 to "38% 适中", 540 to "54% 清晰", 700 to "70% 浓郁")
                        }
                        val selIdx = overlayImgAlphaOpts.indexOfFirst { it.first == settings.overlayBgImageAlphaPermille }
                            .takeIf { it >= 0 } ?: 1
                        IosSegmentedControl(
                            items = overlayImgAlphaOpts.map { it.second },
                            selectedIndex = selIdx,
                            onSelect = { idx ->
                                val v = overlayImgAlphaOpts.getOrElse(idx) { 380 to "38% 适中" }.first
                                onUpdateSettings { it.copy(overlayBgImageAlphaPermille = v) }
                            }
                        )
                    }
                }
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.Pets,
                    iconTint = SubOrange,
                    title = "顶栏与悬浮窗显示萌宠小挂件",
                    subtitle = if (settings.customStickerUsed) {
                        "当前显示：自定义头像/贴纸"
                    } else {
                        "在首页顶栏与桌面悬浮窗左侧展示萌宠/角色头像徽章"
                    },
                    trailingContent = {
                        IosSwitch(
                            checked = settings.mascotStickerEnabled,
                            onCheckedChange = { checked ->
                                onUpdateSettings { it.copy(mascotStickerEnabled = checked) }
                            }
                        )
                    }
                )
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.PhotoLibrary,
                    iconTint = SubGreen,
                    title = "导入自定义透明贴纸/头像 (PNG/JPG)",
                    subtitle = "挑一张奶龙/奶娃/Q版透明底 PNG 或头像图片作为挂件",
                    showChevron = true,
                    onClick = onPickCustomSticker
                )
                if (settings.customStickerUsed) {
                    IosRowDivider()
                    IosRow(
                        icon = Icons.Rounded.DeleteOutline,
                        iconTint = SubRed,
                        title = "恢复主题默认挂件",
                        subtitle = "清除自定义贴纸，切回当前主题或壁纸裁剪头像",
                        showChevron = true,
                        onClick = onClearCustomSticker
                    )
                }
            }
        } else {
            // Tab 1: 毛玻璃、字号与账期
            IosGroupedSection(title = "明暗模式与毛玻璃参数") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("主题明暗模式", color = colors.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    IosSegmentedControl(
                        items = themeLabels,
                        selectedIndex = ThemePreference.entries.indexOf(settings.themePreference).coerceAtLeast(0),
                        onSelect = { index -> onUpdateSettings { it.copy(themePreference = ThemePreference.entries[index]) } }
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text("壁纸高斯模糊强度", color = colors.textPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                    val blurOpts = remember { listOf(0 to "清晰0", 6 to "轻柔6", 12 to "磨砂12", 20 to "深度20") }
                    val blurIdx = blurOpts.indexOfFirst { it.first == settings.customAppBgBlurDp }.takeIf { it >= 0 } ?: 0
                    IosSegmentedControl(
                        items = blurOpts.map { it.second },
                        selectedIndex = blurIdx,
                        onSelect = { idx ->
                            val v = blurOpts.getOrElse(idx) { 0 to "清晰0" }.first
                            onUpdateSettings { it.copy(customAppBgBlurDp = v) }
                        }
                    )
                    Text("壁纸透明度 (浅色模式)", color = colors.textPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                    val bgAlphaOpts = remember { listOf(200 to "20%", 360 to "36%", 500 to "50%", 750 to "75%") }
                    val bgAlphaIdx = bgAlphaOpts.indexOfFirst { it.first == settings.customAppBgAlphaPermille }.takeIf { it >= 0 } ?: 1
                    IosSegmentedControl(
                        items = bgAlphaOpts.map { it.second },
                        selectedIndex = bgAlphaIdx,
                        onSelect = { idx ->
                            val v = bgAlphaOpts.getOrElse(idx) { 360 to "36%" }.first
                            onUpdateSettings { it.copy(customAppBgAlphaPermille = v) }
                        }
                    )
                    Text("夜间模式壁纸透明度", color = colors.textPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                    val nightOpts = remember { listOf(150 to "15%", 280 to "28%", 420 to "42%", 650 to "65%") }
                    val nightIdx = nightOpts.indexOfFirst { it.first == settings.customAppBgNightAlphaPermille }.takeIf { it >= 0 } ?: 1
                    IosSegmentedControl(
                        items = nightOpts.map { it.second },
                        selectedIndex = nightIdx,
                        onSelect = { idx ->
                            val v = nightOpts.getOrElse(idx) { 280 to "28%" }.first
                            onUpdateSettings { it.copy(customAppBgNightAlphaPermille = v) }
                        }
                    )
                    Text("卡片毛玻璃透光度", color = colors.textPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                    val cardAlphaOpts = remember { listOf(350 to "35%", 550 to "55%", 750 to "75%", 880 to "88%", 1000 to "不透明") }
                    val cardIdx = cardAlphaOpts.indexOfFirst { it.first == settings.appCardAlphaPermille }.takeIf { it >= 0 } ?: 2
                    IosSegmentedControl(
                        items = cardAlphaOpts.map { it.second },
                        selectedIndex = cardIdx,
                        onSelect = { idx ->
                            val next = cardAlphaOpts.getOrElse(idx) { 1000 to "不透明" }.first
                            onUpdateSettings { it.copy(appCardAlphaPermille = next) }
                        }
                    )
                }
            }

            IosGroupedSection(title = "视图缩放、账期与返回保护") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val densOptions = remember { listOf(880 to "超小88%", 940 to "小号94%", 1000 to "标准", 1060 to "舒展106%") }
                    val densIdx = densOptions.indexOfFirst { it.first == settings.appDensityScalePermille }.takeIf { it >= 0 } ?: 2
                    Text("应用视图大小 (DPI 紧凑度)", color = colors.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    IosSegmentedControl(
                        items = densOptions.map { it.second },
                        selectedIndex = densIdx,
                        onSelect = { idx ->
                            val next = densOptions.getOrElse(idx) { 1000 to "标准" }.first
                            onUpdateSettings { it.copy(appDensityScalePermille = next) }
                        }
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    val scaleOptions = remember { listOf(850 to "85%", 920 to "92%", 1000 to "默认", 1120 to "112%", 1220 to "122%") }
                    val selIdx = scaleOptions.indexOfFirst { it.first == settings.appFontScalePermille }.takeIf { it >= 0 } ?: 2
                    Text("应用文字缩放", color = colors.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    IosSegmentedControl(
                        items = scaleOptions.map { it.second },
                        selectedIndex = selIdx,
                        onSelect = { idx ->
                            val next = scaleOptions.getOrElse(idx) { 1000 to "默认" }.first
                            onUpdateSettings { it.copy(appFontScalePermille = next) }
                        }
                    )
                }
                IosRowDivider()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    val cyclePresets = remember { listOf(1, 5, 10, 15, 20, 25, 30) }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("账期月结日", color = colors.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("−" to -1, null to 0, "+" to 1).forEach { (sym, delta) ->
                                if (sym == null) {
                                    Text("每月 ${settings.billingCycleDay} 号", color = colors.textPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                                } else {
                                    Text(
                                        text = sym,
                                        color = SubBlue,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(colors.pillTrack)
                                            .clickable {
                                                onUpdateSettings { cur ->
                                                    val raw = cur.billingCycleDay + delta
                                                    cur.copy(billingCycleDay = if (raw < 1) 31 else if (raw > 31) 1 else raw)
                                                }
                                            }
                                            .padding(horizontal = 11.dp, vertical = 3.dp)
                                    )
                                }
                            }
                        }
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        cyclePresets.forEach { day ->
                            val selected = settings.billingCycleDay == day
                            Text(
                                text = "${day}号",
                                color = if (selected) Color.White else colors.textSecondary,
                                fontSize = 12.5.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(if (selected) SubBlue else colors.pillTrack)
                                    .clickable { onUpdateSettings { it.copy(billingCycleDay = day) } }
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.TextFields,
                    iconTint = SubBlue,
                    title = "主页双击返回键退出确认",
                    subtitle = "防止误触返回直接离开监控界面",
                    trailingContent = {
                        IosSwitch(
                            checked = settings.exitConfirmEnabled,
                            onCheckedChange = { checked -> onUpdateSettings { it.copy(exitConfirmEnabled = checked) } }
                        )
                    }
                )
            }
        }
    }

    if (showUrlImportDialog) {
        UrlImageImportDialog(
            onPasteClipboard = { clipboard.getText()?.text?.trim().orEmpty() },
            onImport = { url ->
                showUrlImportDialog = false
                onImportImageUrl(url)
            },
            onDismiss = { showUrlImportDialog = false }
        )
    }
}

@Composable
private fun UrlImageImportDialog(
    onPasteClipboard: () -> String,
    onImport: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalLiquidColors.current
    val shape = RoundedCornerShape(16.dp)
    val borderColor = if (colors.isDark) Color(0x22FFFFFF) else Color(0x0F000000)
    var draft by remember { mutableStateOf("") }
    val valid = draft.trim().let {
        it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .width(326.dp)
                .clip(shape)
                .background(colors.glassSurfaceStrong, shape)
                .border(0.5.dp, borderColor, shape)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "粘贴图片链接导入图库",
                    color = colors.textPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "支持 JPG / PNG / WebP 网络图片直链，自动压缩保存至本机图库（上限 10MB）。",
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.pillTrack)
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    if (draft.isEmpty()) {
                        Text(
                            text = "https://example.com/wallpaper.jpg",
                            color = colors.textTertiary,
                            fontSize = 13.sp,
                            maxLines = 2
                        )
                    }
                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        modifier = Modifier.fillMaxWidth(),
                        textStyle = TextStyle(
                            color = colors.textPrimary,
                            fontSize = 13.sp,
                            fontFamily = FontFamily.Monospace
                        ),
                        cursorBrush = SolidColor(SubBlue)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "粘贴",
                        color = SubBlue,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable {
                                val clip = onPasteClipboard()
                                if (clip.isNotBlank()) draft = clip
                            }
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                    if (draft.isNotEmpty()) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "清空",
                            color = SubRed,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { draft = "" }
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }
            HorizontalDivider(thickness = 0.5.dp, color = colors.dividerColor)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center
                ) {
                    Text("取消", color = colors.textSecondary, fontSize = 16.sp)
                }
                VerticalDivider(
                    modifier = Modifier.fillMaxHeight(),
                    thickness = 0.5.dp,
                    color = colors.dividerColor
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable(enabled = valid) { onImport(draft.trim()) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "导入",
                        color = if (valid) SubBlue else colors.textTertiary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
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
