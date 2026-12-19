package com.iosflow.monitor.network

import com.iosflow.monitor.model.Carrier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.util.Collections
import java.util.Random
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.net.SocketFactory
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.min

data class DownloadMirror(
    val url: String,
    val useRangeHeader: Boolean = true,
    val maxRangeEndByte: Long = 900_000_000L
)

data class SpeedTestNode(
    val label: String,
    val subtitle: String,
    val pingUrls: List<String>,
    val downloadMirrors: List<DownloadMirror>,
    val uploadUrls: List<String>,
    val fallbackUploadUrls: List<String> = emptyList()
) {
    val pingUrl: String get() = pingUrls.first()
}

data class QuotaPreset(
    val label: String,
    val maxDownloadBytes: Long,
    val maxUploadBytes: Long,
    val isUnlimited: Boolean = false
)

data class ThroughputSlice(
    val durationNs: Long,
    val bytes: Long
) {
    val mbps: Double
        get() = if (durationNs <= 0L || bytes <= 0L) {
            0.0
        } else {
            (bytes * 8.0) / ((durationNs / 1_000_000_000.0) * 1_000_000.0)
        }
}

data class PhaseBenchmarkResult(
    val steadyMbps: Double,
    val peakMbps: Double
)

data class UploadAckEvent(
    val startNs: Long,
    val endNs: Long,
    val bytes: Long,
    val cumBytes: Long
)

enum class SpeedStage(val label: String) {
    IDLE("就绪 · 点击底部开始测速"),
    PING("正在优选低延迟节点并测抖动..."),
    DOWNLOAD("正在多连接并发测速下行..."),
    UPLOAD("正在自适应并发测速上行..."),
    DONE("测速完成"),
    STOPPED("测速已停止"),
    ERROR("测速失败")
}

/**
 * High-throughput socket factory that pre-expands kernel TCP receive buffers and disables
 * Nagle's algorithm so 5G NR / Wi-Fi 6 multi-stream connections saturate BDP without slow window growth.
 * Deliberately does NOT clamp SO_SNDBUF so Android's kernel TCP autotuning manages uplink congestion cleanly.
 */
private class HighThroughputSocketFactory(
    private val delegate: SocketFactory
) : SocketFactory() {

    private fun tune(socket: Socket): Socket {
        runCatching { socket.tcpNoDelay = true }
        runCatching { socket.receiveBufferSize = 512 * 1024 }
        return socket
    }

    override fun createSocket(): Socket = tune(delegate.createSocket())
    override fun createSocket(host: String?, port: Int): Socket = tune(delegate.createSocket(host, port))
    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
        tune(delegate.createSocket(host, port, localHost, localPort))
    override fun createSocket(host: InetAddress?, port: Int): Socket = tune(delegate.createSocket(host, port))
    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
        tune(delegate.createSocket(address, port, localAddress, localPort))
}

/**
 * Carrier-grade multi-connection HTTP/1.1 throughput & free-flow spoof benchmark engine.
 *
 * Key accuracy & resilience design:
 * 1. Fast-fail [probeClient] (1.8s connect / 2.0s RW / 2.5s call timeout, no redirects) powers
 *    parallel ping races, download mirror selection (end-to-end TTFB + Content-Range clamping),
 *    and upload pre-flight probes so dead or campus nodes never stall the test.
 * 2. Download uses HTTP/1.1 multi-connection striping over healthy commercial CDNs with a responsive
 *    1.0s sliding-window live gauge and 0.5s+ sustained peak tracking alongside Ookla P30-P90 steady mean.
 * 3. Upload uses strictly server-confirmed (HTTP 2xx) adaptive-chunk POSTs over [uploadClient]
 *    with 4 MiB incompressible random payload and graceful tail drain, completely eliminating
 *    TrafficStats double-counting and local kernel/proxy TCP buffer inflation.
 */
object SpeedBenchmarkEngine {

    private const val SPEED_UA =
        "Mozilla/5.0 (Linux; Android 16; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private const val XIAOMI_COMMERCIAL_APK =
        "https://f1.market.xiaomi.com/download/AppStore/0b8b552a1df0a8bc417a5afae3a26b2fb1342a909/com.xiaomi.shop.apk"
    private const val HUAWEI_PROVINCIAL_ISO =
        "https://repo.huaweicloud.com/centos-vault/7.9.2009/isos/x86_64/CentOS-7-x86_64-Minimal-2009.iso"
    private const val ALIPAY_PROVINCIAL_APK =
        "https://t.alipayobjects.com/L1/71/100/and/alipay_wap_main.apk"
    private const val TENCENT_CLOUD_ISO =
        "https://mirrors.cloud.tencent.com/centos-vault/7.9.2009/isos/x86_64/CentOS-7-x86_64-Minimal-2009.iso"
    private const val TENCENT_WECHAT_EXE =
        "https://dldir1.qq.com/weixin/Windows/WeChatSetup.exe"
    private const val ALICDN_LARGE_APK =
        "https://wirelesscdn-download.xuexi.cn/publish/xuexi_android/latest/xuexi_android_10002068.apk"
    private const val DOMESTIC_CTCC_SH_HELLO =
        "http://speedtest1.online.sh.cn:8080/hello"
    private const val DOMESTIC_LIBRESPEED_EMPTY =
        "http://speed.nuaa.edu.cn/backend/empty.php"
    private const val DOMESTIC_CTCC_NJ_5G_UPLOAD =
        "http://5gnanjing.speedtest.jsinfo.net:8080/upload"
    private const val DOMESTIC_CTCC_SH_5G_UPLOAD =
        "http://speedtest1.online.sh.cn:8080/upload"
    private const val CLOUDFLARE_DOWN_50M =
        "https://speed.cloudflare.com/__down?bytes=50000000"
    private const val CLOUDFLARE_UP =
        "https://speed.cloudflare.com/__up"

    private val DOMESTIC_PRIMARY_UPLOADS = listOf(
        DOMESTIC_CTCC_NJ_5G_UPLOAD,
        DOMESTIC_LIBRESPEED_EMPTY,
        DOMESTIC_CTCC_SH_5G_UPLOAD
    )

    private val DOMESTIC_FALLBACK_UPLOADS = listOf(
        CLOUDFLARE_UP
    )

    private val SPOOF_HTTP80_MIRRORS = listOf(
        DownloadMirror(
            url = "http://t.alipayobjects.com/L1/71/100/and/alipay_wap_main.apk",
            useRangeHeader = true,
            maxRangeEndByte = 120_000_000L
        ),
        DownloadMirror(
            url = "http://dldir1.qq.com/weixin/Windows/WeChatSetup.exe",
            useRangeHeader = true,
            maxRangeEndByte = 180_000_000L
        )
    )

