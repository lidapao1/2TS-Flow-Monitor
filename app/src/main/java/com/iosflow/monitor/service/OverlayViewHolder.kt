package com.iosflow.monitor.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.iosflow.monitor.data.FlowCalculator
import com.iosflow.monitor.data.FlowStorage
import com.iosflow.monitor.data.OverlayTemplateEngine
import com.iosflow.monitor.model.BucketCategory
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.MonitorSettings
import com.iosflow.monitor.network.ExitIpResolver
import com.iosflow.monitor.network.NetworkEnvSnapshot
import com.iosflow.monitor.network.RedactedLogFormatter
import com.iosflow.monitor.ui.theme.ThemeBitmapLoader
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/**
 * Owns the floating overlay Android [View] hierarchy (Dynamic Island single-line capsule,
 * 1TS 4-row monitor card, expanded control card, mini edge capsule, and 1TS custom template renderer),
 * keeping [FloatWindowService] focused on service lifecycle, polling, and window coordinates.
 */
@SuppressLint("SetTextI18n")
internal class OverlayViewHolder(
    private val context: Context,
    private val storage: FlowStorage,
    private val onCycleAccount: () -> Unit,
    private val onRefreshClick: () -> Unit,
    private val onResetClick: () -> Unit,
    private val onMiniCollapseClick: () -> Unit
) {

    private lateinit var overlayMascotView: ImageView
    private lateinit var contentColumn: LinearLayout

    // Compact / 1TS standard views
    private lateinit var compactContainer: LinearLayout
    private lateinit var compactRow: LinearLayout
    private lateinit var carrierDotView: View
    private lateinit var compactMainText: TextView
    private lateinit var compactJumpText: TextView
    private lateinit var compactFreeText: TextView
    private lateinit var standardDividerView: View
    private lateinit var standardGridContainer: LinearLayout
    private lateinit var row2LeftText: TextView
    private lateinit var row2RightText: TextView
    private lateinit var row3LeftText: TextView
    private lateinit var row3RightText: TextView
    private lateinit var row4LeftText: TextView
    private lateinit var row4RightText: TextView
    private lateinit var compactSubText: TextView
    private lateinit var customLinesContainer: LinearLayout

    // Expanded views
    private lateinit var expandedContainer: LinearLayout
    private lateinit var expandedDefaultContainer: LinearLayout
    private lateinit var expandedCustomLinesContainer: LinearLayout
    private lateinit var expandedActionsRow: LinearLayout
    private lateinit var expandedDotView: View
    private lateinit var expandedTitleText: TextView
    private lateinit var expandedBadgeText: TextView
    private lateinit var monthTotalValueText: TextView
    private lateinit var domesticValueText: TextView
    private lateinit var directValueText: TextView
    private lateinit var jumpValueText: TextView
    private lateinit var freeDeltaValueText: TextView
    private lateinit var netEnvValueText: TextView
    private lateinit var refreshTimeText: TextView
    private lateinit var errorBannerText: TextView
    private lateinit var refreshBtn: TextView
    private lateinit var resetBtn: TextView
    private lateinit var miniCollapseBtn: TextView

    private var cachedOverlayBgBitmap: Bitmap? = null
    private var cachedOverlayBgKey: String = ""
    private var cachedOverlayStickerBitmap: Bitmap? = null
    private var cachedOverlayStickerKey: String = ""
    private var cachedDotColor: Int = 0
    private var cachedRootBgKey: String = ""
    private var cachedCompactJumpBgColor: Int = 0
    private var cachedExpandedJumpBgColor: Int = 0

    private val mediumBoldTypeface: Typeface by lazy { Typeface.create("sans-serif-medium", Typeface.BOLD) }
    private val mediumNormalTypeface: Typeface by lazy { Typeface.create("sans-serif-medium", Typeface.NORMAL) }

    val root: LinearLayout = buildDynamicIslandView()

    fun clearCaches() {
        cachedOverlayBgBitmap = null
        cachedOverlayBgKey = ""
        cachedOverlayStickerBitmap = null
        cachedOverlayStickerKey = ""
        cachedRootBgKey = ""
        cachedDotColor = 0
        cachedCompactJumpBgColor = 0
        cachedExpandedJumpBgColor = 0
    }

    /**
     * Renders the overlay View hierarchy and returns `false` when hidden (in-app / screen-off / notification hide).
     */
    fun render(
        isExpanded: Boolean,
        isMiniCollapsed: Boolean,
        overlayHiddenByNotification: Boolean,
        isInteractive: Boolean,
        isRefreshingNow: Boolean,
        consecutiveFailCount: Int,
        liveDownBps: Long,
        liveUpBps: Long,
        netEnv: NetworkEnvSnapshot,
        serviceStartMillis: Long
    ): Boolean {
        val settings = storage.settings.value
        val hiddenByInApp = settings.hideOverlayInApp && storage.isAppInForeground.value
        val hiddenByScreenOff = settings.energySavingHideWhenScreenOff && !isInteractive
        if (hiddenByInApp || hiddenByScreenOff || overlayHiddenByNotification) {
            if (root.visibility != View.GONE) {
                root.visibility = View.GONE
            }
            return false
        }
        if (root.visibility != View.VISIBLE) {
            root.visibility = View.VISIBLE
        }

        val snapshot = storage.latestSnapshot.value
        val baseline = storage.baselineSnapshot.value
        val previous = storage.previousSnapshot.value
        val diff = FlowCalculator.computeDiff(
            baseline = baseline,
            previous = previous,
            current = snapshot,
            unlimitedCountAsFree = settings.unlimitedCountAsFree,
            provinceCountAsFree = settings.provinceCountAsFree,
            includePublicFreeInDelta = settings.includePublicFreeInDelta
        )
        val account = storage.activeAccount
        val lastError = storage.lastQueryError.value
        val pollCount = storage.pollCountFor(account?.id ?: snapshot?.accountId)

        val carrier = snapshot?.carrier ?: account?.carrier
        val dotColor = carrierDotColor(carrier)
        if (dotColor != cachedDotColor) {
            cachedDotColor = dotColor
            carrierDotView.background = createCircleDrawable(dotColor)
            expandedDotView.background = createCircleDrawable(dotColor)
        }

        val jumpMb = diff?.jumpFromBaselineMb ?: 0.0
        val freeDeltaMb = ((diff?.directDeltaFromBaselineMb ?: 0.0) +
            (if (settings.includePublicFreeInDelta) (diff?.publicFreeDeltaFromBaselineMb ?: 0.0) else 0.0))
            .coerceAtLeast(0.0)
        val monthFreeMb = (snapshot?.directUsedMb ?: 0.0) +
            (if (settings.includePublicFreeInDelta) (snapshot?.publicFreeUsedMb ?: 0.0) else 0.0)
        val totalUsedMb = snapshot?.totalUsedMb ?: 0.0
        val domUsedMb = snapshot?.domesticUsedMb ?: 0.0
        val domRemainMb = snapshot?.domesticRemainMb ?: 0.0
        val jumpColor = resolveJumpColor(jumpMb, settings.alertThresholdMb)
        val jumpBgColor = resolveJumpBgColor(jumpMb, settings.alertThresholdMb)

        val baseAlpha = (settings.overlayAlphaPermille / 1000f).coerceIn(0.55f, 1.0f)
        root.alpha = when {
            isExpanded -> baseAlpha.coerceAtLeast(0.95f)
            settings.touchThrough -> (baseAlpha * 0.86f).coerceIn(0.45f, 1.0f)
            else -> baseAlpha
        }

        val stickerBmp = resolveOverlayStickerBitmap(settings)
        if (settings.mascotStickerEnabled && !isMiniCollapsed && stickerBmp != null) {
            overlayMascotView.scaleType = if (settings.customStickerUsed) {
                ImageView.ScaleType.FIT_CENTER
            } else {
                ImageView.ScaleType.CENTER_CROP
            }
            overlayMascotView.setImageBitmap(stickerBmp)
            overlayMascotView.visibility = View.VISIBLE
        } else {
            overlayMascotView.visibility = View.GONE
        }

        if (settings.customOverlayTextEnabled) {
            val defaultBgArgb = Color.parseColor("#EB101216")
            val expandedSolidBgArgb = Color.parseColor("#F512141A")
            val rawBgArgb = OverlayTemplateEngine.parseHexColorArgb(settings.overlayBgColorHex, defaultBgArgb) ?: defaultBgArgb
            val forceExpandedBackdrop = isExpanded && Color.alpha(rawBgArgb) < 0xE6
            val bgArgb = if (forceExpandedBackdrop) expandedSolidBgArgb else rawBgArgb
            val bgAlpha = Color.alpha(bgArgb)
            val needsContrastShadow = !forceExpandedBackdrop && bgAlpha < 0x55
            val strokeColor = when {
                forceExpandedBackdrop -> if (settings.touchThrough) Color.parseColor("#4D64D2FF") else Color.parseColor("#2EFFFFFF")
                !settings.overlayBorderEnabled -> Color.TRANSPARENT
                settings.touchThrough -> Color.parseColor("#4D64D2FF")
                bgAlpha == 0 -> Color.TRANSPARENT
                else -> Color.parseColor("#2EFFFFFF")
            }
            val strokeW = if (strokeColor == Color.TRANSPARENT) 0f else 0.6f
            val cornerRadius = if (forceExpandedBackdrop) {
                settings.overlayCornerRadiusDp.coerceIn(16, 32).toFloat()
            } else {
                settings.overlayCornerRadiusDp.coerceIn(0, 32).toFloat()
            }
            val overlayBgBmp = resolveOverlayBgBitmap(settings)
            val customBgKey = "custom|${System.identityHashCode(overlayBgBmp)}|${settings.overlayBgImageAlphaPermille}|$bgArgb|$strokeColor|$cornerRadius|$strokeW"
            if (customBgKey != cachedRootBgKey) {
                cachedRootBgKey = customBgKey
                root.background = if (overlayBgBmp != null && bgAlpha > 0) {
                    ThemedGlassDrawable(
                        bitmap = overlayBgBmp,
                        imageAlphaPermille = settings.overlayBgImageAlphaPermille,
                        baseFillColor = bgArgb,
                        strokeColor = strokeColor,
                        cornerRadiusPx = dpF(cornerRadius),
                        strokeWidthPx = dpF(strokeW)
                    )
                } else {
                    createGlassBackground(
                        fillColor = bgArgb,
                        strokeColor = strokeColor,
                        radiusDp = cornerRadius,
                        strokeWidthDp = strokeW
                    )
                }
            }
            root.elevation = if (bgAlpha == 0) 0f else dp(12).toFloat()
            val pad = OverlayTemplateEngine.parsePaddingDpCsv(settings.overlayPaddingCsv)
            when {
                isMiniCollapsed -> {
                    root.setPadding(dp(pad[0].coerceAtMost(8)), dp(pad[1].coerceAtMost(5)), dp(pad[2].coerceAtMost(8)), dp(pad[3].coerceAtMost(5)))
                }
                forceExpandedBackdrop -> {
                    root.setPadding(dp(pad[0].coerceAtLeast(12)), dp(pad[1].coerceAtLeast(10)), dp(pad[2].coerceAtLeast(12)), dp(pad[3].coerceAtLeast(10)))
                }
                else -> {
                    root.setPadding(dp(pad[0]), dp(pad[1]), dp(pad[2]), dp(pad[3]))
                }
            }

            val ipInfo = ExitIpResolver.currentCached()
            val tplCtx = OverlayTemplateEngine.OverlayTemplateContext(
                snapshot = snapshot,
                diff = diff,
                account = account,
                pollCount = pollCount,
                failCount = consecutiveFailCount,
                downBps = liveDownBps,
                upBps = liveUpBps,
                netEnvBadge = netEnv.shortBadge,
                ip = ipInfo?.ip.orEmpty(),
                ipCity = ipInfo?.ipCity.orEmpty(),
                billingCycleDay = settings.billingCycleDay,
                alertThresholdMb = settings.alertThresholdMb,
                includePublicFreeInDelta = settings.includePublicFreeInDelta,
                isRefreshing = isRefreshingNow,
                baselineTimeMillis = baseline?.queryTimeMillis ?: serviceStartMillis,
                serviceStartMillis = serviceStartMillis
            )
            val textSp = settings.overlayTextSizeSp.coerceIn(8, 30).toFloat()
            val lineMult = (settings.overlayLineSpacingPermille / 1000f).coerceIn(0.70f, 1.60f)
            val defaultTextColor = OverlayTemplateEngine.parseHexColorArgb(settings.overlayTextColorHex, Color.WHITE) ?: Color.WHITE

            if (isExpanded) {
                compactContainer.visibility = View.GONE
                expandedContainer.visibility = View.VISIBLE
                expandedContainer.minimumWidth = dp(220)
                expandedDefaultContainer.visibility = View.GONE
                expandedCustomLinesContainer.visibility = View.VISIBLE
                expandedActionsRow.visibility = if (settings.showExpandedActionButtons) View.VISIBLE else View.GONE
                val lines = OverlayTemplateEngine.render(settings.customOpenTemplate, tplCtx)
                populateCustomLinesContainer(expandedCustomLinesContainer, lines, textSp, defaultTextColor, lineMult, needsContrastShadow = false)
                refreshBtn.text = if (isRefreshingNow) "刷新中…" else "刷新"
                refreshBtn.isEnabled = !isRefreshingNow
            } else {
                compactContainer.visibility = View.VISIBLE
                compactContainer.minimumWidth = 0
                expandedContainer.visibility = View.GONE
                compactRow.visibility = View.GONE
                standardDividerView.visibility = View.GONE
                standardGridContainer.visibility = View.GONE
                compactSubText.visibility = View.GONE
                customLinesContainer.visibility = View.VISIBLE
                val tpl = if (isMiniCollapsed) settings.customSuccinctTemplate else settings.customCloseTemplate
                val lines = OverlayTemplateEngine.render(tpl, tplCtx)
                populateCustomLinesContainer(customLinesContainer, lines, textSp, defaultTextColor, lineMult, needsContrastShadow = needsContrastShadow)
            }
            return true
        }

        // Standard / Built-in 1TS mode
        compactRow.visibility = View.VISIBLE
        customLinesContainer.visibility = View.GONE
        expandedDefaultContainer.visibility = View.VISIBLE
        expandedCustomLinesContainer.visibility = View.GONE
        expandedActionsRow.visibility = View.VISIBLE
        root.elevation = dp(12).toFloat()

        val strokeHex = if (settings.touchThrough) "#4D64D2FF" else "#2EFFFFFF"
        val radiusDp = when {
            isExpanded -> 20f
            isMiniCollapsed || settings.compactOverlay -> 20f
            else -> 14f
        }
        val fillHex = if (isMiniCollapsed || settings.compactOverlay) "#F2000000" else "#EB101216"
        val fillArgb = Color.parseColor(fillHex)
        val strokeArgb = Color.parseColor(strokeHex)
        val overlayBgBmp = resolveOverlayBgBitmap(settings)
        val stdBgKey = "std|${System.identityHashCode(overlayBgBmp)}|${settings.overlayBgImageAlphaPermille}|$fillArgb|$strokeArgb|$radiusDp"
        if (stdBgKey != cachedRootBgKey) {
            cachedRootBgKey = stdBgKey
            root.background = if (overlayBgBmp != null) {
                ThemedGlassDrawable(
                    bitmap = overlayBgBmp,
                    imageAlphaPermille = settings.overlayBgImageAlphaPermille,
                    baseFillColor = fillArgb,
                    strokeColor = strokeArgb,
                    cornerRadiusPx = dpF(radiusDp),
                    strokeWidthPx = dpF(0.6f)
                )
            } else {
                createGlassBackground(
                    fillColor = fillArgb,
                    strokeColor = strokeArgb,
                    radiusDp = radiusDp,
                    strokeWidthDp = 0.6f
                )
            }
        }

        if (isExpanded) {
            root.setPadding(dp(14), dp(12), dp(14), dp(12))
            compactContainer.visibility = View.GONE
            expandedContainer.visibility = View.VISIBLE
            expandedContainer.minimumWidth = dp(248)

            val pkgName = snapshot?.packageName?.takeIf { it.isNotBlank() }
                ?: account?.name?.takeIf { it.isNotBlank() }
                ?: "2TS 免流监控"
            expandedTitleText.text = RedactedLogFormatter.redact(pkgName)
            val multiSim = storage.accounts.value.size >= 2
            expandedBadgeText.text = buildString {
                append(carrier?.shortName ?: "未连接")
                if (multiSim) append(" ⇄ 切卡")
                if (settings.touchThrough) append(" · 穿透")
            }

            if (snapshot != null) {
                monthTotalValueText.text = "用 ${format1TsMb(totalUsedMb)} / 月免 ${format1TsMb(monthFreeMb)}"
                val expandedQuotaDisplay = FlowCalculator.resolvePrimaryQuotaDisplay(snapshot)
                val isUncappedExpandedDom = expandedQuotaDisplay.label == "通用" && !expandedQuotaDisplay.isDepleted
                domesticValueText.text = if (isUncappedExpandedDom) {
                    "用 ${format1TsMb(domUsedMb)} (不限量)"
                } else {
                    "用 ${format1TsMb(domUsedMb)} / 剩 ${format1TsMb(domRemainMb)}"
                }
                val hasUnlimitedDirect = snapshot.items.any {
                    it.category == BucketCategory.DIRECT && it.isUnlimited
                }
                val pubExtra = if (snapshot.publicFreeUsedMb > 0.0) {
                    " · 公免 ${format1TsMb(snapshot.publicFreeUsedMb)}"
                } else ""
                directValueText.text = when {
                    snapshot.directRemainMb > 0.0 ->
                        "用 ${format1TsMb(snapshot.directUsedMb)} / 剩 ${format1TsMb(snapshot.directRemainMb)}$pubExtra"
                    hasUnlimitedDirect ->
                        "用 ${format1TsMb(snapshot.directUsedMb)} (不限量)$pubExtra"
                    monthFreeMb > 0.0 ->
                        "已免 ${format1TsMb(monthFreeMb)}$pubExtra"
                    else -> "0.00M"
                }
                jumpValueText.text = FlowCalculator.formatSignedMb(jumpMb)
                jumpValueText.setTextColor(jumpColor)
                if (jumpBgColor != cachedExpandedJumpBgColor) {
                    cachedExpandedJumpBgColor = jumpBgColor
                    jumpValueText.background = createGlassBackground(
                        fillColor = jumpBgColor,
                        strokeColor = Color.TRANSPARENT,
                        radiusDp = 10f,
                        strokeWidthDp = 0f
                    )
                }
                freeDeltaValueText.text = FlowCalculator.formatSignedMb(freeDeltaMb)
                refreshTimeText.text = buildString {
                    if (isRefreshingNow) {
                        append("刷新中…")
                    } else {
                        append("${formatClock(snapshot.queryTimeMillis)} (${FlowCalculator.formatDurationSince(snapshot.queryTimeMillis)})")
                    }
                    if (settings.showOverlayPollCount && pollCount > 0) append(" · #$pollCount")
                    if (settings.showOverlayNetSpeed) append(" · ↓${formatNetRate(liveDownBps)}")
                }
            } else {
                monthTotalValueText.text = "-- / --"
                domesticValueText.text = "-- / --"
                directValueText.text = "--"
                jumpValueText.text = "+0.00 MB"
                jumpValueText.setTextColor(Color.parseColor("#30D158"))
                val defaultJumpBg = Color.parseColor("#2430D158")
                if (defaultJumpBg != cachedExpandedJumpBgColor) {
                    cachedExpandedJumpBgColor = defaultJumpBg
                    jumpValueText.background = createGlassBackground(
                        fillColor = defaultJumpBg,
                        strokeColor = Color.TRANSPARENT,
                        radiusDp = 10f,
                        strokeWidthDp = 0f
                    )
                }
                freeDeltaValueText.text = "+0.00 MB"
                refreshTimeText.text = if (isRefreshingNow) "刷新中…" else "尚未刷新"
            }

            if (!lastError.isNullOrBlank()) {
                errorBannerText.visibility = View.VISIBLE
                errorBannerText.text = "异常: ${RedactedLogFormatter.redact(lastError)}"
            } else {
                errorBannerText.visibility = View.GONE
            }

            netEnvValueText.text = netEnv.shortBadge
            netEnvValueText.setTextColor(
                when {
                    netEnv.isSafeCellularVpn -> Color.parseColor("#30D158")
                    netEnv.isDirectCellularWarning -> Color.parseColor("#FF9F0A")
                    else -> Color.parseColor("#F3F6FC")
                }
            )

            refreshBtn.text = if (isRefreshingNow) "刷新中…" else "刷新"
            refreshBtn.isEnabled = !isRefreshingNow
        } else if (isMiniCollapsed) {
            root.setPadding(dp(8), dp(4), dp(8), dp(4))
            compactContainer.visibility = View.VISIBLE
            compactContainer.minimumWidth = 0
            expandedContainer.visibility = View.GONE
            standardDividerView.visibility = View.GONE
            standardGridContainer.visibility = View.GONE
            compactSubText.visibility = View.GONE
            compactFreeText.visibility = View.GONE
            compactMainText.visibility = View.GONE

            (carrierDotView.layoutParams as LinearLayout.LayoutParams).let { lp ->
                lp.width = dp(6)
                lp.height = dp(6)
                lp.marginEnd = dp(5)
                carrierDotView.layoutParams = lp
            }
            (compactJumpText.layoutParams as LinearLayout.LayoutParams).let { lp ->
                lp.marginStart = 0
                compactJumpText.layoutParams = lp
            }
            compactJumpText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            compactJumpText.typeface = mediumBoldTypeface
            compactJumpText.setPadding(dp(6), dp(2), dp(6), dp(2))
            compactJumpText.text = "跳:${FlowCalculator.formatCompactMb(jumpMb)}"
            compactJumpText.setTextColor(jumpColor)
            if (jumpBgColor != cachedCompactJumpBgColor) {
                cachedCompactJumpBgColor = jumpBgColor
                compactJumpText.background = createGlassBackground(
                    fillColor = jumpBgColor,
                    strokeColor = Color.TRANSPARENT,
                    radiusDp = 12f,
                    strokeWidthDp = 0f
                )
            }
            root.alpha = 0.80f
        } else if (settings.compactOverlay) {
            root.setPadding(dp(10), dp(5), dp(10), dp(5))
            compactContainer.visibility = View.VISIBLE
            compactContainer.minimumWidth = 0
            expandedContainer.visibility = View.GONE
            standardDividerView.visibility = View.GONE
            standardGridContainer.visibility = View.GONE
            compactSubText.visibility = View.GONE
            compactMainText.visibility = View.VISIBLE
            compactFreeText.visibility = View.VISIBLE

            (carrierDotView.layoutParams as LinearLayout.LayoutParams).let { lp ->
                lp.width = dp(6)
                lp.height = dp(6)
                lp.marginEnd = dp(5)
                carrierDotView.layoutParams = lp
            }

            (compactMainText.layoutParams as LinearLayout.LayoutParams).let { lp ->
                lp.width = LinearLayout.LayoutParams.WRAP_CONTENT
                lp.weight = 0f
                compactMainText.layoutParams = lp
            }
            val quotaDisplay = snapshot?.let { FlowCalculator.resolvePrimaryQuotaDisplay(it) }
            compactMainText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            compactMainText.setTextColor(
                if (quotaDisplay?.isDepleted == true) Color.parseColor("#FF6961") else Color.WHITE
            )
            compactMainText.typeface = mediumBoldTypeface
            compactMainText.maxWidth = Int.MAX_VALUE
            compactMainText.text = when {
                quotaDisplay != null ->
                    "${if (quotaDisplay.label == "通余") "剩" else "用"}:${quotaDisplay.valueText}"
                isRefreshingNow -> "刷新中…"
                account != null -> "等待刷新"
                else -> "未配置"
            }

            (compactJumpText.layoutParams as LinearLayout.LayoutParams).let { lp ->
                lp.marginStart = dp(6)
                compactJumpText.layoutParams = lp
            }
            compactJumpText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            compactJumpText.typeface = mediumBoldTypeface
            compactJumpText.setPadding(dp(6), dp(2), dp(6), dp(2))
            compactJumpText.text = "跳:${FlowCalculator.formatCompactMb(jumpMb)}"
            compactJumpText.setTextColor(jumpColor)
            if (jumpBgColor != cachedCompactJumpBgColor) {
                cachedCompactJumpBgColor = jumpBgColor
                compactJumpText.background = createGlassBackground(
                    fillColor = jumpBgColor,
                    strokeColor = Color.TRANSPARENT,
                    radiusDp = 12f,
                    strokeWidthDp = 0f
                )
            }

            compactFreeText.text = buildString {
                append("免:${FlowCalculator.formatCompactMb(freeDeltaMb)}")
                if (settings.showOverlayNetSpeed) {
                    append(" ↓${formatNetRateCompact(liveDownBps)}")
                }
                if (settings.showOverlayPollCount && pollCount > 0) {
                    append(" #$pollCount")
                }
            }
        } else {
            root.setPadding(dp(11), dp(8), dp(11), dp(8))
            compactContainer.visibility = View.VISIBLE
            compactContainer.minimumWidth = dp(208)
            expandedContainer.visibility = View.GONE
            compactMainText.visibility = View.VISIBLE
            compactFreeText.visibility = View.GONE

            (carrierDotView.layoutParams as LinearLayout.LayoutParams).let { lp ->
                lp.width = dp(7)
                lp.height = dp(7)
                lp.marginEnd = dp(6)
                carrierDotView.layoutParams = lp
            }

            (compactMainText.layoutParams as LinearLayout.LayoutParams).let { lp ->
                lp.width = 0
                lp.weight = 1f
                compactMainText.layoutParams = lp
            }
            val shortCarrier = carrier?.shortName ?: "流量"
            val pkgTitle = snapshot?.packageName?.takeIf { it.isNotBlank() }
                ?: account?.name?.takeIf { it.isNotBlank() }
            compactMainText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            compactMainText.setTextColor(Color.WHITE)
            compactMainText.typeface = mediumBoldTypeface
            compactMainText.maxWidth = dp(150)
            compactMainText.text = when {
                pkgTitle != null -> "$shortCarrier · ${RedactedLogFormatter.redact(pkgTitle)}"
                account == null -> "$shortCarrier · 未配置账号"
                else -> "$shortCarrier · 流量监控"
            }

            (compactJumpText.layoutParams as LinearLayout.LayoutParams).let { lp ->
                lp.marginStart = dp(6)
                compactJumpText.layoutParams = lp
            }
            compactJumpText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            compactJumpText.typeface = mediumNormalTypeface
            compactJumpText.setPadding(dp(2), 0, dp(2), 0)
            compactJumpText.setTextColor(Color.parseColor("#9AA7BD"))
            compactJumpText.background = null
            cachedCompactJumpBgColor = 0
            compactJumpText.text = buildString {
                append(
                    when {
                        isRefreshingNow -> "刷新中…"
                        snapshot != null -> formatClock(snapshot.queryTimeMillis)
                        else -> "待刷新"
                    }
                )
                if (settings.touchThrough) append(" · 穿透")
            }

            standardDividerView.visibility = View.VISIBLE
            if (snapshot != null) {
                standardGridContainer.visibility = View.VISIBLE
                row2LeftText.text = "月用 ${format1TsMb(totalUsedMb)}"
                row2RightText.text = "月免 ${format1TsMb(monthFreeMb)}"
                row3LeftText.text = "通用 ${format1TsMb(domUsedMb)}"
                val cardQuotaDisplay = FlowCalculator.resolvePrimaryQuotaDisplay(snapshot)
                val isUncappedCardDom = cardQuotaDisplay.label == "通用" && !cardQuotaDisplay.isDepleted
                row3RightText.text = if (isUncappedCardDom) "通余 不限量" else "通余 ${format1TsMb(domRemainMb)}"
                row3RightText.setTextColor(
                    Color.parseColor(if (cardQuotaDisplay.isDepleted) "#FF6961" else "#87CEFA")
                )
                row4LeftText.text = "跳点 ${format1TsMb(jumpMb)}"
                row4LeftText.setTextColor(jumpColor)
                row4RightText.text = "本免 ${format1TsMb(freeDeltaMb)}"
                if (!lastError.isNullOrBlank()) {
                    compactSubText.visibility = View.VISIBLE
                    compactSubText.setTextColor(Color.parseColor("#FF8A80"))
                    compactSubText.text = "异常: ${RedactedLogFormatter.redact(lastError).take(26)}"
                } else if (settings.showOverlayNetSpeed || (settings.showOverlayPollCount && pollCount > 0)) {
                    compactSubText.visibility = View.VISIBLE
                    compactSubText.setTextColor(Color.parseColor("#9AA7BD"))
                    compactSubText.text = buildString {
                        if (settings.showOverlayNetSpeed) {
                            append("↓${formatNetRate(liveDownBps)} ↑${formatNetRate(liveUpBps)}")
                        }
                        if (settings.showOverlayPollCount && pollCount > 0) {
                            if (isNotEmpty()) append(" · ")
                            append("第${pollCount}次查询")
                        }
                    }
                } else {
                    compactSubText.visibility = View.GONE
                }
            } else {
                standardGridContainer.visibility = View.GONE
                compactSubText.visibility = View.VISIBLE
                compactSubText.setTextColor(
                    if (!lastError.isNullOrBlank()) Color.parseColor("#FF8A80") else Color.parseColor("#B8C4D9")
                )
                compactSubText.text = when {
                    !lastError.isNullOrBlank() -> "异常: ${RedactedLogFormatter.redact(lastError).take(26)}"
                    isRefreshingNow -> "正在查询实时流量与定向明细…"
                    account != null -> "等待刷新 · 点击展开详情"
                    else -> "请先添加并启用运营商账号"
                }
            }
        }
        return true
    }

    private fun buildDynamicIslandView(): LinearLayout {
        val rootView = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = createGlassBackground(
                fillColor = Color.parseColor("#F2000000"),
                strokeColor = Color.parseColor("#29FFFFFF"),
                radiusDp = 28f,
                strokeWidthDp = 0.6f
            )
            elevation = dp(12).toFloat()
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }

        overlayMascotView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dpF(8f))
                }
            }
            visibility = View.GONE
        }
        rootView.addView(
            overlayMascotView,
            LinearLayout.LayoutParams(dp(28), dp(28)).apply {
                marginEnd = dp(8)
            }
        )

        contentColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }

        compactContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }

        compactRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        carrierDotView = View(context).apply {
            background = createCircleDrawable(Color.parseColor("#0A84FF"))
        }
        compactRow.addView(
            carrierDotView,
            LinearLayout.LayoutParams(dp(7), dp(7)).apply {
                marginEnd = dp(6)
            }
        )

        compactMainText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(Color.WHITE)
            typeface = mediumBoldTypeface
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        compactRow.addView(
            compactMainText,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )

        compactJumpText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(Color.parseColor("#30D158"))
            typeface = mediumBoldTypeface
            background = createGlassBackground(
                fillColor = Color.parseColor("#2430D158"),
                strokeColor = Color.TRANSPARENT,
                radiusDp = 12f,
                strokeWidthDp = 0f
            )
            setPadding(dp(7), dp(2), dp(7), dp(2))
            maxLines = 1
        }
        compactRow.addView(
            compactJumpText,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(6)
            }
        )

        compactFreeText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(Color.parseColor("#64D2FF"))
            typeface = mediumBoldTypeface
            background = createGlassBackground(
                fillColor = Color.parseColor("#2464D2FF"),
                strokeColor = Color.TRANSPARENT,
                radiusDp = 12f,
                strokeWidthDp = 0f
            )
            setPadding(dp(7), dp(2), dp(7), dp(2))
            maxLines = 1
            visibility = View.GONE
        }
        compactRow.addView(
            compactFreeText,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(5)
            }
        )

        compactContainer.addView(compactRow)

        standardDividerView = View(context).apply {
            setBackgroundColor(Color.parseColor("#24FFFFFF"))
        }
        compactContainer.addView(
            standardDividerView,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
                topMargin = dp(4)
                bottomMargin = dp(4)
            }
        )

        standardGridContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        fun buildGridCell(textColor: Int, bold: Boolean = false): TextView {
            return TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setTextColor(textColor)
                typeface = if (bold) mediumBoldTypeface else mediumNormalTypeface
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
        }

        fun addGridRow(left: TextView, right: TextView) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(1), 0, dp(1))
            }
            row.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            })
            row.addView(right, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            standardGridContainer.addView(row)
        }

        row2LeftText = buildGridCell(Color.parseColor("#E5E7EB"))
        row2RightText = buildGridCell(Color.parseColor("#FF9EC6"), bold = true)
        addGridRow(row2LeftText, row2RightText)

        row3LeftText = buildGridCell(Color.parseColor("#E5E7EB"))
        row3RightText = buildGridCell(Color.parseColor("#87CEFA"), bold = true)
        addGridRow(row3LeftText, row3RightText)

        row4LeftText = buildGridCell(Color.parseColor("#30D158"), bold = true)
        row4RightText = buildGridCell(Color.parseColor("#30D158"), bold = true)
        addGridRow(row4LeftText, row4RightText)

        compactContainer.addView(standardGridContainer)

        compactSubText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(Color.parseColor("#B8C4D9"))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        compactContainer.addView(
            compactSubText,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(3)
            }
        )

        customLinesContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            visibility = View.GONE
        }
        compactContainer.addView(
            customLinesContainer,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        contentColumn.addView(compactContainer)

        expandedContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            minimumWidth = dp(248)
        }

        expandedDefaultContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        expandedDotView = View(context).apply {
            background = createCircleDrawable(Color.parseColor("#0A84FF"))
        }
        headerRow.addView(expandedDotView, LinearLayout.LayoutParams(dp(9), dp(9)).apply {
            marginEnd = dp(8)
        })

        expandedTitleText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setTextColor(Color.WHITE)
            typeface = mediumBoldTypeface
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        headerRow.addView(
            expandedTitleText,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )

        expandedBadgeText = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(Color.parseColor("#B8C4D9"))
            background = createGlassBackground(
                fillColor = Color.parseColor("#24FFFFFF"),
                strokeColor = Color.parseColor("#33FFFFFF"),
                radiusDp = 12f,
                strokeWidthDp = 0.8f
            )
            setPadding(dp(8), dp(2), dp(8), dp(2))
            maxLines = 1
            isClickable = true
            isFocusable = false
            setOnClickListener { onCycleAccount() }
        }
        headerRow.addView(expandedBadgeText, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            marginStart = dp(8)
        })
        expandedDefaultContainer.addView(headerRow)

        val divider = View(context).apply {
            setBackgroundColor(Color.parseColor("#24FFFFFF"))
        }
        expandedDefaultContainer.addView(divider, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(1)
        ).apply {
            topMargin = dp(8)
            bottomMargin = dp(8)
        })

        monthTotalValueText = createDetailRow(expandedDefaultContainer, "本月用/免")
        domesticValueText = createDetailRow(expandedDefaultContainer, "国内通用")
        directValueText = createDetailRow(expandedDefaultContainer, "定向免流")
        jumpValueText = createDetailRow(expandedDefaultContainer, "本次跳点").apply {
            setPadding(dp(8), dp(2), dp(8), dp(2))
            background = createGlassBackground(
                fillColor = Color.parseColor("#2430D158"),
                strokeColor = Color.TRANSPARENT,
                radiusDp = 10f,
                strokeWidthDp = 0f
            )
        }
        freeDeltaValueText = createDetailRow(expandedDefaultContainer, "本次免流").apply {
            setPadding(dp(8), dp(2), dp(8), dp(2))
            setTextColor(Color.parseColor("#64D2FF"))
            background = createGlassBackground(
                fillColor = Color.parseColor("#2464D2FF"),
                strokeColor = Color.TRANSPARENT,
                radiusDp = 10f,
                strokeWidthDp = 0f
            )
        }
        netEnvValueText = createDetailRow(expandedDefaultContainer, "网络环境")
        refreshTimeText = createDetailRow(expandedDefaultContainer, "上次刷新")

        errorBannerText = TextView(context).apply {
            visibility = View.GONE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(Color.parseColor("#FF8A80"))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(4), 0, dp(2))
        }
        expandedDefaultContainer.addView(errorBannerText)
        expandedContainer.addView(expandedDefaultContainer)

        expandedCustomLinesContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        expandedContainer.addView(
            expandedCustomLinesContainer,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )

        expandedActionsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }

        refreshBtn = createMiniPillButton("刷新", "#290A84FF", "#660A84FF").apply {
            setOnClickListener { onRefreshClick() }
        }
        resetBtn = createMiniPillButton("重置", "#24FFFFFF", "#44FFFFFF").apply {
            setOnClickListener { onResetClick() }
        }
        miniCollapseBtn = createMiniPillButton("微胶囊", "#2464D2FF", "#4D64D2FF").apply {
            setOnClickListener { onMiniCollapseClick() }
        }

        expandedActionsRow.addView(refreshBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(6)
        })
        expandedActionsRow.addView(resetBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(6)
        })
        expandedActionsRow.addView(miniCollapseBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        expandedContainer.addView(expandedActionsRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = dp(10)
        })

        contentColumn.addView(expandedContainer)
        rootView.addView(
            contentColumn,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        return rootView
    }

    private fun createDetailRow(parent: LinearLayout, label: String): TextView {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(2))
        }
        val labelView = TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTextColor(Color.parseColor("#9AA7BD"))
        }
        val valueView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.parseColor("#F3F6FC"))
            typeface = mediumNormalTypeface
            gravity = Gravity.END
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        row.addView(labelView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(valueView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            marginStart = dp(12)
        })
        parent.addView(row)
        return valueView
    }

    private fun createMiniPillButton(text: String, fillHex: String, strokeHex: String): TextView {
        return TextView(context).apply {
            this.text = text
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.WHITE)
            typeface = mediumBoldTypeface
            background = createGlassBackground(
                fillColor = Color.parseColor(fillHex),
                strokeColor = Color.parseColor(strokeHex),
                radiusDp = 16f,
                strokeWidthDp = 1f
            )
            setPadding(dp(12), dp(6), dp(12), dp(6))
            isClickable = true
            isFocusable = false
        }
    }

    private fun populateCustomLinesContainer(
        container: LinearLayout,
        lines: List<OverlayTemplateEngine.ParsedOverlayLine>,
        textSizeSp: Float,
        defaultTextColor: Int,
        lineSpacingMult: Float,
        needsContrastShadow: Boolean = false
    ) {
        val extraPadPx = ((lineSpacingMult - 1.0f) * dp(6)).toInt().coerceAtLeast(0)
        val compactGapPx = if (lineSpacingMult < 0.98f) -dp(1) else extraPadPx
        val structureKey = buildString(lines.size * 6) {
            for (line in lines) {
                append(if (line.isDivider) "D;" else "C${line.columns.size}:${line.columns.joinToString(",") { if (it.isSeparatorColumn) "S" else "N" }};")
            }
        }
        val canReuse = container.tag == structureKey && container.childCount == lines.size
        if (!canReuse) {
            container.removeAllViews()
            container.tag = structureKey
        }
        for ((idx, line) in lines.withIndex()) {
            if (line.isDivider) {
                if (!canReuse) {
                    val div = View(context).apply {
                        setBackgroundColor(Color.parseColor("#33FFFFFF"))
                    }
                    container.addView(
                        div,
                        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
                            topMargin = dp(3)
                            bottomMargin = dp(3)
                        }
                    )
                }
                continue
            }
            val bottomPad = if (idx < lines.lastIndex && compactGapPx > 0) compactGapPx else 0
            if (line.columns.size <= 1) {
                val segs = line.columns.firstOrNull()?.segments.orEmpty()
                val tv = if (canReuse) {
                    container.getChildAt(idx) as TextView
                } else {
                    TextView(context).apply {
                        includeFontPadding = false
                    }.also { container.addView(it) }
                }
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
                tv.setTextColor(defaultTextColor)
                tv.setLineSpacing(0f, lineSpacingMult)
                if (needsContrastShadow) {
                    tv.setShadowLayer(dpF(3.5f), 0f, dpF(1f), 0xD9000000.toInt())
                } else {
                    tv.setShadowLayer(0f, 0f, 0f, 0)
                }
                tv.setPadding(0, 0, 0, bottomPad)
                tv.text = buildSpannableFromSegments(segs)
            } else {
                val row = if (canReuse) {
                    container.getChildAt(idx) as LinearLayout
                } else {
                    LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        clipChildren = false
                        clipToPadding = false
                    }.also {
                        container.addView(
                            it,
                            LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            )
                        )
                    }
                }
                row.setPadding(0, 0, 0, bottomPad)
                line.columns.forEachIndexed { colIdx, col ->
                    val tv = if (canReuse) {
                        row.getChildAt(colIdx) as TextView
                    } else {
                        val lp = if (col.isSeparatorColumn) {
                            LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            ).apply {
                                marginStart = dp(4)
                                marginEnd = dp(4)
                            }
                        } else {
                            LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            ).apply {
                                if (colIdx < line.columns.lastIndex) marginEnd = dp(11)
                            }
                        }
                        TextView(context).apply {
                            includeFontPadding = false
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        }.also { row.addView(it, lp) }
                    }
                    tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
                    tv.setTextColor(defaultTextColor)
                    tv.setLineSpacing(0f, lineSpacingMult)
                    if (needsContrastShadow) {
                        tv.setShadowLayer(dpF(3.5f), 0f, dpF(1f), 0xD9000000.toInt())
                    } else {
                        tv.setShadowLayer(0f, 0f, 0f, 0)
                    }
                    tv.text = buildSpannableFromSegments(col.segments)
                }
            }
        }
    }

    private fun buildSpannableFromSegments(segments: List<OverlayTemplateEngine.StyledSegment>): SpannableStringBuilder {
        val sb = SpannableStringBuilder()
        for (seg in segments) {
            if (seg.text.isEmpty()) continue
            val start = sb.length
            sb.append(seg.text)
            val end = sb.length
            seg.fgColorArgb?.let {
                sb.setSpan(ForegroundColorSpan(it), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            seg.bgColorArgb?.let {
                sb.setSpan(BackgroundColorSpan(it), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            val styleFlag = when {
                seg.bold && seg.italic -> Typeface.BOLD_ITALIC
                seg.bold -> Typeface.BOLD
                seg.italic -> Typeface.ITALIC
                else -> Typeface.NORMAL
            }
            if (styleFlag != Typeface.NORMAL) {
                sb.setSpan(StyleSpan(styleFlag), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (seg.underline) {
                sb.setSpan(UnderlineSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (seg.strike) {
                sb.setSpan(StrikethroughSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (seg.monospace) {
                sb.setSpan(TypefaceSpan("monospace"), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        return sb
    }

    private fun carrierDotColor(carrier: Carrier?): Int = when (carrier) {
        Carrier.UNICOM -> Color.parseColor("#FF5E3A")
        Carrier.TELECOM -> Color.parseColor("#0A84FF")
        Carrier.MOBILE -> Color.parseColor("#30D158")
        null -> Color.parseColor("#8E8E93")
    }

    private fun resolveJumpColor(jumpMb: Double, thresholdMb: Double): Int = when {
        thresholdMb > 0.0 && jumpMb >= thresholdMb -> Color.parseColor("#FF453A")
        (thresholdMb > 0.0 && jumpMb >= thresholdMb * 0.75) || jumpMb > 0.01 -> Color.parseColor("#FF9F0A")
        else -> Color.parseColor("#30D158")
    }

    private fun resolveJumpBgColor(jumpMb: Double, thresholdMb: Double): Int = when {
        thresholdMb > 0.0 && jumpMb >= thresholdMb -> Color.parseColor("#33FF453A")
        (thresholdMb > 0.0 && jumpMb >= thresholdMb * 0.75) || jumpMb > 0.01 -> Color.parseColor("#29FF9F0A")
        else -> Color.parseColor("#2430D158")
    }

    private fun resolveOverlayBgBitmap(settings: MonitorSettings): Bitmap? {
        if (!settings.overlayBgImageEnabled) {
            if (cachedOverlayBgBitmap != null) {
                cachedOverlayBgBitmap = null
                cachedOverlayBgKey = ""
            }
            return null
        }
        val key = "${settings.themePackId}|${settings.activeBgSource}|${storage.themeBgRevision.value}"
        if (key != cachedOverlayBgKey) {
            cachedOverlayBgKey = key
            cachedOverlayBgBitmap = ThemeBitmapLoader.loadActiveBackgroundBitmap(context, settings, 360)
        }
        return cachedOverlayBgBitmap
    }

    private fun resolveOverlayStickerBitmap(settings: MonitorSettings): Bitmap? {
        if (!settings.mascotStickerEnabled) {
            if (cachedOverlayStickerBitmap != null) {
                cachedOverlayStickerBitmap = null
                cachedOverlayStickerKey = ""
            }
            return null
        }
        val key = "${settings.mascotStickerEnabled}|${settings.customStickerUsed}|${settings.themePackId}|${settings.activeBgSource}|${storage.themeBgRevision.value}"
        if (key != cachedOverlayStickerKey) {
            cachedOverlayStickerKey = key
            cachedOverlayStickerBitmap = ThemeBitmapLoader.loadActiveStickerBitmap(context, settings, 128)
        }
        return cachedOverlayStickerBitmap
    }

    private fun createGlassBackground(
        fillColor: Int,
        strokeColor: Int,
        radiusDp: Float,
        strokeWidthDp: Float
    ): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpF(radiusDp)
            setColor(fillColor)
            if (strokeWidthDp > 0f) {
                setStroke(dpF(strokeWidthDp).toInt().coerceAtLeast(1), strokeColor)
            }
        }
    }

    private fun createCircleDrawable(color: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()
    }

    private fun dpF(value: Float): Float {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            context.resources.displayMetrics
        )
    }

    private class ThemedGlassDrawable(
        private val bitmap: Bitmap,
        imageAlphaPermille: Int,
        baseFillColor: Int,
        private val strokeColor: Int,
        private val cornerRadiusPx: Float,
        private val strokeWidthPx: Float
    ) : Drawable() {
        private val rect = RectF()
        private val shaderMatrix = Matrix()
        private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = baseFillColor
        }
        private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#33000000")
        }
        private val shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            this.shader = this@ThemedGlassDrawable.shader
            alpha = (imageAlphaPermille * 255 / 1000).coerceIn(25, 235)
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = strokeColor
            strokeWidth = strokeWidthPx
        }

        override fun onBoundsChange(bounds: android.graphics.Rect) {
            super.onBoundsChange(bounds)
            val w = bounds.width().toFloat().coerceAtLeast(1f)
            val h = bounds.height().toFloat().coerceAtLeast(1f)
            val bw = bitmap.width.toFloat().coerceAtLeast(1f)
            val bh = bitmap.height.toFloat().coerceAtLeast(1f)
            val scale = maxOf(w / bw, h / bh)
            val dx = bounds.left + (w - bw * scale) / 2f
            val dy = bounds.top + (h - bh * scale) / 2f
            shaderMatrix.setScale(scale, scale)
            shaderMatrix.postTranslate(dx, dy)
            shader.setLocalMatrix(shaderMatrix)
            val inset = if (strokeWidthPx > 0f) strokeWidthPx / 2f else 0f
            rect.set(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset)
        }

        override fun draw(canvas: Canvas) {
            if (bitmap.isRecycled) {
                canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, basePaint)
                return
            }
            canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, basePaint)
            canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, bitmapPaint)
            canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, scrimPaint)
            if (strokeWidthPx > 0f && Color.alpha(strokeColor) > 0) {
                canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, strokePaint)
            }
        }

        override fun setAlpha(alpha: Int) {
            bitmapPaint.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            bitmapPaint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    companion object {
        private val CLOCK_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US)

        internal fun format1TsMb(mb: Double): String {
            if (mb.isNaN() || mb.isInfinite()) return "0.00M"
            val absMb = abs(mb)
            return if (absMb >= 1024.0) {
                String.format(Locale.US, "%.2fG", mb / 1024.0)
            } else {
                String.format(Locale.US, "%.2fM", mb)
            }
        }

        internal fun formatClock(timeMillis: Long): String {
            if (timeMillis <= 0L) return "--:--:--"
            return Instant.ofEpochMilli(timeMillis)
                .atZone(ZoneId.systemDefault())
                .format(CLOCK_FORMATTER)
        }

        internal fun formatNetRate(bps: Long): String {
            val safe = bps.coerceAtLeast(0L)
            return when {
                safe < 1024L -> "${safe}B/s"
                safe < 1024L * 1024L -> "${safe / 1024L}K/s"
                else -> String.format(Locale.US, "%.1fM/s", safe / (1024.0 * 1024.0))
            }
        }

        internal fun formatNetRateCompact(bps: Long): String {
            val safe = bps.coerceAtLeast(0L)
            return when {
                safe < 1024L -> "${safe}B"
                safe < 1024L * 1024L -> "${safe / 1024L}K"
                else -> String.format(Locale.US, "%.1fM", safe / (1024.0 * 1024.0))
            }
        }
    }
}
