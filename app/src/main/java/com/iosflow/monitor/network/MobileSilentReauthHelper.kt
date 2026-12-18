package com.iosflow.monitor.network

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.iosflow.monitor.model.CarrierAccount
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Invisible background WebView helper for China Mobile (中国移动) non-root silent renewal
 * over physical cellular data (`TRANSPORT_CELLULAR` + `NET_CAPABILITY_NOT_VPN`).
 *
 * Stages:
 *  1. `STAGE1_SSO`: Replays persistent WebView `login.10086.cn/SSOCheck.action` state.
 *  2. `STAGE2_TOUCH_FREE_AUTH`: Over cellular `cmnet`, runs official `touch.10086.cn`
 *     `autoLogin.html` -> `getFreeAuthArtifact` free-auth redirect.
 *  3. `STAGE3_MAIL139_AUTOLOGIN`: When a 30-day `a_l` auto-login cookie (issued during
 *     one-tap cellular login) is present, replays `html5.mail.10086.cn` official `autoLogin()`.
 *  4. `STAGE4_SSO_FINALIZE`: Mints fresh `shop.10086.cn` `jsessionid-cmcc` and verifies phone match.
 */
object MobileSilentReauthHelper {

    data class SilentRenewResult(
        val ok: Boolean,
        val cookie: String = "",
        val capturedBundleJson: String = "",
        val diagnostic: String = "",
        val viaCellularGateway: Boolean = false,
        val detectedPhone: String = ""
    )

    private enum class RenewStage {
        STAGE1_SSO,
        STAGE2_TOUCH_FREE_AUTH,
        STAGE3_MAIL139_AUTOLOGIN,
        STAGE4_SSO_FINALIZE
    }

    internal const val LOGIN_SSO_URL =
        "https://login.10086.cn/SSOCheck.action?channelID=12003&backUrl=https%3A%2F%2Fshop.10086.cn%2Fi%2F%3Ff%3Dpackremainqry"
    private const val TOUCH_AUTO_LOGIN_URL =
        "http://touch.10086.cn/i/autoejshop/18n26i12/autoLogin.html?backUrl=https%3A%2F%2Ftouch.10086.cn%2Fi%2Fmobile%2Fservice.html"
    internal const val MAIL139_ONE_TAP_SSO_URL =
        "https://html5.mail.10086.cn/?loginsuccessurl=https%3A%2F%2Flogin.10086.cn%2FSSOCheck.action%3FchannelID%3D12003%26backUrl%3Dhttps%253A%252F%252Fshop.10086.cn%252Fi%252F%253Ff%253Dpackremainqry"

    private const val DESKTOP_CHROME_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
    private const val MOBILE_WEBVIEW_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    private const val FAIL_COOLDOWN_MS = 3 * 60_000L
    private const val RENEW_TIMEOUT_MS = 22_000L

    private val COOKIE_DOMAINS = listOf(
        "https://shop.10086.cn",
        "https://shop.10086.cn/i/",
        "https://touch.10086.cn",
        "https://login.10086.cn",
        "https://html5.mail.10086.cn",
        "https://mail.10086.cn",
        "https://wx.10086.cn",
        "https://wx.10086.cn/website/",
        "https://10086.cn"
    )

    private val MOBILE_RET_SUCCESS_REGEX = Regex("\"retCode\"\\s*:\\s*\"000000\"")
    private val PHONE_DIGIT_REGEX = Regex("(?<!\\d)(1[3-9]\\d{9})(?!\\d)")

    internal fun buildCellularNavigatorOverrideJs(forceCellularNavigator: Boolean): String {
        if (!forceCellularNavigator) return ""
        return """
            (function() {
              try {
                var fakeConn = {
                  type: 'cellular',
                  effectiveType: '4g',
                  downlink: 10,
                  rtt: 50,
                  saveData: false,
                  addEventListener: function() {},
                  removeEventListener: function() {}
                };
                Object.defineProperty(navigator, 'connection', {
                  get: function() { return fakeConn; },
                  configurable: true
                });
              } catch (e) {}
            })();
        """.trimIndent()
    }

