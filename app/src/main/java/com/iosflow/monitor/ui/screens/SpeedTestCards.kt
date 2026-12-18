package com.iosflow.monitor.ui.screens

import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.iosflow.monitor.data.FlowCalculator
import com.iosflow.monitor.network.IpEndpointInfo
import com.iosflow.monitor.network.NetworkInspectResult
import com.iosflow.monitor.network.SpeedStage
import com.iosflow.monitor.ui.components.LiquidGlassCard
import com.iosflow.monitor.ui.theme.LocalLiquidColors
import java.util.Locale

@Composable
internal fun CompactExitIpSummaryRow(
    state: NetworkInspectResult,
    maskIpEnabled: Boolean,
    onOpenIpTab: () -> Unit
) {
    val colors = LocalLiquidColors.current
    val domIp = state.domestic.ip
    val ovsIp = state.overseas.ip
    val summaryText = when {
        state.isDeferredCellularGuard -> "出口 IP 检测已按需待命 · 点此查看双出口与分流"
        state.isLoading && domIp.isBlank() && ovsIp.isBlank() -> "正在后台检测国内/海外双出口 IP..."
        domIp.isNotBlank() && ovsIp.isNotBlank() && domIp != ovsIp -> {
            val d = if (maskIpEnabled) FlowCalculator.maskIpForShare(domIp) else domIp
            val o = if (maskIpEnabled) FlowCalculator.maskIpForShare(ovsIp) else ovsIp
            "分流正常 · 国内 $d / 代理 $o"
        }
        domIp.isNotBlank() -> {
            val d = if (maskIpEnabled) FlowCalculator.maskIpForShare(domIp) else domIp
            "出口 IP $d ${state.domestic.location}".trim()
        }
        ovsIp.isNotBlank() -> {
            val o = if (maskIpEnabled) FlowCalculator.maskIpForShare(ovsIp) else ovsIp
            "代理出口 $o ${state.overseas.location}".trim()
        }
        else -> "点此查看双出口 IP 与切 IP 工具"
    }

    LiquidGlassCard(
        cornerRadius = 14.dp,
        strong = false,
        onClick = onOpenIpTab
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Public,
                    contentDescription = null,
                    tint = colors.accentBlue,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = summaryText,
                    color = colors.textPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = colors.textTertiary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
internal fun LiveSpeedometerCard(
    stage: SpeedStage,
    isRunning: Boolean,
    activeColor: Color,
    isDownloadOnlyPreset: Boolean,
    errorMsg: String?,
    downloadMbps: Double,
    uploadMbps: Double,
    peakMbps: Double,
    pingMs: Double,
    jitterMs: Double,
    liveMbpsProvider: () -> Double,
    progressProvider: () -> Float,
    totalUsedBytesProvider: () -> Long
) {
    val colors = LocalLiquidColors.current
    val liveMbps = liveMbpsProvider()
    val progress = progressProvider()
    val totalUsedBytes = totalUsedBytesProvider()

    LiquidGlassCard(cornerRadius = 22.dp, strong = true) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier.size(136.dp),
                contentAlignment = Alignment.Center
            ) {
                val trackColor = colors.dividerColor.copy(alpha = 0.45f)
                val sweep = (progress.coerceIn(0f, 1f)) * 270f
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val strokeW = 12.dp.toPx()
                    val inset = strokeW / 2f
                    val arcSize = Size(size.width - strokeW, size.height - strokeW)
                    drawArc(
                        color = trackColor,
                        startAngle = 135f,
                        sweepAngle = 270f,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = arcSize,
                        style = Stroke(width = strokeW, cap = StrokeCap.Round)
                    )
                    if (sweep > 0.5f) {
                        drawArc(
                            color = activeColor,
                            startAngle = 135f,
                            sweepAngle = sweep,
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = arcSize,
                            style = Stroke(width = strokeW, cap = StrokeCap.Round)
                        )
                    }
                }

                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    val bigVal = if (stage == SpeedStage.DOWNLOAD || stage == SpeedStage.UPLOAD) {
                        liveMbps
                    } else {
                        downloadMbps
                    }
                    Text(
                        text = String.format(Locale.US, "%.1f", bigVal),
                        color = colors.textPrimary,
                        fontSize = 34.sp,
                        fontWeight = FontWeight.Bold,
                        style = TextStyle(fontFeatureSettings = "tnum")
                    )
                    Text(
                        text = "Mbps (${String.format(Locale.US, "%.1f", bigVal / 8.0)} MB/s)",
                        color = colors.textSecondary,
                        fontSize = 11.5.sp,
                        style = TextStyle(fontFeatureSettings = "tnum")
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            val isDownloadOnlyStage = stage == SpeedStage.DONE && isDownloadOnlyPreset
            Text(
                text = if (isDownloadOnlyStage) "测速完成 · 仅下行验跳" else stage.label,
                color = activeColor,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!errorMsg.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = errorMsg,
                    color = colors.accentRed,
                    fontSize = 12.sp
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SpeedMetricTile(
                    label = "下行速率",
                    value = if (downloadMbps > 0.0) "${String.format(Locale.US, "%.1f", downloadMbps)} Mbps" else "--",
                    sub = if (downloadMbps > 0.0) "${String.format(Locale.US, "%.2f", downloadMbps / 8.0)} MB/s" else "",
                    accent = colors.accentBlue,
                    modifier = Modifier.weight(1f)
                )
                SpeedMetricTile(
                    label = "上行速率",
                    value = when {
                        isDownloadOnlyPreset && (stage == SpeedStage.DONE || isRunning) -> "仅下行验跳"
                        uploadMbps > 0.0 -> "${String.format(Locale.US, "%.1f", uploadMbps)} Mbps"
                        else -> "--"
                    },
                    sub = if (uploadMbps > 0.0) "${String.format(Locale.US, "%.2f", uploadMbps / 8.0)} MB/s" else "",
                    accent = colors.accentGreen,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SpeedMetricTile(
                    label = "延迟 / 抖动",
                    value = if (pingMs > 0.0) "${pingMs.toInt()} ms" else "--",
                    sub = if (jitterMs > 0.0) "抖动 ${String.format(Locale.US, "%.1f", jitterMs)} ms" else "",
                    accent = colors.accentOrange,
                    modifier = Modifier.weight(1f)
                )
                SpeedMetricTile(
                    label = "峰值 / 耗流",
                    value = if (peakMbps > 0.0) "${String.format(Locale.US, "%.1f", peakMbps)} Mbps" else "--",
                    sub = if (totalUsedBytes > 0L) {
                        "消耗 ${String.format(Locale.US, "%.1f", totalUsedBytes / (1024.0 * 1024.0))} MB"
                    } else "",
                    accent = colors.textPrimary,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
internal fun NetworkIpDashboardCard(
    state: NetworkInspectResult,
    copiedTip: String?,
    maskIpEnabled: Boolean,
    isSwitchingIp: Boolean,
    switchIpNotice: String?,
    onToggleMaskIp: () -> Unit,
    onSwitchIp: () -> Unit,
    onRefresh: () -> Unit,
    onCopyEndpoint: (String, IpEndpointInfo) -> Unit
) {
    val colors = LocalLiquidColors.current

    val routeBadge = remember(state) {
        val dom = state.domestic
        val ovs = state.overseas
        when {
            state.isDeferredCellularGuard ->
                "蜂窝直连防跳保护 · 点右上「刷新IP」按需检测" to colors.accentOrange
            state.isLoading && dom.ip.isBlank() && ovs.ip.isBlank() ->
                "正在检测出口线路..." to colors.textSecondary
            dom.ip.isNotBlank() && ovs.ip.isNotBlank() && dom.ip != ovs.ip && dom.isChinaIp == true ->
                "分流代理 · 国内直连 / 国外走代理" to colors.accentBlue
            dom.ip.isNotBlank() && dom.ip == ovs.ip && dom.isChinaIp == true ->
                "全局直连 · 未开启海外分流" to colors.accentGreen
            dom.isChinaIp == false ->
                "全局代理 · 国内流量亦经代理(注意跳点)" to colors.accentOrange
            ovs.ip.isNotBlank() && dom.ip.isBlank() ->
                "海外/代理连通 · 国内接口超时" to colors.accentOrange
            dom.ip.isNotBlank() && ovs.ip.isBlank() ->
                "纯国内直连 · 国际出口不可达" to colors.accentGreen
            else ->
                "网络异常 · 请检查网络连接" to colors.accentRed
        }
    }

    LiquidGlassCard(cornerRadius = 18.dp, strong = true) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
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
                    Text(
                        text = "出口 IP 与分流诊断",
                        color = colors.textPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!copiedTip.isNullOrBlank()) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = copiedTip,
                            color = colors.accentGreen,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(colors.accentGreen.copy(alpha = 0.14f))
                                .padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        text = if (maskIpEnabled) "显IP" else "隐IP",
                        color = if (maskIpEnabled) colors.accentGreen else colors.textSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (maskIpEnabled) colors.accentGreen.copy(alpha = 0.16f) else colors.pillTrack)
                            .clickable(onClick = onToggleMaskIp)
                            .padding(horizontal = 7.dp, vertical = 4.dp)
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(colors.accentOrange.copy(alpha = 0.14f))
                            .clickable(enabled = !isSwitchingIp && !state.isLoading, onClick = onSwitchIp)
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        if (isSwitchingIp) {
                            CircularProgressIndicator(
                                color = colors.accentOrange,
                                strokeWidth = 1.6.dp,
                                modifier = Modifier.size(12.dp)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.SwapHoriz,
                                contentDescription = "切IP",
                                tint = colors.accentOrange,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                        Spacer(Modifier.width(3.dp))
                        Text(
                            text = if (isSwitchingIp) "切换中" else "切IP",
                            color = colors.accentOrange,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(colors.accentBlue.copy(alpha = 0.12f))
                            .clickable(enabled = !state.isLoading, onClick = onRefresh)
                            .padding(horizontal = 9.dp, vertical = 4.dp)
                    ) {
                        if (state.isLoading) {
                            CircularProgressIndicator(
                                color = colors.accentBlue,
                                strokeWidth = 1.6.dp,
                                modifier = Modifier.size(12.dp)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "刷新IP",
                                tint = colors.accentBlue,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (state.isLoading) "检测中" else "刷新IP",
                            color = colors.accentBlue,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            if (!switchIpNotice.isNullOrBlank()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.accentOrange.copy(alpha = if (colors.isDark) 0.18f else 0.10f))
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = switchIpNotice,
                        color = colors.accentOrange,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(routeBadge.second.copy(alpha = if (colors.isDark) 0.16f else 0.10f))
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text(
                    text = routeBadge.first,
                    color = routeBadge.second,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                IpExitTile(
                    title = "国内直连出口",
                    iconTint = colors.accentGreen,
                    isGlobalIcon = false,
                    info = state.domestic,
                    maskIpEnabled = maskIpEnabled,
                    isLoading = state.isLoading,
                    isDeferred = state.isDeferredCellularGuard,
                    modifier = Modifier.weight(1f),
                    onClick = { onCopyEndpoint("国内IP", state.domestic) }
                )
                IpExitTile(
                    title = "国外 / 代理出口",
                    iconTint = colors.accentBlue,
                    isGlobalIcon = true,
                    info = state.overseas,
                    maskIpEnabled = maskIpEnabled,
                    isLoading = state.isLoading,
                    isDeferred = state.isDeferredCellularGuard,
                    modifier = Modifier.weight(1f),
                    onClick = { onCopyEndpoint("国外IP", state.overseas) }
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.pillTrack)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = "本机网卡 IP", color = colors.textSecondary, fontSize = 11.sp)
                    Text(
                        text = if (maskIpEnabled && state.localIpSummary.isNotBlank() && state.localIpSummary != "-") {
                            "已脱敏隐藏"
                        } else {
                            state.localIpSummary
                        },
                        color = colors.textPrimary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 8.dp)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = "CF 边缘节点", color = colors.textSecondary, fontSize = 11.sp)
                    Text(
                        text = state.cfEdgeSummary,
                        color = colors.textPrimary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 8.dp)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = "IPv6 协议支持", color = colors.textSecondary, fontSize = 11.sp)
                    Text(
                        text = if (maskIpEnabled && state.ipv6Summary.contains(":")) {
                            "已启用 (地址已脱敏)"
                        } else {
                            state.ipv6Summary
                        },
                        color = if (state.ipv6Summary.startsWith("已启用")) colors.accentGreen else colors.textSecondary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 8.dp)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                state.latencyTargets.forEach { (name, rtt) ->
                    val rttColor = when {
                        rtt == null -> colors.textTertiary
                        rtt < 90 -> colors.accentGreen
                        rtt < 250 -> colors.accentOrange
                        else -> colors.accentRed
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(9.dp))
                            .background(colors.pillTrack)
                            .padding(vertical = 6.dp, horizontal = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(text = name, color = colors.textSecondary, fontSize = 11.sp, maxLines = 1)
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = rtt?.let { "${it} ms" } ?: when {
                                state.isLoading -> "..."
                                state.isDeferredCellularGuard -> "待测"
                                else -> "超时"
                            },
                            color = rttColor,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun IpExitTile(
    title: String,
    iconTint: Color,
    isGlobalIcon: Boolean,
    info: IpEndpointInfo,
    maskIpEnabled: Boolean,
    isLoading: Boolean,
    isDeferred: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = LocalLiquidColors.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(colors.pillTrack)
            .clickable(enabled = info.ip.isNotBlank(), onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (isGlobalIcon) Icons.Rounded.Public else Icons.Rounded.Language,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(13.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = title,
                    color = colors.textSecondary,
                    fontSize = 11.sp,
                    maxLines = 1
                )
            }
            if (info.ip.isNotBlank()) {
                Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = "复制IP",
                    tint = colors.textTertiary,
                    modifier = Modifier.size(11.dp)
                )
            }
        }

        Text(
            text = when {
                info.ip.isNotBlank() -> if (maskIpEnabled) FlowCalculator.maskIpForShare(info.ip) else info.ip
                isLoading -> "查询中..."
                else -> info.error ?: "不可达"
            },
            color = if (info.ip.isNotBlank()) colors.textPrimary else colors.textTertiary,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Bold,
            style = TextStyle(fontFeatureSettings = "tnum"),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        val subLine = buildString {
            if (info.location.isNotBlank()) append(info.location)
            if (info.ispOrAsn.isNotBlank()) {
                if (isNotEmpty()) append(" · ")
                append(info.ispOrAsn)
            }
            if (isEmpty() && info.rttMs != null) {
                append("${info.rttMs} ms")
            }
        }
        Text(
            text = subLine.ifBlank {
                when {
                    isLoading -> "等待响应"
                    isDeferred -> "点右上刷新IP"
                    else -> "点击刷新重试"
                }
            },
            color = colors.textSecondary,
            fontSize = 11.sp,
            lineHeight = 14.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun SpeedMetricTile(
    label: String,
    value: String,
    sub: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    val colors = LocalLiquidColors.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(colors.pillTrack)
            .padding(horizontal = 12.dp, vertical = 10.dp)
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
            color = accent,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            style = TextStyle(fontFeatureSettings = "tnum"),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (sub.isNotBlank()) {
            Spacer(modifier = Modifier.height(1.dp))
            Text(
                text = sub,
                color = colors.textTertiary,
                fontSize = 11.sp,
                style = TextStyle(fontFeatureSettings = "tnum"),
                maxLines = 1
            )
        }
    }
}
