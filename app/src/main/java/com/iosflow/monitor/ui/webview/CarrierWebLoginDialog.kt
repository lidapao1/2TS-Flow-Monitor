package com.iosflow.monitor.ui.webview

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import com.iosflow.monitor.ui.theme.LocalLiquidColors
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.network.CellularNetworkHelper
import com.iosflow.monitor.network.MobileSilentReauthHelper
import com.iosflow.monitor.ui.theme.ConfigureEdgeToEdgeDialogWindow
import com.iosflow.monitor.ui.theme.rememberAdaptiveBottomOrImeInset
import com.iosflow.monitor.ui.theme.rememberAdaptiveTopInset

private data class QuickCarrierUrl(
    val label: String,
    val url: String,
    val key: String = ""
)

private fun quickUrlsFor(carrier: Carrier): List<QuickCarrierUrl> = when (carrier) {
    Carrier.UNICOM -> listOf(
        QuickCarrierUrl(
            "短信/密码登录",
            "https://uac.10010.com/portal/homeLoginNew?redirectURL=https://imgxx.client.10010.com/yuliangchaxunsfwt/index.html"
        ),
        QuickCarrierUrl("网厅余量页", "https://imgxx.client.10010.com/yuliangchaxunsfwt/index.html"),
        QuickCarrierUrl(
            "完整网厅页",
            "https://uac.10010.com/portal/mallLogin.jsp?redirectURL=https://imgxx.client.10010.com/yuliangchaxunsfwt/index.html"
        )
    )
    Carrier.TELECOM -> listOf(
        QuickCarrierUrl("个人中心", "https://www.189.cn/dqmh/my189/initMy189home.do"),
        QuickCarrierUrl("天翼账号", "https://e.189.cn/index.do")
    )
    Carrier.MOBILE -> listOf(
        QuickCarrierUrl(
            "微厅余量(推荐)",
            "https://wx.10086.cn/cmcc-service/app-pages/main/marginQuery?customize_path_param=72&channelId=P00000140433&yx=1615445004",
            key = "h5_gateway"
        ),
        QuickCarrierUrl(
            "网厅短信登录",
            "https://login.10086.cn/html/login/touch.html?channelID=12003&backUrl=https://shop.10086.cn/i/?f=packremainqry",
            key = "web_sms"
        ),
        QuickCarrierUrl("套餐余量", "https://shop.10086.cn/i/?f=packremainqry", key = "shop_pack")
    )
}

private fun rootCookieDomainsFor(carrier: Carrier): List<String> = when (carrier) {
    Carrier.UNICOM -> listOf(
        "https://mxx.client.10010.com",
        "https://imgxx.client.10010.com",
        "https://www.10010.com",
        "https://uac.10010.com",
        "https://m.client.10010.com",
        "https://img.client.10010.com",
        "https://iservice.10010.com",
        "https://10010.com"
    )
    Carrier.TELECOM -> listOf(
        "https://e.dlife.cn",
        "https://www.189.cn",
        "https://e.189.cn",
        "https://189.cn"
    )
    Carrier.MOBILE -> listOf(
        "https://wx.10086.cn",
        "https://h.app.coc.10086.cn",
        "https://shop.10086.cn",
        "https://shop.10086.cn/i/",
        "https://touch.10086.cn",
        "https://login.10086.cn",
        "https://10086.cn"
    )
}

private val PHONE_PATTERN = Regex("(?<!\\d)1[3-9]\\d{9}(?!\\d)")

private const val MOBILE_WEBVIEW_UA =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

private const val DESKTOP_CHROME_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"

