package com.iosflow.monitor.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.iosflow.monitor.model.NativeSliderChallenge
import com.iosflow.monitor.model.NativeSliderTrackPoint
import com.iosflow.monitor.ui.theme.ConfigureEdgeToEdgeDialogWindow
import com.iosflow.monitor.ui.theme.LocalLiquidColors
import com.iosflow.monitor.ui.theme.rememberAdaptiveNavInset
import com.iosflow.monitor.ui.theme.rememberAdaptiveTopInset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private data class DecodedSliderBitmaps(
    val bgImage: ImageBitmap,
    val sliderImage: ImageBitmap,
    val bgWidth: Int,
    val bgHeight: Int,
    val sliderWidth: Int,
    val sliderHeight: Int,
    val opaqueLeft: Int,
    val opaqueWidth: Int,
    val isFullCanvasOverlay: Boolean
)

@Composable
fun NativeSliderVerifyDialog(
    challenge: NativeSliderChallenge,
    isSubmitting: Boolean,
    errorHint: String?,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
    onSubmit: (
        dragFraction: Float,
        startTimeMs: Long,
        stopTimeMs: Long,
        track: List<NativeSliderTrackPoint>
    ) -> Unit
) {
    val colors = LocalLiquidColors.current
    val density = LocalDensity.current

    var decoded by remember(challenge.verificationId) { mutableStateOf<DecodedSliderBitmaps?>(null) }
    var decodeFailed by remember(challenge.verificationId) { mutableStateOf(false) }

    LaunchedEffect(challenge.verificationId, challenge.backgroundBase64, challenge.sliderBase64) {
        decodeFailed = false
        decoded = withContext(Dispatchers.Default) {
            val bg = decodeBase64Bitmap(challenge.backgroundBase64)
            val slider = decodeBase64Bitmap(challenge.sliderBase64)
            if (bg == null || slider == null) {
                null
            } else {
                val (left, width) = findOpaqueHorizontalBounds(slider)
                val fullCanvas = slider.width >= (bg.width * 0.9f)
                DecodedSliderBitmaps(
                    bgImage = bg.asImageBitmap(),
                    sliderImage = slider.asImageBitmap(),
                    bgWidth = bg.width,
                    bgHeight = bg.height,
                    sliderWidth = slider.width,
                    sliderHeight = slider.height,
                    opaqueLeft = left,
                    opaqueWidth = width,
                    isFullCanvasOverlay = fullCanvas
                )
            }
        }
        if (decoded == null) {
            decodeFailed = true
        }
    }

    var trackWidthPx by remember { mutableFloatStateOf(0f) }
    var canvasSizePx by remember { mutableStateOf(IntSize.Zero) }
    val knobSizeDp = 46.dp
    val knobSizePx = with(density) { knobSizeDp.toPx() }
    val maxKnobTravelPx = (trackWidthPx - knobSizePx).coerceAtLeast(1f)

    var knobOffsetPx by remember(challenge.verificationId) { mutableFloatStateOf(0f) }
    var dragFraction by remember(challenge.verificationId) { mutableFloatStateOf(0f) }
    var isDragging by remember(challenge.verificationId) { mutableStateOf(false) }

    val cardBg = if (colors.isDark) Color(0xFF1C1C1E) else Color(0xFFFFFFFF)
    val trackBg = if (colors.isDark) Color(0xFF2C2C2E) else Color(0xFFE9E9EE)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = true
        )
    ) {
        ConfigureEdgeToEdgeDialogWindow(allowImeResize = false)
        val topInset = rememberAdaptiveTopInset()
        val navInset = rememberAdaptiveNavInset()

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.50f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                )
                .padding(start = 24.dp, end = 24.dp, top = topInset + 12.dp, bottom = navInset + 12.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(cardBg)
                    .border(
                        width = 0.75.dp,
                        color = colors.glassBorderTop.copy(alpha = if (colors.isDark) 0.16f else 0.75f),
                        shape = RoundedCornerShape(22.dp)
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    )
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "${challenge.carrier.displayName} 安全验证",
                            color = colors.textPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = challenge.tip.ifBlank { "请拖动下方滑块完成拼图对齐" },
                            color = colors.textSecondary,
                            fontSize = 12.sp
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(trackBg)
                                .clickable(enabled = !isSubmitting, onClick = onRefresh),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "换一张",
                                tint = colors.textPrimary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(trackBg)
                                .clickable(onClick = onDismiss),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "关闭",
                                tint = colors.textPrimary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                // Puzzle canvas
                val aspect = (challenge.bgWidth.toFloat() / challenge.bgHeight.coerceAtLeast(1).toFloat())
                    .coerceIn(1.2f, 2.6f)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(aspect)
                        .clip(RoundedCornerShape(14.dp))
                        .background(trackBg)
                        .onSizeChanged { canvasSizePx = it },
                    contentAlignment = Alignment.Center
                ) {
                    val bitmaps = decoded
                    if (bitmaps != null) {
                        Image(
                            bitmap = bitmaps.bgImage,
                            contentDescription = "验证码背景图",
                            contentScale = ContentScale.FillBounds,
                            modifier = Modifier.fillMaxSize()
                        )

                        val boxW = canvasSizePx.width.toFloat().coerceAtLeast(1f)
                        val boxH = canvasSizePx.height.toFloat().coerceAtLeast(1f)
                        val bgW = bitmaps.bgWidth.toFloat().coerceAtLeast(1f)
                        val bgH = bitmaps.bgHeight.toFloat().coerceAtLeast(1f)

                        val pieceWidthFraction = bitmaps.sliderWidth.toFloat() / bgW
                        val pieceHeightFraction = bitmaps.sliderHeight.toFloat() / bgH
                        val pieceDrawW = boxW * pieceWidthFraction
                        val pieceDrawH = boxH * pieceHeightFraction

                        Image(
                            bitmap = bitmaps.sliderImage,
                            contentDescription = "验证码拼图滑块",
                            contentScale = ContentScale.FillBounds,
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .size(
                                    width = with(density) { pieceDrawW.toDp() },
                                    height = with(density) { pieceDrawH.toDp() }
                                )
                                .graphicsLayer {
                                    translationX = if (bitmaps.isFullCanvasOverlay && bitmaps.opaqueLeft > 4) {
                                        val maxBgOffset = (bgW - bitmaps.opaqueWidth.toFloat()).coerceAtLeast(1f)
                                        val bmpShiftX = dragFraction * maxBgOffset - bitmaps.opaqueLeft.toFloat()
                                        bmpShiftX * (boxW / bgW)
                                    } else {
                                        val maxTravel = (boxW - pieceDrawW).coerceAtLeast(0f)
                                        dragFraction * maxTravel
                                    }
                                }
                        )
                    } else if (decodeFailed) {
                        Text(
                            text = "拼图加载失败，请点击右上角刷新",
                            color = colors.accentRed,
                            fontSize = 13.sp
                        )
                    } else {
                        CircularProgressIndicator(
                            modifier = Modifier.size(26.dp),
                            strokeWidth = 2.5.dp,
                            color = colors.accentBlue
                        )
                    }

                    if (isSubmitting) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = 0.42f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.2.dp,
                                    color = Color.White
                                )
                                Text(
                                    text = "正在校验并发送短信...",
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }
                }

                if (!errorHint.isNullOrBlank()) {
                    Text(
                        text = errorHint,
                        color = colors.accentRed,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                // Touch Slider Track (real user gesture only)
                val targetBgW = 300f
                val targetTplW = (targetBgW * (challenge.sliderWidth.toFloat() / challenge.bgWidth.coerceAtLeast(1)))
                    .roundToInt()
                    .coerceIn(20, 280)
                val maxTargetTravel = (targetBgW - targetTplW).coerceAtLeast(1f)

                var startMs by remember(challenge.verificationId) { mutableLongStateOf(0L) }
                var cumY by remember(challenge.verificationId) { mutableFloatStateOf(0f) }
                var lastYNorm by remember(challenge.verificationId) { mutableIntStateOf(0) }
                val gesturePoints = remember(challenge.verificationId) { mutableListOf<NativeSliderTrackPoint>() }
                val fillTint = colors.accentBlue

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp)
                        .clip(CircleShape)
                        .background(trackBg)
                        .border(0.75.dp, colors.dividerColor, CircleShape)
                        .onSizeChanged { trackWidthPx = it.width.toFloat() }
                        .drawBehind {
                            val fillWidthPx = (knobOffsetPx + knobSizePx * 0.5f).coerceIn(0f, size.width)
                            if (fillWidthPx > 0.5f) {
                                val r = size.height * 0.5f
                                drawRoundRect(
                                    color = fillTint.copy(alpha = if (isDragging) 0.24f else 0.14f),
                                    size = Size(fillWidthPx, size.height),
                                    cornerRadius = CornerRadius(r, r)
                                )
                            }
                        }
                ) {
                    Text(
                        text = "按住并向右拖动滑块对齐缺口",
                        color = colors.textSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .graphicsLayer {
                                alpha = if (dragFraction < 0.08f && !isSubmitting) 1f else 0f
                            }
                    )

                    // Draggable Thumb Knob
                    Box(
                        modifier = Modifier
                            .offset { IntOffset(knobOffsetPx.roundToInt(), 0) }
                            .size(knobSizeDp)
                            .clip(CircleShape)
                            .background(colors.accentBlue)
                            .pointerInput(challenge.verificationId, decoded != null, isSubmitting, maxKnobTravelPx) {
                                if (decoded == null || isSubmitting) return@pointerInput
                                detectHorizontalDragGestures(
                                    onDragStart = {
                                        isDragging = true
                                        startMs = System.currentTimeMillis()
                                        cumY = 0f
                                        lastYNorm = 0
                                        gesturePoints.clear()
                                        gesturePoints += NativeSliderTrackPoint(
                                            x = 0,
                                            y = 0,
                                            type = "down",
                                            t = 0
                                        )
                                    },
                                    onHorizontalDrag = { change, dragAmount ->
                                        change.consume()
                                        knobOffsetPx = (knobOffsetPx + dragAmount).coerceIn(0f, maxKnobTravelPx)
                                        dragFraction = (knobOffsetPx / maxKnobTravelPx).coerceIn(0f, 1f)
                                        cumY += (change.position.y - change.previousPosition.y)
                                        val boxH = canvasSizePx.height.toFloat().coerceAtLeast(180f)
                                        val yNorm = ((cumY / boxH) * 180f).roundToInt().coerceIn(-30, 30)
                                        lastYNorm = yNorm
                                        val xNorm = (dragFraction * maxTargetTravel).roundToInt()
                                        val tRel = (System.currentTimeMillis() - startMs).toInt().coerceAtLeast(1)
                                        gesturePoints += NativeSliderTrackPoint(
                                            x = xNorm,
                                            y = yNorm,
                                            type = "move",
                                            t = tRel
                                        )
                                    },
                                    onDragEnd = {
                                        isDragging = false
                                        val stopMs = System.currentTimeMillis().coerceAtLeast(startMs + 40)
                                        val xNorm = (dragFraction * maxTargetTravel).roundToInt()
                                        gesturePoints += NativeSliderTrackPoint(
                                            x = xNorm,
                                            y = lastYNorm,
                                            type = "up",
                                            t = (stopMs - startMs).toInt().coerceAtLeast(1)
                                        )
                                        if (dragFraction > 0.03f) {
                                            onSubmit(dragFraction, startMs, stopMs, gesturePoints.toList())
                                        } else {
                                            knobOffsetPx = 0f
                                            dragFraction = 0f
                                        }
                                    },
                                    onDragCancel = {
                                        isDragging = false
                                        knobOffsetPx = 0f
                                        dragFraction = 0f
                                    }
                                )
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = "拖动滑块",
                            tint = Color.White,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "取消验证",
                        color = colors.accentBlue,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onDismiss)
                            .padding(horizontal = 4.dp, vertical = 4.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "官方接口直连验证",
                        color = colors.textTertiary,
                        fontSize = 11.5.sp
                    )
                }
            }
        }
    }
}

