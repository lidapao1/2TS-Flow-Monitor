package com.iosflow.monitor.ui.screens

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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.network.UnicomClient
import com.iosflow.monitor.ui.components.IosSegmentedControl
import com.iosflow.monitor.ui.components.LiquidGlassCard
import com.iosflow.monitor.ui.theme.LiquidBackground
import com.iosflow.monitor.ui.theme.ConfigureEdgeToEdgeDialogWindow
import com.iosflow.monitor.ui.theme.LocalLiquidColors
import com.iosflow.monitor.ui.theme.rememberAdaptiveBottomOrImeInset
import com.iosflow.monitor.ui.theme.rememberAdaptiveTopInset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.Locale

private fun isFreeFlowType(flowType: String): Boolean {
    return flowType.contains("免") || flowType.contains("定向") || flowType.contains("专属")
}

private data class DayOption(
    val label: String,
    val year: Int,
    val month: Int,
    val day: Int
)

private fun buildRecentDays(): List<DayOption> {
    val titles = listOf("今天", "昨天", "前天")
    return titles.mapIndexed { offset, title ->
        val cal = Calendar.getInstance().apply { add(Calendar.DAY_OF_MONTH, -offset) }
        DayOption(
            label = title,
            year = cal.get(Calendar.YEAR),
            month = cal.get(Calendar.MONTH) + 1,
            day = cal.get(Calendar.DAY_OF_MONTH)
        )
    }
}

