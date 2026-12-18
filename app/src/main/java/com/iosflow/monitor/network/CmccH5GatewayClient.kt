package com.iosflow.monitor.network

import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.model.QueryResult
import com.iosflow.monitor.model.SubPackageItem
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * China Mobile `wx.10086.cn/cmcc-service -> h.app.coc.10086.cn` H5-App gateway protocol client.
 */
internal object CmccH5GatewayClient {

    private const val CMCC_H5_HOST = "h.app.coc.10086.cn"
    private const val CMCC_H5_ORIGIN = "https://wx.10086.cn"
    private const val CMCC_H5_REFERER = "https://wx.10086.cn/"
    const val CMCC_H5_PATH_SEND_SMS = "/biz-orange/LH/uamrandcodeH5/sendMsgLoginH5"
    const val CMCC_H5_PATH_LOGIN_SMS = "/biz-orange/LH/uamrandcodeloginH5/loginH5"
    private const val CMCC_H5_PATH_LOCAL = "/biz-orange/DA/local/getLocal"
    private const val CMCC_H5_PATH_FLOW = "/biz-orange/BH/newPlanRemainQry/getNewPlanRemainQry"
    private const val CMCC_H5_PATH_FEE_REAL_PRIMARY = "/biz-orange/BN/realFeeQuery/getRealFee"
    private const val CMCC_H5_PATH_FEE_REAL = "/biz-orange/BN/sscrz/getRealFee"
    private const val CMCC_H5_PATH_FEE_PRIMARY = "/biz-orange/BN/payFeesQuery/getPayFeesQueryInfo"
    private const val CMCC_H5_PATH_FEE = "/biz-orange/BRN/payFeesQuery/getPayFeesQueryInfo"
    private const val CMCC_H5_PATH_POINTS_PRIMARY = "/biz-orange/BN/scoreQueryService/getScoreQuery"
    private const val CMCC_H5_PATH_POINTS = "/biz-orange/BRN/score/getScoreQuery"
    const val CMCC_H5_PATH_USER_PLAN = "/biz-orange/BN/userPlanQry/getUserPlanQry"
    private const val CMCC_H5_PATH_USER_PRIMARY = "/biz-orange/BN/userInformationService/getUserInformation"
    private const val CMCC_H5_PATH_USER = "/biz-orange/BRN/userInformationService/getUserInformation"
    private const val CMCC_H5_REQ_KEY = "foorettD7vcBawt3"
    private const val CMCC_H5_RESP_KEY = "UVic06tpXgMNiApm"
    private const val CMCC_H5_IV = "9791027341711819"
    private val CMCC_H5_FORM_MEDIA_TYPE = "application/x-www-form-urlencoded; charset=utf-8".toMediaType()
    private const val CMCC_H5_TRACE_CHARS = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
    private const val H5_GATEWAY_KEEP_ALIVE_INTERVAL_MS = 4 * 60_000L

    private data class CachedH5Meta(
        val packageName: String,
        val balanceText: String,
        val pointsText: String,
        val fetchedAt: Long
    )

    private val lastH5GatewayKeepAliveAt = ConcurrentHashMap<String, Long>()
    private val h5MetaCache = ConcurrentHashMap<String, CachedH5Meta>()

    fun invalidateAccountCache(accountId: String) {
        if (accountId.isNotBlank()) {
            lastH5GatewayKeepAliveAt.remove(accountId)
            h5MetaCache.remove(accountId)
        }
    }

    fun stripH5GatewayDeadCookies(cookie: String): String {
        if (cookie.isBlank()) return ""
        return cookie.split(';')
            .map { it.trim() }
            .filter { part ->
                val name = part.substringBefore('=').trim()
                part.contains('=') &&
                    !name.equals("JSESSIONID", ignoreCase = true) &&
                    !name.equals("telNum", ignoreCase = true)
            }
            .joinToString("; ")
    }

    fun isCmccH5GatewayAccount(account: CarrierAccount): Boolean {
        val cookie = account.cookie
        val hasH5Session = cookie.contains("JSESSIONID=", ignoreCase = false) &&
            !cookie.contains("jsessionid-cmcc", ignoreCase = true)
        val rawExtra = account.extraJson.trim()
        if (rawExtra.startsWith("{")) {
            val flag = runCatching { JSONObject(rawExtra).optBoolean("mobileH5Gateway", false) }.getOrDefault(false)
            if (flag) return hasH5Session
        }
        return hasH5Session &&
            cookie.contains("telNum=", ignoreCase = false) &&
            MobileClient.tryParseCmccAutoLoginEnvelope(account.token) == null
    }