    val SPEED_NODES = listOf(
        SpeedTestNode(
            label = "国内直连",
            subtitle = "智能竞速多源省级千兆 CDN · 12 独立连接测试真实 5G/宽带满速",
            pingUrls = listOf(
                ALIPAY_PROVINCIAL_APK,
                TENCENT_WECHAT_EXE,
                DOMESTIC_CTCC_SH_HELLO,
                DOMESTIC_LIBRESPEED_EMPTY
            ),
            downloadMirrors = listOf(
                DownloadMirror(XIAOMI_COMMERCIAL_APK, useRangeHeader = true, maxRangeEndByte = 41_943_039L),
                DownloadMirror(TENCENT_WECHAT_EXE, useRangeHeader = true, maxRangeEndByte = 190_000_000L),
                DownloadMirror(ALIPAY_PROVINCIAL_APK, useRangeHeader = true, maxRangeEndByte = 125_000_000L),
                DownloadMirror(HUAWEI_PROVINCIAL_ISO, useRangeHeader = true, maxRangeEndByte = 960_000_000L)
            ),
            uploadUrls = DOMESTIC_PRIMARY_UPLOADS,
            fallbackUploadUrls = DOMESTIC_FALLBACK_UPLOADS
        ),
        SpeedTestNode(
            label = "腾讯系",
            subtitle = "腾讯云与软件中心双源 CDN · 验证腾讯系定向免流速率与跳点",
            pingUrls = listOf(TENCENT_WECHAT_EXE, TENCENT_CLOUD_ISO),
            downloadMirrors = listOf(
                DownloadMirror(TENCENT_WECHAT_EXE, useRangeHeader = true, maxRangeEndByte = 190_000_000L),
                DownloadMirror(TENCENT_CLOUD_ISO, useRangeHeader = true, maxRangeEndByte = 960_000_000L)
            ),
            uploadUrls = DOMESTIC_PRIMARY_UPLOADS,
            fallbackUploadUrls = DOMESTIC_FALLBACK_UPLOADS
        ),
        SpeedTestNode(
            label = "阿里系",
            subtitle = "阿里省级高速分发 CDN · 验证阿里系定向免流速率与跳点",
            pingUrls = listOf(ALIPAY_PROVINCIAL_APK, ALICDN_LARGE_APK),
            downloadMirrors = listOf(
                DownloadMirror(ALIPAY_PROVINCIAL_APK, useRangeHeader = true, maxRangeEndByte = 125_000_000L),
                DownloadMirror(ALICDN_LARGE_APK, useRangeHeader = true, maxRangeEndByte = 150_000_000L)
            ),
            uploadUrls = DOMESTIC_PRIMARY_UPLOADS,
            fallbackUploadUrls = DOMESTIC_FALLBACK_UPLOADS
        ),
        SpeedTestNode(
            label = "国际CF",
            subtitle = "Cloudflare 全球边缘 · 测试代理分流或国际出口真实吞吐",
            pingUrls = listOf("https://cp.cloudflare.com/generate_204", "https://speed.cloudflare.com/__down?bytes=0"),
            downloadMirrors = listOf(
                DownloadMirror(CLOUDFLARE_DOWN_50M, useRangeHeader = false, maxRangeEndByte = 49_999_999L)
            ),
            uploadUrls = listOf(CLOUDFLARE_UP)
        )
    )

    val QUOTA_PRESETS = listOf(
        QuotaPreset("验跳15M", maxDownloadBytes = 15L * 1024 * 1024, maxUploadBytes = 0L),
        QuotaPreset("省流60M", maxDownloadBytes = 45L * 1024 * 1024, maxUploadBytes = 15L * 1024 * 1024),
        QuotaPreset("高速250M", maxDownloadBytes = 200L * 1024 * 1024, maxUploadBytes = 50L * 1024 * 1024),
        QuotaPreset("标准满速", maxDownloadBytes = Long.MAX_VALUE / 4, maxUploadBytes = Long.MAX_VALUE / 4, isUnlimited = true)
    )

    private val UPLOAD_PAYLOAD_4M: ByteArray by lazy {
        ByteArray(4 * 1024 * 1024).also { arr ->
            Random(0x5EED2741L).nextBytes(arr)
        }
    }

    private val UPLOAD_CHUNK_LADDER = longArrayOf(
        131_072L,   // 128 KiB
        262_144L,   // 256 KiB
        524_288L,   // 512 KiB
        1_048_576L, // 1 MiB
        2_097_152L, // 2 MiB
        4_194_304L  // 4 MiB
    )

    private val benchmarkDispatcher: Dispatcher by lazy {
        Dispatcher().apply {
            maxRequests = 48
            maxRequestsPerHost = 24
        }
    }

    private val benchmarkConnectionPool: ConnectionPool by lazy {
        ConnectionPool(24, 30, TimeUnit.SECONDS)
    }

    private val highThroughputSockets: SocketFactory by lazy {
        HighThroughputSocketFactory(SocketFactory.getDefault())
    }

    private val probeClient: OkHttpClient
        get() = HttpClientProvider.derivedClient("speed_probe_fast") {
            protocols(listOf(Protocol.HTTP_1_1))
            connectTimeout(1800, TimeUnit.MILLISECONDS)
            readTimeout(2000, TimeUnit.MILLISECONDS)
            writeTimeout(2000, TimeUnit.MILLISECONDS)
            callTimeout(2500, TimeUnit.MILLISECONDS)
            retryOnConnectionFailure(false)
            followRedirects(false)
            followSslRedirects(false)
            cache(null)
        }

    private val benchmarkClient: OkHttpClient
        get() = HttpClientProvider.derivedClient("speed_benchmark_h1_12stream") {
            protocols(listOf(Protocol.HTTP_1_1))
            dispatcher(benchmarkDispatcher)
            connectionPool(benchmarkConnectionPool)
            socketFactory(highThroughputSockets)
            callTimeout(0, TimeUnit.SECONDS)
            connectTimeout(5, TimeUnit.SECONDS)
            readTimeout(8, TimeUnit.SECONDS)
            writeTimeout(10, TimeUnit.SECONDS)
            retryOnConnectionFailure(true)
            cache(null)
        }

    private val uploadClient: OkHttpClient
        get() = HttpClientProvider.derivedClient("speed_upload_h1") {
            protocols(listOf(Protocol.HTTP_1_1))
            dispatcher(benchmarkDispatcher)
            connectionPool(benchmarkConnectionPool)
            socketFactory(highThroughputSockets)
            connectTimeout(4, TimeUnit.SECONDS)
            readTimeout(8, TimeUnit.SECONDS)
            writeTimeout(8, TimeUnit.SECONDS)
            callTimeout(10, TimeUnit.SECONDS)
            retryOnConnectionFailure(false)
            followRedirects(false)
            followSslRedirects(false)
            cache(null)
        }

    fun defaultSpoofHostFor(carrier: Carrier?): String = when (carrier) {
        Carrier.UNICOM -> "m.client.10010.com"
        Carrier.TELECOM -> "ltetp.tv189.com"
        Carrier.MOBILE, null -> "pull.free.video.10086.cn"
    }

    fun sanitizeSpoofHostInput(raw: String): String {
        return HostBatchParser.parseHosts(raw, maxHosts = 1).firstOrNull().orEmpty()
    }

    fun shouldPromptMeteredConfirmation(
        hasWifi: Boolean,
        isDirectCellularWarning: Boolean,
        spoofModeEnabled: Boolean,
        maxTotalQuotaBytes: Long,
        isUnlimitedQuota: Boolean
    ): Boolean {
        if (hasWifi) return false
        if (isUnlimitedQuota || maxTotalQuotaBytes > 30L * 1024L * 1024L) return true
        return isDirectCellularWarning && !spoofModeEnabled
    }

    fun shouldRunUploadPhase(maxUploadBytes: Long, spoofModeEnabled: Boolean): Boolean {
        return maxUploadBytes > 0L && !spoofModeEnabled
    }

    /**
     * Extracts total object byte size from an HTTP `Content-Range` header (e.g. `bytes 0-262143/43210000`).
     */
    internal fun parseContentRangeTotalLength(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        val slashIdx = header.lastIndexOf('/')
        if (slashIdx < 0 || slashIdx + 1 >= header.length) return null
        val totalStr = header.substring(slashIdx + 1).trim()
        if (totalStr.isEmpty() || totalStr == "*") return null
        return totalStr.toLongOrNull()?.takeIf { it > 0L }
    }

