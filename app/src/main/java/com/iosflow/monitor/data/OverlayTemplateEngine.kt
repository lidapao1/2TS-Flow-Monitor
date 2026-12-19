package com.iosflow.monitor.data

import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.model.FlowDiff
import com.iosflow.monitor.model.FlowSnapshot
import com.iosflow.monitor.network.RedactedLogFormatter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Pure-Kotlin 1TS / 1TS+ / 2TS floating-window rich template & variable engine.
 *
 * Supported syntax:
 * - Variables: `[time]`, `[TS]`, `[TD]`, `[TD!]`, `[FU]`, `[TY]`, `[sum]`, `[free]`, `[name]`, `[card]`,
 *   `[number]`, `[snumber]`, `[fnumber]`, `[ip]`, `[ipCity]`, `[yve.curntbalancecust]`, `[ty.<key>.use]`,
 *   `[包:<key>]`, curly `{used}`/`{free}` aliases, and Chinese `[跳点]`/`[通余]` aliases.
 * - Inline styles: `[text](#RRGGBB|#AARRGGBB)` foreground, `{text}(#RRGGBB|#AARRGGBB)` background,
 *   `**bold**`, `__underline__`, `~~strike~~`, `%%italic%%`, `\t` column tabs, and `----`/`————` dividers.
 * - Variable expansion runs BEFORE inline style parsing so `[[FU]](#C5E80A0A)` and `[[number]次](#87CEFA)` work seamlessly.
 */
object OverlayTemplateEngine {

    data class OverlayTemplateContext(
        val snapshot: FlowSnapshot?,
        val diff: FlowDiff?,
        val account: CarrierAccount?,
        val pollCount: Int = 0,
        val failCount: Int = 0,
        val downBps: Long = 0L,
        val upBps: Long = 0L,
        val netEnvBadge: String = "未检测",
        val ip: String = "",
        val ipCity: String = "",
        val billingCycleDay: Int = 1,
        val alertThresholdMb: Double = 0.0,
        val includePublicFreeInDelta: Boolean = true,
        val isRefreshing: Boolean = false,
        val baselineTimeMillis: Long = 0L,
        val serviceStartMillis: Long = 0L,
        val nowMillis: Long = System.currentTimeMillis()
    )

    data class StyledSegment(
        val text: String,
        val fgColorArgb: Int? = null,
        val bgColorArgb: Int? = null,
        val bold: Boolean = false,
        val italic: Boolean = false,
        val underline: Boolean = false,
        val strike: Boolean = false,
        val monospace: Boolean = false
    )

    data class OverlayColumn(
        val segments: List<StyledSegment>,
        val isSeparatorColumn: Boolean = false
    )

    data class ParsedOverlayLine(
        val columns: List<OverlayColumn>,
        val isDivider: Boolean = false
    )

    data class OverlayPreset(
        val id: String,
        val name: String,
        val closeTemplate: String,
        val openTemplate: String,
        val succinctTemplate: String,
        val textColorHex: String = "#FFFFFFFF",
        val bgColorHex: String = "#EB101216",
        val cornerRadiusDp: Int = 14,
        val textSizeSp: Int = 12,
        val borderEnabled: Boolean = true
    )

    data class VariableChipInfo(
        val token: String,
        val label: String,
        val sample: String
    )

    val VARIABLE_CHIPS: List<VariableChipInfo> = listOf(
        VariableChipInfo("[TS]", "通余", "30.00G"),
        VariableChipInfo("[TD!]", "智能跳点(自动变色)", "0.00M"),
        VariableChipInfo("[TD]", "本次跳点", "0.00M"),
        VariableChipInfo("[FU]", "本次免流", "18.60M"),
        VariableChipInfo("[TY]", "通用已用", "41.23G"),
        VariableChipInfo("[sum]", "本月总用", "59.86G"),
        VariableChipInfo("[free]", "本月总免", "18.63G"),
        VariableChipInfo("[ST]", "上次步进跳", "0.00M"),
        VariableChipInfo("[EF]", "本次定向增", "18.60M"),
        VariableChipInfo("[DDF]", "本次公免增", "0.00M"),
        VariableChipInfo("[MN]", "月已免(定向+公免)", "18.63G"),
        VariableChipInfo("[percent]", "剩余比例", "42%"),
        VariableChipInfo("[time]", "查询时间", "11:20:30"),
        VariableChipInfo("[startTime]", "基准/首次时间", "08:00:00"),
        VariableChipInfo("[runTime]", "已监控时长", "2小时15分"),
        VariableChipInfo("[number]", "查询总次", "12"),
        VariableChipInfo("[name]", "套餐名称", "王卡免流"),
        VariableChipInfo("[carrier]", "运营商", "联通"),
        VariableChipInfo("[yve.curntbalancecust]", "当前话费", "86.54元"),
        VariableChipInfo("[down]", "下行网速", "1.2M/s"),
        VariableChipInfo("[up]", "上行网速", "180K/s"),
        VariableChipInfo("[env]", "网络环境", "数据·VPN"),
        VariableChipInfo("[ip]", "出口IP", "111.202.x.x"),
        VariableChipInfo("[ipCity]", "IP归属", "北京 联通"),
        VariableChipInfo("[days]", "账期剩天", "14天"),
        VariableChipInfo("[daily]", "日均可用", "2.14G"),
        VariableChipInfo("[cellToday]", "本机日蜂窝", "128.4M"),
        VariableChipInfo("[wifiToday]", "本机日WiFi", "1.42G")
    )