    fun buildCmccH5EnvelopeJson(
        phone: String,
        xk: String,
        prov: String = "100",
        city: String = "0000",
        reqBody: JSONObject,
        ak: String? = null
    ): String {
        val cleanPhone = phone.trim().ifBlank { "99999999999" }
        return JSONObject().apply {
            put("cid", "0")
            put("en", "0")
            put("t", "0")
            put("sn", "0")
            put("cv", "0")
            put("st", "0")
            put("sv", "0")
            put("sp", "0")
            put("xk", xk)
            if (ak != null) {
                put("ak", ak)
            }
            put("xc", "web")
            put("imei", "")
            put("nt", "")
            put("sb", "")
            put("prov", prov.ifBlank { "100" })
            put("city", city.ifBlank { "0000" })
            put("tel", cleanPhone)
            put("reqBody", reqBody)
        }.toString()
    }

    fun encryptCmccH5Body(plainText: String): String =
        CarrierCrypto.aesCbcEncryptB64(plainText, CMCC_H5_REQ_KEY, CMCC_H5_IV)

    fun decryptCmccH5Response(rawBody: String): String? {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return null
        val cipherB64 = if (trimmed.startsWith("{")) {
            runCatching { JSONObject(trimmed).optString("body", "") }.getOrDefault("")
        } else {
            trimmed
        }
        if (cipherB64.isBlank()) return null
        return CarrierCrypto.aesCbcDecryptB64(cipherB64, CMCC_H5_RESP_KEY, CMCC_H5_IV)
    }

    fun buildCmccH5SignedHeaders(
        path: String,
        xk: String,
        jsessionId: String? = null,
        fixedTime: String? = null,
        fixedNonce: String? = null
    ): Map<String, String> {
        val rng = MobileClient.cmccAppRandom
        val now = fixedTime ?: System.currentTimeMillis().toString()
        val nonce = fixedNonce ?: buildString(8) {
            repeat(8) { append(rng.nextInt(10)) }
        }
        val traceTail = buildString(20) {
            repeat(20) { append(CMCC_H5_TRACE_CHARS[rng.nextInt(CMCC_H5_TRACE_CHARS.length)]) }
        }
        val xToken = encryptCmccH5Body("${xk}_${path}_${now}_${nonce}")
        val sidForSign = jsessionId?.trim()?.takeIf { it.isNotEmpty() } ?: "null"
        val xSign = CarrierCrypto.md5Hex("${xToken}_${now}_${nonce}_${sidForSign}")
        return mapOf(
            "User-Agent" to MobileClient.MOBILE_UA,
            "Accept" to "application/json, text/plain, */*",
            "Origin" to CMCC_H5_ORIGIN,
            "Referer" to CMCC_H5_REFERER,
            "x-time" to now,
            "x-nonce" to nonce,
            "x-token" to xToken,
            "x-sign" to xSign,
            "x-qen" to "1",
            "TRACE" to "${xk}_${path}_${now}_${traceTail}"
        )
    }