    private fun buildSilentObserverJs(forceCellularNavigator: Boolean): String = """
        ${buildCellularNavigatorOverrideJs(forceCellularNavigator)}
        (function() {
          if (window.__iosFlowSilentInstalled) return;
          window.__iosFlowSilentInstalled = true;
          function report(url, text) {
            try {
              if (!text || (text.charAt(0) !== '{' && text.charAt(0) !== '[')) return;
              var u = (url || '').toLowerCase();
              if (u.indexOf('planbal') !== -1 || u.indexOf('planrem') !== -1 ||
                  u.indexOf('busi/plan') !== -1 || u.indexOf('fee/real') !== -1 ||
                  u.indexOf('point/sum') !== -1 || u.indexOf('loginfo') !== -1) {
                if (window.IosFlowSilentBridge) {
                  window.IosFlowSilentBridge.onFlowJson(url || '', text);
                }
              }
            } catch (e) {}
          }
          try {
            var origFetch = window.fetch;
            if (typeof origFetch === 'function') {
              window.fetch = function() {
                var reqUrl = '';
                try {
                  var first = arguments[0];
                  reqUrl = typeof first === 'string' ? first : (first && first.url ? first.url : '');
                } catch (e) {}
                return origFetch.apply(this, arguments).then(function(resp) {
                  try {
                    resp.clone().text().then(function(txt) {
                      report(resp.url || reqUrl, txt);
                    }).catch(function() {});
                  } catch (e) {}
                  return resp;
                });
              };
            }
          } catch (e) {}
          try {
            var origOpen = XMLHttpRequest.prototype.open;
            var origSend = XMLHttpRequest.prototype.send;
            XMLHttpRequest.prototype.open = function(method, url) {
              this.__iosFlowUrl = url ? String(url) : '';
              return origOpen.apply(this, arguments);
            };
            XMLHttpRequest.prototype.send = function() {
              var xhr = this;
              try {
                xhr.addEventListener('load', function() {
                  try {
                    if (!xhr.responseType || xhr.responseType === '' || xhr.responseType === 'text') {
                      report(xhr.responseURL || xhr.__iosFlowUrl || '', xhr.responseText || '');
                    } else if (xhr.responseType === 'json' && xhr.response) {
                      report(xhr.responseURL || xhr.__iosFlowUrl || '', JSON.stringify(xhr.response));
                    }
                  } catch (e) {}
                });
              } catch (e) {}
              return origSend.apply(this, arguments);
            };
          } catch (e) {}
        })();
    """.trimIndent()

    @Volatile
    private var appContext: Context? = null
    private val renewMutex = Mutex()
    private val lastHardFailByAccount = ConcurrentHashMap<String, Pair<Int, Long>>()

    fun init(context: Context) {
        val appCtx = context.applicationContext
        appContext = appCtx
        CellularNetworkHelper.registerNetworkRecoveryObserver(appCtx) {
            clearAllCooldowns()
        }
    }

    fun clearAllCooldowns() {
        lastHardFailByAccount.clear()
    }

    private fun recordHardFail(account: CarrierAccount) {
        lastHardFailByAccount[account.id] = account.cookie.hashCode() to System.currentTimeMillis()
    }

    internal fun clearHardFail(accountId: String) {
        if (accountId.isNotBlank()) {
            lastHardFailByAccount.remove(accountId)
        }
    }

    internal fun isAuthenticatedMobilePayload(bucketKey: String, jsonText: String): Boolean {
        if (!MOBILE_RET_SUCCESS_REGEX.containsMatchIn(jsonText)) return false
        return bucketKey == "planbal" || bucketKey == "loginfo"
    }

    internal fun extractAuthenticatedPhoneFromPayload(url: String, jsonText: String): String? {
        PHONE_DIGIT_REGEX.find(url)?.groupValues?.getOrNull(1)?.let { return it }
        val obj = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
        val loginVal = obj.optJSONObject("data")?.optString("loginValue", "").orEmpty()
        PHONE_DIGIT_REGEX.find(loginVal)?.groupValues?.getOrNull(1)?.let { return it }
        return null
    }

    internal fun isSimPhoneCompatible(expectedPhone: String, authenticatedPhone: String?): Boolean {
        val cleanExpected = expectedPhone.trim()
        val cleanAuth = authenticatedPhone?.trim().orEmpty()
        if (!PHONE_DIGIT_REGEX.matches(cleanExpected) || !PHONE_DIGIT_REGEX.matches(cleanAuth)) {
            return true
        }
        return cleanExpected == cleanAuth
    }