private const val JS_PASSIVE_OBSERVER = """
(function() {
  if (window.__iosFlowObserverInstalled) return;
  window.__iosFlowObserverInstalled = true;

  var keywords = [
    'flow', 'flux', 'planremain', 'queryocspackageflow', 'resources',
    'userfluxpackage', 'qryimportantdata', 'package_detail', 'newplanremainqry',
    'flowinfo', 'canuseflowall', 'sharelist', 'remainres',
    'planbal', 'planrem', 'loginfo', 'realfee', 'busi/plan',
    'accountbalancenew', 'mlresources',
    'package', 'combo', 'balance', 'remain'
  ];

  function matchesFlow(url, text) {
    var u = (url || '').toLowerCase();
    var t = (text || '').toLowerCase();
    if (!t || (t.charAt(0) !== '{' && t.charAt(0) !== '[')) return false;
    for (var i = 0; i < keywords.length; i++) {
      if (u.indexOf(keywords[i]) !== -1 || t.indexOf(keywords[i]) !== -1) {
        return true;
      }
    }
    return false;
  }

  function reportPayload(url, text) {
    try {
      if (window.IosFlowBridge && matchesFlow(url, text)) {
        window.IosFlowBridge.onFlowJson(url || '', text);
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
          var opts = arguments[1];
          if (opts && opts.headers && window.IosFlowBridge && window.IosFlowBridge.onH5GatewayTrace) {
            var hdrs = opts.headers;
            var traceVal = '';
            if (typeof hdrs.get === 'function') {
              traceVal = hdrs.get('TRACE') || hdrs.get('trace') || hdrs.get('xk') || '';
            } else {
              traceVal = hdrs['TRACE'] || hdrs['trace'] || hdrs['xk'] || '';
            }
            if (traceVal) window.IosFlowBridge.onH5GatewayTrace(String(traceVal));
          }
        } catch (e) {}
        return origFetch.apply(this, arguments).then(function(resp) {
          try {
            var cloned = resp.clone();
            cloned.text().then(function(txt) {
              reportPayload(resp.url || reqUrl, txt);
            }).catch(function() {});
          } catch (e) {}
          return resp;
        });
      };
    }
  } catch (e) {}

  try {
    var origOpen = XMLHttpRequest.prototype.open;
    var origSetHeader = XMLHttpRequest.prototype.setRequestHeader;
    var origSend = XMLHttpRequest.prototype.send;
    XMLHttpRequest.prototype.open = function(method, url) {
      this.__iosFlowUrl = url ? String(url) : '';
      return origOpen.apply(this, arguments);
    };
    if (typeof origSetHeader === 'function') {
      XMLHttpRequest.prototype.setRequestHeader = function(name, value) {
        try {
          var k = String(name || '').toLowerCase();
          if ((k === 'trace' || k === 'xk') && window.IosFlowBridge && window.IosFlowBridge.onH5GatewayTrace) {
            window.IosFlowBridge.onH5GatewayTrace(String(value || ''));
          }
        } catch (e) {}
        return origSetHeader.apply(this, arguments);
      };
    }
    XMLHttpRequest.prototype.send = function() {
      var xhr = this;
      try {
        xhr.addEventListener('load', function() {
          try {
            if (!xhr.responseType || xhr.responseType === '' || xhr.responseType === 'text') {
              reportPayload(xhr.responseURL || xhr.__iosFlowUrl || '', xhr.responseText || '');
            } else if (xhr.responseType === 'json' && xhr.response) {
              reportPayload(xhr.responseURL || xhr.__iosFlowUrl || '', JSON.stringify(xhr.response));
            }
          } catch (e) {}
        });
      } catch (e) {}
      return origSend.apply(this, arguments);
    };
  } catch (e) {}
})();
"""

private const val JS_SCAN_PHONE = """
(function() {
  try {
    var txt = (document.body && document.body.innerText) ? document.body.innerText : '';
    var m = txt.match(/(?:^|[^\d])(1[3-9]\d{9})(?:[^\d]|$)/);
    if (m && m[1] && window.IosFlowBridge) {
      window.IosFlowBridge.onPhoneDetected(m[1]);
    }
  } catch (e) {}
})();
"""

internal class CarrierWebJsBridge(
    private val onFlowJsonCallback: (String, String) -> Unit,
    private val onPhoneDetectedCallback: (String) -> Unit,
    private val onH5GatewayTraceCallback: (String) -> Unit
) {
    @JavascriptInterface
    fun onFlowJson(url: String, jsonText: String) {
        onFlowJsonCallback(url, jsonText)
    }

    @JavascriptInterface
    fun onPhoneDetected(phone: String) {
        onPhoneDetectedCallback(phone)
    }

    @JavascriptInterface
    fun onH5GatewayTrace(rawTraceOrXk: String) {
        onH5GatewayTraceCallback(rawTraceOrXk)
    }
}

/**
 * iOS ASWebAuthenticationSession / Safari In-App Sheet modal dialog with an embedded WebView
 * for carrier H5 login, passive XHR/fetch flow JSON observation, 11-digit phone detection,
 * and multi-domain cookie extraction.
 */
