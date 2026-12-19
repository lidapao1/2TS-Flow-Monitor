package com.iosflow.monitor.network

import com.iosflow.monitor.model.Carrier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class SpeedTestNode(
    val label: String,
    val subtitle: String,
    val pingUrl: String,
    val downloadUrl: String,
    val uploadUrl: String,
    val useRangeHeader: Boolean,
    val maxRangeEndByte: Long
)

data class QuotaPreset(
    val label: String,
    val maxDownloadBytes: Long,
    val maxUploadBytes: Long,
    val isUnlimited: Boolean = false
)

enum class SpeedStage(val label: String) {
    IDLE("就绪 · 点击底部开始测速"),
    PING("正在测量延迟与抖动..."),
    DOWNLOAD("正在多线程测速下行..."),
    UPLOAD("正在多线程测速上行..."),
    DONE("测速完成"),
    STOPPED("测速已停止"),
    ERROR("测速失败")
}

/**
 * Multi-stream steady-state HTTP throughput & free-flow spoof benchmark engine.
 * Extracted from SpeedTestSheet so networking, byte budgeting, and warmup windowing stay decoupled from UI.
 */
object SpeedBenchmarkEngine {

    private const val SPEED_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"

    val SPEED_NODES = listOf(
        SpeedTestNode(
            label = "国内直连",
            subtitle = "小米国内 CDN · 纯直连测试真实 5G/宽带速率",
            pingUrl = "https://connect.rom.miui.com/generate_204",
            downloadUrl = "https://f1.market.xiaomi.com/download/AppStore/0b8b552a1df0a8bc417a5afae3a26b2fb1342a909/com.xiaomi.shop.apk",
            uploadUrl = "https://ug.baidu.com/mcp/pc/pcsearch",
            useRangeHeader = true,
            maxRangeEndByte = 41_943_039L
        ),
        SpeedTestNode(
            label = "腾讯系",
            subtitle = "腾讯国内 CDN · 验证腾讯系定向免流速率与跳点",
            pingUrl = "https://connect.rom.miui.com/generate_204",
            downloadUrl = "https://dldir1.qq.com/weixin/Windows/WeChatSetup.exe",
            uploadUrl = "https://cgi.connect.qq.com/qqconnectwebsite/v3/info",
            useRangeHeader = true,
            maxRangeEndByte = 104_857_599L
        ),
        SpeedTestNode(
            label = "阿里系",
            subtitle = "阿里云国内开源镜像 · 验证阿里系定向速率与跳点",
            pingUrl = "https://mirrors.aliyun.com/",
            downloadUrl = "https://mirrors.aliyun.com/ubuntu/ls-lR.gz",
            uploadUrl = "https://ug.baidu.com/mcp/pc/pcsearch",
            useRangeHeader = true,
            maxRangeEndByte = 38_000_000L
        ),
        SpeedTestNode(
            label = "国际CF",
            subtitle = "Cloudflare 全球边缘 · 测试海外代理节点速率",
            pingUrl = "https://cp.cloudflare.com/generate_204",
            downloadUrl = "https://speed.cloudflare.com/__down?bytes=15000000",
            uploadUrl = "https://speed.cloudflare.com/__up",
            useRangeHeader = false,
            maxRangeEndByte = 14_999_999L
        )
    )

    val QUOTA_PRESETS = listOf(
        QuotaPreset("验跳10M", maxDownloadBytes = 10L * 1024 * 1024, maxUploadBytes = 0L),
        QuotaPreset("省流25M", maxDownloadBytes = 20L * 1024 * 1024, maxUploadBytes = 6L * 1024 * 1024),
        QuotaPreset("标准80M", maxDownloadBytes = 64L * 1024 * 1024, maxUploadBytes = 16L * 1024 * 1024),
        QuotaPreset("极速200M", maxDownloadBytes = 160L * 1024 * 1024, maxUploadBytes = 40L * 1024 * 1024),
        QuotaPreset("无上限", maxDownloadBytes = Long.MAX_VALUE / 4, maxUploadBytes = Long.MAX_VALUE / 4, isUnlimited = true)
    )

