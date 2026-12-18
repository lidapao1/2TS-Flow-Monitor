package com.iosflow.monitor.ui.screens

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.iosflow.monitor.data.BackupCodec
import com.iosflow.monitor.data.FlowCalculator
import com.iosflow.monitor.model.CachedLogEntry
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.model.CustomServiceLink
import com.iosflow.monitor.model.FlowDiff
import com.iosflow.monitor.model.FlowSnapshot
import com.iosflow.monitor.model.MonitorSettings
import com.iosflow.monitor.network.RedactedLogFormatter
import com.iosflow.monitor.ui.components.IosGroupedSection
import com.iosflow.monitor.ui.components.IosRow
import com.iosflow.monitor.ui.components.IosRowDivider
import com.iosflow.monitor.ui.components.IosSegmentedControl
import com.iosflow.monitor.ui.components.LiquidGlassCard
import com.iosflow.monitor.ui.theme.LiquidBackground
import com.iosflow.monitor.ui.theme.ConfigureEdgeToEdgeDialogWindow
import com.iosflow.monitor.ui.theme.LocalLiquidColors
import com.iosflow.monitor.ui.theme.rememberAdaptiveBottomOrImeInset
import com.iosflow.monitor.ui.theme.rememberAdaptiveTopInset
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

    val barBg = colors.glassSurfaceStrong.copy(alpha = colors.glassSurfaceStrong.alpha.coerceAtLeast(0.88f))
    val timeFmt = remember { SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        ConfigureEdgeToEdgeDialogWindow()
        val topInset = rememberAdaptiveTopInset()
        val bottomInset = rememberAdaptiveBottomOrImeInset()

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
                        .height(50.dp)
                        .padding(horizontal = 16.dp)
                ) {
                    Text(
                        text = "关闭",
                        color = ToolBlue,
                        fontSize = 16.sp,
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onDismiss)
                            .padding(vertical = 6.dp, horizontal = 2.dp)
                    )
                    Text(
                        text = "本地缓存与诊断中心",
                        color = colors.textPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.align(Alignment.Center)
                    )
                    Text(
                        text = "清空",
                        color = ToolRed,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable {
                                onClearCaches()
                                onShowToast("已清空请求日志与错误缓存")
                            }
                            .padding(vertical = 6.dp, horizontal = 2.dp)
                    )
                }
                HorizontalDivider(thickness = 0.5.dp, color = colors.dividerColor)
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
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

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = bottomInset + 24.dp),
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

private data class BuiltInServiceEntry(
    val title: String,
    val subtitle: String,
    val url: String,
    val carrier: Carrier?,
    val isNativeOnlineRecord: Boolean = false
)

private val UNICOM_SERVICE_LINKS = listOf(
    BuiltInServiceEntry("联通上网记录 (原生详单)", "查看当日计费 vs 免流域名并生成防漏规则", "*online_records", Carrier.UNICOM, isNativeOnlineRecord = true),
    BuiltInServiceEntry("隐藏业务 (已订购新)", "查询联通隐藏流量包与产品订购关系", "https://m.client.10010.com/mobileservicequery/operationserviceNew/queryOrderRelationship", Carrier.UNICOM),
    BuiltInServiceEntry("隐藏业务 (办理记录)", "查看联通隐形办理流水详情", "https://m.client.10010.com/mobileservicequery/query/queryBusinessRecordDetails", Carrier.UNICOM),
    BuiltInServiceEntry("我已订购", "官方在用套餐与流量包明细", "https://img.client.10010.com/woyidinggou/index.html", Carrier.UNICOM),
    BuiltInServiceEntry("使用量分析", "手厅近月流量与语音趋势图表", "https://img.client.10010.com/shiyongliangfenxi/index.html", Carrier.UNICOM),
    BuiltInServiceEntry("历史账单", "查看每月话费消费构成", "https://img.client.10010.com/huafeiyuzhangdan2/index.html", Carrier.UNICOM),
    BuiltInServiceEntry("详单查询", "官方详单与通话上网明细", "https://img.client.10010.com/xiangdanhebing/index.html#/phone", Carrier.UNICOM),
    BuiltInServiceEntry("业务办理记录", "最近业务开通与退订记录", "https://img.client.10010.com/yewubanlijilu/index.html#/business", Carrier.UNICOM),
    BuiltInServiceEntry("交费记录", "话费充值缴费流水记录", "https://m.client.10010.com/mobileService/paymanager/businessTransact/orderForm.htm", Carrier.UNICOM),
    BuiltInServiceEntry("我的基本信息", "号卡归属地、入网时间与星级", "https://img.client.10010.com/newwodexinxi/index.html", Carrier.UNICOM),
    BuiltInServiceEntry("联通沃之树", "每日领水滴兑换免费流量日包", "https://img.client.10010.com/mactivity/woTree/index.html?40054&98-0001-0111-0005", Carrier.UNICOM),
    BuiltInServiceEntry("VoLTE 高清通话", "自助开关 4G/5G 高清通话功能", "https://img.client.10010.com/volteswitch/index.html", Carrier.UNICOM),
    BuiltInServiceEntry("开/关呼叫转移", "自助设置遇忙/无应答呼转", "https://img.client.10010.com/hujiaozhuanyi/index.html", Carrier.UNICOM),
    BuiltInServiceEntry("eSIM 专区", "手表/多终端 eSIM 自助开通管理", "https://img.client.10010.com/esimzq/index.html", Carrier.UNICOM),
    BuiltInServiceEntry("预约销户 / 退费", "线上号码预约销户受理", "https://img.client.10010.com/xiaohutuifei/index.html#/pageNewHome", Carrier.UNICOM),
    BuiltInServiceEntry("联通在线客服", "接入人工客服处理异常套餐问题", "https://m.client.10010.com/servicebusiness/onlineService/jump?flag=1", Carrier.UNICOM)
)