@Composable
fun UnicomOnlineRecordSheet(
    account: CarrierAccount,
    onCredentialsRefreshed: (String, String?) -> Unit = { _, _ -> },
    onDismiss: () -> Unit
) {
    val colors = LocalLiquidColors.current
    val clipboardManager = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val dayOptions = remember { buildRecentDays() }
    var selectedDayIdx by remember { mutableIntStateOf(0) }
    var filterMode by remember { mutableIntStateOf(0) } // 0=全部 1=计费 2=免流
    var searchQuery by remember { mutableStateOf("") }
    var copiedTip by remember { mutableStateOf<String?>(null) }
    var isLoading by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var report by remember { mutableStateOf<UnicomClient.OnlineRecordReport?>(null) }
    var loadJob by remember { mutableStateOf<Job?>(null) }
    var loadSeq by remember { mutableIntStateOf(0) }

    LaunchedEffect(copiedTip) {
        if (copiedTip != null) {
            delay(1800L)
            copiedTip = null
        }
    }

    DisposableEffect(Unit) {
        onDispose { loadJob?.cancel() }
    }

    fun loadForIndex(idx: Int) {
        val d = dayOptions[idx]
        val mySeq = ++loadSeq
        loadJob?.cancel()
        isLoading = true
        errorMsg = null
        loadJob = scope.launch {
            try {
                val res = UnicomClient.queryOnlineRecords(
                    account = account,
                    year = d.year,
                    month = d.month,
                    day = d.day,
                    onCredentialsRefreshed = { _, _ -> }
                )
                if (loadSeq != mySeq) return@launch
                res.onSuccess {
                    report = it
                    errorMsg = null
                    val rotatedCookie = it.updatedCookie.orEmpty()
                    val rotatedToken = it.updatedToken
                    if (rotatedCookie.isNotBlank() || !rotatedToken.isNullOrBlank()) {
                        onCredentialsRefreshed(rotatedCookie, rotatedToken)
                    }
                }.onFailure { err ->
                    report = null
                    errorMsg = com.iosflow.monitor.network.RedactedLogFormatter.redact(err.message ?: "查询上网记录失败")
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                if (loadSeq == mySeq) {
                    isLoading = false
                }
            }
        }
    }

    LaunchedEffect(account.id, selectedDayIdx) {
        loadForIndex(selectedDayIdx)
    }

    val barBg = colors.glassSurfaceStrong.copy(alpha = colors.glassSurfaceStrong.alpha.coerceAtLeast(0.88f))
    val curDay = dayOptions[selectedDayIdx]
    val dateLabel = String.format(Locale.US, "%04d-%02d-%02d", curDay.year, curDay.month, curDay.day)

    Dialog(
        onDismissRequest = {
            loadJob?.cancel()
            onDismiss()
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        ConfigureEdgeToEdgeDialogWindow(allowImeResize = true)
        val topInset = rememberAdaptiveTopInset()
        val navBottom = rememberAdaptiveBottomOrImeInset()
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
                        color = colors.accentBlue,
                        fontSize = 16.sp,
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable {
                                loadJob?.cancel()
                                onDismiss()
                            }
                            .padding(vertical = 6.dp, horizontal = 2.dp)
                    )

                    val safeAccountLabel = com.iosflow.monitor.network.RedactedLogFormatter.redact(
                        account.name.ifBlank {
                            com.iosflow.monitor.data.FlowCalculator.maskPhoneForDisplay(account.phone)
                        }.ifBlank { account.carrier.shortName }
                    )

                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = 64.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "联通上网记录",
                            color = colors.textPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                        Text(
                            text = "$safeAccountLabel · $dateLabel",
                            color = colors.textSecondary,
                            fontSize = 11.sp,
                            maxLines = 1
                        )
                    }

                    Text(
                        text = if (isLoading) "加载中" else "刷新",
                        color = colors.accentBlue,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(enabled = !isLoading) { loadForIndex(selectedDayIdx) }
                            .padding(vertical = 6.dp, horizontal = 2.dp)
                    )
                }
                HorizontalDivider(thickness = 0.5.dp, color = colors.dividerColor)
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                IosSegmentedControl(
                    items = dayOptions.map { it.label },
                    selectedIndex = selectedDayIdx,
                    onSelect = { selectedDayIdx = it }
                )
            }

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
                            color = colors.accentBlue,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(28.dp)
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Text("正在获取联通上网明细...", color = colors.textSecondary, fontSize = 13.sp)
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
                            color = colors.accentRed,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "注：部分联通网厅 Cookie（WT）或副卡可能受接口权限限制，建议使用「联通 App 验证码/密码登录」获取完整权限。",
                            color = colors.textSecondary,
                            fontSize = 12.sp
                        )
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = "重新尝试",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(colors.accentBlue)
                                .clickable { loadForIndex(selectedDayIdx) }
                                .padding(horizontal = 16.dp, vertical = 7.dp)
                        )
                    }
                }
            } else if (curReport != null) {
                val freeCount = curReport.records.count { isFreeFlowType(it.flowType) }
                val billedCount = curReport.records.size - freeCount
                val topBilledHosts = remember(curReport) {
                    curReport.records
                        .filterNot { isFreeFlowType(it.flowType) }
                        .mapNotNull { it.webSite.trim().takeIf { s -> s.isNotEmpty() } }
                        .groupingBy { it }
                        .eachCount()
                        .entries
                        .sortedByDescending { it.value }
                        .take(5)
                }
                val cleanSearch = searchQuery.trim()
                val displayedRecords = remember(curReport, filterMode, cleanSearch) {
                    val base = when (filterMode) {
                        1 -> curReport.records.filterNot { isFreeFlowType(it.flowType) }
                        2 -> curReport.records.filter { isFreeFlowType(it.flowType) }
                        else -> curReport.records
                    }
                    if (cleanSearch.isEmpty()) base
                    else base.filter {
                        it.webSite.contains(cleanSearch, ignoreCase = true) ||
                            it.urlType.contains(cleanSearch, ignoreCase = true) ||
                            it.flowType.contains(cleanSearch, ignoreCase = true)
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = navBottom + 24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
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
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "共 ${curReport.totalCount} 条记录",
                                    color = colors.textPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = if (copiedTip == "RULES") "已复制规则" else if (copiedTip == "NORULES") "无计费域名" else "防跳规则",
                                    color = if (copiedTip == "RULES") Color(0xFF16A34A) else if (billedCount > 0) colors.accentOrange else colors.textTertiary,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(colors.accentOrange.copy(alpha = if (billedCount > 0) 0.14f else 0.06f))
                                        .clickable(enabled = billedCount > 0) {
                                            val rules = UnicomClient.buildClashAntiLeakRules(curReport.records)
                                            if (rules.isNotBlank()) {
                                                clipboardManager.setText(AnnotatedString(rules))
                                                copiedTip = "RULES"
                                            } else {
                                                copiedTip = "NORULES"
                                            }
                                        }
                                        .padding(horizontal = 9.dp, vertical = 4.dp)
                                )
                                val hasRecords = curReport.records.isNotEmpty()
                                Text(
                                    text = if (copiedTip == "CSV") "已复制CSV" else "CSV",
                                    color = if (copiedTip == "CSV") Color(0xFF16A34A) else if (hasRecords) colors.accentBlue else colors.textTertiary,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(colors.accentBlue.copy(alpha = if (hasRecords) 0.12f else 0.06f))
                                        .clickable(enabled = hasRecords) {
                                            val csv = buildString {
                                                appendLine("startTime,flowType,webSite,urlType")
                                                curReport.records.forEach { r ->
                                                    val ts = sanitizeOnlineRecordCsvCell(r.startTime)
                                                    val flow = sanitizeOnlineRecordCsvCell(r.flowType)
                                                    val site = sanitizeOnlineRecordCsvCell(r.webSite)
                                                    val uType = sanitizeOnlineRecordCsvCell(r.urlType)
                                                    appendLine("$ts,$flow,$site,$uType")
                                                }
                                            }.trim()
                                            clipboardManager.setText(AnnotatedString(csv))
                                            copiedTip = "CSV"
                                        }
                                        .padding(horizontal = 9.dp, vertical = 4.dp)
                                )
                                Text(
                                    text = if (copiedTip == "SUMMARY") "已复制" else "复制摘要",
                                    color = if (copiedTip == "SUMMARY") Color(0xFF16A34A) else colors.accentBlue,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(colors.accentBlue.copy(alpha = 0.12f))
                                        .clickable {
                                            val freeHosts = curReport.records
                                                .filter { isFreeFlowType(it.flowType) }
                                                .mapNotNull { it.webSite.takeIf { s -> s.isNotBlank() } }
                                                .distinct()
                                                .take(10)
                                            val billedHosts = curReport.records
                                                .filterNot { isFreeFlowType(it.flowType) }
                                                .mapNotNull { it.webSite.takeIf { s -> s.isNotBlank() } }
                                                .distinct()
                                                .take(10)
                                            val safeAccountLabel = com.iosflow.monitor.network.RedactedLogFormatter.redact(
                                                account.name.ifBlank {
                                                    com.iosflow.monitor.data.FlowCalculator.maskPhoneForDisplay(account.phone)
                                                }.ifBlank { account.carrier.shortName }
                                            )
                                            val summary = com.iosflow.monitor.network.RedactedLogFormatter.redact(
                                                buildString {
                                                    appendLine("【$safeAccountLabel · $dateLabel 上网记录】")
                                                    appendLine("总计 ${curReport.totalCount} 条 | 免流 $freeCount 条 | 计费/通用 $billedCount 条")
                                                    if (billedHosts.isNotEmpty()) appendLine("跳点/计费域名: ${billedHosts.joinToString(", ")}")
                                                    if (freeHosts.isNotEmpty()) appendLine("免流域名: ${freeHosts.joinToString(", ")}")
                                                }.trim()
                                            )
                                            clipboardManager.setText(AnnotatedString(summary))
                                            copiedTip = "SUMMARY"
                                        }
                                        .padding(horizontal = 9.dp, vertical = 4.dp)
                                )
                            }
                            copiedTip?.takeIf { it.startsWith("HOST:") }?.let { msg ->
                                Text(
                                    text = "已复制域名：${msg.removePrefix("HOST:")}",
                                    color = Color(0xFF16A34A),
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RecordCountBadge(
                                    text = "全部 ${curReport.records.size}",
                                    color = colors.accentBlue,
                                    selected = filterMode == 0,
                                    onClick = { filterMode = 0 }
                                )
                                RecordCountBadge(
                                    text = "计费/通用 $billedCount",
                                    color = Color(0xFFE6931E),
                                    selected = filterMode == 1,
                                    onClick = { filterMode = 1 }
                                )
                                RecordCountBadge(
                                    text = "免流 $freeCount",
                                    color = Color(0xFF16A34A),
                                    selected = filterMode == 2,
                                    onClick = { filterMode = 2 }
                                )
                            }
                            if (topBilledHosts.isNotEmpty()) {
                                Text(
                                    text = "高频计费域名 (点按筛选/复制)",
                                    color = colors.textSecondary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium
                                )
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    topBilledHosts.forEach { (host, cnt) ->
                                        val isFiltered = searchQuery.equals(host, ignoreCase = true)
                                        Text(
                                            text = "$host ×$cnt",
                                            color = if (isFiltered) Color.White else Color(0xFFE6931E),
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(if (isFiltered) Color(0xFFE6931E) else Color(0xFFE6931E).copy(alpha = 0.12f))
                                                .clickable {
                                                    if (isFiltered) {
                                                        searchQuery = ""
                                                    } else {
                                                        searchQuery = host
                                                        filterMode = 1
                                                        clipboardManager.setText(AnnotatedString(host))
                                                        copiedTip = "HOST:$host"
                                                    }
                                                }
                                                .padding(horizontal = 9.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(colors.pillTrack)
                                    .border(0.6.dp, colors.dividerColor, RoundedCornerShape(10.dp))
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Search,
                                    contentDescription = null,
                                    tint = colors.textTertiary,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Box(modifier = Modifier.weight(1f)) {
                                    if (searchQuery.isEmpty()) {
                                        Text(
                                            text = "搜索域名或业务类型…",
                                            color = colors.textTertiary,
                                            fontSize = 12.sp,
                                            maxLines = 1
                                        )
                                    }
                                    BasicTextField(
                                        value = searchQuery,
                                        onValueChange = { searchQuery = it },
                                        singleLine = true,
                                        textStyle = TextStyle(color = colors.textPrimary, fontSize = 12.5.sp),
                                        cursorBrush = SolidColor(colors.accentBlue),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                if (searchQuery.isNotEmpty()) {
                                    Text(
                                        text = "清空",
                                        color = colors.accentBlue,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier
                                            .clickable { searchQuery = "" }
                                            .padding(horizontal = 4.dp)
                                    )
                                }
                            }
                            if (curReport.queryTime.isNotBlank()) {
                                Text(
                                    text = "统计时间：${curReport.queryTime}",
                                    color = colors.textSecondary,
                                    fontSize = 11.5.sp
                                )
                            }
                            if (curReport.warmTip.isNotBlank()) {
                                Text(
                                    text = curReport.warmTip,
                                    color = colors.textTertiary,
                                    fontSize = 11.sp,
                                    lineHeight = 16.sp
                                )
                            }
                            }
                        }
                    }

                    if (displayedRecords.isEmpty()) {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 36.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text("当前筛选条件下暂无上网记录", color = colors.textSecondary, fontSize = 13.5.sp)
                            }
                        }
                    } else {
                        items(displayedRecords) { entry ->
                            val isFree = isFreeFlowType(entry.flowType)
                            val tagColor = if (isFree) Color(0xFF16A34A) else Color(0xFFE6931E)
                            LiquidGlassCard(
                                modifier = Modifier.fillMaxWidth(),
                                cornerRadius = 12.dp,
                                strong = true,
                                onClick = if (entry.webSite.isNotBlank()) {
                                    {
                                        clipboardManager.setText(AnnotatedString(entry.webSite.trim()))
                                        copiedTip = "HOST:${entry.webSite.trim()}"
                                    }
                                } else null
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
                                        text = entry.flowType,
                                        color = tagColor,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(tagColor.copy(alpha = 0.12f))
                                            .padding(horizontal = 7.dp, vertical = 2.dp)
                                    )
                                    Text(
                                        text = entry.startTime,
                                        color = colors.textSecondary,
                                        fontSize = 11.5.sp,
                                        style = TextStyle(fontFeatureSettings = "tnum")
                                    )
                                }
                                Text(
                                    text = entry.webSite.ifBlank { "未知域名/业务" },
                                    color = colors.textPrimary,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (entry.urlType.isNotBlank()) {
                                    Text(
                                        text = "类型：${entry.urlType}",
                                        color = colors.textTertiary,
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
}

@Composable
private fun RecordCountBadge(
    text: String,
    color: Color,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null
) {
    Text(
        text = text,
        color = if (selected) Color.White else color,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) color else color.copy(alpha = 0.12f))
            .border(width = 0.6.dp, color = color.copy(alpha = 0.35f), shape = RoundedCornerShape(8.dp))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 8.dp, vertical = 3.dp)
    )
}

internal fun sanitizeOnlineRecordCsvCell(raw: String): String {
    val singleLine = raw
        .replace('\r', ' ')
        .replace('\n', ' ')
        .replace(',', ' ')
        .trim()
    if (singleLine.isEmpty()) return ""
    return if (singleLine[0] in charArrayOf('=', '+', '-', '@')) {
        "'$singleLine"
    } else {
        singleLine
    }
}
