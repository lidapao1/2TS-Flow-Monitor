package com.iosflow.monitor.network

/**
 * Redacts personal identifiers (phone numbers) and authentication secrets
 * (cookies, tokens, passwords, session signatures) before sharing diagnostic logs.
 */
object RedactedLogFormatter {

    private val PHONE_REGEX = Regex("(?<!\\d)(1[3-9]\\d)\\d{4}(\\d{4})(?!\\d)")

    private val KV_SECRET_REGEX = Regex(
        "(?i)\\b(cmccssotoken|token_online|ecs_token|jsessionid-cmcc|jsessionid|ticketid|d\\.sid|uuid|uid|x-token|x-sign|access_token|refresh_token|refreshToken|riskToken|ssv|authorization|cookie|token|password|telecomPassword|mobilePassword|secret|session|xk|mobileH5Xk|cellNum|cid|appId|chat_id|device_key|webhookUrl|desmobile|userLoginName)\\s*=\\s*([^;\\s,&\"'\\n\\r]{5,})"
    )

    private val HEADER_SECRET_REGEX = Regex(
        "(?im)^(Cookie|Authorization|x-token|x-sign|xk)\\s*:\\s*(.{8,})$"
    )

    private val JSON_SECRET_REGEX = Regex(
        "(?i)\"(token|token_online|refreshToken|refresh_token|riskToken|ssv|cookie|password|mobilePassword|telecomPassword|cmccssotoken|ecs_token|jsessionid-cmcc|jsessionid|ticketid|uuid|x-token|secret|xk|mobileH5Xk|cellNum|cid|appId|chat_id|device_key|access_token|webhookUrl|desmobile|userLoginName)\"\\s*:\\s*\"([^\"]{5,})\""
    )

    private val ENVELOPE_TOKEN_REGEX = Regex(
        "(?i)((?:2TS_)?CMCC_(?:APP|REFRESH)_V1:|2TS_BACKUP_V2:)([A-Za-z0-9+/=_-]{8,})"
    )

    private val UNICOM_PAIR_TOKEN_REGEX = Regex(
        "\\b([A-Za-z0-9_-]{24,})#([A-Za-z0-9_-]{16,})\\b"
    )

    private val WEBHOOK_PATH_SECRET_REGEX = Regex(
        "(?i)(https?://api\\.day\\.app/|open-apis/bot/v2/hook/|sctapi\\.ftqq\\.com/|webhook/send\\?key=|https?://[^/\\s]+/bot\\d+:|https?://(?:www\\.)?pushplus\\.plus/(?:send/|\\?token=)?|https?://(?:[^/\\s]+\\.)?ntfy\\.sh/|https?://(?:ptb\\.|canary\\.)?discord(?:app)?\\.com/api/webhooks/\\d+/)([A-Za-z0-9._-]{5,})"
    )

    fun redact(raw: String): String {
        if (raw.isBlank()) return raw
        var out = raw
        out = PHONE_REGEX.replace(out) { m -> "${m.groupValues[1]}****${m.groupValues[2]}" }
        out = ENVELOPE_TOKEN_REGEX.replace(out) { m ->
            "${m.groupValues[1]}${maskSecretValue(m.groupValues[2])}"
        }
        out = UNICOM_PAIR_TOKEN_REGEX.replace(out) { m ->
            "${maskSecretValue(m.groupValues[1])}#${maskSecretValue(m.groupValues[2])}"
        }
        out = WEBHOOK_PATH_SECRET_REGEX.replace(out) { m ->
            "${m.groupValues[1]}${maskSecretValue(m.groupValues[2])}"
        }
        out = KV_SECRET_REGEX.replace(out) { m ->
            "${m.groupValues[1]}=${maskSecretValue(m.groupValues[2])}"
        }
        out = HEADER_SECRET_REGEX.replace(out) { m ->
            "${m.groupValues[1]}: ${maskSecretValue(m.groupValues[2].trim())}"
        }
        out = JSON_SECRET_REGEX.replace(out) { m ->
            "\"${m.groupValues[1]}\":\"${maskSecretValue(m.groupValues[2])}\""
        }
        return out
    }

    private fun maskSecretValue(value: String): String {
        val len = value.length
        return when {
            len <= 6 -> "***"
            len <= 12 -> "${value.take(2)}****${value.takeLast(2)}"
            else -> "${value.take(4)}****${value.takeLast(4)}"
        }
    }
}
