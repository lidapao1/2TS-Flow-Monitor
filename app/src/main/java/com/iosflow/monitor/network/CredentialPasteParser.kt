package com.iosflow.monitor.network

import com.iosflow.monitor.model.AuthMode
import com.iosflow.monitor.model.Carrier
import org.json.JSONObject
import java.util.Locale

data class ParsedCredential(
    val carrier: Carrier,
    val authMode: AuthMode,
    val phone: String,
    val cookie: String,
    val token: String,
    val appId: String,
    val extraJson: String,
    val isCmccEnvelope: Boolean,
    val statusNote: String,
    val previewLabel: String
)

object CredentialPasteParser {

    private val CURL_URL_REGEX = Regex("""https?://([^\s'"\\]+)""", RegexOption.IGNORE_CASE)
    private val CURL_COOKIE_REGEX = Regex(
        """(?:-H\s+['"]Cookie:\s*|(?:-b|--cookie)\s+['"])([^'"]+)['"]""",
        RegexOption.IGNORE_CASE
    )
    private val CURL_XTOKEN_REGEX = Regex(
        """-H\s+['"](?:x-token|token):\s*([^'"]+)['"]""",
        RegexOption.IGNORE_CASE
    )
    private val CURL_XK_REGEX = Regex(
        """-H\s+['"]xk:\s*([^'"]+)['"]""",
        RegexOption.IGNORE_CASE
    )
    private val CURL_TRACE_REGEX = Regex(
        """-H\s+['"]trace:\s*([^'"]+)['"]""",
        RegexOption.IGNORE_CASE
    )
    private val CURL_DATA_REGEX = Regex(
        """(?:--data-raw|--data-binary|--data|-d)\s+(['"])([\s\S]*?)\1"""
    )
    private val CURL_UA_REGEX = Regex(
        """(?:-H\s+['"]User-Agent:\s*|-A\s+['"])([^'"]+)['"]""",
        RegexOption.IGNORE_CASE
    )
    private val HTTP_POST_PATH_REGEX = Regex(
        """(?im)^\s*(?:POST|GET)\s+([^\s?]+)"""
    )
    private val HTTP_UA_REGEX = Regex(
        """(?im)^\s*user-agent\s*:\s*(.+)$"""
    )
    private val HTTP_XK_REGEX = Regex(
        """(?im)^\s*xk\s*:\s*(.+)$"""
    )
    private val HTTP_TRACE_REGEX = Regex(
        """(?im)^\s*trace\s*:\s*(.+)$"""
    )
    private val PHONE_REGEX = Regex("(?<!\\d)(1[3-9]\\d{9})(?!\\d)")

