package com.iosflow.monitor.network

import com.iosflow.monitor.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class WebhookRequestSpec(
    val url: String,
    val method: String,
    val jsonBody: String?,
    val providerLabel: String,
    val headers: Map<String, String> = emptyMap()
)

object WebhookNotifier {

    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    private fun urlEncodeSegment(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    internal fun sanitizeOutboundAlertText(raw: String): String =
        if (raw.isEmpty()) "" else RedactedLogFormatter.redact(raw)

    fun detectProviderLabel(rawUrl: String): String {
        val spec = buildWebhookRequestSpec(rawUrl, "t", "b") ?: return "未配置"
        return spec.providerLabel
    }

    fun buildWebhookRequestSpec(rawUrl: String, title: String, body: String): WebhookRequestSpec? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty() || trimmed.contains("[MASKED]")) return null
        val safeTitle = sanitizeOutboundAlertText(title)
        val safeBody = sanitizeOutboundAlertText(body)

        val hasTemplatePlaceholders = trimmed.contains("{title}") || trimmed.contains("{body}")
        if (hasTemplatePlaceholders) {
            val substituted = trimmed
                .replace("{title}", urlEncodeSegment(safeTitle))
                .replace("{body}", urlEncodeSegment(safeBody))
            val parsed = substituted.toHttpUrlOrNull() ?: return null
            if (parsed.scheme != "http" && parsed.scheme != "https") return null
            return WebhookRequestSpec(
                url = parsed.toString(),
                method = "GET",
                jsonBody = null,
                providerLabel = "自定义GET模板"
            )
        }

        val parsed = trimmed.toHttpUrlOrNull() ?: return null
        if (parsed.scheme != "http" && parsed.scheme != "https") return null

        val hostLower = parsed.host.lowercase()
        val pathLower = parsed.encodedPath.lowercase()
        val segments = parsed.pathSegments.filter { it.isNotBlank() }