    fun executeCmccH5Request(
        path: String,
        plainEnvelope: String,
        xk: String,
        cookie: String
    ): Triple<Int, String, List<String>> {
        val sid = HttpClientProvider.extractCookieValue(cookie, "JSESSIONID")
        val encBody = encryptCmccH5Body(plainEnvelope)
        val headers = buildCmccH5SignedHeaders(path = path, xk = xk, jsessionId = sid)
        val reqBuilder = Request.Builder()
            .url("https://$CMCC_H5_HOST$path")
            .post(encBody.toRequestBody(CMCC_H5_FORM_MEDIA_TYPE))
        if (cookie.isNotBlank()) {
            reqBuilder.header("Cookie", cookie)
        }
        headers.forEach { (k, v) -> reqBuilder.header(k, v) }

        return MobileClient.cmccAppHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val decrypted = decryptCmccH5Response(raw) ?: raw
            Triple(resp.code, decrypted, resp.headers("Set-Cookie"))
        }
    }

    private fun executeCmccH5BizQuery(
        path: String,
        phone: String,
        xk: String,
        prov: String,
        city: String,
        cookie: String,
        diagnostics: StringBuilder
    ): MobileClient.CmccBizQueryResult {
        return try {
            val reqBody = JSONObject().apply {
                put("cellNum", phone)
                put("provinceCode", prov)
                put("cityCode", city)
            }
            val envelope = buildCmccH5EnvelopeJson(phone = phone, xk = xk, prov = prov, city = city, reqBody = reqBody)
            val (httpCode, plainText, setCookies) = executeCmccH5Request(path, envelope, xk, cookie)
            val mergedRespCookie = if (setCookies.isNotEmpty()) {
                HttpClientProvider.mergeCookies(cookie, setCookies)
            } else {
                ""
            }
            val shortPath = path.substringAfterLast('/')
            diagnostics.appendLine("cmcc_h5.$shortPath($httpCode): ${plainText.take(260)}")
            val out = runCatching { JSONObject(plainText) }.getOrNull()
                ?: return MobileClient.CmccBizQueryResult(ok = false, updatedCookie = mergedRespCookie, errorMessage = "响应非 JSON (HTTP $httpCode)")
            val code = out.optString("retCode", "")
            val desc = out.optString("retDesc", "")
            val expiredCodes = setOf("410000", "400001", "400006", "8051", "8052", "6001")
            val expiredHints = listOf("请重新登录", "重新登录", "未进行任何操作", "会话已失效", "请先登录", "凭据已失效", "null Cookie")
            when {
                code in expiredCodes || expiredHints.any { desc.contains(it, ignoreCase = true) } ->
                    MobileClient.CmccBizQueryResult(ok = false, sessionExpired = true, updatedCookie = mergedRespCookie, errorMessage = "$code $desc".trim())
                code == "000000" ->
                    MobileClient.CmccBizQueryResult(ok = true, rspBody = out.optJSONObject("rspBody") ?: out, updatedCookie = mergedRespCookie)
                else ->
                    MobileClient.CmccBizQueryResult(ok = false, updatedCookie = mergedRespCookie, errorMessage = "$code $desc".trim())
            }
        } catch (e: Exception) {
            diagnostics.appendLine("cmcc_h5.${path.substringAfterLast('/')}.err: ${e.message}")
            MobileClient.CmccBizQueryResult(ok = false, errorMessage = e.message ?: e.javaClass.simpleName)
        }
    }

    fun buildH5GatewayKeepAliveOutcome(
        initialCookie: String,
        latestCookie: String,
        localOk: Boolean,
        localSessionExpired: Boolean,
        flowResult: MobileClient.CmccBizQueryResult
    ): MobileClient.KeepAlivePingOutcome {
        val alive = flowResult.ok || (!flowResult.sessionExpired && localOk)
        val expired = !alive && (flowResult.sessionExpired || (!flowResult.ok && localSessionExpired))
        val note = when {
            flowResult.ok -> "微厅App网关"
            alive -> "微厅App网关(本地保活)"
            expired -> "微厅App网关过期"
            else -> "微厅App网关网络波动"
        }
        return MobileClient.KeepAlivePingOutcome(
            alive = alive,
            updatedCookie = MobileClient.diffCookie(initialCookie, latestCookie),
            ssoRenewed = latestCookie != initialCookie && latestCookie.isNotBlank(),
            channelNote = note,
            authExpired = expired
        )
    }

    fun keepAlive(account: CarrierAccount): MobileClient.KeepAlivePingOutcome {
        val extraObj = runCatching {
            val raw = account.extraJson.trim()
            if (raw.startsWith("{")) JSONObject(raw) else null
        }.getOrNull()
        val phone = account.phone.trim()
        val xk = extraObj?.optString("mobileH5Xk", "").orEmpty().trim().ifBlank { UUID.randomUUID().toString() }
        val prov = extraObj?.optString("provinceCode", "").orEmpty().trim().ifBlank { "100" }
        val city = extraObj?.optString("cityCode", "").orEmpty().trim().ifBlank { "0000" }
        if (phone.length != 11) {
            return MobileClient.KeepAlivePingOutcome(false, null, false, "微厅App网关缺少手机号")
        }
        val diagnostics = StringBuilder()
        var sessionCookie = account.cookie.trim()
        val localRes = executeCmccH5BizQuery(CMCC_H5_PATH_LOCAL, phone, xk, prov, city, sessionCookie, diagnostics)
        if (localRes.updatedCookie.isNotBlank()) sessionCookie = localRes.updatedCookie
        val flowRes = executeCmccH5BizQuery(CMCC_H5_PATH_FLOW, phone, xk, prov, city, sessionCookie, diagnostics)
        if (flowRes.updatedCookie.isNotBlank()) sessionCookie = flowRes.updatedCookie
        return buildH5GatewayKeepAliveOutcome(
            initialCookie = account.cookie,
            latestCookie = sessionCookie,
            localOk = localRes.ok,
            localSessionExpired = localRes.sessionExpired,
            flowResult = flowRes
        )
    }

    fun queryFlow(account: CarrierAccount): QueryResult {
        val diagnostics = StringBuilder()
        val extraObj = runCatching {
            val raw = account.extraJson.trim()
            if (raw.startsWith("{")) JSONObject(raw) else null
        }.getOrNull()
        val phone = account.phone.trim().ifBlank {
            MobileClient.resolvePhoneInternal(account.phone, account.cookie, account.token)
        }
        if (phone.length != 11) {
            return QueryResult.Error("微厅App网关缺少有效 11 位手机号，请在账号中填写手机号", authExpired = false)
        }
        val xk = extraObj?.optString("mobileH5Xk", "").orEmpty().trim().ifBlank { UUID.randomUUID().toString() }
        val prov = extraObj?.optString("provinceCode", "").orEmpty().trim().ifBlank { "100" }
        val city = extraObj?.optString("cityCode", "").orEmpty().trim().ifBlank { "0000" }
        var sessionCookie = account.cookie.trim()

        val nowTouch = System.currentTimeMillis()
        val lastH5Touch = if (account.id.isNotBlank()) (lastH5GatewayKeepAliveAt[account.id] ?: 0L) else 0L
        if (nowTouch - lastH5Touch >= H5_GATEWAY_KEEP_ALIVE_INTERVAL_MS) {
            val localRes = executeCmccH5BizQuery(CMCC_H5_PATH_LOCAL, phone, xk, prov, city, sessionCookie, diagnostics)
            if (localRes.updatedCookie.isNotBlank()) {
                sessionCookie = localRes.updatedCookie
            }
            if (localRes.ok && account.id.isNotBlank()) {
                lastH5GatewayKeepAliveAt[account.id] = nowTouch
            }
        }

        val flowRes = executeCmccH5BizQuery(CMCC_H5_PATH_FLOW, phone, xk, prov, city, sessionCookie, diagnostics)
        if (flowRes.updatedCookie.isNotBlank()) {
            sessionCookie = flowRes.updatedCookie
        }
        val rotatedCookie = MobileClient.diffCookie(account.cookie, sessionCookie)
        if (flowRes.sessionExpired) {
            return QueryResult.Error(
                message = "微厅App网关会话已过期（${flowRes.errorMessage}），请重新获取免滑块验证码登录",
                authExpired = true,
                rawDiagnostic = diagnostics.toString().trim(),
                updatedCookie = rotatedCookie
            )
        }
        val flowRspBody = flowRes.rspBody
        if (!flowRes.ok || flowRspBody == null) {
            return QueryResult.Error(
                message = "微厅App网关余量查询失败：${flowRes.errorMessage}",
                authExpired = false,
                rawDiagnostic = diagnostics.toString().trim(),
                updatedCookie = rotatedCookie
            )
        }

        val items = mutableListOf<SubPackageItem>()
        val nativeVoiceRemain = MobileClient.parseCmccAppPlanRemainRowsInternal(flowRspBody, items)
        var parsed = if (items.isNotEmpty()) {
            MobileClient.ParsedMobileData(
                packageName = "",
                items = items,
                summaryUsedMb = -1.0,
                summaryRemainMb = -1.0,
                summaryTotalMb = -1.0,
                voiceRemainMinutes = nativeVoiceRemain
            )
        } else {
            MobileClient.extractMobileFlowFromJsonInternal(flowRspBody, is20085Schema = true)
        }
        if (nativeVoiceRemain >= 0.0 && parsed.voiceRemainMinutes < 0.0) {
            parsed = parsed.copy(voiceRemainMinutes = nativeVoiceRemain)
        }

        val nowMeta = System.currentTimeMillis()
        val assetCfg = MultiCarrierRepository.currentAssetPolicyConfig()
        val metaTtl = MobileClient.resolveMetaCacheTtlMsInternal()
        val cachedMeta = if (account.id.isNotBlank()) {
            h5MetaCache[account.id]?.takeIf {
                nowMeta - it.fetchedAt < metaTtl &&
                    it.packageName.isNotBlank() && it.balanceText != "-"
            }
        } else null
        var pkgName = parsed.packageName
        var balText = parsed.balanceText
        var ptsText = parsed.pointsText

        if (cachedMeta != null) {
            if (pkgName.isBlank()) pkgName = cachedMeta.packageName
            if (balText == "-" && assetCfg.queryBalance) balText = cachedMeta.balanceText
            if (ptsText == "-" && assetCfg.queryPoints) ptsText = cachedMeta.pointsText
        } else {
            if (assetCfg.queryBalance) {
                runCatching {
                    for (feePath in listOf(
                        CMCC_H5_PATH_FEE_REAL_PRIMARY,
                        CMCC_H5_PATH_FEE_REAL,
                        CMCC_H5_PATH_FEE_PRIMARY,
                        CMCC_H5_PATH_FEE
                    )) {
                        val feeRes = executeCmccH5BizQuery(feePath, phone, xk, prov, city, sessionCookie, diagnostics)
                        if (feeRes.updatedCookie.isNotBlank()) sessionCookie = feeRes.updatedCookie
                        val parsedFee = feeRes.rspBody?.let { MobileClient.parseShopBalanceTextInternal(it) } ?: "-"
                        if (parsedFee != "-") {
                            balText = parsedFee
                            break
                        }
                    }
                }
            }
            if (assetCfg.queryPoints) {
                runCatching {
                    for (ptsPath in listOf(CMCC_H5_PATH_POINTS_PRIMARY, CMCC_H5_PATH_POINTS)) {
                        val ptsRes = executeCmccH5BizQuery(ptsPath, phone, xk, prov, city, sessionCookie, diagnostics)
                        if (ptsRes.updatedCookie.isNotBlank()) sessionCookie = ptsRes.updatedCookie
                        val pStr = ptsRes.rspBody?.let { MobileClient.parseShopPointsTextInternal(it) } ?: "-"
                        if (pStr != "-") {
                            ptsText = pStr
                            break
                        }
                    }
                }
            }
            runCatching {
                val userPlanRes = executeCmccH5BizQuery(CMCC_H5_PATH_USER_PLAN, phone, xk, prov, city, sessionCookie, diagnostics)
                if (userPlanRes.updatedCookie.isNotBlank()) sessionCookie = userPlanRes.updatedCookie
                userPlanRes.rspBody?.let { pObj ->
                    val detectedPlan = MobileClient.parseCmccUserPlanNameInternal(pObj)
                    if (detectedPlan.isNotBlank()) pkgName = detectedPlan
                }
                if (pkgName.isBlank()) {
                    for (userPath in listOf(CMCC_H5_PATH_USER_PRIMARY, CMCC_H5_PATH_USER)) {
                        val userRes = executeCmccH5BizQuery(userPath, phone, xk, prov, city, sessionCookie, diagnostics)
                        if (userRes.updatedCookie.isNotBlank()) sessionCookie = userRes.updatedCookie
                        val detectedPkg = userRes.rspBody?.let { MobileClient.extractUserPlanFallbackInternal(it) }.orEmpty()
                        if (detectedPkg.isNotBlank()) {
                            pkgName = detectedPkg
                            break
                        }
                    }
                }
            }
            if (pkgName.isNotBlank() && balText != "-" && account.id.isNotBlank()) {
                h5MetaCache[account.id] = CachedH5Meta(
                    packageName = pkgName,
                    balanceText = balText,
                    pointsText = ptsText,
                    fetchedAt = nowMeta
                )
            }
        }

        parsed = parsed.copy(
            packageName = pkgName,
            balanceText = balText,
            pointsText = ptsText
        )
        if (!parsed.hasData()) {
            return QueryResult.Error(
                message = "微厅App网关接口返回成功但未解析到流量明细",
                authExpired = false,
                rawDiagnostic = diagnostics.toString().trim(),
                updatedCookie = MobileClient.diffCookie(account.cookie, sessionCookie)
            )
        }
        return QueryResult.Success(
            MobileClient.buildSnapshotInternal(
                accountId = account.id,
                parsed = parsed,
                updatedCookie = MobileClient.diffCookie(account.cookie, sessionCookie),
                rawSummary = "Mobile 微厅App网关 (${parsed.items.size}项)"
            )
        )
    }
}
