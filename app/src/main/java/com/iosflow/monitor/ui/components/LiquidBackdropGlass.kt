package com.iosflow.monitor.ui.components

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.iosflow.monitor.ui.theme.LocalLiquidColors
import com.iosflow.monitor.ui.theme.rememberAdaptiveTopInset

@Immutable
data class LiquidBackdropState(
    val layer: GraphicsLayer,
    val hostRootOffset: Offset
)

val LocalLiquidBackdrop = staticCompositionLocalOf<LiquidBackdropState?> { null }

/**
 * Records [backdropContent] (wallpaper + full-bleed scrolling lists) into a zero-copy GPU
 * [GraphicsLayer] so floating top headers and bottom capsule docks in [overlayContent] can
 * render true live iOS Liquid Glass backdrop blur without re-composing or full-screen blurring.
 */
@Composable
fun LiquidBackdropHost(
    modifier: Modifier = Modifier,
    backdropContent: @Composable BoxScope.() -> Unit,
    overlayContent: @Composable BoxScope.() -> Unit
) {
    val graphicsLayer = rememberGraphicsLayer()
    var hostOffset by remember { mutableStateOf(Offset.Zero) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                hostOffset = coords.positionInRoot()
            }
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawWithContent {
                    graphicsLayer.record {
                        this@drawWithContent.drawContent()
                    }
                    drawLayer(graphicsLayer)
                },
            content = backdropContent
        )

        val state = remember(graphicsLayer, hostOffset) {
            LiquidBackdropState(layer = graphicsLayer, hostRootOffset = hostOffset)
        }
        CompositionLocalProvider(LocalLiquidBackdrop provides state) {
            Box(modifier = Modifier.fillMaxSize(), content = overlayContent)
        }
    }
}

/**
 * Renders live GPU-blurred backdrop pixels inside a clipped glass surface (such as the floating
 * bottom capsule dock or floating header pills), with overscan bleed so colors approaching the
 * rim refract smoothly without clamped-border artifacts.
 */
@Composable
fun LiquidRealGlassBox(
    modifier: Modifier = Modifier,
    shape: Shape = CircleShape,
    blurRadius: Dp = 26.dp,
    tintColor: Color? = null,
    showSpecularRim: Boolean = true,
    shadowElevation: Dp = 6.dp,
    contentAlignment: Alignment = Alignment.Center,
    content: @Composable BoxScope.() -> Unit
) {
    val colors = LocalLiquidColors.current
    val backdrop = LocalLiquidBackdrop.current
    val supportsRenderEffect = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val density = LocalDensity.current
    val blurPx = with(density) { blurRadius.toPx() }
    var surfaceOffset by remember { mutableStateOf(Offset.Zero) }

    val resolvedTint = tintColor ?: if (supportsRenderEffect && backdrop != null) {
        if (colors.isDark) Color(0xFF16161C).copy(alpha = 0.40f)
        else Color(0xFFFFFFFF).copy(alpha = 0.42f)
    } else {
        if (colors.isDark) Color(0xFF1C1C22).copy(alpha = 0.86f)
        else Color(0xFFFFFFFF).copy(alpha = 0.88f)
    }

    val specularBrush = remember(colors.isDark) {
        if (colors.isDark) {
            Brush.linearGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.44f),
                    Color.White.copy(alpha = 0.12f),
                    Color(0xFF64D2FF).copy(alpha = 0.30f)
                ),
                start = Offset.Zero,
                end = Offset(420f, 180f)
            )
        } else {
            Brush.linearGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.96f),
                    Color(0xFF94A3B8).copy(alpha = 0.32f),
                    Color.White.copy(alpha = 0.88f)
                ),
                start = Offset.Zero,
                end = Offset(420f, 180f)
            )
        }
    }

    Box(
        modifier = modifier
            .onGloballyPositioned { coords ->
                surfaceOffset = coords.positionInRoot()
            }
            .then(
                if (shadowElevation > 0.dp) {
                    Modifier.shadow(
                        elevation = shadowElevation,
                        shape = shape,
                        ambientColor = Color.Black.copy(alpha = if (colors.isDark) 0.42f else 0.14f),
                        spotColor = Color.Black.copy(alpha = if (colors.isDark) 0.45f else 0.16f)
                    )
                } else Modifier
            )
            .clip(shape)
            .then(
                if (showSpecularRim) Modifier.border(0.95.dp, specularBrush, shape)
                else Modifier
            ),
        contentAlignment = contentAlignment
    ) {
        if (supportsRenderEffect && backdrop != null) {
            val bleedDp = 28.dp
            val baseBg = colors.bgGradientTop
            Spacer(
                modifier = Modifier
                    .matchParentSize()
                    .layout { measurable, constraints ->
                        val bleedPx = bleedDp.roundToPx()
                        val w = (constraints.maxWidth + bleedPx * 2).coerceAtLeast(1)
                        val h = (constraints.maxHeight + bleedPx * 2).coerceAtLeast(1)
                        val placeable = measurable.measure(Constraints.fixed(w, h))
                        layout(constraints.maxWidth, constraints.maxHeight) {
                            placeable.place(-bleedPx, -bleedPx)
                        }
                    }
                    .graphicsLayer {
                        renderEffect = BlurEffect(blurPx, blurPx, TileMode.Clamp)
                    }
                    .drawBehind {
                        drawRect(baseBg)
                        val bleedPx = bleedDp.toPx()
                        val dx = (surfaceOffset.x - backdrop.hostRootOffset.x) - bleedPx
                        val dy = (surfaceOffset.y - backdrop.hostRootOffset.y) - bleedPx
                        drawContext.canvas.save()
                        drawContext.canvas.translate(-dx, -dy)
                        drawLayer(backdrop.layer)
                        drawContext.canvas.restore()
                    }
            )
        }

        // Subtle translucent glass body + inner top specular sheen
        Spacer(
            modifier = Modifier
                .matchParentSize()
                .background(resolvedTint)
                .background(
                    Brush.verticalGradient(
                        colors = if (colors.isDark) {
                            listOf(Color.White.copy(alpha = 0.08f), Color.Transparent)
                        } else {
                            listOf(Color.White.copy(alpha = 0.34f), Color.White.copy(alpha = 0.04f))
                        }
                    )
                )
        )

        content()
    }
}

