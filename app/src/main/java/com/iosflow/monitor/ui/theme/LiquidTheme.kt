package com.iosflow.monitor.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.os.Build
import android.util.LruCache
import android.view.ViewGroup
import android.view.WindowInsets as AndroidWindowInsets
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.tappableElement
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.iosflow.monitor.data.FlowStorage
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.ThemePreference
import com.iosflow.monitor.ui.components.LiquidBackdropHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Immutable
data class LiquidColors(
    val isDark: Boolean,
    val bgGradientTop: Color,
    val bgGradientMid: Color,
    val bgGradientBottom: Color,
    val ambientBlob1: Color,
    val ambientBlob2: Color,
    val glassSurface: Color,
    val glassSurfaceStrong: Color,
    val glassBorderTop: Color,
    val glassBorderBottom: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val accentBlue: Color,
    val accentGreen: Color,
    val accentOrange: Color,
    val accentRed: Color,
    val accentCyan: Color,
    val dividerColor: Color,
    val pillTrack: Color,
    val pillSelected: Color
)

private val LightLiquidColors = LiquidColors(
    isDark = false,
    bgGradientTop = Color(0xFFF2F2F7),
    bgGradientMid = Color(0xFFF2F2F7),
    bgGradientBottom = Color(0xFFF2F2F7),
    ambientBlob1 = Color(0x3870B8FF),
    ambientBlob2 = Color(0x28A78BFA),
    glassSurface = Color(0xF5FFFFFF),
    glassSurfaceStrong = Color(0xFFFFFFFF),
    glassBorderTop = Color(0xCCFFFFFF),
    glassBorderBottom = Color(0x14000000),
    textPrimary = Color(0xFF000000),
    textSecondary = Color(0x993C3C43),
    textTertiary = Color(0x4D3C3C43),
    accentBlue = Color(0xFF007AFF),
    accentGreen = Color(0xFF34C759),
    accentOrange = Color(0xFFFF9500),
    accentRed = Color(0xFFFF3B30),
    accentCyan = Color(0xFF32ADE6),
    dividerColor = Color(0x223C3C43),
    pillTrack = Color(0x1F767680),
    pillSelected = Color(0xFFFFFFFF)
)

private val DarkLiquidColors = LiquidColors(
    isDark = true,
    bgGradientTop = Color(0xFF000000),
    bgGradientMid = Color(0xFF000000),
    bgGradientBottom = Color(0xFF000000),
    ambientBlob1 = Color(0x220A84FF),
    ambientBlob2 = Color(0x185E5CE6),
    glassSurface = Color(0xF01C1C1E),
    glassSurfaceStrong = Color(0xFA2C2C2E),
    glassBorderTop = Color(0x1FFFFFFF),
    glassBorderBottom = Color(0x08FFFFFF),
    textPrimary = Color(0xFFFFFFFF),
    textSecondary = Color(0x99EBEBF5),
    textTertiary = Color(0x4DEBEBF5),
    accentBlue = Color(0xFF0A84FF),
    accentGreen = Color(0xFF30D158),
    accentOrange = Color(0xFFFF9F0A),
    accentRed = Color(0xFFFF453A),
    accentCyan = Color(0xFF64D2FF),
    dividerColor = Color(0x38545458),
    pillTrack = Color(0x3D767680),
    pillSelected = Color(0xFF636366)
)

val LocalLiquidColors = staticCompositionLocalOf { LightLiquidColors }

@Immutable
data class SafeSystemInsets(
    val top: Dp = 28.dp,
    val bottom: Dp = 20.dp
)

val LocalSafeInsets = staticCompositionLocalOf { SafeSystemInsets() }

@Composable
fun rememberAdaptiveTopInset(): Dp {
    val localTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    return maxOf(localTop, LocalSafeInsets.current.top)
}

@Composable
fun rememberAdaptiveNavInset(): Dp {
    val localBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    return maxOf(localBottom, LocalSafeInsets.current.bottom)
}

@Composable
fun rememberAdaptiveBottomOrImeInset(): Dp {
    val imeBottom = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
    return maxOf(rememberAdaptiveNavInset(), imeBottom)
}