    private fun sanitizeUrlForLog(rawUrl: String?): String {
        if (rawUrl.isNullOrBlank()) return ""
        return runCatching {
            val uri = Uri.parse(rawUrl)
            RedactedLogFormatter.redact("${uri.host.orEmpty()}${uri.path.orEmpty()}")
        }.getOrDefault("")
    }

    internal fun mergeRenewedCookies(
        existingCookie: String,
        domainCookies: List<String?>,
        invalidatedSsoTokens: Set<String> = emptySet()
    ): Pair<String, Boolean> {
        val oldJsid = HttpClientProvider.extractCookieValue(existingCookie, "jsessionid-cmcc")
        val kvMap = LinkedHashMap<String, String>()
        fun parseInto(raw: String?, skipStaleJsid: Boolean) {
            if (raw.isNullOrBlank()) return
            raw.split(";").forEach { part ->
                val trimmed = part.trim()
                val eqIdx = trimmed.indexOf('=')
                if (eqIdx > 0) {
                    val k = trimmed.substring(0, eqIdx).trim()
                    val v = trimmed.substring(eqIdx + 1).trim()
                    if (k.isNotEmpty() && v.isNotEmpty()) {
                        if (skipStaleJsid && k.equals("jsessionid-cmcc", ignoreCase = true)) {
                            return@forEach
                        }
                        if (k.equals("cmccssotoken", ignoreCase = true) && v in invalidatedSsoTokens) {
                            return@forEach
                        }
                        val existingKey = kvMap.keys.firstOrNull { it.equals(k, ignoreCase = true) }
                        if (existingKey != null) kvMap.remove(existingKey)
                        kvMap[k] = v
                    }
                }
            }
        }
        parseInto(existingCookie, skipStaleJsid = true)
        var freshJsid: String? = null
        for (dc in domainCookies) {
            parseInto(dc, skipStaleJsid = false)
            if (!dc.isNullOrBlank()) {
                HttpClientProvider.extractCookieValue(dc, "jsessionid-cmcc")?.let {
                    freshJsid = it
                }
            }
        }
        val hasFreshJsid = !freshJsid.isNullOrBlank() && freshJsid != oldJsid
        return kvMap.entries.joinToString("; ") { "${it.key}=${it.value}" } to hasFreshJsid
    }

    private fun collectRenewedCookieState(
        existingCookie: String,
        invalidatedSsoTokens: Set<String> = emptySet()
    ): Pair<String, Boolean> {
        return runCatching {
            val cm = CookieManager.getInstance()
            val domainCookies = COOKIE_DOMAINS.map { domain -> cm.getCookie(domain) }
            mergeRenewedCookies(existingCookie, domainCookies, invalidatedSsoTokens)
        }.getOrDefault(existingCookie to false)
    }

    fun collectCookieManagerSnapshot(existingCookie: String = ""): String =
        collectRenewedCookieState(existingCookie).first

    suspend fun silentRenew(account: CarrierAccount): SilentRenewResult = renewMutex.withLock {
        val ctx = appContext ?: return SilentRenewResult(
            ok = false,
            diagnostic = "MobileSilentReauthHelper not initialized"
        )
        val now = System.currentTimeMillis()
        val cookieHash = account.cookie.hashCode()
        val prevFail = lastHardFailByAccount[account.id]
        if (prevFail != null && prevFail.first == cookieHash && (now - prevFail.second) < FAIL_COOLDOWN_MS) {
            return SilentRenewResult(
                ok = false,
                diagnostic = "cooldown active (${(FAIL_COOLDOWN_MS - (now - prevFail.second)) / 1000}s)"
            )
        }

        return CellularNetworkHelper.withCellularBinding(ctx) { cellState ->
            runSilentRenewWithCellState(ctx, account, cellState)
        }
    }