private fun attachCarrierJsBridge(webView: WebView, bridge: CarrierWebJsBridge) {
    webView.addJavascriptInterface(bridge, "IosFlowBridge")
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun CarrierWebLoginDialog(
    carrier: Carrier,
    initialPhone: String = "",
    initialUrlKey: String = "",
    onDismiss: () -> Unit,
    onExtracted: (cookie: String, extraJson: String, detectedPhone: String) -> Unit
) {
    val context = LocalContext.current
    val isDark = LocalLiquidColors.current.isDark
    val iosBlue = if (isDark) Color(0xFF0A84FF) else Color(0xFF007AFF)
    val quickUrls = remember(carrier) { quickUrlsFor(carrier) }
    val initialQuickItem = remember(carrier, initialUrlKey) {
        quickUrls.firstOrNull { initialUrlKey.isNotBlank() && it.key == initialUrlKey } ?: quickUrls.first()
    }
    val cleanInitialPhone = remember(initialPhone) { initialPhone.trim() }
    val hasValidInitialPhone = remember(cleanInitialPhone) { PHONE_PATTERN.matches(cleanInitialPhone) }

    var currentUrl by remember(carrier, initialUrlKey) { mutableStateOf(initialQuickItem.url) }
    var cellularBound by remember { mutableStateOf(false) }
    var pageTitle by remember(carrier) { mutableStateOf(carrier.displayName) }
    var progress by remember { mutableIntStateOf(0) }
    var canGoBack by remember { mutableStateOf(false) }

    var liveCookie by remember { mutableStateOf("") }
    val capturedPayloads = remember(carrier) { LinkedHashMap<String, String>() }
    var capturedExtraJson by remember { mutableStateOf("") }
    var detectedPhone by remember(carrier, cleanInitialPhone) {
        mutableStateOf(if (hasValidInitialPhone) cleanInitialPhone else "")
    }
    var detectedH5Xk by remember(carrier) { mutableStateOf("") }
    var autoExtractedOnce by remember(carrier) { mutableStateOf(false) }
    var isDisposed by remember { mutableStateOf(false) }
    var pendingAutoExtractRunnable by remember { mutableStateOf<Runnable?>(null) }

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    fun resolveFinalPhone(cookie: String, extra: String): String {
        return detectedPhone.ifBlank {
            PHONE_PATTERN.find(cookie)?.value
                ?: PHONE_PATTERN.find(extra)?.value
                ?: if (hasValidInitialPhone) cleanInitialPhone else ""
        }
    }

    fun performAutoExtract(activeUrl: String?) {
        if (autoExtractedOnce || isDisposed) return
        CookieManager.getInstance().flush()
        val resolvedUrl = currentUrl.ifBlank { activeUrl.orEmpty() }
        if (isCarrierLoginGateUrl(carrier, resolvedUrl) && capturedExtraJson.isBlank()) {
            // Re-check against cookies only if genuine SSO/auth cookie already landed on login domain
            val checkMerged = collectCarrierCookies(carrier, resolvedUrl)
            if (!hasUsableExtractedCarrierCredential(carrier, resolvedUrl, checkMerged, capturedExtraJson)) {
                return
            }
        }
        val merged = collectCarrierCookies(carrier, resolvedUrl)
        if (!hasUsableExtractedCarrierCredential(
                carrier = carrier,
                activeUrl = resolvedUrl,
                mergedCookie = merged,
                capturedExtraJson = capturedExtraJson
            )
        ) {
            return
        }
        autoExtractedOnce = true
        liveCookie = merged
        val finalExtra = enrichExtractedExtraJsonForWebLogin(
            carrier = carrier,
            activeUrl = resolvedUrl,
            mergedCookie = merged,
            capturedExtraJson = capturedExtraJson,
            detectedH5Xk = detectedH5Xk
        )
        val phone = resolveFinalPhone(merged, finalExtra)
        onExtracted(merged, finalExtra, phone)
    }

    fun scheduleDelayedAutoExtract(activeUrl: String?, delayMs: Long) {
        if (autoExtractedOnce || isDisposed) return
        pendingAutoExtractRunnable?.let { mainHandler.removeCallbacks(it) }
        val runnable = Runnable {
            pendingAutoExtractRunnable = null
            performAutoExtract(activeUrl ?: currentUrl)
        }
        pendingAutoExtractRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    fun refreshCookiesSnapshot(activeUrl: String? = currentUrl) {
        val merged = collectCarrierCookies(carrier, activeUrl)
        liveCookie = merged
        if (detectedPhone.isBlank()) {
            PHONE_PATTERN.find(merged)?.value?.let { detectedPhone = it }
        }
        if (carrier == Carrier.UNICOM && !autoExtractedOnce && hasNonEmptyCookieValue(merged, "ecs_token")) {
            performAutoExtract(activeUrl)
        } else if (!autoExtractedOnce && isReadyForMobileH5GatewayAutoExtract(carrier, activeUrl, merged)) {
            scheduleDelayedAutoExtract(activeUrl, 1500L)
        }
    }

    val bridge: CarrierWebJsBridge = remember(carrier) {
        CarrierWebJsBridge(
            onFlowJsonCallback = { url, jsonText ->
                val trimmed = jsonText.trim()
                if (trimmed.isEmpty() || trimmed.length > 512_000) return@CarrierWebJsBridge
                if (trimmed == "\"999999\"" || trimmed == "999999") return@CarrierWebJsBridge
                mainHandler.post {
                    if (isDisposed) return@post
                    val isUnicomFlowUrl = url.contains("queryOcsPackageFlow", ignoreCase = true)
                    val isValidUnicomFlowPayload = trimmed.startsWith("{") &&
                        (trimmed.contains("\"packageName\"") ||
                            trimmed.contains("\"resources\"") ||
                            trimmed.contains("\"MlResources\""))
                    if (carrier == Carrier.UNICOM && isUnicomFlowUrl && !isValidUnicomFlowPayload) {
                        return@post
                    }

                    val bucketKey = when {
                        url.contains("busi/plan", ignoreCase = true) -> "busiplan"
                        url.contains("fee/real", ignoreCase = true) -> "feereal"
                        url.contains("point/sum", ignoreCase = true) -> "pointsum"
                        url.contains("planbal", ignoreCase = true) ||
                            url.contains("planRemain", ignoreCase = true) ||
                            isUnicomFlowUrl ||
                            url.contains("userFluxPackage", ignoreCase = true) ||
                            trimmed.contains("planRemain", ignoreCase = true) ||
                            trimmed.contains("planbal", ignoreCase = true) -> "planbal"
                        else -> "other"
                    }
                    capturedPayloads[bucketKey] = trimmed
                    capturedExtraJson = if (carrier == Carrier.MOBILE && capturedPayloads.size > 1) {
                        org.json.JSONObject().apply {
                            put("__bundle__", true)
                            for ((k, v) in capturedPayloads) put(k, v)
                        }.toString()
                    } else {
                        capturedPayloads["planbal"] ?: trimmed
                    }
                    if (detectedPhone.isBlank()) {
                        PHONE_PATTERN.find(trimmed)?.value?.let { detectedPhone = it }
                    }
                    refreshCookiesSnapshot(currentUrl)
                    val isMobilePlanSuccess = carrier == Carrier.MOBILE &&
                        bucketKey == "planbal" &&
                        MOBILE_RET_SUCCESS_REGEX.containsMatchIn(trimmed)
                    if (isMobilePlanSuccess && !autoExtractedOnce) {
                        scheduleDelayedAutoExtract(currentUrl, 1600L)
                    } else if (carrier == Carrier.UNICOM && isUnicomFlowUrl && isValidUnicomFlowPayload && !autoExtractedOnce) {
                        scheduleDelayedAutoExtract(currentUrl, 1200L)
                    }
                }
            },
            onPhoneDetectedCallback = { phone ->
                val clean = phone.trim()
                if (PHONE_PATTERN.matches(clean)) {
                    mainHandler.post {
                        if (isDisposed) return@post
                        detectedPhone = clean
                    }
                }
            },
            onH5GatewayTraceCallback = { rawTraceOrXk ->
                val trimmed = rawTraceOrXk.trim()
                if (trimmed.isEmpty() || trimmed.length > 256) return@CarrierWebJsBridge
                val extracted = if (trimmed.contains("_/")) {
                    com.iosflow.monitor.network.CredentialPasteParser.extractXkFromTraceOrHeader("", trimmed)
                } else {
                    com.iosflow.monitor.network.CredentialPasteParser.extractXkFromTraceOrHeader(trimmed, "")
                }
                if (extracted.isNotBlank()) {
                    mainHandler.post {
                        if (isDisposed) return@post
                        detectedH5Xk = extracted
                        refreshCookiesSnapshot(currentUrl)
                    }
                }
            }
        )
    }

    val needsCellularGateway = remember(carrier, currentUrl) {
        carrier == Carrier.MOBILE && isMobileCellularOneTapUrl(currentUrl)
    }

    DisposableEffect(needsCellularGateway) {
        val session = if (needsCellularGateway) {
            CellularNetworkHelper.acquireInteractiveCellularSession(context) { bound ->
                mainHandler.post {
                    if (!isDisposed) cellularBound = bound
                }
            }
        } else {
            cellularBound = false
            null
        }
        onDispose {
            session?.close()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            isDisposed = true
            pendingAutoExtractRunnable?.let { mainHandler.removeCallbacks(it) }
            pendingAutoExtractRunnable = null
            mainHandler.removeCallbacksAndMessages(null)
            webViewRef?.let { wv ->
                (wv.parent as? ViewGroup)?.removeView(wv)
                wv.stopLoading()
                wv.loadUrl("about:blank")
                wv.webChromeClient = null
                wv.removeJavascriptInterface("IosFlowBridge")
                wv.clearHistory()
                wv.destroy()
            }
            webViewRef = null
        }
    }

    val barBg = if (isDark) Color(0xF01C1C1E) else Color(0xF2F9F9FB)
    val sheetBg = if (isDark) Color(0xFF141416) else Color(0xFFF2F2F7)
    val titleColor = if (isDark) Color(0xFFF5F7FA) else Color(0xFF111827)
    val subTextColor = if (isDark) Color(0xFF9CA3AF) else Color(0xFF6B7280)
    val hairlineColor = if (isDark) Color(0x26FFFFFF) else Color(0x1F000000)
    val pillBg = if (isDark) Color(0x1FFFFFFF) else Color(0x0D000000)
    val hostText = remember(currentUrl) {
        try {
            Uri.parse(currentUrl).host?.takeIf { it.isNotBlank() } ?: currentUrl
        } catch (_: Exception) {
            currentUrl
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        ConfigureEdgeToEdgeDialogWindow(allowImeResize = true)
        val topInset = rememberAdaptiveTopInset()
        val navBottom = rememberAdaptiveBottomOrImeInset()
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(sheetBg)
        ) {
            // Frosted 52dp iOS ASWebAuthenticationSession Top Bar
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(barBg)
                    .padding(top = topInset)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .padding(horizontal = 16.dp)
                ) {
                    Text(
                        text = "取消",
                        color = iosBlue,
                        fontSize = 16.sp,
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onDismiss)
                            .padding(vertical = 6.dp, horizontal = 2.dp)
                    )

                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = 78.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "${carrier.displayName}登录",
                            color = titleColor,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Lock,
                                contentDescription = null,
                                tint = subTextColor,
                                modifier = Modifier.size(10.dp)
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                            Text(
                                text = hostText,
                                color = subTextColor,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Text(
                        text = "完成写入",
                        color = iosBlue,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable {
                                CookieManager.getInstance().flush()
                                val finalCookie = collectCarrierCookies(carrier, currentUrl)
                                if (!hasUsableExtractedCarrierCredential(
                                        carrier = carrier,
                                        activeUrl = currentUrl,
                                        mergedCookie = finalCookie,
                                        capturedExtraJson = capturedExtraJson
                                    )
                                ) {
                                    android.widget.Toast.makeText(
                                        context,
                                        "当前页面尚未完成运营商登录，请先完成登录后再写入",
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                    return@clickable
                                }
                                pendingAutoExtractRunnable?.let { mainHandler.removeCallbacks(it) }
                                pendingAutoExtractRunnable = null
                                liveCookie = finalCookie
                                autoExtractedOnce = true
                                val finalExtra = enrichExtractedExtraJsonForWebLogin(
                                    carrier = carrier,
                                    activeUrl = currentUrl,
                                    mergedCookie = finalCookie,
                                    capturedExtraJson = capturedExtraJson,
                                    detectedH5Xk = detectedH5Xk
                                )
                                val finalPhone = resolveFinalPhone(finalCookie, finalExtra)
                                onExtracted(finalCookie, finalExtra, finalPhone)
                            }
                            .padding(vertical = 6.dp, horizontal = 2.dp)
                    )
                }

                if (progress in 1..99) {
                    LinearProgressIndicator(
                        progress = { progress / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp),
                        color = iosBlue,
                        trackColor = Color.Transparent
                    )
                } else {
                    HorizontalDivider(thickness = 0.5.dp, color = hairlineColor)
                }
            }

            // Full-bleed WebView
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { context ->
                        val cookieManager = CookieManager.getInstance()
                        cookieManager.setAcceptCookie(true)

                        WebView(context).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            cookieManager.setAcceptThirdPartyCookies(this, true)

                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                useWideViewPort = true
                                loadWithOverviewMode = true
                                builtInZoomControls = true
                                displayZoomControls = false
                                javaScriptCanOpenWindowsAutomatically = true
                                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                userAgentString = resolveCarrierWebLoginUserAgent(carrier, initialQuickItem.url)
                            }

                            if (carrier == Carrier.MOBILE) {
                                cookieManager.setCookie(
                                    "https://html5.mail.10086.cn",
                                    "isShowAgreeIconNew=1; Domain=.mail.10086.cn; Path=/"
                                )
                                cookieManager.setCookie("https://html5.mail.10086.cn", "isShowAgreeIconNew=1; Path=/")
                                cookieManager.flush()
                            }

                            attachCarrierJsBridge(this, bridge)

                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                    progress = newProgress
                                }

                                override fun onReceivedTitle(view: WebView?, title: String?) {
                                    if (!title.isNullOrBlank()) pageTitle = title
                                }
                            }

                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): Boolean {
                                    val nextUrl = request?.url?.toString().orEmpty()
                                    // Stay inside WebView for http(s); ignore non-http deep links to native carrier apps
                                    return !(nextUrl.startsWith("http://") || nextUrl.startsWith("https://"))
                                }

                                override fun onPageStarted(
                                    view: WebView?,
                                    url: String?,
                                    favicon: Bitmap?
                                ) {
                                    if (!url.isNullOrBlank()) currentUrl = url
                                    if (isCarrierLoginGateUrl(carrier, url)) {
                                        pendingAutoExtractRunnable?.let { mainHandler.removeCallbacks(it) }
                                        pendingAutoExtractRunnable = null
                                    }
                                    canGoBack = view?.canGoBack() == true
                                    if (carrier == Carrier.MOBILE && (cellularBound || isMobileCellularOneTapUrl(url))) {
                                        view?.evaluateJavascript(
                                            MobileSilentReauthHelper.buildCellularNavigatorOverrideJs(true),
                                            null
                                        )
                                    }
                                    view?.evaluateJavascript(JS_PASSIVE_OBSERVER, null)
                                    refreshCookiesSnapshot(url)
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    if (!url.isNullOrBlank()) currentUrl = url
                                    canGoBack = view?.canGoBack() == true
                                    if (carrier == Carrier.MOBILE && (cellularBound || isMobileCellularOneTapUrl(url))) {
                                        view?.evaluateJavascript(
                                            MobileSilentReauthHelper.buildCellularNavigatorOverrideJs(true),
                                            null
                                        )
                                    }
                                    view?.evaluateJavascript(JS_PASSIVE_OBSERVER, null)
                                    view?.evaluateJavascript(JS_SCAN_PHONE, null)
                                    CookieManager.getInstance().flush()
                                    refreshCookiesSnapshot(url)

                                    val pageUrl = url.orEmpty()
                                    if (carrier == Carrier.MOBILE && !autoExtractedOnce) {
                                        if (pageUrl.contains("mailList.html", ignoreCase = true) ||
                                            pageUrl.contains("/m/main", ignoreCase = true)
                                        ) {
                                            view?.settings?.userAgentString = DESKTOP_CHROME_UA
                                            view?.loadUrl(MobileSilentReauthHelper.LOGIN_SSO_URL)
                                        } else if (hasValidInitialPhone &&
                                            pageUrl.contains("login.10086.cn", ignoreCase = true)
                                        ) {
                                            view?.evaluateJavascript(
                                                buildMobilePhonePrefillJs(cleanInitialPhone),
                                                null
                                            )
                                        } else if (
                                            pageUrl.contains("shop.10086.cn/i/", ignoreCase = true) &&
                                            !pageUrl.contains("login.10086.cn", ignoreCase = true) &&
                                            liveCookie.isNotBlank()
                                        ) {
                                            scheduleDelayedAutoExtract(pageUrl, 1600L)
                                        }
                                    } else if (carrier == Carrier.UNICOM && !autoExtractedOnce) {
                                        if (pageUrl.contains("uac.10010.com", ignoreCase = true)) {
                                            if (pageUrl.contains("homeLoginNew", ignoreCase = true)) {
                                                view?.evaluateJavascript(JS_UNICOM_PORTAL_FIT, null)
                                            }
                                            if (hasValidInitialPhone) {
                                                view?.evaluateJavascript(
                                                    buildUnicomPhonePrefillJs(cleanInitialPhone),
                                                    null
                                                )
                                            }
                                        } else if (
                                            pageUrl.contains("yuliangchaxunsfwt", ignoreCase = true) &&
                                            !pageUrl.contains("uac.10010.com", ignoreCase = true) &&
                                            (hasNonEmptyCookieValue(liveCookie, "JUT") ||
                                                hasNonEmptyCookieValue(liveCookie, "jwt"))
                                        ) {
                                            scheduleDelayedAutoExtract(pageUrl, 2400L)
                                        }
                                    }
                                }
                            }

                            webViewRef = this
                            loadUrl(initialQuickItem.url)
                        }
                    }
                )
            }

            // Frosted 48dp iOS Safari Bottom Bar
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(barBg)
                    .padding(bottom = navBottom)
            ) {
                HorizontalDivider(thickness = 0.5.dp, color = hairlineColor)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .clickable(enabled = canGoBack) {
                                webViewRef?.takeIf { it.canGoBack() }?.goBack()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ChevronLeft,
                            contentDescription = "后退",
                            tint = if (canGoBack) iosBlue else subTextColor.copy(alpha = 0.35f),
                            modifier = Modifier.size(26.dp)
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .clickable { webViewRef?.reload() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "刷新",
                            tint = iosBlue,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        quickUrls.forEach { item ->
                            val selected = currentUrl.startsWith(item.url.substringBefore("?"))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(
                                        if (selected) iosBlue.copy(alpha = 0.14f) else pillBg
                                    )
                                    .clickable {
                                        pendingAutoExtractRunnable?.let { mainHandler.removeCallbacks(it) }
                                        pendingAutoExtractRunnable = null
                                        currentUrl = item.url
                                        webViewRef?.settings?.userAgentString = resolveCarrierWebLoginUserAgent(carrier, item.url)
                                        webViewRef?.loadUrl(item.url)
                                    }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            ) {
                                Text(
                                    text = item.label,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (selected) iosBlue else titleColor
                                )
                            }
                        }
                    }

                    val hasDetectedCredential = hasUsableExtractedCarrierCredential(
                        carrier = carrier,
                        activeUrl = currentUrl,
                        mergedCookie = liveCookie,
                        capturedExtraJson = capturedExtraJson
                    )
                    if (hasDetectedCredential) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(end = 2.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF34C759))
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = if (capturedExtraJson.isNotBlank()) "已捕获" else "已就绪",
                                color = subTextColor,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }
    }
}