@Composable
fun ConfigureEdgeToEdgeDialogWindow(
    allowImeResize: Boolean = false,
    disableWindowAnimation: Boolean = true
) {
    val view = LocalView.current
    val dialogWindow = (view.parent as? DialogWindowProvider)?.window ?: return
    val isDark = LocalLiquidColors.current.isDark
    // Apply window layout flags synchronously during initial composition BEFORE the first
    // measure/layout pass so the dialog never renders Frame 1 below the status-bar cutout
    // and jumps upward by ~42dp on Frame 2.
    remember(dialogWindow, allowImeResize, disableWindowAnimation) {
        WindowCompat.setDecorFitsSystemWindows(dialogWindow, false)
        dialogWindow.setBackgroundDrawableResource(android.R.color.transparent)
        dialogWindow.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        if (disableWindowAnimation) {
            dialogWindow.setWindowAnimations(0)
        }
        dialogWindow.addFlags(
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS
        )
        @Suppress("DEPRECATION")
        dialogWindow.clearFlags(
            WindowManager.LayoutParams.FLAG_LAYOUT_INSET_DECOR or
                WindowManager.LayoutParams.FLAG_DIM_BEHIND
        )
        @Suppress("DEPRECATION")
        dialogWindow.statusBarColor = AndroidColor.TRANSPARENT
        @Suppress("DEPRECATION")
        dialogWindow.navigationBarColor = AndroidColor.TRANSPARENT
        @Suppress("DEPRECATION")
        dialogWindow.setSoftInputMode(
            if (allowImeResize) WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            else WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        )
        dialogWindow.attributes = dialogWindow.attributes.apply {
            dimAmount = 0f
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                fitInsetsTypes = if (allowImeResize) AndroidWindowInsets.Type.ime() else 0
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        true
    }
    SideEffect {
        WindowCompat.getInsetsController(dialogWindow, view).apply {
            isAppearanceLightStatusBars = !isDark
            isAppearanceLightNavigationBars = !isDark
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * In-window full-screen sub-page host rendered directly inside [MainActivity]'s already
 * edge-to-edge window. Eliminates separate Android [android.app.Dialog] window creation,
 * OEM dialog bounce animations, and first-frame status-bar/cutout relayout jumps.
 */
@Composable
fun FullScreenSubPageHost(
    onDismiss: () -> Unit,
    overlayHeader: (@Composable BoxScope.() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit
) {
    BackHandler(onBack = onDismiss)
    val consumeTouchSource = remember { MutableInteractionSource() }
    val rootMod = Modifier
        .fillMaxSize()
        .clickable(
            interactionSource = consumeTouchSource,
            indication = null,
            onClick = {}
        )
    if (overlayHeader != null) {
        LiquidBackdropHost(
            modifier = rootMod,
            backdropContent = {
                LiquidBackground(
                    modifier = Modifier.fillMaxSize(),
                    content = content
                )
            },
            overlayContent = overlayHeader
        )
    } else {
        LiquidBackground(
            modifier = rootMod,
            content = content
        )
    }
}

fun carrierColor(carrier: Carrier): Color = when (carrier) {
    Carrier.UNICOM -> Color(0xFFFF3B30)
    Carrier.TELECOM -> Color(0xFF007AFF)
    Carrier.MOBILE -> Color(0xFF00A8E8)
}

@Composable
fun LiquidGlassTheme(
    themePreference: ThemePreference,
    themePackId: String = "classic",
    cardAlphaPermille: Int = 1000,
    content: @Composable () -> Unit
) {
    val isDark = when (themePreference) {
        ThemePreference.SYSTEM -> isSystemInDarkTheme()
        ThemePreference.LIGHT -> false
        ThemePreference.DARK -> true
    }

    val pack = ThemePackCatalog.findById(themePackId)
    val baseDefault = if (isDark) DarkLiquidColors else LightLiquidColors
    val baseLiquid = if (pack.id == "classic") {
        baseDefault
    } else if (isDark) {
        baseDefault.copy(
            bgGradientTop = pack.darkBgTop,
            bgGradientMid = pack.darkBgTop,
            bgGradientBottom = pack.darkBgTop,
            ambientBlob1 = pack.darkAmbientBlob1,
            ambientBlob2 = pack.darkAmbientBlob2,
            glassSurface = pack.darkGlassSurface,
            glassSurfaceStrong = pack.darkGlassSurfaceStrong,
            accentBlue = pack.accentColor
        )
    } else {
        baseDefault.copy(
            bgGradientTop = pack.lightBgTop,
            bgGradientMid = pack.lightBgTop,
            bgGradientBottom = pack.lightBgTop,
            ambientBlob1 = pack.lightAmbientBlob1,
            ambientBlob2 = pack.lightAmbientBlob2,
            glassSurface = pack.lightGlassSurface,
            glassSurfaceStrong = pack.lightGlassSurfaceStrong,
            accentBlue = pack.accentColor
        )
    }
    val liquidColors = if (cardAlphaPermille >= 999) {
        baseLiquid.copy(
            glassSurface = baseLiquid.glassSurface.copy(alpha = 1f),
            glassSurfaceStrong = baseLiquid.glassSurfaceStrong.copy(alpha = 1f)
        )
    } else {
        val a = (cardAlphaPermille / 1000f).coerceIn(0.20f, 0.98f)
        baseLiquid.copy(
            glassSurface = baseLiquid.glassSurface.copy(alpha = a),
            glassSurfaceStrong = baseLiquid.glassSurfaceStrong.copy(alpha = (a + 0.10f).coerceAtMost(0.96f))
        )
    }

    val materialScheme = if (isDark) {
        darkColorScheme(
            primary = liquidColors.accentBlue,
            onPrimary = Color.White,
            secondary = liquidColors.accentCyan,
            onSecondary = Color.Black,
            background = liquidColors.bgGradientTop,
            onBackground = liquidColors.textPrimary,
            surface = liquidColors.glassSurfaceStrong,
            onSurface = liquidColors.textPrimary,
            surfaceVariant = liquidColors.glassSurface,
            onSurfaceVariant = liquidColors.textSecondary,
            error = liquidColors.accentRed,
            onError = Color.White,
            outline = liquidColors.dividerColor
        )
    } else {
        lightColorScheme(
            primary = liquidColors.accentBlue,
            onPrimary = Color.White,
            secondary = liquidColors.accentCyan,
            onSecondary = Color.White,
            background = liquidColors.bgGradientTop,
            onBackground = liquidColors.textPrimary,
            surface = liquidColors.glassSurfaceStrong,
            onSurface = liquidColors.textPrimary,
            surfaceVariant = liquidColors.glassSurface,
            onSurfaceVariant = liquidColors.textSecondary,
            error = liquidColors.accentRed,
            onError = Color.White,
            outline = liquidColors.dividerColor
        )
    }

    val sysBars = WindowInsets.systemBars.asPaddingValues()
    val navBars = WindowInsets.navigationBars.asPaddingValues()
    val tappable = WindowInsets.tappableElement.asPaddingValues()
    val safeTop = maxOf(sysBars.calculateTopPadding(), 28.dp)
    val safeBottom = maxOf(
        sysBars.calculateBottomPadding(),
        navBars.calculateBottomPadding(),
        tappable.calculateBottomPadding(),
        20.dp
    )

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = view.context.findActivity()?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !isDark
                isAppearanceLightNavigationBars = !isDark
            }
        }
    }

    CompositionLocalProvider(
        LocalLiquidColors provides liquidColors,
        LocalSafeInsets provides SafeSystemInsets(top = safeTop, bottom = safeBottom)
    ) {
        MaterialTheme(
            colorScheme = materialScheme,
            content = content
        )
    }
}

private val BlurredWallpaperCache = object : LruCache<String, ImageBitmap>(2) {}

@Composable
fun LiquidBackground(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val colors = LocalLiquidColors.current
    val context = LocalContext.current
    val storage = remember(context) { FlowStorage.getInstance(context) }
    val settings by storage.settings.collectAsStateWithLifecycle()
    val bgRevision by storage.themeBgRevision.collectAsStateWithLifecycle()
    val safeRadius = settings.customAppBgBlurDp.coerceIn(0, 25)
    val cacheKey = if (settings.customAppBgEnabled) {
        "${settings.themePackId}|${settings.activeBgSource}|$safeRadius|$bgRevision"
    } else {
        ""
    }
    var wallpaperBitmap by remember(cacheKey) {
        mutableStateOf(if (cacheKey.isNotEmpty()) BlurredWallpaperCache.get(cacheKey) else null)
    }

    LaunchedEffect(cacheKey) {
        if (cacheKey.isEmpty()) {
            wallpaperBitmap = null
            return@LaunchedEffect
        }
        val cached = BlurredWallpaperCache.get(cacheKey)
        if (cached != null) {
            wallpaperBitmap = cached
            return@LaunchedEffect
        }
        wallpaperBitmap = withContext(Dispatchers.Default) {
            BlurredWallpaperCache.get(cacheKey)?.let { return@withContext it }
            val decoded = ThemeBitmapLoader.loadActiveBackgroundBitmap(context, settings, 1440)
                ?: return@withContext null
            val finalBmp = if (safeRadius > 0) {
                val blurred = fastStackBoxBlur(decoded, safeRadius)
                if (blurred !== decoded) decoded.recycle()
                blurred
            } else {
                decoded
            }
            finalBmp.asImageBitmap().also { img ->
                BlurredWallpaperCache.put(cacheKey, img)
            }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRect(color = colors.bgGradientTop)

            // Whisper-soft top iridescence (kept above the scroll area so cards & dock stay crisp)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        colors.ambientBlob1,
                        Color.Transparent
                    ),
                    center = Offset(size.width * 0.20f, size.height * 0.06f),
                    radius = size.minDimension * 0.72f
                ),
                center = Offset(size.width * 0.20f, size.height * 0.06f),
                radius = size.minDimension * 0.72f
            )

            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        colors.ambientBlob2,
                        Color.Transparent
                    ),
                    center = Offset(size.width * 0.85f, size.height * 0.12f),
                    radius = size.minDimension * 0.64f
                ),
                center = Offset(size.width * 0.85f, size.height * 0.12f),
                radius = size.minDimension * 0.64f
            )
        }

        val activeWallpaper = wallpaperBitmap
        if (settings.customAppBgEnabled && activeWallpaper != null) {
            val alphaFloat = if (colors.isDark) {
                (settings.customAppBgNightAlphaPermille / 1000f).coerceIn(0.05f, 0.95f)
            } else {
                (settings.customAppBgAlphaPermille / 1000f).coerceIn(0.05f, 0.95f)
            }
            Image(
                bitmap = activeWallpaper,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = alphaFloat,
                modifier = Modifier.fillMaxSize()
            )
        }

        content()
    }
}