internal fun decodeSliderBase64Bytes(raw: String): ByteArray? {
    val clean = raw.substringAfter("base64,", raw).trim()
    if (clean.isEmpty()) return null
    return runCatching {
        java.util.Base64.getMimeDecoder().decode(clean)
    }.getOrNull()?.takeIf { it.isNotEmpty() }
}

private fun decodeBase64Bitmap(raw: String): Bitmap? {
    val bytes = decodeSliderBase64Bytes(raw) ?: return null
    return runCatching {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }.getOrNull()
}

private fun findOpaqueHorizontalBounds(bitmap: Bitmap): Pair<Int, Int> {
    val w = bitmap.width
    val h = bitmap.height
    if (w <= 0 || h <= 0) return 0 to 1
    val pixels = IntArray(w * h)
    bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
    var minX = w
    var maxX = -1
    var y = 0
    while (y < h) {
        val rowOffset = y * w
        var x = 0
        while (x < w) {
            val alpha = (pixels[rowOffset + x] ushr 24) and 0xFF
            if (alpha > 40) {
                if (x < minX) minX = x
                if (x > maxX) maxX = x
            }
            x++
        }
        y += 2
    }
    return if (maxX >= minX) {
        minX to (maxX - minX + 1)
    } else {
        0 to w
    }
}