internal fun isMobileH5GatewayWebUrl(url: String?): Boolean {
    val lower = url?.trim()?.lowercase().orEmpty()
    return lower.contains("://wx.10086.cn") || lower.contains("://h.app.coc.10086.cn")
}

internal fun isMobileCellularOneTapUrl(url: String?): Boolean {
    val lower = url?.trim()?.lowercase().orEmpty()
    return lower.contains("mail.10086.cn") ||
        lower.contains("cmpassport.com") ||
        lower.contains("touch.10086.cn")
}

internal fun resolveCarrierWebLoginUserAgent(carrier: Carrier, targetUrl: String?): String {
    return when (carrier) {
        Carrier.MOBILE -> {
            val lower = targetUrl?.trim()?.lowercase().orEmpty()
            if (isMobileH5GatewayWebUrl(lower) ||
                isMobileCellularOneTapUrl(lower) ||
                lower.contains("html/login/touch.html")
            ) {
                MOBILE_WEBVIEW_UA
            } else {
                DESKTOP_CHROME_UA
            }
        }
        Carrier.UNICOM -> DESKTOP_CHROME_UA
        Carrier.TELECOM -> {
            val lower = targetUrl?.trim()?.lowercase().orEmpty()
            if (lower.contains("://www.189.cn")) DESKTOP_CHROME_UA else MOBILE_WEBVIEW_UA
        }
    }
}

