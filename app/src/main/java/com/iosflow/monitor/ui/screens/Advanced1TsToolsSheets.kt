package com.iosflow.monitor.ui.screens

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import com.iosflow.monitor.data.BackupCodec
import com.iosflow.monitor.data.FlowCalculator
import com.iosflow.monitor.model.CachedLogEntry
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.model.CustomServiceLink
import com.iosflow.monitor.model.FlowDiff
import com.iosflow.monitor.model.FlowSnapshot
import com.iosflow.monitor.model.MonitorSettings
import com.iosflow.monitor.network.CarrierServiceCatalog
import com.iosflow.monitor.network.CarrierServiceCatalog.NativeToolAction
import com.iosflow.monitor.network.RedactedLogFormatter
import com.iosflow.monitor.network.UnicomClient
import com.iosflow.monitor.ui.components.IosGroupedSection
import com.iosflow.monitor.ui.components.IosRow
import com.iosflow.monitor.ui.components.IosRowDivider
import com.iosflow.monitor.ui.components.IosSegmentedControl
import com.iosflow.monitor.ui.components.LiquidGlassCard
import com.iosflow.monitor.ui.components.LiquidRealGlassBox
import com.iosflow.monitor.ui.components.LiquidSubPageGlassHeader
import com.iosflow.monitor.ui.theme.FullScreenSubPageHost
import com.iosflow.monitor.ui.theme.LocalLiquidColors
import com.iosflow.monitor.ui.theme.rememberAdaptiveBottomOrImeInset
import com.iosflow.monitor.ui.theme.rememberAdaptiveTopInset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val ToolBlue = Color(0xFF007AFF)
private val ToolGreen = Color(0xFF34C759)
private val ToolOrange = Color(0xFFFF9500)
private val ToolRed = Color(0xFFFF3B30)
private val ToolIndigo = Color(0xFF5856D6)

