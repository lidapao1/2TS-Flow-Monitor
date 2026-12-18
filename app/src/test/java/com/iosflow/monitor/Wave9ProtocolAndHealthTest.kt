package com.iosflow.monitor

import com.iosflow.monitor.data.BackupCodec
import com.iosflow.monitor.data.FlowCalculator
import com.iosflow.monitor.data.FlowStorage
import com.iosflow.monitor.model.AccountKeepAliveStats
import com.iosflow.monitor.model.AuthMode
import com.iosflow.monitor.model.BucketCategory
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.model.FlowDiff
import com.iosflow.monitor.model.FlowSnapshot
import com.iosflow.monitor.model.MonitorSettings
import com.iosflow.monitor.model.SubPackageItem
import com.iosflow.monitor.network.HostBatchParser
import com.iosflow.monitor.network.KeepAliveCookieInspector
import com.iosflow.monitor.network.MobileClient
import com.iosflow.monitor.network.RedactedLogFormatter
import com.iosflow.monitor.network.SessionHealthAnalyzer
import com.iosflow.monitor.network.TelecomClient
import com.iosflow.monitor.network.WebhookNotifier
import com.iosflow.monitor.service.FloatWindowService
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Wave9ProtocolAndHealthTest {

    @Test
    fun parseShopOutOfPlan_appendsDomesticAndInternationalUsage() {
        val arr = JSONArray(
            """
            [
              {
                "code": "04",
                "sources": [
                  {"unit": "04", "classify": "01", "usageAmount": "125.5"},
                  {"unit": "05", "classify": "03", "usageAmount": "0.5"},
                  {"unit": "01", "classify": "01", "usageAmount": "50"}
                ]
              },
              {
                "code": "01",
                "sources": [
                  {"unit": "01", "classify": "01", "usageAmount": "120"}
                ]
              }
            ]
            """.trimIndent()
        )
        val parsed = MobileClient.parseShopOutOfPlanForTest(arr)
        assertEquals(2, parsed.size)
        assertEquals("套餐外国内流量", parsed[0].title)
        assertEquals(BucketCategory.OUT_OF_PLAN, parsed[0].category)
        assertEquals(125.5, parsed[0].usedMb, 0.01)
        assertEquals("套餐外国际流量", parsed[1].title)
        assertEquals(512.0, parsed[1].usedMb, 0.01)
    }

    @Test
    fun sessionHealthAnalyzer_classifiesAllCarriersAccurately() {
        val unicomLong = CarrierAccount(
            id = "u1",
            name = "联通主卡",
            carrier = Carrier.UNICOM,
            authMode = AuthMode.DIRECT_LOGIN,
            token = "token_online=abc123def456"
        )
        val unicomHealth = SessionHealthAnalyzer.analyze(unicomLong)
        assertTrue(unicomHealth.isLongLived)
        assertTrue(unicomHealth.badgeText.contains("App长效"))

        val mobileDual = CarrierAccount(
            id = "m1",
            name = "移动副卡",
            carrier = Carrier.MOBILE,
            authMode = AuthMode.DIRECT_LOGIN,
            cookie = "cmccssotoken=xyz; uuid=u12345"
        )
        val mobileHealth = SessionHealthAnalyzer.analyze(mobileDual)
        assertTrue(mobileHealth.isLongLived)
        assertEquals("SSO + 微厅72h双通道自愈", mobileHealth.badgeText)

        val mobileShort = CarrierAccount(
            id = "m2",
            name = "移动临时",
            carrier = Carrier.MOBILE,
            authMode = AuthMode.WEB_COOKIE,
            cookie = "jsessionid-cmcc=short"
        )
        assertFalse(SessionHealthAnalyzer.analyze(mobileShort).isLongLived)

        val telecomDual = CarrierAccount(
            id = "t1",
            name = "电信",
            carrier = Carrier.TELECOM,
            authMode = AuthMode.DIRECT_LOGIN,
            extraJson = """{"v2":true,"telecomPassword":"pwd"}"""
        )
        val telecomHealth = SessionHealthAnalyzer.analyze(telecomDual)
        assertTrue(telecomHealth.isLongLived)
        assertEquals("电信App v2 + 密码双保险", telecomHealth.badgeText)
    }

    @Test
    fun backupCodec_preservesBillingCycleDaySetting() {
        val acc = CarrierAccount(
            id = "a1",
            name = "测试卡",
            carrier = Carrier.MOBILE,
            authMode = AuthMode.DIRECT_LOGIN,
            phone = "13800138000",
            cookie = "cmccssotoken=tok"
        )
        val settings = MonitorSettings(billingCycleDay = 15, compactOverlay = false)
        val payload = BackupCodec.encodeClipboardPayload(
            accounts = listOf(acc),
            settings = settings,
            includeSecrets = true
        )
        val decoded = BackupCodec.decodeBackup(payload)
        assertNotNull(decoded)
        assertEquals(1, decoded!!.first.size)
        assertEquals(15, decoded.second?.billingCycleDay)
        assertEquals(false, decoded.second?.compactOverlay)
    }

    @Test
    fun backupCodec_preservesPowerSaveAndDoubleTapSettings() {
        val settings = MonitorSettings(
            billingCycleDay = 25,
            screenOffSlowPoll = false,
            doubleTapMiniCapsule = false
        )
        val payload = BackupCodec.encodeClipboardPayload(
            accounts = emptyList(),
            settings = settings,
            includeSecrets = false
        )
        val decoded = BackupCodec.decodeBackup(payload)
        assertNotNull(decoded)
        assertEquals(25, decoded!!.second?.billingCycleDay)
        assertEquals(false, decoded.second?.screenOffSlowPoll)
        assertEquals(false, decoded.second?.doubleTapMiniCapsule)
    }

    @Test
    fun redactedLogFormatter_masksPhonesCookiesTokensAndPasswordsWhileKeepingMetrics() {
        val raw = """
            [移动] phone=13511111234 cmccssotoken=ABCD1234EFGH5678; uuid=UUID72H_XYZ9988; jsessionid-cmcc=JSID999988887777
            Cookie: cmccssotoken=ABCD1234EFGH5678; d.sid=SID_SECRET_VALUE
            {"mobilePassword":"MySecretPwd1","token_online":"TOKEN_ONLINE_998877","retCode":"000000"}
            Mobile shop.10086.cn (95项) 跳点 1.35G
        """.trimIndent()
        val sanitized = RedactedLogFormatter.redact(raw)
        assertFalse(sanitized.contains("13511111234"))
        assertTrue(sanitized.contains("135****1234"))
        assertFalse(sanitized.contains("ABCD1234EFGH5678"))
        assertFalse(sanitized.contains("UUID72H_XYZ9988"))
        assertFalse(sanitized.contains("MySecretPwd1"))
        assertFalse(sanitized.contains("TOKEN_ONLINE_998877"))
        assertTrue(sanitized.contains("retCode"))
        assertTrue(sanitized.contains("Mobile shop.10086.cn (95项) 跳点 1.35G"))
    }

    @Test
    fun sessionHealthAnalyzer_coversRemainingBranchesAccurately() {
        val unicomEcs = CarrierAccount(
            id = "u2", name = "U2", carrier = Carrier.UNICOM, authMode = AuthMode.WEB_COOKIE,
            cookie = "ecs_token=xyz999"
        )
        assertTrue(SessionHealthAnalyzer.analyze(unicomEcs).isLongLived)
        assertEquals("网厅凭证 · 在线续期", SessionHealthAnalyzer.analyze(unicomEcs).badgeText)

        val unicomWeak = CarrierAccount(
            id = "u3", name = "U3", carrier = Carrier.UNICOM, authMode = AuthMode.MANUAL_COOKIE,
            cookie = "foo=bar"
        )
        assertFalse(SessionHealthAnalyzer.analyze(unicomWeak).isLongLived)

        val mobileAppEnv = CarrierAccount(
            id = "m3", name = "M3", carrier = Carrier.MOBILE, authMode = AuthMode.PHONE_TOKEN,
            token = """{"reqBody":{"cellNum":"138"},"xk":"123"}"""
        )
        assertEquals("移动App 12.5 · 长效信封", SessionHealthAnalyzer.analyze(mobileAppEnv).badgeText)

        val mobileUuidOnly = CarrierAccount(
            id = "m4", name = "M4", carrier = Carrier.MOBILE, authMode = AuthMode.WEB_COOKIE,
            cookie = "uuid=only_72h_id"
        )
        assertEquals("微厅72h长效通道", SessionHealthAnalyzer.analyze(mobileUuidOnly).badgeText)

        val mobilePwd = CarrierAccount(
            id = "m5", name = "M5", carrier = Carrier.MOBILE, authMode = AuthMode.DIRECT_LOGIN,
            extraJson = """{"mobilePassword":"123456"}"""
        )
        assertEquals("服务密码自动重登", SessionHealthAnalyzer.analyze(mobilePwd).badgeText)

        val telecomV2Only = CarrierAccount(
            id = "t2", name = "T2", carrier = Carrier.TELECOM, authMode = AuthMode.DIRECT_LOGIN,
            extraJson = """{"v2":true}"""
        )
        assertEquals("电信App v2 · 加密长效", SessionHealthAnalyzer.analyze(telecomV2Only).badgeText)

        val telecomPair = CarrierAccount(
            id = "t3", name = "T3", carrier = Carrier.TELECOM, authMode = AuthMode.DIRECT_LOGIN,
            token = "18900001111:secretpass"
        )
        assertEquals("服务密码长效直连", SessionHealthAnalyzer.analyze(telecomPair).badgeText)
    }

    @Test
    fun redactedLogFormatter_handlesAuthorizationHeaderAndEmptyInput() {
        assertEquals("", RedactedLogFormatter.redact(""))
        val headerLog = "Authorization: Bearer TOP_SECRET_JWT_TOKEN_987654321\nretCode=0000"
        val out = RedactedLogFormatter.redact(headerLog)
        assertFalse(out.contains("TOP_SECRET_JWT_TOKEN_987654321"))
        assertTrue(out.contains("retCode=0000"))
    }

    @Test
    fun sessionHealthAnalyzer_recognizesUnicomBareTokenOnlineAlongsideEcsToken() {
        val unicomDual = CarrierAccount(
            id = "u_dual",
            name = "联通 5678",
            carrier = Carrier.UNICOM,
            authMode = AuthMode.DIRECT_LOGIN,
            cookie = "ecs_token=abc123; mut=999",
            token = "VERY_LONG_TOKEN_ONLINE_VALUE_123456#APP_ID_1",
            appId = "APP_ID_1"
        )
        val health = SessionHealthAnalyzer.analyze(unicomDual)
        assertTrue(health.isLongLived)
        assertEquals("App长效 · 30天自动续期", health.badgeText)
        assertEquals("token_online + ecs_token 双通道保活已就绪", health.detailText)
    }

    @Test
    fun backupCodec_maskedExportPreservesConfigWhileStrippingAllSecrets() {
        val accounts = listOf(
            CarrierAccount(
                id = "t_sec",
                name = "电信主卡",
                carrier = Carrier.TELECOM,
                authMode = AuthMode.DIRECT_LOGIN,
                phone = "18900001111",
                cookie = "SESSION=secret",
                token = "18900001111:rawtoken",
                extraJson = """{"v2":true,"telecomPassword":"topSecretPwd","token_online":"tok123"}"""
            )
        )
        val settings = MonitorSettings(
            billingCycleDay = 18,
            screenOffSlowPoll = false,
            doubleTapMiniCapsule = false
        )
        val maskedPayload = BackupCodec.encodeClipboardPayload(accounts, settings, includeSecrets = false)
        val decoded = BackupCodec.decodeBackup(maskedPayload)
        assertNotNull(decoded)
        val restoredAcc = decoded!!.first.single()
        assertEquals(BackupCodec.MASKED_SECRET, restoredAcc.cookie)
        assertEquals(BackupCodec.MASKED_SECRET, restoredAcc.token)
        assertFalse(restoredAcc.extraJson.contains("topSecretPwd"))
        assertFalse(restoredAcc.extraJson.contains("tok123"))
        assertEquals(18, decoded.second?.billingCycleDay)
        assertEquals(false, decoded.second?.screenOffSlowPoll)
        assertEquals(false, decoded.second?.doubleTapMiniCapsule)
    }

    @Test
    fun backupCodec_decodesUnprefixedJsonCleanly() {
        val raw = """{"schema":2,"settings":{"billingCycleDay":5,"refreshIntervalSec":20},"accounts":[{"id":"x1","name":"备用","carrier":"UNICOM","authMode":"MANUAL_COOKIE","cookie":"ecs_token=123"}]}"""
        val decoded = BackupCodec.decodeBackup(raw)
        assertNotNull(decoded)
        assertEquals(1, decoded!!.first.size)
        assertEquals("x1", decoded.first[0].id)
        assertEquals(5, decoded.second?.billingCycleDay)
        assertEquals(20, decoded.second?.refreshIntervalSec)
    }

    @Test
    fun redactedLogFormatter_preservesNonSensitiveParamsWhileRedactingSecrets() {
        val input = "GET https://shop.10086.cn?channelID=12003&retCode=000000&x-sign=AABBCCDD11223344"
        val out = RedactedLogFormatter.redact(input)
        assertTrue(out.contains("channelID=12003"))
        assertTrue(out.contains("retCode=000000"))
        assertFalse(out.contains("AABBCCDD11223344"))
    }

    @Test
    fun sessionHealthAnalyzer_handlesBlankAndMalformedExtraJsonSafely() {
        Carrier.entries.forEach { carrier ->
            val acc = CarrierAccount(
                id = "empty_${carrier.name}",
                name = carrier.shortName,
                carrier = carrier,
                authMode = AuthMode.WEB_COOKIE,
                extraJson = "{broken-json"
            )
            val info = SessionHealthAnalyzer.analyze(acc)
            assertFalse(info.isLongLived)
            assertTrue(info.badgeText.isNotBlank())
        }
    }

    @Test
    fun computeEffectivePollIntervalSec_capsScreenOffSlowPollForMobileAccounts() {
        assertEquals(30, FloatWindowService.computeEffectivePollIntervalSec(30, isInteractive = true, screenOffSlowPoll = true, hasMobileAccount = true))
        assertEquals(30, FloatWindowService.computeEffectivePollIntervalSec(30, isInteractive = false, screenOffSlowPoll = false, hasMobileAccount = true))
        assertEquals(120, FloatWindowService.computeEffectivePollIntervalSec(30, isInteractive = false, screenOffSlowPoll = true, hasMobileAccount = true))
        assertEquals(360, FloatWindowService.computeEffectivePollIntervalSec(120, isInteractive = false, screenOffSlowPoll = true, hasMobileAccount = true))
        assertEquals(480, FloatWindowService.computeEffectivePollIntervalSec(120, isInteractive = false, screenOffSlowPoll = true, hasMobileAccount = false))
    }

    @Test
    fun mobileClient_decryptWxPayload_handlesPlaintextFallbackGracefully() {
        val plain = """{"code":"000000","msg":"ok"}"""
        assertEquals(plain, MobileClient.decryptWxPayload(plain))
        assertEquals("", MobileClient.decryptWxPayload(""))
    }

    @Test
    fun mobileClient_generateWxUniFingerprint_producesFiveHyphenSegments() {
        val fp = MobileClient.generateWxUniFingerprint("Mozilla/5.0 Chrome/130.0", 1080, 2354)
        val parts = fp.split("-")
        assertEquals(5, parts.size)
        assertTrue(parts.all { it.isNotBlank() })
    }

    @Test
    fun sessionHealthAnalyzer_mobileDualChannelDetectsSsoAndWx72h() {
        val acc = CarrierAccount(
            id = "m_dual",
            name = "移动 1234",
            carrier = Carrier.MOBILE,
            authMode = AuthMode.WEB_COOKIE,
            cookie = "cmccssotoken=sso_123; jsessionid-cmcc=jsid_123; uuid=uuid_72h"
        )
        val health = SessionHealthAnalyzer.analyze(acc)
        assertTrue(health.isLongLived)
        assertEquals("SSO + 微厅72h双通道自愈", health.badgeText)
    }

    @Test
    fun mergePreservedCredentialsJson_preservesMobilePasswordAcrossWebViewBundleOverwrite() {
        val oldExtra = """{"deviceId":"dev123","mobilePassword":"654321"}"""
        val newWebViewBundle = """{"__bundle__":true,"planbal":"{\"retCode\":\"000000\"}"}"""
        val merged = FlowStorage.mergePreservedCredentialsJson(oldExtra, newWebViewBundle)
        val obj = org.json.JSONObject(merged)
        assertEquals("654321", obj.optString("mobilePassword"))
        assertEquals("dev123", obj.optString("deviceId"))
        assertTrue(obj.optBoolean("__bundle__"))
    }

    @Test
    fun mergePreservedCredentialsJson_allowsExplicitPasswordUpdate() {
        val oldExtra = """{"deviceId":"dev123","mobilePassword":"111111"}"""
        val explicitNew = """{"deviceId":"dev123","mobilePassword":"222222"}"""
        val merged = FlowStorage.mergePreservedCredentialsJson(oldExtra, explicitNew)
        val obj = org.json.JSONObject(merged)
        assertEquals("222222", obj.optString("mobilePassword"))
    }

    @Test
    fun mobileClient_resolveCmccAppUa_adaptsToAndroidAndIosEnvelopeFields() {
        val iosEnv = org.json.JSONObject("""{"cv":"12.6.2","sv":"26.1","st":"2"}""")
        assertEquals("ChinaMobile/12.6.2 (iPhone; iOS 26.1; Scale/3.00)", MobileClient.resolveCmccAppUaForTest(iosEnv))

        val androidEnv = org.json.JSONObject("""{"cv":"12.7.0","sv":"16","st":"1"}""")
        assertEquals("ChinaMobile/12.7.0 (Linux; Android 16)", MobileClient.resolveCmccAppUaForTest(androidEnv))

        assertEquals("CustomUA/1.0", MobileClient.resolveCmccAppUaForTest(iosEnv, "CustomUA/1.0"))
    }

    @Test
    fun mobileClient_tryParseCmccAutoLoginEnvelope_acceptsPlainAndEncryptedEnvelope() {
        val plain = """{"tel":"13500001234","xk":"XK_123","cv":"12.5.5"}"""
        assertEquals(plain, MobileClient.tryParseCmccAutoLoginEnvelope(plain))
        assertEquals("13500001234", MobileClient.tryExtractPhoneFromCmccEnvelope(plain))
    }

    @Test
    fun keepAliveCookieInspector_inspectPresentKeys_identifiesCarrierSecretsSafely() {
        val mobKeys = KeepAliveCookieInspector.inspectPresentKeys(
            carrier = Carrier.MOBILE,
            cookie = "cmccssotoken=tok123; jsessionid-cmcc=jsid456; uuid=u789",
            token = """{"tel":"13500001234","xk":"secret_xk"}""",
            extraJson = """{"mobilePassword":"999999"}"""
        )
        assertTrue(mobKeys.contains("autoLogin信封 ✓"))
        assertTrue(mobKeys.contains("服务密码 ✓"))
        assertTrue(mobKeys.contains("cmccssotoken ✓"))
        assertTrue(mobKeys.contains("jsessionid-cmcc ✓"))

        val unicomKeys = KeepAliveCookieInspector.inspectPresentKeys(
            carrier = Carrier.UNICOM,
            cookie = "ecs_token=abc",
            token = "long_tok#ChinaunicomMobileBusiness",
            extraJson = "{}"
        )
        assertTrue(unicomKeys.contains("token_online ✓"))
        assertTrue(unicomKeys.contains("ecs_token ✓"))
        assertTrue(unicomKeys.contains("appId ✓"))
    }

    @Test
    fun keepAliveCookieInspector_formatUptime_handlesZeroMinutesAndHours() {
        assertEquals("未建立", KeepAliveCookieInspector.formatUptime(0L))
        assertEquals("<1分钟", KeepAliveCookieInspector.formatUptime(42_000L))
        assertEquals("25分钟", KeepAliveCookieInspector.formatUptime(25 * 60_000L))
        assertEquals("2小时", KeepAliveCookieInspector.formatUptime(120 * 60_000L))
        assertEquals("3小时18分", KeepAliveCookieInspector.formatUptime(198 * 60_000L))
    }

    @Test
    fun keepAliveCookieInspector_buildRedactedInspectionReport_masksPhoneAndHidesSecrets() {
        val acc = CarrierAccount(
            id = "m_rep",
            name = "移动 1234",
            carrier = Carrier.MOBILE,
            authMode = AuthMode.DIRECT_LOGIN,
            phone = "13500001234",
            cookie = "cmccssotoken=RAW_SECRET_SSO_XYZ; jsessionid-cmcc=RAW_JSID_999",
            extraJson = """{"mobilePassword":"MY_SECRET_PIN"}"""
        )
        val stats = AccountKeepAliveStats(
            accountId = "m_rep",
            sessionStartMillis = 1_000_000L,
            lastSuccessMillis = 1_000_000L + 150 * 60_000L,
            ssoRenewCount = 4,
            bgHeartbeatCount = 6,
            consecutiveSuccessCount = 42,
            lastChannel = "SSO 静默续期"
        )
        val report = KeepAliveCookieInspector.buildRedactedInspectionReport(
            accounts = listOf(acc),
            statsMap = mapOf("m_rep" to stats),
            isBatteryWhitelisted = false,
            isOverlayRunning = true,
            nowMillis = 1_000_000L + 150 * 60_000L
        )
        assertTrue(report.contains("135****1234"))
        assertTrue(report.contains("2小时30分"))
        assertTrue(report.contains("续期 4次"))
        assertFalse(report.contains("13500001234"))
        assertFalse(report.contains("RAW_SECRET_SSO_XYZ"))
        assertFalse(report.contains("RAW_JSID_999"))
        assertFalse(report.contains("MY_SECRET_PIN"))
    }

    @Test
    fun keepAliveCookieInspector_classifyChannelLabel_mapsRawSummaries() {
        assertEquals("WebView 无感自愈", KeepAliveCookieInspector.classifyChannelLabel(Carrier.MOBILE, "Mobile shop.10086 [WebView自愈] (95项)"))
        assertEquals("SSO 静默续期", KeepAliveCookieInspector.classifyChannelLabel(Carrier.MOBILE, "Mobile shop.10086 [SSO续期] (95项)"))
        assertEquals("移动 App autoLogin", KeepAliveCookieInspector.classifyChannelLabel(Carrier.MOBILE, "Mobile App长效 (12项)"))
        assertEquals("联通长效通道", KeepAliveCookieInspector.classifyChannelLabel(Carrier.UNICOM, "Unicom App API"))
    }

    @Test
    fun hostBatchParser_extractsDeduplicatesAndSanitizesMultiFormatHosts() {
        val raw = """
            # Unicom & Mobile hosts
            https://pull.free.video.10010.com/live/stream?k=1
            m.client.10010.com:443, pull.free.video.10010.com
            http://wap.10086.cn:80/index.html // comment
            invalid_token_no_dot
            e.189.cn; sf1-cdn-tos.huoshanzstatic.com
        """.trimIndent()
        val parsed = HostBatchParser.parseHosts(raw, maxHosts = 10)
        assertEquals(
            listOf(
                "pull.free.video.10010.com",
                "m.client.10010.com",
                "wap.10086.cn",
                "e.189.cn",
                "sf1-cdn-tos.huoshanzstatic.com"
            ),
            parsed
        )
    }

    @Test
    fun hostBatchParser_capsMaxHostsAndHandlesBlankInput() {
        assertEquals(emptyList<String>(), HostBatchParser.parseHosts("   \n# only comment"))
        val many = (1..40).joinToString("\n") { "h$it.example.com" }
        val capped = HostBatchParser.parseHosts(many, maxHosts = 30)
        assertEquals(30, capped.size)
        assertEquals("h1.example.com", capped.first())
        assertEquals("h30.example.com", capped.last())
    }

    @Test
    fun keepAliveCookieInspector_hasMobileKeepAliveMaterial_detectsCredentialsCorrectly() {
        val blankMobile = CarrierAccount(
            id = "m1",
            name = "移动空白",
            carrier = Carrier.MOBILE,
            authMode = AuthMode.DIRECT_LOGIN
        )
        assertFalse(KeepAliveCookieInspector.hasMobileKeepAliveMaterial(blankMobile))

        val unicomWithCookie = CarrierAccount(
            id = "u1",
            name = "联通",
            carrier = Carrier.UNICOM,
            authMode = AuthMode.DIRECT_LOGIN,
            cookie = "ecs_token=abc"
        )
        assertFalse(KeepAliveCookieInspector.hasMobileKeepAliveMaterial(unicomWithCookie))

        val mobileCookie = blankMobile.copy(cookie = "cmccssotoken=xyz")
        assertTrue(KeepAliveCookieInspector.hasMobileKeepAliveMaterial(mobileCookie))

        val mobileAutoLogin = blankMobile.copy(token = "{\"tel\":\"13800138000\",\"xk\":\"abc\"}")
        assertTrue(KeepAliveCookieInspector.hasMobileKeepAliveMaterial(mobileAutoLogin))

        val mobileSavedPwdOnly = blankMobile.copy(extraJson = "{\"mobilePassword\":\"123456\"}")
        assertTrue(KeepAliveCookieInspector.hasMobileKeepAliveMaterial(mobileSavedPwdOnly))
    }

    @Test
    fun redactedLogFormatter_masksWecomWebhookSendKey() {
        val raw = "推送失败 POST https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=abcdef12-3456-7890-ghij"
        val out = RedactedLogFormatter.redact(raw)
        assertFalse(out.contains("abcdef12-3456-7890-ghij"))
        assertTrue(out.contains("webhook/send?key="))
    }

    @Test
    fun telecomClient_resolveSavedTelecomPassword_handlesBothKeysAndMalformedJson() {
        assertEquals("secret123", TelecomClient.resolveSavedTelecomPassword("""{"telecomPassword":"secret123"}"""))
        assertEquals("fallback456", TelecomClient.resolveSavedTelecomPassword("""{"password":"fallback456"}"""))
        assertEquals("primary111", TelecomClient.resolveSavedTelecomPassword("""{"telecomPassword":"primary111","password":"fallback456"}"""))
        assertEquals("", TelecomClient.resolveSavedTelecomPassword(""))
        assertEquals("", TelecomClient.resolveSavedTelecomPassword("{malformed"))
    }

    @Test
    fun sessionHealthAnalyzer_telecomRecognizesBothTelecomPasswordAndPasswordKeys() {
        val withGenericPassword = CarrierAccount(
            id = "t_pwd",
            name = "电信测试",
            carrier = Carrier.TELECOM,
            authMode = AuthMode.DIRECT_LOGIN,
            token = "tok123",
            extraJson = """{"v2":true,"password":"pwd123"}"""
        )
        assertEquals("电信App v2 + 密码双保险", SessionHealthAnalyzer.analyze(withGenericPassword).badgeText)

        val legacyWithTelecomPwd = CarrierAccount(
            id = "t_legacy",
            name = "电信旧版",
            carrier = Carrier.TELECOM,
            authMode = AuthMode.DIRECT_LOGIN,
            extraJson = """{"telecomPassword":"pwd123"}"""
        )
        assertEquals("服务密码长效直连", SessionHealthAnalyzer.analyze(legacyWithTelecomPwd).badgeText)
    }

    @Test
    fun mobileClient_shouldReusePersistedCmccAppCookie_skipsInvalidatedAndIncompleteCookies() {
        val valid = "JSESSIONID=a; UID=u; ticketID=t"
        assertTrue(MobileClient.shouldReusePersistedCmccAppCookie(valid, null))
        assertFalse(MobileClient.shouldReusePersistedCmccAppCookie(valid, valid))
        assertTrue(MobileClient.shouldReusePersistedCmccAppCookie("JSESSIONID=b; UID=u; ticketID=t2", valid))
        assertFalse(MobileClient.shouldReusePersistedCmccAppCookie("JSESSIONID=only", null))
        assertFalse(MobileClient.shouldReusePersistedCmccAppCookie("", null))
    }

    @Test
    fun unicomOnlineRecordReport_carriesOptionalRotatedCookieAndToken() {
        val report = com.iosflow.monitor.network.UnicomClient.OnlineRecordReport(
            queryTime = "2026-12-18 01:40:00",
            totalCount = 2,
            warmTip = "",
            records = emptyList(),
            updatedCookie = "ecs_token=newToken123; mut=1",
            updatedToken = "rotated_token_xyz"
        )
        assertEquals("ecs_token=newToken123; mut=1", report.updatedCookie)
        assertEquals("rotated_token_xyz", report.updatedToken)
    }

    @Test
    fun sessionHealthAnalyzer_distinguishesEncryptedCmccEnvelopeAppCookieAndH5Gateway() {
        val encryptedEnv = MobileClient.encryptCmccAppEnvelopeForTest(
            """{"tel":"13800138000","xk":"xkVal999","cid":"cid1","cv":"12.5.0"}"""
        )
        val envAcc = CarrierAccount(
            id = "m_env",
            name = "移动信封",
            carrier = Carrier.MOBILE,
            authMode = AuthMode.DIRECT_LOGIN,
            cookie = "JSESSIONID=s1; UID=u1; ticketID=t1",
            token = encryptedEnv
        )
        assertEquals("移动App 12.5 · 长效信封", SessionHealthAnalyzer.analyze(envAcc).badgeText)

        val appCookieOnly = CarrierAccount(
            id = "m_app_only",
            name = "移动App短期",
            carrier = Carrier.MOBILE,
            authMode = AuthMode.MANUAL_COOKIE,
            cookie = "JSESSIONID=s1; UID=u1; ticketID=t1",
            token = ""
        )
        val appOnlyHealth = SessionHealthAnalyzer.analyze(appCookieOnly)
        assertEquals("移动App会话 · 建议绑信封", appOnlyHealth.badgeText)
        assertFalse(appOnlyHealth.isLongLived)

        val h5GatewayAcc = CarrierAccount(
            id = "m_h5",
            name = "微厅网关",
            carrier = Carrier.MOBILE,
            authMode = AuthMode.DIRECT_LOGIN,
            cookie = "JSESSIONID=h5s; telNum=13800138000",
            token = "",
            extraJson = """{"mobileH5Gateway":true}"""
        )
        assertEquals("微厅App网关 · 约30分钟", SessionHealthAnalyzer.analyze(h5GatewayAcc).badgeText)
        assertTrue(KeepAliveCookieInspector.inspectPresentKeys(Carrier.MOBILE, h5GatewayAcc.cookie, "", "").contains("微厅App网关 ✓"))
    }

    @Test
    fun multiCarrierRepository_forwardsMultiHopRotationAndInvalidatesCleanly() {
        com.iosflow.monitor.network.MultiCarrierRepository.clearForwardedCacheForTest()
        val baseAcc = CarrierAccount(
            id = "u_rot",
            name = "联通轮换",
            carrier = Carrier.UNICOM,
            authMode = AuthMode.DIRECT_LOGIN,
            cookie = "ecs_token=c0",
            token = "t0"
        )
        com.iosflow.monitor.network.MultiCarrierRepository.recordCredentialRotation(
            accountId = "u_rot",
            previousCookie = "ecs_token=c0",
            updatedCookie = "ecs_token=c1",
            previousToken = "t0",
            updatedToken = "t1"
        )
        com.iosflow.monitor.network.MultiCarrierRepository.recordCredentialRotation(
            accountId = "u_rot",
            previousCookie = "ecs_token=c1",
            updatedCookie = "ecs_token=c2",
            previousToken = "t1",
            updatedToken = "t2"
        )
        val forwarded = com.iosflow.monitor.network.MultiCarrierRepository.resolveEffectiveAccount(baseAcc)
        assertEquals("ecs_token=c2", forwarded.cookie)
        assertEquals("t2", forwarded.token)

        com.iosflow.monitor.network.MultiCarrierRepository.invalidateAccount("u_rot")
        val afterInvalidate = com.iosflow.monitor.network.MultiCarrierRepository.resolveEffectiveAccount(baseAcc)
        assertEquals("ecs_token=c0", afterInvalidate.cookie)
        assertEquals("t0", afterInvalidate.token)
        com.iosflow.monitor.network.MultiCarrierRepository.clearForwardedCacheForTest()
    }

    @Test
    fun webhookAndRedaction_supportTelegramNtfyPushPlusAndMaskSecrets() {
        val tg = WebhookNotifier.buildWebhookRequestSpec(
            "https://api.telegram.org/bot123456:AAFakeSecretToken/sendMessage?chat_id=987654",
            "告警标题",
            "告警内容"
        )
        assertNotNull(tg)
        assertEquals("Telegram Bot", tg!!.providerLabel)
        assertEquals("https://api.telegram.org/bot123456:AAFakeSecretToken/sendMessage", tg.url)
        assertTrue(tg.jsonBody!!.contains("\"chat_id\":\"987654\""))

        val ntfy = WebhookNotifier.buildWebhookRequestSpec("https://ntfy.sh/my_secret_topic", "Title", "Body")
        assertNotNull(ntfy)
        assertEquals("ntfy 推送", ntfy!!.providerLabel)
        assertEquals("https://ntfy.sh/", ntfy.url)
        assertTrue(ntfy.jsonBody!!.contains("\"topic\":\"my_secret_topic\""))

        val pushPlus = WebhookNotifier.buildWebhookRequestSpec("https://www.pushplus.plus/abcdef123456", "T", "B")
        assertNotNull(pushPlus)
        assertEquals("PushPlus", pushPlus!!.providerLabel)
        assertEquals("https://www.pushplus.plus/send", pushPlus.url)
        assertTrue(pushPlus.jsonBody!!.contains("\"token\":\"abcdef123456\""))

        val rawLog = "tg=https://api.telegram.org/bot123456:AAFakeSecretToken/sendMessage?chat_id=987654 {\"jsessionid-cmcc\":\"secretCookie999\",\"telNum\":\"13812345678\"}"
        val redacted = RedactedLogFormatter.redact(rawLog)
        assertFalse(redacted.contains("AAFakeSecretToken"))
        assertFalse(redacted.contains("secretCookie999"))
        assertFalse(redacted.contains("13812345678"))
        assertFalse(redacted.contains("987654"))
    }

    @Test
    fun mobileClient_cmccPerPhoneMintCooldownBlocksBackToBackAutoLoginWithin65s() {
        MobileClient.clearCmccRiskStateForTest()
        val tel = "13800138000"
        val baseTime = 1_700_000_000_000L
        MobileClient.recordCmccMintSuccessForTest(tel, baseTime)
        val blocked30s = MobileClient.checkCmccRiskBlocked(tel, baseTime + 30_000L)
        assertNotNull(blocked30s)
        assertTrue(blocked30s!!.contains("233031防风控冷却中"))
        assertTrue(blocked30s.contains("35秒"))

        val afterCooldown = MobileClient.checkCmccRiskBlocked(tel, baseTime + 66_000L)
        assertEquals(null, afterCooldown)
        assertEquals(null, MobileClient.checkCmccRiskBlocked("13900139000", baseTime + 10_000L))
        MobileClient.clearCmccRiskStateForTest()
    }

    @Test
    fun mobileSilentReauth_mergeRenewedCookies_rejectsStaleJsessionIdAndAcceptsFreshJsessionId() {
        val staleOnly = com.iosflow.monitor.network.MobileSilentReauthHelper.mergeRenewedCookies(
            existingCookie = "cmccssotoken=SSO1; jsessionid-cmcc=OLD_JSID",
            domainCookies = listOf("other=1")
        )
        assertFalse(staleOnly.second)
        assertFalse(staleOnly.first.contains("OLD_JSID"))
        assertTrue(staleOnly.first.contains("cmccssotoken=SSO1"))

        val echoedOld = com.iosflow.monitor.network.MobileSilentReauthHelper.mergeRenewedCookies(
            existingCookie = "cmccssotoken=SSO1; jsessionid-cmcc=OLD_JSID",
            domainCookies = listOf("jsessionid-cmcc=OLD_JSID")
        )
        assertFalse(echoedOld.second)

        val renewed = com.iosflow.monitor.network.MobileSilentReauthHelper.mergeRenewedCookies(
            existingCookie = "cmccssotoken=SSO1; jsessionid-cmcc=OLD_JSID",
            domainCookies = listOf("jsessionid-cmcc=FRESH_JSID_999; shop_flag=1")
        )
        assertTrue(renewed.second)
        assertTrue(renewed.first.contains("jsessionid-cmcc=FRESH_JSID_999"))
        assertTrue(renewed.first.contains("cmccssotoken=SSO1"))
    }

    @Test
    fun mobileClient_buildH5GatewayKeepAliveOutcome_neverFlagsTransientNetworkFailureAsAuthExpired() {
        val networkFailedFlow = MobileClient.CmccBizQueryResult(
            ok = false,
            sessionExpired = false,
            rspBody = null,
            updatedCookie = "",
            errorMessage = "HTTP 502 Bad Gateway"
        )
        val transientOutcome = MobileClient.buildH5GatewayKeepAliveOutcome(
            initialCookie = "JSESSIONID=H5_1; telNum=13800138000",
            latestCookie = "JSESSIONID=H5_1; telNum=13800138000",
            localOk = false,
            localSessionExpired = false,
            flowResult = networkFailedFlow
        )
        assertFalse(transientOutcome.alive)
        assertFalse(transientOutcome.authExpired)
        assertEquals("微厅App网关网络波动", transientOutcome.channelNote)

        val expiredFlow = MobileClient.CmccBizQueryResult(
            ok = false,
            sessionExpired = true,
            rspBody = org.json.JSONObject("""{"retCode":"999999"}"""),
            updatedCookie = "",
            errorMessage = "会话已失效"
        )
        val expiredOutcome = MobileClient.buildH5GatewayKeepAliveOutcome(
            initialCookie = "JSESSIONID=H5_1; telNum=13800138000",
            latestCookie = "JSESSIONID=H5_1; telNum=13800138000",
            localOk = false,
            localSessionExpired = true,
            flowResult = expiredFlow
        )
        assertFalse(expiredOutcome.alive)
        assertTrue(expiredOutcome.authExpired)
        assertEquals("微厅App网关过期", expiredOutcome.channelNote)
    }

    @Test
    fun mobileClient_stripH5GatewayDeadCookies_removesJsessionIdAndTelNumWhilePreservingCmccSso() {
        val stripped = MobileClient.stripH5GatewayDeadCookies(
            "JSESSIONID=DEAD_123; telNum=13800138000; cmccssotoken=SSO_OK; other=val"
        )
        assertFalse(stripped.contains("JSESSIONID="))
        assertFalse(stripped.contains("telNum="))
        assertTrue(stripped.contains("cmccssotoken=SSO_OK"))
        assertTrue(stripped.contains("other=val"))

        val fallbackAccount = CarrierAccount(
            id = "h5-pwd-fallback",
            name = "移动H5Fallback",
            carrier = Carrier.MOBILE,
            authMode = AuthMode.DIRECT_LOGIN,
            phone = "13800138000",
            cookie = stripped,
            extraJson = """{"mobileH5Gateway":true}"""
        )
        assertFalse(MobileClient.isCmccH5GatewayAccount(fallbackAccount))
    }

    @Test
    fun sessionHealthAnalyzer_recognizesH5GatewayWithSavedPasswordDualProtection() {
        val dualAccount = CarrierAccount(
            id = "h5-dual",
            name = "移动双保险",
            carrier = Carrier.MOBILE,
            authMode = AuthMode.DIRECT_LOGIN,
            phone = "13800138000",
            cookie = "JSESSIONID=LIVE_1; telNum=13800138000",
            extraJson = """{"mobileH5Gateway":true,"mobilePassword":"enc:123456"}"""
        )
        val info = SessionHealthAnalyzer.analyze(dualAccount)
        assertFalse(info.isLongLived)
        assertEquals("微厅App网关 · 约30分钟", info.badgeText)
    }

    @Test
    fun telecomClient_canUseCapturedXhrFallback_blocksStaleReplayOnLiveAccountsAndNetworkErrors() {
        val offlineCapturedOnly = CarrierAccount(
            id = "ct-xhr",
            name = "电信离线导入",
            carrier = Carrier.TELECOM,
            authMode = AuthMode.WEB_COOKIE,
            extraJson = """{"fluxPackages":[]}"""
        )
        assertTrue(com.iosflow.monitor.network.TelecomClient.canUseCapturedXhrFallback(offlineCapturedOnly, onNetworkException = true))
        assertTrue(com.iosflow.monitor.network.TelecomClient.canUseCapturedXhrFallback(offlineCapturedOnly, onNetworkException = false))

        val liveFirstSync = CarrierAccount(
            id = "ct-live-init",
            name = "电信首轮",
            carrier = Carrier.TELECOM,
            authMode = AuthMode.WEB_COOKIE,
            cookie = "SESSION=abc",
            extraJson = """{"fluxPackages":[]}""",
            lastRefreshTime = 0L
        )
        assertFalse(com.iosflow.monitor.network.TelecomClient.canUseCapturedXhrFallback(liveFirstSync, onNetworkException = true))
        assertTrue(com.iosflow.monitor.network.TelecomClient.canUseCapturedXhrFallback(liveFirstSync, onNetworkException = false))

        val liveRefreshed = liveFirstSync.copy(lastRefreshTime = 1_700_000_000_000L)
        assertFalse(com.iosflow.monitor.network.TelecomClient.canUseCapturedXhrFallback(liveRefreshed, onNetworkException = true))
        assertFalse(com.iosflow.monitor.network.TelecomClient.canUseCapturedXhrFallback(liveRefreshed, onNetworkException = false))
    }

    @Test
    fun telecomClient_shouldRouteWebCookieAccountViaSavedPasswordToken_detectsUpgradedToken() {
        val webCookieOnly = CarrierAccount(
            id = "ct-cookie",
            name = "电信网厅",
            carrier = Carrier.TELECOM,
            authMode = AuthMode.WEB_COOKIE,
            cookie = "e189_cookie=1"
        )
        assertFalse(com.iosflow.monitor.network.TelecomClient.shouldRouteWebCookieAccountViaSavedPasswordToken(webCookieOnly))

        val upgradedCookieAndPwd = webCookieOnly.copy(
            token = "UPGRADED_TOKEN_XYZ",
            extraJson = """{"telecomPassword":"123456"}"""
        )
        assertTrue(com.iosflow.monitor.network.TelecomClient.shouldRouteWebCookieAccountViaSavedPasswordToken(upgradedCookieAndPwd))

        val directLoginAcc = upgradedCookieAndPwd.copy(authMode = AuthMode.DIRECT_LOGIN)
        assertFalse(com.iosflow.monitor.network.TelecomClient.shouldRouteWebCookieAccountViaSavedPasswordToken(directLoginAcc))
    }

    @Test
    fun sessionHealthAnalyzer_recognizesTelecomRawAppV1TokenAsLongLivedInsteadOfWebCookie() {
        val telecomRawToken = CarrierAccount(
            id = "ct-v1",
            name = "电信AppToken",
            carrier = Carrier.TELECOM,
            authMode = AuthMode.DIRECT_LOGIN,
            phone = "18900189000",
            token = "e1a2b3c4d5"
        )
        val info = SessionHealthAnalyzer.analyze(telecomRawToken)
        assertTrue(info.isLongLived)
        assertEquals("电信App Token直连", info.badgeText)
    }

    @Test
    fun unicomClient_isOnlineRefreshAuthExpired_distinguishesBusyAnd5xxFromRevokedToken() {
        assertFalse(com.iosflow.monitor.network.UnicomClient.isOnlineRefreshAuthExpired(502, "Bad Gateway"))
        assertFalse(com.iosflow.monitor.network.UnicomClient.isOnlineRefreshAuthExpired(504, ""))
        assertFalse(com.iosflow.monitor.network.UnicomClient.isOnlineRefreshAuthExpired(200, """{"code":"999999","dsc":"系统繁忙，请稍后再试"}"""))
        assertFalse(com.iosflow.monitor.network.UnicomClient.isOnlineRefreshAuthExpired(200, """{"code":"0000","dsc":"ok"}"""))

        assertTrue(com.iosflow.monitor.network.UnicomClient.isOnlineRefreshAuthExpired(401, "Unauthorized"))
        assertTrue(com.iosflow.monitor.network.UnicomClient.isOnlineRefreshAuthExpired(200, """{"code":"1","dsc":"您的账号在其他设备登录，请重新登录"}"""))
        assertTrue(com.iosflow.monitor.network.UnicomClient.isOnlineRefreshAuthExpired(200, """{"code":"ECS99999","dsc":"token已过期"}"""))
    }

    @Test
    fun hostBatchParser_extractsHostsFromClashRulesWildcardsJsonNodesAndUrls() {
        val raw = """
            payload:
              - '+.bilivideo.com'
              - DOMAIN-SUFFIX,*.mvideo.cn,DIRECT
              - .10010.com
            {"add":"1.1.1.1","host":"v.douyin.com:443","sni":"m.client.10010.com"}
        """.trimIndent()
        val parsed = HostBatchParser.parseHosts(raw, maxHosts = 20)
        assertEquals(
            listOf("bilivideo.com", "mvideo.cn", "10010.com", "v.douyin.com", "m.client.10010.com"),
            parsed
        )
    }

    @Test
    fun webhookNotifier_buildWebhookRequestSpec_redactsPhonesCookiesAndTokensAcrossProviders() {
        val rawTitle = "13500001234 会话已过期"
        val rawBody = "副卡 18600005678 掉线\nCookie: ecs_token=SECRET_ECS_ABC; token_online=TOKN_999"

        val barkSpec = WebhookNotifier.buildWebhookRequestSpec("https://api.day.app/MyBarkKey", rawTitle, rawBody)!!
        assertFalse(barkSpec.jsonBody!!.contains("13500001234"))
        assertFalse(barkSpec.jsonBody!!.contains("18600005678"))
        assertFalse(barkSpec.jsonBody!!.contains("SECRET_ECS_ABC"))
        assertFalse(barkSpec.jsonBody!!.contains("TOKN_999"))
        assertTrue(barkSpec.jsonBody!!.contains("135****1234"))
        assertTrue(barkSpec.jsonBody!!.contains("186****5678"))

        val getSpec = WebhookNotifier.buildWebhookRequestSpec("https://example.com/push?t={title}&b={body}", rawTitle, rawBody)!!
        assertFalse(getSpec.url.contains("13500001234"))
        assertFalse(getSpec.url.contains("SECRET_ECS_ABC"))
    }

    @Test
    fun webLogin_mergeDomainCookiesAndEnrichExtraJson_preservesMobileH5GatewaySessionOverStaleShopCookies() {
        val activeUrl = "https://wx.10086.cn/cmcc-service/app-pages/main/marginQuery?channelId=P00000140433"
        val merged = com.iosflow.monitor.ui.webview.mergeDomainCookieMapsForCarrier(
            carrier = Carrier.MOBILE,
            activeUrl = activeUrl,
            cookiesByUrl = listOf(
                "https://h.app.coc.10086.cn" to "JSESSIONID=H5_FRESH_SID_888; UID=u123",
                "https://wx.10086.cn" to "telNum=13500001234",
                "https://shop.10086.cn" to "JSESSIONID=STALE_SHOP_SID; jsessionid-cmcc=STALE_CMCC_JSID"
            )
        )
        assertTrue(merged.contains("JSESSIONID=H5_FRESH_SID_888"))
        assertFalse(merged.contains("STALE_SHOP_SID"))
        assertFalse(merged.contains("jsessionid-cmcc"))

        val extraJson = com.iosflow.monitor.ui.webview.enrichExtractedExtraJsonForWebLogin(
            carrier = Carrier.MOBILE,
            activeUrl = activeUrl,
            mergedCookie = merged,
            capturedExtraJson = "",
            detectedH5Xk = "XK_CAPTURED_999"
        )
        val obj = org.json.JSONObject(extraJson)
        assertTrue(obj.optBoolean("mobileH5Gateway"))
        assertEquals("XK_CAPTURED_999", obj.optString("mobileH5Xk"))
    }

    @Test
    fun webLogin_mergeDomainCookies_firstDomainWinsForUnicomAndTelecomActiveUrl() {
        val merged = com.iosflow.monitor.ui.webview.mergeDomainCookieMapsForCarrier(
            carrier = Carrier.UNICOM,
            activeUrl = "https://m.client.10010.com/mobileService/home",
            cookiesByUrl = listOf(
                "https://m.client.10010.com/mobileService/home" to "ecs_token=ACTIVE_ECS; devicedId=D1",
                "https://uac.10010.com" to "ecs_token=STALE_UAC_ECS; uac_only=1"
            )
        )
        assertTrue(merged.contains("ecs_token=ACTIVE_ECS"))
        assertFalse(merged.contains("STALE_UAC_ECS"))
        assertTrue(merged.contains("uac_only=1"))
    }

    @Test
    fun backupCodec_settingsRoundTripPreservesFull1To31BillingCycleDay() {
        val settings31 = com.iosflow.monitor.model.MonitorSettings(billingCycleDay = 31)
        val encoded = com.iosflow.monitor.data.BackupCodec.encodeClipboardPayload(
            accounts = emptyList(),
            settings = settings31,
            includeSecrets = true
        )
        val decoded = com.iosflow.monitor.data.BackupCodec.decodeBackup(encoded)!!
        assertEquals(31, decoded.second?.billingCycleDay)
    }

    @Test
    fun nativeSlider_decodeSliderBase64Bytes_decodesDataUriAndMultilineMimePayloadsOnPureJvm() {
        val payload = "hello_slider_bytes"
        val b64 = java.util.Base64.getEncoder().encodeToString(payload.toByteArray(Charsets.UTF_8))
        val multiline = "data:image/png;base64,${b64.take(8)}\r\n${b64.drop(8)}"
        val decoded = com.iosflow.monitor.ui.components.decodeSliderBase64Bytes(multiline)
        assertNotNull(decoded)
        assertEquals(payload, String(decoded!!, Charsets.UTF_8))
        assertEquals(null, com.iosflow.monitor.ui.components.decodeSliderBase64Bytes("data:image/png;base64,"))
    }

    @Test
    fun floatWindowService_clampOverlayCoordinates_rescuesOffscreenLandscapePositionBackIntoPortrait() {
        val (rightX, rightY) = com.iosflow.monitor.service.FloatWindowService.clampOverlayCoordinates(
            x = 2120,
            y = 980,
            viewWidth = 220,
            viewHeight = 96,
            screenWidth = 1080,
            screenHeight = 2354,
            edgeSnap = true,
            edgeMarginPx = 16
        )
        assertEquals(844, rightX)
        assertEquals(980, rightY)

        val (leftX, bottomY) = com.iosflow.monitor.service.FloatWindowService.clampOverlayCoordinates(
            x = -50,
            y = 3000,
            viewWidth = 220,
            viewHeight = 96,
            screenWidth = 1080,
            screenHeight = 2354,
            edgeSnap = true,
            edgeMarginPx = 16
        )
        assertEquals(16, leftX)
        assertEquals(2258, bottomY)
    }

    @Test
    fun unicomClient_buildClashAntiLeakRules_prunesCoveredSubdomainsRejectsGarbageAndKeepsValidIpv4Cidr() {
        val records = listOf(
            com.iosflow.monitor.network.UnicomClient.OnlineRecordEntry("通用流量", "v.qq.com", "", ""),
            com.iosflow.monitor.network.UnicomClient.OnlineRecordEntry("通用流量", "btrace.qq.com", "", ""),
            com.iosflow.monitor.network.UnicomClient.OnlineRecordEntry("通用流量", "qq.com", "", ""),
            com.iosflow.monitor.network.UnicomClient.OnlineRecordEntry("通用流量", "公网业务.", "", ""),
            com.iosflow.monitor.network.UnicomClient.OnlineRecordEntry("通用流量", "未知", "", ""),
            com.iosflow.monitor.network.UnicomClient.OnlineRecordEntry("通用流量", "999.999.999.999", "", ""),
            com.iosflow.monitor.network.UnicomClient.OnlineRecordEntry("通用流量", "111.206.25.10", "", ""),
            com.iosflow.monitor.network.UnicomClient.OnlineRecordEntry("定向免流", "mvideo.cn", "", "")
        )
        val rules = com.iosflow.monitor.network.UnicomClient.buildClashAntiLeakRules(records)
        assertTrue(rules.contains("DOMAIN-SUFFIX,qq.com,PROXY"))
        assertTrue(rules.contains("IP-CIDR,111.206.25.10/32,PROXY,no-resolve"))
        assertFalse(rules.contains("v.qq.com"))
        assertFalse(rules.contains("btrace.qq.com"))
        assertFalse(rules.contains("mvideo.cn"))
        assertFalse(rules.contains("999.999.999.999"))
        assertFalse(rules.contains("公网业务"))
    }

    @Test
    fun unicomClient_buildClashAntiLeakRules_extractsDomainsFromLabeledTextAndFullUrlsWithPorts() {
        val records = listOf(
            com.iosflow.monitor.network.UnicomClient.OnlineRecordEntry(
                "通用流量",
                "腾讯视频(apd-vlive.apdcdn.tc.qq.com)",
                "",
                ""
            ),
            com.iosflow.monitor.network.UnicomClient.OnlineRecordEntry(
                "通用流量",
                "https://api.bilibili.com:8443/x/web-interface/nav?mid=1",
                "",
                ""
            ),
            com.iosflow.monitor.network.UnicomClient.OnlineRecordEntry(
                "通用流量",
                "http://223.5.5.5:8080/dns-query",
                "",
                ""
            )
        )
        val rules = com.iosflow.monitor.network.UnicomClient.buildClashAntiLeakRules(records, targetPolicy = "DIRECT")
        assertTrue(rules.contains("DOMAIN-SUFFIX,apd-vlive.apdcdn.tc.qq.com,DIRECT"))
        assertTrue(rules.contains("DOMAIN-SUFFIX,api.bilibili.com,DIRECT"))
        assertTrue(rules.contains("IP-CIDR,223.5.5.5/32,DIRECT,no-resolve"))
    }

    @Test
    fun speedTest_sanitizeSpoofHostInput_extractsDomainFromUrlsRulesAndRejectsGarbage() {
        assertEquals(
            "pull.free.video.10086.cn",
            com.iosflow.monitor.ui.screens.sanitizeSpoofHostInput("https://pull.free.video.10086.cn:8080/live?a=1")
        )
        assertEquals(
            "m.client.10010.com",
            com.iosflow.monitor.ui.screens.sanitizeSpoofHostInput("DOMAIN-SUFFIX,m.client.10010.com,DIRECT")
        )
        assertEquals("", com.iosflow.monitor.ui.screens.sanitizeSpoofHostInput("中文混淆头"))
        assertEquals("", com.iosflow.monitor.ui.screens.sanitizeSpoofHostInput("   "))
        assertEquals("", com.iosflow.monitor.ui.screens.sanitizeSpoofHostInput("1.1.1.1"))
    }

    @Test
    fun speedTest_shouldPromptMeteredConfirmation_guardsDirectCellularAndHeavyQuotasButSkipsWifi() {
        assertFalse(
            com.iosflow.monitor.ui.screens.shouldPromptMeteredSpeedTestConfirmation(
                hasWifi = true,
                isDirectCellularWarning = false,
                spoofModeEnabled = false,
                maxTotalQuotaBytes = Long.MAX_VALUE,
                isUnlimitedQuota = true
            )
        )
        assertTrue(
            com.iosflow.monitor.ui.screens.shouldPromptMeteredSpeedTestConfirmation(
                hasWifi = false,
                isDirectCellularWarning = true,
                spoofModeEnabled = false,
                maxTotalQuotaBytes = 10L * 1024L * 1024L,
                isUnlimitedQuota = false
            )
        )
        assertFalse(
            com.iosflow.monitor.ui.screens.shouldPromptMeteredSpeedTestConfirmation(
                hasWifi = false,
                isDirectCellularWarning = true,
                spoofModeEnabled = true,
                maxTotalQuotaBytes = 26L * 1024L * 1024L,
                isUnlimitedQuota = false
            )
        )
        assertTrue(
            com.iosflow.monitor.ui.screens.shouldPromptMeteredSpeedTestConfirmation(
                hasWifi = false,
                isDirectCellularWarning = false,
                spoofModeEnabled = false,
                maxTotalQuotaBytes = 80L * 1024L * 1024L,
                isUnlimitedQuota = false
            )
        )
        assertTrue(
            com.iosflow.monitor.ui.screens.shouldPromptMeteredSpeedTestConfirmation(
                hasWifi = false,
                isDirectCellularWarning = false,
                spoofModeEnabled = true,
                maxTotalQuotaBytes = Long.MAX_VALUE,
                isUnlimitedQuota = true
            )
        )
    }

    @Test
    fun speedTest_formatIpTransitionNotice_respectsMaskIpToggle() {
        val unmaskedChanged = com.iosflow.monitor.ui.screens.formatSpeedTestIpTransitionNotice(
            beforeIp = "112.96.10.25",
            afterIp = "112.96.10.88",
            maskIp = false
        )
        assertEquals("已切换 IP：112.96.10.25 → 112.96.10.88", unmaskedChanged)

        val maskedChanged = com.iosflow.monitor.ui.screens.formatSpeedTestIpTransitionNotice(
            beforeIp = "112.96.10.25",
            afterIp = "112.96.10.88",
            maskIp = true
        )
        assertFalse(maskedChanged.contains("112.96.10.25"))
        assertFalse(maskedChanged.contains("112.96.10.88"))
        assertTrue(maskedChanged.startsWith("已切换 IP："))

        val maskedSame = com.iosflow.monitor.ui.screens.formatSpeedTestIpTransitionNotice(
            beforeIp = "112.96.10.25",
            afterIp = "112.96.10.25",
            maskIp = true
        )
        assertFalse(maskedSame.contains("112.96.10.25"))
        assertTrue(maskedSame.startsWith("IP 未变化"))
    }

    @Test
    fun flowCalculator_buildShareableSnapshotSummary_showsUncappedQuotaAndMasksEmbeddedPhonesAcrossFields() {
        val snap = FlowSnapshot(
            accountId = "acc_uncapped",
            carrier = Carrier.TELECOM,
            packageName = "尊享不限量13800138000",
            queryTimeMillis = 1_700_000_000_000L,
            totalUsedMb = 2048.0,
            totalRemainMb = 0.0,
            totalQuotaMb = 0.0,
            domesticUsedMb = 2048.0,
            domesticRemainMb = 0.0,
            directUsedMb = 0.0,
            directRemainMb = 0.0,
            publicFreeUsedMb = 0.0,
            items = listOf(
                SubPackageItem(
                    title = "国内不限量套餐13500001111",
                    category = BucketCategory.DOMESTIC,
                    usedMb = 2048.0,
                    remainMb = 0.0,
                    totalMb = 0.0,
                    isUnlimited = true
                )
            ),
            balanceText = "88.00元",
            voiceText = "500分钟",
            pointsText = "120",
            networkMetaText = "主号13912345678 · 签约1000Mbps"
        )
        val summary = FlowCalculator.buildShareableSnapshotSummary(
            accountLabel = "主卡18600005678",
            snapshot = snap,
            flowDiff = null
        )
        assertTrue(summary.contains("余量 不限量"))
        assertFalse(summary.contains("余量 0.00M"))
        assertTrue(summary.contains("186****5678"))
        assertTrue(summary.contains("138****8000"))
        assertTrue(summary.contains("139****5678"))
        assertTrue(summary.contains("135****1111"))
        assertFalse(summary.contains("18600005678"))
        assertFalse(summary.contains("13800138000"))
        assertFalse(summary.contains("13912345678"))
        assertFalse(summary.contains("13500001111"))
    }

    @Test
    fun keepAliveCookieInspector_buildRedactedInspectionReport_masksEmbeddedPhonesInNicknameAndChannel() {
        val acc = CarrierAccount(
            id = "mob_w27",
            name = "备用卡13511111234",
            carrier = Carrier.MOBILE,
            authMode = AuthMode.WEB_COOKIE,
            phone = "13511111234",
            cookie = "cmccssotoken=tok123; uuid=u1"
        )
        val stats = AccountKeepAliveStats(
            accountId = acc.id,
            sessionStartMillis = 1_700_000_000_000L,
            lastSuccessMillis = 1_700_003_600_000L,
            consecutiveSuccessCount = 5,
            lastChannel = "通道13511111234"
        )
        val report = com.iosflow.monitor.network.KeepAliveCookieInspector.buildRedactedInspectionReport(
            accounts = listOf(acc),
            statsMap = mapOf(acc.id to stats),
            isBatteryWhitelisted = true,
            isOverlayRunning = true,
            nowMillis = 1_700_003_600_000L
        )
        assertTrue(report.contains("135****1234"))
        assertFalse(report.contains("13511111234"))
    }

    @Test
    fun flowCalculator_resolvePrimaryQuotaDisplay_distinguishesUncappedUnlimitedFromCappedDepleted() {
        val cappedDepleted = FlowSnapshot(
            accountId = "a1",
            carrier = Carrier.UNICOM,
            packageName = "限额套餐",
            queryTimeMillis = 1L,
            totalUsedMb = 10240.0,
            totalRemainMb = 0.0,
            totalQuotaMb = 10240.0,
            domesticUsedMb = 10240.0,
            domesticRemainMb = 0.0,
            directUsedMb = 0.0,
            directRemainMb = 0.0,
            publicFreeUsedMb = 0.0,
            items = listOf(
                SubPackageItem("国内通用流量", BucketCategory.DOMESTIC, usedMb = 10240.0, remainMb = 0.0, totalMb = 10240.0)
            )
        )
        val cappedRes = FlowCalculator.resolvePrimaryQuotaDisplay(cappedDepleted)
        assertTrue(cappedRes.isDepleted)
        assertEquals("通余", cappedRes.label)
        assertEquals("0.00M", cappedRes.valueText)

        val uncapped = cappedDepleted.copy(
            items = listOf(
                SubPackageItem("国内不限量", BucketCategory.DOMESTIC, usedMb = 2048.0, remainMb = 0.0, totalMb = 0.0, isUnlimited = true)
            ),
            domesticUsedMb = 2048.0
        )
        val uncappedRes = FlowCalculator.resolvePrimaryQuotaDisplay(uncapped)
        assertFalse(uncappedRes.isDepleted)
        assertEquals("通用", uncappedRes.label)
        assertEquals("2.0G", uncappedRes.valueText)
    }

    @Test
    fun webhookNotifier_supportsDiscordAndGotifyProvidersWithRedactedPayloads() {
        val discord = WebhookNotifier.buildWebhookRequestSpec(
            rawUrl = "https://discord.com/api/webhooks/123456/secret_hook",
            title = "联通跳点",
            body = "手机号 18600005678 触发告警"
        )!!
        assertEquals("Discord Webhook", discord.providerLabel)
        assertEquals("POST", discord.method)
        assertTrue(discord.jsonBody!!.contains("\"content\""))
        assertTrue(discord.jsonBody!!.contains("186****5678"))
        assertFalse(discord.jsonBody!!.contains("18600005678"))

        val gotify = WebhookNotifier.buildWebhookRequestSpec(
            rawUrl = "https://push.example.com/message?token=GOTIFY_SECRET",
            title = "VPN断开",
            body = "请检查 13511111234 代理通道"
        )!!
        assertEquals("Gotify 推送", gotify.providerLabel)
        assertEquals("POST", gotify.method)
        assertTrue(gotify.jsonBody!!.contains("\"priority\":8"))
        assertTrue(gotify.jsonBody!!.contains("135****1234"))
        assertFalse(gotify.jsonBody!!.contains("13511111234"))
    }

    @Test
    fun mobileSilentReauth_mergeRenewedCookies_replacesStaleJsessionidAndDetectsFreshMint() {
        val (freshMerged, hasFresh) = com.iosflow.monitor.network.MobileSilentReauthHelper.mergeRenewedCookies(
            existingCookie = "cmccssotoken=SSO1; jsessionid-cmcc=OLD_JSID",
            domainCookies = listOf("jsessionid-cmcc=NEW_JSID; route=r1")
        )
        assertTrue(hasFresh)
        assertTrue(freshMerged.contains("cmccssotoken=SSO1"))
        assertTrue(freshMerged.contains("jsessionid-cmcc=NEW_JSID"))
        assertFalse(freshMerged.contains("OLD_JSID"))

        val (_, sameFresh) = com.iosflow.monitor.network.MobileSilentReauthHelper.mergeRenewedCookies(
            existingCookie = "cmccssotoken=SSO1; jsessionid-cmcc=OLD_JSID",
            domainCookies = listOf("jsessionid-cmcc=OLD_JSID")
        )
        assertFalse(sameFresh)
    }

    @Test
    fun multiCarrierRepository_resolveEffectiveAccount_forwardsRotatedCookieAndTokenAcrossKeepAliveLoops() {
        com.iosflow.monitor.network.MultiCarrierRepository.clearForwardedCacheForTest()
        try {
            com.iosflow.monitor.network.MultiCarrierRepository.recordCredentialRotation(
                accountId = "acc_rot",
                previousCookie = "C1",
                updatedCookie = "C2",
                previousToken = "T1",
                updatedToken = "T2"
            )
            val staleAcc = CarrierAccount(
                id = "acc_rot",
                name = "测试卡",
                carrier = Carrier.MOBILE,
                authMode = AuthMode.WEB_COOKIE,
                cookie = "C1",
                token = "T1"
            )
            val resolved = com.iosflow.monitor.network.MultiCarrierRepository.resolveEffectiveAccount(staleAcc)
            assertEquals("C2", resolved.cookie)
            assertEquals("T2", resolved.token)
        } finally {
            com.iosflow.monitor.network.MultiCarrierRepository.clearForwardedCacheForTest()
        }
    }

    @Test
    fun accountEditor_updateSavedServicePasswordInExtraJson_preservesH5GatewayAndAllowsClearingPassword() {
        val h5Extra = """{"mobileH5Gateway":true,"mobileH5Xk":"xk1"}"""
        val withPwd = com.iosflow.monitor.ui.screens.updateSavedServicePasswordInExtraJson(
            existingExtraJson = h5Extra,
            carrier = Carrier.MOBILE,
            rawPassword = " 654321 "
        )
        val objWithPwd = org.json.JSONObject(withPwd)
        assertTrue(objWithPwd.optBoolean("mobileH5Gateway", false))
        assertEquals("xk1", objWithPwd.optString("mobileH5Xk"))
        assertEquals("654321", objWithPwd.optString("mobilePassword"))

        val cleared = com.iosflow.monitor.ui.screens.updateSavedServicePasswordInExtraJson(
            existingExtraJson = withPwd,
            carrier = Carrier.MOBILE,
            rawPassword = ""
        )
        val objCleared = org.json.JSONObject(cleared)
        assertTrue(objCleared.optBoolean("mobileH5Gateway", false))
        assertEquals("", objCleared.optString("mobilePassword"))
    }

    @Test
    fun flowStorage_mergePreservedCredentialsJson_doesNotLeakH5GatewayFlagOntoWebSsoOrResurrectClearedPassword() {
        val oldH5 = """{"mobileH5Gateway":true,"mobileH5Xk":"xk1","mobilePassword":"OLD"}"""
        val newWebSso = """{"deviceId":"dev1"}"""
        val mergedWebObj = org.json.JSONObject(FlowStorage.mergePreservedCredentialsJson(oldH5, newWebSso))
        assertEquals("OLD", mergedWebObj.optString("mobilePassword"))
        assertEquals("dev1", mergedWebObj.optString("deviceId"))
        assertFalse(mergedWebObj.optBoolean("mobileH5Gateway", false))
        assertFalse(mergedWebObj.has("mobileH5Xk"))

        val clearedNew = """{"mobileH5Gateway":true,"mobilePassword":""}"""
        val mergedClearedObj = org.json.JSONObject(FlowStorage.mergePreservedCredentialsJson(oldH5, clearedNew))
        assertTrue(mergedClearedObj.optBoolean("mobileH5Gateway", false))
        assertEquals("", mergedClearedObj.optString("mobilePassword"))
    }

    @Test
    fun multiCarrierRepository_invalidateAccount_clearsForwardedCredentialsAndCarrierCaches() {
        com.iosflow.monitor.network.MultiCarrierRepository.recordCredentialRotation(
            accountId = "acc_inv",
            previousCookie = "C1",
            updatedCookie = "C2",
            previousToken = "T1",
            updatedToken = "T2"
        )
        com.iosflow.monitor.network.MultiCarrierRepository.invalidateAccount("acc_inv", "13800138000")
        val raw = CarrierAccount(
            id = "acc_inv",
            name = "测试卡",
            carrier = Carrier.MOBILE,
            authMode = AuthMode.WEB_COOKIE,
            phone = "13800138000",
            cookie = "C1",
            token = "T1"
        )
        val res = com.iosflow.monitor.network.MultiCarrierRepository.resolveEffectiveAccount(raw)
        assertEquals("C1", res.cookie)
        assertEquals("T1", res.token)
    }

    @Test
    fun telecomClient_isTelecomErrorAuthExpired_ignoresTransientTimeoutButCatchesLoginTimeoutAndCodes() {
        val transientTimeout = org.json.JSONObject("""{"resultCode":"-1","resultMsg":"系统请求超时，请稍后再试"}""")
        assertFalse(com.iosflow.monitor.network.TelecomClient.isTelecomErrorAuthExpired(transientTimeout))

        val loginTimeout = org.json.JSONObject("""{"resultCode":"-1","resultMsg":"登录超时，请重新登录"}""")
        assertTrue(com.iosflow.monitor.network.TelecomClient.isTelecomErrorAuthExpired(loginTimeout))

        val expiredHeaderCode = org.json.JSONObject("""{"headerInfos":{"code":"X201","reason":"Gateway timeout"}}""")
        assertTrue(com.iosflow.monitor.network.TelecomClient.isTelecomErrorAuthExpired(expiredHeaderCode))
    }

    @Test
    fun hostProbeSheet_sanitizeProbeHostInput_extractsDomainFromLabeledTextAndRejectsGarbage() {
        assertEquals(
            "pull.free.video.10010.com",
            com.iosflow.monitor.ui.screens.sanitizeProbeHostInput("联通免流: https://pull.free.video.10010.com:443/path?x=1")
        )
        assertEquals(
            "",
            com.iosflow.monitor.ui.screens.sanitizeProbeHostInput("中文注释 无域名")
        )
        assertEquals(
            "",
            com.iosflow.monitor.ui.screens.sanitizeProbeHostInput("-invalid-.example.com")
        )
    }

    @Test
    fun carrierWebLoginDialog_mobileH5GatewayUaAndAutoExtractReadiness() {
        val h5Url = "https://wx.10086.cn/cmcc-service/app-pages/main/marginQuery?yx=1615445004"
        val shopUrl = "https://shop.10086.cn/i/?f=packremainqry"
        assertTrue(
            com.iosflow.monitor.ui.webview.resolveCarrierWebLoginUserAgent(Carrier.MOBILE, h5Url)
                .contains("Mobile Safari")
        )
        assertFalse(
            com.iosflow.monitor.ui.webview.resolveCarrierWebLoginUserAgent(Carrier.MOBILE, shopUrl)
                .contains("Mobile Safari")
        )
        assertTrue(
            com.iosflow.monitor.ui.webview.isReadyForMobileH5GatewayAutoExtract(
                carrier = Carrier.MOBILE,
                activeUrl = h5Url,
                mergedCookie = "JSESSIONID=abc123; telNum=13800138000"
            )
        )
        assertFalse(
            com.iosflow.monitor.ui.webview.isReadyForMobileH5GatewayAutoExtract(
                carrier = Carrier.MOBILE,
                activeUrl = h5Url,
                mergedCookie = "JSESSIONID=abc123; telNum=13800138000; jsessionid-cmcc=xyz"
            )
        )
    }

    @Test
    fun flowCalculator_formatAggregateDomesticRemainText_handlesMeteredMixedAndUnlimitedCards() {
        val metered = FlowSnapshot(
            accountId = "m1",
            carrier = Carrier.UNICOM,
            packageName = "联通卡",
            queryTimeMillis = 1L,
            totalUsedMb = 100.0,
            totalRemainMb = 512.0,
            totalQuotaMb = 612.0,
            domesticUsedMb = 100.0,
            domesticRemainMb = 512.0,
            directUsedMb = 0.0,
            directRemainMb = 0.0,
            publicFreeUsedMb = 0.0,
            items = emptyList()
        )
        val unlimited = FlowSnapshot(
            accountId = "u1",
            carrier = Carrier.TELECOM,
            packageName = "不限量卡",
            queryTimeMillis = 1L,
            totalUsedMb = 2048.0,
            totalRemainMb = 0.0,
            totalQuotaMb = 2048.0,
            domesticUsedMb = 2048.0,
            domesticRemainMb = 0.0,
            directUsedMb = 0.0,
            directRemainMb = 0.0,
            publicFreeUsedMb = 0.0,
            items = listOf(SubPackageItem("无限流量包", BucketCategory.UNLIMITED, 2048.0, 0.0, 2048.0, isUnlimited = true))
        )
        assertEquals("512M", FlowCalculator.formatAggregateDomesticRemainText(listOf(metered)))
        assertEquals("不限量", FlowCalculator.formatAggregateDomesticRemainText(listOf(unlimited)))
        assertEquals("512M+不限", FlowCalculator.formatAggregateDomesticRemainText(listOf(metered, unlimited)))
    }

    @Test
    fun bootCompletedReceiver_shouldAutoStartOverlayForAction_doesNotForceStartOnPackageReplaceWhenDisabled() {
        assertFalse(
            com.iosflow.monitor.service.shouldAutoStartOverlayForAction(
                action = android.content.Intent.ACTION_MY_PACKAGE_REPLACED,
                isOverlayDesired = false,
                autoStartOnBoot = true
            )
        )
        assertTrue(
            com.iosflow.monitor.service.shouldAutoStartOverlayForAction(
                action = android.content.Intent.ACTION_MY_PACKAGE_REPLACED,
                isOverlayDesired = true,
                autoStartOnBoot = false
            )
        )
        assertTrue(
            com.iosflow.monitor.service.shouldAutoStartOverlayForAction(
                action = android.content.Intent.ACTION_BOOT_COMPLETED,
                isOverlayDesired = false,
                autoStartOnBoot = true
            )
        )
    }

    @Test
    fun flowStorage_sanitizeSinglePollStepDeltaAndSsoRenewalCounting() {
        assertEquals(0.0, FlowStorage.sanitizeSinglePollStepDelta(Double.NaN, 20_480.0), 0.0001)
        assertEquals(0.0, FlowStorage.sanitizeSinglePollStepDelta(Double.POSITIVE_INFINITY, 20_480.0), 0.0001)
        assertEquals(0.0, FlowStorage.sanitizeSinglePollStepDelta(25_000.0, 20_480.0), 0.0001)
        assertEquals(12.5, FlowStorage.sanitizeSinglePollStepDelta(12.5, 20_480.0), 0.0001)

        assertTrue(FlowStorage.shouldCountSnapshotAsSsoRenewal("Mobile shop.10086 [SSO续期] (3项)", null))
        assertFalse(FlowStorage.shouldCountSnapshotAsSsoRenewal("Mobile App长效 (3项)", null))
        assertTrue(FlowStorage.shouldCountSnapshotAsSsoRenewal("Mobile App长效 (3项)", "JSESSIONID=abc"))
    }

    @Test
    fun flowCalculator_buildCycleForecastSummary_distinguishesUnlimitedFromDepletedDomesticQuota() {
        val unlimitedSnap = FlowSnapshot(
            accountId = "u1",
            carrier = Carrier.UNICOM,
            packageName = "畅享不限量",
            queryTimeMillis = 1L,
            totalUsedMb = 2048.0,
            totalRemainMb = 0.0,
            totalQuotaMb = 2048.0,
            domesticUsedMb = 2048.0,
            domesticRemainMb = 0.0,
            directUsedMb = 0.0,
            directRemainMb = 0.0,
            publicFreeUsedMb = 0.0,
            items = listOf(SubPackageItem("无限通用包", BucketCategory.UNLIMITED, 2048.0, 0.0, 2048.0, isUnlimited = true))
        )
        val unlimitedMsg = FlowCalculator.buildCycleForecastSummary(unlimitedSnap, 1, emptyList(), daysLeftOverride = 8)
        assertTrue(unlimitedMsg.contains("不限量套餐生效中"))
        assertTrue(unlimitedMsg.contains("账期余 8 天"))

        val depletedSnap = FlowSnapshot(
            accountId = "d1",
            carrier = Carrier.UNICOM,
            packageName = "定额卡",
            queryTimeMillis = 1L,
            totalUsedMb = 1024.0,
            totalRemainMb = 0.0,
            totalQuotaMb = 1024.0,
            domesticUsedMb = 1024.0,
            domesticRemainMb = 0.0,
            directUsedMb = 0.0,
            directRemainMb = 0.0,
            publicFreeUsedMb = 0.0,
            items = listOf(SubPackageItem("全国通用流量", BucketCategory.DOMESTIC, 1024.0, 0.0, 1024.0, isUnlimited = false))
        )
        val depletedMsg = FlowCalculator.buildCycleForecastSummary(depletedSnap, 1, emptyList(), daysLeftOverride = 8)
        assertTrue(depletedMsg.contains("国内通用余量已耗尽"))
        assertTrue(depletedMsg.contains("账期余 8 天"))
    }

    @Test
    fun uiFormatters_formatFlowSizeAndFormatHistoryMb_guardNanInfiniteAndNegativeZero() {
        assertEquals("0.00 MB", com.iosflow.monitor.ui.components.formatFlowSize(Double.NaN))
        assertEquals("0.00 MB", com.iosflow.monitor.ui.components.formatFlowSize(Double.POSITIVE_INFINITY))
        assertEquals("0.00MB", com.iosflow.monitor.ui.screens.formatHistoryMb(Double.NaN))
        assertEquals("0.00MB", com.iosflow.monitor.ui.screens.formatHistoryMb(-5.0))
        assertEquals("1.50GB", com.iosflow.monitor.ui.screens.formatHistoryMb(1536.0))
    }

    @Test
    fun httpClientProvider_mergeCookies_ignoresLiteralNullForProtectedAuthCookiesAndClearsNormalCookies() {
        val initial = "cmccssotoken=realSso12345; ecs_token=realEcs999; temp_flag=yes"
        val merged = com.iosflow.monitor.network.HttpClientProvider.mergeCookies(
            initial,
            listOf(
                "cmccssotoken=null; Path=/",
                "ecs_token=\"null\"; Path=/",
                "temp_flag=null; Path=/"
            )
        )
        assertEquals(
            "realSso12345",
            com.iosflow.monitor.network.HttpClientProvider.extractCookieValue(merged, "cmccssotoken")
        )
        assertEquals(
            "realEcs999",
            com.iosflow.monitor.network.HttpClientProvider.extractCookieValue(merged, "ecs_token")
        )
        assertEquals(
            null,
            com.iosflow.monitor.network.HttpClientProvider.extractCookieValue(merged, "temp_flag")
        )
    }

    @Test
    fun redactedLogFormatter_redact_masksDiscordWebhookAndGotifyTokens() {
        val sample = "POST https://discord.com/api/webhooks/1234567890/SecretDiscordToken_Abc123 " +
            "and https://gotify.example.com/message?token=GotifySecret987654"
        val redacted = RedactedLogFormatter.redact(sample)
        assertFalse(redacted.contains("SecretDiscordToken_Abc123"))
        assertFalse(redacted.contains("GotifySecret987654"))
        assertTrue(redacted.contains("https://discord.com/api/webhooks/1234567890/"))
        assertTrue(redacted.contains("****"))
    }

    @Test
    fun cookieAndBackup_maskedRestorePreviewAndSettingsRoundTripPreservesAllFields() {
        val custom = MonitorSettings(
            refreshIntervalSec = 15,
            touchThrough = true,
            compactOverlay = true,
            floatX = 128,
            floatY = 440,
            alertThresholdMb = 25.5,
            alertMode = com.iosflow.monitor.model.AlertMode.VIBRATE,
            rootAutoDisableData = true,
            hideFromRecents = true,
            themePreference = com.iosflow.monitor.model.ThemePreference.DARK,
            disclaimerAccepted = true,
            accentPreset = 2,
            showOverlayNetSpeed = false,
            showOverlayPollCount = false,
            overlayEdgeSnap = false,
            overlayAlphaPermille = 780,
            autoStartOnBoot = true,
            billingCycleDay = 18,
            screenOffSlowPoll = false,
            doubleTapMiniCapsule = false,
            vpnDropAlertEnabled = true,
            lowQuotaAlertMb = 1024.0,
            webhookUrl = "https://discord.com/api/webhooks/999/TokenABC",
            hideOverlayInApp = false
        )
        val jsonStr = BackupCodec.settingsToJson(custom).toString()
        val parsed = BackupCodec.parseSettings(jsonStr)
        assertEquals(custom, parsed)

        val maskedAccount = CarrierAccount(
            id = "a_mask",
            name = "主卡",
            carrier = Carrier.MOBILE,
            authMode = AuthMode.DIRECT_LOGIN,
            phone = "13800138000",
            cookie = "cmccssotoken=secretValue123"
        )
        val maskedPayload = BackupCodec.encodeClipboardPayload(
            accounts = listOf(maskedAccount),
            settings = custom,
            includeSecrets = false
        )
        val preview = BackupCodec.buildRestorePreviewMessage(maskedPayload)
        assertNotNull(preview)
        assertTrue(preview!!.contains("脱敏配置分享"))
    }

    @Test
    fun flowStorage_applyRotatedCredentialsToAccount_preservesAppIdSuffixAndSyncsExtraJsonTokenOnline() {
        val acc = CarrierAccount(
            id = "u_rot",
            name = "联通",
            carrier = Carrier.UNICOM,
            authMode = AuthMode.DIRECT_LOGIN,
            phone = "18600005678",
            cookie = "ecs_token=oldEcs; ecs_acc=oldAcc",
            token = "oldOnlineTok#APP999",
            appId = "",
            extraJson = """{"token_online":"oldOnlineTok","token":"oldOnlineTok"}"""
        )
        val rotated = FlowStorage.applyRotatedCredentialsToAccount(
            existing = acc,
            updatedCookieRaw = "ecs_token=newEcs; ecs_acc=newAcc",
            updatedTokenRaw = "newOnlineTok"
        )
        assertEquals("ecs_token=newEcs; ecs_acc=newAcc", rotated.cookie)
        assertEquals("newOnlineTok#APP999", rotated.token)
        assertEquals("APP999", rotated.appId)
        val extraObj = org.json.JSONObject(rotated.extraJson)
        assertEquals("newOnlineTok", extraObj.optString("token_online"))
        assertEquals("newOnlineTok", extraObj.optString("token"))
    }

    @Test
    fun flowStorage_applyRotatedCredentialsToAccount_clearsTelecomV2FlagOnlyWhenRequested() {
        val acc = CarrierAccount(
            id = "t_rot",
            name = "电信",
            carrier = Carrier.TELECOM,
            authMode = AuthMode.DIRECT_LOGIN,
            phone = "18900001234",
            token = "oldTok",
            extraJson = """{"v2":true,"token":"oldTok"}"""
        )
        val keepV2 = FlowStorage.applyRotatedCredentialsToAccount(acc, null, "newTok", clearTelecomV2Flag = false)
        assertTrue(org.json.JSONObject(keepV2.extraJson).optBoolean("v2", false))
        assertEquals("newTok", org.json.JSONObject(keepV2.extraJson).optString("token"))

        val clearedV2 = FlowStorage.applyRotatedCredentialsToAccount(acc, null, "newTok", clearTelecomV2Flag = true)
        assertFalse(org.json.JSONObject(clearedV2.extraJson).optBoolean("v2", true))
    }

    @Test
    fun flowCalculator_computeDiff_rejectsCrossAccountSnapshotsAndHandlesMissingPrevious() {
        val baseA = FlowSnapshot(
            accountId = "accA",
            carrier = Carrier.UNICOM,
            packageName = "A",
            queryTimeMillis = 1000L,
            totalUsedMb = 100.0,
            totalRemainMb = 900.0,
            totalQuotaMb = 1000.0,
            domesticUsedMb = 50.0,
            domesticRemainMb = 900.0,
            directUsedMb = 50.0,
            directRemainMb = 0.0,
            publicFreeUsedMb = 0.0,
            items = emptyList()
        )
        val currB = baseA.copy(accountId = "accB", queryTimeMillis = 2000L, domesticUsedMb = 80.0)
        assertEquals(null, FlowCalculator.computeDiff(baseA, baseA, currB))

        val currA = baseA.copy(queryTimeMillis = 3000L, domesticUsedMb = 62.5, directUsedMb = 70.0)
        val diffMissingPrev = FlowCalculator.computeDiff(baseA, currB, currA)
        assertNotNull(diffMissingPrev)
        assertEquals(12.5, diffMissingPrev!!.jumpFromBaselineMb, 0.001)
        assertEquals(12.5, diffMissingPrev.jumpFromPreviousMb, 0.001)
        assertEquals(20.0, diffMissingPrev.directDeltaFromBaselineMb, 0.001)
    }

    @Test
    fun hostBatchParser_parseHosts_extractsDomainsFromChineseFullWidthPunctuationLists() {
        val input = "1、咪咕视频：vod.miguvideo.com（移动50G）\n【联通免流】pull.free.video.10010.com"
        assertEquals(
            listOf("vod.miguvideo.com", "pull.free.video.10010.com"),
            HostBatchParser.parseHosts(input)
        )
    }

    @Test
    fun unicomOnlineRecordSheet_sanitizeOnlineRecordCsvCell_stripsNewlinesCommasAndFormulaPrefixes() {
        assertEquals(
            "'=CMD()",
            com.iosflow.monitor.ui.screens.sanitizeOnlineRecordCsvCell("=CMD()")
        )
        assertEquals(
            "'+123",
            com.iosflow.monitor.ui.screens.sanitizeOnlineRecordCsvCell("+123")
        )
        assertEquals(
            "'-1",
            com.iosflow.monitor.ui.screens.sanitizeOnlineRecordCsvCell("-1")
        )
        assertEquals(
            "'@SUM(A1)",
            com.iosflow.monitor.ui.screens.sanitizeOnlineRecordCsvCell("@SUM(A1)")
        )
        assertEquals(
            "a.example.com  b",
            com.iosflow.monitor.ui.screens.sanitizeOnlineRecordCsvCell("a.example.com,\nb")
        )
    }

    @Test
    fun monitorScreen_formatMonitorDecimalSetting_formatsZeroIntegersDecimalsAndGuardsNan() {
        assertEquals("0", com.iosflow.monitor.ui.screens.formatMonitorDecimalSetting(0.0))
        assertEquals("0", com.iosflow.monitor.ui.screens.formatMonitorDecimalSetting(Double.NaN))
        assertEquals("15", com.iosflow.monitor.ui.screens.formatMonitorDecimalSetting(15.0))
        assertEquals("12.5", com.iosflow.monitor.ui.screens.formatMonitorDecimalSetting(12.5))
    }

    @Test
    fun credentialPasteParser_parse_extractsMobileH5GatewayXkFromFetchAndPowershellTrace() {
        val fetchSnippet = """
            fetch("https://h.app.coc.10086.cn/cmcc-service/packremain/getNewPlanRemainQry", {
              "headers": {
                "cookie": "JSESSIONID=s1; telNum=13800138000",
                "TRACE": "xk_uuid_123_/cmcc-service/packremain/getNewPlanRemainQry_1700_tail"
              }
            })
        """.trimIndent()
        val parsed = com.iosflow.monitor.network.CredentialPasteParser.parse(
            rawInput = fetchSnippet,
            selectedCarrier = Carrier.UNICOM
        )
        assertEquals(Carrier.MOBILE, parsed.carrier)
        val extraObj = org.json.JSONObject(parsed.extraJson)
        assertTrue(extraObj.optBoolean("mobileH5Gateway", false))
        assertEquals("xk_uuid_123", extraObj.optString("mobileH5Xk"))
    }

    @Test
    fun keepAliveCookieInspector_inspectPresentKeys_detectsStandaloneUnicomAppIdField() {
        val acc = CarrierAccount(
            id = "u_standalone_app",
            name = "联通测试",
            carrier = Carrier.UNICOM,
            authMode = AuthMode.DIRECT_LOGIN,
            phone = "18600005678",
            cookie = "ecs_token=abc",
            token = "bare_token_online_without_hash_0123456789",
            appId = "ChinaunicomMobileBusiness",
            extraJson = "{}"
        )
        val keys = KeepAliveCookieInspector.inspectPresentKeys(
            carrier = acc.carrier,
            cookie = acc.cookie,
            token = acc.token,
            extraJson = acc.extraJson,
            appId = acc.appId
        )
        assertTrue(keys.contains("appId ✓"))
        val report = KeepAliveCookieInspector.buildRedactedInspectionReport(
            accounts = listOf(acc),
            statsMap = emptyMap(),
            isBatteryWhitelisted = true,
            isOverlayRunning = false
        )
        assertTrue(report.contains("appId ✓"))
    }

    @Test
    fun sessionHealthAnalyzer_analyze_recognizesStandaloneUnicomAppIdAndTelecomSavedPassword() {
        val unicomWithAppId = CarrierAccount(
            id = "u_app",
            name = "联通",
            carrier = Carrier.UNICOM,
            authMode = AuthMode.MANUAL_COOKIE,
            phone = "18600005678",
            cookie = "",
            token = "",
            appId = "ChinaunicomMobileBusiness"
        )
        assertTrue(SessionHealthAnalyzer.analyze(unicomWithAppId).isLongLived)

        val telecomWithPwd = CarrierAccount(
            id = "t_pwd",
            name = "电信",
            carrier = Carrier.TELECOM,
            authMode = AuthMode.DIRECT_LOGIN,
            phone = "18900001234",
            extraJson = """{"telecomPassword":"654321"}"""
        )
        assertTrue(SessionHealthAnalyzer.analyze(telecomWithPwd).isLongLived)
    }

    @Test
    fun unicomParseFlowResponse_filtersVoiceDetailsEvenWhenInheritingWrapperMbOrHardcodedMbUnit() {
        val acc = CarrierAccount(
            id = "u_mb_bypass",
            name = "联通语音串流",
            carrier = Carrier.UNICOM,
            authMode = AuthMode.DIRECT_LOGIN
        )
        val raw = """
            {
              "packageName": "5G冰激凌套餐",
              "resources": [
                {
                  "unit": "MB",
                  "details": [
                    {"flowType": "1", "elemType": "3", "feePolicyName": "国内通用流量", "addUpItemName": "国内通用流量", "total": "20480", "use": "1024", "remain": "19456"},
                    {"elemType": "1", "feePolicyName": "5G畅聊套餐", "addUpItemName": "国内语音", "total": "500", "use": "60", "remain": "440"},
                    {"elemType": "3", "feePolicyName": "国内通话", "addUpItemName": "国内通话", "total": "300", "use": "30", "remain": "270", "unit": "MB"},
                    {"elemType": "2", "feePolicyName": "国内短信", "addUpItemName": "国内短信", "total": "100", "use": "10", "remain": "90"}
                  ]
                }
              ],
              "unshared": [
                {
                  "unit": "MB",
                  "details": [
                    {"feePolicyName": "国内通话套餐", "total": "200", "use": "20", "remain": "180"}
                  ]
                }
              ]
            }
        """.trimIndent()
        val res = com.iosflow.monitor.network.UnicomClient.parseFlowResponseForTest(acc, raw)
        assertTrue(res is com.iosflow.monitor.model.QueryResult.Success)
        val snap = (res as com.iosflow.monitor.model.QueryResult.Success).snapshot
        assertEquals(listOf("国内通用流量"), snap.items.map { it.title })
        assertEquals(1024.0, snap.domesticUsedMb, 0.01)
        assertEquals(19456.0, snap.domesticRemainMb, 0.01)
        assertEquals("890分钟", snap.voiceText)
    }

    @Test
    fun telecomV2AndFlowList_filtersVoiceWithInheritedKbUnitAndVoiceSideLabels() {
        val v2Data = org.json.JSONObject(
            """
            {
              "productOFFRatable": {
                "ratableResourcePackages": [
                  {
                    "title": "主套餐综合包",
                    "unitName": "KB",
                    "productInfos": [
                      {
                        "productOFFName": "5G畅享129元套餐",
                        "ratableResourceType": "11",
                        "usageAmount": "45",
                        "balanceAmount": "255",
                        "ratableAmount": "300"
                      },
                      {
                        "productOFFName": "5G畅享129元套餐",
                        "ratableResourceName": "国内通用流量",
                        "ratableResourceType": "3",
                        "usageAmount": "1048576",
                        "balanceAmount": "20971520",
                        "ratableAmount": "22020096"
                      }
                    ]
                  }
                ]
              }
            }
            """.trimIndent()
        )
        val (v2Items, v2Totals, v2Voice) = com.iosflow.monitor.network.TelecomClient.parseTelecomV2UserPackageForTest(v2Data)
        assertEquals(1, v2Items.size)
        assertEquals("5G畅享129元套餐", v2Items[0].title)
        assertEquals(1024.0, v2Totals[0], 0.01)
        assertEquals(255.0, v2Voice, 0.01)

        val h5Root = org.json.JSONObject(
            """
            {
              "responseData": {
                "data": {
                  "flowInfo": {
                    "flowList": [
                      {"title": "5G专属权益包", "leftTitle": "已用通话", "leftTitleHh": "50", "rightTitle": "剩余通话", "rightTitleHh": "150"},
                      {"title": "全国通用流量", "leftTitle": "已用", "leftTitleHh": "1.5GB", "rightTitle": "剩余", "rightTitleHh": "8.5GB"}
                    ]
                  }
                }
              }
            }
            """.trimIndent()
        )
        val snap = com.iosflow.monitor.network.TelecomClient.parseTelecomJsonForTest(h5Root)
        assertEquals(listOf("全国通用流量"), snap.items.map { it.title })
        assertEquals(1536.0, snap.domesticUsedMb, 0.01)
    }

    @Test
    fun mobileH5AndShopParsers_filterOfficialNonFlowUnits02And05AndVoiceMealsWithResCode04() {
        val h5Body = org.json.JSONObject(
            """
            {
              "newPlanRemainQryRes": {
                "planRemianFlowListRes": [
                  {
                    "planRemianFlowRes": [
                      {
                        "flowtype": "0",
                        "planRemianFlowInfoRes": [
                          {
                            "planName": "5G智享套餐",
                            "flowInfoRes": [
                              {"flowName": "国内通用流量", "totalRes": "20", "usedRes": "2", "remainRes": "18", "unit": "04"}
                            ]
                          }
                        ]
                      },
                      {
                        "flowtype": "2",
                        "planRemianFlowInfoRes": [
                          {
                            "planName": "100条国内短信包",
                            "flowInfoRes": [
                              {"flowName": "包内资源", "totalRes": "100", "usedRes": "12", "remainRes": "88", "unit": "02"}
                            ]
                          },
                          {
                            "planName": "国内语音包",
                            "flowInfoRes": [
                              {"flowName": "套内资源", "totalRes": "300", "usedRes": "50", "remainRes": "250", "unit": "03"}
                            ]
                          },
                          {
                            "planName": "视频彩铃次数包",
                            "flowInfoRes": [
                              {"flowName": "可用次数", "totalRes": "10", "usedRes": "1", "remainRes": "9", "unit": "05"}
                            ]
                          }
                        ]
                      }
                    ]
                  }
                ]
              }
            }
            """.trimIndent()
        )
        val out = mutableListOf<SubPackageItem>()
        com.iosflow.monitor.network.MobileClient.parseCmccAppPlanRemainRowsForTest(h5Body, out)
        assertEquals(listOf("5G智享套餐 · 国内通用流量"), out.map { it.title })

        val shopMalformed = org.json.JSONArray(
            """
            [
              {
                "type": "1",
                "arr": [
                  {
                    "mealName": "国内通话套餐",
                    "resInfos": [
                      {
                        "resCode": "04",
                        "resConInfo": {"useMeal": "40", "balMeal": "260", "totalMeal": "300", "unit": "04"}
                      }
                    ]
                  }
                ]
              }
            ]
            """.trimIndent()
        )
        val shopSnap = com.iosflow.monitor.network.MobileClient.parseShopPlanBalForTest(shopMalformed, "测试主套餐")
        assertTrue(shopSnap.items.isEmpty())
    }

    @Test
    fun flowCalculator_isNonTrafficResourceTitle_catchesStandaloneCallPlanPacksWhileKeepingBrandTariffs() {
        val nonTraffic = listOf(
            "国内通话套餐", "国内语音套餐", "语音通话套餐", "视频通话套餐",
            "集团通话套餐", "亲情通话套餐", "国内语音 · 套内资源", "语音包-本月可用"
        )
        nonTraffic.forEach {
            assertTrue("Expected voice/non-traffic for: $it", FlowCalculator.isNonTrafficResourceTitle(it))
        }
        val brandTariffs = listOf(
            "全球通畅聊通话套餐", "神州行语音王卡", "神州行语音王卡 · 国内通用", "5G新通话专属流量包"
        )
        brandTariffs.forEach {
            assertFalse("Expected valid traffic/tariff for: $it", FlowCalculator.isNonTrafficResourceTitle(it))
        }
    }

    @Test
    fun flowCalculator_sanitizeSnapshotNonTrafficItems_stripsVoiceItemsAndZerosAllVoiceTotals() {
        val dirty = FlowSnapshot(
            accountId = "acc_dirty",
            carrier = Carrier.TELECOM,
            packageName = "测试",
            queryTimeMillis = 1234L,
            totalUsedMb = 60.0,
            totalRemainMb = 240.0,
            totalQuotaMb = 300.0,
            domesticUsedMb = 60.0,
            domesticRemainMb = 240.0,
            directUsedMb = 0.0,
            directRemainMb = 0.0,
            publicFreeUsedMb = 0.0,
            items = listOf(
                SubPackageItem("国内通话套餐", BucketCategory.DOMESTIC, usedMb = 60.0, remainMb = 240.0, totalMb = 300.0)
            )
        )
        val cleaned = FlowCalculator.sanitizeSnapshotNonTrafficItems(dirty)
        assertTrue(cleaned.items.isEmpty())
        assertEquals(0.0, cleaned.totalUsedMb, 0.001)
        assertEquals(0.0, cleaned.totalRemainMb, 0.001)
        assertEquals(0.0, cleaned.domesticUsedMb, 0.001)
        assertEquals(0.0, cleaned.domesticRemainMb, 0.001)
    }

    @Test
    fun carrierAuth_buildMobileWebLoginFormFields_omitsSmsPwdAndLegacyFieldsOnSmsLogin() {
        val smsFields = com.iosflow.monitor.network.CarrierAuthService.buildMobileWebLoginFormFields(
            cleanPhone = "13910000000",
            cleanSecret = "947097",
            isPasswordLogin = false,
            deviceId = "dev123_inst456",
            timestamp = "1797556800000",
            isNew = null
        )
        assertEquals("01", smsFields["accountType"])
        assertEquals("02", smsFields["pwdType"])
        assertEquals("0", smsFields["rememberMe"])
        assertEquals("https://shop.10086.cn/i/?f=packremainqry", smsFields["backUrl"])
        assertEquals("12003", smsFields["channelID"])
        assertEquals("03", smsFields["loginMode"])
        assertEquals("https:", smsFields["protocol"])
        assertEquals("dev123_inst456", smsFields["deviceId"])
        assertEquals("cache", smsFields["deviceIdSource"])
        assertEquals("1797556800000", smsFields["timestamp"])
        assertTrue(!smsFields["account"].isNullOrBlank())
        assertTrue(!smsFields["password"].isNullOrBlank())
        assertFalse(smsFields.containsKey("smsPwd"))
        assertFalse(smsFields.containsKey("inputCode"))
        assertFalse(smsFields.containsKey("email_sms"))
        assertFalse(smsFields.containsKey("isNew"))

        val isNewFields = com.iosflow.monitor.network.CarrierAuthService.buildMobileWebLoginFormFields(
            cleanPhone = "13910000000",
            cleanSecret = "947097",
            isPasswordLogin = false,
            deviceId = "dev123_inst456",
            timestamp = "1797556800000",
            isNew = "1"
        )
        assertEquals("1", isNewFields["isNew"])
        assertFalse(isNewFields.containsKey("smsPwd"))

        val pwdFields = com.iosflow.monitor.network.CarrierAuthService.buildMobileWebLoginFormFields(
            cleanPhone = "13910000000",
            cleanSecret = "123456",
            isPasswordLogin = true,
            deviceId = "dev123_inst456",
            timestamp = "1797556800000"
        )
        assertEquals("01", pwdFields["pwdType"])
        assertEquals("", pwdFields["smsPwd"])
    }

    @Test
    fun mobileClient_buildCmccH5EnvelopeJson_omitsNullAkAndSupportsPreLoginPlaceholderTel() {
        val raw = com.iosflow.monitor.network.MobileClient.buildCmccH5EnvelopeJson(
            phone = "99999999999",
            xk = "xk-test-001",
            reqBody = org.json.JSONObject().put("cellNum", "13910000000")
        )
        val parsed = org.json.JSONObject(raw)
        assertFalse(parsed.has("ak"))
        assertEquals("99999999999", parsed.getString("tel"))
        assertEquals("xk-test-001", parsed.getString("xk"))
        assertEquals("13910000000", parsed.getJSONObject("reqBody").getString("cellNum"))

        val withAk = org.json.JSONObject(
            com.iosflow.monitor.network.MobileClient.buildCmccH5EnvelopeJson(
                phone = "13910000000",
                xk = "xk-test-002",
                reqBody = org.json.JSONObject(),
                ak = "ak-val"
            )
        )
        assertEquals("ak-val", withAk.getString("ak"))
        assertEquals("13910000000", withAk.getString("tel"))
    }

    @Test
    fun carrierAuth_activeMobileSmsChannelForPhone_tracksLatestNonExpiredChannel() {
        val testPhone = "13910009999"
        try {
            com.iosflow.monitor.network.CarrierAuthService.clearMobileSmsSessionsForTest(testPhone)
            assertNull(com.iosflow.monitor.network.CarrierAuthService.activeMobileSmsChannelForPhone(testPhone))

            val now = System.currentTimeMillis()
            com.iosflow.monitor.network.CarrierAuthService.seedMobileSmsSessionsForTest(
                phone = testPhone,
                h5CreatedAt = now - 10_000L,
                webCreatedAt = now - 2_000L
            )
            assertEquals("WEB_SSO", com.iosflow.monitor.network.CarrierAuthService.activeMobileSmsChannelForPhone(testPhone))

            com.iosflow.monitor.network.CarrierAuthService.seedMobileSmsSessionsForTest(
                phone = testPhone,
                h5CreatedAt = now - 1_000L,
                webCreatedAt = now - 20_000L
            )
            assertEquals("H5_APP_GATEWAY", com.iosflow.monitor.network.CarrierAuthService.activeMobileSmsChannelForPhone(testPhone))

            // H5 expired (> 5m), WEB still valid (< 10m)
            com.iosflow.monitor.network.CarrierAuthService.seedMobileSmsSessionsForTest(
                phone = testPhone,
                h5CreatedAt = now - 6 * 60_000L,
                webCreatedAt = now - 6 * 60_000L
            )
            assertEquals("WEB_SSO", com.iosflow.monitor.network.CarrierAuthService.activeMobileSmsChannelForPhone(testPhone))

            // Both expired
            com.iosflow.monitor.network.CarrierAuthService.seedMobileSmsSessionsForTest(
                phone = testPhone,
                h5CreatedAt = now - 6 * 60_000L,
                webCreatedAt = now - 11 * 60_000L
            )
            assertNull(com.iosflow.monitor.network.CarrierAuthService.activeMobileSmsChannelForPhone(testPhone))
        } finally {
            com.iosflow.monitor.network.CarrierAuthService.clearMobileSmsSessionsForTest(testPhone)
        }
    }

    @Test
    fun overlayTemplateEngine_parsesReal1TsPlusNestedColorAndMarkdownTemplates() {
        val snap = FlowSnapshot(
            accountId = "acc_1",
            carrier = Carrier.UNICOM,
            packageName = "联通畅享王卡",
            queryTimeMillis = 1797556800000L,
            totalUsedMb = 2048.0,
            totalRemainMb = 10240.0,
            totalQuotaMb = 12288.0,
            domesticUsedMb = 1024.0,
            domesticRemainMb = 10240.0,
            directUsedMb = 1024.0,
            directRemainMb = 5120.0,
            publicFreeUsedMb = 200.0,
            items = listOf(
                SubPackageItem("国内通用流量", BucketCategory.DOMESTIC, usedMb = 1024.0, remainMb = 10240.0, totalMb = 11264.0),
                SubPackageItem("钉钉专属定向流量", BucketCategory.DIRECT, usedMb = 1024.0, remainMb = 5120.0, totalMb = 6144.0)
            ),
            balanceText = "88.50元"
        )
        val diff = FlowDiff(
            baselineTimeMillis = 1797556000000L,
            previousTimeMillis = 1797556500000L,
            currentTimeMillis = 1797556800000L,
            jumpFromBaselineMb = 1.5,
            jumpFromPreviousMb = 0.5,
            directDeltaFromBaselineMb = 18.6,
            publicFreeDeltaFromBaselineMb = 2.0
        )
        val acc = CarrierAccount(
            id = "acc_1",
            name = "主卡王卡",
            carrier = Carrier.UNICOM,
            authMode = AuthMode.DIRECT_LOGIN,
            phone = "13910008888"
        )
        val ctx = com.iosflow.monitor.data.OverlayTemplateEngine.OverlayTemplateContext(
            snapshot = snap,
            diff = diff,
            account = acc,
            pollCount = 15,
            ip = "111.202.1.2",
            ipCity = "北京 联通",
            alertThresholdMb = 10.0
        )

        val communityTpl = """
            `♥[免流:](#F90C5BFF)[[FU]](#C5E80A0A) [次数:](#FFFF00C2)[[number]次](#87CEFA)
            🔥[套餐:](#FFFF00C2)**[[name]](#FFFF0000)**🔥\t|\t{标签}(#33007AFF)
            ——————
            💰[余额:](#FFFF00C2)[yve.curntbalancecust] [钉免:](#FF30D158)[ty.1I34000861571140.use] [ipCity]`
        """.trimIndent().removeSuffix("`").let { "$it`" } // Keep outer backticks as in 1TS+_3.0.2_.txt

        val parsed = com.iosflow.monitor.data.OverlayTemplateEngine.render(communityTpl, ctx)
        assertEquals(4, parsed.size)
        // Line 0: nested [[FU]](#C5E80A0A) & [[number]次](#87CEFA)
        val line0Text = parsed[0].columns.single().segments.joinToString("") { it.text }
        assertTrue(line0Text.contains("免流:20.6M"))
        assertTrue(line0Text.contains("次数:15次"))
        val fuSeg = parsed[0].columns.single().segments.first { it.text == "20.6M" }
        assertEquals(0xC5E80A0A.toInt(), fuSeg.fgColorArgb)
        val cntSeg = parsed[0].columns.single().segments.first { it.text == "15次" }
        assertEquals(0xFF87CEFA.toInt(), cntSeg.fgColorArgb)

        // Line 1: bold + foreground nesting + \t|\t 3 columns + background highlight
        assertEquals(3, parsed[1].columns.size)
        assertTrue(parsed[1].columns[1].isSeparatorColumn)
        val planSeg = parsed[1].columns[0].segments.first { it.text == "联通畅享王卡" }
        assertTrue(planSeg.bold)
        assertEquals(0xFFFF0000.toInt(), planSeg.fgColorArgb)
        val bgSeg = parsed[1].columns[2].segments.first { it.text == "标签" }
        assertEquals(0x33007AFF, bgSeg.bgColorArgb)

        // Line 2: divider
        assertTrue(parsed[2].isDivider)

        // Line 3: balance + legacy Unicom prodId fallback + ipCity
        val line3Text = parsed[3].columns.single().segments.joinToString("") { it.text }
        assertTrue(line3Text.contains("88.50元"))
        assertTrue(line3Text.contains("1.0G"))
        assertTrue(line3Text.contains("北京 联通"))
    }

    @Test
    fun overlayTemplateEngine_smartJumpAutoColorAndSubPackageKeywordMatching() {
        val snap = FlowSnapshot(
            accountId = "acc_2",
            carrier = Carrier.MOBILE,
            packageName = "花卡",
            queryTimeMillis = 1797556800000L,
            totalUsedMb = 600.0,
            totalRemainMb = 400.0,
            totalQuotaMb = 1000.0,
            domesticUsedMb = 100.0,
            domesticRemainMb = 400.0,
            directUsedMb = 500.0,
            directRemainMb = 1500.0,
            publicFreeUsedMb = 0.0,
            items = listOf(
                SubPackageItem("国内通用流量", BucketCategory.DOMESTIC, usedMb = 100.0, remainMb = 400.0, totalMb = 500.0),
                SubPackageItem("钉钉定向流量包", BucketCategory.DIRECT, usedMb = 500.0, remainMb = 1500.0, totalMb = 2000.0)
            )
        )
        fun ctxWithJump(jumpMb: Double) = com.iosflow.monitor.data.OverlayTemplateEngine.OverlayTemplateContext(
            snapshot = snap,
            diff = FlowDiff(1L, 2L, 3L, jumpFromBaselineMb = jumpMb, jumpFromPreviousMb = 0.0, directDeltaFromBaselineMb = 0.0, publicFreeDeltaFromBaselineMb = 0.0),
            account = null,
            alertThresholdMb = 10.0
        )

        val greenSeg = com.iosflow.monitor.data.OverlayTemplateEngine.render("[TD!]", ctxWithJump(0.0))[0].columns[0].segments.single()
        assertEquals(0xFF30D158.toInt(), greenSeg.fgColorArgb)

        val amberSeg = com.iosflow.monitor.data.OverlayTemplateEngine.render("[TD!]", ctxWithJump(2.5))[0].columns[0].segments.single()
        assertEquals(0xFFFF9F0A.toInt(), amberSeg.fgColorArgb)

        val redSeg = com.iosflow.monitor.data.OverlayTemplateEngine.render("[TD!]", ctxWithJump(10.0))[0].columns[0].segments.single()
        assertEquals(0xFFFF453A.toInt(), redSeg.fgColorArgb)

        // Sub-package keyword & malformed syntax resilience
        val pkgRendered = com.iosflow.monitor.data.OverlayTemplateEngine.renderPlainText(
            "钉用:[包:钉钉] 钉余:[包余:钉钉] 坏标签:[未闭合(#ZZZ)",
            ctxWithJump(0.0)
        )
        assertTrue(pkgRendered.contains("钉用:500M"))
        assertTrue(pkgRendered.contains("钉余:1.5G"))
        assertTrue(pkgRendered.contains("坏标签:[未闭合(#ZZZ)"))
    }

    @Test
    fun flowCalculator_advancedJumpRules_respectsUnlimitedProvinceAndPublicFreeFlags() {
        val base = FlowSnapshot(
            accountId = "acc_adv",
            carrier = Carrier.UNICOM,
            packageName = "省内无限卡",
            queryTimeMillis = 1000L,
            totalUsedMb = 100.0,
            totalRemainMb = 1000.0,
            totalQuotaMb = 1100.0,
            domesticUsedMb = 100.0,
            domesticRemainMb = 1000.0,
            directUsedMb = 0.0,
            directRemainMb = 0.0,
            publicFreeUsedMb = 50.0,
            items = listOf(
                SubPackageItem("国内通用", BucketCategory.DOMESTIC, usedMb = 100.0, remainMb = 900.0, totalMb = 1000.0),
                SubPackageItem("省内专属流量", BucketCategory.PROVINCE, usedMb = 0.0, remainMb = 500.0, totalMb = 500.0),
                SubPackageItem("不限量高速包", BucketCategory.UNLIMITED, usedMb = 0.0, remainMb = 0.0, totalMb = 0.0, isUnlimited = true),
                SubPackageItem("公免沃视频", BucketCategory.PUBLIC_FREE, usedMb = 50.0, remainMb = 0.0, totalMb = 0.0)
            )
        )
        val curr = base.copy(
            queryTimeMillis = 2000L,
            totalUsedMb = 135.0,
            publicFreeUsedMb = 62.0,
            items = listOf(
                SubPackageItem("国内通用", BucketCategory.DOMESTIC, usedMb = 105.0, remainMb = 895.0, totalMb = 1000.0),
                SubPackageItem("省内专属流量", BucketCategory.PROVINCE, usedMb = 10.0, remainMb = 490.0, totalMb = 500.0),
                SubPackageItem("不限量高速包", BucketCategory.UNLIMITED, usedMb = 20.0, remainMb = 0.0, totalMb = 0.0, isUnlimited = true),
                SubPackageItem("公免沃视频", BucketCategory.PUBLIC_FREE, usedMb = 62.0, remainMb = 0.0, totalMb = 0.0)
            )
        )

        val defaultDiff = FlowCalculator.computeDiff(base, base, curr)!!
        assertEquals(35.0, defaultDiff.jumpFromBaselineMb, 0.01)
        assertEquals(0.0, defaultDiff.directDeltaFromBaselineMb, 0.01)
        assertEquals(12.0, defaultDiff.publicFreeDeltaFromBaselineMb, 0.01)

        val customDiff = FlowCalculator.computeDiff(
            baseline = base,
            previous = base,
            current = curr,
            unlimitedCountAsFree = true,
            provinceCountAsFree = true,
            includePublicFreeInDelta = false
        )!!
        assertEquals(5.0, customDiff.jumpFromBaselineMb, 0.01)
        assertEquals(30.0, customDiff.directDeltaFromBaselineMb, 0.01)
        assertEquals(0.0, customDiff.publicFreeDeltaFromBaselineMb, 0.01)
    }

    @Test
    fun backupCodec_persistsAllCustomOverlayAndAdvanced1TsSettings() {
        val customSettings = MonitorSettings(
            customOverlayTextEnabled = true,
            customCloseTemplate = "剩:[TS]\t跳:[TD!]",
            customOpenTemplate = "包:[name]\nIP:[ip]",
            customSuccinctTemplate = "耗:[TD]",
            showExpandedActionButtons = false,
            overlayTextColorHex = "#FF00FFAA",
            overlayTextSizeSp = 15,
            overlayLineSpacingPermille = 1200,
            overlayBgColorHex = "#00000000",
            overlayBorderEnabled = false,
            overlayCornerRadiusDp = 0,
            overlayPaddingCsv = "6,4,6,4",
            customNotificationEnabled = true,
            notificationTitleTemplate = "[carrier] 剩[TS]",
            notificationBodyTemplate = "跳[TD] 免[FU]",
            notificationHighPriority = true,
            notificationShowRefreshBtn = false,
            notificationShowResetBtn = true,
            notificationShowWindowBtn = true,
            notificationShowStopBtn = false,
            alertThresholdStepMb = 50.0,
            alertPopupDialogEnabled = false,
            alertOnceOnly = true,
            alertSeparateNotifications = true,
            customAlertTitleTemplate = "超限警告",
            customAlertSubtitleTemplate = "已跳[TD]",
            unlimitedCountAsFree = true,
            provinceCountAsFree = true,
            includePublicFreeInDelta = false,
            energySavingHideWhenScreenOff = true,
            networkStateAutoPause = false,
            dailyAutoResetBaseline = true,
            queryIpEnabled = true,
            ipQueryLimitOncePerNet = false,
            ipSourceIndex = 3,
            appFontScalePermille = 920,
            exitConfirmEnabled = false
        )
        val raw = BackupCodec.encodeClipboardPayload(emptyList(), customSettings, includeSecrets = false)
        val decoded = BackupCodec.decodeBackup(raw)
        assertNotNull(decoded)
        assertEquals(customSettings, decoded!!.second)
    }

    @Test
    fun overlayTemplateEngine_supportsStartTimeRunTimeNumericFeeIdAndMonospaceCode() {
        val snap = FlowSnapshot(
            accountId = "u1",
            carrier = Carrier.UNICOM,
            packageName = "王卡",
            queryTimeMillis = 1_700_003_900_000L,
            totalUsedMb = 2048.0,
            totalRemainMb = 1024.0,
            totalQuotaMb = 3072.0,
            domesticUsedMb = 500.0,
            domesticRemainMb = 1024.0,
            directUsedMb = 1000.0,
            directRemainMb = 0.0,
            publicFreeUsedMb = 548.0,
            items = listOf(
                SubPackageItem("手厅直播 10061", BucketCategory.DIRECT, usedMb = 250.0, remainMb = 0.0, totalMb = 0.0, isUnlimited = true)
            )
        )
        val baseMs = 1_700_000_000_000L
        val diff = FlowDiff(
            baselineTimeMillis = baseMs,
            previousTimeMillis = baseMs + 60_000L,
            currentTimeMillis = baseMs + 3_900_000L,
            jumpFromBaselineMb = 0.0,
            jumpFromPreviousMb = 0.0,
            directDeltaFromBaselineMb = 12.5,
            publicFreeDeltaFromBaselineMb = 2.5
        )
        val ctx = com.iosflow.monitor.data.OverlayTemplateEngine.OverlayTemplateContext(
            snapshot = snap,
            diff = diff,
            account = CarrierAccount(id = "u1", name = "测试", carrier = Carrier.UNICOM, authMode = AuthMode.MANUAL_COOKIE),
            baselineTimeMillis = baseMs,
            serviceStartMillis = baseMs,
            nowMillis = baseMs + 3_900_000L // 1h 5m
        )

        val unwrapped = com.iosflow.monitor.data.OverlayTemplateEngine.normalizeTemplateInput("`第一行:[runTime]\n第二行:[00000]`")
        assertFalse(unwrapped.startsWith("`"))

        val parsed = com.iosflow.monitor.data.OverlayTemplateEngine.render(
            "运行:`[runTime]` 始:[startTime]\n月:[00000] 本:[10061U] 分:[10061]",
            ctx
        )
        assertEquals(2, parsed.size)
        val line1Text = parsed[0].columns[0].segments.joinToString("") { it.text }
        assertTrue(line1Text.contains("运行:1小时5分"))
        assertTrue(parsed[0].columns[0].segments.any { it.monospace && it.text == "1小时5分" })
        val line2Text = parsed[1].columns[0].segments.joinToString("") { it.text }
        assertTrue(line2Text.contains("月:1.5G"))
        assertTrue(line2Text.contains("本:15.0M"))
        assertTrue(line2Text.contains("分:250M"))
    }

    @Test
    fun unicomClient_parseDailySignResponse_handlesSuccessAlreadySignedAndAuthExpired() {
        val okRes = com.iosflow.monitor.network.UnicomClient.parseDailySignResponse(
            200,
            """{"status":"0000","data":{"prizeName":"100MB日包"}}"""
        )
        assertTrue(okRes.isSuccess)
        assertEquals("签到成功：100MB日包", okRes.getOrNull())

        val dupRes = com.iosflow.monitor.network.UnicomClient.parseDailySignResponse(
            200,
            """{"status":"0001","msg":"您今日已签到，明天再来"}"""
        )
        assertTrue(dupRes.isSuccess)
        assertEquals("今日已签到", dupRes.getOrNull())

        val expiredRes = com.iosflow.monitor.network.UnicomClient.parseDailySignResponse(
            200,
            """{"status":"0002","msg":"请先登录"}"""
        )
        assertTrue(expiredRes.isFailure)
        assertEquals("AUTH_EXPIRED", expiredRes.exceptionOrNull()?.message)
    }

    @Test
    fun multiCarrierRepository_resolveAssetFetchPlan_respectsTogglesAnd30MinRateLimit() {
        val repo = com.iosflow.monitor.network.MultiCarrierRepository
        try {
            repo.resetAllAssetRateLimits()
            repo.updateAssetPolicyConfig(queryBalance = true, limitBalance = true, queryPoints = true, limitPoints = true)

            val t0 = 1_000_000L
            val first = repo.resolveAssetFetchPlan("acc_1", nowMs = t0)
            assertTrue(first.fetchBalance)
            assertTrue(first.fetchPoints)

            repo.markAssetsFetched("acc_1", fetchedBalance = true, fetchedPoints = true, nowMs = t0)
            val soon = repo.resolveAssetFetchPlan("acc_1", nowMs = t0 + 10 * 60_000L)
            assertFalse(soon.fetchBalance)
            assertFalse(soon.fetchPoints)

            repo.markForceFreshAssets("acc_1")
            val forced = repo.resolveAssetFetchPlan("acc_1", nowMs = t0 + 10 * 60_000L)
            assertTrue(forced.fetchBalance)
            assertTrue(forced.fetchPoints)

            val afterTtl = repo.resolveAssetFetchPlan("acc_1", nowMs = t0 + 31 * 60_000L)
            assertTrue(afterTtl.fetchBalance)
            assertTrue(afterTtl.fetchPoints)

            repo.updateAssetPolicyConfig(queryBalance = false, limitBalance = true, queryPoints = false, limitPoints = false)
            val disabled = repo.resolveAssetFetchPlan("acc_1", nowMs = t0 + 60 * 60_000L)
            assertFalse(disabled.fetchBalance)
            assertFalse(disabled.fetchPoints)
        } finally {
            repo.updateAssetPolicyConfig(queryBalance = true, limitBalance = true, queryPoints = true, limitPoints = true)
            repo.resetAllAssetRateLimits()
        }
    }

    @Test
    fun backupCodec_persistsV2630AdvancedFieldsAndCustomServiceLinks() {
        val linksJson = BackupCodec.encodeCustomServiceLinks(
            listOf(
                com.iosflow.monitor.model.CustomServiceLink(
                    id = "s1",
                    title = "联通隐藏业务",
                    url = "https://m.client.10010.com/mobileservicequery/operationserviceNew/queryOrderRelationship",
                    carrierName = "UNICOM"
                )
            )
        )
        val parsedLinks = BackupCodec.parseCustomServiceLinks(linksJson)
        assertEquals(1, parsedLinks.size)
        assertEquals("联通隐藏业务", parsedLinks[0].title)
        assertEquals("UNICOM", parsedLinks[0].carrierName)

        val advanced = MonitorSettings(
            overlayTextSizeSp = 28,
            ipSourceIndex = 4,
            alertNotificationEnabled = false,
            queryBalanceEnabled = false,
            balanceQueryLimitEnabled = false,
            queryPointsEnabled = false,
            pointsQueryLimitEnabled = false,
            autoDailySignEnabled = true,
            ignoreSslCertEnabled = true,
            ignoreHostnameVerifierEnabled = true,
            cacheFlowSummaryEnabled = false,
            cachePackageRawEnabled = true,
            cacheRequestLogEnabled = false,
            cacheErrorLogEnabled = false,
            customAppBgEnabled = true,
            customAppBgAlphaPermille = 550,
            customAppBgNightAlphaPermille = 450,
            customAppBgBlurDp = 12,
            appCardAlphaPermille = 800,
            appDensityScalePermille = 940,
            appFontScalePermille = 1220,
            customServiceLinksJson = linksJson
        )
        val raw = BackupCodec.encodeClipboardPayload(emptyList(), advanced, includeSecrets = false)
        val decoded = BackupCodec.decodeBackup(raw)
        assertNotNull(decoded)
        assertEquals(advanced, decoded!!.second)
    }

    @Test
    fun mobileSilentReauth_purgesInvalidatedSsoTokensAndPreservesMailAutoLoginCookie() {
        val deadSso = "expired_sso_token_001"
        val freshSso = "fresh_sso_token_002"
        val existing = "cmccssotoken=$deadSso; jsessionid-cmcc=old_jsid; a_l=mail_30d_token"
        val (mergedAfterDeadOnly, hasFreshDeadOnly) = com.iosflow.monitor.network.MobileSilentReauthHelper.mergeRenewedCookies(
            existingCookie = existing,
            domainCookies = listOf("cmccssotoken=$deadSso; jsessionid-cmcc=old_jsid"),
            invalidatedSsoTokens = setOf(deadSso)
        )
        assertFalse(hasFreshDeadOnly)
        assertFalse(mergedAfterDeadOnly.contains(deadSso))
        assertTrue(mergedAfterDeadOnly.contains("a_l=mail_30d_token"))

        val (mergedWithFresh, hasFresh) = com.iosflow.monitor.network.MobileSilentReauthHelper.mergeRenewedCookies(
            existingCookie = existing,
            domainCookies = listOf(
                "cmccssotoken=$freshSso; jsessionid-cmcc=new_jsid_999",
                "a_l=mail_30d_rotated"
            ),
            invalidatedSsoTokens = setOf(deadSso)
        )
        assertTrue(hasFresh)
        assertFalse(mergedWithFresh.contains(deadSso))
        assertTrue(mergedWithFresh.contains("cmccssotoken=$freshSso"))
        assertTrue(mergedWithFresh.contains("jsessionid-cmcc=new_jsid_999"))
        assertTrue(mergedWithFresh.contains("a_l=mail_30d_rotated"))
    }

    @Test
    fun mobileSilentReauth_verifiesAuthenticatedPayloadAndGuardsDualSimPhoneMismatch() {
        val loginfoOk = """{"retCode":"000000","data":{"loginValue":"13800138000"}}"""
        val loginfoExpired = """{"retCode":"500003","retMsg":"未登录"}"""
        assertTrue(com.iosflow.monitor.network.MobileSilentReauthHelper.isAuthenticatedMobilePayload("loginfo", loginfoOk))
        assertTrue(com.iosflow.monitor.network.MobileSilentReauthHelper.isAuthenticatedMobilePayload("planbal", """{"retCode":"000000"}"""))
        assertFalse(com.iosflow.monitor.network.MobileSilentReauthHelper.isAuthenticatedMobilePayload("loginfo", loginfoExpired))
        assertFalse(com.iosflow.monitor.network.MobileSilentReauthHelper.isAuthenticatedMobilePayload("other", """{"retCode":"000000"}"""))

        assertEquals(
            "13800138000",
            com.iosflow.monitor.network.MobileSilentReauthHelper.extractAuthenticatedPhoneFromPayload(
                "https://shop.10086.cn/i/v1/auth/loginfo",
                loginfoOk
            )
        )
        assertEquals(
            "13900139000",
            com.iosflow.monitor.network.MobileSilentReauthHelper.extractAuthenticatedPhoneFromPayload(
                "https://shop.10086.cn/i/v1/fee/planbal/13900139000?_=123",
                """{"retCode":"000000"}"""
            )
        )

        assertTrue(com.iosflow.monitor.network.MobileSilentReauthHelper.isSimPhoneCompatible("13800138000", "13800138000"))
        assertTrue(com.iosflow.monitor.network.MobileSilentReauthHelper.isSimPhoneCompatible("", "13800138000"))
        assertTrue(com.iosflow.monitor.network.MobileSilentReauthHelper.isSimPhoneCompatible("13800138000", null))
        assertFalse(com.iosflow.monitor.network.MobileSilentReauthHelper.isSimPhoneCompatible("13800138000", "13900139000"))
    }

    @Test
    fun floatWindowService_screenOffEnergySavingStillRunsMobileKeepAliveEvery3Minutes() {
        val base = 1_000_000L
        assertFalse(
            FloatWindowService.shouldRunScreenOffMobileKeepAlive(
                energySavingHideWhenScreenOff = true,
                isInteractive = false,
                hasMobileAccount = true,
                nowMillis = base + 120_000L,
                lastKeepAliveMillis = base
            )
        )
        assertTrue(
            FloatWindowService.shouldRunScreenOffMobileKeepAlive(
                energySavingHideWhenScreenOff = true,
                isInteractive = false,
                hasMobileAccount = true,
                nowMillis = base + 180_000L,
                lastKeepAliveMillis = base
            )
        )
        assertFalse(
            FloatWindowService.shouldRunScreenOffMobileKeepAlive(
                energySavingHideWhenScreenOff = true,
                isInteractive = false,
                hasMobileAccount = false,
                nowMillis = base + 300_000L,
                lastKeepAliveMillis = base
            )
        )
        assertFalse(
            FloatWindowService.shouldRunScreenOffMobileKeepAlive(
                energySavingHideWhenScreenOff = true,
                isInteractive = true,
                hasMobileAccount = true,
                nowMillis = base + 300_000L,
                lastKeepAliveMillis = base
            )
        )
    }

    @Test
    fun sessionHealthAndRenewalCounters_recognizeWebViewAndCellularSelfHealAndRejectUnauthWebSave() {
        assertEquals(
            "蜂窝数据免密自愈",
            KeepAliveCookieInspector.classifyChannelLabel(Carrier.MOBILE, "Mobile shop.10086 [蜂窝免密自愈] (4项)")
        )
        assertTrue(FlowStorage.shouldCountSnapshotAsSsoRenewal("Mobile shop.10086 [蜂窝免密自愈] (4项)", null))
        assertTrue(FlowStorage.shouldCountSnapshotAsSsoRenewal("Mobile shop.10086 [WebView自愈] (4项)", null))

        // Unauthenticated login.10086.cn page with only anonymous jsessionid-cmcc + 139 mail a_l must NOT pass save check
        assertFalse(
            com.iosflow.monitor.ui.webview.hasUsableExtractedCarrierCredential(
                carrier = Carrier.MOBILE,
                activeUrl = "https://login.10086.cn/login.html",
                mergedCookie = "a_l=139only; jsessionid-cmcc=anon_unauth_jsid; uuid=123",
                capturedExtraJson = ""
            )
        )
        // Authenticated H5 gateway or SSO cookie passes save check
        assertTrue(
            com.iosflow.monitor.ui.webview.hasUsableExtractedCarrierCredential(
                carrier = Carrier.MOBILE,
                activeUrl = "https://wx.10086.cn/cmcc-service/app-pages/main/marginQuery",
                mergedCookie = "JSESSIONID=gw123; telNum=enc_tel",
                capturedExtraJson = ""
            )
        )
        assertTrue(
            com.iosflow.monitor.ui.webview.hasUsableExtractedCarrierCredential(
                carrier = Carrier.MOBILE,
                activeUrl = "https://shop.10086.cn/i/?f=packremainqry",
                mergedCookie = "cmccssotoken=sso123; jsessionid-cmcc=shop_jsid",
                capturedExtraJson = ""
            )
        )
    }

    @Test
    fun carrierWebLoginDialog_cellularOneTapUrlUsesMobileUaAndNavigatorOverride() {
        val mailUrl = com.iosflow.monitor.network.MobileSilentReauthHelper.MAIL139_ONE_TAP_SSO_URL
        val touchLoginUrl = "https://login.10086.cn/html/login/touch.html?channelID=12003"
        assertTrue(com.iosflow.monitor.ui.webview.isMobileCellularOneTapUrl(mailUrl))
        assertTrue(com.iosflow.monitor.ui.webview.isMobileCellularOneTapUrl("https://www.cmpassport.com/h5/"))
        assertTrue(
            com.iosflow.monitor.ui.webview.resolveCarrierWebLoginUserAgent(Carrier.MOBILE, mailUrl)
                .contains("Mobile Safari")
        )
        assertTrue(
            com.iosflow.monitor.ui.webview.resolveCarrierWebLoginUserAgent(Carrier.MOBILE, touchLoginUrl)
                .contains("Mobile Safari")
        )
        val navJs = com.iosflow.monitor.network.MobileSilentReauthHelper.buildCellularNavigatorOverrideJs(true)
        assertTrue(navJs.contains("cellular"))
        assertEquals("", com.iosflow.monitor.network.MobileSilentReauthHelper.buildCellularNavigatorOverrideJs(false))
    }
}