internal fun isReadyForMobileH5GatewayAutoExtract(
    carrier: Carrier,
    activeUrl: String?,
    mergedCookie: String
): Boolean {
    return carrier == Carrier.MOBILE &&
        isMobileH5GatewayWebUrl(activeUrl) &&
        hasNonEmptyCookieValue(mergedCookie, "JSESSIONID") &&
        hasNonEmptyCookieValue(mergedCookie, "telNum") &&
        !mergedCookie.contains("jsessionid-cmcc", ignoreCase = true)
}

internal fun isCarrierLoginGateUrl(carrier: Carrier, activeUrl: String?): Boolean {
    val lower = activeUrl?.trim()?.lowercase().orEmpty()
    if (lower.isEmpty()) return false
    return when (carrier) {
        Carrier.MOBILE -> lower.contains("login.10086.cn")
        Carrier.UNICOM -> lower.contains("uac.10010.com")
        Carrier.TELECOM -> lower.contains("login.189.cn") || lower.contains("/login")
    }
}

internal fun hasUsableExtractedCarrierCredential(
    carrier: Carrier,
    activeUrl: String?,
    mergedCookie: String,
    capturedExtraJson: String
): Boolean {
    if (capturedExtraJson.isNotBlank()) return true
    if (mergedCookie.isBlank()) return false
    val lowerUrl = activeUrl?.trim()?.lowercase().orEmpty()
    return when (carrier) {
        Carrier.MOBILE -> {
            val hasH5GatewayAuth = hasNonEmptyCookieValue(mergedCookie, "JSESSIONID") &&
                hasNonEmptyCookieValue(mergedCookie, "telNum")
            val hasWebSsoAuth = hasNonEmptyCookieValue(mergedCookie, "cmccssotoken") ||
                mergedCookie.contains("is_login=true", ignoreCase = true)
            if (lowerUrl.contains("login.10086.cn")) {
                hasWebSsoAuth || hasH5GatewayAuth
            } else {
                hasH5GatewayAuth || hasWebSsoAuth ||
                    (lowerUrl.contains("shop.10086.cn/i/") && hasNonEmptyCookieValue(mergedCookie, "jsessionid-cmcc"))
            }
        }
        Carrier.UNICOM -> {
            if (lowerUrl.contains("uac.10010.com")) {
                hasNonEmptyCookieValue(mergedCookie, "ecs_token") ||
                    hasNonEmptyCookieValue(mergedCookie, "JUT") ||
                    hasNonEmptyCookieValue(mergedCookie, "jwt") ||
                    hasNonEmptyCookieValue(mergedCookie, "loginflag")
            } else {
                true
            }
        }
        Carrier.TELECOM -> {
            if (lowerUrl.contains("login.189.cn")) {
                hasNonEmptyCookieValue(mergedCookie, "SSON") ||
                    hasNonEmptyCookieValue(mergedCookie, "COOKIE_LOGIN_USER")
            } else {
                true
            }
        }
    }
}

