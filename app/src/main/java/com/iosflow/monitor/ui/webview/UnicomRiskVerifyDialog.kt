package com.iosflow.monitor.ui.webview

import android.annotation.SuppressLint
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.UnicomRiskChallenge
import com.iosflow.monitor.network.CmccAppDirectAuth
import com.iosflow.monitor.network.CmccCaptchaLocalProxy
import com.iosflow.monitor.ui.theme.ConfigureEdgeToEdgeDialogWindow
import com.iosflow.monitor.ui.theme.LocalLiquidColors
import com.iosflow.monitor.ui.theme.rememberAdaptiveBottomOrImeInset
import com.iosflow.monitor.ui.theme.rememberAdaptiveTopInset
import org.json.JSONObject

private const val VERIFY_ORIGIN = "https://img.client.10010.com"

internal class UnicomRiskJsBridge(
    private val mainHandler: Handler,
    private val onResult: (String) -> Unit,
    private val onAbort: () -> Unit
) {
    @Volatile
    var isDisposed: Boolean = false

    @JavascriptInterface
    fun onResultToken(token: String?) {
        val clean = token?.trim().orEmpty()
        if (clean.isNotBlank() && !isDisposed) {
            mainHandler.post {
                if (!isDisposed) onResult(clean)
            }
        }
    }

    @JavascriptInterface
    fun onCancel() {
        if (!isDisposed) {
            mainHandler.post {
                if (!isDisposed) onAbort()
            }
        }
    }
}

