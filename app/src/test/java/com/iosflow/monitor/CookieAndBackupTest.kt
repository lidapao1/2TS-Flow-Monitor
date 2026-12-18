package com.iosflow.monitor

import com.iosflow.monitor.data.BackupCodec
import com.iosflow.monitor.model.AlertMode
import com.iosflow.monitor.model.AuthMode
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.model.MonitorSettings
import com.iosflow.monitor.model.ThemePreference
import com.iosflow.monitor.network.CmccAppDirectAuth
import com.iosflow.monitor.network.HttpClientProvider
import com.iosflow.monitor.ui.theme.ThemePackCatalog
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CookieAndBackupTest {

    @Test
    fun mergeCookies_preservesProtectedAuthCookiesOnMaxAgeZero() {
        val initial = "cmccssotoken=SSO_SECRET_123; uuid=UUID_72H_XYZ; jsessionid-cmcc=OLD_JSID; ecs_token=UNI_TOK"
        val merged = HttpClientProvider.mergeCookies(
            initial,
            listOf(
                "jsessionid-cmcc=; Max-Age=0; Path=/",
                "cmccssotoken=; Max-Age=0; Path=/",
                "uuid=deleted; Expires=Thu, 01 Jan 1970 00:00:00 GMT",
                "token_online=ONLINE_OK; Path=/; HttpOnly",
                "d.sid=NEW_SID_456; Path=/"
            )
        )
        assertEquals("SSO_SECRET_123", HttpClientProvider.extractCookieValue(merged, "cmccssotoken"))
        assertEquals("UUID_72H_XYZ", HttpClientProvider.extractCookieValue(merged, "uuid"))
        assertEquals("UNI_TOK", HttpClientProvider.extractCookieValue(merged, "ecs_token"))
        assertEquals("ONLINE_OK", HttpClientProvider.extractCookieValue(merged, "token_online"))
        assertEquals("NEW_SID_456", HttpClientProvider.extractCookieValue(merged, "d.sid"))
        assertNull(HttpClientProvider.extractCookieValue(merged, "jsessionid-cmcc"))
    }

    @Test
    fun backupCodec_roundTripsFullAndMaskedPayloads() {
        val accounts = listOf(
            CarrierAccount(
                id = "m1",
                name = "移动主卡",
                carrier = Carrier.MOBILE,
                authMode = AuthMode.DIRECT_LOGIN,
                phone = "13511111234",
                cookie = "cmccssotoken=abc; uuid=xyz",
                extraJson = "{\"mobilePassword\":\"123456\"}"
            )
        )
        val settings = MonitorSettings(
            refreshIntervalSec = 15,
            compactOverlay = true,
            overlayEdgeSnap = false,
            overlayAlphaPermille = 800,
            themePreference = ThemePreference.DARK
        )

        val clip = BackupCodec.encodeClipboardPayload(accounts, settings, includeSecrets = true)
        assertTrue(clip.startsWith(BackupCodec.BACKUP_PREFIX))

        val decoded = BackupCodec.decodeBackup(clip)
        assertNotNull(decoded)
        assertEquals(1, decoded!!.first.size)
        assertEquals("cmccssotoken=abc; uuid=xyz", decoded.first[0].cookie)
        assertEquals(15, decoded.second!!.refreshIntervalSec)
        assertEquals(800, decoded.second!!.overlayAlphaPermille)
        assertFalse(decoded.second!!.overlayEdgeSnap)

        val maskedJson = BackupCodec.buildBackupJson(accounts, settings, includeSecrets = false).toString()
        assertFalse(maskedJson.contains("SSO_SECRET"))
        assertFalse(maskedJson.contains("cmccssotoken=abc"))
        assertTrue(maskedJson.contains(BackupCodec.MASKED_SECRET))
    }

    @Test
    fun backupCodec_rejectsMalformedAndEmptyPayloadsGracefully() {
        assertNull(BackupCodec.decodeBackup(""))
        assertNull(BackupCodec.decodeBackup("2TS_BACKUP_V2:not_valid_base64!!!"))
        assertNull(BackupCodec.decodeBackup("{\"schema\":2}"))
    }

    @Test
    fun backupCodec_maskedExportAndRestorePreviewDistinguishConfigOnlyVsFull() {
        val fullAcc = CarrierAccount(
            id = "m_h5",
            name = "移动主卡",
            carrier = Carrier.MOBILE,
            authMode = AuthMode.MANUAL_COOKIE,
            phone = "13500001234",
            cookie = "JSESSIONID=H5_SECRET_999",
            appId = "CMCC_APP_ID",
            extraJson = """{"mobileH5Gateway":true,"mobileH5Xk":"SECRET_XK_777"}"""
        )
        assertFalse(BackupCodec.isMaskedAccount(fullAcc))

        val settings = MonitorSettings(billingCycleDay = 10)
        val fullPayload = BackupCodec.encodeClipboardPayload(listOf(fullAcc), settings, includeSecrets = true)
        val fullPreview = BackupCodec.buildRestorePreviewMessage(fullPayload)
        assertNotNull(fullPreview)
        assertTrue(fullPreview!!.contains("识别到完整备份：包含 1 个账号（移动×1）"))

        val maskedPayload = BackupCodec.encodeClipboardPayload(listOf(fullAcc), settings, includeSecrets = false)
        val maskedDecoded = BackupCodec.decodeBackup(maskedPayload)!!
        val maskedAcc = maskedDecoded.first.single()
        assertTrue(BackupCodec.isMaskedAccount(maskedAcc))
        assertEquals("135****1234", maskedAcc.phone)
        assertEquals(BackupCodec.MASKED_SECRET, maskedAcc.appId)
        assertFalse(maskedAcc.extraJson.contains("SECRET_XK_777"))

        val maskedPreview = BackupCodec.buildRestorePreviewMessage(maskedPayload)
        assertNotNull(maskedPreview)
        assertTrue(maskedPreview!!.contains("识别到脱敏配置分享"))

        assertNull(BackupCodec.buildRestorePreviewMessage("not-a-backup-payload"))
    }

    @Test
    fun backupCodec_roundTripsHideOverlayInAppAndDefaultsMissingToTrue() {
        val disabled = MonitorSettings(hideOverlayInApp = false)
        val jsonDisabled = BackupCodec.settingsToJson(disabled).toString()
        val parsedDisabled = BackupCodec.parseSettings(jsonDisabled)
        assertFalse(parsedDisabled.hideOverlayInApp)

        val parsedMissing = BackupCodec.parseSettings("""{"refreshIntervalSec":15}""")
        assertTrue(parsedMissing.hideOverlayInApp)
    }

    @Test
    fun mergeCookies_protectsMobileTelNumTicketIdAndUidFromDeletion() {
        val initial = "telNum=13800138000; ticketID=TICK123; UID=UID456; tempCookie=oldVal"
        val merged = com.iosflow.monitor.network.HttpClientProvider.mergeCookies(
            initial,
            listOf(
                "telNum=; Max-Age=0",
                "ticketID=deleted",
                "UID=; Expires=Thu, 01 Jan 1970 00:00:00 GMT",
                "tempCookie=; Max-Age=0"
            )
        )
        assertEquals("13800138000", com.iosflow.monitor.network.HttpClientProvider.extractCookieValue(merged, "telNum"))
        assertEquals("TICK123", com.iosflow.monitor.network.HttpClientProvider.extractCookieValue(merged, "ticketID"))
        assertEquals("UID456", com.iosflow.monitor.network.HttpClientProvider.extractCookieValue(merged, "UID"))
        assertNull(com.iosflow.monitor.network.HttpClientProvider.extractCookieValue(merged, "tempCookie"))
    }

    @Test
    fun backupCodec_roundTripsAndClampsThemeGalleryAndStickerSettings() {
        val custom = MonitorSettings(
            accentPreset = 6,
            themePackId = "anime_sakura",
            activeBgSource = "gallery:img_123.jpg",
            randomGalleryBgOnLaunch = true,
            overlayBgImageEnabled = true,
            overlayBgImageAlphaPermille = 540,
            mascotStickerEnabled = true,
            customStickerUsed = true
        )
        val encoded = BackupCodec.settingsToJson(custom).toString()
        val parsed = BackupCodec.parseSettings(encoded)
        assertEquals(6, parsed.accentPreset)
        assertEquals("anime_sakura", parsed.themePackId)
        assertEquals("gallery:img_123.jpg", parsed.activeBgSource)
        assertTrue(parsed.randomGalleryBgOnLaunch)
        assertTrue(parsed.overlayBgImageEnabled)
        assertEquals(540, parsed.overlayBgImageAlphaPermille)
        assertTrue(parsed.mascotStickerEnabled)
        assertTrue(parsed.customStickerUsed)

        val clamped = BackupCodec.parseSettings(
            """{"themePackId":"","overlayBgImageAlphaPermille":9999,"accentPreset":99}"""
        )
        assertEquals("classic", clamped.themePackId)
        assertEquals("", clamped.activeBgSource)
        assertFalse(clamped.randomGalleryBgOnLaunch)
        assertFalse(clamped.overlayBgImageEnabled)
        assertEquals(850, clamped.overlayBgImageAlphaPermille)
        assertFalse(clamped.mascotStickerEnabled)
        assertFalse(clamped.customStickerUsed)
        assertEquals(7, clamped.accentPreset)
    }

    @Test
    fun themePackCatalog_resolvesAllPacksAndAccentColors() {
        assertEquals(5, ThemePackCatalog.packs.size)
        assertEquals("themes/theme_nailong.jpg", ThemePackCatalog.findById("nailong").assetPath)
        assertEquals("themes/theme_naiwa.jpg", ThemePackCatalog.findById("naiwa").assetPath)
        assertEquals("themes/theme_anime_sakura.jpg", ThemePackCatalog.findById("anime_sakura").assetPath)
        assertEquals("themes/theme_anime_starry.jpg", ThemePackCatalog.findById("anime_starry").assetPath)
        assertEquals("classic", ThemePackCatalog.findById("non_existent_id").id)

        assertEquals(
            ThemePackCatalog.findById("nailong").accentColor,
            ThemePackCatalog.resolveOverviewAccent("nailong", 1, isDark = false)
        )
        assertEquals(
            androidx.compose.ui.graphics.Color(0xFF007AFF),
            ThemePackCatalog.resolveOverviewAccent("classic", 1, isDark = false)
        )
        assertEquals(
            androidx.compose.ui.graphics.Color(0xFF0A84FF),
            ThemePackCatalog.resolveOverviewAccent("classic", 1, isDark = true)
        )
    }

    @Test
    fun backupCodec_roundTripsAndClampsAppCardAlphaPermille() {
        val custom = MonitorSettings(appCardAlphaPermille = 350)
        val encoded = BackupCodec.settingsToJson(custom).toString()
        val parsed = BackupCodec.parseSettings(encoded)
        assertEquals(350, parsed.appCardAlphaPermille)

        val clampedLow = BackupCodec.parseSettings("""{"appCardAlphaPermille":50}""")
        assertEquals(200, clampedLow.appCardAlphaPermille)

        val clampedHigh = BackupCodec.parseSettings("""{"appCardAlphaPermille":1500}""")
        assertEquals(1000, clampedHigh.appCardAlphaPermille)
    }

    @Test
    fun isCookieExpiresInPast_andMergeCookies_handles2025Past2026AndFuture2027Accurately() {
        val nowDec2026 = Instant.parse("2026-12-18T15:00:00Z").toEpochMilli()

        assertTrue(HttpClientProvider.isCookieExpiresInPast("Expires=0", nowDec2026))
        assertTrue(HttpClientProvider.isCookieExpiresInPast("Expires=Thu, 01-Jan-70 00:00:01 GMT", nowDec2026))
        assertTrue(HttpClientProvider.isCookieExpiresInPast("Expires=Thu, 18-Dec-2025 12:00:00 GMT", nowDec2026))
        assertTrue(HttpClientProvider.isCookieExpiresInPast("Expires=Fri, 18 Dec 2026 01:00:00 UTC", nowDec2026))

        assertFalse(HttpClientProvider.isCookieExpiresInPast("Expires=Sat, 19-Dec-2026 15:00:00 GMT", nowDec2026))
        assertFalse(HttpClientProvider.isCookieExpiresInPast("Expires=Sun, 18-Jan-2027 15:00:00 GMT", nowDec2026))
        assertFalse(HttpClientProvider.isCookieExpiresInPast("Expires=Wed, 18-Jan-2034 00:00:00 GMT", nowDec2026))

        val mergedCmcc = CmccAppDirectAuth.mergeAppCookie(
            previous = "UID=KEEP_UID; JSESSIONID=OLD_JSID; stale_flag=1",
            setCookieHeaders = listOf(
                "stale_flag=1; Expires=Thu, 18-Dec-2025 00:00:00 GMT; Path=/",
                "UID=KEEP_UID; Expires=Thu, 18-Dec-2025 00:00:00 GMT; Path=/",
                "JSESSIONID=FRESH_JSID; Expires=Sun, 18-Jan-2027 00:00:00 GMT; Path=/"
            ),
            nowEpochMs = nowDec2026
        )
        assertEquals("KEEP_UID", HttpClientProvider.extractCookieValue(mergedCmcc, "UID"))
        assertEquals("FRESH_JSID", HttpClientProvider.extractCookieValue(mergedCmcc, "JSESSIONID"))
        assertNull(HttpClientProvider.extractCookieValue(mergedCmcc, "stale_flag"))
    }

    @Test
    fun backupCodec_roundTripsEveryNonDefaultMonitorSettingsField() {
        val customized = MonitorSettings(
            refreshIntervalSec = 45,
            touchThrough = true,
            compactOverlay = true,
            floatX = 128,
            floatY = 412,
            alertThresholdMb = 25.5,
            alertMode = AlertMode.VIBRATE,
            rootAutoDisableData = true,
            hideFromRecents = true,
            themePreference = ThemePreference.DARK,
            disclaimerAccepted = true,
            accentPreset = 4,
            showOverlayNetSpeed = false,
            showOverlayPollCount = false,
            overlayEdgeSnap = false,
            overlayAlphaPermille = 760,
            autoStartOnBoot = true,
            billingCycleDay = 18,
            screenOffSlowPoll = false,
            doubleTapMiniCapsule = false,
            vpnDropAlertEnabled = true,
            lowQuotaAlertMb = 512.0,
            webhookUrl = "https://api.day.app/demo_key",
            hideOverlayInApp = false,
            customOverlayTextEnabled = true,
            customCloseTemplate = "剩:[TS] 跳:[TD!]",
            customOpenTemplate = "套餐:[name]\n总:[sum]",
            customSuccinctTemplate = "[TD!]",
            showExpandedActionButtons = false,
            overlayTextColorHex = "#FFE5F0FF",
            overlayTextSizeSp = 15,
            overlayLineSpacingPermille = 1150,
            overlayBgColorHex = "#D90B0E17",
            overlayBorderEnabled = false,
            overlayCornerRadiusDp = 20,
            overlayPaddingCsv = "14,9,14,9",
            customNotificationEnabled = true,
            notificationTitleTemplate = "[carrier] [TS]",
            notificationBodyTemplate = "跳:[TD] 免:[FU]",
            notificationHighPriority = true,
            notificationShowRefreshBtn = false,
            notificationShowResetBtn = false,
            notificationShowWindowBtn = true,
            notificationShowStopBtn = false,
            alertThresholdStepMb = 10.0,
            alertPopupDialogEnabled = false,
            alertOnceOnly = true,
            alertSeparateNotifications = true,
            customAlertTitleTemplate = "自定义告警",
            customAlertSubtitleTemplate = "跳点已超阈值",
            unlimitedCountAsFree = true,
            provinceCountAsFree = true,
            includePublicFreeInDelta = false,
            energySavingHideWhenScreenOff = true,
            networkStateAutoPause = false,
            dailyAutoResetBaseline = true,
            queryIpEnabled = true,
            ipQueryLimitOncePerNet = false,
            ipSourceIndex = 3,
            appFontScalePermille = 1050,
            exitConfirmEnabled = false,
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
            customAppBgAlphaPermille = 420,
            customAppBgNightAlphaPermille = 310,
            customAppBgBlurDp = 14,
            appCardAlphaPermille = 680,
            appDensityScalePermille = 980,
            customServiceLinksJson = """[{"id":"1","title":"账单","url":"https://10086.cn","carrier":"MOBILE"}]""",
            themePackId = "nailong",
            activeBgSource = "asset:themes/theme_nailong.jpg",
            randomGalleryBgOnLaunch = true,
            overlayBgImageEnabled = true,
            overlayBgImageAlphaPermille = 460,
            mascotStickerEnabled = true,
            customStickerUsed = true
        )
        val roundTripped = BackupCodec.parseSettings(BackupCodec.settingsToJson(customized).toString())
        assertEquals(customized, roundTripped)
    }
}
