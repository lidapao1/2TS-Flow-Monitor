package com.iosflow.monitor.network

import com.iosflow.monitor.data.FlowCalculator
import com.iosflow.monitor.model.BucketCategory
import com.iosflow.monitor.model.SubPackageItem
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.Base64
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * China Mobile `wx.10086.cn/website/uniApi/getNewMarginInfo` WeChat H5 fallback channel & AES codec.
 */
internal object CmccWxChannelClient {

    private const val WX_NEW_HOME_URL = "https://wx.10086.cn/website/spa/main/newHome"
    private const val WX_MAIN_PLAN_URL = "https://wx.10086.cn/website/serviceMargin/getMainPlan"
    private const val WX_FARE_BALANCE_URL = "https://wx.10086.cn/website/fareBalance"
    private const val WX_NEW_MARGIN_URL = "https://wx.10086.cn/website/uniApi/getNewMarginInfo"
    private const val WX_SCORE_URL = "https://wx.10086.cn/website/score/news"
    private const val WX_SSO_CHECK_URL =
        "https://login.10086.cn/SSOCheck.action?channelID=12034&backUrl=https%3A%2F%2Fwx.10086.cn%2Fwebsite%2Fspa%2Fmain%2FnewHome"
    private const val WX_AES_KEY = "1234123412ABCDEF"
    private const val WX_AES_IV = "ABCDEF1234123412"
    private const val WX_FP_HEADER = "e76ccba5165fa9b4966ad82a0088e520"
    private const val WX_LRSBHBG8_VALUE = "ZS93dUFVa2kzaEpQSjM0SG55MUFDdz09"

    data class WxQueryOutcome(
        val parsed: MobileClient.ParsedMobileData?,
        val updatedCookie: String,
        val authExpired: Boolean,
        val maintenanceMsg: String?
    )

    private fun followWxSsoCheck(cookie: String): String {
        var working = cookie
        var nextUrl: HttpUrl? = WX_SSO_CHECK_URL.toHttpUrlOrNull() ?: return working
        runCatching {
            for (hop in 0 until 6) {
                val url = nextUrl ?: break
                val reqBuilder = Request.Builder()
                    .url(url)
                    .get()
                    .header("User-Agent", MobileClient.DESKTOP_CHROME_UA)
                    .header("Accept", "text/html,application/xhtml+xml,*/*")
                    .header("Referer", WX_NEW_HOME_URL)
                if (working.isNotBlank()) {
                    reqBuilder.header("Cookie", working)
                }
                MobileClient.noRedirectClient.newCall(reqBuilder.build()).execute().use { resp ->
                    val setCookies = resp.headers("Set-Cookie")
                    if (setCookies.isNotEmpty()) {
                        working = HttpClientProvider.mergeCookies(working, setCookies)
                    }
                    if (resp.code in listOf(301, 302, 303, 307, 308)) {
                        val loc = resp.header("Location").orEmpty()
                        if (loc.isBlank() || loc.contains("artifact=-1") || loc.contains("login.10086.cn/login", ignoreCase = true)) {
                            return working
                        }
                        nextUrl = resp.request.url.resolve(loc)
                    } else {
                        nextUrl = null
                    }
                }
            }
        }
        return working
    }

    fun generateWxUniFingerprint(ua: String, screenW: Int = 1920, screenH: Int = 1080): String {
        val rng = MobileClient.cmccAppRandom
        val tsHex = java.lang.Long.toHexString(System.currentTimeMillis())
        val rand7 = buildString(7) {
            repeat(7) { append(rng.nextInt(10)) }
        }
        val buf = ArrayList<Int>(4)
        var a = 0L
        for (ch in ua) {
            val t = ch.code and 0xFF
            buf.add(0, t)
            if (buf.size >= 4) {
                var n = 0L
                for (i in 0 until 4) {
                    n = n or ((buf[i].toLong() and 0xFFL) shl (8 * i))
                }
                a = a xor n
                buf.clear()
            }
        }
        if (buf.isNotEmpty()) {
            var n = 0L
            for (i in buf.indices) {
                n = n or ((buf[i].toLong() and 0xFFL) shl (8 * i))
            }
            a = a xor n
        }
        val uaHashHex = java.lang.Long.toHexString(a and 0xFFFFFFFFL)
        val screenHex = java.lang.Long.toHexString((screenW.toLong() * screenH.toLong()).coerceAtLeast(1L))
        val rand15 = buildString(15) {
            repeat(15) { append(rng.nextInt(10)) }
        }
        return "$tsHex-$rand7-$uaHashHex-$screenHex-$rand15"
    }

