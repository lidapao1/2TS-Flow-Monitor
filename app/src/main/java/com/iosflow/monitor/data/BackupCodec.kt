package com.iosflow.monitor.data

import com.iosflow.monitor.model.AlertMode
import com.iosflow.monitor.model.AuthMode
import com.iosflow.monitor.model.BucketCategory
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.CarrierAccount
import com.iosflow.monitor.model.CustomServiceLink
import com.iosflow.monitor.model.MonitorSettings
import com.iosflow.monitor.model.ThemePreference
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64

internal object BackupCodec {
    const val BACKUP_PREFIX = "2TS_BACKUP_V2:"
    const val MASKED_SECRET = "[MASKED]"

    data class DecodedBackup(
        val accounts: List<CarrierAccount>,
        val settings: MonitorSettings?,
        val categoryOverrides: Map<String, BucketCategory> = emptyMap()
    )

    fun encodeClipboardPayload(
        accounts: List<CarrierAccount>,
        settings: MonitorSettings,
        includeSecrets: Boolean = true,
        categoryOverrides: Map<String, BucketCategory> = emptyMap()
    ): String {
        val raw = buildBackupJson(accounts, settings, includeSecrets, categoryOverrides).toString()
        val encoded = Base64.getEncoder().encodeToString(raw.toByteArray(Charsets.UTF_8))
        return "$BACKUP_PREFIX$encoded"
    }

    fun buildBackupJson(
        accounts: List<CarrierAccount>,
        settings: MonitorSettings,
        includeSecrets: Boolean = true,
        categoryOverrides: Map<String, BucketCategory> = emptyMap()
    ): JSONObject {
        val accArray = JSONArray()
        for (acc in accounts) {
            val sanitized = if (includeSecrets) acc else maskAccountSecrets(acc)
            accArray.put(accountToJson(sanitized))
        }
        val exportSettings = if (includeSecrets || settings.webhookUrl.isBlank()) {
            settings
        } else {
            settings.copy(webhookUrl = MASKED_SECRET)
        }
        return JSONObject().apply {
            put("schema", 2)
            put("app", "2TS")
            put("exportedAt", System.currentTimeMillis())
            put("includeSecrets", includeSecrets)
            put("settings", settingsToJson(exportSettings))
            put("accounts", accArray)
            if (categoryOverrides.isNotEmpty() && includeSecrets) {
                val ovObj = JSONObject()
                categoryOverrides.forEach { (k, cat) -> ovObj.put(k, cat.name) }
                put("categoryOverrides", ovObj)
            }
        }
    }

    fun decodeBackup(raw: String): Pair<List<CarrierAccount>, MonitorSettings?>? {
        val full = decodeBackupFull(raw) ?: return null
        return full.accounts to full.settings
    }

