package com.iosflow.monitor.ui.theme

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.Color
import com.iosflow.monitor.data.FlowStorage
import com.iosflow.monitor.model.MonitorSettings
import java.io.File
import java.io.InputStream

data class AppThemePack(
    val id: String,
    val name: String,
    val emoji: String,
    val subtitle: String,
    val assetPath: String?,
    val accentColor: Color,
    val lightBgTop: Color,
    val darkBgTop: Color,
    val lightAmbientBlob1: Color,
    val lightAmbientBlob2: Color,
    val darkAmbientBlob1: Color,
    val darkAmbientBlob2: Color,
    val lightGlassSurface: Color,
    val lightGlassSurfaceStrong: Color,
    val darkGlassSurface: Color,
    val darkGlassSurfaceStrong: Color,
    val recommendedCardAlphaPermille: Int,
    val recommendedLightBgAlphaPermille: Int,
    val recommendedDarkBgAlphaPermille: Int,
    val overlayBgHex: String,
    val overlayTextColorHex: String,
    val stickerFocusY: Float = 0.48f
)

object ThemePackCatalog {
    val packs: List<AppThemePack> = listOf(
        AppThemePack(
            id = "classic",
            name = "经典玻璃",
            emoji = "🫧",
            subtitle = "iOS 清透流体渐变",
            assetPath = null,
            accentColor = Color(0xFFEC6D8E),
            lightBgTop = Color(0xFFF2F2F7),
            darkBgTop = Color(0xFF000000),
            lightAmbientBlob1 = Color(0x3870B8FF),
            lightAmbientBlob2 = Color(0x28A78BFA),
            darkAmbientBlob1 = Color(0x220A84FF),
            darkAmbientBlob2 = Color(0x185E5CE6),
            lightGlassSurface = Color(0xF5FFFFFF),
            lightGlassSurfaceStrong = Color(0xFFFFFFFF),
            darkGlassSurface = Color(0xF01C1C1E),
            darkGlassSurfaceStrong = Color(0xFA2C2C2E),
            recommendedCardAlphaPermille = 1000,
            recommendedLightBgAlphaPermille = 360,
            recommendedDarkBgAlphaPermille = 280,
            overlayBgHex = "#EB101216",
            overlayTextColorHex = "#FFFFFFFF"
        ),
        AppThemePack(
            id = "nailong",
            name = "奶龙萌黄",
            emoji = "🦖",
            subtitle = "芒芒奶油云朵 · Q萌元气",
            assetPath = "themes/theme_nailong.jpg",
            accentColor = Color(0xFFE58A00),
            lightBgTop = Color(0xFFFFF8E8),
            darkBgTop = Color(0xFF171206),
            lightAmbientBlob1 = Color(0x45FFD166),
            lightAmbientBlob2 = Color(0x35FF9F1C),
            darkAmbientBlob1 = Color(0x2BE58A00),
            darkAmbientBlob2 = Color(0x20FFB703),
            lightGlassSurface = Color(0xF5FFFDF5),
            lightGlassSurfaceStrong = Color(0xFFFFFDF7),
            darkGlassSurface = Color(0xF0241D10),
            darkGlassSurfaceStrong = Color(0xFA302716),
            recommendedCardAlphaPermille = 750,
            recommendedLightBgAlphaPermille = 500,
            recommendedDarkBgAlphaPermille = 400,
            overlayBgHex = "#EB241A08",
            overlayTextColorHex = "#FFFFF4D6",
            stickerFocusY = 0.50f
        ),
        AppThemePack(
            id = "naiwa",
            name = "奶娃甜粉",
            emoji = "🍼",
            subtitle = "草莓牛奶软云 · 治愈奶萌",
            assetPath = "themes/theme_naiwa.jpg",
            accentColor = Color(0xFFEC5B8C),
            lightBgTop = Color(0xFFFFF4F7),
            darkBgTop = Color(0xFF1A0F15),
            lightAmbientBlob1 = Color(0x42FF9EBB),
            lightAmbientBlob2 = Color(0x35FFB3C6),
            darkAmbientBlob1 = Color(0x28EC5B8C),
            darkAmbientBlob2 = Color(0x1EFF758F),
            lightGlassSurface = Color(0xF5FFF8FA),
            lightGlassSurfaceStrong = Color(0xFFFFFAFC),
            darkGlassSurface = Color(0xF0261720),
            darkGlassSurfaceStrong = Color(0xFA331F2B),
            recommendedCardAlphaPermille = 750,
            recommendedLightBgAlphaPermille = 500,
            recommendedDarkBgAlphaPermille = 400,
            overlayBgHex = "#EB26121C",
            overlayTextColorHex = "#FFFFE8F0",
            stickerFocusY = 0.56f
        ),
        AppThemePack(
            id = "anime_sakura",
            name = "二次元·樱花",
            emoji = "🌸",
            subtitle = "樱吹雪暮色 · 唯美日系",
            assetPath = "themes/theme_anime_sakura.jpg",
            accentColor = Color(0xFFC048E8),
            lightBgTop = Color(0xFFFDF3FF),
            darkBgTop = Color(0xFF160E1F),
            lightAmbientBlob1 = Color(0x42E0AAFF),
            lightAmbientBlob2 = Color(0x35FFAFCC),
            darkAmbientBlob1 = Color(0x2AC048E8),
            darkAmbientBlob2 = Color(0x20FF70A6),
            lightGlassSurface = Color(0xF5FDF9FF),
            lightGlassSurfaceStrong = Color(0xFFFEFBFF),
            darkGlassSurface = Color(0xF021162B),
            darkGlassSurfaceStrong = Color(0xFA2C1E38),
            recommendedCardAlphaPermille = 750,
            recommendedLightBgAlphaPermille = 480,
            recommendedDarkBgAlphaPermille = 420,
            overlayBgHex = "#EB1E1228",
            overlayTextColorHex = "#FFFFEBFF",
            stickerFocusY = 0.60f
        ),
        AppThemePack(
            id = "anime_starry",
            name = "二次元·星穹",
            emoji = "✨",
            subtitle = "极光星海少女 · 幻想夜空",
            assetPath = "themes/theme_anime_starry.jpg",
            accentColor = Color(0xFF5B5CE6),
            lightBgTop = Color(0xFFF3F5FF),
            darkBgTop = Color(0xFF0A0F24),
            lightAmbientBlob1 = Color(0x408ECAE6),
            lightAmbientBlob2 = Color(0x389B5DE5),
            darkAmbientBlob1 = Color(0x2C5B5CE6),
            darkAmbientBlob2 = Color(0x2238BDF8),
            lightGlassSurface = Color(0xF5F7F9FF),
            lightGlassSurfaceStrong = Color(0xFFFAFBFD),
            darkGlassSurface = Color(0xF0141C38),
            darkGlassSurfaceStrong = Color(0xFA1D274A),
            recommendedCardAlphaPermille = 750,
            recommendedLightBgAlphaPermille = 460,
            recommendedDarkBgAlphaPermille = 440,
            overlayBgHex = "#EB0F162B",
            overlayTextColorHex = "#FFEAF2FF",
            stickerFocusY = 0.52f
        )
    )