    private suspend fun runSilentRenewWithCellState(
        ctx: Context,
        account: CarrierAccount,
        cellState: CellularNetworkHelper.CellularBindingState
    ): SilentRenewResult {
        val deferred = CompletableDeferred<SilentRenewResult>()
        val mainHandler = Handler(Looper.getMainLooper())
        var webView: WebView? = null
        val capturedPayloads = LinkedHashMap<String, String>()
        val stageBreadcrumbs = ArrayList<String>(10)
        val pendingRunnables = mutableListOf<Runnable>()

        var currentStage = RenewStage.STAGE1_SSO
        var usedCellularGatewayStage = false
        var hasVerifiedServerAuth = false
        var detectedAuthPhone: String? = null
        val invalidatedSsoTokens = HashSet<String>()

        fun addBreadcrumb(msg: String) {
            if (stageBreadcrumbs.size < 14) {
                stageBreadcrumbs += RedactedLogFormatter.redact(msg)
            }
        }

        fun postDelayedCancellable(delayMs: Long, block: () -> Unit) {
            val r = Runnable {
                if (!deferred.isCompleted) block()
            }
            pendingRunnables += r
            mainHandler.postDelayed(r, delayMs)
        }

        fun clearPendingRunnables() {
            for (r in pendingRunnables) {
                mainHandler.removeCallbacks(r)
            }
            pendingRunnables.clear()
        }

        fun extractCurrentLoginSsoToken(): String {
            val ck = runCatching { CookieManager.getInstance().getCookie("https://login.10086.cn") }.getOrNull().orEmpty()
            return HttpClientProvider.extractCookieValue(ck, "cmccssotoken").orEmpty()
        }

        fun hasFreshNonInvalidatedSsoToken(): Boolean {
            val tok = extractCurrentLoginSsoToken()
            return tok.isNotBlank() && tok !in invalidatedSsoTokens
        }

        fun hasMail139AutoLoginCookie(): Boolean {
            if (account.cookie.contains("a_l=", ignoreCase = false)) return true
            val mailCk = runCatching { CookieManager.getInstance().getCookie("https://html5.mail.10086.cn") }.getOrNull().orEmpty()
            return mailCk.contains("a_l=", ignoreCase = false)
        }

        fun purgeDeadSsoCookies() {
            runCatching {
                val cm = CookieManager.getInstance()
                val deadTok = extractCurrentLoginSsoToken()
                if (deadTok.isNotBlank()) invalidatedSsoTokens += deadTok
                HttpClientProvider.extractCookieValue(account.cookie, "cmccssotoken")
                    ?.takeIf { it.isNotBlank() }
                    ?.let { invalidatedSsoTokens += it }
                val deadKeys = listOf("cmccssotoken", "jsessionid-cmcc", "is_login", "login", "c", "d.sid")
                val hosts = listOf(
                    "https://10086.cn",
                    "https://login.10086.cn",
                    "https://shop.10086.cn",
                    "https://touch.10086.cn",
                    "http://touch.10086.cn",
                    "https://wx.10086.cn"
                )
                for (h in hosts) {
                    for (k in deadKeys) {
                        cm.setCookie(h, "$k=; Domain=.10086.cn; Path=/; Max-Age=0")
                        cm.setCookie(h, "$k=; Path=/; Max-Age=0")
                    }
                }
                cm.flush()
            }
        }

        fun buildBundleJson(): String {
            val flowPayloads = capturedPayloads.filterKeys { it != "loginfo" }
            return if (flowPayloads.size > 1) {
                JSONObject().apply {
                    put("__bundle__", true)
                    for ((k, v) in flowPayloads) put(k, v)
                }.toString()
            } else {
                flowPayloads["planbal"].orEmpty()
            }
        }

        fun completeFailure(reason: String) {
            if (deferred.isCompleted) return
            addBreadcrumb("fail:$reason")
            recordHardFail(account)
            deferred.complete(
                SilentRenewResult(
                    ok = false,
                    diagnostic = "$reason (${stageBreadcrumbs.joinToString(" -> ")})",
                    viaCellularGateway = usedCellularGatewayStage
                )
            )
        }

        fun tryCompleteVerified(reason: String, allowFreshShopJsidWithoutXhr: Boolean): Boolean {
            if (deferred.isCompleted) return true
            if (!isSimPhoneCompatible(account.phone, detectedAuthPhone)) {
                completeFailure("sim_phone_mismatch")
                return true
            }
            runCatching { CookieManager.getInstance().flush() }
            val (merged, hasFreshJsid) = collectRenewedCookieState(account.cookie, invalidatedSsoTokens)
            val bundle = buildBundleJson()
            val mergedSso = HttpClientProvider.extractCookieValue(merged, "cmccssotoken").orEmpty()
            val hasValidSsoToken = mergedSso.isNotBlank() && mergedSso !in invalidatedSsoTokens
            val ready = hasVerifiedServerAuth ||
                bundle.isNotBlank() ||
                (allowFreshShopJsidWithoutXhr && hasFreshJsid && hasValidSsoToken)
            if (ready) {
                clearHardFail(account.id)
                deferred.complete(
                    SilentRenewResult(
                        ok = true,
                        cookie = merged,
                        capturedBundleJson = bundle,
                        diagnostic = "$reason, cell=${cellState.bound}, freshJsid=$hasFreshJsid, verified=$hasVerifiedServerAuth",
                        viaCellularGateway = usedCellularGatewayStage,
                        detectedPhone = detectedAuthPhone.orEmpty()
                    )
                )
            }
            return ready
        }

        fun enterStage4SsoFinalize(wv: WebView, trigger: String) {
            if (deferred.isCompleted || currentStage == RenewStage.STAGE4_SSO_FINALIZE) return
            clearPendingRunnables()
            currentStage = RenewStage.STAGE4_SSO_FINALIZE
            addBreadcrumb("stage4:$trigger")
            wv.settings.userAgentString = DESKTOP_CHROME_UA
            wv.loadUrl(LOGIN_SSO_URL)
            postDelayedCancellable(5_500L) {
                if (currentStage == RenewStage.STAGE4_SSO_FINALIZE && !deferred.isCompleted) {
                    if (!tryCompleteVerified("stage4_watchdog", allowFreshShopJsidWithoutXhr = false)) {
                        completeFailure("stage4_sso_unauthenticated")
                    }
                }
            }
        }

        fun enterStage3Mail139AutoLogin(wv: WebView, trigger: String) {
            if (deferred.isCompleted) return
            if (!hasMail139AutoLoginCookie()) {
                completeFailure("sso_and_touch_expired ($trigger)")
                return
            }
            clearPendingRunnables()
            currentStage = RenewStage.STAGE3_MAIL139_AUTOLOGIN
            usedCellularGatewayStage = usedCellularGatewayStage || cellState.bound
            addBreadcrumb("stage3:$trigger")
            wv.settings.userAgentString = MOBILE_WEBVIEW_UA
            wv.loadUrl(MAIL139_ONE_TAP_SSO_URL)
            postDelayedCancellable(6_000L) {
                if (currentStage == RenewStage.STAGE3_MAIL139_AUTOLOGIN && !deferred.isCompleted) {
                    if (hasFreshNonInvalidatedSsoToken()) {
                        enterStage4SsoFinalize(wv, "mail139_sso_ready")
                    } else if (!tryCompleteVerified("stage3_watchdog", allowFreshShopJsidWithoutXhr = false)) {
                        completeFailure("mail139_autologin_expired")
                    }
                }
            }
        }

        fun enterStage2TouchFreeAuth(wv: WebView, trigger: String) {
            if (deferred.isCompleted) return
            purgeDeadSsoCookies()
            if (!cellState.bound) {
                enterStage3Mail139AutoLogin(wv, "no_cellular_$trigger")
                return
            }
            clearPendingRunnables()
            currentStage = RenewStage.STAGE2_TOUCH_FREE_AUTH
            usedCellularGatewayStage = true
            addBreadcrumb("stage2:$trigger")
            val cm = CookieManager.getInstance()
            listOf("authFailFlag", "authFail", "authCount", "ssoFailFlag", "is_login", "login").forEach { k ->
                cm.setCookie("http://touch.10086.cn", "$k=; Domain=.touch.10086.cn; Path=/; Max-Age=0")
                cm.setCookie("https://touch.10086.cn", "$k=; Domain=.touch.10086.cn; Path=/; Max-Age=0")
                cm.setCookie("https://touch.10086.cn", "$k=; Domain=.10086.cn; Path=/; Max-Age=0")
            }
            cm.flush()
            wv.settings.userAgentString = MOBILE_WEBVIEW_UA
            wv.loadUrl(TOUCH_AUTO_LOGIN_URL)
            postDelayedCancellable(5_000L) {
                if (currentStage == RenewStage.STAGE2_TOUCH_FREE_AUTH && !deferred.isCompleted) {
                    val touchCookie = CookieManager.getInstance().getCookie("https://touch.10086.cn").orEmpty()
                    val touchAuthOk = touchCookie.contains("is_login=true", ignoreCase = true) &&
                        !touchCookie.contains("authFail=authFail", ignoreCase = true)
                    if (hasFreshNonInvalidatedSsoToken() || touchAuthOk) {
                        enterStage4SsoFinalize(wv, "stage2_sso_ready")
                    } else if (!tryCompleteVerified("stage2_watchdog", allowFreshShopJsidWithoutXhr = false)) {
                        enterStage3Mail139AutoLogin(wv, "stage2_timeout")
                    }
                }
            }
        }

        val observerJs = buildSilentObserverJs(forceCellularNavigator = cellState.bound)

        val bridge = object {
            @JavascriptInterface
            fun onFlowJson(url: String, jsonText: String) {
                val trimmed = jsonText.trim()
                if (trimmed.isEmpty() || trimmed.length > 512_000) return
                mainHandler.post {
                    if (deferred.isCompleted) return@post
                    val bucketKey = when {
                        url.contains("loginfo", ignoreCase = true) -> "loginfo"
                        url.contains("busi/plan", ignoreCase = true) -> "busiplan"
                        url.contains("fee/real", ignoreCase = true) -> "feereal"
                        url.contains("point/sum", ignoreCase = true) -> "pointsum"
                        url.contains("planbal", ignoreCase = true) ||
                            url.contains("planrem", ignoreCase = true) ||
                            url.contains("planRemain", ignoreCase = true) -> "planbal"
                        else -> "other"
                    }
                    capturedPayloads[bucketKey] = trimmed
                    if (isAuthenticatedMobilePayload(bucketKey, trimmed)) {
                        extractAuthenticatedPhoneFromPayload(url, trimmed)?.let { phone ->
                            detectedAuthPhone = phone
                        }
                        if (!isSimPhoneCompatible(account.phone, detectedAuthPhone)) {
                            val wv = webView
                            if (currentStage == RenewStage.STAGE1_SSO && wv != null) {
                                detectedAuthPhone = ""
                                capturedPayloads.clear()
                                enterStage2TouchFreeAuth(wv, "stage1_foreign_sim_purged")
                            } else {
                                completeFailure("sim_phone_mismatch")
                            }
                            return@post
                        }
                        hasVerifiedServerAuth = true
                        if (bucketKey == "planbal") {
                            postDelayedCancellable(500L) {
                                tryCompleteVerified("xhr_planbal_000000", allowFreshShopJsidWithoutXhr = true)
                            }
                        } else if (bucketKey == "loginfo") {
                            val wv = webView
                            val curUrl = wv?.url.orEmpty()
                            if (curUrl.contains("touch.10086.cn", ignoreCase = true) && wv != null) {
                                enterStage4SsoFinalize(wv, "touch_loginfo_000000")
                            } else {
                                postDelayedCancellable(1_400L) {
                                    tryCompleteVerified("xhr_loginfo_000000", allowFreshShopJsidWithoutXhr = true)
                                }
                            }
                        }
                    }
                }
            }
        }

        try {
            withContext(Dispatchers.Main) {
                val cm = CookieManager.getInstance()
                cm.setAcceptCookie(true)
                forceSeedCookies(cm, account.cookie)

                val existingLoginCookies = cm.getCookie("https://login.10086.cn").orEmpty()
                val hasSsoCandidate = account.cookie.contains("cmccssotoken=", ignoreCase = true) ||
                    existingLoginCookies.contains("cmccssotoken=", ignoreCase = true)

                @SuppressLint("SetJavaScriptEnabled")
                val wv = WebView(ctx).apply {
                    cm.setAcceptThirdPartyCookies(this, true)
                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        @Suppress("DEPRECATION")
                        databaseEnabled = true
                        javaScriptCanOpenWindowsAutomatically = true
                        mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                        userAgentString = if (hasSsoCandidate || !cellState.bound) {
                            DESKTOP_CHROME_UA
                        } else {
                            MOBILE_WEBVIEW_UA
                        }
                    }
                    addJavascriptInterface(bridge, "IosFlowSilentBridge")
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): Boolean {
                            val next = request?.url?.toString().orEmpty()
                            return !(next.startsWith("http://") || next.startsWith("https://"))
                        }

                        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                            view?.evaluateJavascript(observerJs, null)
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            val v = view ?: return
                            v.evaluateJavascript(observerJs, null)
                            val pageUrl = url.orEmpty()

                            if (pageUrl.contains("shop.10086.cn/i/", ignoreCase = true) &&
                                !pageUrl.contains("login.10086.cn", ignoreCase = true)
                            ) {
                                postDelayedCancellable(1_400L) {
                                    tryCompleteVerified("landed_shop_1.4s", allowFreshShopJsidWithoutXhr = false)
                                }
                                postDelayedCancellable(3_200L) {
                                    tryCompleteVerified("landed_shop_3.2s", allowFreshShopJsidWithoutXhr = true)
                                }
                                return
                            }

                            when (currentStage) {
                                RenewStage.STAGE1_SSO -> {
                                    if (pageUrl.contains("login.10086.cn", ignoreCase = true)) {
                                        postDelayedCancellable(2_200L) {
                                            if (currentStage == RenewStage.STAGE1_SSO &&
                                                v.url.orEmpty().contains("login.10086.cn", ignoreCase = true)
                                            ) {
                                                enterStage2TouchFreeAuth(v, "sso_expired")
                                            }
                                        }
                                    }
                                }

                                RenewStage.STAGE2_TOUCH_FREE_AUTH -> {
                                    if (pageUrl.contains("login.10086.cn/html/login", ignoreCase = true)) {
                                        enterStage3Mail139AutoLogin(v, "touch_to_login")
                                    } else if (pageUrl.contains("touch.10086.cn/i/mobile/", ignoreCase = true)) {
                                        postDelayedCancellable(1_200L) {
                                            if (currentStage != RenewStage.STAGE2_TOUCH_FREE_AUTH || deferred.isCompleted) {
                                                return@postDelayedCancellable
                                            }
                                            val touchCk = CookieManager.getInstance().getCookie("https://touch.10086.cn").orEmpty()
                                            val touchFailed = touchCk.contains("authFail=authFail", ignoreCase = true)
                                            if (hasVerifiedServerAuth ||
                                                (!touchFailed && touchCk.contains("is_login=true", ignoreCase = true)) ||
                                                hasFreshNonInvalidatedSsoToken()
                                            ) {
                                                enterStage4SsoFinalize(v, "touch_authenticated")
                                            } else {
                                                enterStage3Mail139AutoLogin(v, "touch_not_logged_in")
                                            }
                                        }
                                    }
                                }

                                RenewStage.STAGE3_MAIL139_AUTOLOGIN -> {
                                    if (pageUrl.contains("mailList.html", ignoreCase = true) ||
                                        pageUrl.contains("/m/main", ignoreCase = true)
                                    ) {
                                        enterStage4SsoFinalize(v, "mail139_autologin_ok")
                                    }
                                }

                                RenewStage.STAGE4_SSO_FINALIZE -> {
                                    if (pageUrl.contains("login.10086.cn", ignoreCase = true)) {
                                        postDelayedCancellable(2_200L) {
                                            if (currentStage == RenewStage.STAGE4_SSO_FINALIZE &&
                                                !deferred.isCompleted &&
                                                v.url.orEmpty().contains("login.10086.cn", ignoreCase = true)
                                            ) {
                                                if (!tryCompleteVerified("stage4_fallback", allowFreshShopJsidWithoutXhr = false)) {
                                                    completeFailure("stage4_stayed_on_login")
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                webView = wv
                addBreadcrumb("cell:${cellState.bound}")
                if (hasSsoCandidate || !cellState.bound) {
                    currentStage = RenewStage.STAGE1_SSO
                    wv.loadUrl(LOGIN_SSO_URL)
                    postDelayedCancellable(4_800L) {
                        if (currentStage == RenewStage.STAGE1_SSO && !deferred.isCompleted) {
                            if (!tryCompleteVerified("stage1_watchdog", allowFreshShopJsidWithoutXhr = false)) {
                                enterStage2TouchFreeAuth(wv, "stage1_timeout")
                            }
                        }
                    }
                } else {
                    enterStage2TouchFreeAuth(wv, "direct_cellular")
                }
            }

            val result = withTimeoutOrNull(RENEW_TIMEOUT_MS) { deferred.await() }
            if (result != null) return result

            return withContext(Dispatchers.Main) {
                if (tryCompleteVerified("global_timeout_check", allowFreshShopJsidWithoutXhr = false)) {
                    deferred.await()
                } else {
                    recordHardFail(account)
                    val curUrl = sanitizeUrlForLog(webView?.url)
                    SilentRenewResult(
                        ok = false,
                        diagnostic = "timeout url=$curUrl (${stageBreadcrumbs.joinToString(" -> ")})",
                        viaCellularGateway = usedCellularGatewayStage
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return SilentRenewResult(
                ok = false,
                diagnostic = "exception: ${e.message ?: e.javaClass.simpleName}",
                viaCellularGateway = usedCellularGatewayStage
            )
        } finally {
            withContext(NonCancellable + Dispatchers.Main) {
                clearPendingRunnables()
                webView?.apply {
                    (parent as? android.view.ViewGroup)?.removeView(this)
                    stopLoading()
                    loadUrl("about:blank")
                    webChromeClient = null
                    removeJavascriptInterface("IosFlowSilentBridge")
                    clearHistory()
                    destroy()
                }
                webView = null
            }
        }
    }

    fun syncCookiesToWebView(rawCookie: String) {
        if (appContext == null || rawCookie.isBlank()) return
        runCatching {
            val cm = CookieManager.getInstance()
            seedDomainCookies(cm, rawCookie)
            cm.flush()
        }
    }

    private fun forceSeedCookies(cm: CookieManager, rawCookie: String) {
        val clearKeys = listOf("jsessionid-cmcc", "cmccssotoken", "uuid", "c", "defaultloginuser_p")
        for (k in clearKeys) {
            cm.setCookie("https://shop.10086.cn", "$k=; Domain=.10086.cn; Path=/; Max-Age=0")
            cm.setCookie("https://login.10086.cn", "$k=; Domain=.10086.cn; Path=/; Max-Age=0")
            cm.setCookie("https://wx.10086.cn", "$k=; Domain=.10086.cn; Path=/; Max-Age=0")
        }
        val clearMailKeys = listOf("a_l", "Os_SSo_Sid", "UserData", "RMKEY")
        for (k in clearMailKeys) {
            cm.setCookie("https://html5.mail.10086.cn", "$k=; Domain=.mail.10086.cn; Path=/; Max-Age=0")
            cm.setCookie("https://mail.10086.cn", "$k=; Domain=.mail.10086.cn; Path=/; Max-Age=0")
        }
        if (rawCookie.isNotBlank()) {
            seedDomainCookies(cm, rawCookie)
        }
        cm.flush()
    }

    private fun seedDomainCookies(cm: CookieManager, rawCookie: String) {
        val mailSpecificKeys = setOf("a_l", "Os_SSo_Sid", "UserData", "RMKEY", "isShowAgreeIconNew")
        rawCookie.split(";").forEach { segment ->
            val trimmed = segment.trim()
            val eqIdx = trimmed.indexOf('=')
            if (eqIdx <= 0) return@forEach
            val key = trimmed.substring(0, eqIdx).trim()
            val value = trimmed.substring(eqIdx + 1).trim()
            if (key.isEmpty() || value.isEmpty()) return@forEach
            if (key.equals("jsessionid-cmcc", ignoreCase = true)) return@forEach
            if (key.equals("JSESSIONID", ignoreCase = false)) return@forEach
            if (key.equals("telNum", ignoreCase = false)) return@forEach
            if (key in mailSpecificKeys) {
                cm.setCookie("https://html5.mail.10086.cn", "$key=$value; Domain=.mail.10086.cn; Path=/")
                cm.setCookie("https://mail.10086.cn", "$key=$value; Domain=.mail.10086.cn; Path=/")
            }
            cm.setCookie("https://shop.10086.cn", "$key=$value; Domain=.10086.cn; Path=/")
            cm.setCookie("https://login.10086.cn", "$key=$value; Domain=.10086.cn; Path=/")
            cm.setCookie("https://touch.10086.cn", "$key=$value; Domain=.10086.cn; Path=/")
            cm.setCookie("https://wx.10086.cn", "$key=$value; Domain=.10086.cn; Path=/")
        }
    }
}