@Composable
fun CacheLogViewerSheet(
    settings: MonitorSettings,
    latestSnapshot: FlowSnapshot?,
    flowDiff: FlowDiff?,
    diagnosticLog: String = "",
    requestLogs: List<CachedLogEntry>,
    errorLogs: List<CachedLogEntry>,
    onClearCaches: () -> Unit,
    onShowToast: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalLiquidColors.current
    val clipboard = LocalClipboardManager.current
    var tabIdx by remember { mutableIntStateOf(0) } // 0=流量快照 1=请求日志 2=错误日志

    val timeFmt = remember { SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()) }
    val topInset = rememberAdaptiveTopInset()
    val bottomInset = rememberAdaptiveBottomOrImeInset()

    FullScreenSubPageHost(
        onDismiss = onDismiss,
        overlayHeader = {
            LiquidSubPageGlassHeader(
                title = "本地缓存与诊断中心",
                backText = "关闭",
                onBack = onDismiss,
                modifier = Modifier.align(Alignment.TopCenter),
                trailingContent = {
                    LiquidRealGlassBox(
                        shape = CircleShape,
                        blurRadius = 18.dp,
                        tintColor = if (colors.isDark) Color.White.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.56f),
                        modifier = Modifier.clickable {
                            onClearCaches()
                            onShowToast("已清空请求日志与错误缓存")
                        }
                    ) {
                        Text(
                            text = "清空",
                            color = ToolRed,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                },
                bottomExtraContent = {
                    IosSegmentedControl(
                        items = listOf(
                            "流量快照",
                            "请求日志(${requestLogs.size})",
                            "错误日志(${errorLogs.size})"
                        ),
                        selectedIndex = tabIdx,
                        onSelect = { tabIdx = it }
                    )
                }
            )
        }
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = topInset + 106.dp,
                bottom = bottomInset + 24.dp
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            when (tabIdx) {
                    0 -> {
                        item {
                            IosGroupedSection(
                                title = "当前计算快照",
                                footer = "开启「缓存原始套餐报文摘要」后，这里还会展示运营商响应字段汇总。"
                            ) {
                                if (!settings.cacheFlowSummaryEnabled) {
                                    Text(
                                        text = "你已关闭「缓存计算后流量摘要」，如需在此查看快照请先打开开关。",
                                        color = colors.textSecondary,
                                        fontSize = 13.sp,
                                        modifier = Modifier.padding(16.dp)
                                    )
                                } else if (latestSnapshot == null) {
                                    Text(
                                        text = "暂无已缓存的流量快照，请先刷新一次账号。",
                                        color = colors.textSecondary,
                                        fontSize = 13.sp,
                                        modifier = Modifier.padding(16.dp)
                                    )
                                } else {
                                    val snapText = buildString {
                                        appendLine("套餐: ${RedactedLogFormatter.redact(latestSnapshot.packageName)} (${latestSnapshot.carrier.displayName})")
                                        appendLine("查询时间: ${timeFmt.format(Date(latestSnapshot.queryTimeMillis))}")
                                        appendLine("总已用: ${FlowCalculator.formatCompactMb(latestSnapshot.totalUsedMb)} · 通用已用: ${FlowCalculator.formatCompactMb(latestSnapshot.domesticUsedMb)} · 通余: ${FlowCalculator.formatCompactMb(latestSnapshot.domesticRemainMb)}")
                                        appendLine("定向已用: ${FlowCalculator.formatCompactMb(latestSnapshot.directUsedMb)} · 公免已用: ${FlowCalculator.formatCompactMb(latestSnapshot.publicFreeUsedMb)}")
                                        flowDiff?.let { d ->
                                            appendLine("当前跳点: ${FlowCalculator.formatCompactMb(d.jumpFromBaselineMb)} · 本次免流: ${FlowCalculator.formatCompactMb(d.directDeltaFromBaselineMb + d.publicFreeDeltaFromBaselineMb)}")
                                        }
                                        appendLine("余额: ${latestSnapshot.balanceText} · 语音: ${latestSnapshot.voiceText} · 积分: ${latestSnapshot.pointsText}")
                                        appendLine("子包明细(${latestSnapshot.items.size}项):")
                                        latestSnapshot.items.take(15).forEach { it ->
                                            appendLine("  - [${it.category.label}] ${it.title}: 用 ${FlowCalculator.formatCompactMb(it.usedMb)} / 剩 ${if (it.isUnlimited) "不限量" else FlowCalculator.formatCompactMb(it.remainMb)}")
                                        }
                                        if (settings.cachePackageRawEnabled && latestSnapshot.rawSummary.isNotBlank()) {
                                            appendLine("\n原始摘要:\n${RedactedLogFormatter.redact(latestSnapshot.rawSummary)}")
                                        }
                                    }.trim()
                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.End
                                        ) {
                                            Text(
                                                text = "脱敏复制快照",
                                                color = ToolBlue,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier
                                                    .clip(CircleShape)
                                                    .background(ToolBlue.copy(alpha = 0.12f))
                                                    .clickable {
                                                        clipboard.setText(AnnotatedString(snapText))
                                                        onShowToast("已脱敏复制流量快照")
                                                    }
                                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                                            )
                                        }
                                        Text(
                                            text = snapText,
                                            color = colors.textPrimary,
                                            fontSize = 12.sp,
                                            lineHeight = 18.sp,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    }
                                }
                            }
                            if (diagnosticLog.isNotBlank()) {
                                Spacer(modifier = Modifier.height(12.dp))
                                IosGroupedSection(title = "最近原始接口诊断摘要") {
                                    val redactedDiag = remember(diagnosticLog) {
                                        RedactedLogFormatter.redact(diagnosticLog)
                                    }
                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.End
                                        ) {
                                            Text(
                                                text = "脱敏复制诊断",
                                                color = ToolBlue,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier
                                                    .clip(CircleShape)
                                                    .background(ToolBlue.copy(alpha = 0.12f))
                                                    .clickable {
                                                        clipboard.setText(AnnotatedString(redactedDiag))
                                                        onShowToast("已脱敏复制接口诊断日志")
                                                    }
                                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(colors.pillTrack)
                                                .horizontalScroll(rememberScrollState())
                                                .padding(10.dp)
                                        ) {
                                            Text(
                                                text = redactedDiag,
                                                color = colors.textSecondary,
                                                fontSize = 11.5.sp,
                                                lineHeight = 17.sp,
                                                fontFamily = FontFamily.Monospace
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    1 -> {
                        if (requestLogs.isEmpty()) {
                            item {
                                IosGroupedSection(title = "请求日志") {
                                    Text(
                                        text = if (settings.cacheRequestLogEnabled) {
                                            "暂无请求记录，执行刷新后将自动留存（最多 30 条）。"
                                        } else {
                                            "请求日志开关已关闭。"
                                        },
                                        color = colors.textSecondary,
                                        fontSize = 13.sp,
                                        modifier = Modifier.padding(16.dp)
                                    )
                                }
                            }
                        } else {
                            itemsIndexed(requestLogs, key = { idx, it -> "req_${idx}_${it.timestampMillis}" }) { _, entry ->
                                CacheEntryCard(
                                    entry = entry,
                                    timeFmt = timeFmt,
                                    onCopy = {
                                        val txt = "${timeFmt.format(Date(entry.timestampMillis))} [${entry.carrierName}] ${RedactedLogFormatter.redact(entry.accountLabel)}\n${RedactedLogFormatter.redact(entry.summary)}\n${RedactedLogFormatter.redact(entry.detail)}"
                                        clipboard.setText(AnnotatedString(txt.trim()))
                                        onShowToast("已脱敏复制该条请求日志")
                                    }
                                )
                            }
                        }
                    }

                    else -> {
                        if (errorLogs.isEmpty()) {
                            item {
                                IosGroupedSection(title = "错误日志") {
                                    Text(
                                        text = if (settings.cacheErrorLogEnabled) {
                                            "暂无错误日志，一切运行正常。"
                                        } else {
                                            "错误日志开关已关闭。"
                                        },
                                        color = colors.textSecondary,
                                        fontSize = 13.sp,
                                        modifier = Modifier.padding(16.dp)
                                    )
                                }
                            }
                        } else {
                            itemsIndexed(errorLogs, key = { idx, it -> "err_${idx}_${it.timestampMillis}" }) { _, entry ->
                                CacheEntryCard(
                                    entry = entry,
                                    timeFmt = timeFmt,
                                    onCopy = {
                                        val txt = "${timeFmt.format(Date(entry.timestampMillis))} [${entry.carrierName}] ${RedactedLogFormatter.redact(entry.accountLabel)}\n${RedactedLogFormatter.redact(entry.summary)}\n${RedactedLogFormatter.redact(entry.detail)}"
                                        clipboard.setText(AnnotatedString(txt.trim()))
                                        onShowToast("已脱敏复制该条错误日志")
                                    }
                                )
                            }
                        }
                    }
                }
            }
    }
}

@Composable
private fun CacheEntryCard(
    entry: CachedLogEntry,
    timeFmt: SimpleDateFormat,
    onCopy: () -> Unit
) {
    val colors = LocalLiquidColors.current
    val badgeColor = if (entry.isError) ToolRed else ToolGreen

    LiquidGlassCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 14.dp,
        strong = false
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = entry.carrierName,
                        color = badgeColor,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(badgeColor.copy(alpha = 0.14f))
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                    Text(
                        text = RedactedLogFormatter.redact(entry.accountLabel),
                        color = colors.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = timeFmt.format(Date(entry.timestampMillis)),
                    color = colors.textTertiary,
                    fontSize = 11.sp
                )
            }
            Text(
                text = RedactedLogFormatter.redact(entry.summary),
                color = if (entry.isError) ToolRed else colors.textPrimary,
                fontSize = 13.sp,
                lineHeight = 18.sp
            )
            if (entry.detail.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.pillTrack)
                        .horizontalScroll(rememberScrollState())
                        .padding(8.dp)
                ) {
                    Text(
                        text = RedactedLogFormatter.redact(entry.detail),
                        color = colors.textSecondary,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(ToolBlue.copy(alpha = 0.12f))
                        .clickable(onClick = onCopy)
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, tint = ToolBlue, modifier = Modifier.size(12.dp))
                    Text("脱敏复制", color = ToolBlue, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

private data class OpenedWebEntry(
    val title: String,
    val url: String,
    val carrier: Carrier?
)

@Composable
fun CarrierServicePortalSheet(
    settings: MonitorSettings,
    accounts: List<CarrierAccount>,
    activeCarrier: Carrier,
    activeAccountId: String? = null,
    onUpdateSettings: ((MonitorSettings) -> MonitorSettings) -> Unit,
    onCredentialsRefreshed: (accountId: String, cookie: String, rotatedToken: String?) -> Unit = { _, _, _ -> },
    onShowToast: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalLiquidColors.current
    val initialTab = remember(activeCarrier) {
        when (activeCarrier) {
            Carrier.UNICOM -> 0
            Carrier.MOBILE -> 1
            Carrier.TELECOM -> 2
        }
    }
    var selectedTab by remember { mutableIntStateOf(initialTab) }
    var activeWebEntry by remember { mutableStateOf<OpenedWebEntry?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }
    var orderedProductsTarget by remember { mutableStateOf<CarrierAccount?>(null) }

    val customLinks = remember(settings.customServiceLinksJson) {
        BackupCodec.parseCustomServiceLinks(settings.customServiceLinksJson)
    }

    fun resolveCarrierAccount(target: Carrier): CarrierAccount? {
        return accounts.firstOrNull { it.id == activeAccountId && it.carrier == target }
            ?: accounts.firstOrNull { it.carrier == target && it.cookie.isNotBlank() }
            ?: accounts.firstOrNull { it.carrier == target }
    }

    val topInset = rememberAdaptiveTopInset()
    val bottomInset = rememberAdaptiveBottomOrImeInset()

    FullScreenSubPageHost(
        onDismiss = onDismiss,
        overlayHeader = {
            LiquidSubPageGlassHeader(
                title = "运营商营业厅百宝箱",
                backText = "关闭",
                onBack = onDismiss,
                modifier = Modifier.align(Alignment.TopCenter),
                trailingContent = {
                    LiquidRealGlassBox(
                        shape = CircleShape,
                        blurRadius = 18.dp,
                        tintColor = if (colors.isDark) Color.White.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.56f),
                        modifier = Modifier.clickable { showAddDialog = true }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null, tint = ToolBlue, modifier = Modifier.size(14.dp))
                            Text("添加", color = ToolBlue, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                },
                bottomExtraContent = {
                    IosSegmentedControl(
                        items = listOf("联通", "移动", "电信", "通用(${customLinks.size})"),
                        selectedIndex = selectedTab,
                        onSelect = { selectedTab = it }
                    )
                }
            )
        }
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = topInset + 106.dp,
                bottom = bottomInset + 24.dp
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (selectedTab < 3) {
                    val entries = when (selectedTab) {
                        0 -> CarrierServiceCatalog.UNICOM_ENTRIES
                        1 -> CarrierServiceCatalog.MOBILE_ENTRIES
                        else -> CarrierServiceCatalog.TELECOM_ENTRIES
                    }
                    item {
                        IosGroupedSection(
                            title = when (selectedTab) {
                                0 -> "中国联通原生直查 & 官方网厅 (自动带Cookie)"
                                1 -> "中国移动官方营业厅 (智能桌面/微厅带态)"
                                else -> "中国电信网厅与权益中心 (自动带Cookie)"
                            },
                            footer = when (selectedTab) {
                                0 -> "「原生直查」直接调用联通接口，零网页 404；下方官方 H5 / 网厅自动识别 App 登录态或注入 .10010.com Cookie。"
                                1 -> "包含微厅、免费定向流量包领取与自适应宽屏网上营业厅，彻底清除下线空白页。"
                                else -> "已移除全部下线旧版端口页面，自适应宽屏加载电信官方网厅与云盘权益中心。"
                            }
                        ) {
                            entries.forEachIndexed { idx, item ->
                                if (idx > 0) IosRowDivider()
                                val isNative = item.nativeAction != NativeToolAction.NONE
                                val iconVec = when (item.nativeAction) {
                                    NativeToolAction.UNICOM_ORDERED_PRODUCTS -> Icons.Rounded.VerifiedUser
                                    NativeToolAction.NONE -> Icons.Rounded.Language
                                }
                                val iconColor = when (item.nativeAction) {
                                    NativeToolAction.UNICOM_ORDERED_PRODUCTS -> ToolIndigo
                                    NativeToolAction.NONE -> ToolBlue
                                }
                                val trailingLabel = when {
                                    isNative -> "原生"
                                    CarrierServiceCatalog.prefersDesktopModeByDefault(item.url, item.carrier) -> "网厅"
                                    else -> "H5"
                                }
                                IosRow(
                                    icon = iconVec,
                                    iconTint = iconColor,
                                    title = item.title,
                                    subtitle = item.subtitle,
                                    trailingText = trailingLabel,
                                    showChevron = true,
                                    onClick = {
                                        when (item.nativeAction) {
                                            NativeToolAction.UNICOM_ORDERED_PRODUCTS -> {
                                                val unicomAcc = resolveCarrierAccount(Carrier.UNICOM)
                                                if (unicomAcc == null) {
                                                    onShowToast("请先添加联通账号后再查已订业务与 5G 速率")
                                                } else {
                                                    orderedProductsTarget = unicomAcc
                                                }
                                            }

                                            NativeToolAction.NONE -> {
                                                activeWebEntry = OpenedWebEntry(item.title, item.url, item.carrier)
                                            }
                                        }
                                    }
                                )
                            }
                        }
                    }
                } else {
                    item {
                        IosGroupedSection(title = "官方公共查询与申诉") {
                            CarrierServiceCatalog.PUBLIC_ENTRIES.forEachIndexed { idx, item ->
                                if (idx > 0) IosRowDivider()
                                IosRow(
                                    icon = Icons.Rounded.Language,
                                    iconTint = ToolIndigo,
                                    title = item.title,
                                    subtitle = item.subtitle,
                                    showChevron = true,
                                    onClick = {
                                        activeWebEntry = OpenedWebEntry(item.title, item.url, null)
                                    }
                                )
                            }
                        }
                    }
                    item {
                        IosGroupedSection(
                            title = "我的自定义快捷入口 (兼容 1TS server.json)",
                            footer = "点击右上角「+ 添加」可放入任意常用查询链接，联通/移动/电信域名将自动注入对应账号 Cookie。"
                        ) {
                            if (customLinks.isEmpty()) {
                                Text(
                                    text = "暂无自定义服务链接，点击右上角「添加」即可创建。",
                                    color = colors.textSecondary,
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(16.dp)
                                )
                            } else {
                                customLinks.forEachIndexed { idx, link ->
                                    if (idx > 0) IosRowDivider()
                                    val c = Carrier.entries.firstOrNull { it.name == link.carrierName }
                                        ?: CarrierServiceCatalog.detectCarrierFromUrl(link.url)
                                    IosRow(
                                        icon = Icons.Rounded.Language,
                                        iconTint = ToolOrange,
                                        title = link.title,
                                        subtitle = link.url,
                                        trailingContent = {
                                            Icon(
                                                imageVector = Icons.Rounded.DeleteOutline,
                                                contentDescription = "删除",
                                                tint = ToolRed,
                                                modifier = Modifier
                                                    .size(20.dp)
                                                    .clickable {
                                                        val next = customLinks.filterNot { it.id == link.id }
                                                        onUpdateSettings {
                                                            it.copy(customServiceLinksJson = BackupCodec.encodeCustomServiceLinks(next))
                                                        }
                                                        onShowToast("已删除「${link.title}」")
                                                    }
                                            )
                                        },
                                        onClick = {
                                            activeWebEntry = OpenedWebEntry(link.title, link.url, c)
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
    }

    orderedProductsTarget?.let { unicomAcc ->
        UnicomOrderedProductsSheet(
            account = unicomAcc,
            onCredentialsRefreshed = { refreshedCookie, refreshedToken ->
                onCredentialsRefreshed(unicomAcc.id, refreshedCookie, refreshedToken)
            },
            onShowToast = onShowToast,
            onDismiss = { orderedProductsTarget = null }
        )
    }

    val opened = activeWebEntry
    if (opened != null && opened.url.isNotBlank()) {
        val targetCarrier = opened.carrier ?: CarrierServiceCatalog.detectCarrierFromUrl(opened.url)
        val targetAcc = targetCarrier?.let { c ->
            accounts.firstOrNull { it.id == activeAccountId && it.carrier == c && it.cookie.isNotBlank() }
                ?: accounts.firstOrNull { it.carrier == c && it.cookie.isNotBlank() }
        }
        val effectiveCookie = targetAcc?.cookie.orEmpty()
        val effectiveUrl = remember(opened.url, targetCarrier, effectiveCookie) {
            CarrierServiceCatalog.resolveEffectivePortalUrl(opened.url, targetCarrier, effectiveCookie)
        }
        AuthenticatedServiceWebDialog(
            title = opened.title,
            url = effectiveUrl,
            carrier = targetCarrier,
            cookie = effectiveCookie,
            onDismiss = { activeWebEntry = null }
        )
    }

    if (showAddDialog) {
        AddCustomServiceLinkDialog(
            onSave = { title, url ->
                val cleanUrl = url.trim().let {
                    if (it.startsWith("http://") || it.startsWith("https://")) it else "https://$it"
                }
                val detectedCarrier = CarrierServiceCatalog.detectCarrierFromUrl(cleanUrl)?.name ?: "ALL"
                val next = customLinks + CustomServiceLink(
                    id = "c_${System.currentTimeMillis()}",
                    title = title.trim(),
                    url = cleanUrl,
                    carrierName = detectedCarrier
                )
                onUpdateSettings {
                    it.copy(customServiceLinksJson = BackupCodec.encodeCustomServiceLinks(next))
                }
                showAddDialog = false
                selectedTab = 3
                onShowToast("已添加自定义服务「${title.trim()}」")
            },
            onDismiss = { showAddDialog = false }
        )
    }
}

@Composable
private fun UnicomOrderedProductsSheet(
    account: CarrierAccount,
    onCredentialsRefreshed: (cookie: String, rotatedToken: String?) -> Unit,
    onShowToast: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalLiquidColors.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    var isLoading by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var report by remember { mutableStateOf<UnicomClient.OrderedProductsReport?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var loadJob by remember { mutableStateOf<Job?>(null) }

    fun triggerLoad() {
        loadJob?.cancel()
        isLoading = true
        errorMsg = null
        loadJob = scope.launch {
            try {
                val res = UnicomClient.queryOrderedProducts(account)
                res.onSuccess { r ->
                    report = r
                    errorMsg = null
                    if (!r.updatedCookie.isNullOrBlank() || !r.updatedToken.isNullOrBlank()) {
                        onCredentialsRefreshed(r.updatedCookie.orEmpty(), r.updatedToken)
                    }
                }.onFailure { err ->
                    report = null
                    errorMsg = RedactedLogFormatter.redact(err.message ?: "查询已订业务失败")
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                isLoading = false
            }
        }
    }

    LaunchedEffect(account.id) {
        triggerLoad()
    }

    DisposableEffect(Unit) {
        onDispose { loadJob?.cancel() }
    }

    val barBg = colors.glassSurfaceStrong.copy(alpha = colors.glassSurfaceStrong.alpha.coerceAtLeast(0.88f))
    val topInset = rememberAdaptiveTopInset()
    val bottomInset = rememberAdaptiveBottomOrImeInset()
    val safeLabel = remember(account) {
        RedactedLogFormatter.redact(
            account.name.ifBlank { FlowCalculator.maskPhoneForDisplay(account.phone) }.ifBlank { "中国联通" }
        )
    }

    FullScreenSubPageHost(
        onDismiss = {
            loadJob?.cancel()
            onDismiss()
        },
        overlayHeader = {
            LiquidSubPageGlassHeader(
                title = "已订业务 & 5G QCI 速率",
                subtitle = safeLabel,
                backText = "返回",
                onBack = {
                    loadJob?.cancel()
                    onDismiss()
                },
                modifier = Modifier.align(Alignment.TopCenter),
                trailingContent = {
                    LiquidRealGlassBox(
                        shape = CircleShape,
                        blurRadius = 18.dp,
                        tintColor = if (colors.isDark) Color.White.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.56f),
                        modifier = Modifier.clickable(enabled = !isLoading) { triggerLoad() }
                    ) {
                        Text(
                            text = if (isLoading) "加载中" else "刷新",
                            color = ToolBlue,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            )
        }
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            val curReport = report
            if (isLoading && curReport == null) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(
                            color = ToolBlue,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(28.dp)
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Text("正在直查联通订购关系与 5G 签约速率…", color = colors.textSecondary, fontSize = 13.sp)
                    }
                }
            } else if (!errorMsg.isNullOrBlank()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = errorMsg!!,
                            color = ToolRed,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = "重新尝试",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(ToolBlue)
                                .clickable { triggerLoad() }
                                .padding(horizontal = 16.dp, vertical = 7.dp)
                        )
                    }
                }
            } else if (curReport != null) {
                val cleanQuery = searchQuery.trim()
                val filtered = remember(curReport, cleanQuery) {
                    if (cleanQuery.isEmpty()) curReport.items
                    else curReport.items.filter {
                        it.name.contains(cleanQuery, ignoreCase = true) ||
                            it.productId.contains(cleanQuery, ignoreCase = true) ||
                            it.categoryHint.contains(cleanQuery, ignoreCase = true)
                    }
                }
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = topInset + 64.dp,
                        bottom = bottomInset + 24.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    item {
                        LiquidGlassCard(
                            modifier = Modifier.fillMaxWidth(),
                            cornerRadius = 14.dp,
                            strong = true
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "在用订购产品 (${curReport.items.size} 项)",
                                        color = colors.textPrimary,
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = "脱敏复制清单",
                                        color = ToolBlue,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(ToolBlue.copy(alpha = 0.12f))
                                            .clickable {
                                                val text = buildString {
                                                    appendLine("[$safeLabel] ${curReport.networkSummary}")
                                                    curReport.items.forEachIndexed { i, p ->
                                                        val idPart = if (p.productId.isNotBlank()) " (ID:${p.productId})" else ""
                                                        appendLine("${i + 1}. ${p.name}$idPart [${p.statusText}] ${p.dateHint}".trim())
                                                    }
                                                }.trim()
                                                clipboard.setText(AnnotatedString(text))
                                                onShowToast("已复制已订业务与 5G QCI 清单")
                                            }
                                            .padding(horizontal = 10.dp, vertical = 4.dp)
                                    )
                                }
                                Text(
                                    text = curReport.networkSummary,
                                    color = if (curReport.hasSpeedLimit) ToolRed else ToolGreen,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(colors.pillTrack)
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Search,
                                        contentDescription = null,
                                        tint = colors.textTertiary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Box(modifier = Modifier.weight(1f)) {
                                        if (searchQuery.isEmpty()) {
                                            Text(
                                                text = "搜索流量包名称或产品 ID…",
                                                color = colors.textTertiary,
                                                fontSize = 12.5.sp
                                            )
                                        }
                                        BasicTextField(
                                            value = searchQuery,
                                            onValueChange = { searchQuery = it },
                                            singleLine = true,
                                            textStyle = TextStyle(color = colors.textPrimary, fontSize = 12.5.sp),
                                            cursorBrush = SolidColor(ToolBlue),
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (filtered.isEmpty()) {
                        item {
                            Text(
                                text = if (curReport.items.isEmpty()) {
                                    "已获取 5G 网络参数；当前接口未返回详细产品子项（部分省份网厅 Cookie 仅返回网络速率，可用联通 App 登录态重试）。"
                                } else {
                                    "未找到匹配「$cleanQuery」的已订产品"
                                },
                                color = colors.textSecondary,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(16.dp)
                            )
                        }
                    } else {
                        items(filtered, key = { "${it.name}_${it.productId}" }) { prod ->
                            LiquidGlassCard(
                                modifier = Modifier.fillMaxWidth(),
                                cornerRadius = 12.dp,
                                strong = false
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = prod.name,
                                            color = colors.textPrimary,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = prod.statusText,
                                            color = ToolGreen,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(ToolGreen.copy(alpha = 0.14f))
                                                .padding(horizontal = 8.dp, vertical = 2.dp)
                                        )
                                    }
                                    val metaLine = buildList {
                                        if (prod.productId.isNotBlank()) add("产品ID: ${prod.productId}")
                                        if (prod.categoryHint.isNotBlank()) add(prod.categoryHint)
                                        if (prod.dateHint.isNotBlank()) add(prod.dateHint)
                                    }.joinToString(" · ")
                                    if (metaLine.isNotBlank()) {
                                        Text(
                                            text = metaLine,
                                            color = colors.textSecondary,
                                            fontSize = 11.5.sp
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
}

@Composable
private fun AddCustomServiceLinkDialog(
    onSave: (String, String) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalLiquidColors.current
    var title by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("https://") }
    Dialog(onDismissRequest = onDismiss) {
        val dialogBg = colors.glassSurfaceStrong.copy(alpha = colors.glassSurfaceStrong.alpha.coerceAtLeast(0.92f))
        Column(
            modifier = Modifier
                .width(320.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(dialogBg)
                .border(0.5.dp, colors.dividerColor, RoundedCornerShape(16.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("添加自定义快捷服务", color = colors.textPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.pillTrack)
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                if (title.isEmpty()) Text("服务名称（如：联通免流包办理）", color = colors.textTertiary, fontSize = 13.sp)
                BasicTextField(
                    value = title,
                    onValueChange = { title = it.take(32) },
                    singleLine = true,
                    textStyle = TextStyle(color = colors.textPrimary, fontSize = 14.sp),
                    cursorBrush = SolidColor(ToolBlue),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.pillTrack)
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                BasicTextField(
                    value = url,
                    onValueChange = { url = it.take(300) },
                    singleLine = false,
                    minLines = 2,
                    maxLines = 4,
                    textStyle = TextStyle(color = colors.textPrimary, fontSize = 12.5.sp, fontFamily = FontFamily.Monospace),
                    cursorBrush = SolidColor(ToolBlue),
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "取消",
                    color = colors.textSecondary,
                    fontSize = 14.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                )
                Spacer(Modifier.width(8.dp))
                val valid = title.isNotBlank() && url.trim().length > 10
                Text(
                    text = "保存",
                    color = if (valid) ToolBlue else colors.textTertiary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(enabled = valid) { onSave(title, url) }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun AuthenticatedServiceWebDialog(
    title: String,
    url: String,
    carrier: Carrier?,
    cookie: String,
    onDismiss: () -> Unit
) {
    val colors = LocalLiquidColors.current
    val context = LocalContext.current
    var progress by remember { mutableIntStateOf(0) }
    var currentUrl by remember(url) { mutableStateOf(url) }
    var canGoBack by remember { mutableStateOf(false) }
    var forceDesktopOverride by remember(url) { mutableStateOf<Boolean?>(null) }
    var mainFrameError by remember(url) { mutableStateOf<String?>(null) }
    var retriedProtocolRecovery by remember(url) { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    val effectiveDesktop = forceDesktopOverride
        ?: CarrierServiceCatalog.prefersDesktopModeByDefault(currentUrl, carrier)

    fun loadWithSmartUa(targetUrl: String, desktopOverride: Boolean? = forceDesktopOverride) {
        val wv = webViewRef ?: return
        mainFrameError = null
        currentUrl = targetUrl
        wv.settings.userAgentString = CarrierServiceCatalog.resolveUserAgent(targetUrl, carrier, desktopOverride, cookie)
        wv.loadUrl(targetUrl)
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.apply {
                stopLoading()
                loadUrl("about:blank")
                removeAllViews()
                destroy()
            }
            webViewRef = null
        }
    }

    FullScreenSubPageHost(onDismiss = onDismiss) {
        BackHandler(enabled = canGoBack && mainFrameError == null) {
            webViewRef?.takeIf { it.canGoBack() }?.goBack()
        }
        val topInset = rememberAdaptiveTopInset()
        val bottomInset = rememberAdaptiveBottomOrImeInset()
        val barBg = if (colors.isDark) Color(0xFF1C1C1E) else Color(0xFFFFFFFF)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(if (colors.isDark) Color.Black else Color.White)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(barBg)
                    .padding(top = topInset)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = ToolBlue,
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .clickable(onClick = onDismiss)
                                .padding(3.dp)
                        )
                        if (canGoBack) {
                            Icon(
                                imageVector = Icons.Rounded.ChevronLeft,
                                contentDescription = "返回上一页",
                                tint = ToolBlue,
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .clickable {
                                        mainFrameError = null
                                        webViewRef?.takeIf { it.canGoBack() }?.goBack()
                                    }
                                    .padding(2.dp)
                            )
                        }
                    }
                    Text(
                        text = title,
                        color = colors.textPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 8.dp)
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = if (effectiveDesktop) "桌面版" else "触屏版",
                            color = ToolBlue,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(ToolBlue.copy(alpha = 0.12f))
                                .clickable {
                                    val nextDesktop = !effectiveDesktop
                                    forceDesktopOverride = nextDesktop
                                    loadWithSmartUa(currentUrl, nextDesktop)
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "刷新",
                            tint = ToolBlue,
                            modifier = Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .clickable {
                                    mainFrameError = null
                                    webViewRef?.reload()
                                }
                                .padding(3.dp)
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                            contentDescription = "浏览器打开",
                            tint = ToolBlue,
                            modifier = Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .clickable {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Intent.ACTION_VIEW, Uri.parse(currentUrl))
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        )
                                    }
                                }
                                .padding(3.dp)
                        )
                    }
                }
                if (progress in 1..99) {
                    LinearProgressIndicator(
                        progress = { progress / 100f },
                        color = ToolBlue,
                        trackColor = Color.Transparent,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp)
                    )
                } else {
                    HorizontalDivider(thickness = 0.5.dp, color = colors.dividerColor)
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(bottom = bottomInset)
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        val cm = CookieManager.getInstance()
                        cm.setAcceptCookie(true)
                        val purgeCommands = CarrierServiceCatalog.buildStaleCookiePurgeCommands(
                            existingCookieHeader = cm.getCookie(url),
                            carrier = carrier,
                            targetUrl = url,
                            aggressiveReset = false
                        )
                        for ((originUrl, purgeHeader) in purgeCommands) {
                            cm.setCookie(originUrl, purgeHeader)
                        }
                        val seedCommands = CarrierServiceCatalog.buildCookieSeedCommands(
                            rawCookie = cookie,
                            carrier = carrier,
                            targetUrl = url
                        )
                        if (purgeCommands.isNotEmpty() || seedCommands.isNotEmpty()) {
                            for ((originUrl, cookieHeader) in seedCommands) {
                                cm.setCookie(originUrl, cookieHeader)
                            }
                            cm.flush()
                        }
                        WebView(ctx).apply {
                            setAcceptThirdPartyCookiesSafe(cm, this)
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                            settings.useWideViewPort = true
                            settings.loadWithOverviewMode = true
                            settings.builtInZoomControls = true
                            settings.displayZoomControls = false
                            settings.userAgentString = CarrierServiceCatalog.resolveUserAgent(url, carrier, null, cookie)
                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                    progress = newProgress
                                    if (view != null) {
                                        canGoBack = view.canGoBack()
                                    }
                                }
                            }
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): Boolean {
                                    val target = request?.url?.toString().orEmpty()
                                    if (target.isEmpty() || CarrierServiceCatalog.isHttpOrAboutUrl(target)) {
                                        if (request?.isForMainFrame == true && target.startsWith("http", ignoreCase = true)) {
                                            currentUrl = target
                                            mainFrameError = null
                                            if (forceDesktopOverride == null) {
                                                view?.settings?.userAgentString =
                                                    CarrierServiceCatalog.resolveUserAgent(target, carrier, null, cookie)
                                            }
                                        }
                                        return false
                                    }
                                    if (CarrierServiceCatalog.isSafeSystemIntentScheme(target)) {
                                        runCatching {
                                            context.startActivity(
                                                Intent(Intent.ACTION_VIEW, Uri.parse(target))
                                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            )
                                        }
                                    }
                                    // Swallow carrier native-app deep-link probes (cmccclient://, sinovatech://, ctclient://)
                                    // so WebView never navigates to a broken ERR_UNKNOWN_URL_SCHEME page.
                                    return true
                                }

                                override fun onPageStarted(view: WebView?, pageUrl: String?, favicon: Bitmap?) {
                                    super.onPageStarted(view, pageUrl, favicon)
                                    if (!pageUrl.isNullOrBlank() && pageUrl.startsWith("http", ignoreCase = true)) {
                                        currentUrl = pageUrl
                                    }
                                    canGoBack = view?.canGoBack() == true
                                }

                                override fun onPageFinished(view: WebView?, pageUrl: String?) {
                                    super.onPageFinished(view, pageUrl)
                                    canGoBack = view?.canGoBack() == true
                                    if (pageUrl?.contains("uac.10010.com", ignoreCase = true) == true) {
                                        view?.evaluateJavascript(JS_PORTAL_UNICOM_FIT, null)
                                    } else if (forceDesktopOverride ?: CarrierServiceCatalog.prefersDesktopModeByDefault(pageUrl, carrier)) {
                                        view?.evaluateJavascript(JS_PORTAL_DESKTOP_FIT, null)
                                    }
                                }

                                override fun onReceivedHttpError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    errorResponse: WebResourceResponse?
                                ) {
                                    super.onReceivedHttpError(view, request, errorResponse)
                                    val code = errorResponse?.statusCode ?: return
                                    if (request?.isForMainFrame == true && code >= 400) {
                                        mainFrameError = "运营商页面返回 HTTP $code（可能旧版子页已迁移或需要切换桌面/触屏排版）"
                                    }
                                }

                                override fun onReceivedError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    error: WebResourceError?
                                ) {
                                    super.onReceivedError(view, request, error)
                                    if (request?.isForMainFrame == true) {
                                        val desc = error?.description?.toString().orEmpty()
                                        if (desc.contains("ERR_UNKNOWN_URL_SCHEME", ignoreCase = true)) {
                                            return
                                        }
                                        val failedUrl = request.url?.toString().orEmpty().ifBlank { currentUrl }
                                        if (!retriedProtocolRecovery &&
                                            (desc.contains("ERR_HTTP2_PROTOCOL_ERROR", ignoreCase = true) ||
                                                desc.contains("ERR_SPDY_PROTOCOL_ERROR", ignoreCase = true))
                                        ) {
                                            retriedProtocolRecovery = true
                                            val resetCmds = CarrierServiceCatalog.buildStaleCookiePurgeCommands(
                                                existingCookieHeader = cm.getCookie(failedUrl),
                                                carrier = carrier,
                                                targetUrl = failedUrl,
                                                aggressiveReset = true
                                            )
                                            for ((originUrl, purgeHdr) in resetCmds) {
                                                cm.setCookie(originUrl, purgeHdr)
                                            }
                                            cm.flush()
                                            view?.post { view.loadUrl(failedUrl) }
                                            return
                                        }
                                        mainFrameError = "页面加载受阻（${desc.ifBlank { "连接超时或域名不可达" }}）"
                                    }
                                }
                            }
                            webViewRef = this
                            loadUrl(url)
                        }
                    }
                )

                val errState = mainFrameError
                if (errState != null) {
                    val (fallbackLabel, fallbackHomeUrl) = remember(carrier, currentUrl) {
                        CarrierServiceCatalog.officialFallbackHomeFor(carrier, currentUrl)
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(if (colors.isDark) Color(0xF5121214) else Color(0xF7F2F2F7))
                            .padding(horizontal = 24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        LiquidGlassCard(
                            modifier = Modifier.fillMaxWidth(),
                            cornerRadius = 18.dp,
                            strong = true
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ErrorOutline,
                                    contentDescription = null,
                                    tint = ToolOrange,
                                    modifier = Modifier.size(34.dp)
                                )
                                Text(
                                    text = "该页面暂时无法直接显示",
                                    color = colors.textPrimary,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = errState,
                                    color = colors.textSecondary,
                                    fontSize = 13.sp,
                                    lineHeight = 18.sp,
                                    textAlign = TextAlign.Center
                                )
                                Text(
                                    text = fallbackLabel,
                                    color = Color.White,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(ToolBlue)
                                        .clickable {
                                            val preferDesktop = CarrierServiceCatalog.prefersDesktopModeByDefault(
                                                fallbackHomeUrl,
                                                carrier
                                            )
                                            forceDesktopOverride = preferDesktop
                                            loadWithSmartUa(fallbackHomeUrl, preferDesktop)
                                        }
                                        .padding(vertical = 11.dp)
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Text(
                                        text = if (effectiveDesktop) "切触屏版重试" else "切桌面版重试",
                                        color = ToolBlue,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(ToolBlue.copy(alpha = 0.12f))
                                            .clickable {
                                                val next = !effectiveDesktop
                                                forceDesktopOverride = next
                                                loadWithSmartUa(currentUrl, next)
                                            }
                                            .padding(vertical = 10.dp)
                                    )
                                    Text(
                                        text = "系统浏览器打开",
                                        color = colors.textPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(colors.pillTrack)
                                            .clickable {
                                                runCatching {
                                                    context.startActivity(
                                                        Intent(Intent.ACTION_VIEW, Uri.parse(currentUrl))
                                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                    )
                                                }
                                            }
                                            .padding(vertical = 10.dp)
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

private fun setAcceptThirdPartyCookiesSafe(cm: CookieManager, webView: WebView) {
    runCatching { cm.setAcceptThirdPartyCookies(webView, true) }
}

private const val JS_PORTAL_UNICOM_FIT = """
(function() {
  try {
    var existing = document.querySelector('meta[name="viewport"]');
    if (!existing) {
      var meta = document.createElement('meta');
      meta.name = 'viewport';
      meta.content = 'width=380, initial-scale=1.0, user-scalable=yes';
      document.head.appendChild(meta);
    }
    if (!document.getElementById('__iosFlowFitStyle')) {
      var st = document.createElement('style');
      st.id = '__iosFlowFitStyle';
      st.textContent = 'html, body { max-width: 100vw !important; overflow-x: hidden !important; background: #fff !important; } body { margin: 12px auto !important; display: flex !important; justify-content: center !important; }';
      document.head.appendChild(st);
    }
  } catch (e) {}
})();
"""

private const val JS_PORTAL_DESKTOP_FIT = """
(function() {
  function applyFit() {
    try {
      var docW = Math.max(
        document.documentElement ? document.documentElement.scrollWidth : 0,
        document.body ? document.body.scrollWidth : 0
      );
      if (docW > 520) {
        var targetW = Math.min(Math.max(docW, 1080), 1360);
        var sw = Math.min(window.screen.width || 360, window.innerWidth || 360);
        if (sw < 240 || sw > 600) sw = 380;
        var scale = Math.max(0.22, Math.min(1.0, sw / targetW)).toFixed(3);
        var meta = document.querySelector('meta[name="viewport"]');
        if (!meta) {
          meta = document.createElement('meta');
          meta.name = 'viewport';
          document.head.appendChild(meta);
        }
        meta.content = 'width=' + targetW + ', initial-scale=' + scale + ', minimum-scale=0.20, maximum-scale=3.0, user-scalable=yes';
      }
    } catch (e) {}
  }
  applyFit();
  setTimeout(applyFit, 350);
  setTimeout(applyFit, 1100);
})();
"""
