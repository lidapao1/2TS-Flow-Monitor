package com.iosflow.monitor

import com.iosflow.monitor.data.BackupCodec
import com.iosflow.monitor.data.FlowStorage
import com.iosflow.monitor.data.OverlayTemplateEngine
import com.iosflow.monitor.model.AuthMode
import com.iosflow.monitor.model.BucketCategory
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.model.FlowDiff
import com.iosflow.monitor.model.FlowSnapshot
import com.iosflow.monitor.model.MonitorSettings
import com.iosflow.monitor.model.SubPackageItem
import com.iosflow.monitor.service.KeepAliveScheduler
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StorageTemplateAndLifecycleTest {

    @Test
    fun overlayTemplateEngine_preservesFourDigitPollCountAndBuiltInPresetColorLabels() {
        val snap = FlowSnapshot(
            accountId = "m1",
            carrier = Carrier.MOBILE,
            packageName = "动感地带芒果卡",
            queryTimeMillis = 1_797_580_000_000L,
            totalUsedMb = 10_240.0,
            totalRemainMb = 30_720.0,
            totalQuotaMb = 40_960.0,
            domesticUsedMb = 2_048.0,
            domesticRemainMb = 30_720.0,
            directUsedMb = 8_192.0,
            directRemainMb = 0.0,
            publicFreeUsedMb = 0.0,
            items = emptyList(),
            balanceText = "68.50元"
        )
        val diff = FlowDiff(
            baselineTimeMillis = 1_797_570_000_000L,
            previousTimeMillis = 1_797_579_970_000L,
            currentTimeMillis = 1_797_580_000_000L,
            jumpFromBaselineMb = 0.0,
            jumpFromPreviousMb = 0.0,
            directDeltaFromBaselineMb = 512.0,
            publicFreeDeltaFromBaselineMb = 0.0,
            freeDeltaFromPreviousMb = 12.5
        )
        val ctx = OverlayTemplateEngine.OverlayTemplateContext(
            snapshot = snap,
            diff = diff,
            account = CarrierAccount("m1", "主卡", Carrier.MOBILE, AuthMode.DIRECT_LOGIN, phone = "13800138000"),
            pollCount = 1234,
            failCount = 2,
            ip = "223.104.1.2",
            ipCity = "广州 移动"
        )

        // 1. 4-digit pollCount inside [[number]](#87CEFA) must NOT be hijacked by numeric fee-policy pattern
        val pollLines = OverlayTemplateEngine.render("次:[[number]](#87CEFA) 单免:[单免] 累免:[本免]", ctx)
        val plainLine = pollLines.single().columns.single().segments.joinToString("") { it.text }
        assertEquals(
            "次:1236 单免:${com.iosflow.monitor.data.FlowCalculator.formatCompactMb(12.5)} 累免:${com.iosflow.monitor.data.FlowCalculator.formatCompactMb(512.0)}",
            plainLine
        )
        val countSeg = pollLines.single().columns.single().segments.first { it.text == "1236" }
        assertEquals(0xFF87CEFA.toInt(), countSeg.fgColorArgb)

        // 2. Every built-in preset must render cleanly with zero leaked `(#HEX)` fragments
        for (preset in OverlayTemplateEngine.PRESETS) {
            for (tpl in listOf(preset.closeTemplate, preset.openTemplate, preset.succinctTemplate)) {
                val renderedPlain = OverlayTemplateEngine.renderPlainText(tpl, ctx)
                assertFalse(
                    "Preset ${preset.id} leaked raw color tag in: $renderedPlain",
                    renderedPlain.contains("(#")
                )
            }
        }
    }

    @Test
    fun backupCodec_maskedExportStripsAllExtraJsonIdentifiersAndFullExportRestoresCategoryOverrides() {
        val unicomAcc = CarrierAccount(
            id = "u_acc",
            name = "联通王卡",
            carrier = Carrier.UNICOM,
            authMode = AuthMode.MANUAL_COOKIE,
            phone = "18600009999",
            cookie = "ecs_token=sec",
            token = "tok_sec#app_id_sec",
            appId = "app_id_sec",
            extraJson = """{"desmobile":"8618600009999","deviceId":"imei_priv_123","cmccAppDeviceId":"cmcc_dev_999","userId":"uid_77"}"""
        )
        val riskySettings = MonitorSettings(
            webhookUrl = "https://api.day.app/priv_hook",
            ignoreSslCertEnabled = true,
            ignoreHostnameVerifierEnabled = true
        )
        val overrides = mapOf("u_acc::腾讯视频定向流量" to BucketCategory.DIRECT)

        // Masked share must strip ALL extraJson device/account identifiers and reset risky TLS flags
        val maskedRaw = BackupCodec.encodeClipboardPayload(
            accounts = listOf(unicomAcc),
            settings = riskySettings,
            includeSecrets = false,
            categoryOverrides = overrides
        )
        val maskedDecoded = BackupCodec.decodeBackupFull(maskedRaw)
        assertNotNull(maskedDecoded)
        val maskedAcc = maskedDecoded!!.accounts.single()
        assertTrue(BackupCodec.isMaskedAccount(maskedAcc))
        assertEquals(BackupCodec.MASKED_SECRET, maskedAcc.extraJson)
        assertFalse(maskedAcc.extraJson.contains("imei_priv_123"))
        assertFalse(maskedAcc.extraJson.contains("cmcc_dev_999"))
        assertFalse(maskedAcc.extraJson.contains("uid_77"))
        assertEquals(BackupCodec.MASKED_SECRET, maskedDecoded.settings!!.webhookUrl)
        assertTrue(maskedDecoded.categoryOverrides.isEmpty())

        // Full backup must round-trip categoryOverrides cleanly
        val fullRaw = BackupCodec.encodeClipboardPayload(
            accounts = listOf(unicomAcc),
            settings = riskySettings,
            includeSecrets = true,
            categoryOverrides = overrides
        )
        val fullDecoded = BackupCodec.decodeBackupFull(fullRaw)
        assertNotNull(fullDecoded)
        assertEquals(overrides, fullDecoded!!.categoryOverrides)
    }

    @Test
    fun flowStorage_shouldAutoRebaseOnMonthlyRolloverButNotOnPartialDropout() {
        val baseItems = listOf(
            SubPackageItem("国内通用流量", BucketCategory.DOMESTIC, 4096.0, 6144.0, 10240.0),
            SubPackageItem("定向专属流量", BucketCategory.DIRECT, 12288.0, 18432.0, 30720.0),
            SubPackageItem("结转流量", BucketCategory.DOMESTIC, 1024.0, 0.0, 1024.0),
            SubPackageItem("夜间流量", BucketCategory.DIRECT, 512.0, 4608.0, 5120.0),
            SubPackageItem("副卡共享包", BucketCategory.DOMESTIC, 200.0, 800.0, 1000.0),
            SubPackageItem("日租流量包", BucketCategory.DOMESTIC, 0.0, 1024.0, 1024.0)
        )
        val endOfMonthBase = FlowSnapshot(
            accountId = "acc1",
            carrier = Carrier.UNICOM,
            packageName = "冰激凌套餐",
            queryTimeMillis = 1_000L,
            totalUsedMb = 18_120.0,
            totalRemainMb = 31_008.0,
            totalQuotaMb = 49_128.0,
            domesticUsedMb = 5_320.0,
            domesticRemainMb = 7_968.0,
            directUsedMb = 12_800.0,
            directRemainMb = 23_040.0,
            publicFreeUsedMb = 0.0,
            items = baseItems
        )

        // New billing cycle on the 1st: usage reset to 15 MB, remaining quota replenished to 49,113 MB
        val newCycleFirstPoll = endOfMonthBase.copy(
            queryTimeMillis = 2_000L,
            totalUsedMb = 15.0,
            totalRemainMb = 49_113.0,
            domesticUsedMb = 5.0,
            domesticRemainMb = 13_283.0,
            directUsedMb = 10.0,
            directRemainMb = 35_830.0
        )
        assertTrue(FlowStorage.shouldAutoRebaseBaseline(endOfMonthBase, newCycleFirstPoll))

        // Partial carrier glitch: 5 of 6 items temporarily timed out, causing both items and remainMb to drop
        val degradedPartialPoll = endOfMonthBase.copy(
            queryTimeMillis = 2_000L,
            totalUsedMb = 200.0,
            totalRemainMb = 800.0,
            totalQuotaMb = 1000.0,
            domesticUsedMb = 200.0,
            domesticRemainMb = 800.0,
            items = listOf(baseItems[4])
        )
        assertFalse(FlowStorage.shouldAutoRebaseBaseline(endOfMonthBase, degradedPartialPoll))
    }

    @Test
    fun flowStorage_mergePreservedCredentials_clearsAppDirectWhenSwitchingToH5Gateway() {
        val oldAppDirect = """{"cmccAppDirect":true,"cmccAppDeviceId":"dev_app_1","provinceCode":"200","mobilePassword":"pwd1"}"""
        val newH5 = """{"mobileH5Gateway":true,"mobileH5Xk":"xk_new"}"""
        val merged = JSONObject(FlowStorage.mergePreservedCredentialsJson(oldAppDirect, newH5))
        assertTrue(merged.optBoolean("mobileH5Gateway", false))
        assertEquals("xk_new", merged.optString("mobileH5Xk"))
        assertFalse(merged.optBoolean("cmccAppDirect", false))
        assertFalse(merged.has("cmccAppDeviceId"))
        assertEquals("pwd1", merged.optString("mobilePassword"))
    }

    @Test
    fun keepAliveScheduler_armsOnlyWhenOverlayDesiredOrMobileKeepAliveAccountExists() {
        val unicomOnly = listOf(
            CarrierAccount("u1", "联通", Carrier.UNICOM, AuthMode.MANUAL_COOKIE, cookie = "ecs_token=1")
        )
        assertFalse(KeepAliveScheduler.shouldArmKeepAlive(isOverlayDesired = false, accounts = emptyList()))
        assertFalse(KeepAliveScheduler.shouldArmKeepAlive(isOverlayDesired = false, accounts = unicomOnly))
        assertTrue(KeepAliveScheduler.shouldArmKeepAlive(isOverlayDesired = true, accounts = unicomOnly))

        val mobileAppDirect = listOf(
            CarrierAccount(
                "m1",
                "移动长效",
                Carrier.MOBILE,
                AuthMode.DIRECT_LOGIN,
                phone = "13800138000",
                token = "CMCC_REFRESH_V1:eyJ0b2tlbiI6IjEifQ==",
                extraJson = """{"cmccAppDirect":true}"""
            )
        )
        assertTrue(KeepAliveScheduler.shouldArmKeepAlive(isOverlayDesired = false, accounts = mobileAppDirect))
        assertEquals(
            KeepAliveScheduler.APP_LONG_LIVED_ALARM_INTERVAL_MS,
            KeepAliveScheduler.resolveAdaptiveAlarmIntervalMs(mobileAppDirect)
        )
        assertEquals(
            KeepAliveScheduler.APP_LONG_LIVED_ALARM_INTERVAL_MS,
            KeepAliveScheduler.resolveAdaptiveAlarmIntervalMs(unicomOnly)
        )

        val mobileH5Only = listOf(
            CarrierAccount(
                "m2",
                "移动微厅",
                Carrier.MOBILE,
                AuthMode.MANUAL_COOKIE,
                phone = "13800138001",
                cookie = "JSESSIONID=abc; telNum=13800138001"
            )
        )
        assertEquals(
            KeepAliveScheduler.H5_ALARM_INTERVAL_MS,
            KeepAliveScheduler.resolveAdaptiveAlarmIntervalMs(mobileH5Only)
        )
        assertEquals(
            KeepAliveScheduler.H5_ALARM_INTERVAL_MS,
            KeepAliveScheduler.resolveAdaptiveAlarmIntervalMs(mobileAppDirect + mobileH5Only)
        )
    }

    @Test
    fun cmccPlanRemainParser_excludesCountDaysWlanAndClassifiesUnlimitedDirectionalAsDirect() {
        val rsp = JSONObject(
            """
            {
              "newPlanRemainQryRes": {
                "planRemianFlowListRes": {
                  "planRemianFlowRes": [
                    {
                      "flowType": "0",
                      "planRemianFlowInfoRes": [
                        {
                          "planName": "5G畅享280元套餐",
                          "unit": "04",
                          "totalRes": "100",
                          "usedRes": "12.5",
                          "remainRes": "87.5"
                        },
                        {
                          "planName": "权益会员领取次数",
                          "unit": "05",
                          "totalRes": "3",
                          "usedRes": "1",
                          "remainRes": "2"
                        },
                        {
                          "planName": "出行保障有效天数",
                          "unit": "06",
                          "totalRes": "30",
                          "usedRes": "5",
                          "remainRes": "25"
                        }
                      ]
                    },
                    {
                      "flowType": "1",
                      "planRemianFlowInfoRes": [
                        {
                          "planName": "咪咕视频专属流量包",
                          "unit": "03",
                          "totalRes": "N",
                          "usedRes": "2048",
                          "remainRes": "N"
                        }
                      ]
                    },
                    {
                      "flowType": "3",
                      "planRemianFlowInfoRes": [
                        {
                          "planName": "WLAN无线宽带",
                          "unit": "04",
                          "totalRes": "50",
                          "usedRes": "10",
                          "remainRes": "40"
                        }
                      ]
                    }
                  ]
                },
                "planRemianVoiceListRes": {
                  "planRemianVoiceInfoRes": [
                    {"voiceRemainNum": "99999"},
                    {"voiceRemainNum": "320"}
                  ]
                }
              }
            }
            """.trimIndent()
        )
        val items = mutableListOf<SubPackageItem>()
        val voice = com.iosflow.monitor.network.CmccPlanRemainParser.parsePlanRemainRows(rsp, items)
        assertEquals(320.0, voice, 0.001)
        assertEquals(2, items.size)

        val mainPlan = items.first { it.title == "5G畅享280元套餐" }
        assertFalse(mainPlan.isUnlimited)
        assertEquals(BucketCategory.DOMESTIC, mainPlan.category)
        assertEquals(87.5 * 1024.0, mainPlan.remainMb, 0.1)

        val directUnlimited = items.first { it.title == "咪咕视频专属流量包" }
        assertTrue(directUnlimited.isUnlimited)
        assertEquals(BucketCategory.DIRECT, directUnlimited.category)
        assertEquals(2048.0, directUnlimited.usedMb, 0.1)
    }

    @Test
    fun cmccH5GatewayAndWxModules_preserveCryptoAndCookieContractsAfterSplit() {
        val plain = """{"tel":"13800138000","reqBody":{"cellNum":"13800138000"}}"""
        val cipher = com.iosflow.monitor.network.CmccH5GatewayClient.encryptCmccH5Body(plain)
        assertTrue(cipher.isNotBlank())
        val headers = com.iosflow.monitor.network.CmccH5GatewayClient.buildCmccH5SignedHeaders(
            path = "/biz-orange/BH/newPlanRemainQry/getNewPlanRemainQry",
            xk = "xk-test-01",
            jsessionId = "SID123",
            fixedTime = "1797580000000",
            fixedNonce = "12345678"
        )
        assertEquals("1797580000000", headers["x-time"])
        assertEquals("12345678", headers["x-nonce"])
        assertTrue(headers["x-sign"]!!.matches(Regex("^[0-9a-f]{32}$")))

        val stripped = com.iosflow.monitor.network.CmccH5GatewayClient.stripH5GatewayDeadCookies(
            "JSESSIONID=dead1; cmccssotoken=keep_sso; telNum=dead2; a_l=keep_mail"
        )
        assertEquals("cmccssotoken=keep_sso; a_l=keep_mail", stripped)

        val fp = com.iosflow.monitor.network.CmccWxChannelClient.generateWxUniFingerprint("Mozilla/5.0")
        assertEquals(5, fp.split('-').size)
    }

    @Test
    fun dualExitIpInspector_classifiesTunnelVsBypassAndFiltersPrivateOrCgnatIps() {
        assertTrue(com.iosflow.monitor.network.DualExitIpInspector.isPrivateOrReservedIp("10.0.0.8"))
        assertTrue(com.iosflow.monitor.network.DualExitIpInspector.isPrivateOrReservedIp("100.64.12.34"))
        assertTrue(com.iosflow.monitor.network.DualExitIpInspector.isPrivateOrReservedIp("192.168.1.1"))
        assertTrue(com.iosflow.monitor.network.DualExitIpInspector.isPrivateOrReservedIp("fe80::1"))
        assertFalse(com.iosflow.monitor.network.DualExitIpInspector.isPrivateOrReservedIp("223.104.64.12"))

        val (tunnelTitle, _, tunnelHealthy) = com.iosflow.monitor.network.DualExitIpInspector.classifyVerdict(
            hasVpn = true,
            defaultIp = "154.82.10.20",
            cellularIp = "223.104.64.12"
        )
        assertTrue(tunnelHealthy == true)
        assertTrue(tunnelTitle.contains("分流正常"))

        val (bypassTitle, _, bypassHealthy) = com.iosflow.monitor.network.DualExitIpInspector.classifyVerdict(
            hasVpn = true,
            defaultIp = "223.104.64.12",
            cellularIp = "223.104.64.12"
        )
        assertTrue(bypassHealthy == false)
        assertTrue(bypassTitle.contains("完全一致"))
    }

    @Test
    fun hostProbeEngine_sanitizesInputsAndDetectsDomesticCdnHeaders() {
        assertEquals(
            "pull.free.video.10086.cn",
            com.iosflow.monitor.network.HostProbeEngine.sanitizeProbeHostInput("https://pull.free.video.10086.cn:443/live?id=1")
        )
        assertEquals(
            "m.client.10010.com",
            com.iosflow.monitor.ui.screens.sanitizeProbeHostInput("DOMAIN,m.client.10010.com,DIRECT")
        )
        assertEquals("", com.iosflow.monitor.network.HostProbeEngine.sanitizeProbeHostInput("   "))

        assertEquals(
            "Cloudflare",
            com.iosflow.monitor.network.HostProbeEngine.detectCdnHintFromHeaders { k -> if (k == "CF-RAY") "8a1b-HKG" else null }
        )
        assertEquals(
            "Alibaba/Tengine",
            com.iosflow.monitor.network.HostProbeEngine.detectCdnHintFromHeaders { k -> if (k == "X-Swift-CacheTime") "3600" else null }
        )
        assertEquals(
            "Tencent CDN",
            com.iosflow.monitor.network.HostProbeEngine.detectCdnHintFromHeaders { k -> if (k == "EO-LOG-UUID") "uuid1" else null }
        )
    }

    @Test
    fun carrierAuthService_prunesExpiredChallengesAcrossUnicomTelecomAndSliders() {
        val now = 2_000_000_000L
        com.iosflow.monitor.network.UnicomAuthClient.seedChallengeForTest("expired_u", "18600001111", now - 6 * 60_000L)
        com.iosflow.monitor.network.UnicomAuthClient.seedChallengeForTest("active_u", "18600002222", now - 60_000L)

        com.iosflow.monitor.network.TelecomAuthClient.seedSmsSessionForTest("18900001111", now - 16 * 60_000L)
        com.iosflow.monitor.network.TelecomAuthClient.seedSmsSessionForTest("18900002222", now - 2 * 60_000L)

        com.iosflow.monitor.network.CarrierAuthService.registerPendingSliderInternal(
            com.iosflow.monitor.network.CarrierAuthService.PendingNativeSlider(
                verificationId = "expired_s",
                carrier = Carrier.MOBILE,
                phone = "13800138000",
                createdAt = now - 6 * 60_000L
            )
        )
        com.iosflow.monitor.network.CarrierAuthService.registerPendingSliderInternal(
            com.iosflow.monitor.network.CarrierAuthService.PendingNativeSlider(
                verificationId = "active_s",
                carrier = Carrier.TELECOM,
                phone = "18900002222",
                createdAt = now - 30_000L
            )
        )

        com.iosflow.monitor.network.CarrierAuthService.pruneExpiredChallengesInternal(now)

        assertEquals(1, com.iosflow.monitor.network.UnicomAuthClient.pendingChallengeCountForTest())
        assertEquals(1, com.iosflow.monitor.network.TelecomAuthClient.smsSessionCountForTest())
        assertEquals(1, com.iosflow.monitor.network.CarrierAuthService.pendingSliderCountForTest())

        // Clean up active test entries
        com.iosflow.monitor.network.CarrierAuthService.pruneExpiredChallengesInternal(now + 30 * 60_000L)
        assertEquals(0, com.iosflow.monitor.network.UnicomAuthClient.pendingChallengeCountForTest())
        assertEquals(0, com.iosflow.monitor.network.TelecomAuthClient.smsSessionCountForTest())
        assertEquals(0, com.iosflow.monitor.network.CarrierAuthService.pendingSliderCountForTest())
    }

    @Test
    fun cmccShopParser_decryptsDoubleWrappedAesOutParamAndPreservesPlanQuota() {
        val innerJson = """{"planRemain":[{"type":"1","arr":[{"mealName":"30GB通用流量包","resInfos":[{"resCode":"04","unit":"05","resConName":"国内通用流量","resConInfo":{"totalMeal":"30","useMeal":"4.5","balMeal":"25.5"}}]}]}]}"""
        val aesInnerB64 = com.iosflow.monitor.network.CarrierCrypto.aesCbcEncryptB64(
            innerJson,
            "043AOQGK6ykklyZA",
            "043AOQGK6ykklyZA"
        )
        val outerB64 = java.util.Base64.getEncoder().encodeToString(aesInnerB64.toByteArray(Charsets.UTF_8))
        val root = JSONObject().put("data", JSONObject().put("outParam", outerB64))

        val decrypted = com.iosflow.monitor.network.CmccShopParser.decryptShopOutParam(root)
        assertNotNull(decrypted)
        val parsed = com.iosflow.monitor.network.CmccShopParser.parseShopPlanBalJson(decrypted!!, "全球通尊享套餐")
        assertEquals("全球通尊享套餐", parsed.packageName)
        assertEquals(1, parsed.items.size)
        assertEquals(25.5 * 1024.0, parsed.items.single().remainMb, 0.1)
    }

    @Test
    fun buildMultiAccountShareSummary_honorsUnlimitedProvinceAndPublicFreeTrafficRules() {
        val acc = CarrierAccount("a1", "省内不限量卡", Carrier.UNICOM, AuthMode.MANUAL_COOKIE, phone = "18600001234")
        val base = FlowSnapshot(
            accountId = "a1",
            carrier = Carrier.UNICOM,
            packageName = "省内畅享",
            queryTimeMillis = 1_000L,
            totalUsedMb = 1_000.0,
            totalRemainMb = 5_000.0,
            totalQuotaMb = 6_000.0,
            domesticUsedMb = 1_000.0,
            domesticRemainMb = 5_000.0,
            directUsedMb = 0.0,
            directRemainMb = 0.0,
            publicFreeUsedMb = 200.0,
            items = listOf(
                SubPackageItem("省内流量包", BucketCategory.PROVINCE, 1_000.0, 5_000.0, 6_000.0)
            ),
            balanceText = "50.00元"
        )
        val latest = base.copy(
            queryTimeMillis = 2_000L,
            totalUsedMb = 1_512.0,
            totalRemainMb = 4_488.0,
            domesticUsedMb = 1_512.0,
            domesticRemainMb = 4_488.0,
            items = listOf(
                SubPackageItem("省内流量包", BucketCategory.PROVINCE, 1_512.0, 4_488.0, 6_000.0)
            )
        )

        val defaultSummary = com.iosflow.monitor.data.FlowCalculator.buildMultiAccountShareSummary(
            accounts = listOf(acc),
            latestByAccount = mapOf("a1" to latest),
            baselineByAccount = mapOf("a1" to base),
            provinceCountAsFree = false
        )
        assertTrue(defaultSummary.contains("合计跳点 512M"))

        val provinceFreeSummary = com.iosflow.monitor.data.FlowCalculator.buildMultiAccountShareSummary(
            accounts = listOf(acc),
            latestByAccount = mapOf("a1" to latest),
            baselineByAccount = mapOf("a1" to base),
            provinceCountAsFree = true,
            includePublicFreeInDelta = false
        )
        assertTrue(provinceFreeSummary.contains("合计跳点 0.0M"))
        assertTrue(provinceFreeSummary.contains("合计月免 0.0M"))
    }

    @Test
    fun overlayNotificationCoordinator_tracksStepEscalationAndResetsOnAccountSwitch() {
        val init = com.iosflow.monitor.service.OverlayNotificationCoordinator.ThresholdTrackerState(
            accountId = "",
            baselineTime = 0L,
            baseThresholdMb = 0.0,
            dynamicOffsetMb = 0.0,
            hasAlertedForCrossing = false
        )

        // 1. First crossing at 55 MB (threshold 50 MB, step 20 MB) -> triggers at 50 MB and advances offset to 20 MB (next trigger 70 MB)
        val d1 = com.iosflow.monitor.service.OverlayNotificationCoordinator.computeThresholdDecision(
            accountId = "sim1",
            baselineTime = 1_000L,
            jumpMb = 55.0,
            baseThresholdMb = 50.0,
            stepMb = 20.0,
            alertOnceOnly = false,
            prevState = init
        )
        assertEquals(50.0, d1.triggeredThresholdMb!!, 0.001)
        assertEquals(20.0, d1.nextState.dynamicOffsetMb, 0.001)

        // 2. Poll at 65 MB (< 70 MB) -> must NOT re-trigger
        val d2 = com.iosflow.monitor.service.OverlayNotificationCoordinator.computeThresholdDecision(
            accountId = "sim1",
            baselineTime = 1_000L,
            jumpMb = 65.0,
            baseThresholdMb = 50.0,
            stepMb = 20.0,
            alertOnceOnly = false,
            prevState = d1.nextState
        )
        assertEquals(null, d2.triggeredThresholdMb)

        // 3. Switching to sim2 with same baselineTime=1_000L and jump 52 MB -> MUST reset offset & trigger at 50 MB!
        val d3 = com.iosflow.monitor.service.OverlayNotificationCoordinator.computeThresholdDecision(
            accountId = "sim2",
            baselineTime = 1_000L,
            jumpMb = 52.0,
            baseThresholdMb = 50.0,
            stepMb = 20.0,
            alertOnceOnly = false,
            prevState = d2.nextState
        )
        assertEquals(50.0, d3.triggeredThresholdMb!!, 0.001)
    }

    @Test
    fun redactedLogFormatter_masksCmccRefreshEnvelopeAndUnicomPairTokens() {
        val rawLog = "token=CMCC_REFRESH_V1:eyJwaG9uZSI6IjEzODAwMTM4MDAwIiwicmVmcmVzaFRva2VuIjoic2VjcmV0X3J0X3Rva2VuIn0= " +
            "rawRefresh=CMCC_REFRESH_V1:ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789 " +
            "unicomPair=a1b2c3d4e5f6g7h8i9j0k1l2m3n4o5p6#f1e2d3c4b5a6978877665544"
        val redacted = com.iosflow.monitor.network.RedactedLogFormatter.redact(rawLog)
        assertFalse(redacted.contains("ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"))
        assertFalse(redacted.contains("eyJwaG9uZSI6IjEzODAwMTM4MDAw"))
        assertFalse(redacted.contains("a1b2c3d4e5f6g7h8i9j0k1l2m3n4o5p6"))
        assertFalse(redacted.contains("f1e2d3c4b5a6978877665544"))
        assertTrue(redacted.contains("CMCC_REFRESH_V1:"))
        assertTrue(redacted.contains("#"))
    }

    @Test
    fun carrierWebLoginGuards_rejectVisitorCookiesOnLoginGateUrls() {
        assertFalse(
            com.iosflow.monitor.ui.webview.hasUsableExtractedCarrierCredential(
                carrier = Carrier.UNICOM,
                activeUrl = "https://uac.10010.com/portal/homeLoginNew",
                mergedCookie = "uacverifykey=visitor123; JSESSIONID=uac_tmp",
                capturedExtraJson = ""
            )
        )
        assertTrue(
            com.iosflow.monitor.ui.webview.hasUsableExtractedCarrierCredential(
                carrier = Carrier.UNICOM,
                activeUrl = "https://uac.10010.com/portal/homeLoginNew",
                mergedCookie = "uacverifykey=visitor123; JUT=authenticated_jut_token",
                capturedExtraJson = ""
            )
        )
        assertFalse(
            com.iosflow.monitor.ui.webview.hasUsableExtractedCarrierCredential(
                carrier = Carrier.TELECOM,
                activeUrl = "https://login.189.cn/web/login",
                mergedCookie = "lvid=visitor_only",
                capturedExtraJson = ""
            )
        )
        assertTrue(
            com.iosflow.monitor.ui.webview.isCarrierLoginGateUrl(
                Carrier.MOBILE,
                "https://login.10086.cn/html/login/touch.html"
            )
        )
    }

    @Test
    fun telecomFlowParser_formatsUnlimitedVoiceSentinelWithoutRaw99999Minutes() {
        val appPayload = JSONObject(
            """
            {
              "responseData": {
                "data": {
                  "productName": "电信畅享套餐",
                  "voiceInfo": {
                    "voiceDataInfo": {
                      "balance": "99999"
                    }
                  },
                  "flowInfo": {
                    "commonFlow": {
                      "used": 1048576,
                      "balance": 20971520
                    }
                  }
                }
              }
            }
            """.trimIndent()
        )
        val snap = com.iosflow.monitor.network.TelecomClient.parseTelecomJsonForTest(appPayload)
        assertEquals("-", snap.voiceText)
        assertEquals(20.0 * 1024.0, snap.totalRemainMb, 0.5)
    }

    @Test
    fun speedBenchmarkEngine_disablesUnspoofedHttpsUploadWhenHttpSpoofModeEnabled() {
        assertFalse(
            com.iosflow.monitor.network.SpeedBenchmarkEngine.shouldRunUploadPhase(
                maxUploadBytes = 6L * 1024 * 1024,
                spoofModeEnabled = true
            )
        )
        assertTrue(
            com.iosflow.monitor.network.SpeedBenchmarkEngine.shouldRunUploadPhase(
                maxUploadBytes = 6L * 1024 * 1024,
                spoofModeEnabled = false
            )
        )
        assertFalse(
            com.iosflow.monitor.network.SpeedBenchmarkEngine.shouldRunUploadPhase(
                maxUploadBytes = 0L,
                spoofModeEnabled = false
            )
        )
    }

    @Test
    fun flowStorageJsonCodec_roundTripsSnapshotsAndCountsCmccTokenRotationRenewal() {
        val snap = FlowSnapshot(
            accountId = "cmcc_1",
            carrier = Carrier.MOBILE,
            packageName = "全球通280",
            queryTimeMillis = 1_766_066_400_000L,
            totalUsedMb = 2048.0,
            totalRemainMb = 30720.0,
            totalQuotaMb = 32768.0,
            domesticUsedMb = 1024.0,
            domesticRemainMb = 30720.0,
            directUsedMb = 1024.0,
            directRemainMb = 0.0,
            publicFreeUsedMb = 0.0,
            items = listOf(
                SubPackageItem(
                    title = "30GB通用流量包",
                    category = BucketCategory.DOMESTIC,
                    usedMb = 1024.0,
                    remainMb = 30720.0,
                    totalMb = 31744.0,
                    carryOverUsedMb = 100.0,
                    carryOverRemainMb = 400.0,
                    carryOverTotalMb = 500.0
                )
            ),
            updatedCookie = "JSESSIONID=new1",
            updatedToken = "CMCC_REFRESH_V1:rot1",
            rawSummary = "Mobile App长效直连 (1项) [自动换票]",
            balanceText = "88.50元",
            voiceText = "300分钟",
            pointsText = "1200"
        )
        val encoded = com.iosflow.monitor.data.FlowStorageJsonCodec.serializeSnapshotsByAccount(
            baseMap = mapOf("cmcc_1" to snap),
            prevMap = emptyMap(),
            latestMap = mapOf("cmcc_1" to snap),
            keepRawInHistory = false
        )
        val (baseMap, _, latestMap) = com.iosflow.monitor.data.FlowStorageJsonCodec.parseSnapshotsByAccount(encoded)
        assertEquals("", baseMap["cmcc_1"]?.rawSummary)
        assertEquals("Mobile App长效直连 (1项) [自动换票]", latestMap["cmcc_1"]?.rawSummary)
        assertEquals("CMCC_REFRESH_V1:rot1", latestMap["cmcc_1"]?.updatedToken)
        assertEquals(500.0, latestMap["cmcc_1"]?.items?.single()?.carryOverTotalMb ?: 0.0, 0.01)

        assertTrue(
            FlowStorage.shouldCountSnapshotAsSsoRenewal(
                rawSummary = "Mobile App长效直连 (1项)",
                updatedCookie = null,
                updatedToken = "CMCC_REFRESH_V1:rot1"
            )
        )
        assertTrue(
            FlowStorage.shouldCountSnapshotAsSsoRenewal(
                rawSummary = "Mobile App长效直连 (1项) [自动换票]",
                updatedCookie = null,
                updatedToken = null
            )
        )
    }
}