private val MOBILE_SERVICE_LINKS = listOf(
    BuiltInServiceEntry("中国移动微厅余量页", "直接查看微厅 H5 套餐与定向明细", "https://wx.10086.cn/cmcc-service/app-pages/main/marginQuery?customize_path_param=72&channelId=P00000140433&yx=1615445004", Carrier.MOBILE),
    BuiltInServiceEntry("移动网厅套餐余量", "shop.10086.cn 网页余量详情", "https://shop.10086.cn/i/?f=packremainqry", Carrier.MOBILE),
    BuiltInServiceEntry("移动已订业务查询", "核对包月增值服务与隐藏包", "https://shop.10086.cn/i/?f=busipackage", Carrier.MOBILE),
    BuiltInServiceEntry("移动实时话费账单", "查看当前月实时费用及历史账单", "https://shop.10086.cn/i/?f=realfeeqry", Carrier.MOBILE),
    BuiltInServiceEntry("移动微厅每日签到", "每日签到领流量币与话费券", "https://wx.10086.cn/qwhdhub/leadin/1021122301", Carrier.MOBILE)
)

private val TELECOM_SERVICE_LINKS = listOf(
    BuiltInServiceEntry("电信套餐余量详单", "e.189.cn 套内流量与结转余量", "https://e.dlife.cn/wap/mine/showIndex.do", Carrier.TELECOM),
    BuiltInServiceEntry("电信个人中心", "189.cn 网厅主页与已订业务", "https://www.189.cn/dqmh/my189/initMy189home.do", Carrier.TELECOM),
    BuiltInServiceEntry("电信签到领金豆", "每日签到赚金豆兑换日包/月包", "https://wapact.189.cn:9001/signIn/index.html", Carrier.TELECOM),
    BuiltInServiceEntry("天翼云盘定向专区", "天翼云盘定向免流权益查询", "https://m.cloud.189.cn/", Carrier.TELECOM)
)

