package com.iosflow.monitor.network

import com.iosflow.monitor.data.FlowCalculator
import com.iosflow.monitor.model.AccountKeepAliveStats
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.CarrierAccount
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Privacy-safe inspector for carrier session longevity & redacted keep-alive diagnostics.
 * Never outputs raw cookies, tokens, envelopes, passwords, or unmasked phone numbers.
 */
object KeepAliveCookieInspector {

    fun inspectPresentKeys(
        carrier: Carrier,
        cookie: String,
        token: String,
        extraJson: String,
        appId: String = ""
    ): List<String> {
        val keys = ArrayList<String>(4)
        val cleanCookie = cookie.trim()
        val cleanToken = token.trim()
        val extraObj = runCatching {
            val trimmed = extraJson.trim()
            if (trimmed.startsWith("{")) JSONObject(trimmed) else null
        }.getOrNull()

        when (carrier) {
            Carrier.MOBILE -> {
                val hasDirectRefresh = CmccAppDirectAuth.tryParseRefreshToken(cleanToken) != null
                if (hasDirectRefresh) {
                    keys += "refreshToken ✓"
                }
                if (!hasDirectRefresh && MobileClient.tryParseCmccAutoLoginEnvelope(cleanToken) != null) {
                    keys += "autoLogin信封 ✓"
                }
                if (!hasDirectRefresh && (
                    extraObj?.optBoolean("mobileH5Gateway", false) == true ||
                        (cleanCookie.contains("JSESSIONID=", ignoreCase = false) &&
                            cleanCookie.contains("telNum=", ignoreCase = false) &&
                            !cleanCookie.contains("jsessionid-cmcc", ignoreCase = true) &&
                            MobileClient.tryParseCmccAutoLoginEnvelope(cleanToken) == null)
                    )
                ) {
                    keys += "微厅App网关 ✓"
                }
                if (extraObj?.optString("mobilePassword", "").orEmpty().isNotBlank()) {
                    keys += "服务密码 ✓"
                }
                if (cleanCookie.contains("cmccssotoken=", ignoreCase = true)) {
                    keys += "cmccssotoken ✓"
                }
                if (cleanCookie.contains("jsessionid-cmcc=", ignoreCase = true)) {
                    keys += "jsessionid-cmcc ✓"
                }
                if (cleanCookie.contains("JSESSIONID=", ignoreCase = false) &&
                    !cleanCookie.contains("jsessionid-cmcc", ignoreCase = true)
                ) {
                    keys += "App JSESSIONID ✓"
                }
                if (cleanCookie.contains("UID=", ignoreCase = false) &&
                    cleanCookie.contains("ticketID=", ignoreCase = false)
                ) {
                    keys += "UID/ticketID ✓"
                }
                if (cleanCookie.contains("uuid=", ignoreCase = true)) {
                    keys += "uuid ✓"
                }
            }

            Carrier.UNICOM -> {
                val hasTok = cleanToken.contains("token_online", ignoreCase = true) ||
                    cleanCookie.contains("token_online=", ignoreCase = true) ||
                    extraObj?.optString("token_online", "").orEmpty().isNotBlank() ||
                    cleanToken.length > 24
                if (hasTok) keys += "token_online ✓"
                if (cleanCookie.contains("ecs_token=", ignoreCase = true)) keys += "ecs_token ✓"
                if (cleanToken.contains("#") || appId.trim().isNotBlank() || extraObj?.optString("appId", "").orEmpty().isNotBlank()) {
                    keys += "appId ✓"
                }
            }

            Carrier.TELECOM -> {
                if (extraObj?.optBoolean("v2", false) == true) keys += "App v2 ✓"
                if (cleanToken.isNotBlank()) keys += "Token ✓"
                if (extraObj?.optString("telecomPassword", "").orEmpty().isNotBlank() ||
                    extraObj?.optString("password", "").orEmpty().isNotBlank() ||
                    cleanToken.contains(":")
                ) {
                    keys += "服务密码 ✓"
                }
                if (cleanCookie.contains("JSESSIONID=", ignoreCase = true)) keys += "JSESSIONID ✓"
            }
        }
        return keys
    }

    fun formatUptime(durationMs: Long): String {
        if (durationMs <= 0L) return "未建立"
        val mins = durationMs / 60_000L
        return when {
            mins < 1L -> "<1分钟"
            mins < 60L -> "${mins}分钟"
            else -> {
                val h = mins / 60L
                val m = mins % 60L
                if (m == 0L) "${h}小时" else "${h}小时${m}分"
            }
        }
    }

