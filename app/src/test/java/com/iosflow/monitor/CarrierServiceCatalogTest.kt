package com.iosflow.monitor

import com.iosflow.monitor.data.BackupCodec
import com.iosflow.monitor.data.DeviceTrafficTracker
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.FlowDiff
import com.iosflow.monitor.model.FlowSnapshot
import com.iosflow.monitor.model.MonitorSettings
import com.iosflow.monitor.network.CarrierServiceCatalog
import com.iosflow.monitor.network.CarrierServiceCatalog.NativeToolAction
import com.iosflow.monitor.network.HostProbeEngine
import com.iosflow.monitor.network.NetworkEnvInspector
import com.iosflow.monitor.network.SpeedBenchmarkEngine
import com.iosflow.monitor.network.ThroughputSlice
import com.iosflow.monitor.network.UploadAckEvent
import com.iosflow.monitor.network.UnicomClient
import com.iosflow.monitor.service.OverlayNotificationCoordinator
import com.iosflow.monitor.service.StatusBarIconRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarrierServiceCatalogTest {

    @Test
    fun builtInPortalEntries_excludeRetired404EndpointsAndUseHttpsOrNativeActions() {
        val allEntries = CarrierServiceCatalog.UNICOM_ENTRIES +
            CarrierServiceCatalog.MOBILE_ENTRIES +
            CarrierServiceCatalog.TELECOM_ENTRIES +
            CarrierServiceCatalog.PUBLIC_ENTRIES

        val retiredFragments = listOf(
            "e.dlife.cn",
            ":9001",
            ":7071",
            "1021122301",
            "woyidinggou",
            "shiyongliangfenxi",
            "huafeiyuzhangdan2",
            "queryOrderRelationship",
            "queryBusinessRecordDetails",
            "initMy189home.do",
            "marginQuery",
            "iservice.10010.com/e4"
        )

        for (entry in allEntries) {
            for (dead in retiredFragments) {
                assertFalse("Dead fragment '$dead' found in ${entry.url}", entry.url.contains(dead, ignoreCase = true))
            }
            if (entry.nativeAction == NativeToolAction.NONE) {
                assertTrue("Expected https:// URL for ${entry.title}", entry.url.startsWith("https://"))
            } else {
                assertTrue("Expected *native key for ${entry.title}", entry.url.startsWith("*"))
            }
        }
    }

    @Test
    fun resolveUserAgent_selectsDesktopUaForPcWebHallsToPreventMobile404Redirects() {
        assertEquals(
            CarrierServiceCatalog.DESKTOP_CHROME_UA,
            CarrierServiceCatalog.resolveUserAgent("https://shop.10086.cn/i/?f=packremainqry", Carrier.MOBILE)
        )
        assertEquals(
            CarrierServiceCatalog.DESKTOP_CHROME_UA,
            CarrierServiceCatalog.resolveUserAgent("https://iservice.10010.com/e4/", Carrier.UNICOM)
        )
        assertEquals(
            CarrierServiceCatalog.DESKTOP_CHROME_UA,
            CarrierServiceCatalog.resolveUserAgent("https://imgxx.client.10010.com/yuliangchaxunsfwt/index.html", Carrier.UNICOM)
        )
        assertEquals(
            CarrierServiceCatalog.DESKTOP_CHROME_UA,
            CarrierServiceCatalog.resolveUserAgent("https://www.189.cn/dqmh/my189/initMy189home.do", Carrier.TELECOM)
        )

        assertEquals(
            CarrierServiceCatalog.MOBILE_WEBVIEW_UA,
            CarrierServiceCatalog.resolveUserAgent("https://wx.10086.cn/website/spa/main/newHome", Carrier.MOBILE)
        )
        assertEquals(
            CarrierServiceCatalog.DESKTOP_CHROME_UA,
            CarrierServiceCatalog.resolveUserAgent("https://e.189.cn/index.do", Carrier.TELECOM)
        )
        assertEquals(
            CarrierServiceCatalog.MOBILE_WEBVIEW_UA,
            CarrierServiceCatalog.resolveUserAgent("https://getsimnum.caict.ac.cn/", null)
        )

        // Manual override works in both directions
        assertEquals(
            CarrierServiceCatalog.MOBILE_WEBVIEW_UA,
            CarrierServiceCatalog.resolveUserAgent("https://shop.10086.cn/i/?f=home", Carrier.MOBILE, forceDesktop = false)
        )
        assertEquals(
            CarrierServiceCatalog.DESKTOP_CHROME_UA,
            CarrierServiceCatalog.resolveUserAgent("https://wx.10086.cn/website/spa/main/newHome", Carrier.MOBILE, forceDesktop = true)
        )
    }

    @Test
    fun buildCookieSeedCommands_seedsWildcardParentDomainsAndGuardsMobileH5Gateway() {
        val unicomCmds = CarrierServiceCatalog.buildCookieSeedCommands(
            rawCookie = "ecs_token=tok123; JUT=jut456; bloatedAppBlob=${"X".repeat(900)}; Path=/; HttpOnly; Secure",
            carrier = Carrier.UNICOM,
            targetUrl = "https://iservice.10010.com/e4/"
        )
        assertTrue(unicomCmds.any { it.first == "https://www.10010.com" && it.second == "JUT=jut456; Domain=.10010.com; Path=/" })
        assertTrue(unicomCmds.none { it.second.contains("bloatedAppBlob") })
        assertTrue(unicomCmds.none { it.second.startsWith("Path=") || it.second.startsWith("HttpOnly=") })

        val mobileH5Cmds = CarrierServiceCatalog.buildCookieSeedCommands(
            rawCookie = "JSESSIONID=h5sid; telNum=encPhone; jsessionid-cmcc=shopSid; cmccssotoken=sso1",
            carrier = Carrier.MOBILE,
            targetUrl = "https://wx.10086.cn/cmcc-service/app-pages/main/marginQuery?channelId=P00000140433"
        )
        assertTrue(mobileH5Cmds.any { it.first == "https://wx.10086.cn" && it.second == "JSESSIONID=h5sid; Path=/" })
        assertTrue(mobileH5Cmds.none { it.second.contains("jsessionid-cmcc", ignoreCase = true) })

        val mobileShopCmds = CarrierServiceCatalog.buildCookieSeedCommands(
            rawCookie = "jsessionid-cmcc=shopSid; cmccssotoken=sso1; c_t=hugeNativeAppToken; UID=appUid",
            carrier = Carrier.MOBILE,
            targetUrl = "https://shop.10086.cn/i/?f=packremainqry"
        )
        assertTrue(mobileShopCmds.any { it.first == "https://shop.10086.cn" && it.second == "cmccssotoken=sso1; Domain=.10086.cn; Path=/" })
        assertTrue(mobileShopCmds.any { it.first == "https://shop.10086.cn" && it.second == "jsessionid-cmcc=shopSid; Path=/i/" })
        assertTrue(mobileShopCmds.none { it.second.startsWith("c_t=") || it.second.startsWith("UID=") })

        val purgeCmds = CarrierServiceCatalog.buildStaleCookiePurgeCommands(
            existingCookieHeader = "cmccssotoken=sso1; cmccssotoken=dup2; c_t=pollutedAppCookie; a_l=keepMail30d",
            carrier = Carrier.MOBILE,
            targetUrl = "https://shop.10086.cn/i/?f=packremainqry"
        )
        assertTrue(purgeCmds.any { it.second.startsWith("c_t=; Path=/; Max-Age=0") })
        assertTrue(purgeCmds.any { it.second.startsWith("cmccssotoken=; Domain=.10086.cn; Path=/; Max-Age=0") })
        assertTrue(purgeCmds.none { it.second.startsWith("a_l=") })
    }

    @Test
    fun schemeAndFallbackHelpers_blockCustomAppSchemesAndReturnOfficialHomes() {
        assertTrue(CarrierServiceCatalog.isHttpOrAboutUrl("https://shop.10086.cn/i/?f=home"))
        assertTrue(CarrierServiceCatalog.isHttpOrAboutUrl("about:blank"))
        assertFalse(CarrierServiceCatalog.isHttpOrAboutUrl("cmccclient://go?page=home"))
        assertFalse(CarrierServiceCatalog.isHttpOrAboutUrl("sinovatech.unicom://open"))

        assertTrue(CarrierServiceCatalog.isSafeSystemIntentScheme("tel:10086"))
        assertFalse(CarrierServiceCatalog.isSafeSystemIntentScheme("ctclient://home"))

        assertEquals(
            "https://shop.10086.cn/i/?f=home",
            CarrierServiceCatalog.officialFallbackHomeFor(null, "https://wx.10086.cn/old/dead").second
        )
        assertEquals(
            "https://www.10010.com/",
            CarrierServiceCatalog.officialFallbackHomeFor(null, "https://img.client.10010.com/old").second
        )
        assertEquals(
            "https://www.189.cn/",
            CarrierServiceCatalog.officialFallbackHomeFor(Carrier.TELECOM, "https://unknown.example.com").second
        )
    }

    @Test
    fun parseUnicomOrderedProductsJson_extractsActiveProductsQciRateAndSpeedLimit() {
        val orderJson = """
            {
              "code": "0000",
              "data": {
                "list": [
                  {
                    "title": "基础套餐与流量包",
                    "productList": [
                      {
                        "productName": "畅爽冰激凌5G套餐129元",
                        "productId": null,
                        "servicestate": "1",
                        "effectiveDate": "2024-01-01",
                        "expireDate": null
                      },
                      {
                        "productName": "5G网络服务质量VIP权益包(下行500Mbps)",
                        "productId": "800991",
                        "servicestate": "1"
                      },
                      {
                        "productName": "历史已退订包",
                        "productId": "777000",
                        "stateName": "已退订"
                      }
                    ]
                  },
                  {
                    "groupName": "5G-A加速服务",
                    "customProvincialArray": [
                      {
                        "bizName": "5G-A上网服务(下行峰值4Gbps)",
                        "bizId": "5GA4000",
                        "state": "00"
                      }
                    ]
                  }
                ]
              }
            }
        """.trimIndent()
        val basic5gJson = """{"rateResource":{"rate":"1G"}}"""

        val res = UnicomClient.parseOrderedProductsJson(orderJson, basic5gJson)
        assertTrue(res.isSuccess)
        val report = res.getOrThrow()
        assertEquals(3, report.items.size)
        assertEquals("畅爽冰激凌5G套餐129元", report.items[0].name)
        assertEquals("", report.items[0].productId)
        assertEquals("2024-01-01 生效", report.items[0].dateHint)
        assertEquals("5G-A上网服务(下行峰值4Gbps)", report.items[2].name)
        assertFalse(report.hasSpeedLimit)
        assertTrue(report.networkSummary.contains("4000Mbps"))
        assertTrue(report.networkSummary.contains("QCI 8"))

        val authExpired = UnicomClient.parseOrderedProductsJson("999999")
        assertTrue(authExpired.isFailure)
        assertEquals("AUTH_999999", authExpired.exceptionOrNull()?.message)
    }

    @Test
    fun computeSteadyStateMbps_usesNanosecondSecondsWithoutThousandFoldUnderflow() {
        // 202.7 MB downloaded over 5.5s total, with 22.7 MB in first 0.7s warmup -> 180 MB in 4.8s = 314.57 Mbps
        val totalBytes = (202.7 * 1024 * 1024).toLong()
        val warmupBytes = (22.7 * 1024 * 1024).toLong()
        val mbps = SpeedBenchmarkEngine.computeSteadyStateMbps(
            startNs = 1_000_000_000L,
            endNs = 6_500_000_000L,
            finalBytes = totalBytes,
            warmupCaptured = true,
            warmupNs = 1_700_000_000L,
            warmupBytes = warmupBytes
        )
        assertTrue("Expected ~314.57 Mbps (not 0.31 Mbps!), got $mbps", mbps in 310.0..320.0)

        // Fallback short run (< 0.8s post-warmup): 10 MB in 0.5s = 167.77 Mbps
        val shortMbps = SpeedBenchmarkEngine.computeSteadyStateMbps(
            startNs = 0L,
            endNs = 500_000_000L,
            finalBytes = 10L * 1024 * 1024,
            warmupCaptured = false,
            warmupNs = 0L,
            warmupBytes = 0L
        )
        assertTrue("Expected ~167.77 Mbps, got $shortMbps", shortMbps in 165.0..170.0)

        // Ookla P30..P90 trimmed plateau excludes slow-start ramp (bottom 30%) & OS socket buffer spike (top 10%)
        fun sliceOfMbps(mbpsVal: Double): ThroughputSlice {
            val durNs = 100_000_000L // 100 ms
            val bytes = ((mbpsVal * 1_000_000.0 * 0.1) / 8.0).toLong()
            return ThroughputSlice(durationNs = durNs, bytes = bytes)
        }
        val rampAndPlateauSlices = listOf(
            sliceOfMbps(35.0),   // slow-start #1 (trimmed)
            sliceOfMbps(110.0),  // slow-start #2 (trimmed)
            sliceOfMbps(240.0),  // slow-start #3 (trimmed)
            sliceOfMbps(490.0),  // steady plateau
            sliceOfMbps(500.0),  // steady plateau
            sliceOfMbps(505.0),  // steady plateau
            sliceOfMbps(495.0),  // steady plateau
            sliceOfMbps(510.0),  // steady plateau
            sliceOfMbps(500.0),  // steady plateau
            sliceOfMbps(940.0)   // OS buffer glitch spike (trimmed)
        )
        val ooklaMbps = SpeedBenchmarkEngine.computeOoklaPlateauMbps(rampAndPlateauSlices)
        assertTrue("Expected ~500 Mbps steady plateau, got $ooklaMbps", ooklaMbps in 492.0..508.0)
        val peakP90 = SpeedBenchmarkEngine.computeSustainedPeakMbps(rampAndPlateauSlices, ooklaMbps)
        assertTrue("Expected sustained P90 peak ~510 Mbps (not 940 buffer glitch!), got $peakP90", peakP90 in 500.0..520.0)

        // Upload multi-server striping picks top-2 fast nodes within 45% of fastest and drops slow nodes
        val stripedPlan = SpeedBenchmarkEngine.buildUploadStreamPlan(
            scoredAlive = listOf(
                "http://nj-5g.example/upload" to 92.0,
                "http://nuaa.example/empty.php" to 88.0,
                "http://slow.example/upload" to 18.0
            ),
            streamCount = 8,
            fallbackUrl = "https://fallback.example/__up"
        )
        assertEquals(8, stripedPlan.size)
        assertEquals(4, stripedPlan.count { it == "http://nj-5g.example/upload" })
        assertEquals(4, stripedPlan.count { it == "http://nuaa.example/empty.php" })
        assertEquals(0, stripedPlan.count { it == "http://slow.example/upload" })

        // Wire TX double-count guard: preserves true 92 Mbps when app wrote ahead into local buffer,
        // and cuts 2x VPN double-counting back to real 92 Mbps
        assertEquals(
            92.0,
            SpeedBenchmarkEngine.guardWireUploadMbps(
                wireMbps = 92.0,
                totalWireNetBytes = 80L * 1024 * 1024,
                appWrittenBytes = 95L * 1024 * 1024
            ),
            0.01
        )
        val guardedDouble = SpeedBenchmarkEngine.guardWireUploadMbps(
            wireMbps = 184.0,
            totalWireNetBytes = 160L * 1024 * 1024,
            appWrittenBytes = 80L * 1024 * 1024
        )
        assertEquals(92.0, guardedDouble, 0.5)
    }

    @Test
    fun computeConfirmedUploadMbps_accuratelyScoresSlowNormalFastAndEmptyStreams() {
        // 1. Empty ACK list returns 0.0 Mbps
        assertEquals(
            0.0,
            SpeedBenchmarkEngine.computeConfirmedUploadMbps(
                events = emptyList(),
                phaseStartNs = 1_000_000_000L
            ),
            0.0001
        )

        // Helper to generate realistic chronological HTTP 2xx ACK events across piecewise rate segments
        fun buildAckStream(
            phaseStartNs: Long,
            workerCount: Int,
            segments: List<Triple<Double, Double, Long>> // (durationSec, aggregateMbps, chunkBytes)
        ): List<UploadAckEvent> {
            val out = ArrayList<UploadAckEvent>()
            var cursorSec = 0.0
            var cumBytes = 0L
            for ((segDurSec, aggMbps, chunkBytes) in segments) {
                val bytesPerSec = (aggMbps * 1_000_000.0) / 8.0
                val intervalSec = chunkBytes / bytesPerSec
                val singleWorkerChunkSec = intervalSec * workerCount
                val segEndSec = cursorSec + segDurSec
                var t = cursorSec + intervalSec
                while (t <= segEndSec + 1e-9) {
                    val endNs = phaseStartNs + (t * 1_000_000_000.0).toLong()
                    val startNs = (endNs - (singleWorkerChunkSec * 1_000_000_000.0).toLong())
                        .coerceAtLeast(phaseStartNs)
                    cumBytes += chunkBytes
                    out += UploadAckEvent(
                        startNs = startNs,
                        endNs = endNs,
                        bytes = chunkBytes,
                        cumBytes = cumBytes
                    )
                    t += intervalSec
                }
                cursorSec = segEndSec
            }
            return out
        }

        // 2a. Slow 4 Mbps link with few confirmed chunks (fallback total-span path, zero buffer inflation)
        val sparsePhaseStartNs = 5_000_000_000L
        val chunk256K = 262_144L
        val chunkDurNsAt4Mbps = 524_288_000L // 262,144 * 8 / 4e6 = 0.524288s
        val sparseSlowEvents = listOf(
            UploadAckEvent(
                startNs = sparsePhaseStartNs,
                endNs = sparsePhaseStartNs + chunkDurNsAt4Mbps,
                bytes = chunk256K,
                cumBytes = chunk256K
            ),
            UploadAckEvent(
                startNs = sparsePhaseStartNs + chunkDurNsAt4Mbps,
                endNs = sparsePhaseStartNs + chunkDurNsAt4Mbps * 2L,
                bytes = chunk256K,
                cumBytes = chunk256K * 2L
            ),
            UploadAckEvent(
                startNs = sparsePhaseStartNs + chunkDurNsAt4Mbps * 2L,
                endNs = sparsePhaseStartNs + chunkDurNsAt4Mbps * 3L,
                bytes = chunk256K,
                cumBytes = chunk256K * 3L
            )
        )
        val sparseSlowMbps = SpeedBenchmarkEngine.computeConfirmedUploadMbps(
            events = sparseSlowEvents,
            phaseStartNs = sparsePhaseStartNs
        )
        assertTrue(
            "Expected ~4.0 Mbps on sparse slow link without buffer inflation, got $sparseSlowMbps",
            sparseSlowMbps in 3.8..4.2
        )

        // 2b. Slow 4 Mbps sustained link over 6s (2 workers x 128 KiB chunks)
        val slowStartNs = 10_000_000_000L
        val slowEvents = buildAckStream(
            phaseStartNs = slowStartNs,
            workerCount = 2,
            segments = listOf(Triple(6.2, 4.0, 131_072L))
        )
        val slowMbps = SpeedBenchmarkEngine.computeConfirmedUploadMbps(
            events = slowEvents,
            phaseStartNs = slowStartNs
        )
        assertTrue(
            "Expected ~4.0 Mbps on sustained slow link, got $slowMbps",
            slowMbps in 3.8..4.2
        )

        // 3. Normal 50 Mbps link (steady post-anchor rate ~50 Mbps)
        val normalStartNs = 20_000_000_000L
        val normalEvents = buildAckStream(
            phaseStartNs = normalStartNs,
            workerCount = 4,
            segments = listOf(Triple(8.0, 50.0, 1_048_576L))
        )
        val normalMbps = SpeedBenchmarkEngine.computeConfirmedUploadMbps(
            events = normalEvents,
            phaseStartNs = normalStartNs
        )
        assertTrue(
            "Expected ~50.0 Mbps on steady normal link, got $normalMbps",
            normalMbps in 48.0..52.0
        )

        // 4. Fast 300 Mbps link with TCP slow-start ramp (trims slow start, reports ~300 Mbps)
        val fastStartNs = 30_000_000_000L
        val fastEvents = buildAckStream(
            phaseStartNs = fastStartNs,
            workerCount = 6,
            segments = listOf(
                Triple(1.2, 100.0, 1_048_576L), // Pre-anchor slow start (excluded by 1.2s anchor)
                Triple(0.5, 220.0, 2_097_152L), // Post-anchor tail ramp (trimmed by lowest 20%)
                Triple(6.5, 300.0, 2_097_152L)  // Steady 300 Mbps plateau
            )
        )
        val fastMbps = SpeedBenchmarkEngine.computeConfirmedUploadMbps(
            events = fastEvents,
            phaseStartNs = fastStartNs
        )
        assertTrue(
            "Expected ~300.0 Mbps after trimming slow-start ramp, got $fastMbps",
            fastMbps in 292.0..308.0
        )

        // Content-Range parser helper check for 416 clamping
        assertEquals(
            43_210_000L,
            SpeedBenchmarkEngine.parseContentRangeTotalLength("bytes 0-262143/43210000")
        )
        assertNull(SpeedBenchmarkEngine.parseContentRangeTotalLength("bytes 0-262143/*"))
        assertNull(SpeedBenchmarkEngine.parseContentRangeTotalLength(null))
    }

    @Test
    fun statusBarIconRenderer_formatsAllLiveMetricModesAndSettingsRoundTrip() {
        assertEquals("0" to "KB/s", StatusBarIconRenderer.formatSpeedTwoLines(0L))
        assertEquals("474" to "KB/s", StatusBarIconRenderer.formatSpeedTwoLines(485_000L))
        assertEquals("2.4" to "MB/s", StatusBarIconRenderer.formatSpeedTwoLines(2_520_000L))

        val snap = FlowSnapshot(
            accountId = "acc1",
            carrier = Carrier.MOBILE,
            packageName = "自由选8元",
            queryTimeMillis = 1700000000000L,
            totalUsedMb = 324_800.0,
            totalRemainMb = 2_566_348.8,
            totalQuotaMb = 2_891_148.8,
            domesticUsedMb = 324_800.0,
            domesticRemainMb = 2_566_348.8, // 2506.2 GB
            directUsedMb = 0.0,
            directRemainMb = 0.0,
            publicFreeUsedMb = 18_636.8,
            items = emptyList()
        )
        val diff = FlowDiff(
            baselineTimeMillis = 1699990000000L,
            previousTimeMillis = 1699995000000L,
            currentTimeMillis = 1700000000000L,
            jumpFromBaselineMb = 12_902.4, // 12.6 GB
            jumpFromPreviousMb = 0.0,
            directDeltaFromBaselineMb = 512.0,
            publicFreeDeltaFromBaselineMb = 1024.0
        )

        assertEquals(
            "12.6" to "G跳",
            StatusBarIconRenderer.formatTwoLineMetric(
                mode = MonitorSettings.STATUS_ICON_JUMP,
                downBps = 0L,
                upBps = 0L,
                snapshot = snap,
                diff = diff,
                includePublicFree = true
            )
        )
        assertEquals(
            "2506" to "G剩",
            StatusBarIconRenderer.formatTwoLineMetric(
                mode = MonitorSettings.STATUS_ICON_REMAIN,
                downBps = 0L,
                upBps = 0L,
                snapshot = snap,
                diff = diff,
                includePublicFree = true
            )
        )
        assertEquals(
            "1.5" to "G免",
            StatusBarIconRenderer.formatTwoLineMetric(
                mode = MonitorSettings.STATUS_ICON_FREE,
                downBps = 0L,
                upBps = 0L,
                snapshot = snap,
                diff = diff,
                includePublicFree = true
            )
        )
        assertNull(
            StatusBarIconRenderer.formatTwoLineMetric(
                mode = MonitorSettings.STATUS_ICON_WATERDROP,
                downBps = 1000L,
                upBps = 0L,
                snapshot = snap,
                diff = diff,
                includePublicFree = true
            )
        )
        assertEquals("0 KB/s", OverlayNotificationCoordinator.formatCompactTransferRate(0L))
        assertEquals("2.4MB/s", OverlayNotificationCoordinator.formatCompactTransferRate(2_520_000L, spaceBeforeUnit = false))

        val original = MonitorSettings(
            monitorDisplayMode = MonitorSettings.DISPLAY_STATUS_NOTIFICATION_ONLY,
            statusBarIconMode = MonitorSettings.STATUS_ICON_JUMP,
            richNotificationCardEnabled = false,
            dailyUsageLimitMb = 1024.5
        )
        assertFalse(original.requiresOverlayPermission)
        assertFalse(original.showsDesktopOverlay)
        val parsed = BackupCodec.parseSettings(BackupCodec.settingsToJson(original).toString())
        assertEquals(MonitorSettings.DISPLAY_STATUS_NOTIFICATION_ONLY, parsed.monitorDisplayMode)
        assertEquals(MonitorSettings.STATUS_ICON_JUMP, parsed.statusBarIconMode)
        assertFalse(parsed.richNotificationCardEnabled)
        assertEquals(1024.5, parsed.dailyUsageLimitMb, 0.001)

        // Reboot-safe counter delta & real free-flow comparison
        assertEquals(250L, DeviceTrafficTracker.computeCounterDelta(1000L, 1250L))
        assertEquals(400L, DeviceTrafficTracker.computeCounterDelta(5000L, 400L))
        val comp = DeviceTrafficTracker.computeRealFreeFlowComparison(localCellularMb = 1000.0, carrierDomesticJumpMb = 15.0)
        assertEquals(985.0, comp.savedCellularMb, 0.01)
        assertEquals(98.5, comp.realFreeRatePct, 0.01)

        // Direct-cellular HTTP spoof probe pass-through vs carrier portal hijack
        val (passOk, passMsg) = HostProbeEngine.interpretSpoofProbeHttpResponse(403, 120L, "MiFE/3.5.10")
        assertTrue(passOk)
        assertTrue(passMsg.contains("未阻断伪装头"))
        val (hijackOk, _) = HostProbeEngine.interpretSpoofProbeHttpResponse(302, 45L, "nginx", "http://wap.10086.cn/hijack")
        assertFalse(hijackOk)

        // Unicom App cookie routes WT H5 URLs to App H5 URLs + ChinaUnicom App UA
        val appCookie = "ecs_token=abc123; c_mobile=18600001234"
        assertEquals(
            "https://img.client.10010.com/yuliangchaxunsf/index.html",
            CarrierServiceCatalog.resolveEffectivePortalUrl(
                "https://imgxx.client.10010.com/yuliangchaxunsfwt/index.html",
                Carrier.UNICOM,
                appCookie
            )
        )
        assertTrue(
            CarrierServiceCatalog.resolveUserAgent(
                "https://img.client.10010.com/yuliangchaxunsf/index.html",
                Carrier.UNICOM,
                null,
                appCookie
            ).contains("unicom{version:")
        )
        assertEquals(
            "",
            OverlayNotificationCoordinator.buildShortStatusChipText(
                mode = MonitorSettings.STATUS_ICON_SPEED,
                downBps = 0L,
                upBps = 0L,
                snapshot = snap,
                diff = diff,
                includePublicFree = true
            )
        )
        assertEquals(
            "1.5M/s",
            OverlayNotificationCoordinator.buildShortStatusChipText(
                mode = MonitorSettings.STATUS_ICON_SPEED,
                downBps = 1_572_864L,
                upBps = 0L,
                snapshot = snap,
                diff = diff,
                includePublicFree = true
            )
        )
        // Transparent proxy (Fake-IP 198.18.0.0/15 & IPv6 ULA) detection & classification
        assertTrue(NetworkEnvInspector.isFakeIpAddress(java.net.InetAddress.getByName("198.18.1.60")))
        assertTrue(NetworkEnvInspector.isFakeIpAddress(java.net.InetAddress.getByName("198.19.255.254")))
        assertTrue(NetworkEnvInspector.isFakeIpAddress(java.net.InetAddress.getByName("fdfe:dcba:9876::1")))
        assertFalse(NetworkEnvInspector.isFakeIpAddress(java.net.InetAddress.getByName("223.104.146.156")))
        assertFalse(NetworkEnvInspector.isFakeIpAddress(java.net.InetAddress.getByName("1.1.1.1")))
        val tproxyCell = NetworkEnvInspector.classify(
            hasCellular = true,
            hasWifi = false,
            hasVpn = false,
            hasTransparentProxy = true
        )
        assertEquals("数据 · 透明代理", tproxyCell.shortBadge)
        assertTrue(tproxyCell.isSafeCellularVpn)
        assertFalse(tproxyCell.isDirectCellularWarning)
        val directCell = NetworkEnvInspector.classify(hasCellular = true, hasWifi = false, hasVpn = false)
        assertTrue(NetworkEnvInspector.didDropVpnToDirectCellular(tproxyCell, directCell))
    }
}
