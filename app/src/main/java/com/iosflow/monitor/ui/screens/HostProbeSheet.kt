package com.iosflow.monitor.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.PlayArrow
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.network.HostBatchParser
import com.iosflow.monitor.network.HostProbeEngine
import com.iosflow.monitor.network.HostProbeItemState
import com.iosflow.monitor.network.NetworkEnvInspector
import com.iosflow.monitor.ui.components.IosGroupedSection
import com.iosflow.monitor.ui.components.IosSegmentedControl
import com.iosflow.monitor.ui.components.IosTextFieldRow
import com.iosflow.monitor.ui.components.LiquidGlassCard
import com.iosflow.monitor.ui.theme.ConfigureEdgeToEdgeDialogWindow
import com.iosflow.monitor.ui.theme.LiquidBackground
import com.iosflow.monitor.ui.theme.LocalLiquidColors
import com.iosflow.monitor.ui.theme.rememberAdaptiveBottomOrImeInset
import com.iosflow.monitor.ui.theme.rememberAdaptiveTopInset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Call
import java.util.Collections

internal fun sanitizeProbeHostInput(raw: String): String =
    HostProbeEngine.sanitizeProbeHostInput(raw)

@Composable
fun HostProbeSheet(
    activeCarrier: Carrier? = null,
    onLaunchSpeedVerify: ((String) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val colors = LocalLiquidColors.current
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val isDirectCellular = remember {
        NetworkEnvInspector.inspect(context).isDirectCellularWarning
    }

    var selectedGroupIdx by remember(activeCarrier) {
        mutableIntStateOf(
            when (activeCarrier) {
                Carrier.MOBILE -> 1
                Carrier.TELECOM -> 2
                else -> 0
            }
        )
    }
    var customHost by remember { mutableStateOf("") }
    var spoofHost by remember(activeCarrier) {
        mutableStateOf(
            when (activeCarrier) {
                Carrier.MOBILE -> "pull.free.video.10086.cn"
                Carrier.TELECOM -> "ltetp.tv189.com"
                else -> "m.client.10010.com"
            }
        )
    }
    var isSpoofTesting by remember { mutableStateOf(false) }
    var spoofOutcome by remember { mutableStateOf<String?>(null) }
    var spoofOk by remember { mutableStateOf<Boolean?>(null) }
    var results by remember(selectedGroupIdx) {
        mutableStateOf(HostProbeEngine.PRESET_GROUPS[selectedGroupIdx].hosts.map { HostProbeItemState(host = it) })
    }
    var isBatchRunning by remember { mutableStateOf(false) }
    var sortByLatency by remember { mutableStateOf(true) }
    var copiedTip by remember { mutableStateOf<String?>(null) }

    val bestHost = remember(results) {
        results.filter { !it.isChecking && it.error == null && it.rttMs != null }
            .minByOrNull { it.rttMs!! }
            ?.host
    }
    val displayedResults = remember(results, sortByLatency) {
        if (!sortByLatency) {
            results
        } else {
            results.sortedWith(
                compareBy<HostProbeItemState>(
                    { it.isChecking },
                    { it.rttMs == null },
                    { it.rttMs ?: Int.MAX_VALUE }
                )
            )
        }
    }

    var activeJob by remember { mutableStateOf<Job?>(null) }
    var spoofJob by remember { mutableStateOf<Job?>(null) }
    var probeSeq by remember { mutableIntStateOf(0) }
    val activeCalls = remember { Collections.synchronizedList(mutableListOf<Call>()) }

    fun cancelProbe() {
        probeSeq++
        activeJob?.cancel()
        activeJob = null
        spoofJob?.cancel()
        spoofJob = null
        synchronized(activeCalls) {
            activeCalls.forEach { runCatching { it.cancel() } }
            activeCalls.clear()
        }
        isBatchRunning = false
        isSpoofTesting = false
    }

    fun runBatchProbe(hosts: List<String>) {
        cancelProbe()
        val mySeq = probeSeq
        val uniqueHosts = hosts.map { sanitizeProbeHostInput(it) }.filter { it.isNotBlank() }.distinct()
        if (uniqueHosts.isEmpty()) return
        isBatchRunning = true
        results = uniqueHosts.map { HostProbeItemState(host = it, isChecking = true) }
        activeJob = scope.launch {
            val gate = Semaphore(4)
            try {
                withContext(Dispatchers.IO) {
                    uniqueHosts.mapIndexed { idx, host ->
                        async {
                            val probed = gate.withPermit {
                                HostProbeEngine.probeSingleHost(host, activeCalls)
                            }
                            withContext(Dispatchers.Main) {
                                if (probeSeq == mySeq) {
                                    results = results.toMutableList().also { list ->
                                        if (idx in list.indices) list[idx] = probed
                                    }
                                }
                            }
                        }
                    }.awaitAll()
                }
            } catch (_: CancellationException) {
            } finally {
                if (probeSeq == mySeq) {
                    isBatchRunning = false
                }
            }
        }
    }

    LaunchedEffect(selectedGroupIdx) {
        val groupHosts = HostProbeEngine.PRESET_GROUPS[selectedGroupIdx].hosts
        if (isDirectCellular) {
            cancelProbe()
            results = groupHosts.map { HostProbeItemState(host = it, isChecking = false, hasProbed = false) }
        } else {
            runBatchProbe(groupHosts)
        }
    }

    LaunchedEffect(copiedTip) {
        if (copiedTip != null) {
            delay(1800L)
            copiedTip = null
        }
    }

    DisposableEffect(Unit) {
        onDispose { cancelProbe() }
    }

    val barBg = colors.glassSurfaceStrong.copy(alpha = colors.glassSurfaceStrong.alpha.coerceAtLeast(0.88f))

    Dialog(
        onDismissRequest = {
            cancelProbe()
            onDismiss()
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        ConfigureEdgeToEdgeDialogWindow(allowImeResize = true)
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
                                    cancelProbe()
                                    onDismiss()
                                }
                                .padding(vertical = 6.dp, horizontal = 2.dp)
                        )
                        val anyProbed = results.any { it.hasProbed }
                        Column(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(horizontal = 64.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "免流 Host 探测",
                                color = colors.textPrimary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = copiedTip ?: if (isDirectCellular && !anyProbed && !isBatchRunning) {
                                    "蜂窝防跳保护 · 点右侧开始探测"
                                } else {
                                    "DNS 解析 · TLS 预热 · 响应头"
                                },
                                color = if (copiedTip != null) colors.accentGreen else colors.textSecondary,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            text = when {
                                isBatchRunning -> "探测中"
                                anyProbed -> "全部重测"
                                else -> "开始探测"
                            },
                            color = colors.accentBlue.copy(alpha = if (isBatchRunning) 0.45f else 1f),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .align(Alignment.CenterEnd)
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(enabled = !isBatchRunning) {
                                    val list = (HostBatchParser.parseHosts(customHost) +
                                        HostProbeEngine.PRESET_GROUPS[selectedGroupIdx].hosts).distinct()
                                    runBatchProbe(list)
                                }
                                .padding(vertical = 6.dp, horizontal = 2.dp)
                        )
                    }
                    HorizontalDivider(thickness = 0.5.dp, color = colors.dividerColor)
                }

                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item {
                        Spacer(Modifier.height(4.dp))
                        IosSegmentedControl(
                            items = HostProbeEngine.PRESET_GROUPS.map { it.label },
                            selectedIndex = selectedGroupIdx,
                            onSelect = { selectedGroupIdx = it }
                        )
                    }

                    item {
                        IosGroupedSection(title = "自定义 Host 探测") {
                            IosTextFieldRow(
                                label = "目标域名",
                                value = customHost,
                                onValueChange = { customHost = it },
                                placeholder = "支持域名 / URL / Clash规则 / JSON节点",
                                trailing = {
                                    val parsedCustom = remember(customHost) { HostBatchParser.parseHosts(customHost) }
                                    val canTest = parsedCustom.isNotEmpty() && !isBatchRunning
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(if (canTest) colors.accentBlue else colors.pillTrack)
                                            .clickable(enabled = canTest) {
                                                runBatchProbe(parsedCustom)
                                            }
                                            .padding(horizontal = 10.dp, vertical = 5.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.PlayArrow,
                                                contentDescription = null,
                                                tint = if (canTest) Color.White else colors.textSecondary,
                                                modifier = Modifier.size(14.dp)
                                            )
                                            Text(
                                                text = if (parsedCustom.size > 1) "批量(${parsedCustom.size})" else "探测",
                                                color = if (canTest) Color.White else colors.textSecondary,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                    }
                                }
                            )
                            HorizontalDivider(
                                modifier = Modifier.padding(start = 16.dp),
                                thickness = 0.5.dp,
                                color = colors.dividerColor
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !isBatchRunning) {
                                        val raw = clipboard.getText()?.text.orEmpty()
                                        val batch = HostBatchParser.parseHosts(raw, maxHosts = 30)
                                        if (batch.isEmpty()) {
                                            copiedTip = "剪贴板未识别到有效域名/Host"
                                        } else {
                                            customHost = batch.joinToString(", ")
                                            copiedTip = "已导入并批量探测 ${batch.size} 个 Host"
                                            runBatchProbe(batch)
                                        }
                                    }
                                    .padding(horizontal = 16.dp, vertical = 11.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "粘贴剪贴板批量探测 (最多30个)",
                                    color = colors.accentBlue,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "自动去重",
                                    color = colors.textTertiary,
                                    fontSize = 11.5.sp,
                                    maxLines = 1
                                )
                            }
                        }
                    }

                    item {
                        IosGroupedSection(
                            title = "HTTP 免流伪装头连通实测",
                            footer = "向 HTTP 80 端口发送携带伪装 Host / X-Online-Host 的请求，测试网关或免流脚本对免流混淆头的放行情况。"
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(colors.pillTrack)
                                        .padding(horizontal = 12.dp, vertical = 10.dp)
                                ) {
                                    if (spoofHost.isEmpty()) {
                                        Text(
                                            text = "填入任意免流 Host（如 m.client.10010.com）",
                                            color = colors.textTertiary,
                                            fontSize = 13.5.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    BasicTextField(
                                        value = spoofHost,
                                        onValueChange = { spoofHost = it },
                                        singleLine = true,
                                        textStyle = TextStyle(
                                            color = colors.textPrimary,
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.Medium
                                        ),
                                        cursorBrush = SolidColor(colors.accentBlue),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    val target = remember(spoofHost) { sanitizeProbeHostInput(spoofHost) }
                                    val canRun = target.isNotBlank() && !isSpoofTesting
                                    Text(
                                        text = if (isSpoofTesting) "实测中…" else "发送伪装头实测",
                                        color = Color.White,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(if (canRun) colors.accentGreen else colors.textTertiary)
                                            .clickable(enabled = canRun) {
                                                isSpoofTesting = true
                                                spoofOutcome = null
                                                spoofJob?.cancel()
                                                spoofJob = scope.launch {
                                                    try {
                                                        val (ok, msg) = HostProbeEngine.testHttpSpoofHeader(target, activeCalls)
                                                        spoofOk = ok
                                                        spoofOutcome = msg
                                                    } finally {
                                                        isSpoofTesting = false
                                                    }
                                                }
                                            }
                                            .padding(horizontal = 12.dp, vertical = 6.dp)
                                    )
                                    if (onLaunchSpeedVerify != null) {
                                        Text(
                                            text = "用此Host去测速验跳",
                                            color = colors.accentOrange,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(colors.accentOrange.copy(alpha = 0.14f))
                                                .clickable(enabled = target.isNotBlank()) {
                                                    if (target.isNotBlank()) onLaunchSpeedVerify(target)
                                                }
                                                .padding(horizontal = 12.dp, vertical = 6.dp)
                                        )
                                    }
                                }
                            }
                            if (!spoofOutcome.isNullOrBlank()) {
                                val tint = if (spoofOk == true) colors.accentGreen else colors.accentRed
                                Text(
                                    text = spoofOutcome!!,
                                    color = tint,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(tint.copy(alpha = 0.08f))
                                        .padding(horizontal = 16.dp, vertical = 9.dp)
                                )
                            }
                        }
                    }

                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "探测结果（点按展开详情）",
                                color = colors.textSecondary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f)
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                val exportCandidates = displayedResults
                                    .filter { !it.isChecking && it.error == null && it.rttMs != null }
                                    .sortedBy { it.rttMs }
                                    .take(5)
                                Text(
                                    text = "导出优选",
                                    color = if (exportCandidates.isNotEmpty()) colors.accentGreen else colors.textTertiary,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(colors.accentGreen.copy(alpha = if (exportCandidates.isNotEmpty()) 0.14f else 0.06f))
                                        .clickable(enabled = exportCandidates.isNotEmpty()) {
                                            val exportStr = exportCandidates.joinToString("\n") {
                                                "${it.host} (${it.rttMs}ms · ${it.resolvedIp})"
                                            }
                                            clipboard.setText(AnnotatedString(exportStr))
                                            copiedTip = "已导出 ${exportCandidates.size} 个低延迟 Host"
                                        }
                                        .padding(horizontal = 9.dp, vertical = 3.dp)
                                )
                                Text(
                                    text = if (sortByLatency) "延迟升序 ✓" else "默认顺序",
                                    color = if (sortByLatency) colors.accentBlue else colors.textSecondary,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(colors.accentBlue.copy(alpha = if (sortByLatency) 0.14f else 0.06f))
                                        .clickable { sortByLatency = !sortByLatency }
                                        .padding(horizontal = 9.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }

                    itemsIndexed(displayedResults, key = { _, item -> item.host }) { _, item ->
                        HostProbeResultCard(
                            item = item,
                            isBest = item.host == bestHost,
                            onFillSpoof = {
                                spoofHost = item.host
                                copiedTip = "已填入混淆实测: ${item.host}"
                            },
                            onLaunchSpeedVerify = onLaunchSpeedVerify?.let { cb -> { cb(item.host) } },
                            onCopy = {
                                clipboard.setText(AnnotatedString(item.host))
                                copiedTip = "已复制 ${item.host}"
                            }
                        )
                    }

                    item {
                        Spacer(Modifier.height(bottomInset + 20.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun HostProbeResultCard(
    item: HostProbeItemState,
    isBest: Boolean = false,
    onFillSpoof: () -> Unit = {},
    onLaunchSpeedVerify: (() -> Unit)? = null,
    onCopy: () -> Unit
) {
    val colors = LocalLiquidColors.current
    var expanded by remember { mutableStateOf(false) }
    val latencyColor = when {
        !item.hasProbed && !item.isChecking -> colors.textTertiary
        item.isChecking -> colors.textSecondary
        item.rttMs == null -> colors.accentRed
        item.rttMs < 90 -> colors.accentGreen
        item.rttMs < 240 -> colors.accentOrange
        else -> colors.accentRed
    }

    LiquidGlassCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 16.dp,
        strong = true,
        onClick = { expanded = !expanded }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Dns,
                        contentDescription = null,
                        tint = colors.accentBlue,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(7.dp))
                    Text(
                        text = item.host,
                        color = colors.textPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(8.dp))
                if (item.isChecking) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 1.8.dp,
                        color = colors.accentBlue
                    )
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = if (!item.hasProbed) "待探测" else item.rttMs?.let { "${it} ms" } ?: "超时",
                            color = latencyColor,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            style = TextStyle(fontFeatureSettings = "tnum")
                        )
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable(onClick = onCopy)
                                .padding(4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ContentCopy,
                                contentDescription = "复制",
                                tint = colors.textTertiary,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                    }
                }
            }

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
                    if (!item.isChecking && isBest) {
                        Text(
                            text = "最优",
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(colors.accentGreen)
                                .padding(horizontal = 6.dp, vertical = 1.5.dp)
                        )
                    }
                    if (!item.isChecking && item.httpCode != null) {
                        Text(
                            text = "HTTP ${item.httpCode}",
                            color = colors.accentBlue,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(colors.accentBlue.copy(alpha = 0.12f))
                                .padding(horizontal = 6.dp, vertical = 1.5.dp)
                        )
                    }
                    val ipText = when {
                        item.resolvedIp.isNotBlank() -> item.resolvedIp
                        item.isChecking -> "解析中..."
                        !item.hasProbed -> "待探测 · 可点右侧复制域名"
                        else -> "DNS 失败"
                    }
                    Text(
                        text = ipText,
                        color = colors.textSecondary,
                        fontSize = 11.sp,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                val metaText = when {
                    item.serverHeader.isNotBlank() -> item.serverHeader
                    !item.error.isNullOrBlank() -> item.error
                    else -> ""
                }
                if (metaText.isNotBlank()) {
                    Text(
                        text = metaText,
                        color = if (item.error != null && item.rttMs == null) colors.accentRed else colors.textTertiary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .padding(start = 8.dp)
                            .widthIn(max = 92.dp)
                    )
                }
            }

            AnimatedVisibility(visible = expanded && !item.isChecking) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.pillTrack)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (item.tlsVersion.isNotBlank() || item.cdnHint.isNotBlank()) {
                        Text(
                            text = listOfNotNull(
                                item.tlsVersion.takeIf { it.isNotBlank() }?.let { "协议 $it" },
                                item.cdnHint.takeIf { it.isNotBlank() }?.let { "CDN $it" }
                            ).joinToString(" · "),
                            color = colors.textPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    if (item.allIps.isNotEmpty()) {
                        Text(
                            text = "全部解析 IP: ${item.allIps.joinToString(", ")}",
                            color = colors.textSecondary,
                            fontSize = 10.5.sp,
                            style = TextStyle(fontFeatureSettings = "tnum")
                        )
                    }
                    if (item.responseHeadersSummary.isNotBlank()) {
                        Text(
                            text = item.responseHeadersSummary,
                            color = colors.textTertiary,
                            fontSize = 10.5.sp,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(
                        modifier = Modifier.padding(top = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "复制 Host",
                            color = colors.accentBlue,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(colors.accentBlue.copy(alpha = 0.12f))
                                .clickable(onClick = onCopy)
                                .padding(horizontal = 9.dp, vertical = 4.dp)
                        )
                        Text(
                            text = "填入伪装实测",
                            color = colors.accentGreen,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(colors.accentGreen.copy(alpha = 0.12f))
                                .clickable(onClick = onFillSpoof)
                                .padding(horizontal = 9.dp, vertical = 4.dp)
                        )
                        if (onLaunchSpeedVerify != null) {
                            Text(
                                text = "去测速验跳",
                                color = colors.accentOrange,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(colors.accentOrange.copy(alpha = 0.14f))
                                    .clickable(onClick = onLaunchSpeedVerify)
                                    .padding(horizontal = 9.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