    /**
     * Ookla-style duration-weighted trimmed plateau estimator:
     * Sorts 100ms throughput buckets from lowest to highest, discards the slowest [trimLowFraction]
     * (TCP slow-start & 5G NR-CA SCell activation ramp) and fastest [trimHighFraction] (OS socket
     * buffer bursts), and computes the exact bytes/duration ratio across the steady-state plateau.
     */
    internal fun computeOoklaPlateauMbps(
        slices: List<ThroughputSlice>,
        trimLowFraction: Double = 0.30,
        trimHighFraction: Double = 0.10,
        fallbackBytes: Long = 0L,
        fallbackDurationNs: Long = 0L
    ): Double {
        val valid = slices.filter { it.durationNs >= 35_000_000L && it.bytes >= 0L }
        if (valid.size < 4) {
            if (fallbackBytes <= 0L || fallbackDurationNs <= 0L) return 0.0
            val sec = (fallbackDurationNs / 1_000_000_000.0).coerceAtLeast(0.05)
            return (fallbackBytes * 8.0) / (sec * 1_000_000.0)
        }

        val sorted = valid.sortedBy { it.mbps }
        val totalNs = sorted.sumOf { it.durationNs }.toDouble()
        if (totalNs <= 0.0) return 0.0

        val lowCutNs = totalNs * trimLowFraction.coerceIn(0.0, 0.45)
        val highCutNs = totalNs * (1.0 - trimHighFraction.coerceIn(0.0, 0.30))

        var cursorNs = 0.0
        var keptNs = 0.0
        var keptBytes = 0.0

        for (slice in sorted) {
            val segStart = cursorNs
            val segEnd = cursorNs + slice.durationNs.toDouble()
            cursorNs = segEnd

            val overlapStart = max(segStart, lowCutNs)
            val overlapEnd = min(segEnd, highCutNs)
            if (overlapEnd > overlapStart) {
                val frac = (overlapEnd - overlapStart) / slice.durationNs.toDouble()
                keptNs += (overlapEnd - overlapStart)
                keptBytes += slice.bytes.toDouble() * frac
            }
        }

        if (keptNs <= 10_000_000.0) {
            val rawBytes = sorted.sumOf { it.bytes }
            return (rawBytes * 8.0) / ((totalNs / 1_000_000_000.0) * 1_000_000.0)
        }
        val keptSec = keptNs / 1_000_000_000.0
        return (keptBytes * 8.0) / (keptSec * 1_000_000.0)
    }

    internal fun computeSustainedPeakMbps(slices: List<ThroughputSlice>, steadyMbps: Double): Double {
        val valid = slices.filter { it.durationNs >= 50_000_000L && it.bytes > 0L }.sortedBy { it.mbps }
        if (valid.isEmpty()) return steadyMbps
        val p90Idx = ((valid.size - 1) * 0.88).toInt().coerceIn(0, valid.lastIndex)
        return max(steadyMbps, valid[p90Idx].mbps)
    }

    internal fun computeSteadyStateMbps(
        startNs: Long,
        endNs: Long,
        finalBytes: Long,
        warmupCaptured: Boolean,
        warmupNs: Long,
        warmupBytes: Long
    ): Double {
        if (finalBytes <= 0L) return 0.0
        val safeFinalNs = endNs.coerceAtLeast(startNs + 100_000_000L)
        val postWarmupNs = safeFinalNs - warmupNs
        val postWarmupBytes = finalBytes - warmupBytes
        return if (warmupCaptured && postWarmupNs >= 800_000_000L && postWarmupBytes > 0L) {
            val postWarmupSec = postWarmupNs / 1_000_000_000.0
            (postWarmupBytes * 8.0) / (postWarmupSec * 1_000_000.0)
        } else {
            val totalSec = ((safeFinalNs - startNs) / 1_000_000_000.0).coerceAtLeast(0.1)
            (finalBytes * 8.0) / (totalSec * 1_000_000.0)
        }
    }

    /**
     * Pure, server-confirmed upload throughput estimator driven solely by HTTP 2xx ACK timestamps.
     * Excludes initial TCP slow-start & buffer fill via [anchorMinElapsedNs], computes exact-timestamp
     * 2.0s sliding-window rate samples, trims lowest 20% and highest 10%, and bounds the trimmed mean
     * to <= 1.25x post-anchor aggregate physical throughput.
     */
    internal fun computeConfirmedUploadMbps(
        events: List<UploadAckEvent>,
        phaseStartNs: Long,
        anchorMinElapsedNs: Long = 1_200_000_000L
    ): Double {
        if (events.isEmpty()) return 0.0

        val anchorIdx = events.indexOfFirst { (it.endNs - phaseStartNs) >= anchorMinElapsedNs }
            .let { if (it >= 0) it else 0 }
        val anchor = events[anchorIdx]
        val post = if (anchorIdx + 1 < events.size) {
            events.subList(anchorIdx + 1, events.size)
        } else {
            emptyList()
        }
        val last = events.last()
        val postSpanNs = last.endNs - anchor.endNs
        val postBytes = (last.cumBytes - anchor.cumBytes).coerceAtLeast(0L)
        val aggMbps = if (post.isNotEmpty() && postBytes > 0L) {
            val postSec = (postSpanNs / 1_000_000_000.0).coerceAtLeast(0.1)
            (postBytes * 8.0) / (postSec * 1_000_000.0)
        } else {
            0.0
        }

        val windowSamples = ArrayList<Double>(post.size)
        if (post.isNotEmpty()) {
            var lo = anchorIdx
            for (hi in (anchorIdx + 1)..events.lastIndex) {
                val hiEndNs = events[hi].endNs
                val targetLoEndNs = hiEndNs - 2_000_000_000L
                while (lo + 1 < hi && events[lo + 1].endNs <= targetLoEndNs) {
                    lo++
                }
                val dtSec = (hiEndNs - events[lo].endNs) / 1_000_000_000.0
                val dBytes = events[hi].cumBytes - events[lo].cumBytes
                if (dtSec >= 0.4 && dBytes > 0L) {
                    windowSamples += (dBytes * 8.0) / (dtSec * 1_000_000.0)
                }
            }
        }

        if (windowSamples.size >= 6 && postSpanNs >= 2_500_000_000L) {
            val sorted = windowSamples.sorted()
            val n = sorted.size
            val dropLow = (n * 0.20).toInt()
            val dropHigh = (n * 0.10).toInt()
            val fromIdx = dropLow.coerceIn(0, n - 1)
            val toIdx = (n - dropHigh).coerceIn(fromIdx + 1, n)
            val trimMbps = sorted.subList(fromIdx, toIdx).average()
            return if (aggMbps > 0.0) trimMbps.coerceAtMost(aggMbps * 1.25) else trimMbps
        }

        if (post.isNotEmpty() && postSpanNs >= 1_000_000_000L && aggMbps > 0.0) {
            return aggMbps
        }

        val totalBytes = events.sumOf { it.bytes }
        if (totalBytes <= 0L) return 0.0
        val minStartNs = events.minOf { it.startNs }
        val maxEndNs = events.maxOf { it.endNs }
        val spanSec = ((maxEndNs - minStartNs) / 1_000_000_000.0).coerceAtLeast(0.1)
        return (totalBytes * 8.0) / (spanSec * 1_000_000.0)
    }