    private val UPLOAD_CHUNK_16K: ByteArray by lazy {
        ByteArray(16 * 1024) { ((it * 31 + 17) and 0xFF).toByte() }
    }

    private val benchmarkClient: OkHttpClient
        get() = HttpClientProvider.derivedClient("speed_benchmark_8s") {
            callTimeout(0, TimeUnit.SECONDS)
            connectTimeout(8, TimeUnit.SECONDS)
            readTimeout(8, TimeUnit.SECONDS)
            writeTimeout(8, TimeUnit.SECONDS)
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

    suspend fun launchPingSamples(
        url: String,
        activeCalls: MutableList<Call>,
        stopFlag: AtomicBoolean,
        outSamplesMs: MutableList<Double>,
        spoofOnlineHost: String = ""
    ) = withContext(Dispatchers.IO) {
        val cleanSpoof = sanitizeSpoofHostInput(spoofOnlineHost)
        val effectivePingUrl = if (cleanSpoof.isNotEmpty()) "http://mirrors.aliyun.com/" else url
        for (i in 0 until 7) {
            if (stopFlag.get()) break
            val reqBuilder = Request.Builder()
                .url(effectivePingUrl)
                .get()
                .header("User-Agent", SPEED_UA)
                .header("Cache-Control", "no-store")
            if (cleanSpoof.isNotEmpty()) {
                reqBuilder.header("X-Online-Host", cleanSpoof)
                reqBuilder.header("X-Forwarded-Host", cleanSpoof)
            }
            val req = reqBuilder.build()
            val call = benchmarkClient.newCall(req)
            activeCalls += call
            val t0 = System.nanoTime()
            val ok = runCatching {
                call.execute().use { resp ->
                    resp.body?.close()
                    resp.code in 200..399
                }
            }.getOrDefault(false)
            activeCalls -= call
            val rttMs = (System.nanoTime() - t0) / 1_000_000.0
            if (i > 0 && ok) {
                outSamplesMs += rttMs
            }
        }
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
    ): Double = withContext(Dispatchers.IO) {
        val startNs = System.nanoTime()
        val durationMs = if (isUnlimited) 12_000L else 5500L
        val warmupThresholdNs = 700_000_000L

        val phaseDone = AtomicBoolean(false)
        val warmupCaptured = AtomicBoolean(false)
        val warmupBytes = AtomicLong(0L)
        val warmupNs = AtomicLong(startNs)
        val endBytes = AtomicLong(0L)
        val endNs = AtomicLong(startNs)
        val phaseCalls = Collections.synchronizedList(mutableListOf<Call>())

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

        val samplerJob = launch(Dispatchers.Main) {
            var prevBytes = 0L
            var prevNs = startNs
            var emaMbps = 0.0
            while (isActive && !phaseDone.get() && !stopFlag.get()) {
                delay(150L)
                val curBytes = counter.get()
                val nowNs = System.nanoTime()
                if (!warmupCaptured.get() && (nowNs - startNs) >= warmupThresholdNs) {
                    if (warmupCaptured.compareAndSet(false, true)) {
                        warmupBytes.set(curBytes)
                        warmupNs.set(nowNs)
                    }
                }
                val dtSec = ((nowNs - prevNs) / 1_000_000_000.0).coerceAtLeast(0.05)
                val instMbps = ((curBytes - prevBytes) * 8.0) / (dtSec * 1_000_000.0)
                emaMbps = if (emaMbps <= 0.0) instMbps else (emaMbps * 0.45 + instMbps * 0.55)
                prevBytes = curBytes
                prevNs = nowNs

                val timeFrac = ((nowNs - startNs) / 1_000_000.0 / durationMs).toFloat()
                val byteFrac = if (isUnlimited) 0f else (curBytes.toFloat() / maxBytes.toFloat())
                onTick(emaMbps.coerceAtLeast(0.0), maxOf(timeFrac, byteFrac).coerceIn(0f, 1f))
            }
        }

        val watchdogJob = launch {
            while (isActive && !phaseDone.get()) {
                val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                if (stopFlag.get() || counter.get() >= maxBytes || elapsedMs >= durationMs) {
                    finishPhase()
                    break
                }
                delay(50L)
            }
        }

        val cleanSpoofHost = sanitizeSpoofHostInput(spoofOnlineHost)
        val effectiveDownloadUrl = if (cleanSpoofHost.isNotEmpty()) {
            "http://mirrors.aliyun.com/ubuntu/ls-lR.gz"
        } else {
            node.downloadUrl
        }
        val effectiveUseRange = if (cleanSpoofHost.isNotEmpty()) true else node.useRangeHeader
        val effectiveMaxRange = if (cleanSpoofHost.isNotEmpty()) 38_000_000L else node.maxRangeEndByte

        coroutineScope {
            repeat(6) { streamIdx ->
                launch {
                    val buf = ByteArray(64 * 1024)
                    var iter = 0
                    while (!phaseDone.get() && !stopFlag.get() && counter.get() < maxBytes) {
                        val reqBuilder = Request.Builder()
                            .url(effectiveDownloadUrl)
                            .get()
                            .header("User-Agent", SPEED_UA)
                            .header("Accept-Encoding", "identity")
                            .header("Cache-Control", "no-store")
                        if (cleanSpoofHost.isNotEmpty()) {
                            reqBuilder.header("X-Online-Host", cleanSpoofHost)
                            reqBuilder.header("X-Forwarded-Host", cleanSpoofHost)
                        }
                        if (effectiveUseRange) {
                            val half = (effectiveMaxRange / 2L).coerceAtLeast(1L)
                            val rangeStart = ((streamIdx + iter * 6) * 4_194_304L) % half
                            val rangeEnd = minOf(rangeStart + 8_388_607L, effectiveMaxRange)
                            reqBuilder.header("Range", "bytes=$rangeStart-$rangeEnd")
                        }
                        val builtReq = runCatching { reqBuilder.build() }.getOrNull() ?: break
                        val call = benchmarkClient.newCall(builtReq)
                        phaseCalls += call
                        activeCalls += call
                        runCatching {
                            call.execute().use { resp ->
                                if (resp.code !in 200..299) return@use
                                val stream = resp.body?.byteStream() ?: return@use
                                while (!phaseDone.get() && !stopFlag.get() && counter.get() < maxBytes) {
                                    val n = stream.read(buf)
                                    if (n <= 0) break
                                    counter.addAndGet(n.toLong())
                                    if (counter.get() >= maxBytes) {
                                        finishPhase()
                                        break
                                    }
                                }
                            }
                        }
                        phaseCalls -= call
                        activeCalls -= call
                        iter++
                    }
                }
            }
        }

        finishPhase()
        watchdogJob.cancel()
        samplerJob.cancel()

        val finalBytes = if (endBytes.get() > 0L) endBytes.get() else counter.get()
        computeSteadyStateMbps(
            startNs = startNs,
            endNs = endNs.get(),
            finalBytes = finalBytes,
            warmupCaptured = warmupCaptured.get(),
            warmupNs = warmupNs.get(),
            warmupBytes = warmupBytes.get()
        )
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
        val startNs = System.nanoTime()
        val durationMs = if (isUnlimited) 8_000L else 4500L
        val warmupThresholdNs = 700_000_000L
        val octetsType = "application/octet-stream".toMediaType()
        val bodyPerPostBytes = 512L * 1024L
        val payloadChunk = UPLOAD_CHUNK_16K

        val phaseDone = AtomicBoolean(false)
        val warmupCaptured = AtomicBoolean(false)
        val warmupBytes = AtomicLong(0L)
        val warmupNs = AtomicLong(startNs)
        val endBytes = AtomicLong(0L)
        val endNs = AtomicLong(startNs)
        val phaseCalls = Collections.synchronizedList(mutableListOf<Call>())

        fun finishPhase() {
            if (phaseDone.compareAndSet(false, true)) {
                endBytes.set(upCounter.get())
                endNs.set(System.nanoTime())
                synchronized(phaseCalls) {
                    phaseCalls.forEach { runCatching { it.cancel() } }
                    phaseCalls.clear()
                }
            }
        }

        val samplerJob = launch(Dispatchers.Main) {
            var prevBytes = 0L
            var prevNs = startNs
            var emaMbps = 0.0
            while (isActive && !phaseDone.get() && !stopFlag.get()) {
                delay(150L)
                val curBytes = upCounter.get()
                val nowNs = System.nanoTime()
                if (!warmupCaptured.get() && (nowNs - startNs) >= warmupThresholdNs) {
                    if (warmupCaptured.compareAndSet(false, true)) {
                        warmupBytes.set(curBytes)
                        warmupNs.set(nowNs)
                    }
                }
                val dtSec = ((nowNs - prevNs) / 1_000_000_000.0).coerceAtLeast(0.05)
                val instMbps = ((curBytes - prevBytes) * 8.0) / (dtSec * 1_000_000.0)
                emaMbps = if (emaMbps <= 0.0) instMbps else (emaMbps * 0.45 + instMbps * 0.55)
                prevBytes = curBytes
                prevNs = nowNs

                val timeFrac = ((nowNs - startNs) / 1_000_000.0 / durationMs).toFloat()
                val byteFrac = if (isUnlimited) 0f else (curBytes.toFloat() / maxBytes.toFloat())
                onTick(emaMbps.coerceAtLeast(0.0), maxOf(timeFrac, byteFrac).coerceIn(0f, 1f))
            }
        }

        val watchdogJob = launch {
            while (isActive && !phaseDone.get()) {
                val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                if (stopFlag.get() || upCounter.get() >= maxBytes || elapsedMs >= durationMs) {
                    finishPhase()
                    break
                }
                delay(50L)
            }
        }

        coroutineScope {
            repeat(4) {
                launch {
                    while (!phaseDone.get() && !stopFlag.get() && upCounter.get() < maxBytes) {
                        val body = object : RequestBody() {
                            override fun contentType() = octetsType
                            override fun writeTo(sink: BufferedSink) {
                                var sent = 0L
                                while (sent < bodyPerPostBytes &&
                                    !phaseDone.get() &&
                                    !stopFlag.get() &&
                                    upCounter.get() < maxBytes
                                ) {
                                    sink.write(payloadChunk, 0, payloadChunk.size)
                                    sink.flush()
                                    sent += payloadChunk.size
                                    val total = upCounter.addAndGet(payloadChunk.size.toLong())
                                    if (total >= maxBytes) {
                                        finishPhase()
                                        break
                                    }
                                }
                            }
                        }
                        val req = Request.Builder()
                            .url(node.uploadUrl)
                            .post(body)
                            .header("User-Agent", SPEED_UA)
                            .header("Cache-Control", "no-store")
                            .build()
                        val call = benchmarkClient.newCall(req)
                        phaseCalls += call
                        activeCalls += call
                        runCatching {
                            call.execute().use { resp -> resp.body?.close() }
                        }
                        phaseCalls -= call
                        activeCalls -= call
                    }
                }
            }
        }

        finishPhase()
        watchdogJob.cancel()
        samplerJob.cancel()

        val finalUploadBytes = if (endBytes.get() > 0L) endBytes.get() else upCounter.get()
        computeSteadyStateMbps(
            startNs = startNs,
            endNs = endNs.get(),
            finalBytes = finalUploadBytes,
            warmupCaptured = warmupCaptured.get(),
            warmupNs = warmupNs.get(),
            warmupBytes = warmupBytes.get()
        )
    }
}