    fun findById(id: String): AppThemePack =
        packs.firstOrNull { it.id == id } ?: packs.first()

    fun resolveOverviewAccent(themePackId: String, accentPreset: Int, isDark: Boolean): Color {
        if (themePackId != "classic") {
            return findById(themePackId).accentColor
        }
        return when (((accentPreset % 8) + 8) % 8) {
            0 -> Color(0xFFEC6D8E)
            1 -> if (isDark) Color(0xFF0A84FF) else Color(0xFF007AFF)
            2 -> Color(0xFF0D9488)
            3 -> Color(0xFF6366F1)
            4 -> Color(0xFFE58A00)
            5 -> Color(0xFFEC5B8C)
            6 -> Color(0xFFC048E8)
            else -> Color(0xFF5B5CE6)
        }
    }
}

object ThemeBitmapLoader {
    private val stickerCache = object : LruCache<String, Bitmap>(6) {}

    fun getCachedStickerBitmap(settings: MonitorSettings, bgRevision: Int, maxDimPx: Int = 192): Bitmap? {
        if (!settings.mascotStickerEnabled) return null
        val key = stickerCacheKey(settings, bgRevision, maxDimPx)
        return stickerCache.get(key)?.takeIf { !it.isRecycled }
    }

    private fun stickerCacheKey(settings: MonitorSettings, bgRevision: Int, maxDimPx: Int): String =
        "${settings.themePackId}|${settings.activeBgSource}|${settings.customStickerUsed}|$maxDimPx|$bgRevision"