    private suspend fun <T> Call.awaitExecute(
        activeCalls: MutableList<Call>,
        onResponseBody: (Response) -> T
    ): T = suspendCancellableCoroutine { cont ->
        activeCalls += this
        cont.invokeOnCancellation {
            runCatching { cancel() }
            activeCalls -= this
        }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                activeCalls -= call
                if (cont.isActive) {
                    cont.resumeWithException(e)
                }
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val result = response.use(onResponseBody)
                    activeCalls -= call
                    if (cont.isActive) {
                        cont.resumeWith(Result.success(result))
                    }
                } catch (t: Throwable) {
                    activeCalls -= call
                    if (cont.isActive) {
                        cont.resumeWithException(t)
                    }
                }
            }
        })
    }

    private fun drainSmallBody(resp: Response, maxDrainBytes: Long = 16_384L) {
        val body = resp.body ?: return
        val len = body.contentLength()
        if (len in 0L..maxDrainBytes) {
            runCatching { body.bytes() }
        } else if (len < 0L) {
            runCatching {
                val ins = body.byteStream()
                val buf = ByteArray(2048)
                var total = 0L
                while (total < maxDrainBytes) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    total += n
                }
            }
        }
    }

    private fun buildProbeRequest(url: String, cleanSpoof: String): Request {
        val isLargeFile = !url.contains("generate_204") &&
            !url.contains("empty.php") &&
            !url.contains("bytes=0") &&
            !url.endsWith("/hello") &&
            !url.contains("/hello?")
        val b = Request.Builder()
            .url(if (url.contains("empty.php")) "$url?r=${System.nanoTime()}" else url)
            .get()
            .header("User-Agent", SPEED_UA)
            .header("Cache-Control", "no-store")
            .header("Accept-Encoding", "identity")
        if (isLargeFile) {
            b.header("Range", "bytes=0-0")
        }
        if (cleanSpoof.isNotEmpty()) {
            b.header("X-Online-Host", cleanSpoof)
            b.header("X-Forwarded-Host", cleanSpoof)
        }
        return b.build()
    }

    /**
     * Races all candidate ping URLs in parallel using fast-fail [probeClient] (2.2s per-candidate timeout),
     * cancels remaining slow stragglers as soon as a < 250ms edge finishes (or <= 800ms after the first
     * valid candidate completes), and measures 5 warm keep-alive RTT samples with 2-failure early abort.
     */
    suspend fun launchPingSamples(
        node: SpeedTestNode,
        activeCalls: MutableList<Call>,
        stopFlag: AtomicBoolean,
        outSamplesMs: MutableList<Double>,
        spoofOnlineHost: String = ""
    ) = withContext(Dispatchers.IO) {
        val cleanSpoof = sanitizeSpoofHostInput(spoofOnlineHost)
        val candidates = if (cleanSpoof.isNotEmpty()) {
            SPOOF_HTTP80_MIRRORS.map { it.url }
        } else {
            node.pingUrls
        }
        if (candidates.isEmpty() || stopFlag.get()) return@withContext

        var raceWinnerRtt = Double.MAX_VALUE
        val bestUrl = coroutineScope {
            val results = Channel<Pair<String, Double>>(capacity = candidates.size)
            val raceJobs = candidates.map { candidate ->
                launch {
                    val rtt = withTimeoutOrNull(2200L) {
                        if (stopFlag.get()) return@withTimeoutOrNull null
                        // 1. Warmup call: establishes DNS + TCP + TLS into probeClient keep-alive pool
                        val warmOk = try {
                            probeClient.newCall(buildProbeRequest(candidate, cleanSpoof))
                                .awaitExecute(activeCalls) { r ->
                                    drainSmallBody(r)
                                    r.code in 200..399
                                }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            false
                        }
                        if (!warmOk || stopFlag.get()) return@withTimeoutOrNull null

                        // 2. Warm keep-alive RTT measurement
                        val t0 = System.nanoTime()
                        val ok = try {
                            probeClient.newCall(buildProbeRequest(candidate, cleanSpoof))
                                .awaitExecute(activeCalls) { r ->
                                    drainSmallBody(r)
                                    r.code in 200..399
                                }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            false
                        }
                        val measured = (System.nanoTime() - t0) / 1_000_000.0
                        if (ok && measured > 0.0 && measured < 10_000.0) measured else null
                    }
                    results.trySend(candidate to (rtt ?: Double.MAX_VALUE))
                }
            }

            var winnerUrl: String? = null
            var winnerRtt = Double.MAX_VALUE
            var firstValidNs = 0L
            var received = 0

            while (received < candidates.size && !stopFlag.get()) {
                val next = if (firstValidNs == 0L) {
                    withTimeoutOrNull(2400L) { results.receive() }
                } else {
                    val elapsedAfterFirstMs = (System.nanoTime() - firstValidNs) / 1_000_000L
                    val remainingMs = 800L - elapsedAfterFirstMs
                    if (remainingMs <= 0L) {
                        null
                    } else {
                        withTimeoutOrNull(remainingMs) { results.receive() }
                    }
                } ?: break

                received++
                val (url, rtt) = next
                if (rtt < 10_000.0) {
                    if (firstValidNs == 0L) {
                        firstValidNs = System.nanoTime()
                    }
                    if (rtt < winnerRtt) {
                        winnerRtt = rtt
                        winnerUrl = url
                    }
                    if (winnerRtt < 250.0) {
                        break
                    }
                }
            }

            raceJobs.forEach { it.cancel() }
            results.close()
            raceWinnerRtt = winnerRtt
            winnerUrl ?: candidates.first()
        }

        if (stopFlag.get()) return@withContext

        // Measure 5 warm keep-alive samples on the winning edge using probeClient; abort early on 2 consecutive failures.
        var consecutiveFailures = 0
        for (i in 0 until 5) {
            if (stopFlag.get()) break
            val rttMs = withTimeoutOrNull(2200L) {
                val t0 = System.nanoTime()
                val ok = try {
                    probeClient.newCall(buildProbeRequest(bestUrl, cleanSpoof))
                        .awaitExecute(activeCalls) { resp ->
                            drainSmallBody(resp)
                            resp.code in 200..399
                        }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    false
                }
                val elapsed = (System.nanoTime() - t0) / 1_000_000.0
                if (ok && elapsed > 0.5) elapsed else null
            }
            if (rttMs != null) {
                consecutiveFailures = 0
                outSamplesMs += rttMs
            } else {
                consecutiveFailures++
                if (consecutiveFailures >= 2) break
            }
        }
        if (outSamplesMs.isEmpty() && raceWinnerRtt > 0.5 && raceWinnerRtt < 10_000.0) {
            outSamplesMs += raceWinnerRtt
        }
    }

    /**
     * Races candidate download mirrors with a fast 256 KB burst over [probeClient] (2.2s timeout),
     * scoring true end-to-end throughput including TTFB, clamping [DownloadMirror.maxRangeEndByte]
     * from `Content-Range` to prevent HTTP 416 errors, and keeping only fast healthy mirrors
     * (`score >= bestScore * 0.30` and `score > 2.0 Mbps`).
     */
    private suspend fun selectActiveDownloadPlan(
        mirrors: List<DownloadMirror>,
        cleanSpoofHost: String,
        streamCount: Int,
        activeCalls: MutableList<Call>,
        stopFlag: AtomicBoolean
    ): List<DownloadMirror> = coroutineScope {
        if (mirrors.isEmpty()) return@coroutineScope emptyList()
        if (mirrors.size == 1 && !mirrors.first().useRangeHeader) {
            return@coroutineScope List(streamCount) { mirrors.first() }
        }

        val probeScores = mirrors.map { mirror ->
            async {
                if (stopFlag.get()) return@async mirror to 0.0
                withTimeoutOrNull(2200L) {
                    val reqBuilder = Request.Builder()
                        .url(mirror.url)
                        .get()
                        .header("User-Agent", SPEED_UA)
                        .header("Accept-Encoding", "identity")
                        .header("Cache-Control", "no-store")
                    if (mirror.useRangeHeader) {
                        reqBuilder.header("Range", "bytes=0-262143") // 256 KB burst probe
                    }
                    if (cleanSpoofHost.isNotEmpty()) {
                        reqBuilder.header("X-Online-Host", cleanSpoofHost)
                        reqBuilder.header("X-Forwarded-Host", cleanSpoofHost)
                    }
                    val call = probeClient.newCall(reqBuilder.build())
                    val t0 = System.nanoTime()
                    try {
                        call.awaitExecute(activeCalls) { resp ->
                            if (resp.code !in 200..299) {
                                return@awaitExecute mirror to 0.0
                            }
                            val serverTotalLen = parseContentRangeTotalLength(resp.header("Content-Range"))
                                ?: if (resp.code == 200) resp.body?.contentLength()?.takeIf { it > 0L } else null
                            val clampedMirror = if (serverTotalLen != null && serverTotalLen > 1L) {
                                mirror.copy(maxRangeEndByte = minOf(mirror.maxRangeEndByte, serverTotalLen - 1L))
                            } else {
                                mirror
                            }
                            val ins = resp.body?.byteStream() ?: return@awaitExecute clampedMirror to 0.0
                            val buf = ByteArray(32 * 1024)
                            var bytes = 0L
                            while (!stopFlag.get() && bytes < 262_144L) {
                                val n = ins.read(buf)
                                if (n <= 0) break
                                bytes += n
                            }
                            val dtNs = (System.nanoTime() - t0).coerceAtLeast(1_000_000L)
                            val scoreMbps = if (bytes > 16_384L) {
                                (bytes * 8.0) / ((dtNs / 1_000_000_000.0) * 1_000_000.0)
                            } else {
                                0.0
                            }
                            clampedMirror to scoreMbps
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        mirror to 0.0
                    }
                } ?: (mirror to 0.0)
            }
        }.awaitAll().sortedByDescending { it.second }

        val bestScore = probeScores.firstOrNull()?.second ?: 0.0
        val aliveMirrors = if (bestScore > 2.0) {
            probeScores
                .filter { it.second > 2.0 && it.second >= bestScore * 0.30 }
                .map { it.first }
        } else {
            probeScores
                .filter { it.second > 0.0 }
                .map { it.first }
        }
        if (aliveMirrors.isEmpty()) {
            val fallback = probeScores.map { it.first }
            return@coroutineScope List(streamCount) { fallback[it % fallback.size] }
        }
        List(streamCount) { idx -> aliveMirrors[idx % aliveMirrors.size] }
    }

    suspend fun runDownloadPhase(
        node: SpeedTestNode,
        maxBytes: Long,
        isUnlimited: Boolean,
        spoofOnlineHost: String = "",
        counter: AtomicLong,
        stopFlag: AtomicBoolean,
        activeCalls: MutableList<Call>,
        onTick: (instMbps: Double, fraction: Float) -> Unit
    ): PhaseBenchmarkResult = withContext(Dispatchers.IO) {
        val cleanSpoofHost = sanitizeSpoofHostInput(spoofOnlineHost)
        val candidateMirrors = if (cleanSpoofHost.isNotEmpty()) SPOOF_HTTP80_MIRRORS else node.downloadMirrors
        val streamCount = when {
            !isUnlimited && maxBytes <= 20L * 1024 * 1024 -> 6
            !isUnlimited && maxBytes <= 65L * 1024 * 1024 -> 8
            else -> 12
        }

        val streamPlan = selectActiveDownloadPlan(
            mirrors = candidateMirrors,
            cleanSpoofHost = cleanSpoofHost,
            streamCount = streamCount,
            activeCalls = activeCalls,
            stopFlag = stopFlag
        )
        if (stopFlag.get() || streamPlan.isEmpty()) return@withContext PhaseBenchmarkResult(0.0, 0.0)

        val durationMs = if (isUnlimited) 8_500L else 6_500L
        val phaseLaunchNs = System.nanoTime()
        val firstByteNs = AtomicLong(0L)
        val phaseDone = AtomicBoolean(false)
        val endBytes = AtomicLong(0L)
        val endNs = AtomicLong(phaseLaunchNs)
        val observedWindowPeakRef = AtomicReference(0.0)
        val phaseCalls = Collections.synchronizedList(mutableListOf<Call>())
        val slices = Collections.synchronizedList(mutableListOf<ThroughputSlice>())

        fun finishPhase() {
            if (phaseDone.compareAndSet(false, true)) {
                endBytes.set(counter.get())
                endNs.set(System.nanoTime())
                synchronized(phaseCalls) {
                    phaseCalls.forEach { runCatching { it.cancel() } }
                    phaseCalls.clear()
                }
            }
        }

        val samplerJob = launch(Dispatchers.Default) {
            var prevBytes = 0L
            var prevNs = 0L
            var smoothMbps = 0.0
            while (isActive && !phaseDone.get() && !stopFlag.get()) {
                delay(100L)
                val anchorNs = firstByteNs.get()
                if (anchorNs == 0L) continue
                if (prevNs == 0L) {
                    prevNs = anchorNs
                    prevBytes = 0L
                }
                val curBytes = counter.get()
                val nowNs = System.nanoTime()
                val dtNs = nowNs - prevNs
                if (dtNs >= 40_000_000L && !phaseDone.get()) {
                    val deltaBytes = (curBytes - prevBytes).coerceAtLeast(0L)
                    val slice = ThroughputSlice(durationNs = dtNs, bytes = deltaBytes)
                    slices += slice
                    prevBytes = curBytes
                    prevNs = nowNs

                    var w1Bytes = 0L
                    var w1Ns = 0L
                    var w05Bytes = 0L
                    var w05Ns = 0L
                    synchronized(slices) {
                        var count = 0
                        for (i in slices.lastIndex downTo 0) {
                            val s = slices[i]
                            if (count < 10 && w1Ns < 1_050_000_000L) {
                                w1Bytes += s.bytes
                                w1Ns += s.durationNs
                                count++
                            }
                            if (w05Ns < 550_000_000L) {
                                w05Bytes += s.bytes
                                w05Ns += s.durationNs
                            }
                            if (count >= 10 && w05Ns >= 550_000_000L) break
                        }
                    }

                    val recent1sWindow = if (w1Ns >= 40_000_000L) {
                        (w1Bytes * 8.0) / ((w1Ns / 1_000_000_000.0) * 1_000_000.0)
                    } else {
                        slice.mbps
                    }
                    val targetDisplay = slice.mbps * 0.35 + recent1sWindow * 0.65
                    smoothMbps = if (smoothMbps <= 0.0) targetDisplay else (smoothMbps * 0.40 + targetDisplay * 0.60)

                    if (w05Ns >= 500_000_000L) {
                        val win05Mbps = (w05Bytes * 8.0) / ((w05Ns / 1_000_000_000.0) * 1_000_000.0)
                        val candidatePeak = maxOf(win05Mbps, recent1sWindow, smoothMbps)
                        observedWindowPeakRef.accumulateAndGet(candidatePeak) { cur, v -> max(cur, v) }
                    }

                    val activeElapsedMs = (nowNs - anchorNs) / 1_000_000.0
                    val timeFrac = (activeElapsedMs / durationMs).toFloat()
                    val byteFrac = if (isUnlimited) 0f else (curBytes.toFloat() / maxBytes.toFloat())
                    withContext(Dispatchers.Main) {
                        onTick(smoothMbps.coerceAtLeast(0.0), maxOf(timeFrac, byteFrac).coerceIn(0f, 1f))
                    }
                }
            }
        }

        val watchdogJob = launch {
            while (isActive && !phaseDone.get()) {
                val anchor = firstByteNs.get()
                val activeElapsedMs = if (anchor > 0L) (System.nanoTime() - anchor) / 1_000_000L else 0L
                val wallElapsedMs = (System.nanoTime() - phaseLaunchNs) / 1_000_000L
                if (stopFlag.get() ||
                    counter.get() >= maxBytes ||
                    activeElapsedMs >= durationMs ||
                    wallElapsedMs >= durationMs + 3_500L
                ) {
                    finishPhase()
                    break
                }
                delay(40L)
            }
        }

        val rangeSliceBytes = when {
            !isUnlimited && maxBytes <= 20L * 1024 * 1024 -> 4L * 1024 * 1024
            !isUnlimited && maxBytes <= 65L * 1024 * 1024 -> 12L * 1024 * 1024
            else -> 48L * 1024 * 1024
        }

        coroutineScope {
            streamPlan.forEachIndexed { streamIdx, mirror ->
                launch {
                    val buf = ByteArray(128 * 1024)
                    var iter = 0
                    while (!phaseDone.get() && !stopFlag.get() && counter.get() < maxBytes) {
                        val url = if (!mirror.useRangeHeader) {
                            val sep = if (mirror.url.contains('?')) "&" else "?"
                            "${mirror.url}${sep}s=$streamIdx&i=$iter&t=${System.nanoTime()}"
                        } else {
                            mirror.url
                        }
                        val reqBuilder = Request.Builder()
                            .url(url)
                            .get()
                            .header("User-Agent", SPEED_UA)
                            .header("Accept-Encoding", "identity")
                            .header("Cache-Control", "no-store")
                        if (cleanSpoofHost.isNotEmpty()) {
                            reqBuilder.header("X-Online-Host", cleanSpoofHost)
                            reqBuilder.header("X-Forwarded-Host", cleanSpoofHost)
                        }
                        if (mirror.useRangeHeader) {
                            val maxEnd = mirror.maxRangeEndByte.coerceAtLeast(65_535L)
                            val effSlice = minOf(
                                rangeSliceBytes,
                                maxOf(262_144L, maxEnd * 3L / 4L)
                            ).coerceAtMost(maxEnd + 1L)
                            val maxStart = (maxEnd - effSlice + 1L).coerceAtLeast(1L)
                            val rangeStart = ((streamIdx * 6_291_456L) + (iter * streamCount * 4_194_304L)) % maxStart
                            val rangeEnd = minOf(rangeStart + effSlice - 1L, maxEnd)
                            reqBuilder.header("Range", "bytes=$rangeStart-$rangeEnd")
                        }
                        val builtReq = runCatching { reqBuilder.build() }.getOrNull() ?: break
                        val call = benchmarkClient.newCall(builtReq)
                        val registered = synchronized(phaseCalls) {
                            if (phaseDone.get() || stopFlag.get()) {
                                false
                            } else {
                                phaseCalls += call
                                true
                            }
                        }
                        if (!registered) break
                        activeCalls += call
                        var requestOk = false
                        try {
                            call.execute().use { resp ->
                                if (resp.code !in 200..299) {
                                    resp.body?.close()
                                    return@use
                                }
                                requestOk = true
                                val stream = resp.body?.byteStream() ?: return@use
                                while (!phaseDone.get() && !stopFlag.get() && counter.get() < maxBytes) {
                                    val n = stream.read(buf)
                                    if (n <= 0) break
                                    if (firstByteNs.get() == 0L) {
                                        firstByteNs.compareAndSet(0L, System.nanoTime())
                                    }
                                    val total = counter.addAndGet(n.toLong())
                                    if (total >= maxBytes) {
                                        finishPhase()
                                        break
                                    }
                                }
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            requestOk = false
                        } finally {
                            synchronized(phaseCalls) { phaseCalls -= call }
                            activeCalls -= call
                        }
                        if (!requestOk && !phaseDone.get() && !stopFlag.get()) {
                            delay(180L)
                        }
                        iter++
                    }
                }
            }
        }

        finishPhase()
        watchdogJob.cancel()
        samplerJob.cancel()

        val finalBytes = if (endBytes.get() > 0L) endBytes.get() else counter.get()
        val anchor = firstByteNs.get().takeIf { it > 0L } ?: phaseLaunchNs
        val activeDurationNs = (endNs.get() - anchor).coerceAtLeast(50_000_000L)
        val snapshotSlices = synchronized(slices) { ArrayList(slices) }
        val steady = computeOoklaPlateauMbps(
            slices = snapshotSlices,
            trimLowFraction = 0.30,
            trimHighFraction = 0.10,
            fallbackBytes = finalBytes,
            fallbackDurationNs = activeDurationNs
        )
        val sustainedP90 = computeSustainedPeakMbps(snapshotSlices, steady)
        val observedWindowPeakMbps = observedWindowPeakRef.get()
        val peak = maxOf(steady, sustainedP90, observedWindowPeakMbps)
        PhaseBenchmarkResult(steadyMbps = steady, peakMbps = peak)
    }

    /**
     * Selects up to 2 fast healthy upload endpoints (within 45% of the fastest probed server) and
     * stripes [streamCount] connections evenly across them so no single server's per-IP rate shaper
     * caps multi-stream 5G/Wi-Fi uplink while slow/congested mirrors are excluded.
     */
    internal fun buildUploadStreamPlan(
        scoredAlive: List<Pair<String, Double>>,
        streamCount: Int,
        fallbackUrl: String
    ): List<String> {
        val sorted = scoredAlive.filter { it.second > 0.25 }.sortedByDescending { it.second }
        if (sorted.isEmpty()) return List(streamCount.coerceAtLeast(1)) { fallbackUrl }
        val topScore = sorted.first().second
        // Keep up to 2 healthy servers within 25% of top probe score so a single cold-start RTT
        // difference on a 256 KB probe does not discard a fast 5G node, while genuinely slow mirrors are dropped.
        val chosen = sorted
            .filter { it.second >= topScore * 0.25 }
            .take(2)
            .map { it.first }
            .ifEmpty { listOf(sorted.first().first) }
        return List(streamCount.coerceAtLeast(1)) { idx -> chosen[idx % chosen.size] }
    }

    /**
     * Retained for backwards-compatibility with existing tests; live upload measurement now uses
     * strictly server-confirmed HTTP 2xx ACK events instead of kernel wire counters.
     */
    internal fun guardWireUploadMbps(
        wireMbps: Double,
        totalWireNetBytes: Long,
        appWrittenBytes: Long
    ): Double {
        if (wireMbps <= 0.0) return 0.0
        if (appWrittenBytes <= 0L || totalWireNetBytes <= 0L) return wireMbps
        val maxPlausibleWireBytes = (appWrittenBytes * 1.25).toLong()
        return if (totalWireNetBytes > maxPlausibleWireBytes) {
            val scale = (appWrittenBytes.toDouble() / totalWireNetBytes.toDouble()).coerceIn(0.45, 1.0)
            wireMbps * scale
        } else {
            wireMbps
        }
    }

    private fun buildUploadUrlWithTag(baseUrl: String, streamIdx: Int, iter: Int): String {
        val sep = if (baseUrl.contains('?')) "&" else "?"
        return "${baseUrl}${sep}s=$streamIdx&i=$iter&r=${System.nanoTime()}"
    }

    /**
     * Uses 8 concurrent HTTP/1.1 Keep-Alive streams on standard/high-quota runs (4 on small 15 MB
     * upload caps) so cold-start single-stream probe slow-start never starves 5G/Wi-Fi uplink.
     */
    private fun computeTargetUploadWorkers(
        @Suppress("UNUSED_PARAMETER") probeMbps: Double,
        maxBytes: Long,
        isUnlimited: Boolean
    ): Int {
        return when {
            !isUnlimited && maxBytes <= 20L * 1024 * 1024 -> 4
            else -> 8
        }
    }

    private suspend fun probeUploadCandidates(
        candidates: List<String>,
        activeCalls: MutableList<Call>,
        stopFlag: AtomicBoolean
    ): List<Pair<String, Double>> = coroutineScope {
        val octets = "application/octet-stream".toMediaType()
        val probeBytes = 262_144
        val payload = UPLOAD_PAYLOAD_4M
        candidates.map { url ->
            async {
                if (stopFlag.get()) return@async url to 0.0
                val scoreMbps = withTimeoutOrNull(2500L) {
                    val targetUrl = buildUploadUrlWithTag(url, streamIdx = 99, iter = 0)
                    val req = Request.Builder()
                        .url(targetUrl)
                        .post(object : RequestBody() {
                            override fun contentType() = octets
                            override fun contentLength(): Long = probeBytes.toLong()
                            override fun writeTo(sink: BufferedSink) {
                                sink.write(payload, 0, probeBytes)
                            }
                        })
                        .header("User-Agent", SPEED_UA)
                        .header("Cache-Control", "no-store")
                        .build()
                    val t0 = System.nanoTime()
                    val ok = try {
                        probeClient.newCall(req).awaitExecute(activeCalls) { resp ->
                            drainSmallBody(resp, maxDrainBytes = 65_536L)
                            resp.code in 200..299
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        false
                    }
                    val dtNs = (System.nanoTime() - t0).coerceAtLeast(1_000_000L)
                    if (ok) {
                        (probeBytes * 8.0) / ((dtNs / 1_000_000_000.0) * 1_000_000.0)
                    } else {
                        0.0
                    }
                } ?: 0.0
                url to scoreMbps
            }
        }.awaitAll()
    }

    private suspend fun selectActiveUploadPlan(
        node: SpeedTestNode,
        maxBytes: Long,
        isUnlimited: Boolean,
        activeCalls: MutableList<Call>,
        stopFlag: AtomicBoolean
    ): Pair<List<String>, Double> = withContext(Dispatchers.IO) {
        val primaryScores = probeUploadCandidates(node.uploadUrls, activeCalls, stopFlag)
        val primaryAlive = primaryScores.filter { it.second > 0.0 }
        if (primaryAlive.isNotEmpty()) {
            val probeMbps = primaryAlive.maxOf { it.second }
            val targetWorkers = computeTargetUploadWorkers(probeMbps, maxBytes, isUnlimited)
            val fallbackBest = primaryAlive.maxBy { it.second }.first
            val plan = buildUploadStreamPlan(primaryAlive, targetWorkers, fallbackBest)
            return@withContext plan to probeMbps
        }

        if (node.fallbackUploadUrls.isNotEmpty() && !stopFlag.get()) {
            val fallbackScores = probeUploadCandidates(node.fallbackUploadUrls, activeCalls, stopFlag)
            val fallbackAlive = fallbackScores.filter { it.second > 0.0 }
            if (fallbackAlive.isNotEmpty()) {
                val probeMbps = fallbackAlive.maxOf { it.second }
                val targetWorkers = computeTargetUploadWorkers(probeMbps, maxBytes, isUnlimited)
                val fallbackBest = fallbackAlive.maxBy { it.second }.first
                val plan = buildUploadStreamPlan(fallbackAlive, targetWorkers, fallbackBest)
                return@withContext plan to probeMbps
            }
        }

        val defaultUrl = node.fallbackUploadUrls.firstOrNull() ?: node.uploadUrls.first()
        val fallbackWorkers = computeTargetUploadWorkers(0.0, maxBytes, isUnlimited)
        List(fallbackWorkers) { defaultUrl } to 0.0
    }

    suspend fun runUploadPhase(
        node: SpeedTestNode,
        maxBytes: Long,
        isUnlimited: Boolean,
        upCounter: AtomicLong,
        stopFlag: AtomicBoolean,
        activeCalls: MutableList<Call>,
        onTick: (instMbps: Double, fraction: Float) -> Unit
    ): Double = withContext(Dispatchers.IO) {
        val (streamPlan, probeMbps) = selectActiveUploadPlan(
            node = node,
            maxBytes = maxBytes,
            isUnlimited = isUnlimited,
            activeCalls = activeCalls,
            stopFlag = stopFlag
        )
        if (stopFlag.get() || streamPlan.isEmpty()) return@withContext 0.0

        val aliveUrls = streamPlan.distinct()
        // Start at 512 KiB (1 MiB when probe is already fast) so 8 staggered workers saturate 5G/Wi-Fi
        // immediately without getting stuck at 128 KiB tiny-chunk RTT stalls; slow links step down naturally.
        val initialRung = when {
            probeMbps >= 20.0 -> 3 // 1 MiB
            else -> 2 // 512 KiB
        }

        val launchDurationMs = if (isUnlimited) 8_000L else 6_000L
        val hardDeadlineMs = launchDurationMs + 1_800L
        val octetsType = "application/octet-stream".toMediaType()
        val payload = UPLOAD_PAYLOAD_4M

        val phaseStartNs = System.nanoTime()
        val stopLaunching = AtomicBoolean(false)
        val phaseDone = AtomicBoolean(false)
        val workersFinished = AtomicBoolean(false)
        val reservedBytes = AtomicLong(0L)
        val confirmedBytes = AtomicLong(0L)
        val phaseCalls = Collections.synchronizedList(mutableListOf<Call>())
        val ackEvents = ArrayList<UploadAckEvent>(64)

        fun finishPhase() {
            if (phaseDone.compareAndSet(false, true)) {
                stopLaunching.set(true)
                upCounter.set(confirmedBytes.get())
                synchronized(phaseCalls) {
                    phaseCalls.forEach { runCatching { it.cancel() } }
                    phaseCalls.clear()
                }
            }
        }

        fun allocateChunkBytes(requested: Long): Long {
            if (isUnlimited) return requested
            while (true) {
                val cur = reservedBytes.get()
                val rem = maxBytes - cur
                if (rem <= 0L) return 0L
                if (rem < 65_536L && cur > 0L) return 0L
                val take = minOf(requested, rem)
                if (reservedBytes.compareAndSet(cur, cur + take)) return take
            }
        }

        fun refundChunkBytes(amount: Long) {
            if (isUnlimited || amount <= 0L) return
            while (true) {
                val cur = reservedBytes.get()
                val next = (cur - amount).coerceAtLeast(0L)
                if (reservedBytes.compareAndSet(cur, next)) break
            }
        }

        val samplerJob = launch(Dispatchers.Default) {
            var smoothMbps = 0.0
            while (isActive && !phaseDone.get() && !stopFlag.get()) {
                delay(200L)
                if (phaseDone.get() || stopFlag.get()) break
                val nowNs = System.nanoTime()
                val elapsedMs = (nowNs - phaseStartNs) / 1_000_000.0
                val snapshot = synchronized(ackEvents) { ArrayList(ackEvents) }

                val instantMbps = when {
                    snapshot.isEmpty() -> 0.0
                    snapshot.size == 1 -> {
                        val e = snapshot[0]
                        val durSec = ((e.endNs - e.startNs) / 1_000_000_000.0).coerceAtLeast(0.05)
                        (e.bytes * 8.0) / (durSec * 1_000_000.0)
                    }
                    else -> {
                        val last = snapshot.last()
                        val cutoffNs = last.endNs - 2_000_000_000L
                        var loIdx = 0
                        for (i in snapshot.lastIndex - 1 downTo 0) {
                            if (snapshot[i].endNs <= cutoffNs) {
                                loIdx = i
                                break
                            }
                        }
                        val lo = snapshot[loIdx]
                        val dtSec = (last.endNs - lo.endNs) / 1_000_000_000.0
                        val dBytes = last.cumBytes - lo.cumBytes
                        if (dtSec >= 0.15 && dBytes > 0L) {
                            (dBytes * 8.0) / (dtSec * 1_000_000.0)
                        } else {
                            val minStart = snapshot.minOf { it.startNs }
                            val spanSec = ((last.endNs - minStart) / 1_000_000_000.0).coerceAtLeast(0.1)
                            (last.cumBytes * 8.0) / (spanSec * 1_000_000.0)
                        }
                    }
                }

                if (instantMbps > 0.0) {
                    smoothMbps = if (smoothMbps <= 0.0) {
                        instantMbps
                    } else {
                        0.35 * instantMbps + 0.65 * smoothMbps
                    }
                }

                val confirmedSoFar = confirmedBytes.get()
                val timeFrac = (elapsedMs / launchDurationMs).toFloat()
                val byteFrac = if (isUnlimited) 0f else (confirmedSoFar.toFloat() / maxBytes.toFloat())
                withContext(Dispatchers.Main) {
                    onTick(smoothMbps.coerceAtLeast(0.0), maxOf(timeFrac, byteFrac).coerceIn(0f, 1f))
                }
            }
        }

        val watchdogJob = launch {
            while (isActive && !phaseDone.get()) {
                val elapsedMs = (System.nanoTime() - phaseStartNs) / 1_000_000L
                if (stopFlag.get() || workersFinished.get() || elapsedMs >= hardDeadlineMs) {
                    finishPhase()
                    break
                }
                if (elapsedMs >= launchDurationMs || (!isUnlimited && confirmedBytes.get() >= maxBytes)) {
                    stopLaunching.set(true)
                }
                delay(40L)
            }
        }

        coroutineScope {
            streamPlan.forEachIndexed { streamIdx, initialUrl ->
                launch {
                    if (streamIdx > 0) {
                        delay(streamIdx * 90L)
                    }
                    var rung = initialRung
                    var urlIdx = aliveUrls.indexOf(initialUrl).coerceAtLeast(0)
                    var currentUrl = aliveUrls[urlIdx]
                    var consecutiveUrlFailures = 0
                    var totalConsecutiveFailures = 0
                    var iter = 0
                    val drainBuf = ByteArray(4096)

                    while (!stopLaunching.get() && !phaseDone.get() && !stopFlag.get()) {
                        val requestedBytes = UPLOAD_CHUNK_LADDER[rung]
                        val chunkSize = allocateChunkBytes(requestedBytes)
                        if (chunkSize <= 0L) break

                        val targetUrl = buildUploadUrlWithTag(currentUrl, streamIdx, iter)
                        val body = object : RequestBody() {
                            override fun contentType() = octetsType
                            override fun contentLength(): Long = chunkSize
                            override fun writeTo(sink: BufferedSink) {
                                var sent = 0L
                                while (sent < chunkSize) {
                                    if (phaseDone.get() || stopFlag.get()) {
                                        throw IOException("Upload phase cancelled")
                                    }
                                    val offset = (sent % payload.size).toInt()
                                    val step = minOf(65_536L, chunkSize - sent, (payload.size - offset).toLong()).toInt()
                                    if (step <= 0) break
                                    sink.write(payload, offset, step)
                                    sent += step
                                }
                            }
                        }

                        val req = Request.Builder()
                            .url(targetUrl)
                            .post(body)
                            .header("User-Agent", SPEED_UA)
                            .header("Cache-Control", "no-store")
                            .build()
                        val call = uploadClient.newCall(req)
                        val registered = synchronized(phaseCalls) {
                            if (phaseDone.get() || stopFlag.get()) {
                                false
                            } else {
                                phaseCalls += call
                                true
                            }
                        }
                        if (!registered) {
                            refundChunkBytes(chunkSize)
                            break
                        }
                        activeCalls += call

                        val tStart = System.nanoTime()
                        var confirmed = false
                        try {
                            call.execute().use { resp ->
                                runCatching {
                                    val ins = resp.body?.byteStream()
                                    if (ins != null) {
                                        while (!phaseDone.get() && !stopFlag.get()) {
                                            if (ins.read(drainBuf) <= 0) break
                                        }
                                    }
                                }
                                confirmed = resp.code in 200..299
                            }
                        } catch (ce: CancellationException) {
                            refundChunkBytes(chunkSize)
                            throw ce
                        } catch (_: Throwable) {
                            confirmed = false
                        } finally {
                            synchronized(phaseCalls) { phaseCalls -= call }
                            activeCalls -= call
                        }

                        if (confirmed) {
                            consecutiveUrlFailures = 0
                            totalConsecutiveFailures = 0
                            var tEnd = 0L
                            synchronized(ackEvents) {
                                tEnd = System.nanoTime()
                                val cum = confirmedBytes.addAndGet(chunkSize)
                                ackEvents.add(
                                    UploadAckEvent(
                                        startNs = tStart,
                                        endNs = tEnd,
                                        bytes = chunkSize,
                                        cumBytes = cum
                                    )
                                )
                                upCounter.set(cum)
                            }
                            val durMs = (tEnd - tStart) / 1_000_000L
                            // Target ~650-2000 ms per chunk across 8 parallel workers (96-99% duty cycle)
                            if (durMs < 650L && rung < UPLOAD_CHUNK_LADDER.lastIndex) {
                                rung++
                            } else if (durMs > 2200L && rung > 0) {
                                rung--
                            }
                        } else {
                            refundChunkBytes(chunkSize)
                            if (phaseDone.get() || stopFlag.get()) break
                            consecutiveUrlFailures++
                            totalConsecutiveFailures++
                            if (totalConsecutiveFailures >= 5) break
                            if (consecutiveUrlFailures >= 3 && aliveUrls.size > 1) {
                                urlIdx = (urlIdx + 1) % aliveUrls.size
                                currentUrl = aliveUrls[urlIdx]
                                consecutiveUrlFailures = 0
                            }
                            delay(200L)
                        }
                        iter++
                    }
                }
            }
        }

        workersFinished.set(true)
        stopLaunching.set(true)
        finishPhase()
        watchdogJob.cancel()
        samplerJob.cancel()

        val finalEvents = synchronized(ackEvents) { ArrayList(ackEvents) }
        upCounter.set(confirmedBytes.get())
        computeConfirmedUploadMbps(
            events = finalEvents,
            phaseStartNs = phaseStartNs
        )
    }
}