    fun parse(
        rawInput: String,
        selectedCarrier: Carrier,
        fallbackPhone: String = "",
        existingCookie: String = "",
        existingExtraJson: String = ""
    ): ParsedCredential {
        val clean = rawInput.trim()
        val phoneHint = fallbackPhone.trim()

        // 0.5) Mobile 12.5.6 Direct refreshToken bundle (CMCC_REFRESH_V1:{...})
        CmccAppDirectAuth.tryParseRefreshToken(clean)?.let { refreshCtx ->
            val resolvedPhone = phoneHint.ifBlank { refreshCtx.phone }
            return ParsedCredential(
                carrier = Carrier.MOBILE,
                authMode = AuthMode.PHONE_TOKEN,
                phone = resolvedPhone,
                cookie = existingCookie.trim(),
                token = CmccAppDirectAuth.serializeRefreshToken(refreshCtx.copy(phone = resolvedPhone)),
                appId = "",
                extraJson = existingExtraJson.trim(),
                isCmccEnvelope = true,
                statusNote = "移动App免抓包长效凭证",
                previewLabel = "移动 App 12.5.6 refreshToken 长效换票凭证" +
                    maskPhoneForPreview(resolvedPhone).let { if (it.isNotBlank()) " ($it)" else "" }
            )
        }

        // 1) Mobile 12.5 autoLogin ciphertext / envelope (highest specificity)
        val cmccEnvPhone = MobileClient.tryExtractPhoneFromCmccEnvelope(clean)
        if (MobileClient.tryParseCmccAutoLoginEnvelope(clean) != null) {
            val cleanEnvelopeToken = MobileClient.normalizeCmccEnvelopeToken(clean)
                ?: clean.replaceFirst(Regex("(?i)^(?:2TS_)?CMCC_APP_V1:"), "").trim()
            val resolvedPhone = phoneHint.ifBlank { cmccEnvPhone.orEmpty() }
            return ParsedCredential(
                carrier = Carrier.MOBILE,
                authMode = AuthMode.PHONE_TOKEN,
                phone = resolvedPhone,
                cookie = existingCookie.trim(),
                token = cleanEnvelopeToken,
                appId = "",
                extraJson = existingExtraJson.trim(),
                isCmccEnvelope = true,
                statusNote = "移动App长效凭证",
                previewLabel = "移动 App 12.5 长效加密凭证" + maskPhoneForPreview(resolvedPhone).let { if (it.isNotBlank()) " ($it)" else "" }
            )
        }

        // 1.5) HAR capture or BoxJS / JSON export containing China Mobile 12.5 autoLogin envelope
        MobileClient.tryExtractCmccEnvelopeFromHarOrJson(clean)?.let { (envToken, urlPath, reqUa) ->
            val envPhone = MobileClient.tryExtractPhoneFromCmccEnvelope(envToken)
            val resolvedPhone = phoneHint.ifBlank { envPhone.orEmpty() }
            val mergedExtra = buildCmccMetaExtraJson(existingExtraJson, urlPath, reqUa)
            return ParsedCredential(
                carrier = Carrier.MOBILE,
                authMode = AuthMode.PHONE_TOKEN,
                phone = resolvedPhone,
                cookie = "",
                token = envToken,
                appId = "",
                extraJson = mergedExtra,
                isCmccEnvelope = true,
                statusNote = "移动App autoLogin永久长效",
                previewLabel = "移动 App autoLogin 长效信封 (HAR/BoxJS自动提取)" +
                    maskPhoneForPreview(resolvedPhone).let { if (it.isNotBlank()) " ($it)" else "" }
            )
        }

        // 2) cURL command extraction (supports bash '\' and Windows '^' line continuations)
        if (clean.startsWith("curl", ignoreCase = true) ||
            (clean.contains("curl ", ignoreCase = true) && clean.contains("http", ignoreCase = true))
        ) {
            val lineUnfolded = clean.replace(Regex("[\\^\\\\]\\r?\\n"), " ")
            val unfolded = if (lineUnfolded.contains("^\"") || lineUnfolded.contains("^'")) {
                lineUnfolded.replace(Regex("""\^([\"'&;|<>^%{}])"""), "$1")
            } else {
                lineUnfolded
            }
            val fullUrlStr = CURL_URL_REGEX.find(unfolded)?.value.orEmpty()
            val urlHost = CURL_URL_REGEX.find(unfolded)?.groupValues?.getOrNull(1)
                ?.substringBefore('/')
                ?.lowercase(Locale.ROOT)
                .orEmpty()
            val curlData = CURL_DATA_REGEX.find(unfolded)?.groupValues?.getOrNull(2)?.trim().orEmpty()
                .ifBlank { CURL_DATA_REGEX.find(clean)?.groupValues?.getOrNull(2)?.trim().orEmpty() }
            if (curlData.isNotBlank() && MobileClient.tryParseCmccAutoLoginEnvelope(curlData) != null) {
                val urlPath = extractUrlPath(fullUrlStr, urlHost)
                val curlUa = CURL_UA_REGEX.find(unfolded)?.groupValues?.getOrNull(1)?.trim().orEmpty()
                return buildCmccAutoLoginCredential(curlData, phoneHint, existingExtraJson, urlPath, curlUa, "cURL提取")
            }
            val detectedCarrier = detectCarrierFromHost(urlHost, selectedCarrier)
            val curlCookie = CURL_COOKIE_REGEX.find(unfolded)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            val curlToken = CURL_XTOKEN_REGEX.find(unfolded)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            val curlXk = extractXkFromTraceOrHeader(
                CURL_XK_REGEX.find(unfolded)?.groupValues?.getOrNull(1).orEmpty(),
                CURL_TRACE_REGEX.find(unfolded)?.groupValues?.getOrNull(1).orEmpty()
            )
            return buildExtractedHttpCredential(
                detectedCarrier = detectedCarrier,
                phoneHint = phoneHint,
                rawTextForPhone = unfolded,
                cookie = curlCookie,
                token = curlToken,
                xk = curlXk,
                urlHost = urlHost,
                existingExtraJson = existingExtraJson,
                sourceTag = "cURL 提取"
            )
        }

        // 2.2) Browser DevTools "Copy as fetch"
        if (clean.startsWith("fetch(", ignoreCase = true) ||
            Regex("""(?i)^\s*(?:await\s+)?fetch\s*\(\s*['"]https?://""").containsMatchIn(clean)
        ) {
            val fullUrlStr = CURL_URL_REGEX.find(clean)?.value.orEmpty()
            val urlHost = extractUrlHost(clean)
            val optsRaw = clean.substringAfter(',', "").substringBeforeLast(')').trim()
            val optsJson = if (optsRaw.startsWith("{")) runCatching { JSONObject(optsRaw) }.getOrNull() else null
            val bodyStr = optsJson?.optString("body", "")?.trim().orEmpty()
                .ifBlank {
                    Regex(""""body"\s*:\s*["']([^"']*)["']""").find(clean)?.groupValues?.getOrNull(1)?.trim().orEmpty()
                }
            val headersMap = linkedMapOf<String, String>()
            optsJson?.optJSONObject("headers")?.let { hdrObj ->
                val keys = hdrObj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    headersMap[k.lowercase(Locale.ROOT)] = hdrObj.optString(k, "").trim()
                }
            }
            if (bodyStr.isNotBlank() && MobileClient.tryParseCmccAutoLoginEnvelope(bodyStr) != null) {
                return buildCmccAutoLoginCredential(
                    envelopeRaw = bodyStr,
                    phoneHint = phoneHint,
                    existingExtraJson = existingExtraJson,
                    urlPath = extractUrlPath(fullUrlStr, urlHost),
                    userAgent = headersMap["user-agent"].orEmpty(),
                    sourceLabel = "Fetch提取"
                )
            }
            val detectedCarrier = detectCarrierFromHost(urlHost, selectedCarrier)
            val fetchCookie = headersMap["cookie"].orEmpty()
                .ifBlank { Regex("""(?i)["']cookie["']\s*:\s*["']([^"']+)["']""").find(clean)?.groupValues?.getOrNull(1)?.trim().orEmpty() }
            val fetchToken = (headersMap["x-token"] ?: headersMap["token"]).orEmpty()
                .ifBlank { Regex("""(?i)["'](?:x-token|token)["']\s*:\s*["']([^"']+)["']""").find(clean)?.groupValues?.getOrNull(1)?.trim().orEmpty() }
            val rawXk = headersMap["xk"].orEmpty()
                .ifBlank { Regex("""(?i)["']xk["']\s*:\s*["']([^"']+)["']""").find(clean)?.groupValues?.getOrNull(1)?.trim().orEmpty() }
            val rawTrace = headersMap["trace"].orEmpty()
                .ifBlank { Regex("""(?i)["']trace["']\s*:\s*["']([^"']+)["']""").find(clean)?.groupValues?.getOrNull(1)?.trim().orEmpty() }
            val fetchXk = extractXkFromTraceOrHeader(rawXk, rawTrace)
            return buildExtractedHttpCredential(
                detectedCarrier = detectedCarrier,
                phoneHint = phoneHint,
                rawTextForPhone = clean,
                cookie = fetchCookie,
                token = fetchToken,
                xk = fetchXk,
                urlHost = urlHost,
                existingExtraJson = existingExtraJson,
                sourceTag = "Fetch 提取"
            )
        }

