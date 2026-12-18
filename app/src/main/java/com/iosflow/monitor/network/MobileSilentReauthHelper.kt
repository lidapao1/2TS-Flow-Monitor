package com.iosflow.monitor.network

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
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
 * Invisible background WebView helper for China Mobile (中国移动) silent SSO renewal.
 *
 * When OkHttp's direct `SSOCheck.action` fails with `artifact=-1` after ~30 minutes idle,
 * Android's persistent WebView CookieManager + DOMStorage (`login.10086.cn`) still holds the
 * H5 SSO state that auto-redirects and mints a fresh `jsessionid-cmcc` + `planbal` XHR.
 */
object MobileSilentReauthHelper {

    data class SilentRenewResult(
        val ok: Boolean,
        val cookie: String = "",
        val capturedBundleJson: String = "",
        val diagnostic: String = ""
    )

    private const val LOGIN_SSO_URL =
        "https://login.10086.cn/SSOCheck.action?channelID=12003&backUrl=https%3A%2F%2Fshop.10086.cn%2Fi%2F%3Ff%3Dpackremainqry"
    private const val SHOP_PACK_URL = "https://shop.10086.cn/i/?f=packremainqry"
    private const val DESKTOP_CHROME_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"

    private const val FAIL_COOLDOWN_MS = 10 * 60_000L
    private const val RENEW_TIMEOUT_MS = 14_000L

    private val COOKIE_DOMAINS = listOf(
        "https://shop.10086.cn",
        "https://shop.10086.cn/i/",
        "https://touch.10086.cn",
        "https://login.10086.cn",
        "https://wx.10086.cn",
        "https://wx.10086.cn/website/",
        "https://10086.cn"
    )

    private val MOBILE_RET_SUCCESS_REGEX = Regex("\"retCode\"\\s*:\\s*\"000000\"")

    private const val JS_SILENT_OBSERVER = """
        (function() {
          if (window.__iosFlowSilentInstalled) return;
          window.__iosFlowSilentInstalled = true;
          function report(url, text) {
            try {
              if (!text || (text.charAt(0) !== '{' && text.charAt(0) !== '[')) return;
              var u = (url || '').toLowerCase();
              if (u.indexOf('planbal') !== -1 || u.indexOf('busi/plan') !== -1 ||
                  u.indexOf('fee/real') !== -1 || u.indexOf('point/sum') !== -1 ||
                  u.indexOf('loginfo') !== -1) {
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
    """

    @Volatile
    private var appContext: Context? = null
    private val renewMutex = Mutex()
    private val lastHardFailByAccount = ConcurrentHashMap<String, Pair<Int, Long>>()

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private fun recordHardFail(account: CarrierAccount) {
        lastHardFailByAccount[account.id] = account.cookie.hashCode() to System.currentTimeMillis()
    }

    private fun clearHardFail(accountId: String) {
        lastHardFailByAccount.remove(accountId)
    }

