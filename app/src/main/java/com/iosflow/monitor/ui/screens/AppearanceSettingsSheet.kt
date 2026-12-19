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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Pets
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Wallpaper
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.iosflow.monitor.data.FlowStorage
import com.iosflow.monitor.model.MonitorSettings
import com.iosflow.monitor.model.ThemePreference
import com.iosflow.monitor.ui.components.IosGroupedSection
import com.iosflow.monitor.ui.components.IosRow
import com.iosflow.monitor.ui.components.IosRowDivider
import com.iosflow.monitor.ui.components.IosSegmentedControl
import com.iosflow.monitor.ui.components.IosSwitch
import com.iosflow.monitor.ui.theme.LocalLiquidColors
import com.iosflow.monitor.ui.theme.ThemeBitmapLoader
import com.iosflow.monitor.ui.theme.ThemePackCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppearanceSettingsSheet(
    settings: MonitorSettings,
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
    val cachedGallerySnap = remember(bgRevision) { ThemeBitmapLoader.getCachedGallerySnapshot(bgRevision) }
    var hasCustomWallpaper by remember(bgRevision) {
        mutableStateOf(cachedGallerySnap?.second ?: false)
    }
    var galleryFiles by remember(bgRevision) {
        mutableStateOf(cachedGallerySnap?.first ?: emptyList())
    }
    var themeThumbnails by remember {
        mutableStateOf(ThemeBitmapLoader.getCachedAssetThumbMap(260))
    }
    var galleryThumbnails by remember(bgRevision) {
        val initialMap: Map<String, ImageBitmap> = cachedGallerySnap?.first
            ?.mapNotNull { file ->
                ThemeBitmapLoader.getCachedFileThumbImageBitmap(file, 260)?.let { bmp -> file.name to bmp }
            }
            ?.toMap()
            ?: emptyMap()
        mutableStateOf(initialMap)
    }
    var showUrlImportDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val totalAssetPacks = ThemePackCatalog.packs.count { it.assetPath != null }
        if (themeThumbnails.size < totalAssetPacks) {
            val loaded = withContext(Dispatchers.Default) {
                ThemePackCatalog.packs.mapNotNull { pack ->
                    val asset = pack.assetPath ?: return@mapNotNull null
                    val bmp = ThemeBitmapLoader.loadAssetThumbImageBitmap(context, asset, 260)
                        ?: return@mapNotNull null
                    pack.id to bmp
                }.toMap()
            }
            themeThumbnails = loaded
        }
    }

    LaunchedEffect(bgRevision) {
        val (files, hasLegacyWallpaper) = cachedGallerySnap ?: withContext(Dispatchers.IO) {
            val pair = storage.listGalleryImages() to storage.hasCustomWallpaper()
            ThemeBitmapLoader.updateCachedGallerySnapshot(bgRevision, pair.first, pair.second)
            pair
        }
        galleryFiles = files
        hasCustomWallpaper = hasLegacyWallpaper
        if (galleryThumbnails.size < files.size) {
            val thumbs = withContext(Dispatchers.Default) {
                files.mapNotNull { file ->
                    ThemeBitmapLoader.loadFileThumbImageBitmap(file, 260)?.let { file.name to it }
                }.toMap()
            }
            galleryThumbnails = thumbs
        }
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
                                            overlayBgColorHex = activePack.overlayBgHex,
                                            overlayTextColorHex = activePack.overlayTextColorHex,
                                            overlayBgImageEnabled = activePack.assetPath != null || cur.customAppBgEnabled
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
                    AnimatedVisibility(visible = settings.customAppBgEnabled) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                        }
                    }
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
        val modalBg = colors.glassSurfaceStrong.copy(
            alpha = colors.glassSurfaceStrong.alpha.coerceAtLeast(0.92f)
        )
        Column(
            modifier = Modifier
                .width(326.dp)
                .clip(shape)
                .background(modalBg, shape)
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