    val PRESETS: List<OverlayPreset> = listOf(
        OverlayPreset(
            id = "2ts_smart",
            name = "2TS智能防跳",
            closeTemplate = "时:[time]\t#[number]\n剩:[TS]\t跳:[TD!]\t免:[FU]",
            openTemplate = "🔥[套餐:](#FFFF00C2)**[[name]](#FF87CEFA)**\n月用:[sum]\t月免:[[free]](#FFFF9EC6)\n通用:[TY]\t通余:[[TS]](#FF87CEFA)\n跳点:[TD!]\t本免:[[FU]](#FF30D158)\n环境:[[env]](#FF64D2FF)\t时:[time]",
            succinctTemplate = "跳:[TD!]",
            textColorHex = "#FFFFFFFF",
            bgColorHex = "#EB101216",
            cornerRadiusDp = 14,
            textSizeSp = 12,
            borderEnabled = true
        ),
        OverlayPreset(
            id = "1ts_classic",
            name = "1TS原版极简",
            closeTemplate = "时:[time]\n剩:[TS]\n耗:[TD]\n免:[FU]",
            openTemplate = "时:[time]\n合:[sum]\n免:[free]\n通:[TY]\n剩:[TS]\n耗:[TD]\n免:[FU]",
            succinctTemplate = "耗:[TD]",
            textColorHex = "#FFFFFFFF",
            bgColorHex = "#50000000",
            cornerRadiusDp = 6,
            textSizeSp = 12,
            borderEnabled = false
        ),
        OverlayPreset(
            id = "1ts_plus_neon",
            name = "1TS+霓虹双栏",
            closeTemplate = "✨[时间](#FFFF00C2):[[time]](#87CEFA)\t|\t[次](#FFFF00C2):[[number]](#87CEFA)\n剩:[[TS]](#87CEFA)\t|\t跳:[TD!]\t|\t免:[[FU]](#FF30D158)",
            openTemplate = "✨[时间](#FFFF00C2):[[time]](#87CEFA)\t|\t[次数](#FFFF00C2):[[number]次](#87CEFA)\n[已用](#FFFF00C2):[[sum]](#87CEFA)\t|\t[定向](#FFFF00C2):[[free]](#87CEFA)\n[通用](#FFFF00C2):[[TY]](#87CEFA)\t|\t[剩余](#FFFF00C2):[[TS]](#87CEFA)\n[跳点](#FFFF00C2):[TD!]\t|\t[本免](#FFFF00C2):[[FU]](#FF30D158)\n——————\n[套餐](#FFFF00C2):[[card]](#87CEFA)\n[IP](#FFFF00C2):[[ipCity]](#87CEFA) [[ip]](#87CEFA)",
            succinctTemplate = "剩:[[TS]](#87CEFA) 跳:[TD!]",
            textColorHex = "#FFFFFFFF",
            bgColorHex = "#D90B0E17",
            cornerRadiusDp = 12,
            textSizeSp = 11,
            borderEnabled = true
        ),
        OverlayPreset(
            id = "1ts_plus_pro",
            name = "炫彩全览+IP话费",
            closeTemplate = "♥[免流:](#FFF90C5B)[[FU]](#FF30D158) [跳点:](#FFF90C5B)[[TD]](#FFFF9F0A) [更新:](#FFF90C5B)[[time]](#FF87CEFA)\n💛[总用](#FFF90C5B) [sum]\t💛[总免](#FFF90C5B) [[free]](#FFFF9EC6)\n🧡[通用](#FFF90C5B) [TY]\t🧡[通余](#FFF90C5B) [[TS]](#FF87CEFA)\n💜[[ipCity]](#FFE9E016) [[ip]](#FFE9E016)",
            openTemplate = "🔥[套餐:](#FFFF00C2)**[[name]](#FFFF453A)**🔥\n🎄[月用:](#FFFF00C2)**[sum]**\t🎄[月免:](#FFFF00C2)**[[free]](#FFFF9EC6)**\n🚀[通用:](#FFFF00C2)**[TY]**\t🚀[通余:](#FFFF00C2)**[[TS]](#FF87CEFA)**\n⭐[已免:](#FFFF00C2)**[[FU]](#FF30D158)**\t⭐[已跳:](#FFFF00C2)**[TD!]**\n❤[IP:](#FFFF00C2)[[ip]](#FF87CEFA) · [[ipCity]](#FF87CEFA)\n——————\n💰[余额:](#FFFF00C2)**[[balance]](#FFFFD60A)** | 🎯[次数:](#FFFF00C2)[[number]](#FF87CEFA) | 🎨[time]",
            succinctTemplate = "♥[[FU]](#FF30D158) [TD!]",
            textColorHex = "#FFFFFFFF",
            bgColorHex = "#E611131A",
            cornerRadiusDp = 14,
            textSizeSp = 11,
            borderEnabled = true
        ),
        OverlayPreset(
            id = "transparent_hud",
            name = "无底透明浮字",
            closeTemplate = "**[[TS]](#FF87CEFA)** · [TD!] · [[FU]](#FF30D158) · [down]",
            openTemplate = "**[[name]](#FF87CEFA)** · [time]\n剩:[[TS]](#FF87CEFA)\t跳:[TD!]\t免:[[FU]](#FF30D158)\n网速:[down]\t环境:[[env]](#FF64D2FF)",
            succinctTemplate = "[TD!] | [down]",
            textColorHex = "#FFFFFFFF",
            bgColorHex = "#00000000",
            cornerRadiusDp = 0,
            textSizeSp = 12,
            borderEnabled = false
        ),
        OverlayPreset(
            id = "cycle_geek",
            name = "账期日均极客",
            closeTemplate = "余[[days]](#FF87CEFA) · 日均[[daily]](#FF30D158)\n通余[[TS]](#FF87CEFA)\t跳[TD!]\t免[[FU]](#FF30D158)",
            openTemplate = "**[carrier] · [name]**\t余[days]\n日均可用:[[daily]](#FF30D158)\t比例:[[percent]](#FF87CEFA)\n月用:[sum]\t月免:[free]\n通用:[TY]\t通余:[[TS]](#FF87CEFA)\n跳点:[TD!]\t本免:[[FU]](#FF30D158)\n话费:[balance]\t网速:[down]",
            succinctTemplate = "[daily]/天 · [TD!]",
            textColorHex = "#FFFFFFFF",
            bgColorHex = "#EB12151C",
            cornerRadiusDp = 14,
            textSizeSp = 12,
            borderEnabled = true
        )
    )