    fun loadActiveBackgroundBitmap(
        context: Context,
        settings: MonitorSettings,
        maxDimPx: Int
    ): Bitmap? {
        val storage = FlowStorage.getInstance(context)
        val source = settings.activeBgSource.trim()
        return when {
            source.startsWith("gallery:") -> {
                val fileName = File(source.removePrefix("gallery:")).name
                val file = File(storage.themeGalleryDir(), fileName)
                decodeSampledFromFile(file, maxDimPx)
            }

            source.startsWith("asset:") -> {
                val assetPath = source.removePrefix("asset:").trimStart('/')
                decodeSampledFromAsset(context, assetPath, maxDimPx)
            }

            source == "legacy" -> {
                decodeSampledFromFile(storage.customWallpaperFile(), maxDimPx)
            }

            else -> {
                val packAsset = ThemePackCatalog.findById(settings.themePackId).assetPath
                if (packAsset != null) {
                    decodeSampledFromAsset(context, packAsset, maxDimPx)
                } else if (storage.hasCustomWallpaper()) {
                    decodeSampledFromFile(storage.customWallpaperFile(), maxDimPx)
                } else {
                    storage.listGalleryImages().firstOrNull()?.let { decodeSampledFromFile(it, maxDimPx) }
                }
            }
        }
    }

    fun loadFileThumbnail(file: File, maxDimPx: Int = 260): Bitmap? =
        decodeSampledFromFile(file, maxDimPx)

    fun loadAssetThumbnail(context: Context, assetPath: String, maxDimPx: Int = 260): Bitmap? =
        decodeSampledFromAsset(context, assetPath, maxDimPx)

    fun loadActiveStickerBitmap(
        context: Context,
        settings: MonitorSettings,
        maxDimPx: Int = 192
    ): Bitmap? {
        if (!settings.mascotStickerEnabled) return null
        val storage = FlowStorage.getInstance(context)
        val cacheKey = stickerCacheKey(settings, storage.themeBgRevision.value, maxDimPx)
        stickerCache.get(cacheKey)?.takeIf { !it.isRecycled }?.let { return it }
        if (settings.customStickerUsed && storage.hasCustomSticker()) {
            return decodeSampledFromFile(storage.customStickerFile(), maxDimPx)?.also {
                stickerCache.put(cacheKey, it)
            }
        }
        val pack = ThemePackCatalog.findById(settings.themePackId)
        val packAsset = pack.assetPath
        val base = if (packAsset != null) {
            decodeSampledFromAsset(context, packAsset, 480)
        } else {
            loadActiveBackgroundBitmap(context, settings, 480)
        } ?: return null

        val side = (minOf(base.width, base.height) * 0.68f).toInt().coerceAtLeast(1)
        val cropX = ((base.width - side) / 2).coerceAtLeast(0)
        val cropY = ((base.height * pack.stickerFocusY) - side / 2f).toInt()
            .coerceIn(0, (base.height - side).coerceAtLeast(0))
        val cropped = runCatching {
            Bitmap.createBitmap(base, cropX, cropY, side, side)
        }.getOrNull() ?: return base
        if (cropped !== base) {
            base.recycle()
        }
        val target = maxDimPx.coerceIn(64, 320)
        if (cropped.width <= target && cropped.height <= target) {
            stickerCache.put(cacheKey, cropped)
            return cropped
        }
        val scaled = runCatching {
            Bitmap.createScaledBitmap(cropped, target, target, true)
        }.getOrNull() ?: return cropped.also { stickerCache.put(cacheKey, it) }
        if (scaled !== cropped) {
            cropped.recycle()
        }
        stickerCache.put(cacheKey, scaled)
        return scaled
    }

    private fun decodeSampledFromFile(file: File, maxDimPx: Int): Bitmap? =
        runCatching {
            if (!file.exists() || file.length() <= 0L) return@runCatching null
            decodeSampledStream(maxDimPx) { file.inputStream() }
        }.getOrNull()

    private fun decodeSampledFromAsset(context: Context, assetPath: String, maxDimPx: Int): Bitmap? =
        runCatching {
            decodeSampledStream(maxDimPx) { context.assets.open(assetPath) }
        }.getOrNull()

    private inline fun decodeSampledStream(
        maxDimPx: Int,
        openStream: () -> InputStream
    ): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        openStream().use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (maxDim / (sample * 2) >= maxDimPx) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return openStream().use { BitmapFactory.decodeStream(it, null, decodeOpts) }
    }
}