    internal fun mergeRenewedCookies(
        existingCookie: String,
        domainCookies: List<String?>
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

    private fun collectRenewedCookieState(existingCookie: String): Pair<String, Boolean> {
        return runCatching {
            val cm = CookieManager.getInstance()
            val domainCookies = COOKIE_DOMAINS.map { domain -> cm.getCookie(domain) }
            mergeRenewedCookies(existingCookie, domainCookies)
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
                diagnostic = "cooldown active for expired cookie (${(FAIL_COOLDOWN_MS - (now - prevFail.second)) / 1000}s)"
            )
        }

        val deferred = CompletableDeferred<SilentRenewResult>()
        val mainHandler = Handler(Looper.getMainLooper())
        var webView: WebView? = null
        val capturedPayloads = LinkedHashMap<String, String>()
        val pendingRunnables = mutableListOf<Runnable>()

        fun postDelayedCancellable(delayMs: Long, block: () -> Unit) {
            val r = Runnable {
                if (!deferred.isCompleted) block()
            }
            pendingRunnables += r
            mainHandler.postDelayed(r, delayMs)
        }

        fun buildBundleJson(): String {
            return if (capturedPayloads.size > 1) {
                JSONObject().apply {
                    put("__bundle__", true)
                    for ((k, v) in capturedPayloads) put(k, v)
                }.toString()
            } else {
                capturedPayloads["planbal"].orEmpty()
            }
        }

        fun tryFinishIfReady(reason: String): Boolean {
            if (deferred.isCompleted) return true
            runCatching { CookieManager.getInstance().flush() }
            val (merged, hasFreshJsid) = collectRenewedCookieState(account.cookie)
            val bundle = buildBundleJson()
            val ready = hasFreshJsid || bundle.isNotBlank()
            if (ready) {
                clearHardFail(account.id)
                deferred.complete(
                    SilentRenewResult(
                        ok = true,
                        cookie = merged,
                        capturedBundleJson = bundle,
                        diagnostic = "$reason, hasFreshJsid=$hasFreshJsid, bundleLen=${bundle.length}"
                    )
                )
            }
            return ready
        }

        fun finishSuccess(reason: String) {
            if (deferred.isCompleted) return
            runCatching { CookieManager.getInstance().flush() }
            val (merged, hasFreshJsid) = collectRenewedCookieState(account.cookie)
            val bundle = buildBundleJson()
            if (hasFreshJsid || bundle.isNotBlank()) {
                clearHardFail(account.id)
                deferred.complete(
                    SilentRenewResult(
                        ok = true,
                        cookie = merged,
                        capturedBundleJson = bundle,
                        diagnostic = "$reason, hasFreshJsid=$hasFreshJsid, bundleLen=${bundle.length}"
                    )
                )
            } else {
                recordHardFail(account)
                deferred.complete(
                    SilentRenewResult(
                        ok = false,
                        cookie = merged,
                        capturedBundleJson = bundle,
                        diagnostic = "$reason but no fresh jsessionid-cmcc or bundle"
                    )
                )
            }
        }

        val bridge = object {
            @JavascriptInterface
            fun onFlowJson(url: String, jsonText: String) {
                val trimmed = jsonText.trim()
                if (trimmed.isEmpty() || trimmed.length > 512_000) return
                mainHandler.post {
                    if (deferred.isCompleted) return@post
                    val bucketKey = when {
                        url.contains("busi/plan", ignoreCase = true) -> "busiplan"
                        url.contains("fee/real", ignoreCase = true) -> "feereal"
                        url.contains("point/sum", ignoreCase = true) -> "pointsum"
                        url.contains("planbal", ignoreCase = true) ||
                            url.contains("planRemain", ignoreCase = true) -> "planbal"
                        else -> "other"
                    }
                    capturedPayloads[bucketKey] = trimmed
                    if (bucketKey == "planbal" && MOBILE_RET_SUCCESS_REGEX.containsMatchIn(trimmed)) {
                        postDelayedCancellable(550L) {
                            finishSuccess("xhr_planbal_000000")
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
                        userAgentString = DESKTOP_CHROME_UA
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
                            view?.evaluateJavascript(JS_SILENT_OBSERVER, null)
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            view?.evaluateJavascript(JS_SILENT_OBSERVER, null)
                            val pageUrl = url.orEmpty()
                            if (pageUrl.contains("shop.10086.cn/i/", ignoreCase = true) &&
                                !pageUrl.contains("login.10086.cn", ignoreCase = true)
                            ) {
                                postDelayedCancellable(1500L) {
                                    tryFinishIfReady("landed_shop_1.5s")
                                }
                                postDelayedCancellable(3200L) {
                                    tryFinishIfReady("landed_shop_3.2s")
                                }
                                postDelayedCancellable(5500L) {
                                    finishSuccess("landed_shop_5.5s")
                                }
                            } else if (pageUrl.contains("login.10086.cn", ignoreCase = true)) {
                                postDelayedCancellable(4500L) {
                                    val curUrl = view?.url.orEmpty()
                                    if (curUrl.contains("login.10086.cn", ignoreCase = true)) {
                                        recordHardFail(account)
                                        deferred.complete(
                                            SilentRenewResult(
                                                ok = false,
                                                diagnostic = "sso_expired_stayed_on_login"
                                            )
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                webView = wv
                wv.loadUrl(LOGIN_SSO_URL)
            }

            val result = withTimeoutOrNull(RENEW_TIMEOUT_MS) { deferred.await() }
            if (result != null) return result

            // Timeout fallback: check if CookieManager already received a fresh jsessionid-cmcc during redirect
            return withContext(Dispatchers.Main) {
                runCatching { CookieManager.getInstance().flush() }
                val (merged, hasFreshJsid) = collectRenewedCookieState(account.cookie)
                val bundle = buildBundleJson()
                val ok = hasFreshJsid || bundle.isNotBlank()
                if (!ok) {
                    recordHardFail(account)
                } else {
                    clearHardFail(account.id)
                }
                SilentRenewResult(
                    ok = ok,
                    cookie = merged,
                    capturedBundleJson = bundle,
                    diagnostic = "timeout fallback ok=$ok, url=${webView?.url.orEmpty().take(80)}"
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return SilentRenewResult(
                ok = false,
                diagnostic = "exception: ${e.message ?: e.javaClass.simpleName}"
            )
        } finally {
            withContext(NonCancellable + Dispatchers.Main) {
                for (r in pendingRunnables) {
                    mainHandler.removeCallbacks(r)
                }
                webView?.apply {
                    stopLoading()
                    removeJavascriptInterface("IosFlowSilentBridge")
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
            rawCookie.split(";").forEach { segment ->
                val trimmed = segment.trim()
                val eqIdx = trimmed.indexOf('=')
                if (eqIdx <= 0) return@forEach
                val key = trimmed.substring(0, eqIdx).trim()
                val value = trimmed.substring(eqIdx + 1).trim()
                if (key.isEmpty() || value.isEmpty()) return@forEach
                if (key.equals("jsessionid-cmcc", ignoreCase = true)) return@forEach
                cm.setCookie("https://shop.10086.cn", "$key=$value; Domain=.10086.cn; Path=/")
                cm.setCookie("https://login.10086.cn", "$key=$value; Domain=.10086.cn; Path=/")
                cm.setCookie("https://wx.10086.cn", "$key=$value; Domain=.10086.cn; Path=/")
            }
            cm.flush()
        }
    }

    private fun forceSeedCookies(cm: CookieManager, rawCookie: String) {
        if (rawCookie.isBlank()) return
        // Always expire stale jsessionid-cmcc before SSO renewal so it cannot hijack login redirect
        cm.setCookie("https://shop.10086.cn", "jsessionid-cmcc=; Domain=.10086.cn; Path=/; Max-Age=0")
        cm.setCookie("https://login.10086.cn", "jsessionid-cmcc=; Domain=.10086.cn; Path=/; Max-Age=0")
        rawCookie.split(";").forEach { segment ->
            val trimmed = segment.trim()
            val eqIdx = trimmed.indexOf('=')
            if (eqIdx <= 0) return@forEach
            val key = trimmed.substring(0, eqIdx).trim()
            val value = trimmed.substring(eqIdx + 1).trim()
            if (key.isEmpty() || value.isEmpty()) return@forEach
            if (key.equals("jsessionid-cmcc", ignoreCase = true)) return@forEach
            // Always overwrite with latest known cookie values so stale WebView keys cannot win
            cm.setCookie("https://shop.10086.cn", "$key=$value; Domain=.10086.cn; Path=/")
            cm.setCookie("https://login.10086.cn", "$key=$value; Domain=.10086.cn; Path=/")
            cm.setCookie("https://wx.10086.cn", "$key=$value; Domain=.10086.cn; Path=/")
        }
        cm.flush()
    }

}