internal fun orderedCookieQueryUrls(carrier: Carrier, activeUrl: String?): List<String> {
    return buildList {
        if (carrier == Carrier.MOBILE && isMobileH5GatewayWebUrl(activeUrl)) {
            add("https://h.app.coc.10086.cn")
            add("https://wx.10086.cn")
        }
        if (!activeUrl.isNullOrBlank()) add(activeUrl)
        addAll(rootCookieDomainsFor(carrier))
    }.distinct()
}

internal fun mergeDomainCookieMapsForCarrier(
    carrier: Carrier,
    activeUrl: String?,
    cookiesByUrl: List<Pair<String, String>>
): String {
    val isMobileH5Gw = carrier == Carrier.MOBILE && isMobileH5GatewayWebUrl(activeUrl)
    val kvMap = LinkedHashMap<String, String>()
    for ((_, raw) in cookiesByUrl) {
        if (raw.isBlank()) continue
        raw.split(";").forEach { part ->
            val trimmed = part.trim()
            val eqIdx = trimmed.indexOf('=')
            if (eqIdx > 0) {
                val key = trimmed.substring(0, eqIdx).trim()
                val value = trimmed.substring(eqIdx + 1).trim()
                if (key.isNotEmpty() && value.isNotEmpty()) {
                    if (isMobileH5Gw && key.equals("jsessionid-cmcc", ignoreCase = true)) {
                        return@forEach
                    }
                    if (!kvMap.containsKey(key)) {
                        kvMap[key] = value
                    }
                }
            }
        }
    }
    return kvMap.entries.joinToString("; ") { "${it.key}=${it.value}" }
}