    fun decryptWxPayload(raw: String): String {
        if (raw.isBlank()) return raw
        val stripped = raw.replace(Regex("\\s+"), "")
        val candidates = ArrayList<ByteArray>(2)
        if (stripped.length >= 32 && stripped.length % 2 == 0 &&
            stripped.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
        ) {
            runCatching {
                ByteArray(stripped.length / 2) { idx ->
                    stripped.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
                }
            }.getOrNull()?.let { candidates += it }
        }
        if (stripped.length >= 16 && stripped.all { it.isLetterOrDigit() || it in "+/=_-" }) {
            runCatching {
                var normalized = stripped.replace('-', '+').replace('_', '/')
                val rem = normalized.length % 4
                if (rem != 0) normalized += "=".repeat(4 - rem)
                Base64.getDecoder().decode(normalized)
            }.getOrNull()?.let { candidates += it }
        }
        val keySpec = SecretKeySpec(WX_AES_KEY.toByteArray(Charsets.UTF_8), "AES")
        val ivSpec = IvParameterSpec(WX_AES_IV.toByteArray(Charsets.UTF_8))
        for (bytes in candidates) {
            if (bytes.isEmpty() || bytes.size % 16 != 0) continue
            val decrypted = runCatching {
                val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                cipher.init(Cipher.DECRYPT_MODE, keySpec, ivSpec)
                String(cipher.doFinal(bytes), Charsets.UTF_8)
            }.getOrNull()
            if (!decrypted.isNullOrBlank()) return decrypted
        }
        return raw
    }

