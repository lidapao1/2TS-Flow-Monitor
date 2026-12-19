package com.iosflow.monitor.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ColorLens
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.iosflow.monitor.data.FlowStorage
import com.iosflow.monitor.ui.theme.ThemeBitmapLoader
import com.iosflow.monitor.ui.theme.ThemePackCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.iosflow.monitor.data.OverlayTemplateEngine
import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.model.FlowDiff
import com.iosflow.monitor.model.FlowSnapshot
import com.iosflow.monitor.model.MonitorSettings
import com.iosflow.monitor.network.ExitIpResolver
import com.iosflow.monitor.ui.components.IosGroupedSection
import com.iosflow.monitor.ui.components.IosRow
import com.iosflow.monitor.ui.components.IosRowDivider
import com.iosflow.monitor.ui.components.IosSegmentedControl
import com.iosflow.monitor.ui.components.IosSwitch
import com.iosflow.monitor.ui.components.IosTextFieldRow
import com.iosflow.monitor.ui.theme.ConfigureEdgeToEdgeDialogWindow
import com.iosflow.monitor.ui.theme.LocalLiquidColors
import com.iosflow.monitor.ui.theme.rememberAdaptiveBottomOrImeInset
import com.iosflow.monitor.ui.theme.rememberAdaptiveTopInset

private val CustomBlue = Color(0xFF007AFF)
private val CustomGreen = Color(0xFF34C759)
private val CustomIndigo = Color(0xFF5856D6)
private val CustomOrange = Color(0xFFFF9500)