internal fun enrichExtractedExtraJsonForWebLogin(
    carrier: Carrier,
    activeUrl: String?,
    mergedCookie: String,
    capturedExtraJson: String,
    detectedH5Xk: String = ""
): String {
    val isMobileH5Gw = carrier == Carrier.MOBILE &&
        isMobileH5GatewayWebUrl(activeUrl) &&
        mergedCookie.contains("JSESSIONID=") &&
        !mergedCookie.contains("jsessionid-cmcc", ignoreCase = true)
    if (!isMobileH5Gw) return capturedExtraJson
    val obj = runCatching {
        val t = capturedExtraJson.trim()
        if (t.startsWith("{")) org.json.JSONObject(t) else org.json.JSONObject()
    }.getOrDefault(org.json.JSONObject())
    obj.put("mobileH5Gateway", true)
    if (detectedH5Xk.isNotBlank() && obj.optString("mobileH5Xk", "").isBlank()) {
        obj.put("mobileH5Xk", detectedH5Xk.trim())
    }
    return obj.toString()
}

private fun collectCarrierCookies(carrier: Carrier, activeUrl: String?): String {
    val cm = CookieManager.getInstance()
    val pairs = orderedCookieQueryUrls(carrier, activeUrl).mapNotNull { url ->
        cm.getCookie(url)?.takeIf { it.isNotBlank() }?.let { url to it }
    }
    return mergeDomainCookieMapsForCarrier(carrier, activeUrl, pairs)
}

