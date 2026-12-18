package com.iosflow.monitor.network

import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.CarrierAccount
import org.json.JSONObject

data class SessionHealthInfo(
    val badgeText: String,
    val detailText: String,
    val isLongLived: Boolean
)

/**
 * Evaluates carrier credential durability and active auto-renewal capabilities
 * for display on the Account card health badge.
 */
object SessionHealthAnalyzer {

    fun analyze(account: CarrierAccount): SessionHealthInfo {
        val cookie = account.cookie
        val token = account.token
        val extra = parseExtraJson(account.extraJson)

        return when (account.carrier) {
            Carrier.UNICOM -> {
                val hasTokenOnline = token.contains("token_online", ignoreCase = true) ||
                    cookie.contains("token_online=", ignoreCase = true) ||
                    extra?.optString("token_online", "").orEmpty().isNotBlank() ||
                    token.trim().length > 24 ||
                    account.appId.isNotBlank()
                val hasEcsToken = cookie.contains("ecs_token=", ignoreCase = true)
                when {
                    hasTokenOnline -> SessionHealthInfo(
                        badgeText = "App长效 · 30天自动续期",
                        detailText = if (hasEcsToken) {
                            "token_online + ecs_token 双通道保活已就绪"
                        } else {
                            "token_online 在线换绑保活已就绪"
                        },
                        isLongLived = true
                    )
                    hasEcsToken -> SessionHealthInfo(
                        badgeText = "网厅凭证 · 在线续期",
                        detailText = "ecs_token 网厅双通道可查询",
                        isLongLived = true
                    )
                    else -> SessionHealthInfo(
                        badgeText = "网页短效凭证",
                        detailText = "建议补充联通 App token_online 以获长效保活",
                        isLongLived = false
                    )
                }
            }

            Carrier.MOBILE -> {
                val isAppDirectRefresh = CmccAppDirectAuth.tryParseRefreshToken(token) != null
                val isAppEnvelope = !isAppDirectRefresh && (
                    MobileClient.tryParseCmccAutoLoginEnvelope(token) != null ||
                        token.contains("autoLogin", ignoreCase = true) ||
                        token.contains("reqBody", ignoreCase = true) ||
                        token.contains("\"xk\"", ignoreCase = true)
                    )
                val isH5Gateway = !isAppDirectRefresh && !isAppEnvelope && MobileClient.isCmccH5GatewayAccount(account)
                val isNativeAppCookieOnly = !isAppDirectRefresh && !isAppEnvelope && !isH5Gateway &&
                    cookie.contains("JSESSIONID=", ignoreCase = false) &&
                    cookie.contains("UID=", ignoreCase = false) &&
                    cookie.contains("ticketID=", ignoreCase = false)
                val hasSso = cookie.contains("cmccssotoken", ignoreCase = true)
                val hasUuid = cookie.contains("uuid=", ignoreCase = true)
                val hasSavedPwd = extra?.optString("mobilePassword", "").orEmpty().isNotBlank()
                when {
                    isAppDirectRefresh -> SessionHealthInfo(
                        badgeText = "移动App 12.5 · 免抓包长效",
                        detailText = "refreshToken 自动换票续期（每30分钟静默换新会话，与官方App互斥）",
                        isLongLived = true
                    )
                    isAppEnvelope -> SessionHealthInfo(
                        badgeText = "移动App 12.5 · 长效信封",
                        detailText = "加密信封直连保活（注：与官方App可能互挤）",
                        isLongLived = true
                    )
                    isH5Gateway -> SessionHealthInfo(
                        badgeText = "微厅App网关 · 约30分钟",
                        detailText = "独立会话不顶官方App，但移动服务端约30分钟强制过期；需长期在线请切换「App长效直连(免抓包)」",
                        isLongLived = false
                    )
                    hasSso && hasUuid -> SessionHealthInfo(
                        badgeText = "SSO + 微厅72h双通道自愈",
                        detailText = "SSOCheck + WebView + wx.10086 uniApi 三重兜底",
                        isLongLived = true
                    )
                    hasSso -> SessionHealthInfo(
                        badgeText = "SSO静默续期已激活",
                        detailText = "cmccssotoken + 后台 WebView 自动续期",
                        isLongLived = true
                    )
                    hasUuid -> SessionHealthInfo(
                        badgeText = "微厅72h长效通道",
                        detailText = "wx.10086.cn uniApi 72小时自愈可用",
                        isLongLived = true
                    )
                    hasSavedPwd -> SessionHealthInfo(
                        badgeText = "服务密码自动重登",
                        detailText = "Cookie 失效后自动使用服务密码静默重登",
                        isLongLived = true
                    )
                    isNativeAppCookieOnly -> SessionHealthInfo(
                        badgeText = "移动App会话 · 建议绑信封",
                        detailText = "当前仅含App短期Cookie，建议用App验证码重登生成长效信封",
                        isLongLived = false
                    )
                    else -> SessionHealthInfo(
                        badgeText = "H5网页会话",
                        detailText = "仅含短期会话 Cookie，建议用验证码登录启用长效 SSO",
                        isLongLived = false
                    )
                }
            }

            Carrier.TELECOM -> {
                val isV2 = extra?.optBoolean("v2", false) == true ||
                    account.extraJson.contains("\"v2\":true", ignoreCase = true)
                val hasSavedPwd = extra?.optString("telecomPassword", "").orEmpty().isNotBlank() ||
                    extra?.optString("password", "").orEmpty().isNotBlank()
                val hasPairToken = token.contains(":")
                val hasAppToken = token.isNotBlank() || extra?.optString("token", "").orEmpty().isNotBlank()
                when {
                    isV2 && hasSavedPwd -> SessionHealthInfo(
                        badgeText = "电信App v2 + 密码双保险",
                        detailText = "RSA/AES 会话过期时自动静默重登",
                        isLongLived = true
                    )
                    isV2 -> SessionHealthInfo(
                        badgeText = "电信App v2 · 加密长效",
                        detailText = "电信官方 App 客户端协议直连",
                        isLongLived = true
                    )
                    hasPairToken || hasSavedPwd -> SessionHealthInfo(
                        badgeText = "服务密码长效直连",
                        detailText = "支持手机+服务密码一键续期",
                        isLongLived = true
                    )
                    hasAppToken -> SessionHealthInfo(
                        badgeText = "电信App Token直连",
                        detailText = "电信 App 客户端 Token 直连（建议补填服务密码防过期）",
                        isLongLived = true
                    )
                    else -> SessionHealthInfo(
                        badgeText = "网厅Cookie会话",
                        detailText = "网厅短效会话，建议绑定电信 App 登录",
                        isLongLived = false
                    )
                }
            }
        }
    }

    private fun parseExtraJson(raw: String): JSONObject? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{")) return null
        return runCatching { JSONObject(trimmed) }.getOrNull()
    }
}