    fun queryWxUniApiFallback(
        initialCookie: String,
        diagnostics: StringBuilder
    ): WxQueryOutcome {
        var workingCookie = initialCookie
        if (!workingCookie.contains("uuid=", ignoreCase = true) &&
            workingCookie.contains("cmccssotoken", ignoreCase = true)
        ) {
            workingCookie = followWxSsoCheck(workingCookie)
        }
        var csrfToken = ""
        runCatching {
            val reqBuilder = Request.Builder()
                .url(WX_NEW_HOME_URL)
                .get()
                .header("User-Agent", MobileClient.DESKTOP_CHROME_UA)
                .header("Accept", "text/html,application/xhtml+xml,*/*")
                .header("Referer", WX_NEW_HOME_URL)
            if (workingCookie.isNotBlank()) {
                reqBuilder.header("Cookie", workingCookie)
            }
            HttpClientProvider.client.newCall(reqBuilder.build()).execute().use { resp ->
                if (resp.headers("Set-Cookie").isNotEmpty()) {
                    workingCookie = HttpClientProvider.mergeCookies(workingCookie, resp.headers("Set-Cookie"))
                }
                val html = resp.body?.string().orEmpty()
                csrfToken = Regex("\"csrf\"\\s*:\\s*\"([^\"]+)\"").find(html)?.groupValues?.getOrNull(1).orEmpty()
            }
        }

        val uniHeaders = LinkedHashMap<String, String>().apply {
            if (csrfToken.isNotBlank()) put("csrf-token", csrfToken)
            put(WX_FP_HEADER, generateWxUniFingerprint(MobileClient.DESKTOP_CHROME_UA))
            put("Lrsbhbg8", WX_LRSBHBG8_VALUE)
        }

        fun isMaintenanceHtml(text: String): Boolean {
            return text.contains("系统升级") || text.contains("升级维护") || text.contains("系统维护中")
        }

        fun execWx(
            url: String,
            method: String = "GET",
            jsonBody: String? = null,
            useUniHeaders: Boolean = false
        ): Triple<Int, JSONObject?, String?> {
            val ts = System.currentTimeMillis()
            val fullUrl = if (url.contains("?")) "$url&t=$ts" else "$url?t=$ts"
            val builder = Request.Builder()
                .url(fullUrl)
                .header("User-Agent", MobileClient.DESKTOP_CHROME_UA)
                .header("Accept", "application/json, text/plain, */*")
                .header("Origin", "https://wx.10086.cn")
                .header("Referer", WX_NEW_HOME_URL)
                .header("X-Requested-With", "XMLHttpRequest")
            if (workingCookie.isNotBlank()) {
                builder.header("Cookie", workingCookie)
            }
            if (useUniHeaders) {
                uniHeaders.forEach { (k, v) -> builder.header(k, v) }
            }
            if (method == "POST") {
                builder.post((jsonBody ?: "{}").toRequestBody(MobileClient.JSON_MEDIA_TYPE))
            } else {
                builder.get()
            }
            return try {
                MobileClient.noRedirectClient.newCall(builder.build()).execute().use { resp ->
                    if (resp.headers("Set-Cookie").isNotEmpty()) {
                        workingCookie = HttpClientProvider.mergeCookies(workingCookie, resp.headers("Set-Cookie"))
                    }
                    val body = resp.body?.string().orEmpty()
                    if (isMaintenanceHtml(body)) {
                        return Triple(resp.code, null, "移动网厅系统升级维护中，请稍后自动恢复")
                    }
                    if (resp.code in listOf(401, 403) || resp.code in 300..399) {
                        return Triple(resp.code, null, null)
                    }
                    val decText = decryptWxPayload(body).trim()
                    val json = runCatching { JSONObject(decText) }.getOrNull()
                    Triple(resp.code, json, null)
                }
            } catch (_: Exception) {
                Triple(0, null, null)
            }
        }

        var planName = ""
        var balanceText = "-"
        var pointsText = "-"
        var voiceMins = -1.0
        val items = mutableListOf<SubPackageItem>()
        var sawAuth = false
        var summaryUsed = -1.0
        var summaryRemain = -1.0
        var summaryTotal = -1.0

        val (planCode, planJson, planMaint) = execWx(WX_MAIN_PLAN_URL)
        if (!planMaint.isNullOrBlank()) return WxQueryOutcome(null, workingCookie, false, planMaint)
        diagnostics.appendLine("wx.plan($planCode): ${planJson?.toString()?.take(180)}")
        if (planCode in listOf(401, 403) || planCode in 300..399) sawAuth = true
        planJson?.optJSONObject("object")?.optJSONObject("resultData")?.let { rd ->
            planName = MobileClient.optTextInternal(rd, "curPlanName", "mainProdName").ifBlank { planName }
        }

        val assetCfg = MultiCarrierRepository.currentAssetPolicyConfig()
        if (assetCfg.queryBalance) {
            val (feeCode, feeJson, feeMaint) = execWx(WX_FARE_BALANCE_URL)
            if (!feeMaint.isNullOrBlank()) return WxQueryOutcome(null, workingCookie, false, feeMaint)
            diagnostics.appendLine("wx.fee($feeCode): ${feeJson?.toString()?.take(180)}")
            if (feeCode in listOf(401, 403) || feeCode in 300..399) sawAuth = true
            feeJson?.optJSONObject("data")?.optJSONObject("realFeeQryRsp")?.let { rsp ->
                val rawBal = MobileClient.optTextInternal(rsp, "curFeeTotal", "curFee").toDoubleOrNull()
                if (rawBal != null) balanceText = "${String.format(Locale.US, "%.2f", rawBal)}元"
            }
        }

        val (marginCode, marginJson, marginMaint) = execWx(
            url = WX_NEW_MARGIN_URL,
            method = "POST",
            jsonBody = "{\"operation\":\"getCustomerKeyMessage\"}",
            useUniHeaders = true
        )
        if (!marginMaint.isNullOrBlank()) return WxQueryOutcome(null, workingCookie, false, marginMaint)
        diagnostics.appendLine("wx.margin($marginCode): ${marginJson?.toString()?.take(240)}")
        if (marginCode in listOf(401, 403) || marginCode in 300..399) sawAuth = true
        marginJson?.optJSONObject("data")?.optJSONObject("resultData")?.let { rd ->
            fun scaleWxToMb(raw: Any?, unit: String): Double {
                val num = raw?.toString()?.toDoubleOrNull() ?: return -1.0
                return when (unit.trim()) {
                    "02" -> num / 1024.0
                    "03" -> num
                    else -> num * 1024.0 // wx uniApi "04" = GB
                }
            }
            val flowInfo = rd.optJSONObject("planRemainFlowInfo") ?: rd.optJSONObject("planRemianFlowInfo")
            if (flowInfo != null) {
                fun readBlock(key: String, category: BucketCategory, defaultTitle: String) {
                    val obj = flowInfo.optJSONObject(key) ?: return
                    val unit = MobileClient.optTextInternal(obj, "unit").ifBlank { "04" }
                    val sumStr = obj.opt("sumNum")?.toString()?.trim().orEmpty()
                    val remStr = obj.opt("remainNum")?.toString()?.trim().orEmpty()
                    val usedMb = scaleWxToMb(obj.opt("usedNum"), unit).coerceAtLeast(0.0)
                    val totalMb = scaleWxToMb(obj.opt("sumNum"), unit).coerceAtLeast(0.0)
                    val remainMb = scaleWxToMb(obj.opt("remainNum"), unit).coerceAtLeast(0.0)
                    val isUnlimited = sumStr.equals("N", ignoreCase = true) ||
                        remStr.equals("N", ignoreCase = true) ||
                        sumStr.contains("不限") ||
                        remStr.contains("不限") ||
                        FlowCalculator.isNumericUnlimitedTrafficSentinel(totalMb, remainMb)
                    if (isUnlimited || usedMb > 0.0 || totalMb > 0.0 || remainMb > 0.0) {
                        val effectiveCategory = if (isUnlimited && category == BucketCategory.DOMESTIC) {
                            BucketCategory.UNLIMITED
                        } else {
                            category
                        }
                        val effectiveTotal = if (isUnlimited) usedMb else if (totalMb > 0.0) totalMb else usedMb + remainMb
                        items += SubPackageItem(
                            title = defaultTitle,
                            category = effectiveCategory,
                            usedMb = MobileClient.round2Internal(usedMb),
                            remainMb = if (isUnlimited) 0.0 else MobileClient.round2Internal(remainMb),
                            totalMb = MobileClient.round2Internal(effectiveTotal),
                            isUnlimited = isUnlimited
                        )
                    }
                }
                readBlock("planRemain", BucketCategory.DOMESTIC, "国内通用流量")
                if (items.none { it.category == BucketCategory.DOMESTIC || it.category == BucketCategory.UNLIMITED }) {
                    readBlock("planRemian", BucketCategory.DOMESTIC, "国内通用流量")
                }
                readBlock("directionalFlowInfo", BucketCategory.DIRECT, "国内定向免流")
                readBlock("otherRemian", BucketCategory.PROVINCE, "省内/其他流量")
                flowInfo.optJSONObject("totalInfo")?.let { tot ->
                    val unit = MobileClient.optTextInternal(tot, "unit").ifBlank { "04" }
                    summaryUsed = scaleWxToMb(tot.opt("usedNum"), unit)
                    val rawTot = scaleWxToMb(tot.opt("sumNum"), unit)
                    val rawRem = scaleWxToMb(tot.opt("remainNum"), unit)
                    if (!FlowCalculator.isNumericUnlimitedTrafficSentinel(rawTot, rawRem)) {
                        summaryTotal = rawTot
                        summaryRemain = rawRem
                    }
                }
            }
            val voiceInfo = rd.optJSONObject("planRemainVoiceInfo") ?: rd.optJSONObject("planRemianVoiceInfo")
            val vPlan = voiceInfo?.optJSONObject("planRemain") ?: voiceInfo?.optJSONObject("planRemian")
            val vRem = vPlan?.opt("remainNum")?.toString()?.toDoubleOrNull()
            if (vRem != null && vRem in 0.0..99_998.9) {
                voiceMins = vRem
            }
        }

        if (assetCfg.queryPoints) {
            val (scoreCode, scoreJson, _) = execWx(WX_SCORE_URL)
            diagnostics.appendLine("wx.score($scoreCode): ${scoreJson?.toString()?.take(140)}")
            scoreJson?.optJSONObject("qryInfoRsp")?.let { rsp ->
                val pts = MobileClient.optTextInternal(rsp, "pointValue")
                if (pts.isNotBlank()) pointsText = MobileClient.parseShopPointsTextInternal(rsp)
            }
        }

        val parsed = MobileClient.ParsedMobileData(
            packageName = planName,
            items = items,
            summaryUsedMb = summaryUsed,
            summaryRemainMb = summaryRemain,
            summaryTotalMb = summaryTotal,
            voiceRemainMinutes = voiceMins,
            balanceText = balanceText,
            pointsText = pointsText
        )
        return WxQueryOutcome(
            parsed = if (parsed.hasData()) parsed else null,
            updatedCookie = workingCookie,
            authExpired = !parsed.hasData() && sawAuth,
            maintenanceMsg = null
        )
    }
}
