package com.iosflow.monitor.network

import android.util.Log
import okhttp3.ConnectionSpec
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Ephemeral `127.0.0.1` loopback proxy for China Mobile's official human-operated `214100` login slider
 * (`https://yxfk.market.chinamobile.com:8081/mgt/decision-captcha/zw-captcha/index.js`).
 *
 * Serving the widget and `/login-verification/mgt/...` from the same `127.0.0.1:<port>` origin avoids
 * cross-origin `OPTIONS` preflight failures on `appId`/`param` headers, forwards `POST` verification bodies
 * intact with `Origin: https://login.10086.cn`, and prevents `location.reload()` from hitting `login.10086.cn/` 404.
 */
class CmccCaptchaLocalProxy(
    private val appId: String = CmccAppDirectAuth.LOGIN_CAPTCHA_APP_ID,
    @Volatile var isDark: Boolean = false,
    private val upstreamOrigin: String = CmccAppDirectAuth.LOGIN_CAPTCHA_ORIGIN,
    private val upstreamFetcher: ((UpstreamRequest) -> UpstreamResponse)? = null
) : AutoCloseable {

    data class UpstreamRequest(
        val method: String,
        val url: String,
        val headers: Map<String, String>,
        val body: ByteArray?
    )

    data class UpstreamResponse(
        val statusCode: Int,
        val contentType: String,
        val body: ByteArray
    )

    private val closed = AtomicBoolean(false)
    private val secretToken = UUID.randomUUID().toString().replace("-", "")
    private val serverSocket = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
    private val executor: ExecutorService = ThreadPoolExecutor(
        2,
        6,
        30L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(24),
        ThreadPoolExecutor.DiscardPolicy()
    )

    val port: Int = serverSocket.localPort
    val entryUrl: String = "http://127.0.0.1:$port/login-captcha.html?k=$secretToken"

    private val proxyHttpClient
        get() = HttpClientProvider.derivedClient("cmcc_slider_proxy") {
            connectTimeout(10, TimeUnit.SECONDS)
            readTimeout(15, TimeUnit.SECONDS)
            writeTimeout(15, TimeUnit.SECONDS)
            followRedirects(false)
            followSslRedirects(false)
            connectionSpecs(listOf(ConnectionSpec.MODERN_TLS, ConnectionSpec.COMPATIBLE_TLS))
        }

    init {
        executor.execute { acceptLoop() }
    }

    private fun acceptLoop() {
        while (!closed.get()) {
            val socket = try {
                serverSocket.accept()
            } catch (_: Exception) {
                break
            }
            executor.execute { handleClient(socket) }
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { sock ->
            sock.soTimeout = 20_000
            try {
                val input = BufferedInputStream(sock.getInputStream())
                val output = sock.getOutputStream()
                val reqLine = readAsciiLine(input) ?: return
                val parts = reqLine.split(' ')
                if (parts.size < 2) {
                    writeResponse(output, 400, "text/plain; charset=utf-8", "Bad Request".toByteArray())
                    return
                }
                val method = parts[0].uppercase(Locale.ROOT)
                val fullTarget = parts[1]

                val reqHeaders = LinkedHashMap<String, String>()
                while (true) {
                    val line = readAsciiLine(input) ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) {
                        val hName = line.substring(0, colon).trim().lowercase(Locale.ROOT)
                        val hVal = line.substring(colon + 1).trim()
                        reqHeaders[hName] = hVal
                    }
                }

                val contentLen = reqHeaders["content-length"]?.toIntOrNull()?.coerceIn(0, MAX_REQ_BODY_BYTES) ?: 0
                val reqBody = if (contentLen > 0) readExactBytes(input, contentLen) else null

                val pathOnly = fullTarget.substringBefore('?')
                val rawQuery = fullTarget.substringAfter('?', "")

                if (pathOnly == "/login-captcha.html") {
                    if (!rawQuery.contains("k=$secretToken")) {
                        writeResponse(output, 403, "text/plain; charset=utf-8", "Forbidden".toByteArray())
                        return
                    }
                    val htmlBytes = buildCaptchaHtml().toByteArray(StandardCharsets.UTF_8)
                    writeResponse(output, 200, "text/html; charset=utf-8", htmlBytes)
                    return
                }

                if (pathOnly == "/favicon.ico") {
                    writeResponse(output, 204, "image/x-icon", ByteArray(0))
                    return
                }

                val resource = when {
                    pathOnly.startsWith("/login-verification/") -> pathOnly.removePrefix("/login-verification/")
                    pathOnly.startsWith("/mgt/") -> pathOnly.removePrefix("/")
                    else -> ""
                }

                if (!isAllowedResource(resource) || (method != "GET" && method != "POST")) {
                    writeResponse(output, 404, "application/json; charset=utf-8", """{"error":"unsupported"}""".toByteArray())
                    return
                }

                val reqOrigin = reqHeaders["origin"]?.trim().orEmpty()
                if (reqOrigin.isNotEmpty() && reqOrigin != "http://127.0.0.1:$port") {
                    writeResponse(output, 403, "text/plain; charset=utf-8", "Forbidden".toByteArray())
                    return
                }

                val targetUrl = buildString {
                    append(upstreamOrigin.trimEnd('/'))
                    append('/')
                    append(resource)
                    if (rawQuery.isNotEmpty()) {
                        append('?')
                        append(rawQuery)
                    }
                }

                val forwardHeaders = LinkedHashMap<String, String>().apply {
                    put("Origin", LOGIN_UPSTREAM_ORIGIN)
                    put("Referer", "$LOGIN_UPSTREAM_ORIGIN/")
                    reqHeaders["user-agent"]?.takeIf { it.isNotBlank() }?.let { put("User-Agent", it) }
                    reqHeaders["accept"]?.takeIf { it.isNotBlank() }?.let { put("Accept", it) }
                    reqHeaders["content-type"]?.takeIf { it.isNotBlank() }?.let { put("Content-Type", it) }
                    reqHeaders["appid"]?.takeIf { it.isNotBlank() }?.let { put("appId", it) }
                    reqHeaders["param"]?.takeIf { it.isNotBlank() }?.let { put("param", it) }
                }

                val upstreamResp = executeUpstream(
                    UpstreamRequest(
                        method = method,
                        url = targetUrl,
                        headers = forwardHeaders,
                        body = if (method == "POST") (reqBody ?: ByteArray(0)) else null
                    )
                )

                val finalMime = resolveContentType(resource, upstreamResp.contentType, upstreamResp.body)
                writeResponse(output, upstreamResp.statusCode, finalMime, upstreamResp.body)
            } catch (e: Exception) {
                Log.w("CmccSliderProxy", "proxy request error: ${e.javaClass.simpleName}")
            }
        }
    }

    private fun executeUpstream(req: UpstreamRequest): UpstreamResponse {
        upstreamFetcher?.let { return it(req) }
        val builder = Request.Builder().url(req.url)
        req.headers.forEach { (k, v) -> builder.header(k, v) }
        if (req.method == "POST") {
            val mediaType = req.headers["Content-Type"]?.toMediaTypeOrNull()
            builder.post((req.body ?: ByteArray(0)).toRequestBody(mediaType))
        } else {
            builder.get()
        }
        return proxyHttpClient.newCall(builder.build()).execute().use { resp ->
            val bytes = readBoundedResponseBytes(resp.body?.byteStream(), resp.body?.contentLength() ?: -1L)
            if (resp.code !in 200..299) {
                Log.w("CmccSliderProxy", "upstream HTTP ${resp.code} for ${req.url.substringBefore('?')}")
            }
            UpstreamResponse(
                statusCode = resp.code,
                contentType = resp.header("Content-Type").orEmpty(),
                body = bytes
            )
        }
    }

    private fun readBoundedResponseBytes(stream: InputStream?, declaredLength: Long): ByteArray {
        if (stream == null || declaredLength > MAX_RESP_BODY_BYTES) return ByteArray(0)
        stream.use { input ->
            val bos = ByteArrayOutputStream(if (declaredLength in 1..65_536) declaredLength.toInt() else 8_192)
            val buf = ByteArray(8_192)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                total += n
                if (total > MAX_RESP_BODY_BYTES) return ByteArray(0)
                bos.write(buf, 0, n)
            }
            return bos.toByteArray()
        }
    }

    private fun isAllowedResource(resource: String): Boolean {
        if (resource.isEmpty()) return false
        if (!RESOURCE_PATH_REGEX.matches(resource)) return false
        val segments = resource.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) return false
        return resource.startsWith("mgt/decision-captcha/") || resource.startsWith("mgt/decision-engine/")
    }

    private fun resolveContentType(resource: String, upstreamContentType: String, body: ByteArray): String {
        val lowerRes = resource.lowercase(Locale.ROOT)
        STATIC_MIMES.entries.firstOrNull { lowerRes.endsWith(it.key) }?.let { return it.value }
        sniffImageMime(body)?.let { return it }
        val baseMime = upstreamContentType.substringBefore(';').trim().lowercase(Locale.ROOT)
        return when {
            baseMime == "application/json" || baseMime.endsWith("+json") -> "application/json; charset=utf-8"
            baseMime.startsWith("image/") -> baseMime
            baseMime == "application/javascript" || baseMime == "text/javascript" -> "application/javascript; charset=utf-8"
            baseMime == "text/css" -> "text/css; charset=utf-8"
            else -> "text/plain; charset=utf-8"
        }
    }

    private fun sniffImageMime(bytes: ByteArray): String? {
        if (bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()
        ) return "image/png"
        if (bytes.size >= 3 &&
            bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()
        ) return "image/jpeg"
        if (bytes.size >= 6 &&
            bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte()
        ) return "image/gif"
        if (bytes.size >= 12 &&
            bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte()
        ) return "image/webp"
        return null
    }

    private fun buildCaptchaHtml(): String {
        val bg = if (isDark) "#0E0E10" else "#F7F8FA"
        val fg = if (isDark) "#EAEAEF" else "#1F2329"
        return """
            <!DOCTYPE html>
            <html lang="zh-CN">
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no" />
              <style>
                html, body {
                  margin: 0; padding: 16px 0; width: 100%; min-height: 100%;
                  box-sizing: border-box; overflow-x: hidden;
                  display: flex; flex-direction: column; align-items: center; justify-content: center;
                  font-family: -apple-system, BlinkMacSystemFont, system-ui, sans-serif;
                  background: $bg; color: $fg;
                }
                #status { font-size: 14px; margin-bottom: 14px; text-align: center; padding: 0 20px; line-height: 1.45; }
                #verify {
                  display: block; flex: 0 0 auto;
                  width: 300px; max-width: calc(100vw - 24px); min-height: 200px;
                  margin: 0 auto; box-sizing: content-box; position: relative;
                }
                #verify > div:not([class*="overlay"]):not([class*="popup"]),
                #verify .zw_captcha_loading_wrapper,
                #verify .zw_captcha_loading_box,
                #verify .zw_captcha_loading_content,
                #verify .zw_captcha_loading_pic,
                #verify .zw_captcha_loading_bg {
                  width: 100%;
                }
                @media (max-width: 356px) {
                  .zw_captcha_loading-style-popup {
                    padding: 10px !important;
                    margin-left: -160px !important;
                  }
                }
                #retry {
                  margin-top: 16px; padding: 9px 20px; border-radius: 18px; border: 0;
                  background: #007AFF; color: #FFF; font-size: 13px; font-weight: 600;
                }
              </style>
            </head>
            <body>
              <div id="status">正在加载中国移动官方安全滑块…</div>
              <div id="verify"></div>
              <button id="retry" type="button" hidden>重新加载滑块</button>
              <script>
                (function() {
                  'use strict';
                  var root = location.origin + '/login-verification/mgt/';
                  var statusEl = document.getElementById('status');
                  var verifyEl = document.getElementById('verify');
                  var retryEl = document.getElementById('retry');
                  var finished = false;
                  var failed = false;
                  retryEl.addEventListener('click', function() {
                    window.location.replace(window.location.pathname + window.location.search);
                  });
                  function fail(msg) {
                    if (finished || failed) return;
                    failed = true;
                    verifyEl.innerHTML = '';
                    statusEl.textContent = msg || '官方滑块加载失败，请点击下方重新加载';
                    retryEl.hidden = false;
                  }
                  var script = document.createElement('script');
                  script.src = root + 'decision-captcha/zw-captcha/index.js';
                  script.onerror = function() { fail('官方验证脚本加载失败，请检查移动数据/网络后重试'); };
                  script.onload = function() {
                    if (finished || failed) return;
                    if (!window._zw || !window._zw.Captcha) {
                      fail('官方滑块组件初始化异常，请点击重新加载');
                      return;
                    }
                    statusEl.textContent = '请手动拖动官方滑块，通过后将自动完成登录';
                    var vw = window.innerWidth || document.documentElement.clientWidth || 360;
                    if (!vw || vw < 260) vw = 360;
                    var w = Math.min(300, Math.max(220, vw - 24));
                    verifyEl.style.width = w + 'px';
                    window._zw.Captcha(verifyEl, {
                      appId: ${JSONObject.quote(appId)},
                      language: 'cn',
                      isSaaS: false,
                      showVoice: false,
                      cacheStorage: true,
                      apiServer: root + 'decision-captcha',
                      constIDServer: root + 'decision-engine/udid/m1',
                      constID_js: root + 'decision-captcha/zw-captcha/libs/const-id.js',
                      ua_js: root + 'decision-captcha/zw-captcha/libs/greenseer.js?t=' + Date.now(),
                      path: root + 'decision-captcha/zw-captcha/',
                      style: 'embed',
                      width: w,
                      success: function(token) {
                        if (finished) return;
                        if (typeof token !== 'string' || !token || token.length > 4096) {
                          fail('官方未返回有效验证令牌，请点击重新加载');
                          return;
                        }
                        finished = true;
                        retryEl.hidden = true;
                        statusEl.textContent = '验证通过，正在完成长效登录…';
                        if (window.UnicomRiskBridge) window.UnicomRiskBridge.onResultToken(token);
                      },
                      fail: function() {
                        if (!finished) {
                          failed = false;
                          statusEl.textContent = '滑块位置未对齐，请重新拖动或点下方重新加载';
                          retryEl.hidden = false;
                        }
                      },
                      failSafe: function() { fail(); }
                    }).on('loadFail', function() { fail(); });
                  };
                  document.head.appendChild(script);
                })();
              </script>
            </body>
            </html>
        """.trimIndent()
    }

    private fun readAsciiLine(input: InputStream): String? {
        val bos = ByteArrayOutputStream(128)
        var sawByte = false
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (sawByte) String(bos.toByteArray(), StandardCharsets.ISO_8859_1) else null
            }
            sawByte = true
            if (b == '\n'.code) break
            if (b != '\r'.code) {
                bos.write(b)
                if (bos.size() > 16_384) break
            }
        }
        return String(bos.toByteArray(), StandardCharsets.ISO_8859_1)
    }

    private fun readExactBytes(input: InputStream, count: Int): ByteArray {
        val buf = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val n = input.read(buf, offset, count - offset)
            if (n <= 0) break
            offset += n
        }
        return if (offset == count) buf else buf.copyOf(offset)
    }

    private fun writeResponse(output: OutputStream, status: Int, contentType: String, body: ByteArray) {
        val reason = when (status) {
            200 -> "OK"
            204 -> "No Content"
            400 -> "Bad Request"
            403 -> "Forbidden"
            404 -> "Not Found"
            else -> "Error"
        }
        val header = buildString {
            append("HTTP/1.1 $status $reason\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Cache-Control: no-store\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }
        output.write(header.toByteArray(StandardCharsets.ISO_8859_1))
        if (body.isNotEmpty()) {
            output.write(body)
        }
        output.flush()
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            runCatching { serverSocket.close() }
            executor.shutdownNow()
        }
    }

    companion object {
        private const val LOGIN_UPSTREAM_ORIGIN = "https://login.10086.cn"
        private const val MAX_REQ_BODY_BYTES = 256 * 1024
        private const val MAX_RESP_BODY_BYTES = 4 * 1024 * 1024
        private val RESOURCE_PATH_REGEX = Regex("^[A-Za-z0-9_./-]+$")
        private val STATIC_MIMES = mapOf(
            ".js" to "application/javascript; charset=utf-8",
            ".css" to "text/css; charset=utf-8",
            ".png" to "image/png",
            ".jpg" to "image/jpeg",
            ".jpeg" to "image/jpeg",
            ".gif" to "image/gif",
            ".webp" to "image/webp",
            ".svg" to "image/svg+xml",
            ".woff" to "font/woff",
            ".woff2" to "font/woff2",
            ".ttf" to "font/ttf",
            ".ico" to "image/x-icon"
        )
    }
}