private fun attachUnicomRiskBridge(webView: WebView, bridge: UnicomRiskJsBridge) {
    webView.addJavascriptInterface(bridge, "UnicomRiskBridge")
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun UnicomRiskVerifyDialog(
    challenge: UnicomRiskChallenge,
    onDismiss: () -> Unit,
    onResultToken: (String) -> Unit
) {
    val colors = LocalLiquidColors.current
    val isDark = colors.isDark
    val accentColor = colors.accentBlue
    val headerBg = if (isDark) Color(0xFF1C1C1E) else Color(0xFFF7F7F9)
    val contentBg = if (isDark) Color(0xFF000000) else Color(0xFFFFFFFF)
    val titleColor = if (isDark) Color(0xFFFFFFFF) else Color(0xFF111111)
    val subColor = if (isDark) Color(0xFFA0A0A5) else Color(0xFF6B7280)
    val dividerColor = if (isDark) Color(0xFF2C2C2E) else Color(0xFFE5E5EA)

    var loadProgress by remember { mutableIntStateOf(0) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val webViewHolder = remember { arrayOfNulls<WebView>(1) }
    val bridge: UnicomRiskJsBridge = remember(mainHandler) {
        UnicomRiskJsBridge(
            mainHandler = mainHandler,
            onResult = onResultToken,
            onAbort = onDismiss
        )
    }

    val isCmccSlider = challenge.carrier == Carrier.MOBILE || challenge.action == "cmcc_app_login_214100"
    val cmccProxy = remember(challenge.verificationId, isCmccSlider) {
        if (isCmccSlider) {
            val ctxObj = runCatching { JSONObject(challenge.contextJson) }.getOrNull()
            val appId = ctxObj?.optString("appId", "").orEmpty().ifBlank { CmccAppDirectAuth.LOGIN_CAPTCHA_APP_ID }
            CmccCaptchaLocalProxy(appId = appId, isDark = isDark)
        } else {
            null
        }
    }
    SideEffect {
        cmccProxy?.isDark = isDark
    }

    DisposableEffect(challenge.verificationId, isCmccSlider) {
        onDispose {
            bridge.isDisposed = true
            mainHandler.removeCallbacksAndMessages(null)
            webViewHolder[0]?.apply {
                (parent as? ViewGroup)?.removeView(this)
                stopLoading()
                loadUrl("about:blank")
                webChromeClient = null
                removeJavascriptInterface("UnicomRiskBridge")
                clearHistory()
                destroy()
            }
            webViewHolder[0] = null
            cmccProxy?.close()
        }
    }

    val safeContextJson = remember(challenge.contextJson) {
        runCatching { JSONObject(challenge.contextJson).toString() }.getOrElse { "{}" }
    }
    val safeUrlJson = remember(challenge.url) {
        JSONObject.quote(challenge.url)
    }

    val unicomWrapperHtml = remember(challenge.verificationId, safeUrlJson, safeContextJson) {
        """
        <!DOCTYPE html>
        <html>
        <head>
          <meta charset="utf-8" />
          <meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no" />
          <style>
            html, body { margin: 0; padding: 0; width: 100%; height: 100%; overflow: hidden; background: transparent; }
            #uf { border: 0; width: 100%; height: 100%; display: block; }
          </style>
        </head>
        <body>
          <iframe id="uf" allow="camera 'none'; microphone 'none'"></iframe>
          <script>
            (function() {
              var ctx = $safeContextJson;
              var targetUrl = $safeUrlJson;
              var origin = '$VERIFY_ORIGIN';
              var uf = document.getElementById('uf');
              function postCtx() {
                try {
                  if (uf && uf.contentWindow) {
                    uf.contentWindow.postMessage(ctx, origin);
                  }
                } catch (e) {}
              }
              window.addEventListener('message', function(ev) {
                if (!uf || ev.origin !== origin || ev.source !== uf.contentWindow) return;
                var d = ev.data;
                if (!d || typeof d !== 'object') return;
                if (d.code === 'myLoad') {
                  postCtx();
                } else if (d.code === '0001') {
                  if (window.UnicomRiskBridge) window.UnicomRiskBridge.onCancel();
                } else if (d.code === '0000' && typeof d.resultToken === 'string' && d.resultToken.length > 0) {
                  if (window.UnicomRiskBridge) window.UnicomRiskBridge.onResultToken(d.resultToken);
                }
              });
              uf.addEventListener('load', postCtx);
              uf.src = targetUrl;
            })();
          </script>
        </body>
        </html>
        """.trimIndent()
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false
        )
    ) {
        ConfigureEdgeToEdgeDialogWindow(allowImeResize = true)
        val topInset = rememberAdaptiveTopInset()
        val navBottom = rememberAdaptiveBottomOrImeInset()
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(contentBg)
                .padding(top = topInset, bottom = navBottom)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(headerBg)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "取消",
                    color = accentColor,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isCmccSlider) "中国移动官方滑块验证" else "联通官方身份验证",
                        color = titleColor,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (isCmccSlider) {
                            "请手动拖动官方滑块，通过后自动完成长效登录"
                        } else {
                            "请手动完成联通官方安全验证后自动继续登录"
                        },
                        color = subColor,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (isCmccSlider && cmccProxy != null) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "刷新",
                        color = accentColor,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { webViewHolder[0]?.loadUrl(cmccProxy.entryUrl) }
                            .padding(horizontal = 4.dp, vertical = 2.dp)
                    )
                }
            }

            HorizontalDivider(thickness = 0.5.dp, color = dividerColor)
            if (loadProgress in 1..99) {
                LinearProgressIndicator(
                    progress = { loadProgress / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp),
                    color = accentColor,
                    trackColor = Color.Transparent
                )
            }

            Box(modifier = Modifier.fillMaxSize()) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            webViewHolder[0] = this
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                            if (isCmccSlider) {
                                settings.textZoom = 100
                            }
                            // Keep "unicom" out of User-Agent so loginRisk runs in web postMessage mode (!ms.isInApp())
                            settings.userAgentString =
                                "Mozilla/5.0 (Linux; Android ${Build.VERSION.RELEASE}; ${Build.MODEL}) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36"
                            attachUnicomRiskBridge(this, bridge)
                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                    loadProgress = newProgress
                                }
                            }
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): Boolean {
                                    val scheme = request?.url?.scheme?.lowercase().orEmpty()
                                    return scheme != "http" && scheme != "https"
                                }
                            }
                            if (isCmccSlider && cmccProxy != null) {
                                loadUrl(cmccProxy.entryUrl)
                            } else {
                                loadDataWithBaseURL(
                                    "$VERIFY_ORIGIN/",
                                    unicomWrapperHtml,
                                    "text/html",
                                    "UTF-8",
                                    null
                                )
                            }
                        }
                    }
                )
            }
        }
    }
}