        return when {
            hostLower.contains("feishu.cn") || hostLower.contains("larksuite.com") -> {
                val payload = JSONObject().apply {
                    put("msg_type", "text")
                    put("content", JSONObject().apply {
                        put("text", "【2TS】$safeTitle\n$safeBody")
                    })
                }
                WebhookRequestSpec(
                    url = parsed.toString(),
                    method = "POST",
                    jsonBody = payload.toString(),
                    providerLabel = "飞书机器人"
                )
            }

            hostLower.contains("dingtalk.com") -> {
                val payload = JSONObject().apply {
                    put("msgtype", "text")
                    put("text", JSONObject().apply {
                        put("content", "【2TS】$safeTitle\n$safeBody")
                    })
                }
                WebhookRequestSpec(
                    url = parsed.toString(),
                    method = "POST",
                    jsonBody = payload.toString(),
                    providerLabel = "钉钉机器人"
                )
            }

            hostLower.contains("qyapi.weixin.qq.com") -> {
                val payload = JSONObject().apply {
                    put("msgtype", "text")
                    put("text", JSONObject().apply {
                        put("content", "【2TS】$safeTitle\n$safeBody")
                    })
                }
                WebhookRequestSpec(
                    url = parsed.toString(),
                    method = "POST",
                    jsonBody = payload.toString(),
                    providerLabel = "企业微信机器人"
                )
            }

            hostLower.contains("ftqq.com") -> {
                val payload = JSONObject().apply {
                    put("title", safeTitle)
                    put("desp", safeBody)
                }
                WebhookRequestSpec(
                    url = parsed.toString(),
                    method = "POST",
                    jsonBody = payload.toString(),
                    providerLabel = "Server酱"
                )
            }

            hostLower.contains("pushplus.plus") -> {
                val resolvedToken = parsed.queryParameter("token")?.trim().orEmpty()
                    .ifEmpty { segments.firstOrNull { !it.equals("send", ignoreCase = true) }.orEmpty() }
                if (resolvedToken.isBlank()) return null
                val payload = JSONObject().apply {
                    put("token", resolvedToken)
                    put("title", safeTitle)
                    put("content", safeBody)
                    put("template", "txt")
                }
                WebhookRequestSpec(
                    url = "https://www.pushplus.plus/send",
                    method = "POST",
                    jsonBody = payload.toString(),
                    providerLabel = "PushPlus"
                )
            }

            hostLower.contains("api.telegram.org") -> {
                val botSegment = segments.firstOrNull { it.startsWith("bot", ignoreCase = true) }
                    ?.takeIf { it.length > 6 } ?: return null
                val chatId = parsed.queryParameter("chat_id")?.trim().orEmpty()
                if (chatId.isEmpty()) return null
                val targetUrl = parsed.newBuilder()
                    .query(null)
                    .encodedPath("/$botSegment/sendMessage")
                    .build()
                    .toString()
                val payload = JSONObject().apply {
                    put("chat_id", chatId)
                    put("text", "【2TS】$safeTitle\n$safeBody")
                }
                WebhookRequestSpec(
                    url = targetUrl,
                    method = "POST",
                    jsonBody = payload.toString(),
                    providerLabel = "Telegram Bot"
                )
            }

            hostLower == "ntfy.sh" || hostLower.endsWith(".ntfy.sh") -> {
                val topic = segments.firstOrNull()?.trim().orEmpty()
                if (topic.isEmpty()) return null
                val targetUrl = parsed.newBuilder()
                    .encodedPath("/")
                    .query(null)
                    .build()
                    .toString()
                val payload = JSONObject().apply {
                    put("topic", topic)
                    put("title", "【2TS】$safeTitle")
                    put("message", safeBody)
                }
                WebhookRequestSpec(
                    url = targetUrl,
                    method = "POST",
                    jsonBody = payload.toString(),
                    providerLabel = "ntfy 推送"
                )
            }

            hostLower.contains("discord.com") || hostLower.contains("discordapp.com") -> {
                val payload = JSONObject().apply {
                    put("content", "【2TS】$safeTitle\n$safeBody")
                }
                WebhookRequestSpec(
                    url = parsed.toString(),
                    method = "POST",
                    jsonBody = payload.toString(),
                    providerLabel = "Discord Webhook"
                )
            }

            pathLower.endsWith("/message") && !parsed.queryParameter("token").isNullOrBlank() -> {
                val payload = JSONObject().apply {
                    put("title", "【2TS】$safeTitle")
                    put("message", safeBody)
                    put("priority", 8)
                }
                WebhookRequestSpec(
                    url = parsed.toString(),
                    method = "POST",
                    jsonBody = payload.toString(),
                    providerLabel = "Gotify 推送"
                )
            }

            hostLower.contains("day.app") || pathLower.contains("bark") -> {
                val isSingleKeyPath = segments.size == 1 && !segments[0].equals("push", ignoreCase = true)
                val targetUrl = if (isSingleKeyPath) {
                    parsed.newBuilder().encodedPath("/push").query(null).build().toString()
                } else {
                    parsed.toString()
                }
                val payload = JSONObject().apply {
                    if (isSingleKeyPath) put("device_key", segments[0])
                    put("title", safeTitle)
                    put("body", safeBody)
                    put("group", "2TS流量监控")
                }
                WebhookRequestSpec(
                    url = targetUrl,
                    method = "POST",
                    jsonBody = payload.toString(),
                    providerLabel = "Bark"
                )
            }

            else -> {
                val payload = JSONObject().apply {
                    put("app", "2TS")
                    put("title", safeTitle)
                    put("body", safeBody)
                    put("message", safeBody)
                    put("content", "【2TS】$safeTitle\n$safeBody")
                    put("text", "$safeTitle\n$safeBody")
                }
                WebhookRequestSpec(
                    url = parsed.toString(),
                    method = "POST",
                    jsonBody = payload.toString(),
                    providerLabel = "通用JSON Webhook"
                )
            }
        }
    }

    suspend fun sendAlert(rawUrl: String, title: String, body: String): Result<String> = withContext(Dispatchers.IO) {
        val spec = buildWebhookRequestSpec(rawUrl, title, body)
            ?: return@withContext Result.failure(IllegalArgumentException("Webhook 地址无效或需以 http(s):// 开头"))
        runCatching {
            val client = HttpClientProvider.client.newBuilder()
                .callTimeout(10, TimeUnit.SECONDS)
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .build()

            val reqBuilder = Request.Builder()
                .url(spec.url)
                .header("User-Agent", "2TS-FlowMonitor/${BuildConfig.VERSION_NAME}")
            spec.headers.forEach { (k, v) -> reqBuilder.header(k, v) }

            if (spec.method == "POST") {
                reqBuilder.post((spec.jsonBody ?: "{}").toRequestBody(JSON_MEDIA_TYPE))
            } else {
                reqBuilder.get()
            }

            client.newCall(reqBuilder.build()).execute().use { resp ->
                val respText = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IllegalStateException("HTTP ${resp.code} ${resp.message}".trim())
                }
                if (respText.trim().startsWith("{")) {
                    val json = runCatching { JSONObject(respText) }.getOrNull()
                    if (json != null) {
                        val code = json.optInt("code", 0)
                        val errCode = json.optInt("errcode", 0)
                        val statusCode = json.optInt("StatusCode", 0)
                        if (errCode != 0) {
                            throw IllegalStateException(json.optString("errmsg", "errcode=$errCode"))
                        }
                        if (code != 0 && code != 200) {
                            throw IllegalStateException(json.optString("msg", json.optString("message", "code=$code")))
                        }
                        if (statusCode != 0) {
                            throw IllegalStateException(json.optString("StatusMessage", "StatusCode=$statusCode"))
                        }
                    }
                }
                "${spec.providerLabel} (HTTP ${resp.code})"
            }
        }.onFailure { if (it is CancellationException) throw it }
    }
}
