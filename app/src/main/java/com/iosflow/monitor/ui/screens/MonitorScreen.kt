package com.iosflow.monitor.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.CenterFocusWeak
import androidx.compose.material.icons.rounded.Dock
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.ViewAgenda
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.iosflow.monitor.data.FlowCalculator
import com.iosflow.monitor.data.FlowStorage
import com.iosflow.monitor.data.OverlayTemplateEngine
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.model.FlowDiff
import com.iosflow.monitor.model.FlowSnapshot
import com.iosflow.monitor.model.MonitorSettings
import com.iosflow.monitor.ui.components.formatTimeClock
import com.iosflow.monitor.ui.components.IosGroupedSection
import com.iosflow.monitor.ui.components.IosRow
import com.iosflow.monitor.ui.components.IosRowDivider
import com.iosflow.monitor.ui.components.IosSegmentedControl
import com.iosflow.monitor.ui.components.IosSwitch
import com.iosflow.monitor.ui.components.IosTextFieldRow
import com.iosflow.monitor.ui.components.LiquidGlassCard
import com.iosflow.monitor.ui.components.LiquidPillButton
import com.iosflow.monitor.ui.theme.LocalLiquidColors
import com.iosflow.monitor.ui.theme.ThemeBitmapLoader
import com.iosflow.monitor.ui.theme.rememberAdaptiveNavInset
import com.iosflow.monitor.ui.theme.rememberAdaptiveTopInset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val AppleBlue = Color(0xFF007AFF)
private val AppleGreen = Color(0xFF34C759)
private val AppleIndigo = Color(0xFF5856D6)
private val AppleOrange = Color(0xFFFF9500)
private val AppleRed = Color(0xFFFF3B30)
private val AppleGray = Color(0xFF8E8E93)