private val PUBLIC_SERVICE_LINKS = listOf(
    BuiltInServiceEntry("工信部一证通查", "查询名下手机卡及互联网账号数量", "https://getsimnum.caict.ac.cn", null)
)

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
    onOpenUnicomOnlineRecords: () -> Unit,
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

    val customLinks = remember(settings.customServiceLinksJson) {
        BackupCodec.parseCustomServiceLinks(settings.customServiceLinksJson)
    }

    val barBg = colors.glassSurfaceStrong.copy(alpha = colors.glassSurfaceStrong.alpha.coerceAtLeast(0.88f))

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        ConfigureEdgeToEdgeDialogWindow()
        val topInset = rememberAdaptiveTopInset()
        val bottomInset = rememberAdaptiveBottomOrImeInset()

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
                        .height(50.dp)
                        .padding(horizontal = 16.dp)
                ) {
                    Text(
                        text = "关闭",
                        color = ToolBlue,
                        fontSize = 16.sp,
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onDismiss)
                            .padding(vertical = 6.dp, horizontal = 2.dp)
                    )
                    Text(
                        text = "运营商营业厅百宝箱",
                        color = colors.textPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.align(Alignment.Center)
                    )
                    Row(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .clip(CircleShape)
                            .background(ToolBlue.copy(alpha = 0.12f))
                            .clickable { showAddDialog = true }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, tint = ToolBlue, modifier = Modifier.size(14.dp))
                        Text("添加", color = ToolBlue, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                HorizontalDivider(thickness = 0.5.dp, color = colors.dividerColor)
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                IosSegmentedControl(
                    items = listOf("联通", "移动", "电信", "通用(${customLinks.size})"),
                    selectedIndex = selectedTab,
                    onSelect = { selectedTab = it }
                )
            }

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = bottomInset + 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (selectedTab < 3) {
                    val entries = when (selectedTab) {
                        0 -> UNICOM_SERVICE_LINKS
                        1 -> MOBILE_SERVICE_LINKS
                        else -> TELECOM_SERVICE_LINKS
                    }
                    item {
                        IosGroupedSection(
                            title = when (selectedTab) {
                                0 -> "联通隐藏业务与官方入口 (自动带Cookie)"
                                1 -> "中国移动官方营业厅 (自动带Cookie)"
                                else -> "中国电信网厅与权益入口 (自动带Cookie)"
                            }
                        ) {
                            entries.forEachIndexed { idx, item ->
                                if (idx > 0) IosRowDivider()
                                IosRow(
                                    icon = if (item.isNativeOnlineRecord) Icons.Rounded.Speed else Icons.Rounded.Language,
                                    iconTint = if (item.isNativeOnlineRecord) ToolGreen else ToolBlue,
                                    title = item.title,
                                    subtitle = item.subtitle,
                                    showChevron = true,
                                    onClick = {
                                        if (item.isNativeOnlineRecord) {
                                            onDismiss()
                                            onOpenUnicomOnlineRecords()
                                        } else {
                                            activeWebEntry = OpenedWebEntry(item.title, item.url, item.carrier)
                                        }
                                    }
                                )
                            }
                        }
                    }
                } else {
                    item {
                        IosGroupedSection(title = "公共工具") {
                            PUBLIC_SERVICE_LINKS.forEachIndexed { idx, item ->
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
                            title = "我的自定义快捷入口 (复刻 1TS server.json)",
                            footer = "点击右上角「+ 添加」可放入你自己的任意查询链接，联通/移动/电信域名将自动注入对应账号 Cookie。"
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
        }
    }

    val opened = activeWebEntry
    if (opened != null && opened.url.isNotBlank()) {
        val targetCarrier = opened.carrier
        val targetAcc = if (targetCarrier == null) {
            null
        } else {
            accounts.firstOrNull { it.id == activeAccountId && it.carrier == targetCarrier && it.cookie.isNotBlank() }
                ?: accounts.firstOrNull { it.carrier == targetCarrier && it.cookie.isNotBlank() }
        }
        AuthenticatedServiceWebDialog(
            title = opened.title,
            url = opened.url,
            carrier = targetCarrier,
            cookie = targetAcc?.cookie.orEmpty(),
            onDismiss = { activeWebEntry = null }
        )
    }

    if (showAddDialog) {
        AddCustomServiceLinkDialog(
            onSave = { title, url ->
                val cleanUrl = url.trim().let {
                    if (it.startsWith("http://") || it.startsWith("https://")) it else "https://$it"
                }
                val detectedCarrier = when {
                    cleanUrl.contains("10010.com", ignoreCase = true) -> Carrier.UNICOM.name
                    cleanUrl.contains("10086.cn", ignoreCase = true) -> Carrier.MOBILE.name
                    cleanUrl.contains("189.cn", ignoreCase = true) -> Carrier.TELECOM.name
                    else -> "ALL"
                }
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
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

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
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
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
                    Text(
                        text = title,
                        color = colors.textPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 10.dp)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "刷新",
                            tint = ToolBlue,
                            modifier = Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .clickable { webViewRef?.reload() }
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
                                            Intent(Intent.ACTION_VIEW, Uri.parse(url))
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

            AndroidView(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(bottom = bottomInset),
                factory = { ctx ->
                    val cm = CookieManager.getInstance()
                    cm.setAcceptCookie(true)
                    if (cookie.isNotBlank()) {
                        val domains = when (carrier) {
                            Carrier.UNICOM -> listOf(
                                "https://m.client.10010.com",
                                "https://img.client.10010.com",
                                "https://mxx.client.10010.com",
                                "https://imgxx.client.10010.com",
                                "https://www.10010.com"
                            )
                            Carrier.MOBILE -> listOf(
                                "https://wx.10086.cn",
                                "https://shop.10086.cn",
                                "https://10086.cn"
                            )
                            Carrier.TELECOM -> listOf(
                                "https://e.dlife.cn",
                                "https://www.189.cn",
                                "https://e.189.cn"
                            )
                            null -> emptyList()
                        }
                        val pairs = cookie.split(';').map { it.trim() }.filter { it.contains('=') }
                        domains.forEach { d ->
                            pairs.forEach { kv -> cm.setCookie(d, kv) }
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
                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                progress = newProgress
                            }
                        }
                        webViewClient = WebViewClient()
                        loadUrl(url)
                        webViewRef = this
                    }
                }
            )
        }
    }
}

private fun setAcceptThirdPartyCookiesSafe(cm: CookieManager, webView: WebView) {
    runCatching { cm.setAcceptThirdPartyCookies(webView, true) }
}
