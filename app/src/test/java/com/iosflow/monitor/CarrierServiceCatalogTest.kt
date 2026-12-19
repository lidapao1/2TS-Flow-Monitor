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
import com.iosflow.monitor.network.SpeedBenchmarkEngine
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
    }
}