    fun classifyChannelLabel(carrier: Carrier, rawSummary: String): String {
        return when {
            rawSummary.contains("[蜂窝免密自愈]") || rawSummary.contains("蜂窝免密") -> "蜂窝数据免密自愈"
            rawSummary.contains("[WebView自愈]") -> "WebView 无感自愈"
            rawSummary.contains("[SSO续期]") -> "SSO 静默续期"
            rawSummary.contains("微厅App网关") -> "微厅App网关 (h.app.coc)"
            rawSummary.contains("[微厅72h]") -> "wx.10086 微厅72h"
            rawSummary.contains("App长效直连") -> "移动 App 免抓包长效"
            rawSummary.contains("App长效") -> "移动 App autoLogin"
            rawSummary.contains("shop.10086") -> "shop.10086 直连"
            carrier == Carrier.UNICOM -> "联通长效通道"
            carrier == Carrier.TELECOM -> "电信长效通道"
            else -> "移动直连"
        }
    }

    fun buildRedactedInspectionReport(
        accounts: List<CarrierAccount>,
        statsMap: Map<String, AccountKeepAliveStats>,
        isBatteryWhitelisted: Boolean,
        isOverlayRunning: Boolean,
        nowMillis: Long = System.currentTimeMillis(),
        lastErrorMap: Map<String, String> = emptyMap()
    ): String {
        val timeFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        return buildString {
            appendLine("=== 2TS 保活巡检报告 (脱敏) ===")
            appendLine("时间: ${timeFmt.format(Date(nowMillis))}")
            appendLine("悬浮窗守护: ${if (isOverlayRunning) "运行中" else "未启动"} | 忽略电池优化: ${if (isBatteryWhitelisted) "已开启" else "未开启"}")
            if (accounts.isEmpty()) {
                appendLine("账号数: 0")
                return@buildString.trim()
            }
            accounts.forEachIndexed { idx, acc ->
                val stats = statsMap[acc.id]
                val health = SessionHealthAnalyzer.analyze(acc)
                val keys = inspectPresentKeys(acc.carrier, acc.cookie, acc.token, acc.extraJson, appId = acc.appId)
                val maskedPhone = FlowCalculator.maskPhoneForDisplay(acc.phone).ifBlank { "未绑定" }
                val safeAccTitle = RedactedLogFormatter.redact(acc.name.ifBlank { acc.carrier.shortName })
                appendLine()
                appendLine("[${idx + 1}] $safeAccTitle (${acc.carrier.displayName} · $maskedPhone)")
                appendLine("  保活评级: ${health.badgeText} (${health.detailText})")
                val err = lastErrorMap[acc.id]?.trim().orEmpty()
                if (err.isNotEmpty()) {
                    appendLine("  当前告警: ⚠️ ${RedactedLogFormatter.redact(err)}")
                }
                appendLine("  凭证要素: ${if (keys.isEmpty()) "无有效凭据" else keys.joinToString(" · ")}")
                if (stats != null && stats.sessionStartMillis > 0L) {
                    val anchorEnd = maxOf(stats.lastSuccessMillis, stats.lastHeartbeatMillis).takeIf { it > 0L } ?: nowMillis
                    val uptime = formatUptime((anchorEnd - stats.sessionStartMillis).coerceAtLeast(0L))
                    appendLine(
                        "  连续在线: $uptime · 成功 ${stats.consecutiveSuccessCount}次 · 续期 ${stats.ssoRenewCount}次 · 后台心跳 ${stats.bgHeartbeatCount}次"
                    )
                    if (stats.lastChannel.isNotBlank()) {
                        appendLine("  最近通道: ${RedactedLogFormatter.redact(stats.lastChannel)} (${timeFmt.format(Date(anchorEnd))})")
                    }
                } else {
                    appendLine("  连续在线: 暂无记录")
                }
            }
        }.trim()
    }

    fun hasMobileKeepAliveMaterial(account: CarrierAccount): Boolean {
        if (account.carrier != Carrier.MOBILE) return false
        if (account.cookie.isNotBlank() || account.token.isNotBlank()) return true
        val rawExtra = account.extraJson.trim()
        if (!rawExtra.startsWith("{")) return false
        return runCatching {
            JSONObject(rawExtra).optString("mobilePassword", "").trim().isNotEmpty()
        }.getOrDefault(false)
    }
}
