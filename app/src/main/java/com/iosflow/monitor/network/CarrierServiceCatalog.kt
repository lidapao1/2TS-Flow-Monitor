package com.iosflow.monitor.network

import com.iosflow.monitor.model.Carrier
import java.net.URI
import java.util.Locale

/**
 * Curated, verified-live carrier official service hall catalog and WebView routing helpers
 * for `运营商营业厅百宝箱` and `免流福利领取中心`.
 *
 * Pure JVM methods (no `android.net.Uri` calls) so URL / UA / Cookie-seeding / deep-link
 * rules are 100% unit-tested in JUnit.
 */
object CarrierServiceCatalog {

    const val MOBILE_WEBVIEW_UA =
        "Mozilla/5.0 (Linux; Android 15; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    const val DESKTOP_CHROME_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    enum class NativeToolAction {
        NONE,
        UNICOM_ORDERED_PRODUCTS
    }

    data class ServicePortalEntry(
        val title: String,
        val subtitle: String,
        val url: String,
        val carrier: Carrier?,
        val nativeAction: NativeToolAction = NativeToolAction.NONE
    )

    val UNICOM_ENTRIES: List<ServicePortalEntry> = listOf(
        ServicePortalEntry(
            title = "已订业务 & 5G QCI 速率 (原生直查)",
            subtitle = "直查隐藏流量包、在用产品订购关系与 5G 签约速率/限速状态",
            url = "*unicom_ordered_products",
            carrier = Carrier.UNICOM,
            nativeAction = NativeToolAction.UNICOM_ORDERED_PRODUCTS
        ),
        ServicePortalEntry(
            title = "联通剩余话费与月账单明细",
            subtitle = "官方 H5 自动带态查看实时话费余额、上月结转与当月已消费",
            url = "https://imgxx.client.10010.com/shengyuhuafeiwt2024/index.html",
            carrier = Carrier.UNICOM
        ),
        ServicePortalEntry(
            title = "中国联通官方门户首页",
            subtitle = "10010.com 自适应宽屏门户，套餐办理、宽带与在线自助服务",
            url = "https://www.10010.com/",
            carrier = Carrier.UNICOM
        )
    )

    val MOBILE_ENTRIES: List<ServicePortalEntry> = listOf(
        ServicePortalEntry(
            title = "移动微厅个人中心 & 签到权益",
            subtitle = "wx.10086.cn 官方微厅，自动识别本机号码查看话费与流量活动",
            url = "https://wx.10086.cn/website/spa/main/newHome",
            carrier = Carrier.MOBILE
        ),
        ServicePortalEntry(
            title = "咪咕悦看 30GB/月 免费定向包",
            subtitle = "官方实测可领 30GB/月 专属定向免流福利活动页",
            url = "https://n.cmread.com/nap/p/mlln30G.jsp?z=1&ln=100975_1015599_3801_8_380_L1&cm=00000000&vt=3&key=1&isShare=1",
            carrier = Carrier.MOBILE
        ),
        ServicePortalEntry(
            title = "中国移动云盘免流专区",
            subtitle = "yun.139.com 官方云盘门户与定向免流权益入口",
            url = "https://yun.139.com/",
            carrier = Carrier.MOBILE
        ),
        ServicePortalEntry(
            title = "中国移动网上营业厅个人中心",
            subtitle = "shop.10086.cn 自适应宽屏门户，查询已订业务、近6个月账单与详单",
            url = "https://shop.10086.cn/i/?f=home",
            carrier = Carrier.MOBILE
        )
    )

    val TELECOM_ENTRIES: List<ServicePortalEntry> = listOf(
        ServicePortalEntry(
            title = "天翼云盘定向免流专区",
            subtitle = "m.cloud.189.cn 移动端主页与天翼云盘定向免流权益中心",
            url = "https://m.cloud.189.cn/",
            carrier = Carrier.TELECOM
        ),
        ServicePortalEntry(
            title = "中国电信网上营业厅首页",
            subtitle = "www.189.cn 自适应宽屏门户，办理流量包、话费充值与宽带自助",
            url = "https://www.189.cn/",
            carrier = Carrier.TELECOM
        )
    )

    val PUBLIC_ENTRIES: List<ServicePortalEntry> = listOf(
        ServicePortalEntry(
            title = "工信部一证通查",
            subtitle = "官方查询身份证名下全国电话卡张数与关联互联网账号",
            url = "https://getsimnum.caict.ac.cn/",
            carrier = null
        ),
        ServicePortalEntry(
            title = "工信部电信用户申诉平台",
            subtitle = "处理套餐资费争议、隐形扣费、携号转网与限速申诉",
            url = "https://yhssglxt.miit.gov.cn/",
            carrier = null
        )
    )

    private val COOKIE_ATTRIBUTE_NAMES = setOf(
        "path", "domain", "expires", "max-age", "samesite", "secure", "httponly", "priority"
    )

    // Strict allowlists of web-hall session cookie keys so multi-KB native App tokens
    // (such as CMCC App 12.5 encrypted blobs) are never injected into WebView HTTP/2
    // headers where Nginx rejects oversized/non-web headers with ERR_HTTP2_PROTOCOL_ERROR.
    private val MOBILE_WEB_SAFE_COOKIES = setOf(
        "cmccssotoken", "jsessionid-cmcc", "jsessionid", "telnum", "is_login",
        "c", "defaultloginuser_p", "uuid", "login_usernumber", "freelogin_userlogout",
        "province_code", "city_code", "a_l", "os_sso_sid"
    )

    private val UNICOM_WEB_SAFE_COOKIES = setOf(
        "ecs_token", "ecs_acc", "jut", "jwt", "u_account", "c_mobile",
        "wo_token", "jsessionid", "loginflag", "city"
    )

    private val TELECOM_WEB_SAFE_COOKIES = setOf(
        "sson", "cookie_login_user", "ecs_token", "userid", "jsessionid",
        "lvid", "nvid", "trkid", "citycode", "provcode"
    )

    internal fun isHttp2SafeCookiePair(key: String, value: String): Boolean {
        if (key.isEmpty() || value.isEmpty() || key.length > 64 || value.length > 768) return false
        val validKey = key.all { ch ->
            ch.code in 0x21..0x7E && ch !in ";,=\"\\()<>@:/[]?{}"
        }
        if (!validKey) return false
        return value.all { ch ->
            ch.code in 0x21..0x7E && ch != ';' && ch != '"' && ch != '\\'
        }
    }

    fun extractHostLower(rawUrl: String?): String {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        val parsedHost = runCatching { URI(trimmed).host }.getOrNull()
        if (!parsedHost.isNullOrBlank()) {
            return parsedHost.lowercase(Locale.ROOT)
        }
        return trimmed
            .substringAfter("://", trimmed)
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
            .substringBefore(':')
            .lowercase(Locale.ROOT)
    }

    /**
     * PC Web Hall portals (`shop.10086.cn`, `www.189.cn`, `iservice.10010.com`, `www.10010.com`,
     * `imgxx.client.10010.com`) redirect Android Mobile WebView User-Agents to retired legacy WAP
     * paths that return HTTP 404. Defaulting them to [DESKTOP_CHROME_UA] loads the live portal.
     */
    fun prefersDesktopModeByDefault(url: String?, carrier: Carrier? = null): Boolean {
        val lower = url?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val host = extractHostLower(lower)
        if (host.isEmpty()) return false
        val isTelecomDesktopHost = host == "189.cn" ||
            (host.endsWith(".189.cn") &&
                !host.startsWith("m.") &&
                !host.startsWith("wap.") &&
                !host.startsWith("h5.") &&
                !host.startsWith("touch."))
        if (host == "shop.10086.cn" ||
            isTelecomDesktopHost ||
            host == "iservice.10010.com" ||
            host == "www.10010.com" ||
            host == "uac.10010.com" ||
            host == "imgxx.client.10010.com" ||
            host == "mxx.client.10010.com"
        ) {
            return true
        }
        if (carrier == Carrier.MOBILE && lower.contains("login.10086.cn") && !lower.contains("touch.html")) {
            return true
        }
        return false
    }

    fun hasUnicomAppEcsCookie(rawCookie: String): Boolean {
        return rawCookie.contains("ecs_token=", ignoreCase = true)
    }

    // Routes Unicom imgxx.client.10010.com WT Web-Hall H5 URLs to their App-H5 equivalents
    // on img.client.10010.com when the Unicom account is logged in via App (ecs_token).
    fun resolveEffectivePortalUrl(
        url: String,
        carrier: Carrier? = null,
        rawCookie: String = ""
    ): String {
        val trimmed = url.trim()
        if (carrier == Carrier.UNICOM && hasUnicomAppEcsCookie(rawCookie)) {
            if (trimmed.contains("imgxx.client.10010.com/yuliangchaxunsfwt/", ignoreCase = true)) {
                return "https://img.client.10010.com/yuliangchaxunsf/index.html"
            }
            if (trimmed.contains("imgxx.client.10010.com/shengyuhuafeiwt2024/", ignoreCase = true)) {
                return "https://img.client.10010.com/shengyuhuafei/index.html"
            }
        }
        return trimmed
    }

    fun resolveUserAgent(
        url: String?,
        carrier: Carrier? = null,
        forceDesktop: Boolean? = null,
        rawCookie: String = ""
    ): String {
        val host = extractHostLower(url)
        if (forceDesktop == null &&
            carrier == Carrier.UNICOM &&
            hasUnicomAppEcsCookie(rawCookie) &&
            (host == "img.client.10010.com" || host == "m.client.10010.com")
        ) {
            return CarrierAuthService.unicomAndroidUa()
        }
        val useDesktop = forceDesktop ?: prefersDesktopModeByDefault(url, carrier)
        return if (useDesktop) DESKTOP_CHROME_UA else MOBILE_WEBVIEW_UA
    }

    fun detectCarrierFromUrl(url: String?): Carrier? {
        val host = extractHostLower(url)
        return when {
            host == "10010.com" || host.endsWith(".10010.com") || host.endsWith(".wo.cn") -> Carrier.UNICOM
            host == "10086.cn" || host.endsWith(".10086.cn") ||
                host.endsWith(".139.com") || host.endsWith(".migu.cn") ||
                host.endsWith(".miguvideo.com") || host.endsWith(".migufun.com") ||
                host.endsWith(".cmread.com") -> Carrier.MOBILE
            host == "189.cn" || host.endsWith(".189.cn") || host.endsWith(".tv189.com") -> Carrier.TELECOM
            else -> null
        }
    }

    /**
     * Builds `(originUrl, setCookieHeader)` commands for [android.webkit.CookieManager.setCookie].
     *
     * Uses single-scope wildcard parent-domain cookies (`Domain=.10010.com` / `.10086.cn` /
     * `.189.cn`) without duplicating host-only cookies, and filters to web-safe session keys so
     * Nginx HTTP/2 servers (`shop.10086.cn`, `www.189.cn`) never reject the request with
     * `net::ERR_HTTP2_PROTOCOL_ERROR`.
     */
    fun buildCookieSeedCommands(
        rawCookie: String,
        carrier: Carrier?,
        targetUrl: String
    ): List<Pair<String, String>> {
        if (rawCookie.isBlank()) return emptyList()
        val effectiveCarrier = carrier ?: detectCarrierFromUrl(targetUrl)
        val lowerTarget = targetUrl.trim().lowercase(Locale.ROOT)
        val isMobileH5Gateway = effectiveCarrier == Carrier.MOBILE &&
            (lowerTarget.contains("wx.10086.cn/cmcc-service/") || lowerTarget.contains("h.app.coc.10086.cn"))

        val cleanPairs = LinkedHashMap<String, String>()
        for (part in rawCookie.split(';')) {
            val trimmed = part.trim()
            val eqIdx = trimmed.indexOf('=')
            if (eqIdx <= 0) continue
            val key = trimmed.substring(0, eqIdx).trim()
            val value = trimmed.substring(eqIdx + 1).trim()
            val keyLower = key.lowercase(Locale.ROOT)
            if (keyLower in COOKIE_ATTRIBUTE_NAMES) continue
            if (!isHttp2SafeCookiePair(key, value)) continue
            if (isMobileH5Gateway && keyLower == "jsessionid-cmcc") continue
            when (effectiveCarrier) {
                Carrier.MOBILE -> if (keyLower !in MOBILE_WEB_SAFE_COOKIES) continue
                Carrier.UNICOM -> if (keyLower !in UNICOM_WEB_SAFE_COOKIES) continue
                Carrier.TELECOM -> if (keyLower !in TELECOM_WEB_SAFE_COOKIES) continue
                null -> Unit
            }
            cleanPairs[key] = value
        }
        if (cleanPairs.isEmpty()) return emptyList()

        val commands = ArrayList<Pair<String, String>>()
        when (effectiveCarrier) {
            Carrier.UNICOM -> {
                for ((k, v) in cleanPairs) {
                    if (k.equals("JSESSIONID", ignoreCase = true)) {
                        val host = extractHostLower(targetUrl).ifBlank { "iservice.10010.com" }
                        commands += "https://$host" to "$k=$v; Path=/"
                    } else {
                        commands += "https://www.10010.com" to "$k=$v; Domain=.10010.com; Path=/"
                    }
                }
            }

            Carrier.MOBILE -> {
                for ((k, v) in cleanPairs) {
                    when {
                        k.equals("jsessionid-cmcc", ignoreCase = true) -> {
                            if (!isMobileH5Gateway) {
                                commands += "https://shop.10086.cn" to "$k=$v; Path=/i/"
                            }
                        }

                        k.equals("JSESSIONID", ignoreCase = true) || k.equals("telNum", ignoreCase = true) -> {
                            if (isMobileH5Gateway) {
                                commands += "https://wx.10086.cn" to "$k=$v; Path=/"
                                commands += "https://h.app.coc.10086.cn" to "$k=$v; Path=/"
                            }
                        }

                        k.equals("a_l", ignoreCase = true) || k.equals("Os_SSo_Sid", ignoreCase = true) -> {
                            commands += "https://html5.mail.10086.cn" to "$k=$v; Domain=.mail.10086.cn; Path=/"
                        }

                        else -> {
                            commands += "https://shop.10086.cn" to "$k=$v; Domain=.10086.cn; Path=/"
                        }
                    }
                }
            }

            Carrier.TELECOM -> {
                for ((k, v) in cleanPairs) {
                    if (k.equals("JSESSIONID", ignoreCase = true)) {
                        val host = extractHostLower(targetUrl).ifBlank { "www.189.cn" }
                        commands += "https://$host" to "$k=$v; Path=/"
                    } else {
                        commands += "https://www.189.cn" to "$k=$v; Domain=.189.cn; Path=/"
                    }
                }
            }

            null -> {
                val host = extractHostLower(targetUrl)
                if (host.isNotEmpty()) {
                    val origin = "https://$host"
                    for ((k, v) in cleanPairs) {
                        commands += origin to "$k=$v; Path=/"
                    }
                }
            }
        }
        return commands
    }

    /**
     * Generates cookie-expiry headers (`Max-Age=0`) to purge bloated or non-web App cookies
     * previously persisted in WebView's SQLite CookieStore for [targetUrl], preventing
     * `shop.10086.cn` HTTP/2 header-size resets while keeping valid `a_l` mail cookies intact.
     */
    fun buildStaleCookiePurgeCommands(
        existingCookieHeader: String?,
        carrier: Carrier?,
        targetUrl: String,
        aggressiveReset: Boolean = false
    ): List<Pair<String, String>> {
        if (existingCookieHeader.isNullOrBlank()) return emptyList()
        val effectiveCarrier = carrier ?: detectCarrierFromUrl(targetUrl)
        val host = extractHostLower(targetUrl).ifEmpty { return emptyList() }
        val origin = "https://$host"
        val parentDomain = when (effectiveCarrier) {
            Carrier.MOBILE -> ".10086.cn"
            Carrier.UNICOM -> ".10010.com"
            Carrier.TELECOM -> ".189.cn"
            null -> null
        }
        val allowSet = when (effectiveCarrier) {
            Carrier.MOBILE -> MOBILE_WEB_SAFE_COOKIES
            Carrier.UNICOM -> UNICOM_WEB_SAFE_COOKIES
            Carrier.TELECOM -> TELECOM_WEB_SAFE_COOKIES
            null -> null
        }

        val seenKeys = LinkedHashMap<String, Int>()
        val rawValues = LinkedHashMap<String, String>()
        for (part in existingCookieHeader.split(';')) {
            val trimmed = part.trim()
            val eqIdx = trimmed.indexOf('=')
            if (eqIdx <= 0) continue
            val key = trimmed.substring(0, eqIdx).trim()
            val value = trimmed.substring(eqIdx + 1).trim()
            if (key.isEmpty()) continue
            seenKeys[key] = (seenKeys[key] ?: 0) + 1
            rawValues[key] = value
        }

        val purge = ArrayList<Pair<String, String>>()
        for ((key, count) in seenKeys) {
            val keyLower = key.lowercase(Locale.ROOT)
            if (keyLower == "a_l") continue
            val value = rawValues[key].orEmpty()
            val shouldPurge = aggressiveReset ||
                count > 1 ||
                !isHttp2SafeCookiePair(key, value) ||
                (allowSet != null && keyLower !in allowSet)
            if (shouldPurge) {
                purge += origin to "$key=; Path=/; Max-Age=0"
                purge += origin to "$key=; Path=/i/; Max-Age=0"
                if (parentDomain != null) {
                    purge += origin to "$key=; Domain=$parentDomain; Path=/; Max-Age=0"
                }
            }
        }
        return purge
    }

    fun isHttpOrAboutUrl(rawUrl: String?): Boolean {
        val lower = rawUrl?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return lower.startsWith("https://") ||
            lower.startsWith("http://") ||
            lower.startsWith("about:")
    }

    fun isSafeSystemIntentScheme(rawUrl: String?): Boolean {
        val lower = rawUrl?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return lower.startsWith("tel:") ||
            lower.startsWith("sms:") ||
            lower.startsWith("mailto:")
    }

    fun officialFallbackHomeFor(carrier: Carrier?, failedUrl: String?): Pair<String, String> {
        val resolved = carrier ?: detectCarrierFromUrl(failedUrl)
        return when (resolved) {
            Carrier.UNICOM -> "打开中国联通网厅首页" to "https://www.10010.com/"
            Carrier.MOBILE -> "打开中国移动网厅首页" to "https://shop.10086.cn/i/?f=home"
            Carrier.TELECOM -> "打开中国电信网厅首页" to "https://www.189.cn/"
            null -> "打开工信部一证通查" to "https://getsimnum.caict.ac.cn/"
        }
    }
}