@Composable
fun MonitorScreen(
    settings: MonitorSettings,
    isOverlayRunning: Boolean,
    hasOverlayPermission: Boolean,
    activeAccount: CarrierAccount? = null,
    latestSnapshot: FlowSnapshot? = null,
    flowDiff: FlowDiff? = null,
    pollCount: Int = 0,
    onToggleOverlay: () -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onUpdateSettings: ((MonitorSettings) -> MonitorSettings) -> Unit,
    onResetOverlayPosition: () -> Unit,
    onOpenOverlayStudio: () -> Unit = {},
    onOpenAlertSettings: () -> Unit = {}
) {
    val colors = LocalLiquidColors.current
    val topInset = rememberAdaptiveTopInset()
    val navBottom = rememberAdaptiveNavInset()
    val context = LocalContext.current
    val bgRevision by remember(context) { FlowStorage.getInstance(context).themeBgRevision }.collectAsStateWithLifecycle()
    val hasMascotSlot = ThemeBitmapLoader.hasActiveMascotSlot(settings)
    var previewBgBitmap by remember(
        settings.overlayBgImageEnabled,
        settings.themePackId,
        settings.activeBgSource,
        bgRevision
    ) {
        mutableStateOf(
            if (settings.overlayBgImageEnabled) {
                ThemeBitmapLoader.getCachedBackgroundImageBitmap(settings, bgRevision, 360)
            } else null
        )
    }
    var previewStickerBitmap by remember(
        settings.mascotStickerEnabled,
        settings.customStickerUsed,
        settings.themePackId,
        settings.activeBgSource,
        bgRevision
    ) {
        mutableStateOf(
            ThemeBitmapLoader.getCachedStickerImageBitmap(settings, bgRevision, 128)
        )
    }

    LaunchedEffect(
        settings.overlayBgImageEnabled,
        settings.mascotStickerEnabled,
        settings.customStickerUsed,
        settings.themePackId,
        settings.activeBgSource,
        bgRevision
    ) {
        val needBg = settings.overlayBgImageEnabled && previewBgBitmap == null
        val needSticker = settings.mascotStickerEnabled && previewStickerBitmap == null
        if (needBg || needSticker) {
            withContext(Dispatchers.Default) {
                if (needBg) {
                    previewBgBitmap = ThemeBitmapLoader.loadActiveBackgroundImageBitmap(context, settings, 360)
                }
                if (needSticker) {
                    previewStickerBitmap = ThemeBitmapLoader.loadActiveStickerImageBitmap(context, settings, 128)
                }
            }
        }
    }

    var intervalText by remember {
        mutableStateOf(settings.refreshIntervalSec.toString())
    }
    var showCustomIntervalInput by remember {
        mutableStateOf(settings.refreshIntervalSec !in listOf(5, 15, 30, 60))
    }
    var showDisplayDetails by remember { mutableStateOf(false) }

    LaunchedEffect(settings.refreshIntervalSec) {
        if (intervalText.toIntOrNull() != settings.refreshIntervalSec) {
            intervalText = settings.refreshIntervalSec.toString()
        }
        if (settings.refreshIntervalSec !in listOf(5, 15, 30, 60)) {
            showCustomIntervalInput = true
        }
    }

    val isTransparentCustomHud = settings.customOverlayTextEnabled && run {
        val parsedArgb = OverlayTemplateEngine.parseHexColorArgb(
            settings.overlayBgColorHex,
            0xEB101216.toInt()
        ) ?: 0xEB101216.toInt()
        ((parsedArgb ushr 24) and 0xFF) < 0x55
    }
    val wallpaperBrush = remember(colors.isDark, isTransparentCustomHud) {
        if (colors.isDark || isTransparentCustomHud) {
            Brush.linearGradient(
                colors = listOf(
                    Color(0xFF0E1B36),
                    Color(0xFF1A173B),
                    Color(0xFF0C2338)
                )
            )
        } else {
            Brush.linearGradient(
                colors = listOf(
                    Color(0xFFDCE8FF),
                    Color(0xFFEBE4FF),
                    Color(0xFFD6F1FF)
                )
            )
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = topInset + 14.dp,
            bottom = navBottom + 96.dp
        ),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Text(
                text = "监控",
                color = colors.textPrimary,
                fontSize = 34.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.8).sp,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
            )
        }

        // Authentic 1TS + Dynamic Island Preview Stage
        item {
            val stageShape = RoundedCornerShape(20.dp)
            val islandShape = RoundedCornerShape(if (settings.compactOverlay) 20.dp else 14.dp)

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 168.dp)
                    .shadow(
                        elevation = if (colors.isDark) 14.dp else 8.dp,
                        shape = stageShape,
                        ambientColor = Color.Black.copy(alpha = if (colors.isDark) 0.45f else 0.10f),
                        spotColor = Color.Black.copy(alpha = if (colors.isDark) 0.45f else 0.10f)
                    )
                    .clip(stageShape)
                    .background(wallpaperBrush, stageShape)
                    .border(
                        width = 0.6.dp,
                        color = if (colors.isDark) Color(0x29FFFFFF) else Color(0xCCFFFFFF),
                        shape = stageShape
                    )
                    .clickable {
                        onUpdateSettings { it.copy(compactOverlay = !it.compactOverlay) }
                    }
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // 1TS Floating Window / Compact Dynamic Island Capsule
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 114.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        if (settings.customOverlayTextEnabled) {
                            CustomOverlayComposePreview(
                                settings = settings,
                                activeAccount = activeAccount,
                                latestSnapshot = latestSnapshot,
                                flowDiff = flowDiff,
                                pollCount = pollCount,
                                isCompactState = false,
                                modifier = Modifier.fillMaxWidth(0.90f)
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .animateContentSize(
                                        animationSpec = spring(
                                            dampingRatio = Spring.DampingRatioNoBouncy,
                                            stiffness = Spring.StiffnessMediumLow
                                        )
                                    )
                                    .shadow(
                                        elevation = 14.dp,
                                        shape = islandShape,
                                        ambientColor = Color.Black.copy(alpha = 0.55f),
                                        spotColor = Color.Black.copy(alpha = 0.55f)
                                    )
                                    .alpha((settings.overlayAlphaPermille / 1000f).coerceIn(0.55f, 1f))
                                    .clip(islandShape)
                                    .background(
                                        if (settings.compactOverlay) Color(0xF2000000) else Color(0xEB101216),
                                        islandShape
                                    )
                                    .border(
                                        width = 0.6.dp,
                                        color = Color(0x2EFFFFFF),
                                        shape = islandShape
                                    )
                            ) {
                                val activePreviewBg = previewBgBitmap
                                if (settings.overlayBgImageEnabled && activePreviewBg != null) {
                                    Image(
                                        bitmap = activePreviewBg,
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        alpha = (settings.overlayBgImageAlphaPermille / 1000f).coerceIn(0.10f, 0.85f),
                                        modifier = Modifier.matchParentSize()
                                    )
                                    Box(
                                        modifier = Modifier
                                            .matchParentSize()
                                            .background(Color(0x33000000))
                                    )
                                }
                                Row(
                                    modifier = Modifier.padding(
                                        horizontal = if (settings.compactOverlay) 10.dp else 12.dp,
                                        vertical = if (settings.compactOverlay) 5.dp else 8.dp
                                    ),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    val activePreviewSticker = previewStickerBitmap
                                    if (settings.mascotStickerEnabled && (activePreviewSticker != null || hasMascotSlot)) {
                                        if (activePreviewSticker != null) {
                                            Image(
                                                bitmap = activePreviewSticker,
                                                contentDescription = null,
                                                contentScale = if (settings.customStickerUsed) ContentScale.Fit else ContentScale.Crop,
                                                modifier = Modifier
                                                    .size(24.dp)
                                                    .clip(RoundedCornerShape(7.dp))
                                            )
                                        } else {
                                            Box(
                                                modifier = Modifier
                                                    .size(24.dp)
                                                    .clip(RoundedCornerShape(7.dp))
                                                    .background(Color.White.copy(alpha = 0.08f))
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(8.dp))
                                    }
                                    Column(horizontalAlignment = Alignment.Start) {
                                val previewCarrier = latestSnapshot?.carrier ?: activeAccount?.carrier
                                val dotColor = when (previewCarrier) {
                                    Carrier.UNICOM -> Color(0xFFFF5E3A)
                                    Carrier.TELECOM -> Color(0xFF0A84FF)
                                    else -> Color(0xFF30D158)
                                }
                                val previewQuota = latestSnapshot?.let { FlowCalculator.resolvePrimaryQuotaDisplay(it) }
                                val liveRemainStr = previewQuota?.valueText ?: "2539.8G"
                                val liveJumpMb = flowDiff?.jumpFromBaselineMb ?: 0.0
                                val pubDeltaPreview = if (settings.includePublicFreeInDelta) {
                                    flowDiff?.publicFreeDeltaFromBaselineMb ?: 0.0
                                } else 0.0
                                val liveFreeMb = if (latestSnapshot != null) {
                                    ((flowDiff?.directDeltaFromBaselineMb ?: 0.0) + pubDeltaPreview).coerceAtLeast(0.0)
                                } else 18_600.0
                                val livePollNum = if (latestSnapshot != null) pollCount.coerceAtLeast(1) else 12
                                val liveJumpTextColor = if (liveJumpMb > 0.01) Color(0xFFFF9F0A) else Color(0xFF30D158)
                                val liveJumpBgColor = if (liveJumpMb > 0.01) Color(0x29FF9F0A) else Color(0x2430D158)

                                if (settings.compactOverlay) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(6.dp)
                                                .clip(CircleShape)
                                                .background(dotColor)
                                        )
                                        Text(
                                            text = if (previewQuota != null) {
                                                "${if (previewQuota.label == "通余") "剩" else "用"}:${previewQuota.valueText}"
                                            } else {
                                                "剩:$liveRemainStr"
                                            },
                                            color = if (previewQuota?.isDepleted == true) Color(0xFFFF6961) else Color.White,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            style = TextStyle(fontFeatureSettings = "tnum"),
                                            maxLines = 1
                                        )
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(liveJumpBgColor)
                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                text = "跳:${FlowCalculator.formatCompactMb(liveJumpMb)}",
                                                color = liveJumpTextColor,
                                                fontSize = 10.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                style = TextStyle(fontFeatureSettings = "tnum"),
                                                maxLines = 1
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(Color(0x2464D2FF))
                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                        ) {
                                            val previewExtra = buildString {
                                                append("免:")
                                                append(if (latestSnapshot != null) FlowCalculator.formatCompactMb(liveFreeMb) else "18.6G")
                                                if (settings.showOverlayNetSpeed) append(" ↓1.2M")
                                                if (settings.showOverlayPollCount) append(" #$livePollNum")
                                            }
                                            Text(
                                                text = previewExtra,
                                                color = Color(0xFF64D2FF),
                                                fontSize = 10.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                style = TextStyle(fontFeatureSettings = "tnum"),
                                                maxLines = 1
                                            )
                                        }
                                    }
                                } else {
                                    val cardHeader = latestSnapshot?.let { snap ->
                                        val rawTitle = activeAccount?.name?.ifBlank { snap.packageName } ?: snap.packageName
                                        "${snap.carrier.shortName} · ${com.iosflow.monitor.network.RedactedLogFormatter.redact(rawTitle)}"
                                    } ?: "联通 · 王卡免流"
                                    val cardClock = if (latestSnapshot != null && latestSnapshot.queryTimeMillis > 0L) {
                                        formatTimeClock(latestSnapshot.queryTimeMillis)
                                    } else {
                                        "18:55:12"
                                    }
                                    val cardTotalUsed = latestSnapshot?.let { FlowCalculator.formatCompactMb(it.totalUsedMb) } ?: "59.86G"
                                    val cardMonthFree = latestSnapshot?.let { FlowCalculator.formatCompactMb(it.directUsedMb + it.publicFreeUsedMb) } ?: "18.63G"
                                    val cardDomUsed = latestSnapshot?.let { FlowCalculator.formatCompactMb(it.domesticUsedMb) } ?: "41.23G"
                                    val cardDomRemain = latestSnapshot?.let { FlowCalculator.formatCompactMb(it.domesticRemainMb) } ?: "30.00G"
                                    val cardFreeDelta = if (latestSnapshot != null) FlowCalculator.formatCompactMb(liveFreeMb) else "12.40M"

                                    Column(modifier = Modifier.width(210.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Row(
                                                modifier = Modifier.weight(1f),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(7.dp)
                                                        .clip(CircleShape)
                                                        .background(dotColor)
                                                )
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text(
                                                    text = cardHeader,
                                                    color = Color.White,
                                                    fontSize = 11.5.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = cardClock,
                                                color = Color(0xFF9AA7BD),
                                                fontSize = 10.5.sp,
                                                style = TextStyle(fontFeatureSettings = "tnum"),
                                                maxLines = 1
                                            )
                                        }
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(0.6.dp)
                                                .background(Color(0x24FFFFFF))
                                        )
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Row(modifier = Modifier.fillMaxWidth()) {
                                            Text("月用 $cardTotalUsed", color = Color(0xFFE5E7EB), fontSize = 11.sp, modifier = Modifier.weight(1f), style = TextStyle(fontFeatureSettings = "tnum"))
                                            Text("月免 $cardMonthFree", color = Color(0xFFFF9EC6), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), style = TextStyle(fontFeatureSettings = "tnum"))
                                        }
                                        Row(modifier = Modifier.fillMaxWidth()) {
                                            Text("通用 $cardDomUsed", color = Color(0xFFE5E7EB), fontSize = 11.sp, modifier = Modifier.weight(1f), style = TextStyle(fontFeatureSettings = "tnum"))
                                            val isUncappedPreviewDom = previewQuota != null && previewQuota.label == "通用" && !previewQuota.isDepleted
                                            Text(
                                                if (isUncappedPreviewDom) "通余 不限量" else "通余 $cardDomRemain",
                                                color = if (previewQuota?.isDepleted == true) Color(0xFFFF6961) else Color(0xFF87CEFA),
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.weight(1f),
                                                style = TextStyle(fontFeatureSettings = "tnum")
                                            )
                                        }
                                        Row(modifier = Modifier.fillMaxWidth()) {
                                            Text("跳点 ${FlowCalculator.formatCompactMb(liveJumpMb)}", color = liveJumpTextColor, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), style = TextStyle(fontFeatureSettings = "tnum"))
                                            Text("本免 $cardFreeDelta", color = Color(0xFF30D158), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), style = TextStyle(fontFeatureSettings = "tnum"))
                                        }
                                        if (settings.showOverlayNetSpeed || settings.showOverlayPollCount) {
                                            Spacer(modifier = Modifier.height(3.dp))
                                            val previewSub = buildString {
                                                if (settings.showOverlayNetSpeed) append("↓1.2M/s ↑180K/s")
                                                if (settings.showOverlayPollCount) {
                                                    if (isNotEmpty()) append(" · ")
                                                    append("第${livePollNum}次查询")
                                                }
                                            }
                                            Text(
                                                text = previewSub,
                                                color = Color(0xFF9AA7BD),
                                                fontSize = 10.sp,
                                                style = TextStyle(fontFeatureSettings = "tnum")
                                            )
                                        }
                                    }
                                }
                                }
                            }
                        }
                        }
                    }

                    // Crisp status caption below capsule
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(if (isOverlayRunning) AppleGreen else colors.textTertiary)
                        )
                        val stateLabel = if (isOverlayRunning) "运行中" else "未开启"
                        val touchLabel = if (settings.touchThrough) " · 穿透锁定" else ""
                        val modeLabel = when {
                            settings.customOverlayTextEnabled -> "自定义文案模板"
                            settings.compactOverlay -> "精简胶囊(剩/跳/免)"
                            else -> "1TS多行免流卡片"
                        }
                        Text(
                            text = if (settings.customOverlayTextEnabled) {
                                "$stateLabel$touchLabel · $modeLabel"
                            } else {
                                "$stateLabel$touchLabel · $modeLabel · 点击切换"
                            },
                            color = colors.textSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // Overlay permission warning if required by current display mode and not granted
        if (!hasOverlayPermission && settings.requiresOverlayPermission) {
            item {
                LiquidGlassCard(cornerRadius = 20.dp) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(AppleOrange),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.WarningAmber,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "桌面悬浮窗需要上层显示权限",
                                    color = colors.textPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "可授权开启桌面悬浮窗，或直接切换为免权限「仅状态栏通知」模式",
                                    color = colors.textSecondary,
                                    fontSize = 12.sp
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)
                        ) {
                            LiquidPillButton(
                                text = "仅用状态栏",
                                tint = AppleBlue,
                                filled = false,
                                onClick = {
                                    onUpdateSettings {
                                        it.copy(monitorDisplayMode = MonitorSettings.DISPLAY_STATUS_NOTIFICATION_ONLY)
                                    }
                                }
                            )
                            LiquidPillButton(
                                text = "去授权悬浮",
                                tint = AppleOrange,
                                filled = true,
                                onClick = onRequestOverlayPermission
                            )
                        }
                    }
                }
            }
        }

        // Card 1: 核心控制、展示渠道与状态栏指标
        item {
            IosGroupedSection(
                title = "核心控制与展示位置",
                footer = "支持桌面悬浮窗、顶部状态栏实时数值图标与通知中心四宫格流量仪表盘自由组合；「仅状态栏通知」免悬浮权限且零遮挡。若 OPPO/一加/小米状态栏仅显示彩色应用图标，可在系统「通知与状态栏 → 状态栏图标」开启黑白/经典图标样式。"
            ) {
                val displayModeSummary = when (settings.monitorDisplayMode) {
                    MonitorSettings.DISPLAY_STATUS_NOTIFICATION_ONLY -> "仅状态栏与通知中心（免悬浮权限 · 零遮挡）"
                    MonitorSettings.DISPLAY_OVERLAY_ONLY -> "仅桌面悬浮窗（隐藏状态栏图标）"
                    else -> "桌面悬浮窗 + 状态栏与通知中心"
                }
                IosRow(
                    icon = Icons.Rounded.PictureInPictureAlt,
                    iconTint = AppleBlue,
                    title = "实时流量监控",
                    subtitle = when {
                        !hasOverlayPermission && settings.requiresOverlayPermission -> "需先授予悬浮窗权限，或切换下方「仅状态栏通知」"
                        isOverlayRunning -> "运行中 · $displayModeSummary"
                        else -> "已关闭 · $displayModeSummary"
                    },
                    trailingContent = {
                        IosSwitch(
                            checked = isOverlayRunning,
                            onCheckedChange = { onToggleOverlay() }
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
                        text = "监控展示位置",
                        color = colors.textPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium
                    )
                    IosSegmentedControl(
                        items = listOf("悬浮+状态栏", "仅状态栏通知", "仅悬浮窗"),
                        selectedIndex = settings.monitorDisplayMode.coerceIn(0, 2),
                        onSelect = { idx ->
                            onUpdateSettings { it.copy(monitorDisplayMode = idx) }
                        }
                    )
                }
                AnimatedVisibility(visible = settings.monitorDisplayMode != MonitorSettings.DISPLAY_OVERLAY_ONLY) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        IosRowDivider()
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val iconModeLabels = listOf("实时网速", "本次跳点", "通用余量", "本次免流", "水滴图标")
                            val curIconIdx = settings.statusBarIconMode.coerceIn(0, 4)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "状态栏实时图标",
                                    color = colors.textPrimary,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = iconModeLabels[curIconIdx],
                                    color = AppleBlue,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                listOf("网速", "跳点", "余量", "免流", "图标").forEachIndexed { idx, label ->
                                    QuickSelectChip(
                                        text = label,
                                        selected = curIconIdx == idx,
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            onUpdateSettings { it.copy(statusBarIconMode = idx) }
                                        }
                                    )
                                }
                            }
                        }
                        IosRowDivider()
                        IosRow(
                            icon = Icons.Rounded.NotificationsActive,
                            iconTint = AppleGreen,
                            title = "通知中心流量仪表盘",
                            subtitle = if (settings.customNotificationEnabled) {
                                "当前已开启自定义通知文案模板（关闭后恢复四宫格仪表盘）"
                            } else {
                                "下拉通知中心直接展示余量/跳点/免流/网速四宫格与快捷操作"
                            },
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
                    }
                }
                IosRowDivider()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(RoundedCornerShape(9.dp))
                                .background(AppleBlue),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Speed,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = "刷新间隔",
                                color = colors.textPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "当前每 ${settings.refreshIntervalSec} 秒自动向运营商查询一次",
                                color = colors.textSecondary,
                                fontSize = 12.sp,
                                style = TextStyle(fontFeatureSettings = "tnum")
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val presets = listOf(5, 15, 30, 60)
                        presets.forEach { sec ->
                            val selected = !showCustomIntervalInput && settings.refreshIntervalSec == sec
                            QuickSelectChip(
                                text = "${sec}s",
                                selected = selected,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    showCustomIntervalInput = false
                                    intervalText = sec.toString()
                                    onUpdateSettings { it.copy(refreshIntervalSec = sec) }
                                }
                            )
                        }
                        QuickSelectChip(
                            text = "自定义",
                            selected = showCustomIntervalInput || settings.refreshIntervalSec !in presets,
                            modifier = Modifier.weight(1.2f),
                            onClick = { showCustomIntervalInput = !showCustomIntervalInput }
                        )
                    }
                }
                AnimatedVisibility(visible = showCustomIntervalInput) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        IosRowDivider()
                        IosTextFieldRow(
                            label = "自定义间隔",
                            value = intervalText,
                            onValueChange = { raw ->
                                val digits = raw.filter { it.isDigit() }.take(4)
                                intervalText = digits
                                digits.toIntOrNull()?.let { parsed ->
                                    if (parsed >= 3) {
                                        onUpdateSettings { it.copy(refreshIntervalSec = parsed) }
                                    }
                                }
                            },
                            placeholder = "最低 3 秒",
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            trailing = {
                                Text(
                                    text = "秒",
                                    color = colors.textSecondary,
                                    fontSize = 14.sp
                                )
                            }
                        )
                    }
                }
                AnimatedVisibility(visible = settings.monitorDisplayMode != MonitorSettings.DISPLAY_STATUS_NOTIFICATION_ONLY) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        IosRowDivider()
                        IosRow(
                            icon = Icons.Rounded.TouchApp,
                            iconTint = AppleOrange,
                            title = "防误触穿透模式",
                            subtitle = "触摸直接穿透到底层应用",
                            trailingContent = {
                                IosSwitch(
                                    checked = settings.touchThrough,
                                    onCheckedChange = { checked ->
                                        onUpdateSettings { it.copy(touchThrough = checked) }
                                    }
                                )
                            }
                        )
                        IosRowDivider()
                        IosRow(
                            icon = Icons.Rounded.VisibilityOff,
                            iconTint = AppleIndigo,
                            title = "应用内自动避让隐藏",
                            subtitle = "打开 2TS 主界面时自动隐藏桌面悬浮窗（告警弹窗不受影响）",
                            trailingContent = {
                                IosSwitch(
                                    checked = settings.hideOverlayInApp,
                                    onCheckedChange = { checked ->
                                        onUpdateSettings { it.copy(hideOverlayInApp = checked) }
                                    }
                                )
                            }
                        )
                    }
                }
            }
        }

        // Card 2: 自定义模板与跳点告警直达入口
        item {
            OverlayCustomQuickCard(
                settings = settings,
                onUpdateSettings = onUpdateSettings,
                onOpenStudio = onOpenOverlayStudio,
                onOpenAlertSheet = onOpenAlertSettings
            )
        }

        // Card 3: 显示与交互细节（默认折叠，按需展开）
        item {
            IosGroupedSection(
                title = "显示与交互细节",
                footer = if (showDisplayDetails) {
                    "样式、透明度、吸附与息屏策略修改后实时生效。"
                } else {
                    "已收纳 9 项悬浮窗与息屏省电微调，保持监控页简洁顺滑。"
                }
            ) {
                IosRow(
                    icon = Icons.Rounded.Tune,
                    iconTint = AppleIndigo,
                    title = if (showDisplayDetails) "收起显示与交互细节" else "展开显示与交互细节",
                    subtitle = "胶囊模式 · 网速 · #N · 贴边 · 透明度 ${settings.overlayAlphaPermille / 10}%",
                    trailingContent = {
                        Icon(
                            imageVector = if (showDisplayDetails) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                            contentDescription = null,
                            tint = colors.textTertiary
                        )
                    },
                    onClick = { showDisplayDetails = !showDisplayDetails }
                )
                AnimatedVisibility(visible = showDisplayDetails) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        IosRowDivider()
                        IosRow(
                            icon = Icons.Rounded.ViewAgenda,
                            iconTint = AppleIndigo,
                            title = "精简胶囊模式",
                            subtitle = "开启为单行 剩/跳/免 胶囊，关闭为 1TS 多行免流卡片",
                            trailingContent = {
                                IosSwitch(
                                    checked = settings.compactOverlay,
                                    onCheckedChange = { checked ->
                                        onUpdateSettings { it.copy(compactOverlay = checked) }
                                    }
                                )
                            }
                        )
                        IosRowDivider()
                        IosRow(
                            icon = Icons.Rounded.Speed,
                            iconTint = AppleBlue,
                            title = "显示实时网速",
                            subtitle = "在 1TS 多行卡片及精简胶囊中显示 ↓/↑ 实时网速",
                            trailingContent = {
                                IosSwitch(
                                    checked = settings.showOverlayNetSpeed,
                                    onCheckedChange = { checked ->
                                        onUpdateSettings { it.copy(showOverlayNetSpeed = checked) }
                                    }
                                )
                            }
                        )
                        IosRowDivider()
                        IosRow(
                            icon = Icons.Rounded.Tag,
                            iconTint = AppleIndigo,
                            title = "显示轮询次数 (#N)",
                            subtitle = "在悬浮窗中附加当前成功查询次数编号",
                            trailingContent = {
                                IosSwitch(
                                    checked = settings.showOverlayPollCount,
                                    onCheckedChange = { checked ->
                                        onUpdateSettings { it.copy(showOverlayPollCount = checked) }
                                    }
                                )
                            }
                        )
                        IosRowDivider()
                        IosRow(
                            icon = Icons.Rounded.Dock,
                            iconTint = AppleGreen,
                            title = "松手自动贴边吸附",
                            subtitle = "拖动悬浮窗松手后自动吸附到屏幕左/右侧边缘",
                            trailingContent = {
                                IosSwitch(
                                    checked = settings.overlayEdgeSnap,
                                    onCheckedChange = { checked ->
                                        onUpdateSettings { it.copy(overlayEdgeSnap = checked) }
                                    }
                                )
                            }
                        )
                        IosRowDivider()
                        IosRow(
                            icon = Icons.Rounded.PictureInPictureAlt,
                            iconTint = AppleBlue,
                            title = "双击悬浮窗切换微胶囊",
                            subtitle = "快速连点两下悬浮窗即可贴边收起或还原",
                            trailingContent = {
                                IosSwitch(
                                    checked = settings.doubleTapMiniCapsule,
                                    onCheckedChange = { checked ->
                                        onUpdateSettings { it.copy(doubleTapMiniCapsule = checked) }
                                    }
                                )
                            }
                        )
                        IosRowDivider()
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            val alphaPresets = listOf(1000, 920, 800, 680)
                            val alphaLabels = listOf("100%", "92%", "80%", "68%")
                            val selectedAlphaIdx = alphaPresets.indexOfFirst { it == settings.overlayAlphaPermille }
                                .takeIf { it >= 0 } ?: 1
                            Text(
                                text = "悬浮窗不透明度",
                                color = colors.textPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium
                            )
                            IosSegmentedControl(
                                items = alphaLabels,
                                selectedIndex = selectedAlphaIdx,
                                onSelect = { idx ->
                                    val value = alphaPresets.getOrElse(idx) { 920 }
                                    onUpdateSettings { it.copy(overlayAlphaPermille = value) }
                                }
                            )
                        }
                        IosRowDivider()
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val screenOffModeIdx = when {
                                settings.energySavingHideWhenScreenOff -> 2
                                settings.screenOffSlowPoll -> 1
                                else -> 0
                            }
                            Text(
                                text = "息屏省电策略",
                                color = colors.textPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium
                            )
                            IosSegmentedControl(
                                items = listOf("常驻轮询", "息屏降频", "息屏暂停"),
                                selectedIndex = screenOffModeIdx,
                                onSelect = { idx ->
                                    onUpdateSettings { cur ->
                                        when (idx) {
                                            0 -> cur.copy(screenOffSlowPoll = false, energySavingHideWhenScreenOff = false)
                                            1 -> cur.copy(screenOffSlowPoll = true, energySavingHideWhenScreenOff = false)
                                            else -> cur.copy(screenOffSlowPoll = true, energySavingHideWhenScreenOff = true)
                                        }
                                    }
                                }
                            )
                            Text(
                                text = when (screenOffModeIdx) {
                                    0 -> "锁屏保持设定秒数持续轮询（耗电较高）"
                                    1 -> "锁屏自动降频轮询（≥120秒），亮屏即刻刷新"
                                    else -> "锁屏隐藏并暂停普通轮询（移动长效保活仍按需续期）"
                                },
                                color = colors.textSecondary,
                                fontSize = 12.sp
                            )
                        }
                        IosRowDivider()
                        IosRow(
                            icon = Icons.Rounded.PowerSettingsNew,
                            iconTint = AppleOrange,
                            title = "开机自动恢复悬浮窗",
                            subtitle = "设备重启开机后自动拉起桌面悬浮窗监测服务",
                            trailingContent = {
                                IosSwitch(
                                    checked = settings.autoStartOnBoot,
                                    onCheckedChange = { checked ->
                                        onUpdateSettings { it.copy(autoStartOnBoot = checked) }
                                    }
                                )
                            }
                        )
                        IosRowDivider()
                        IosRow(
                            icon = Icons.Rounded.CenterFocusWeak,
                            iconTint = AppleGreen,
                            title = "重置悬浮窗位置",
                            subtitle = "恢复至屏幕左上默认坐标",
                            showChevron = true,
                            onClick = onResetOverlayPosition
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickSelectChip(
    text: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = LocalLiquidColors.current
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = modifier
            .height(34.dp)
            .clip(shape)
            .background(
                if (selected) colors.accentBlue.copy(alpha = 0.14f)
                else colors.pillTrack
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = if (selected) colors.accentBlue else colors.textSecondary,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            style = TextStyle(fontFeatureSettings = "tnum"),
            maxLines = 1
        )
    }
}

internal fun formatMonitorDecimalSetting(value: Double): String {
    if (value.isNaN() || value.isInfinite() || value <= 0.0) return "0"
    return if (value % 1.0 == 0.0) value.toInt().toString() else value.toString()
}