    private val SUB_PKG_PATTERNS = listOf(
        Regex("""^\[ty\.([^.\]]+)\.(use|rem)\]$""", RegexOption.IGNORE_CASE),
        Regex("""^\[ty\.(use|rem)\]$""", RegexOption.IGNORE_CASE),
        Regex("""^\[(包余|包):([^\]]+)\]$""")
    )
    private val NUMERIC_FEE_POLICY_PATTERN = Regex("""^\[(\d{4,10})(U)?\]$""")
    private val SINGLE_PASS_TOKEN_REGEX = Regex("""\[[^\[\]\r\n]+\]|\{[a-zA-Z]+\}""")
    private val TRAILING_COLOR_TAG_REGEX = Regex("""^\(#[0-9a-fA-F]{6}(?:[0-9a-fA-F]{2})?\)""")

    private val DIVIDER_LINE_REGEX = Regex("""^[—─\-_=*·•\s]{4,}$""")
    private val LITERAL_NEWLINE_REGEX = Regex("""\\n""")
    private val LITERAL_TAB_REGEX = Regex("""\\t""")

    fun normalizeTemplateInput(raw: String): String {
        var text = raw.replace("\r\n", "\n").replace("\r", "\n")
        val trimmed = text.trim()
        if (trimmed.length >= 6 && trimmed.startsWith("```") && trimmed.endsWith("```")) {
            val inner = trimmed.removePrefix("```").removeSuffix("```").trimStart('\n').trimEnd('\n')
            text = inner
        } else if (trimmed.length >= 2 &&
            trimmed.startsWith('`') &&
            trimmed.endsWith('`') &&
            (trimmed.contains('\n') || (trimmed.count { it == '`' } == 2 && trimmed.length > 16))
        ) {
            text = trimmed.substring(1, trimmed.length - 1)
        }
        return text
    }

    fun parseHexColorArgb(raw: String, fallbackArgb: Int? = null): Int? {
        val clean = raw.trim().removePrefix("#")
        if (clean.length != 6 && clean.length != 8) return fallbackArgb
        val parsed = clean.toLongOrNull(16) ?: return fallbackArgb
        return if (clean.length == 6) {
            (0xFF000000L or parsed).toInt()
        } else {
            parsed.toInt()
        }
    }