/**
 * Progressive top translucent frosted-glass blur bar ("上透明毛玻璃"):
 * Blurs live scrolling content underneath the status bar and top controls, smoothly feathering
 * into 100% transparency at the bottom edge so scrolling cards glide seamlessly underneath
 * without a hard opaque banner cut-off.
 */
@Composable
fun LiquidProgressiveTopBar(
    modifier: Modifier = Modifier,
    blurRadius: Dp = 26.dp,
    featherBottomDp: Dp = 16.dp,
    accentGlow: Color? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = LocalLiquidColors.current
    val backdrop = LocalLiquidBackdrop.current
    val supportsRenderEffect = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val density = LocalDensity.current
    val blurPx = with(density) { blurRadius.toPx() }
    var barOffset by remember { mutableStateOf(Offset.Zero) }

    val veilColor = if (supportsRenderEffect && backdrop != null) {
        if (colors.isDark) Color(0xFF08080C).copy(alpha = 0.34f)
        else Color(0xFFF8F9FC).copy(alpha = 0.38f)
    } else {
        if (colors.isDark) Color(0xFF0E0E12).copy(alpha = 0.82f)
        else Color(0xFFF5F6FA).copy(alpha = 0.85f)
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .onGloballyPositioned { coords ->
                barOffset = coords.positionInRoot()
            }
    ) {
        // Masked progressive backdrop blur layer (feathers smoothly to 0% alpha at the bottom)
        Box(
            modifier = Modifier
                .matchParentSize()
                .graphicsLayer {
                    compositingStrategy = CompositingStrategy.Offscreen
                }
                .drawWithContent {
                    drawContent()
                    val h = size.height.coerceAtLeast(1f)
                    val featherPx = featherBottomDp.toPx().coerceAtMost(h * 0.45f)
                    val solidStop = ((h - featherPx) / h).coerceIn(0.45f, 0.96f)
                    drawRect(
                        brush = Brush.verticalGradient(
                            0.0f to Color.Black,
                            solidStop to Color.Black,
                            1.0f to Color.Transparent
                        ),
                        blendMode = BlendMode.DstIn
                    )
                }
        ) {
            if (supportsRenderEffect && backdrop != null) {
                val bleedBottomDp = 28.dp
                val baseBg = colors.bgGradientTop
                Spacer(
                    modifier = Modifier
                        .matchParentSize()
                        .layout { measurable, constraints ->
                            // Bleed ONLY downward into on-screen pixels so y=0 clamps cleanly
                            // at 100% alpha with zero unblurred bleed-through behind the status bar.
                            val bleedPx = bleedBottomDp.roundToPx()
                            val w = constraints.maxWidth.coerceAtLeast(1)
                            val h = (constraints.maxHeight + bleedPx).coerceAtLeast(1)
                            val placeable = measurable.measure(Constraints.fixed(w, h))
                            layout(constraints.maxWidth, constraints.maxHeight) {
                                placeable.place(0, 0)
                            }
                        }
                        .graphicsLayer {
                            renderEffect = BlurEffect(blurPx, blurPx, TileMode.Clamp)
                        }
                        .drawBehind {
                            drawRect(baseBg)
                            val dx = barOffset.x - backdrop.hostRootOffset.x
                            val dy = barOffset.y - backdrop.hostRootOffset.y
                            drawContext.canvas.save()
                            drawContext.canvas.translate(-dx, -dy)
                            drawLayer(backdrop.layer)
                            drawContext.canvas.restore()
                        }
                )
            }
            Spacer(
                modifier = Modifier
                    .matchParentSize()
                    .background(veilColor)
                    .then(
                        if (accentGlow != null) {
                            Modifier.background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        accentGlow.copy(alpha = if (colors.isDark) 0.16f else 0.12f),
                                        Color.Transparent
                                    )
                                )
                            )
                        } else Modifier
                    )
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = featherBottomDp),
            content = content
        )
    }
}