@Composable
fun CustomOverlayComposePreview(
    settings: MonitorSettings,
    modifier: Modifier = Modifier,
    templateOverride: String? = null,
    activeAccount: CarrierAccount? = null,
    latestSnapshot: FlowSnapshot? = null,
    flowDiff: FlowDiff? = null,
    pollCount: Int = 0,
    isCompactState: Boolean = settings.compactOverlay
) {
    val activeTemplate = templateOverride ?: if (isCompactState) {
        settings.customSuccinctTemplate
    } else {
        settings.customCloseTemplate
    }
    val ipInfo = ExitIpResolver.currentCached()
    val ctx = remember(
        latestSnapshot,
        flowDiff,
        activeAccount,
        pollCount,
        settings.billingCycleDay,
        settings.alertThresholdMb,
        settings.includePublicFreeInDelta,
        ipInfo
    ) {
        OverlayTemplateEngine.OverlayTemplateContext(
            snapshot = latestSnapshot,
            diff = flowDiff,
            account = activeAccount,
            pollCount = if (latestSnapshot != null) pollCount.coerceAtLeast(1) else 12,
            failCount = 0,
            downBps = 1_258_291L,
            upBps = 184_320L,
            netEnvBadge = "数据 · VPN代理",
            ip = ipInfo?.ip?.takeIf { it.isNotBlank() } ?: "111.202.18.6",
            ipCity = ipInfo?.ipCity?.takeIf { it.isNotBlank() } ?: "北京 联通",
            billingCycleDay = settings.billingCycleDay,
            alertThresholdMb = settings.alertThresholdMb,
            includePublicFreeInDelta = settings.includePublicFreeInDelta,
            isRefreshing = false
        )
    }
    val parsedLines = remember(activeTemplate, ctx) {
        OverlayTemplateEngine.render(activeTemplate, ctx)
    }
    val bgArgb = OverlayTemplateEngine.parseHexColorArgb(settings.overlayBgColorHex, 0xEB101216.toInt()) ?: 0xEB101216.toInt()
    val defaultFgArgb = OverlayTemplateEngine.parseHexColorArgb(settings.overlayTextColorHex, 0xFFFFFFFF.toInt()) ?: 0xFFFFFFFF.toInt()
    val bgColor = Color(bgArgb)
    val defaultFg = Color(defaultFgArgb)
    val radiusDp = settings.overlayCornerRadiusDp.coerceIn(0, 32).dp
    val shape = RoundedCornerShape(radiusDp)
    val pad = OverlayTemplateEngine.parsePaddingDpCsv(settings.overlayPaddingCsv)
    val fontSizeSp = settings.overlayTextSizeSp.coerceIn(8, 30)
    val lineMult = (settings.overlayLineSpacingPermille / 1000f).coerceIn(0.70f, 1.60f)
    val bgAlpha = (bgArgb ushr 24) and 0xFF
    val isTransparentBg = bgAlpha == 0
    val needsContrastShadow = bgAlpha < 0x55
    val lineTextStyle = remember(needsContrastShadow) {
        if (needsContrastShadow) {
            TextStyle(
                fontFeatureSettings = "tnum",
                shadow = Shadow(
                    color = Color(0xD9000000),
                    offset = Offset(0f, 2f),
                    blurRadius = 6f
                )
            )
        } else {
            TextStyle(fontFeatureSettings = "tnum")
        }
    }
    val hasBorder = settings.overlayBorderEnabled && !isTransparentBg
    val context = LocalContext.current
    val bgRevision by remember(context) { FlowStorage.getInstance(context).themeBgRevision }.collectAsStateWithLifecycle()
    val hasMascotSlot = ThemeBitmapLoader.hasActiveMascotSlot(settings)
    var overlayBgBitmap by remember(
        settings.overlayBgImageEnabled,
        isTransparentBg,
        settings.themePackId,
        settings.activeBgSource,
        bgRevision
    ) {
        mutableStateOf(
            if (settings.overlayBgImageEnabled && !isTransparentBg) {
                ThemeBitmapLoader.getCachedBackgroundImageBitmap(settings, bgRevision, 360)
            } else null
        )
    }
    var stickerBitmap by remember(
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
        isTransparentBg,
        settings.mascotStickerEnabled,
        settings.customStickerUsed,
        settings.themePackId,
        settings.activeBgSource,
        bgRevision
    ) {
        val needBg = settings.overlayBgImageEnabled && !isTransparentBg && overlayBgBitmap == null
        val needSticker = settings.mascotStickerEnabled && stickerBitmap == null
        if (needBg || needSticker) {
            withContext(Dispatchers.Default) {
                if (needBg) {
                    overlayBgBitmap = ThemeBitmapLoader.loadActiveBackgroundImageBitmap(context, settings, 360)
                }
                if (needSticker) {
                    stickerBitmap = ThemeBitmapLoader.loadActiveStickerImageBitmap(context, settings, 128)
                }
            }
        }
    }

    Box(
        modifier = modifier
            .then(
                if (isTransparentBg) Modifier else Modifier.shadow(
                    elevation = 10.dp,
                    shape = shape,
                    ambientColor = Color.Black.copy(alpha = 0.45f),
                    spotColor = Color.Black.copy(alpha = 0.45f)
                )
            )
            .alpha((settings.overlayAlphaPermille / 1000f).coerceIn(0.55f, 1f))
            .clip(shape)
            .background(bgColor, shape)
            .then(
                if (hasBorder) Modifier.border(0.6.dp, Color(0x2EFFFFFF), shape) else Modifier
            )
    ) {
        val activeOverlayBg = overlayBgBitmap
        if (settings.overlayBgImageEnabled && !isTransparentBg && activeOverlayBg != null) {
            Image(
                bitmap = activeOverlayBg,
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
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = pad[0].dp,
                    top = pad[1].dp,
                    end = pad[2].dp,
                    bottom = pad[3].dp
                ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val activeSticker = stickerBitmap
            if (settings.mascotStickerEnabled && (activeSticker != null || hasMascotSlot)) {
                if (activeSticker != null) {
                    Image(
                        bitmap = activeSticker,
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
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(((lineMult - 1.0f) * 6f).coerceAtLeast(1f).dp)
            ) {
                if (parsedLines.isEmpty()) {
                    Text(
                        text = "模板为空，请在工坊内输入内容或选择预设",
                        color = defaultFg,
                        fontSize = fontSizeSp.sp
                    )
                } else {
                    parsedLines.forEach { line ->
                        if (line.isDivider) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 2.dp)
                                    .height(0.7.dp)
                                    .background(Color(0x38FFFFFF))
                            )
                        } else if (line.columns.size <= 1) {
                            val segs = line.columns.firstOrNull()?.segments.orEmpty()
                            Text(
                                text = buildComposeAnnotatedSegments(segs),
                                color = defaultFg,
                                fontSize = fontSizeSp.sp,
                                lineHeight = (fontSizeSp * lineMult * 1.18f).sp,
                                style = lineTextStyle
                            )
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                line.columns.forEach { col ->
                                    val colModifier = if (col.isSeparatorColumn) {
                                        Modifier
                                    } else {
                                        Modifier.weight(1f)
                                    }
                                    Text(
                                        text = buildComposeAnnotatedSegments(col.segments),
                                        color = defaultFg,
                                        fontSize = fontSizeSp.sp,
                                        lineHeight = (fontSizeSp * lineMult * 1.18f).sp,
                                        style = lineTextStyle,
                                        modifier = colModifier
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

private fun buildComposeAnnotatedSegments(
    segments: List<OverlayTemplateEngine.StyledSegment>
): AnnotatedString = buildAnnotatedString {
    for (seg in segments) {
        if (seg.text.isEmpty()) continue
        val decs = buildList {
            if (seg.underline) add(TextDecoration.Underline)
            if (seg.strike) add(TextDecoration.LineThrough)
        }
        val decoration = when (decs.size) {
            0 -> null
            1 -> decs[0]
            else -> TextDecoration.combine(decs)
        }
        withStyle(
            SpanStyle(
                color = seg.fgColorArgb?.let { Color(it) } ?: Color.Unspecified,
                background = seg.bgColorArgb?.let { Color(it) } ?: Color.Unspecified,
                fontWeight = if (seg.bold) FontWeight.Bold else null,
                fontStyle = if (seg.italic) FontStyle.Italic else null,
                fontFamily = if (seg.monospace) FontFamily.Monospace else null,
                textDecoration = decoration
            )
        ) {
            append(seg.text)
        }
    }
}

@Composable
fun OverlayCustomQuickCard(
    settings: MonitorSettings,
    onUpdateSettings: ((MonitorSettings) -> MonitorSettings) -> Unit,
    onOpenStudio: () -> Unit,
    onOpenAlertSheet: () -> Unit = {}
) {
    val colors = LocalLiquidColors.current
    IosGroupedSection(
        title = "自定义模板与跳点告警",
        footer = "支持 1TS/1TS+ 全量变量、[文字](#HEX) 变色、{高亮}(#HEX)、`等宽` 及透明无底模式；点击预设可一键套用。"
    ) {
        IosRow(
            icon = Icons.Rounded.AutoAwesome,
            iconTint = CustomIndigo,
            title = "启用自定义悬浮窗模板",
            subtitle = if (settings.customOverlayTextEnabled) {
                "已启用 · 桌面卡片按下方模板与配色渲染"
            } else {
                "关闭时使用标准多行卡 / 精简胶囊"
            },
            trailingContent = {
                IosSwitch(
                    checked = settings.customOverlayTextEnabled,
                    onCheckedChange = { checked ->
                        onUpdateSettings { it.copy(customOverlayTextEnabled = checked) }
                    }
                )
            }
        )
        IosRowDivider()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "一键套用预设风格 (左右滑动)",
                color = colors.textSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OverlayTemplateEngine.PRESETS.forEach { preset ->
                    val isSelected = settings.customOverlayTextEnabled &&
                        settings.customCloseTemplate == preset.closeTemplate
                    Text(
                        text = preset.name,
                        color = if (isSelected) Color.White else CustomBlue,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (isSelected) CustomBlue else CustomBlue.copy(alpha = 0.12f))
                            .clickable {
                                onUpdateSettings { cur ->
                                    cur.copy(
                                        customOverlayTextEnabled = true,
                                        customCloseTemplate = preset.closeTemplate,
                                        customOpenTemplate = preset.openTemplate,
                                        customSuccinctTemplate = preset.succinctTemplate,
                                        overlayTextColorHex = preset.textColorHex,
                                        overlayBgColorHex = preset.bgColorHex,
                                        overlayCornerRadiusDp = preset.cornerRadiusDp,
                                        overlayTextSizeSp = preset.textSizeSp,
                                        overlayBorderEnabled = preset.borderEnabled
                                    )
                                }
                            }
                            .padding(horizontal = 11.dp, vertical = 5.dp)
                    )
                }
            }
        }
        IosRowDivider()
        IosRow(
            icon = Icons.Rounded.ColorLens,
            iconTint = CustomBlue,
            title = "悬浮窗文案与样式工坊",
            subtitle = "编辑三态模板、一键插入变量、调节字号透明圆角",
            trailingText = "定制",
            showChevron = true,
            onClick = onOpenStudio
        )
        IosRowDivider()
        IosRow(
            icon = Icons.Rounded.NotificationsActive,
            iconTint = CustomOrange,
            title = "跳点阈值、弹窗与通知栏",
            subtitle = "配置告警阈值/自动递增、弹窗文案、常驻通知按钮与Root断网",
            trailingText = if (settings.alertThresholdMb > 0.0) {
                "${formatMonitorDecimalSetting(settings.alertThresholdMb)}M"
            } else {
                "未设"
            },
            showChevron = true,
            onClick = onOpenAlertSheet
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OverlayTemplateStudioSheet(
    settings: MonitorSettings,
    activeAccount: CarrierAccount?,
    latestSnapshot: FlowSnapshot?,
    flowDiff: FlowDiff?,
    pollCount: Int,
    onUpdateSettings: ((MonitorSettings) -> MonitorSettings) -> Unit,
    onResetOverlayPosition: () -> Unit = {},
    onShowToast: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalLiquidColors.current
    val clipboard = LocalClipboardManager.current
    var selectedTab by remember { mutableIntStateOf(0) } // 0=收起, 1=展开, 2=微胶囊
    var showAllVars by remember { mutableStateOf(false) }

    val tabTitles = remember { listOf("收起风格", "展开风格", "微胶囊风格") }
    val activeTemplate = when (selectedTab) {
        0 -> settings.customCloseTemplate
        1 -> settings.customOpenTemplate
        else -> settings.customSuccinctTemplate
    }

    fun updateActiveTemplate(next: String) {
        onUpdateSettings { cur ->
            when (selectedTab) {
                0 -> cur.copy(customCloseTemplate = next)
                1 -> cur.copy(customOpenTemplate = next)
                else -> cur.copy(customSuccinctTemplate = next)
            }
        }
    }

    val sheetBg = colors.glassSurfaceStrong.copy(alpha = colors.glassSurfaceStrong.alpha.coerceAtLeast(0.95f))
    val maxHeight = (LocalConfiguration.current.screenHeightDp.dp * 0.94f).coerceAtLeast(460.dp)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = true
        )
    ) {
        ConfigureEdgeToEdgeDialogWindow(allowImeResize = true)
        val topInset = rememberAdaptiveTopInset()
        val bottomInset = rememberAdaptiveBottomOrImeInset()

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.45f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                )
                .padding(top = topInset + 4.dp)
        ) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .heightIn(max = maxHeight)
                    .clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp))
                    .background(sheetBg)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    )
            ) {
                // Handle + Navigation Header
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp, bottom = 2.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(width = 36.dp, height = 5.dp)
                            .clip(CircleShape)
                            .background(colors.textTertiary.copy(alpha = 0.55f))
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .padding(horizontal = 16.dp)
                ) {
                    Text(
                        text = "完成",
                        color = CustomBlue,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .clickable(onClick = onDismiss)
                            .padding(vertical = 4.dp)
                    )
                    Text(
                        text = "悬浮窗文案与样式工坊",
                        color = colors.textPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = 72.dp)
                    )
                    Text(
                        text = if (settings.customOverlayTextEnabled) "已启用 ✓" else "启用模板",
                        color = if (settings.customOverlayTextEnabled) CustomGreen else CustomBlue,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .clickable {
                                val nextState = !settings.customOverlayTextEnabled
                                onUpdateSettings { it.copy(customOverlayTextEnabled = nextState) }
                                onShowToast(if (nextState) "已启用自定义悬浮窗模板" else "已切回标准 1TS 悬浮窗样式")
                            }
                            .padding(vertical = 4.dp)
                    )
                }
                HorizontalDivider(thickness = 0.5.dp, color = colors.dividerColor)

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Live Preview Stage (uses twilight desktop backdrop when transparent/low-alpha HUD is active)
                    val studioPreviewBgArgb = OverlayTemplateEngine.parseHexColorArgb(
                        settings.overlayBgColorHex,
                        0xEB101216.toInt()
                    ) ?: 0xEB101216.toInt()
                    val isLowAlphaHud = ((studioPreviewBgArgb ushr 24) and 0xFF) < 0x55
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(if (colors.isDark || isLowAlphaHud) Color(0xFF1A233A) else Color(0xFFDAE7FF))
                            .border(0.6.dp, colors.dividerColor, RoundedCornerShape(16.dp))
                            .padding(horizontal = 14.dp, vertical = 14.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CustomOverlayComposePreview(
                            settings = settings,
                            templateOverride = activeTemplate,
                            activeAccount = activeAccount,
                            latestSnapshot = latestSnapshot,
                            flowDiff = flowDiff,
                            pollCount = pollCount,
                            isCompactState = selectedTab == 2,
                            modifier = Modifier.fillMaxWidth(0.92f)
                        )
                    }

                    IosSegmentedControl(
                        items = tabTitles,
                        selectedIndex = selectedTab,
                        onSelect = { selectedTab = it }
                    )

                    // Presets strip
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OverlayTemplateEngine.PRESETS.forEach { preset ->
                            val selected = settings.customCloseTemplate == preset.closeTemplate
                            Text(
                                text = preset.name,
                                color = if (selected) Color.White else CustomBlue,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(if (selected) CustomBlue else CustomBlue.copy(alpha = 0.12f))
                                    .clickable {
                                        onUpdateSettings { cur ->
                                            cur.copy(
                                                customOverlayTextEnabled = true,
                                                customCloseTemplate = preset.closeTemplate,
                                                customOpenTemplate = preset.openTemplate,
                                                customSuccinctTemplate = preset.succinctTemplate,
                                                overlayTextColorHex = preset.textColorHex,
                                                overlayBgColorHex = preset.bgColorHex,
                                                overlayCornerRadiusDp = preset.cornerRadiusDp,
                                                overlayTextSizeSp = preset.textSizeSp,
                                                overlayBorderEnabled = preset.borderEnabled
                                            )
                                        }
                                        onShowToast("已套用「${preset.name}」")
                                    }
                                    .padding(horizontal = 11.dp, vertical = 5.dp)
                            )
                        }
                    }

                    // Template Editor
                    IosGroupedSection(title = "模板内容 (${tabTitles[selectedTab]})") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(colors.pillTrack)
                                    .padding(10.dp)
                            ) {
                                BasicTextField(
                                    value = activeTemplate,
                                    onValueChange = ::updateActiveTemplate,
                                    minLines = 3,
                                    maxLines = 9,
                                    textStyle = TextStyle(
                                        color = colors.textPrimary,
                                        fontSize = 13.sp,
                                        lineHeight = 19.sp,
                                        fontFamily = FontFamily.Monospace
                                    ),
                                    cursorBrush = SolidColor(CustomBlue),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        text = "粘贴1TS模板",
                                        color = CustomBlue,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(CustomBlue.copy(alpha = 0.12f))
                                            .clickable {
                                                val clip = clipboard.getText()?.text.orEmpty()
                                                if (clip.isNotBlank()) {
                                                    updateActiveTemplate(OverlayTemplateEngine.normalizeTemplateInput(clip))
                                                    onShowToast("已导入剪贴板模板（已自动去除外层反引号）")
                                                } else {
                                                    onShowToast("剪贴板为空")
                                                }
                                            }
                                            .padding(horizontal = 10.dp, vertical = 4.dp)
                                    )
                                    Text(
                                        text = "复制",
                                        color = CustomIndigo,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(CustomIndigo.copy(alpha = 0.12f))
                                            .clickable {
                                                clipboard.setText(AnnotatedString(activeTemplate))
                                                onShowToast("已复制当前模板")
                                            }
                                            .padding(horizontal = 10.dp, vertical = 4.dp)
                                    )
                                }
                                Text(
                                    text = "恢复默认",
                                    color = CustomOrange,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .clickable {
                                            val defs = MonitorSettings()
                                            updateActiveTemplate(
                                                when (selectedTab) {
                                                    0 -> defs.customCloseTemplate
                                                    1 -> defs.customOpenTemplate
                                                    else -> defs.customSuccinctTemplate
                                                }
                                            )
                                        }
                                        .padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }

                            // Style & format quick insert chips
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                listOf(
                                    "[高亮](#FF87CEFA)" to "蓝色字",
                                    "[告警](#FFFF453A)" to "红色字",
                                    "[免流](#FF30D158)" to "绿色字",
                                    "{标签}(#33007AFF)" to "底色块",
                                    "**粗体**" to "**粗**",
                                    "`等宽`" to "`等宽`",
                                    "__下划线__" to "__底线__",
                                    "\t" to "\\t分栏",
                                    "\n——————\n" to "分割线"
                                ).forEach { (snippet, label) ->
                                    Text(
                                        text = "+ $label",
                                        color = CustomIndigo,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(CustomIndigo.copy(alpha = 0.10f))
                                            .clickable {
                                                val prefix = if (snippet.startsWith("\n") && activeTemplate.endsWith("\n")) snippet.drop(1) else snippet
                                                updateActiveTemplate(activeTemplate + prefix)
                                            }
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { showAllVars = !showAllVars },
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "点击一键插入变量 (${OverlayTemplateEngine.VARIABLE_CHIPS.size}项)",
                                    color = colors.textSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = if (showAllVars) "收起 ▲" else "展开全部 ▼",
                                    color = CustomBlue,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }

                            val shownVars = if (showAllVars) {
                                OverlayTemplateEngine.VARIABLE_CHIPS
                            } else {
                                OverlayTemplateEngine.VARIABLE_CHIPS.take(10)
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                shownVars.forEach { info ->
                                    Text(
                                        text = "${info.label} ${info.token}",
                                        color = colors.textPrimary,
                                        fontSize = 11.sp,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(colors.pillTrack)
                                            .clickable {
                                                updateActiveTemplate(activeTemplate + info.token)
                                            }
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }
                    }

                    // Appearance Controls
                    IosGroupedSection(title = "悬浮窗外观参数 (支持全透明/纯方块)") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("默认字号 (8-30sp)", color = colors.textPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                                Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = "−",
                                        color = CustomBlue,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(colors.pillTrack)
                                            .clickable {
                                                onUpdateSettings { it.copy(overlayTextSizeSp = (it.overlayTextSizeSp - 1).coerceIn(8, 30)) }
                                            }
                                            .padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                    Text(
                                        text = "${settings.overlayTextSizeSp.coerceIn(8, 30)}sp",
                                        color = CustomBlue,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 2.dp)
                                    )
                                    Text(
                                        text = "+",
                                        color = CustomBlue,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(colors.pillTrack)
                                            .clickable {
                                                onUpdateSettings { it.copy(overlayTextSizeSp = (it.overlayTextSizeSp + 1).coerceIn(8, 30)) }
                                            }
                                            .padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                listOf(10, 12, 14, 18, 24).forEach { spVal ->
                                    val sel = settings.overlayTextSizeSp == spVal
                                    Text(
                                        text = "${spVal}sp",
                                        color = if (sel) Color.White else colors.textSecondary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(CircleShape)
                                            .background(if (sel) CustomBlue else colors.pillTrack)
                                            .clickable { onUpdateSettings { it.copy(overlayTextSizeSp = spVal) } }
                                            .padding(vertical = 4.dp),
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                    )
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("行间距", color = colors.textPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    listOf(850 to "0.85x", 1000 to "1.0x", 1200 to "1.2x", 1400 to "1.4x").forEach { (perm, lbl) ->
                                        val sel = settings.overlayLineSpacingPermille == perm
                                        Text(
                                            text = lbl,
                                            color = if (sel) Color.White else colors.textSecondary,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(if (sel) CustomBlue else colors.pillTrack)
                                                .clickable { onUpdateSettings { it.copy(overlayLineSpacingPermille = perm) } }
                                                .padding(horizontal = 9.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("圆角大小", color = colors.textPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    listOf(0 to "直角0", 8 to "8dp", 14 to "14dp", 22 to "胶囊22").forEach { (rad, lbl) ->
                                        val sel = settings.overlayCornerRadiusDp == rad
                                        Text(
                                            text = lbl,
                                            color = if (sel) Color.White else colors.textSecondary,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(if (sel) CustomBlue else colors.pillTrack)
                                                .clickable { onUpdateSettings { it.copy(overlayCornerRadiusDp = rad) } }
                                                .padding(horizontal = 9.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
                        }
                        IosRowDivider()
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("悬浮窗底色 (#AARRGGBB)", color = colors.textPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                listOf(
                                    "#EB101216" to "磨砂黑",
                                    "#00000000" to "全透明无底",
                                    "#50000000" to "轻黑透30%",
                                    "#D90B0E17" to "深夜蓝",
                                    "#E61A261E" to "暗夜绿",
                                    "#E6261726" to "霓虹紫"
                                ).forEach { (hex, lbl) ->
                                    val sel = settings.overlayBgColorHex.equals(hex, ignoreCase = true)
                                    Text(
                                        text = lbl,
                                        color = if (sel) Color.White else colors.textSecondary,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(if (sel) CustomBlue else colors.pillTrack)
                                            .clickable {
                                                onUpdateSettings {
                                                    it.copy(
                                                        overlayBgColorHex = hex,
                                                        overlayBorderEnabled = !hex.equals("#00000000", ignoreCase = true)
                                                    )
                                                }
                                            }
                                            .padding(horizontal = 10.dp, vertical = 5.dp)
                                    )
                                }
                            }
                        }
                        IosRowDivider()
                        IosTextFieldRow(
                            label = "底色HEX",
                            value = settings.overlayBgColorHex,
                            onValueChange = { raw ->
                                val clean = raw.trim().take(9)
                                onUpdateSettings { it.copy(overlayBgColorHex = clean) }
                            },
                            placeholder = "#EB101216 或 #00000000",
                            singleLine = true
                        )
                        IosRowDivider()
                        IosTextFieldRow(
                            label = "默认字色HEX",
                            value = settings.overlayTextColorHex,
                            onValueChange = { raw ->
                                val clean = raw.trim().take(9)
                                onUpdateSettings { it.copy(overlayTextColorHex = clean) }
                            },
                            placeholder = "#FFFFFFFF",
                            singleLine = true
                        )
                        IosRowDivider()
                        IosTextFieldRow(
                            label = "内间距(左,上,右,下)",
                            value = settings.overlayPaddingCsv,
                            onValueChange = { raw ->
                                onUpdateSettings { it.copy(overlayPaddingCsv = raw.take(18)) }
                            },
                            placeholder = "11,8,11,8",
                            singleLine = true
                        )
                        IosRowDivider()
                        IosRow(
                            icon = Icons.Rounded.Tune,
                            iconTint = CustomIndigo,
                            title = "显示玻璃细边框",
                            subtitle = "关闭或设 #00000000 底色可呈现悬浮纯文字效果",
                            trailingContent = {
                                IosSwitch(
                                    checked = settings.overlayBorderEnabled,
                                    onCheckedChange = { checked ->
                                        onUpdateSettings { it.copy(overlayBorderEnabled = checked) }
                                    }
                                )
                            }
                        )
                        IosRowDivider()
                        IosRow(
                            icon = Icons.Rounded.Refresh,
                            iconTint = CustomBlue,
                            title = "展开态保留快捷操控按钮",
                            subtitle = "点按自定义展开卡片底部保留「刷新 / 重置 / 微胶囊」按钮",
                            trailingContent = {
                                IosSwitch(
                                    checked = settings.showExpandedActionButtons,
                                    onCheckedChange = { checked ->
                                        onUpdateSettings { it.copy(showExpandedActionButtons = checked) }
                                    }
                                )
                            }
                        )
                    }
                    Spacer(modifier = Modifier.height(bottomInset + 10.dp))
                }
            }
        }
    }
}