    fun parsePaddingDpCsv(csv: String, defL: Int = 11, defT: Int = 8, defR: Int = 11, defB: Int = 8): IntArray {
        val defaults = intArrayOf(defL, defT, defR, defB)
        val parts = csv.split(',', '，').map { it.trim().toIntOrNull() }
        if (parts.size != 4 || parts.any { it == null }) return defaults
        return intArrayOf(
            parts[0]!!.coerceIn(0, 36),
            parts[1]!!.coerceIn(0, 36),
            parts[2]!!.coerceIn(0, 36),
            parts[3]!!.coerceIn(0, 36)
        )
    }

    fun needsIpLookup(vararg templates: String): Boolean {
        return templates.any { tpl ->
            tpl.contains("[ip]", ignoreCase = true) || tpl.contains("[ipCity]", ignoreCase = true)
        }
    }

    fun expandVariables(template: String, ctx: OverlayTemplateContext): String {
        val normalized = normalizeTemplateInput(template)
        if (normalized.isEmpty()) return ""

        val snap = ctx.snapshot
        val diff = ctx.diff
        val acc = ctx.account

        val jumpMb = diff?.jumpFromBaselineMb ?: 0.0
        val stepJumpMb = diff?.jumpFromPreviousMb ?: 0.0
        val directDeltaMb = diff?.directDeltaFromBaselineMb ?: 0.0
        val pubDeltaMb = if (ctx.includePublicFreeInDelta) (diff?.publicFreeDeltaFromBaselineMb ?: 0.0) else 0.0
        val totalFreeDeltaMb = (directDeltaMb + pubDeltaMb).coerceAtLeast(0.0)

        val totalUsedMb = snap?.totalUsedMb ?: 0.0
        val monthDirectMb = snap?.directUsedMb ?: 0.0
        val monthPubFreeMb = snap?.publicFreeUsedMb ?: 0.0
        val monthFreeTotalMb = monthDirectMb + monthPubFreeMb
        val domUsedMb = snap?.domesticUsedMb ?: 0.0
        val domRemainMb = snap?.domesticRemainMb ?: 0.0
        val quotaTotalMb = (domUsedMb + domRemainMb).takeIf { it > 0.0 } ?: (snap?.totalQuotaMb ?: 0.0)

        val primaryQuota = snap?.let { FlowCalculator.resolvePrimaryQuotaDisplay(it) }
        val isUncappedDom = primaryQuota != null && primaryQuota.label == "通用" && !primaryQuota.isDepleted

        val totalStr = if (snap != null) FlowCalculator.formatCompactMb(totalUsedMb) else "--"
        val monthFreeStr = if (snap != null) FlowCalculator.formatCompactMb(monthFreeTotalMb) else "--"
        val domUsedStr = if (snap != null) FlowCalculator.formatCompactMb(domUsedMb) else "--"
        val domRemainStr = when {
            snap == null -> "--"
            isUncappedDom -> "不限量"
            else -> FlowCalculator.formatCompactMb(domRemainMb)
        }
        val jumpStr = if (snap != null) FlowCalculator.formatCompactMb(jumpMb) else "0.00M"
        val freeDeltaStr = if (snap != null) FlowCalculator.formatCompactMb(totalFreeDeltaMb) else "0.00M"
        val stepJumpStr = if (snap != null) FlowCalculator.formatCompactMb(stepJumpMb) else "0.00M"
        val stepFreeMb = (diff?.freeDeltaFromPreviousMb ?: 0.0).coerceAtLeast(0.0)
        val stepFreeStr = if (snap != null) FlowCalculator.formatCompactMb(stepFreeMb) else "0.00M"
        val directDeltaStr = if (snap != null) FlowCalculator.formatCompactMb(directDeltaMb) else "0.00M"
        val pubDeltaStr = if (snap != null) FlowCalculator.formatCompactMb(pubDeltaMb) else "0.00M"
        val directMonthStr = if (snap != null) FlowCalculator.formatCompactMb(monthDirectMb) else "--"
        val pubMonthStr = if (snap != null) FlowCalculator.formatCompactMb(monthPubFreeMb) else "--"
        val totalQuotaStr = if (snap != null && quotaTotalMb > 0.0) FlowCalculator.formatCompactMb(quotaTotalMb) else domUsedStr

        val percentStr = when {
            snap == null -> "--%"
            isUncappedDom -> "100%"
            domUsedMb + domRemainMb > 0.0 -> {
                val pct = ((domRemainMb / (domUsedMb + domRemainMb)) * 100.0).roundToInt().coerceIn(0, 100)
                "$pct%"
            }
            else -> "0%"
        }

        val jumpHex = when {
            ctx.alertThresholdMb > 0.0 && jumpMb >= ctx.alertThresholdMb -> "#FFFF453A"
            (ctx.alertThresholdMb > 0.0 && jumpMb >= ctx.alertThresholdMb * 0.75) || jumpMb > 0.01 -> "#FFFF9F0A"
            else -> "#FF30D158"
        }
        val smartJumpTag = "[$jumpStr]($jumpHex)"

        val timeMs = snap?.queryTimeMillis?.takeIf { it > 0L } ?: ctx.nowMillis
        val timeStr = if (ctx.isRefreshing && snap == null) {
            "刷新中"
        } else {
            SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(timeMs))
        }
        val dateStr = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(timeMs))
        val startMs = ctx.baselineTimeMillis.takeIf { it > 0L }
            ?: ctx.serviceStartMillis.takeIf { it > 0L }
            ?: timeMs
        val startTimeStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(startMs))
        val runAnchorMs = ctx.serviceStartMillis.takeIf { it > 0L } ?: startMs
        val runDurationStr = formatDurationShort((ctx.nowMillis - runAnchorMs).coerceAtLeast(0L))

        val rawPlan = snap?.packageName?.trim()?.takeIf { it.isNotEmpty() }
            ?: acc?.name?.trim()?.takeIf { it.isNotEmpty() }
            ?: "未查询"
        val safePlan = RedactedLogFormatter.redact(rawPlan)
        val rawCard = acc?.name?.trim()?.takeIf { it.isNotEmpty() } ?: safePlan
        val safeCard = RedactedLogFormatter.redact(rawCard)
        val carrierShort = (snap?.carrier ?: acc?.carrier)?.shortName ?: "流量"
        val maskedPhone = FlowCalculator.maskPhoneForDisplay(acc?.phone.orEmpty()).ifBlank { "--" }

        val daysLeft = FlowCalculator.computeDaysLeftInBillingCycle(ctx.billingCycleDay).coerceAtLeast(1)
        val dailyAllowanceStr = when {
            snap == null -> "--"
            isUncappedDom -> "不限量"
            else -> FlowCalculator.formatCompactMb(domRemainMb / daysLeft.toDouble())
        }

        val downStr = formatRate(ctx.downBps)
        val upStr = formatRate(ctx.upBps)
        val ipStr = ctx.ip.trim().ifBlank { "未查询" }
        val ipCityStr = ctx.ipCity.trim().ifBlank { if (ctx.ip.isNotBlank()) "未知" else "未查询" }
        val balStr = snap?.balanceText?.takeIf { it.isNotBlank() && it != "-" } ?: "--"
        val voiceStr = snap?.voiceText?.takeIf { it.isNotBlank() && it != "-" } ?: "--"
        val ptsStr = snap?.pointsText?.takeIf { it.isNotBlank() && it != "-" } ?: "--"
        val numTotal = (ctx.pollCount + ctx.failCount).coerceAtLeast(ctx.pollCount)
        val localToday = DeviceTrafficTracker.currentCachedToday()
        val cellTodayStr = localToday?.let { FlowCalculator.formatCompactMb(it.cellularMb) } ?: "--"
        val wifiTodayStr = localToday?.let { FlowCalculator.formatCompactMb(it.wifiMb) } ?: "--"

        val tokenMap = linkedMapOf(
            "[time]" to timeStr,
            "[startTime]" to startTimeStr,
            "[runTime]" to runDurationStr,
            "[date]" to dateStr,
            "[sum]" to totalStr,
            "[free]" to monthFreeStr,
            "[TY]" to domUsedStr,
            "[TS]" to domRemainStr,
            "[TD]" to jumpStr,
            "[TD!]" to smartJumpTag,
            "[FU]" to freeDeltaStr,
            "[ST]" to stepJumpStr,
            "[EF]" to directDeltaStr,
            "[DDF]" to pubDeltaStr,
            "[MN]" to monthFreeStr,
            "[RAU]" to pubMonthStr,
            "[percent]" to percentStr,
            "[name]" to safePlan,
            "[card]" to safeCard,
            "[carrier]" to carrierShort,
            "[phone]" to maskedPhone,
            "[number]" to numTotal.toString(),
            "[snumber]" to ctx.pollCount.toString(),
            "[fnumber]" to ctx.failCount.toString(),
            "[yve.curntbalancecust]" to balStr,
            "[balance]" to balStr,
            "[voice]" to voiceStr,
            "[points]" to ptsStr,
            "[down]" to downStr,
            "[up]" to upStr,
            "[speed]" to "↓$downStr ↑$upStr",
            "[env]" to ctx.netEnvBadge.ifBlank { "未检测" },
            "[ip]" to ipStr,
            "[ipCity]" to ipCityStr,
            "[days]" to "${daysLeft}天",
            "[daily]" to dailyAllowanceStr,
            "[cellToday]" to cellTodayStr,
            "[wifiToday]" to wifiTodayStr,
            // Curly-brace aliases
            "{used}" to domUsedStr,
            "{free}" to freeDeltaStr,
            "{remaining}" to domRemainStr,
            "{total}" to totalQuotaStr,
            "{percent}" to percentStr,
            "{jump}" to jumpStr,
            "{down}" to downStr,
            "{download}" to downStr,
            "{up}" to upStr,
            "{upload}" to upStr,
            "{phone}" to maskedPhone,
            "{days}" to "${daysLeft}天",
            "{time}" to timeStr,
            // Chinese bracket aliases
            "[时间]" to timeStr,
            "[月用]" to totalStr,
            "[月免]" to monthFreeStr,
            "[通用]" to domUsedStr,
            "[通余]" to domRemainStr,
            "[跳点]" to jumpStr,
            "[智能跳点]" to smartJumpTag,
            "[本免]" to freeDeltaStr,
            "[单跳]" to stepJumpStr,
            "[单免]" to stepFreeStr,
            "[定向]" to directMonthStr,
            "[公免]" to pubMonthStr,
            "[套餐]" to safePlan,
            "[运营商]" to carrierShort,
            "[手机号]" to maskedPhone,
            "[次数]" to numTotal.toString(),
            "[话费]" to balStr,
            "[语音]" to voiceStr,
            "[积分]" to ptsStr,
            "[下行]" to downStr,
            "[上行]" to upStr,
            "[网速]" to "↓$downStr ↑$upStr",
            "[本机蜂窝]" to cellTodayStr,
            "[本机WiFi]" to wifiTodayStr,
            "[环境]" to ctx.netEnvBadge.ifBlank { "未检测" },
            "[剩天]" to "${daysLeft}天",
            "[日均]" to dailyAllowanceStr
        )

        return SINGLE_PASS_TOKEN_REGEX.replace(normalized) { match ->
            val token = match.value
            val nextIdx = match.range.last + 1
            if (token.startsWith('[') &&
                nextIdx < normalized.length &&
                normalized[nextIdx] == '(' &&
                TRAILING_COLOR_TAG_REGEX.containsMatchIn(normalized.substring(nextIdx))
            ) {
                // `[label](#RRGGBB)` is an inline foreground color span on literal text `label`
                // (colored variables always use `[[var]](#RRGGBB)`). Leave untouched for style parser.
                return@replace token
            }

            tokenMap[token]?.let { return@replace it }

            SUB_PKG_PATTERNS[0].matchEntire(token)?.let { m ->
                val key = m.groupValues[1].trim()
                val wantRem = m.groupValues[2].equals("rem", ignoreCase = true)
                return@replace resolveSubPackageValue(snap, key, wantRem, directMonthStr)
            }
            SUB_PKG_PATTERNS[1].matchEntire(token)?.let { m ->
                val wantRem = m.groupValues[1].equals("rem", ignoreCase = true)
                return@replace if (snap == null) {
                    "--"
                } else if (wantRem) {
                    FlowCalculator.formatCompactMb(snap.directRemainMb)
                } else {
                    directMonthStr
                }
            }
            SUB_PKG_PATTERNS[2].matchEntire(token)?.let { m ->
                val wantRem = m.groupValues[1] == "包余"
                val key = m.groupValues[2].trim()
                return@replace resolveSubPackageValue(
                    snap,
                    key,
                    wantRem,
                    if (wantRem) domRemainStr else directMonthStr
                )
            }
            NUMERIC_FEE_POLICY_PATTERN.matchEntire(token)?.let { m ->
                val digits = m.groupValues[1]
                val isDelta = m.groupValues[2] == "U"
                return@replace when {
                    digits == "00000" && isDelta -> freeDeltaStr
                    digits == "00000" -> monthFreeStr
                    isDelta -> freeDeltaStr
                    else -> {
                        val matched = snap?.items?.filter { it.title.contains(digits, ignoreCase = true) }.orEmpty()
                        if (matched.isNotEmpty()) {
                            FlowCalculator.formatCompactMb(matched.sumOf { it.usedMb })
                        } else if (digits == "10061" && snap != null) {
                            directMonthStr
                        } else {
                            resolveSubPackageValue(snap, digits, wantRemain = false, fallbackStr = directMonthStr)
                        }
                    }
                }
            }

            token
        }
    }

    private fun resolveSubPackageValue(
        snap: FlowSnapshot?,
        key: String,
        wantRemain: Boolean,
        fallbackStr: String
    ): String {
        if (snap == null) return "--"
        val matched = snap.items.filter { item ->
            key.isNotEmpty() && item.title.contains(key, ignoreCase = true)
        }
        if (matched.isEmpty()) {
            return if (key.all { it.isDigit() || it.isLetter() } && key.length >= 8) {
                if (wantRemain) FlowCalculator.formatCompactMb(snap.directRemainMb) else fallbackStr
            } else {
                "0.00M"
            }
        }
        val sumMb = matched.sumOf { if (wantRemain) it.remainMb else it.usedMb }
        return if (wantRemain && sumMb <= 0.0 && matched.any { it.isUnlimited }) {
            "不限量"
        } else {
            FlowCalculator.formatCompactMb(sumMb)
        }
    }

    fun render(template: String, ctx: OverlayTemplateContext): List<ParsedOverlayLine> {
        val expanded = expandVariables(template, ctx)
            .let { LITERAL_NEWLINE_REGEX.replace(it, "\n") }
            .let { LITERAL_TAB_REGEX.replace(it, "\t") }
        if (expanded.isEmpty()) return emptyList()

        val rawLines = expanded.split('\n').take(12)
        return rawLines.map { rawLine ->
            val trimmed = rawLine.trim()
            if (trimmed.isNotEmpty() && DIVIDER_LINE_REGEX.matches(trimmed)) {
                ParsedOverlayLine(columns = emptyList(), isDivider = true)
            } else {
                val rawCols = rawLine.split('\t').take(4)
                val cols = rawCols.map { col ->
                    val segs = parseInlineSegments(
                        text = col,
                        inheritFg = null,
                        inheritBg = null,
                        inheritBold = false,
                        inheritItalic = false,
                        inheritUnderline = false,
                        inheritStrike = false,
                        inheritMonospace = false,
                        depth = 0
                    )
                    val plain = segs.joinToString("") { it.text }.trim()
                    OverlayColumn(
                        segments = segs.ifEmpty { listOf(StyledSegment("")) },
                        isSeparatorColumn = plain == "|" || plain == "｜"
                    )
                }
                ParsedOverlayLine(columns = cols, isDivider = false)
            }
        }
    }

    fun renderPlainText(template: String, ctx: OverlayTemplateContext): String {
        val lines = render(template, ctx)
        return lines.joinToString("\n") { line ->
            if (line.isDivider) {
                "——————"
            } else {
                line.columns.joinToString("  ") { col ->
                    col.segments.joinToString("") { it.text }
                }.trim()
            }
        }.trim()
    }

    private fun parseInlineSegments(
        text: String,
        inheritFg: Int?,
        inheritBg: Int?,
        inheritBold: Boolean,
        inheritItalic: Boolean,
        inheritUnderline: Boolean,
        inheritStrike: Boolean,
        inheritMonospace: Boolean,
        depth: Int
    ): List<StyledSegment> {
        if (text.isEmpty()) return emptyList()
        if (depth >= 5) {
            return listOf(
                StyledSegment(
                    text = text,
                    fgColorArgb = inheritFg,
                    bgColorArgb = inheritBg,
                    bold = inheritBold,
                    italic = inheritItalic,
                    underline = inheritUnderline,
                    strike = inheritStrike,
                    monospace = inheritMonospace
                )
            )
        }

        val out = ArrayList<StyledSegment>()
        val literal = StringBuilder()
        fun flushLiteral() {
            if (literal.isNotEmpty()) {
                out.add(
                    StyledSegment(
                        text = literal.toString(),
                        fgColorArgb = inheritFg,
                        bgColorArgb = inheritBg,
                        bold = inheritBold,
                        italic = inheritItalic,
                        underline = inheritUnderline,
                        strike = inheritStrike,
                        monospace = inheritMonospace
                    )
                )
                literal.setLength(0)
            }
        }

        var i = 0
        val n = text.length
        while (i < n) {
            // 1. [text](#RRGGBB|#AARRGGBB)
            if (text[i] == '[') {
                val matched = matchStyledBracketColor(text, i, openCh = '[', closeCh = ']')
                if (matched != null) {
                    flushLiteral()
                    out.addAll(
                        parseInlineSegments(
                            text = matched.inner,
                            inheritFg = matched.colorArgb,
                            inheritBg = inheritBg,
                            inheritBold = inheritBold,
                            inheritItalic = inheritItalic,
                            inheritUnderline = inheritUnderline,
                            inheritStrike = inheritStrike,
                            inheritMonospace = inheritMonospace,
                            depth = depth + 1
                        )
                    )
                    i = matched.nextIndex
                    continue
                }
            }

            // 2. {text}(#RRGGBB|#AARRGGBB) background highlight
            if (text[i] == '{') {
                val matched = matchStyledBracketColor(text, i, openCh = '{', closeCh = '}')
                if (matched != null) {
                    flushLiteral()
                    out.addAll(
                        parseInlineSegments(
                            text = matched.inner,
                            inheritFg = inheritFg,
                            inheritBg = matched.colorArgb,
                            inheritBold = inheritBold,
                            inheritItalic = inheritItalic,
                            inheritUnderline = inheritUnderline,
                            inheritStrike = inheritStrike,
                            inheritMonospace = inheritMonospace,
                            depth = depth + 1
                        )
                    )
                    i = matched.nextIndex
                    continue
                }
            }

            // 3. Double-delimiter markdown tokens: **bold**, __underline__, ~~strike~~, %%italic%%
            if (i + 1 < n) {
                val two = text.substring(i, i + 2)
                if (two == "**" || two == "__" || two == "~~" || two == "%%") {
                    val closeIdx = text.indexOf(two, startIndex = i + 2)
                    if (closeIdx > i + 2) {
                        flushLiteral()
                        val inner = text.substring(i + 2, closeIdx)
                        out.addAll(
                            parseInlineSegments(
                                text = inner,
                                inheritFg = inheritFg,
                                inheritBg = inheritBg,
                                inheritBold = inheritBold || two == "**",
                                inheritItalic = inheritItalic || two == "%%",
                                inheritUnderline = inheritUnderline || two == "__",
                                inheritStrike = inheritStrike || two == "~~",
                                inheritMonospace = inheritMonospace,
                                depth = depth + 1
                            )
                        )
                        i = closeIdx + 2
                        continue
                    }
                }
            }

            // 4. Inline monospace: `code`
            if (text[i] == '`') {
                val closeIdx = text.indexOf('`', startIndex = i + 1)
                if (closeIdx > i + 1) {
                    flushLiteral()
                    val inner = text.substring(i + 1, closeIdx)
                    out.addAll(
                        parseInlineSegments(
                            text = inner,
                            inheritFg = inheritFg,
                            inheritBg = inheritBg,
                            inheritBold = inheritBold,
                            inheritItalic = inheritItalic,
                            inheritUnderline = inheritUnderline,
                            inheritStrike = inheritStrike,
                            inheritMonospace = true,
                            depth = depth + 1
                        )
                    )
                    i = closeIdx + 1
                    continue
                }
            }

            literal.append(text[i])
            i++
        }
        flushLiteral()
        return out
    }

    private data class ColorBracketMatch(
        val inner: String,
        val colorArgb: Int,
        val nextIndex: Int
    )

    private fun matchStyledBracketColor(
        text: String,
        start: Int,
        openCh: Char,
        closeCh: Char
    ): ColorBracketMatch? {
        val n = text.length
        var depth = 0
        var closeBracketIdx = -1
        for (idx in start until n) {
            val ch = text[idx]
            if (ch == openCh) {
                depth++
            } else if (ch == closeCh) {
                depth--
                if (depth == 0) {
                    closeBracketIdx = idx
                    break
                }
            }
        }
        if (closeBracketIdx <= start) return null
        if (closeBracketIdx + 2 >= n || text[closeBracketIdx + 1] != '(' || text[closeBracketIdx + 2] != '#') {
            return null
        }
        val closeParenIdx = text.indexOf(')', startIndex = closeBracketIdx + 3)
        if (closeParenIdx <= closeBracketIdx + 3) return null
        val hexStr = text.substring(closeBracketIdx + 2, closeParenIdx)
        val colorArgb = parseHexColorArgb(hexStr, fallbackArgb = null) ?: return null
        return ColorBracketMatch(
            inner = text.substring(start + 1, closeBracketIdx),
            colorArgb = colorArgb,
            nextIndex = closeParenIdx + 1
        )
    }

    private fun formatDurationShort(durationMs: Long): String {
        val totalMin = (durationMs / 60_000L).coerceAtLeast(0L)
        if (totalMin < 60L) return "${totalMin}分"
        val hours = totalMin / 60L
        val mins = totalMin % 60L
        if (hours < 24L) {
            return if (mins == 0L) "${hours}小时" else "${hours}小时${mins}分"
        }
        val days = hours / 24L
        val remHours = hours % 24L
        return if (remHours == 0L) "${days}天" else "${days}天${remHours}小时"
    }

    private fun formatRate(bps: Long): String {
        val safe = bps.coerceAtLeast(0L)
        return when {
            safe < 1024L -> "${safe}B/s"
            safe < 1024L * 1024L -> "${safe / 1024L}K/s"
            else -> String.format(Locale.US, "%.1fM/s", safe / (1024.0 * 1024.0))
        }
    }
}