private val MOBILE_RET_SUCCESS_REGEX = Regex("\"retCode\"\\s*:\\s*\"000000\"")

private fun hasNonEmptyCookieValue(cookie: String, key: String): Boolean {
    return cookie.split(";").any { part ->
        val trimmed = part.trim()
        trimmed.startsWith("$key=") && trimmed.substringAfter("$key=").trim().isNotEmpty()
    }
}

private fun buildMobilePhonePrefillJs(phone: String): String {
    val digitsOnly = phone.filter { it.isDigit() }
    return """
        (function() {
          try {
            var el = document.querySelector('#p_phone');
            if (el && !el.value) {
              el.value = '$digitsOnly';
              el.dispatchEvent(new Event('input', { bubbles: true }));
              el.dispatchEvent(new Event('change', { bubbles: true }));
            }
          } catch (e) {}
        })();
    """.trimIndent()
}

private const val JS_UNICOM_PORTAL_FIT = """
(function() {
  try {
    var existing = document.querySelector('meta[name="viewport"]');
    if (!existing) {
      var meta = document.createElement('meta');
      meta.name = 'viewport';
      meta.content = 'width=380, initial-scale=1.0, user-scalable=yes';
      document.head.appendChild(meta);
    }
    if (!document.getElementById('__iosFlowFitStyle')) {
      var st = document.createElement('style');
      st.id = '__iosFlowFitStyle';
      st.textContent = 'html, body { max-width: 100vw !important; overflow-x: hidden !important; background: #fff !important; } body { margin: 12px auto !important; display: flex !important; justify-content: center !important; }';
      document.head.appendChild(st);
    }
  } catch (e) {}
})();
"""

private fun buildUnicomPhonePrefillJs(phone: String): String {
    val digitsOnly = phone.filter { it.isDigit() }
    return """
        (function() {
          try {
            var el = document.querySelector('#userName, input[name="userName"]');
            var ph = el ? (el.getAttribute('data-value') || '') : '';
            if (el && (!el.value || el.value === ph)) {
              el.focus();
              el.value = '$digitsOnly';
              el.dispatchEvent(new Event('input', { bubbles: true }));
              el.dispatchEvent(new Event('change', { bubbles: true }));
              el.blur();
            }
          } catch (e) {}
        })();
    """.trimIndent()
}