        // 2.3) Windows PowerShell "Copy as PowerShell" (Invoke-WebRequest / Invoke-RestMethod / System.Net.Cookie)
        if (Regex("""(?i)\b(?:Invoke-WebRequest|Invoke-RestMethod|System\.Net\.Cookie)\b""").containsMatchIn(clean)) {
            val fullUrlStr = CURL_URL_REGEX.find(clean)?.value.orEmpty()
            val urlHost = extractUrlHost(clean)
            val psBody = Regex("""-Body\s+["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                .find(clean)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            val psUa = Regex("""(?i)(?:-UserAgent\s+|["']user-agent["']\s*=\s*)["']([^"']+)["']""")
                .find(clean)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            if (psBody.isNotBlank() && MobileClient.tryParseCmccAutoLoginEnvelope(psBody) != null) {
                return buildCmccAutoLoginCredential(
                    envelopeRaw = psBody,
                    phoneHint = phoneHint,
                    existingExtraJson = existingExtraJson,
                    urlPath = extractUrlPath(fullUrlStr, urlHost),
                    userAgent = psUa,
                    sourceLabel = "PowerShell提取"
                )
            }
            val cookieParts = mutableListOf<String>()
            val cookieDomains = mutableListOf<String>()
            val netCookieRegex = Regex("""System\.Net\.Cookie\s*\(\s*["']([^"']+)["']\s*,\s*["']([^"']*)["'](?:\s*,\s*["'][^"']*["']\s*,\s*["']([^"']+)["'])?""")
            for (m in netCookieRegex.findAll(clean)) {
                val cName = m.groupValues[1].trim()
                val cVal = m.groupValues[2].trim()
                if (cName.isNotEmpty()) cookieParts += "$cName=$cVal"
                val dom = m.groupValues.getOrNull(3)?.trim().orEmpty()
                if (dom.isNotEmpty()) cookieDomains += dom
            }
            Regex("""(?i)["']cookie["']\s*=\s*["']([^"']+)["']""").find(clean)?.groupValues?.getOrNull(1)?.trim()
                ?.takeIf { it.isNotEmpty() }?.let { cookieParts += it }
            val psCookie = cookieParts.joinToString("; ")
            val psToken = Regex("""(?i)["'](?:x-token|token)["']\s*=\s*["']([^"']+)["']""")
                .find(clean)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            val psXk = extractXkFromTraceOrHeader(
                Regex("""(?i)["']xk["']\s*=\s*["']([^"']+)["']""").find(clean)?.groupValues?.getOrNull(1).orEmpty(),
                Regex("""(?i)["']trace["']\s*=\s*["']([^"']+)["']""").find(clean)?.groupValues?.getOrNull(1).orEmpty()
            )
            val hostHint = urlHost.ifBlank { cookieDomains.firstOrNull().orEmpty().lowercase(Locale.ROOT) }
            val detectedCarrier = detectCarrierFromHost(hostHint, selectedCarrier)
            return buildExtractedHttpCredential(
                detectedCarrier = detectedCarrier,
                phoneHint = phoneHint,
                rawTextForPhone = clean,
                cookie = psCookie,
                token = psToken,
                xk = psXk,
                urlHost = hostHint,
                existingExtraJson = existingExtraJson,
                sourceTag = "PowerShell 提取"
            )
        }

        // 2.5) HTTP Header Block / Raw HTTP request dump with autoLogin body or Cookie/x-token headers
        val splitParts = clean.split(Regex("""\r?\n\r?\n"""), limit = 2)
        if (splitParts.size == 2) {
            val httpBody = splitParts[1].trim()
            if (httpBody.isNotBlank() && MobileClient.tryParseCmccAutoLoginEnvelope(httpBody) != null) {
                val reqPath = HTTP_POST_PATH_REGEX.find(splitParts[0])?.groupValues?.getOrNull(1)?.trim().orEmpty()
                val rawUa = HTTP_UA_REGEX.find(splitParts[0])?.groupValues?.getOrNull(1)?.trim()?.trimEnd('\r').orEmpty()
                return buildCmccAutoLoginCredential(httpBody, phoneHint, existingExtraJson, reqPath, rawUa, "请求原文")
            }
        }
        val hasPrimaryHttpHeader = Regex("""(?im)^\s*(?:cookie|x-token|token|xk)\s*:\s*.+$""").containsMatchIn(clean) ||
            (HTTP_TRACE_REGEX.containsMatchIn(clean) && Regex("""(?im)^\s*host\s*:\s*.+$""").containsMatchIn(clean))
        if (hasPrimaryHttpHeader) {
            val hdrCookie = Regex("""(?im)^\s*cookie\s*:\s*(.+)$""")
                .findAll(clean)
                .map { it.groupValues[1].trim().trimEnd('\r') }
                .filter { it.isNotBlank() }
                .joinToString("; ")
            val hdrToken = Regex("""(?im)^\s*(?:x-token|token)\s*:\s*(.+)$""")
                .find(clean)?.groupValues?.getOrNull(1)?.trim()?.trimEnd('\r').orEmpty()
            val hdrXk = extractXkFromTraceOrHeader(
                HTTP_XK_REGEX.find(clean)?.groupValues?.getOrNull(1).orEmpty(),
                HTTP_TRACE_REGEX.find(clean)?.groupValues?.getOrNull(1).orEmpty()
            )
            val hdrHost = Regex("""(?im)^\s*host\s*:\s*([^\s:]+)""")
                .find(clean)?.groupValues?.getOrNull(1)?.lowercase(Locale.ROOT).orEmpty()
            val detectedCarrier = detectCarrierFromHost(hdrHost, selectedCarrier)
            return buildExtractedHttpCredential(
                detectedCarrier = detectedCarrier,
                phoneHint = phoneHint,
                rawTextForPhone = clean,
                cookie = hdrCookie,
                token = hdrToken,
                xk = hdrXk,
                urlHost = hdrHost,
                existingExtraJson = existingExtraJson,
                sourceTag = "HTTP 请求头提取"
            )
        }

        // 3) Structured JSON credentials (1TS Unicom bundle / Telecom token JSON / cookie JSON)
        if (clean.startsWith("{")) {
            val json = runCatching { JSONObject(clean) }.getOrNull()
            if (json != null) {
                val tokOnline = json.optString("token_online", "").trim()
                val appId = json.optString("appId", "").trim()
                val rawToken = json.optString("token", "").trim()
                    .ifBlank { json.optString("x-token", "").trim() }
                val rawCookie = json.optString("cookie", "").trim()
                val jsonPhone = phoneHint
                    .ifBlank { json.optString("phone", "").trim() }
                    .ifBlank { json.optString("mobile", "").trim() }
                if (tokOnline.isNotBlank()) {
                    return ParsedCredential(
                        carrier = Carrier.UNICOM,
                        authMode = AuthMode.PHONE_TOKEN,
                        phone = jsonPhone,
                        cookie = rawCookie.ifBlank { existingCookie.trim() },
                        token = tokOnline,
                        appId = appId,
                        extraJson = clean,
                        isCmccEnvelope = false,
                        statusNote = "联通 token_online 长效配置",
                        previewLabel = "联通 JSON 配置（token_online" + (if (appId.isNotBlank()) " + appId" else "") + "）"
                    )
                }
                if (rawToken.isNotBlank()) {
                    val c = if (json.has("provinceCode") || json.has("cityCode") || json.optBoolean("v2", false)) {
                        Carrier.TELECOM
                    } else {
                        selectedCarrier
                    }
                    return ParsedCredential(
                        carrier = c,
                        authMode = AuthMode.PHONE_TOKEN,
                        phone = jsonPhone,
                        cookie = rawCookie,
                        token = rawToken,
                        appId = appId,
                        extraJson = clean,
                        isCmccEnvelope = false,
                        statusNote = "${c.shortName} JSON Token 凭证",
                        previewLabel = "${c.shortName} JSON Token 配置"
                    )
                }
                if (rawCookie.isNotBlank()) {
                    return ParsedCredential(
                        carrier = selectedCarrier,
                        authMode = AuthMode.MANUAL_COOKIE,
                        phone = jsonPhone,
                        cookie = rawCookie,
                        token = "",
                        appId = appId,
                        extraJson = existingExtraJson.trim(),
                        isCmccEnvelope = false,
                        statusNote = "${selectedCarrier.shortName} JSON Cookie",
                        previewLabel = "${selectedCarrier.shortName} JSON Cookie"
                    )
                }
            }
        }

        // 4) Unicom 1TS compact token_online#appId format
        if (clean.contains("#") && !clean.contains("=") && !clean.contains(" ")) {
            val tokPart = clean.substringBefore("#").trim()
            val appPart = clean.substringAfter("#").trim()
            val looksLikeUnicomTokenApp = selectedCarrier == Carrier.UNICOM ||
                clean.contains("Chinaunicom", ignoreCase = true) ||
                (tokPart.length >= 24 && appPart.length >= 16)
            if (tokPart.isNotBlank() && looksLikeUnicomTokenApp) {
                return ParsedCredential(
                    carrier = Carrier.UNICOM,
                    authMode = AuthMode.PHONE_TOKEN,
                    phone = phoneHint,
                    cookie = "",
                    token = clean,
                    appId = appPart,
                    extraJson = existingExtraJson.trim(),
                    isCmccEnvelope = false,
                    statusNote = "联通 1TS Token#AppId",
                    previewLabel = "联通 1TS 长效格式 (token_online#appId)"
                )
            }
        }

        // 5) Raw Cookie vs raw Token (infer unambiguous carrier cookies, keep generic JSESSIONID on selectedCarrier)
        val singleLine = clean.replace(Regex("[\\r\\n]+"), " ").replace(Regex("\\s{2,}"), " ").trim()
        val isCookieStr = singleLine.contains("=") || singleLine.contains(";")
        val resolvedCarrier = when {
            isCookieStr && (singleLine.contains("ecs_token=", ignoreCase = true) || singleLine.contains("token_online=", ignoreCase = true)) -> Carrier.UNICOM
            isCookieStr && (singleLine.contains("cmccssotoken=", ignoreCase = true) || singleLine.contains("jsessionid-cmcc=", ignoreCase = true)) -> Carrier.MOBILE
            else -> selectedCarrier
        }
        val detectedPhone = phoneHint.ifBlank { PHONE_REGEX.find(singleLine)?.groupValues?.getOrNull(1).orEmpty() }
        val isMobile125Cookie = resolvedCarrier == Carrier.MOBILE &&
            !singleLine.contains("jsessionid-cmcc", ignoreCase = true) &&
            !HttpClientProvider.extractCookieValue(singleLine, "JSESSIONID").isNullOrBlank()

        val preview = when {
            isMobile125Cookie -> "移动 App 12.5 JSESSIONID Cookie"
            resolvedCarrier == Carrier.MOBILE && singleLine.contains("cmccssotoken", ignoreCase = true) ->
                "移动 SSO 长效 Cookie (cmccssotoken)"
            resolvedCarrier == Carrier.UNICOM && singleLine.contains("ecs_token", ignoreCase = true) ->
                "联通 App Cookie (ecs_token)"
            isCookieStr -> "${resolvedCarrier.shortName} Cookie 字符串"
            else -> "${resolvedCarrier.shortName} Token 凭证"
        }

        return ParsedCredential(
            carrier = resolvedCarrier,
            authMode = if (isCookieStr) AuthMode.MANUAL_COOKIE else AuthMode.PHONE_TOKEN,
            phone = detectedPhone,
            cookie = if (isCookieStr) singleLine else "",
            token = if (isCookieStr) "" else singleLine,
            appId = "",
            extraJson = existingExtraJson.trim(),
            isCmccEnvelope = false,
            statusNote = if (isMobile125Cookie) "移动App 12.5 Cookie" else "手动导入凭证",
            previewLabel = preview
        )
    }

    internal fun extractXkFromTraceOrHeader(explicitXk: String, traceHeader: String): String {
        val cleanExplicit = explicitXk.trim().trimEnd('\r')
        if (cleanExplicit.isNotBlank()) return cleanExplicit
        val cleanTrace = traceHeader.trim().trimEnd('\r')
        if (!cleanTrace.contains("_/")) return ""
        val candidate = cleanTrace.substringBefore("_/").trim()
        return if (candidate.length in 8..64 && candidate.none { it.isWhitespace() || it == '"' || it == '\'' }) {
            candidate
        } else {
            ""
        }
    }

    private fun extractUrlHost(raw: String): String =
        CURL_URL_REGEX.find(raw)?.groupValues?.getOrNull(1)
            ?.substringBefore('/')
            ?.lowercase(Locale.ROOT)
            .orEmpty()

    private fun extractUrlPath(fullUrl: String, urlHost: String): String =
        runCatching {
            val afterHost = if (urlHost.isNotBlank()) fullUrl.substringAfter(urlHost, "") else ""
            afterHost.substringBefore('?').trim()
        }.getOrDefault("")

    private fun detectCarrierFromHost(host: String, fallback: Carrier): Carrier = when {
        host.contains("10010.com") -> Carrier.UNICOM
        host.contains("189.cn") -> Carrier.TELECOM
        host.contains("10086.cn") -> Carrier.MOBILE
        else -> fallback
    }

    private fun buildCmccAutoLoginCredential(
        envelopeRaw: String,
        phoneHint: String,
        existingExtraJson: String,
        urlPath: String,
        userAgent: String,
        sourceLabel: String
    ): ParsedCredential {
        val envPhone = MobileClient.tryExtractPhoneFromCmccEnvelope(envelopeRaw)
        val resolvedPhone = phoneHint.ifBlank { envPhone.orEmpty() }
        val mergedExtra = buildCmccMetaExtraJson(existingExtraJson, urlPath, userAgent)
        return ParsedCredential(
            carrier = Carrier.MOBILE,
            authMode = AuthMode.PHONE_TOKEN,
            phone = resolvedPhone,
            cookie = "",
            token = MobileClient.normalizeCmccEnvelopeToken(envelopeRaw) ?: envelopeRaw,
            appId = "",
            extraJson = mergedExtra,
            isCmccEnvelope = true,
            statusNote = "移动App autoLogin永久长效",
            previewLabel = "移动 App autoLogin 长效信封 ($sourceLabel)" +
                maskPhoneForPreview(resolvedPhone).let { if (it.isNotBlank()) " ($it)" else "" }
        )
    }

    private fun buildExtractedHttpCredential(
        detectedCarrier: Carrier,
        phoneHint: String,
        rawTextForPhone: String,
        cookie: String,
        token: String,
        xk: String,
        urlHost: String,
        existingExtraJson: String,
        sourceTag: String
    ): ParsedCredential {
        val detectedPhone = phoneHint.ifBlank { PHONE_REGEX.find(rawTextForPhone)?.groupValues?.getOrNull(1).orEmpty() }
        val mode = if (token.isNotBlank() && cookie.isBlank()) AuthMode.PHONE_TOKEN else AuthMode.MANUAL_COOKIE
        val isMobileH5Gw = detectedCarrier == Carrier.MOBILE && (urlHost.contains("h.app.coc.10086.cn") || xk.isNotBlank())
        val resolvedExtraJson = if (isMobileH5Gw) {
            buildMobileH5GatewayExtraJson(existingExtraJson, xk)
        } else {
            existingExtraJson.trim()
        }
        val label = buildString {
            append("${detectedCarrier.shortName} $sourceTag")
            if (cookie.isNotBlank()) append(" · Cookie")
            if (token.isNotBlank()) append(" · Token")
            if (isMobileH5Gw) append(if (xk.isNotBlank()) " · 微厅网关(xk)" else " · 微厅网关")
        }
        return ParsedCredential(
            carrier = detectedCarrier,
            authMode = mode,
            phone = detectedPhone,
            cookie = cookie,
            token = token,
            appId = "",
            extraJson = resolvedExtraJson,
            isCmccEnvelope = false,
            statusNote = if (isMobileH5Gw) "移动微厅App网关长效" else "${detectedCarrier.shortName} $sourceTag",
            previewLabel = label
        )
    }

    private fun maskPhoneForPreview(phone: String): String {
        return if (phone.length == 11) "${phone.take(3)}****${phone.takeLast(4)}" else phone
    }

    private fun buildMobileH5GatewayExtraJson(existingExtraJson: String, xk: String): String {
        val obj = runCatching {
            val trimmed = existingExtraJson.trim()
            if (trimmed.startsWith("{")) JSONObject(trimmed) else JSONObject()
        }.getOrDefault(JSONObject())
        obj.put("mobileH5Gateway", true)
        if (xk.isNotBlank()) {
            obj.put("mobileH5Xk", xk)
        }
        return obj.toString()
    }

    private fun buildCmccMetaExtraJson(
        existingExtraJson: String,
        loginPath: String,
        userAgent: String
    ): String {
        val obj = runCatching {
            val trimmed = existingExtraJson.trim()
            if (trimmed.startsWith("{")) JSONObject(trimmed) else JSONObject()
        }.getOrDefault(JSONObject())
        if (loginPath.startsWith("/biz-orange/") && loginPath.endsWith("/autoLogin")) {
            obj.put("cmccLoginPath", loginPath)
        }
        if (userAgent.isNotBlank()) {
            obj.put("cmccUserAgent", userAgent)
        }
        return if (obj.length() > 0) obj.toString() else ""
    }
}