/**
 * Subtle progressive frosted glass status-bar scrim for Large-Title main tabs (`账号`, `监控`, `设置`),
 * keeping the status bar crystal-legible as cards scroll underneath to the top edge of the screen.
 */
@Composable
fun LiquidStatusBarGlassScrim(modifier: Modifier = Modifier) {
    val topInset = rememberAdaptiveTopInset()
    LiquidProgressiveTopBar(
        modifier = modifier,
        blurRadius = 22.dp,
        featherBottomDp = 14.dp
    ) {
        Spacer(modifier = Modifier.height(topInset + 4.dp))
    }
}

/**
 * Standard translucent frosted-glass navigation header for all secondary sub-pages.
 */
@Composable
fun LiquidSubPageGlassHeader(
    title: String,
    subtitle: String? = null,
    subtitleColor: Color? = null,
    backText: String = "返回",
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    trailingContent: (@Composable RowScope.() -> Unit)? = null,
    bottomExtraContent: (@Composable ColumnScope.() -> Unit)? = null
) {
    val colors = LocalLiquidColors.current
    val topInset = rememberAdaptiveTopInset()

    LiquidProgressiveTopBar(
        modifier = modifier,
        blurRadius = 26.dp,
        featherBottomDp = 12.dp
    ) {
        Spacer(modifier = Modifier.height(topInset))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .padding(horizontal = 14.dp)
        ) {
            LiquidRealGlassBox(
                shape = CircleShape,
                blurRadius = 18.dp,
                tintColor = if (colors.isDark) Color.White.copy(alpha = 0.10f) else Color.White.copy(alpha = 0.56f),
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .clickable(onClick = onBack)
            ) {
                Text(
                    text = backText,
                    color = colors.accentBlue,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 13.dp, vertical = 6.dp)
                )
            }

            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 76.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = title,
                    color = colors.textPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        color = subtitleColor ?: colors.textSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (trailingContent != null) {
                Row(
                    modifier = Modifier.align(Alignment.CenterEnd),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    content = trailingContent
                )
            }
        }
        if (bottomExtraContent != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 4.dp),
                content = bottomExtraContent
            )
        }
    }
}

/**
 * Progressive bottom frosted blur feather behind the floating dock ("下透明毛玻璃"):
 * Softly blurs text right under the floating tab dock & gesture pill while keeping the bottom
 * edge completely transparent and seamless like iOS 26 Coolapk Liquid Glass.
 */
@Composable
fun LiquidBottomProgressiveScrim(
    height: Dp,
    modifier: Modifier = Modifier
) {
    val colors = LocalLiquidColors.current
    val backdrop = LocalLiquidBackdrop.current
    val supportsRenderEffect = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val density = LocalDensity.current
    val blurPx = with(density) { 18.dp.toPx() }
    var scrimOffset by remember { mutableStateOf(Offset.Zero) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .onGloballyPositioned { coords ->
                scrimOffset = coords.positionInRoot()
            }
            .graphicsLayer {
                compositingStrategy = CompositingStrategy.Offscreen
            }
            .drawWithContent {
                drawContent()
                drawRect(
                    brush = Brush.verticalGradient(
                        0.0f to Color.Transparent,
                        0.58f to Color.Black.copy(alpha = 0.65f),
                        1.0f to Color.Black
                    ),
                    blendMode = BlendMode.DstIn
                )
            }
    ) {
        if (supportsRenderEffect && backdrop != null) {
            val bleedTopDp = 24.dp
            val baseBg = colors.bgGradientBottom
            Spacer(
                modifier = Modifier
                    .matchParentSize()
                    .layout { measurable, constraints ->
                        // Bleed ONLY upward into on-screen pixels so bottom=screenHeight clamps at 100% alpha.
                        val bleedPx = bleedTopDp.roundToPx()
                        val w = constraints.maxWidth.coerceAtLeast(1)
                        val h = (constraints.maxHeight + bleedPx).coerceAtLeast(1)
                        val placeable = measurable.measure(Constraints.fixed(w, h))
                        layout(constraints.maxWidth, constraints.maxHeight) {
                            placeable.place(0, -bleedPx)
                        }
                    }
                    .graphicsLayer {
                        renderEffect = BlurEffect(blurPx, blurPx, TileMode.Clamp)
                    }
                    .drawBehind {
                        drawRect(baseBg)
                        val bleedPx = bleedTopDp.toPx()
                        val dx = scrimOffset.x - backdrop.hostRootOffset.x
                        val dy = (scrimOffset.y - backdrop.hostRootOffset.y) - bleedPx
                        drawContext.canvas.save()
                        drawContext.canvas.translate(-dx, -dy)
                        drawLayer(backdrop.layer)
                        drawContext.canvas.restore()
                    }
            )
        }
        Spacer(
            modifier = Modifier
                .matchParentSize()
                .background(
                    if (colors.isDark) Color(0xFF06060A).copy(alpha = 0.22f)
                    else Color(0xFFF6F7FB).copy(alpha = 0.24f)
                )
        )
    }
}