/**
 * Pure-Kotlin 2-pass separable box blur on downsampled ARGB_8888 wallpaper bitmaps.
 * Zero native/RenderEffect crashes across Android 8..16.
 */
private fun fastStackBoxBlur(src: Bitmap, radius: Int): Bitmap {
    val scale = if (radius >= 10) 4 else 2
    val smallW = (src.width / scale).coerceAtLeast(16)
    val smallH = (src.height / scale).coerceAtLeast(16)
    val bmp = Bitmap.createScaledBitmap(src, smallW, smallH, true)
        .let { if (it.config != Bitmap.Config.ARGB_8888) it.copy(Bitmap.Config.ARGB_8888, true) else it }
    val w = bmp.width
    val h = bmp.height
    val pixels = IntArray(w * h)
    val tmp = IntArray(w * h)
    bmp.getPixels(pixels, 0, w, 0, 0, w, h)
    val r = (radius / scale).coerceIn(1, 14)

    repeat(2) {
        // Horizontal pass
        for (y in 0 until h) {
            val rowOff = y * w
            var aSum = 0; var rSum = 0; var gSum = 0; var bSum = 0
            for (dx in -r..r) {
                val px = pixels[rowOff + dx.coerceIn(0, w - 1)]
                aSum += (px ushr 24) and 0xFF
                rSum += (px ushr 16) and 0xFF
                gSum += (px ushr 8) and 0xFF
                bSum += px and 0xFF
            }
            val div = 2 * r + 1
            for (x in 0 until w) {
                tmp[rowOff + x] = ((aSum / div) shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                val remPx = pixels[rowOff + (x - r).coerceIn(0, w - 1)]
                val addPx = pixels[rowOff + (x + r + 1).coerceIn(0, w - 1)]
                aSum += ((addPx ushr 24) and 0xFF) - ((remPx ushr 24) and 0xFF)
                rSum += ((addPx ushr 16) and 0xFF) - ((remPx ushr 16) and 0xFF)
                gSum += ((addPx ushr 8) and 0xFF) - ((remPx ushr 8) and 0xFF)
                bSum += (addPx and 0xFF) - (remPx and 0xFF)
            }
        }
        // Vertical pass
        for (x in 0 until w) {
            var aSum = 0; var rSum = 0; var gSum = 0; var bSum = 0
            for (dy in -r..r) {
                val px = tmp[dy.coerceIn(0, h - 1) * w + x]
                aSum += (px ushr 24) and 0xFF
                rSum += (px ushr 16) and 0xFF
                gSum += (px ushr 8) and 0xFF
                bSum += px and 0xFF
            }
            val div = 2 * r + 1
            for (y in 0 until h) {
                pixels[y * w + x] = ((aSum / div) shl 24) or ((rSum / div) shl 16) or ((gSum / div) shl 8) or (bSum / div)
                val remPx = tmp[(y - r).coerceIn(0, h - 1) * w + x]
                val addPx = tmp[(y + r + 1).coerceIn(0, h - 1) * w + x]
                aSum += ((addPx ushr 24) and 0xFF) - ((remPx ushr 24) and 0xFF)
                rSum += ((addPx ushr 16) and 0xFF) - ((remPx ushr 16) and 0xFF)
                gSum += ((addPx ushr 8) and 0xFF) - ((remPx ushr 8) and 0xFF)
                bSum += (addPx and 0xFF) - (remPx and 0xFF)
            }
        }
    }
    bmp.setPixels(pixels, 0, w, 0, 0, w, h)
    return bmp
}