    fun decodeBackupFull(raw: String): DecodedBackup? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val jsonText = if (trimmed.startsWith(BACKUP_PREFIX)) {
            val payload = trimmed.removePrefix(BACKUP_PREFIX).trim()
            runCatching {
                String(Base64.getDecoder().decode(payload), Charsets.UTF_8)
            }.getOrNull() ?: return null
        } else {
            trimmed
        }
        return runCatching {
            val root = JSONObject(jsonText)
            val accArr = root.optJSONArray("accounts") ?: return null
            val accounts = parseAccountsArray(accArr)
            val settingsObj = root.optJSONObject("settings")
            val parsedSettings = settingsObj?.let(::parseSettingsObject)
            val overridesObj = root.optJSONObject("categoryOverrides")
            val parsedOverrides = if (overridesObj != null) {
                val map = mutableMapOf<String, BucketCategory>()
                val keys = overridesObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val name = overridesObj.optString(key, "")
                    if (key.isNotBlank() && name.isNotBlank()) {
                        runCatching { BucketCategory.valueOf(name) }.getOrNull()?.let { map[key] = it }
                    }
                }
                map
            } else {
                emptyMap()
            }
            DecodedBackup(
                accounts = accounts,
                settings = parsedSettings,
                categoryOverrides = parsedOverrides
            )
        }.getOrNull()
    }

    fun isMaskedAccount(acc: CarrierAccount): Boolean {
        return acc.cookie == MASKED_SECRET ||
            acc.token == MASKED_SECRET ||
            acc.appId == MASKED_SECRET ||
            acc.phone == MASKED_SECRET ||
            acc.phone.contains("****") ||
            acc.extraJson == MASKED_SECRET ||
            acc.extraJson.contains(MASKED_SECRET)
    }

    fun buildRestorePreviewMessage(raw: String): String? {
        val decoded = decodeBackupFull(raw) ?: return null
        val accounts = decoded.accounts
        val parsedSettings = decoded.settings
        val credentialAccounts = accounts.filterNot { isMaskedAccount(it) }
        if (credentialAccounts.isEmpty()) {
            if (parsedSettings == null) return null
            return "识别到脱敏配置分享：仅恢复悬浮窗样式、阈值与月结日配置（自动跳过不含密钥的脱敏账号，本机现有账号与证书安全策略不受影响）。"
        }
        val summary = credentialAccounts.groupingBy { it.carrier.shortName }.eachCount().entries
            .joinToString("、") { "${it.key}×${it.value}" }
        val overrideNote = if (decoded.categoryOverrides.isNotEmpty()) "与流量包分类修正" else ""
        return "识别到完整备份：包含 ${credentialAccounts.size} 个账号（$summary）" +
            (if (parsedSettings != null) "及监控配置$overrideNote" else overrideNote) +
            "。\n相同手机号的账号将自动合并更新，其余本机账号保留。"
    }

    private fun maskAccountSecrets(acc: CarrierAccount): CarrierAccount {
        val maskedPhone = when {
            acc.phone.length >= 7 -> "${acc.phone.take(3)}****${acc.phone.takeLast(4)}"
            acc.phone.isNotBlank() -> MASKED_SECRET
            else -> ""
        }
        return acc.copy(
            phone = maskedPhone,
            cookie = if (acc.cookie.isNotBlank()) MASKED_SECRET else "",
            token = if (acc.token.isNotBlank()) MASKED_SECRET else "",
            appId = if (acc.appId.isNotBlank()) MASKED_SECRET else "",
            extraJson = if (acc.extraJson.isNotBlank()) MASKED_SECRET else ""
        )
    }

    fun accountToJson(acc: CarrierAccount): JSONObject = JSONObject().apply {
        put("id", acc.id)
        put("name", acc.name)
        put("carrier", acc.carrier.name)
        put("authMode", acc.authMode.name)
        put("phone", acc.phone)
        put("cookie", acc.cookie)
        put("token", acc.token)
        put("appId", acc.appId)
        put("extraJson", acc.extraJson)
        put("lastRefreshTime", acc.lastRefreshTime)
        put("statusNote", acc.statusNote)
    }

    fun parseAccounts(raw: String): List<CarrierAccount> {
        return try {
            parseAccountsArray(JSONArray(raw))
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun parseAccountsArray(arr: JSONArray): List<CarrierAccount> {
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id", "")
                if (id.isBlank()) continue
                add(
                    CarrierAccount(
                        id = id,
                        name = obj.optString("name", ""),
                        carrier = enumOrDefault(obj.optString("carrier"), Carrier.UNICOM),
                        authMode = enumOrDefault(obj.optString("authMode"), AuthMode.MANUAL_COOKIE),
                        phone = obj.optString("phone", ""),
                        cookie = obj.optString("cookie", ""),
                        token = obj.optString("token", ""),
                        appId = obj.optString("appId", ""),
                        extraJson = obj.optString("extraJson", ""),
                        lastRefreshTime = obj.optLong("lastRefreshTime", 0L),
                        statusNote = obj.optString("statusNote", "")
                    )
                )
            }
        }
    }

    fun settingsToJson(s: MonitorSettings): JSONObject = JSONObject().apply {
        put("refreshIntervalSec", s.refreshIntervalSec)
        put("touchThrough", s.touchThrough)
        put("compactOverlay", s.compactOverlay)
        put("floatX", s.floatX)
        put("floatY", s.floatY)
        put("alertThresholdMb", if (s.alertThresholdMb.isNaN() || s.alertThresholdMb.isInfinite()) 0.0 else s.alertThresholdMb)
        put("alertMode", s.alertMode.name)
        put("rootAutoDisableData", s.rootAutoDisableData)
        put("hideFromRecents", s.hideFromRecents)
        put("themePreference", s.themePreference.name)
        put("disclaimerAccepted", s.disclaimerAccepted)
        put("accentPreset", s.accentPreset)
        put("showOverlayNetSpeed", s.showOverlayNetSpeed)
        put("showOverlayPollCount", s.showOverlayPollCount)
        put("overlayEdgeSnap", s.overlayEdgeSnap)
        put("overlayAlphaPermille", s.overlayAlphaPermille)
        put("autoStartOnBoot", s.autoStartOnBoot)
        put("billingCycleDay", s.billingCycleDay)
        put("screenOffSlowPoll", s.screenOffSlowPoll)
        put("doubleTapMiniCapsule", s.doubleTapMiniCapsule)
        put("vpnDropAlertEnabled", s.vpnDropAlertEnabled)
        put("lowQuotaAlertMb", if (s.lowQuotaAlertMb.isNaN() || s.lowQuotaAlertMb.isInfinite()) 0.0 else s.lowQuotaAlertMb)
        put("webhookUrl", s.webhookUrl.trim())
        put("hideOverlayInApp", s.hideOverlayInApp)
        put("customOverlayTextEnabled", s.customOverlayTextEnabled)
        put("customCloseTemplate", s.customCloseTemplate)
        put("customOpenTemplate", s.customOpenTemplate)
        put("customSuccinctTemplate", s.customSuccinctTemplate)
        put("showExpandedActionButtons", s.showExpandedActionButtons)
        put("overlayTextColorHex", s.overlayTextColorHex)
        put("overlayTextSizeSp", s.overlayTextSizeSp)
        put("overlayLineSpacingPermille", s.overlayLineSpacingPermille)
        put("overlayBgColorHex", s.overlayBgColorHex)
        put("overlayBorderEnabled", s.overlayBorderEnabled)
        put("overlayCornerRadiusDp", s.overlayCornerRadiusDp)
        put("overlayPaddingCsv", s.overlayPaddingCsv)
        put("customNotificationEnabled", s.customNotificationEnabled)
        put("notificationTitleTemplate", s.notificationTitleTemplate)
        put("notificationBodyTemplate", s.notificationBodyTemplate)
        put("notificationHighPriority", s.notificationHighPriority)
        put("notificationShowRefreshBtn", s.notificationShowRefreshBtn)
        put("notificationShowResetBtn", s.notificationShowResetBtn)
        put("notificationShowWindowBtn", s.notificationShowWindowBtn)
        put("notificationShowStopBtn", s.notificationShowStopBtn)
        put("alertThresholdStepMb", if (s.alertThresholdStepMb.isNaN() || s.alertThresholdStepMb.isInfinite()) 0.0 else s.alertThresholdStepMb)
        put("alertPopupDialogEnabled", s.alertPopupDialogEnabled)
        put("alertOnceOnly", s.alertOnceOnly)
        put("alertSeparateNotifications", s.alertSeparateNotifications)
        put("customAlertTitleTemplate", s.customAlertTitleTemplate)
        put("customAlertSubtitleTemplate", s.customAlertSubtitleTemplate)
        put("unlimitedCountAsFree", s.unlimitedCountAsFree)
        put("provinceCountAsFree", s.provinceCountAsFree)
        put("includePublicFreeInDelta", s.includePublicFreeInDelta)
        put("energySavingHideWhenScreenOff", s.energySavingHideWhenScreenOff)
        put("networkStateAutoPause", s.networkStateAutoPause)
        put("dailyAutoResetBaseline", s.dailyAutoResetBaseline)
        put("queryIpEnabled", s.queryIpEnabled)
        put("ipQueryLimitOncePerNet", s.ipQueryLimitOncePerNet)
        put("ipSourceIndex", s.ipSourceIndex)
        put("appFontScalePermille", s.appFontScalePermille)
        put("exitConfirmEnabled", s.exitConfirmEnabled)
        put("alertNotificationEnabled", s.alertNotificationEnabled)
        put("queryBalanceEnabled", s.queryBalanceEnabled)
        put("balanceQueryLimitEnabled", s.balanceQueryLimitEnabled)
        put("queryPointsEnabled", s.queryPointsEnabled)
        put("pointsQueryLimitEnabled", s.pointsQueryLimitEnabled)
        put("autoDailySignEnabled", s.autoDailySignEnabled)
        put("ignoreSslCertEnabled", s.ignoreSslCertEnabled)
        put("ignoreHostnameVerifierEnabled", s.ignoreHostnameVerifierEnabled)
        put("cacheFlowSummaryEnabled", s.cacheFlowSummaryEnabled)
        put("cachePackageRawEnabled", s.cachePackageRawEnabled)
        put("cacheRequestLogEnabled", s.cacheRequestLogEnabled)
        put("cacheErrorLogEnabled", s.cacheErrorLogEnabled)
        put("customAppBgEnabled", s.customAppBgEnabled)
        put("customAppBgAlphaPermille", s.customAppBgAlphaPermille)
        put("customAppBgNightAlphaPermille", s.customAppBgNightAlphaPermille)
        put("customAppBgBlurDp", s.customAppBgBlurDp)
        put("appCardAlphaPermille", s.appCardAlphaPermille)
        put("appDensityScalePermille", s.appDensityScalePermille)
        put("customServiceLinksJson", s.customServiceLinksJson)
        put("themePackId", s.themePackId)
        put("activeBgSource", s.activeBgSource)
        put("randomGalleryBgOnLaunch", s.randomGalleryBgOnLaunch)
        put("overlayBgImageEnabled", s.overlayBgImageEnabled)
        put("overlayBgImageAlphaPermille", s.overlayBgImageAlphaPermille)
        put("mascotStickerEnabled", s.mascotStickerEnabled)
        put("customStickerUsed", s.customStickerUsed)
        put("monitorDisplayMode", s.monitorDisplayMode)
        put("statusBarIconMode", s.statusBarIconMode)
        put("richNotificationCardEnabled", s.richNotificationCardEnabled)
        put("dailyUsageLimitMb", if (s.dailyUsageLimitMb.isNaN() || s.dailyUsageLimitMb.isInfinite()) 0.0 else s.dailyUsageLimitMb)
    }

    fun parseSettings(raw: String): MonitorSettings {
        return try {
            parseSettingsObject(JSONObject(raw))
        } catch (_: Exception) {
            MonitorSettings()
        }
    }

    fun parseSettingsObject(obj: JSONObject): MonitorSettings {
        val thresholdRaw = obj.optDouble("alertThresholdMb", 0.0)
        val safeThreshold = if (thresholdRaw.isNaN() || thresholdRaw.isInfinite()) 0.0 else thresholdRaw
        val lowQuotaRaw = obj.optDouble("lowQuotaAlertMb", 0.0)
        val safeLowQuota = if (lowQuotaRaw.isNaN() || lowQuotaRaw.isInfinite()) 0.0 else lowQuotaRaw
        val stepRaw = obj.optDouble("alertThresholdStepMb", 0.0)
        val safeStep = if (stepRaw.isNaN() || stepRaw.isInfinite()) 0.0 else stepRaw
        val dailyLimitRaw = obj.optDouble("dailyUsageLimitMb", 0.0)
        val safeDailyLimit = if (dailyLimitRaw.isNaN() || dailyLimitRaw.isInfinite()) 0.0 else dailyLimitRaw
        val defaults = MonitorSettings()
        return MonitorSettings(
            refreshIntervalSec = obj.optInt("refreshIntervalSec", 30).coerceAtLeast(5),
            touchThrough = obj.optBoolean("touchThrough", false),
            compactOverlay = obj.optBoolean("compactOverlay", false),
            floatX = obj.optInt("floatX", 40),
            floatY = obj.optInt("floatY", 220),
            alertThresholdMb = safeThreshold.coerceAtLeast(0.0),
            alertMode = enumOrDefault(obj.optString("alertMode"), AlertMode.SOUND_AND_VIBRATE),
            rootAutoDisableData = obj.optBoolean("rootAutoDisableData", false),
            hideFromRecents = obj.optBoolean("hideFromRecents", false),
            themePreference = enumOrDefault(obj.optString("themePreference"), ThemePreference.LIGHT),
            disclaimerAccepted = obj.optBoolean("disclaimerAccepted", false),
            accentPreset = obj.optInt("accentPreset", 0).coerceIn(0, 7),
            showOverlayNetSpeed = obj.optBoolean("showOverlayNetSpeed", true),
            showOverlayPollCount = obj.optBoolean("showOverlayPollCount", true),
            overlayEdgeSnap = obj.optBoolean("overlayEdgeSnap", true),
            overlayAlphaPermille = obj.optInt("overlayAlphaPermille", 920).coerceIn(550, 1000),
            autoStartOnBoot = obj.optBoolean("autoStartOnBoot", false),
            billingCycleDay = obj.optInt("billingCycleDay", 1).coerceIn(1, 31),
            screenOffSlowPoll = obj.optBoolean("screenOffSlowPoll", true),
            doubleTapMiniCapsule = obj.optBoolean("doubleTapMiniCapsule", true),
            vpnDropAlertEnabled = obj.optBoolean("vpnDropAlertEnabled", false),
            lowQuotaAlertMb = safeLowQuota.coerceAtLeast(0.0),
            webhookUrl = obj.optString("webhookUrl", "").trim(),
            hideOverlayInApp = obj.optBoolean("hideOverlayInApp", true),
            customOverlayTextEnabled = obj.optBoolean("customOverlayTextEnabled", defaults.customOverlayTextEnabled),
            customCloseTemplate = obj.optString("customCloseTemplate", defaults.customCloseTemplate),
            customOpenTemplate = obj.optString("customOpenTemplate", defaults.customOpenTemplate),
            customSuccinctTemplate = obj.optString("customSuccinctTemplate", defaults.customSuccinctTemplate),
            showExpandedActionButtons = obj.optBoolean("showExpandedActionButtons", defaults.showExpandedActionButtons),
            overlayTextColorHex = obj.optString("overlayTextColorHex", defaults.overlayTextColorHex).trim().ifBlank { defaults.overlayTextColorHex },
            overlayTextSizeSp = obj.optInt("overlayTextSizeSp", defaults.overlayTextSizeSp).coerceIn(8, 30),
            overlayLineSpacingPermille = obj.optInt("overlayLineSpacingPermille", defaults.overlayLineSpacingPermille).coerceIn(700, 1600),
            overlayBgColorHex = obj.optString("overlayBgColorHex", defaults.overlayBgColorHex).trim().ifBlank { defaults.overlayBgColorHex },
            overlayBorderEnabled = obj.optBoolean("overlayBorderEnabled", defaults.overlayBorderEnabled),
            overlayCornerRadiusDp = obj.optInt("overlayCornerRadiusDp", defaults.overlayCornerRadiusDp).coerceIn(0, 32),
            overlayPaddingCsv = obj.optString("overlayPaddingCsv", defaults.overlayPaddingCsv).trim().ifBlank { defaults.overlayPaddingCsv },
            customNotificationEnabled = obj.optBoolean("customNotificationEnabled", defaults.customNotificationEnabled),
            notificationTitleTemplate = obj.optString("notificationTitleTemplate", defaults.notificationTitleTemplate),
            notificationBodyTemplate = obj.optString("notificationBodyTemplate", defaults.notificationBodyTemplate),
            notificationHighPriority = obj.optBoolean("notificationHighPriority", defaults.notificationHighPriority),
            notificationShowRefreshBtn = obj.optBoolean("notificationShowRefreshBtn", defaults.notificationShowRefreshBtn),
            notificationShowResetBtn = obj.optBoolean("notificationShowResetBtn", defaults.notificationShowResetBtn),
            notificationShowWindowBtn = obj.optBoolean("notificationShowWindowBtn", defaults.notificationShowWindowBtn),
            notificationShowStopBtn = obj.optBoolean("notificationShowStopBtn", defaults.notificationShowStopBtn),
            alertThresholdStepMb = safeStep.coerceAtLeast(0.0),
            alertPopupDialogEnabled = obj.optBoolean("alertPopupDialogEnabled", defaults.alertPopupDialogEnabled),
            alertOnceOnly = obj.optBoolean("alertOnceOnly", defaults.alertOnceOnly),
            alertSeparateNotifications = obj.optBoolean("alertSeparateNotifications", defaults.alertSeparateNotifications),
            customAlertTitleTemplate = obj.optString("customAlertTitleTemplate", defaults.customAlertTitleTemplate),
            customAlertSubtitleTemplate = obj.optString("customAlertSubtitleTemplate", defaults.customAlertSubtitleTemplate),
            unlimitedCountAsFree = obj.optBoolean("unlimitedCountAsFree", defaults.unlimitedCountAsFree),
            provinceCountAsFree = obj.optBoolean("provinceCountAsFree", defaults.provinceCountAsFree),
            includePublicFreeInDelta = obj.optBoolean("includePublicFreeInDelta", defaults.includePublicFreeInDelta),
            energySavingHideWhenScreenOff = obj.optBoolean("energySavingHideWhenScreenOff", defaults.energySavingHideWhenScreenOff),
            networkStateAutoPause = obj.optBoolean("networkStateAutoPause", defaults.networkStateAutoPause),
            dailyAutoResetBaseline = obj.optBoolean("dailyAutoResetBaseline", defaults.dailyAutoResetBaseline),
            queryIpEnabled = obj.optBoolean("queryIpEnabled", defaults.queryIpEnabled),
            ipQueryLimitOncePerNet = obj.optBoolean("ipQueryLimitOncePerNet", defaults.ipQueryLimitOncePerNet),
            ipSourceIndex = obj.optInt("ipSourceIndex", defaults.ipSourceIndex).coerceIn(0, 4),
            appFontScalePermille = obj.optInt("appFontScalePermille", defaults.appFontScalePermille).coerceIn(800, 1350),
            exitConfirmEnabled = obj.optBoolean("exitConfirmEnabled", defaults.exitConfirmEnabled),
            alertNotificationEnabled = obj.optBoolean("alertNotificationEnabled", defaults.alertNotificationEnabled),
            queryBalanceEnabled = obj.optBoolean("queryBalanceEnabled", defaults.queryBalanceEnabled),
            balanceQueryLimitEnabled = obj.optBoolean("balanceQueryLimitEnabled", defaults.balanceQueryLimitEnabled),
            queryPointsEnabled = obj.optBoolean("queryPointsEnabled", defaults.queryPointsEnabled),
            pointsQueryLimitEnabled = obj.optBoolean("pointsQueryLimitEnabled", defaults.pointsQueryLimitEnabled),
            autoDailySignEnabled = obj.optBoolean("autoDailySignEnabled", defaults.autoDailySignEnabled),
            ignoreSslCertEnabled = obj.optBoolean("ignoreSslCertEnabled", defaults.ignoreSslCertEnabled),
            ignoreHostnameVerifierEnabled = obj.optBoolean("ignoreHostnameVerifierEnabled", defaults.ignoreHostnameVerifierEnabled),
            cacheFlowSummaryEnabled = obj.optBoolean("cacheFlowSummaryEnabled", defaults.cacheFlowSummaryEnabled),
            cachePackageRawEnabled = obj.optBoolean("cachePackageRawEnabled", defaults.cachePackageRawEnabled),
            cacheRequestLogEnabled = obj.optBoolean("cacheRequestLogEnabled", defaults.cacheRequestLogEnabled),
            cacheErrorLogEnabled = obj.optBoolean("cacheErrorLogEnabled", defaults.cacheErrorLogEnabled),
            customAppBgEnabled = obj.optBoolean("customAppBgEnabled", defaults.customAppBgEnabled),
            customAppBgAlphaPermille = obj.optInt("customAppBgAlphaPermille", defaults.customAppBgAlphaPermille).coerceIn(50, 950),
            customAppBgNightAlphaPermille = obj.optInt("customAppBgNightAlphaPermille", defaults.customAppBgNightAlphaPermille).coerceIn(50, 950),
            customAppBgBlurDp = obj.optInt("customAppBgBlurDp", defaults.customAppBgBlurDp).coerceIn(0, 25),
            appCardAlphaPermille = obj.optInt("appCardAlphaPermille", defaults.appCardAlphaPermille).coerceIn(200, 1000),
            appDensityScalePermille = obj.optInt("appDensityScalePermille", defaults.appDensityScalePermille).coerceIn(850, 1120),
            customServiceLinksJson = obj.optString("customServiceLinksJson", defaults.customServiceLinksJson).ifBlank { "[]" },
            themePackId = obj.optString("themePackId", defaults.themePackId).trim().ifBlank { defaults.themePackId },
            activeBgSource = obj.optString("activeBgSource", defaults.activeBgSource).trim(),
            randomGalleryBgOnLaunch = obj.optBoolean("randomGalleryBgOnLaunch", defaults.randomGalleryBgOnLaunch),
            overlayBgImageEnabled = obj.optBoolean("overlayBgImageEnabled", defaults.overlayBgImageEnabled),
            overlayBgImageAlphaPermille = obj.optInt("overlayBgImageAlphaPermille", defaults.overlayBgImageAlphaPermille).coerceIn(100, 850),
            mascotStickerEnabled = obj.optBoolean("mascotStickerEnabled", defaults.mascotStickerEnabled),
            customStickerUsed = obj.optBoolean("customStickerUsed", defaults.customStickerUsed),
            monitorDisplayMode = obj.optInt("monitorDisplayMode", defaults.monitorDisplayMode).coerceIn(0, 2),
            statusBarIconMode = obj.optInt("statusBarIconMode", defaults.statusBarIconMode).coerceIn(0, 4),
            richNotificationCardEnabled = obj.optBoolean("richNotificationCardEnabled", defaults.richNotificationCardEnabled),
            dailyUsageLimitMb = safeDailyLimit.coerceAtLeast(0.0)
        )
    }

    fun parseCustomServiceLinks(raw: String): List<CustomServiceLink> {
        return runCatching {
            val arr = JSONArray(raw.ifBlank { "[]" })
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id", "").trim()
                    val title = o.optString("title", "").trim()
                    val url = o.optString("url", "").trim()
                    if (title.isNotEmpty() && url.isNotEmpty()) {
                        add(
                            CustomServiceLink(
                                id = id.ifBlank { "srv_${i}_$title".hashCode().toString() },
                                title = title,
                                url = url,
                                carrierName = o.optString("carrier", "ALL").ifBlank { "ALL" }
                            )
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    fun encodeCustomServiceLinks(list: List<CustomServiceLink>): String {
        val arr = JSONArray()
        for (item in list) {
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("title", item.title.trim())
                    put("url", item.url.trim())
                    put("carrier", item.carrierName)
                }
            )
        }
        return arr.toString()
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(name: String?, default: T): T {
        if (name.isNullOrBlank()) return default
        return try {
            enumValueOf<T>(name)
        } catch (_: IllegalArgumentException) {
            default
        }
    }
}
