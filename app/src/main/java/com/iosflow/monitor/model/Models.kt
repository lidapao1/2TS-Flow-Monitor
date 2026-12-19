package com.iosflow.monitor.model

enum class Carrier(val displayName: String, val shortName: String) {
    UNICOM("中国联通", "联通"),
    TELECOM("中国电信", "电信"),
    MOBILE("中国移动", "移动")
}

enum class AuthMode(val label: String) {
    DIRECT_LOGIN("验证码/直连"),
    WEB_COOKIE("网页登录提取"),
    MANUAL_COOKIE("粘贴 Cookie"),
    PHONE_TOKEN("手机号 + Token")
}

data class CarrierAccount(
    val id: String,
    val name: String,
    val carrier: Carrier,
    val authMode: AuthMode,
    val phone: String = "",
    val cookie: String = "",
    val token: String = "",
    val appId: String = "",
    val extraJson: String = "",
    val lastRefreshTime: Long = 0L,
    val statusNote: String = ""
)

enum class BucketCategory(val label: String) {
    DOMESTIC("国内通用"),
    DIRECT("定向免流"),
    PUBLIC_FREE("公免流量"),
    PROVINCE("省内流量"),
    DAILY_RENT("日租/其他"),
    OUT_OF_PLAN("套餐外流量"),
    UNLIMITED("不限量")
}

data class SharedCardUsage(
    val label: String,
    val usedMb: Double
)

data class SubPackageItem(
    val title: String,
    val category: BucketCategory,
    val usedMb: Double,
    val remainMb: Double,
    val totalMb: Double,
    val isUnlimited: Boolean = false,
    val endDate: String = "",
    val isUnshared: Boolean = false,
    val sharedCards: List<SharedCardUsage> = emptyList(),
    val carryOverUsedMb: Double = -1.0,
    val carryOverRemainMb: Double = -1.0,
    val carryOverTotalMb: Double = -1.0,
    val originalCategory: BucketCategory? = null
)

data class FlowSnapshot(
    val accountId: String,
    val carrier: Carrier,
    val packageName: String,
    val queryTimeMillis: Long,
    val totalUsedMb: Double,
    val totalRemainMb: Double,
    val totalQuotaMb: Double,
    val domesticUsedMb: Double,
    val domesticRemainMb: Double,
    val directUsedMb: Double,
    val directRemainMb: Double,
    val publicFreeUsedMb: Double,
    val items: List<SubPackageItem>,
    val updatedCookie: String? = null,
    val updatedToken: String? = null,
    val rawSummary: String = "",
    val balanceText: String = "-",
    val voiceText: String = "-",
    val pointsText: String = "-",
    val networkMetaText: String = ""
)

data class FlowDiff(
    val baselineTimeMillis: Long,
    val previousTimeMillis: Long,
    val currentTimeMillis: Long,
    val jumpFromBaselineMb: Double,
    val jumpFromPreviousMb: Double,
    val directDeltaFromBaselineMb: Double,
    val publicFreeDeltaFromBaselineMb: Double,
    val freeDeltaFromPreviousMb: Double = 0.0
)

enum class AlertMode(val label: String) {
    SOUND("铃声"),
    VIBRATE("震动"),
    SOUND_AND_VIBRATE("铃声 + 震动")
}

enum class ThemePreference(val label: String) {
    SYSTEM("跟随系统"),
    LIGHT("浅色玻璃"),
    DARK("深色暗夜")
}

data class FlowHistoryEntry(
    val timestampMillis: Long,
    val totalUsedMb: Double,
    val domesticUsedMb: Double,
    val directUsedMb: Double,
    val publicFreeUsedMb: Double,
    val stepJumpMb: Double,
    val stepFreeMb: Double,
    val totalJumpMb: Double,
    val totalFreeMb: Double,
    val pollIndex: Int
)

data class DailyFlowStat(
    val dateKey: String,
    val domesticDeltaMb: Double,
    val freeDeltaMb: Double,
    val endDomesticUsedMb: Double,
    val endFreeUsedMb: Double,
    val sampleCount: Int
)

data class SpeedTestRecord(
    val timestampMillis: Long,
    val nodeName: String,
    val downloadMbps: Double,
    val uploadMbps: Double,
    val pingMs: Int,
    val usedMb: Double,
    val exitIp: String
)

data class AccountKeepAliveStats(
    val accountId: String,
    val sessionStartMillis: Long = 0L,
    val lastSuccessMillis: Long = 0L,
    val lastHeartbeatMillis: Long = 0L,
    val ssoRenewCount: Int = 0,
    val webViewHealCount: Int = 0,
    val bgHeartbeatCount: Int = 0,
    val consecutiveSuccessCount: Int = 0,
    val lastChannel: String = ""
)

data class MonitorSettings(
    val refreshIntervalSec: Int = 30,
    val touchThrough: Boolean = false,
    val compactOverlay: Boolean = false,
    val floatX: Int = 40,
    val floatY: Int = 220,
    val alertThresholdMb: Double = 0.0,
    val alertMode: AlertMode = AlertMode.SOUND_AND_VIBRATE,
    val rootAutoDisableData: Boolean = false,
    val hideFromRecents: Boolean = false,
    val themePreference: ThemePreference = ThemePreference.LIGHT,
    val disclaimerAccepted: Boolean = false,
    val accentPreset: Int = 0,
    val showOverlayNetSpeed: Boolean = true,
    val showOverlayPollCount: Boolean = true,
    val overlayEdgeSnap: Boolean = true,
    val overlayAlphaPermille: Int = 920,
    val autoStartOnBoot: Boolean = false,
    val billingCycleDay: Int = 1,
    val screenOffSlowPoll: Boolean = true,
    val doubleTapMiniCapsule: Boolean = true,
    val vpnDropAlertEnabled: Boolean = false,
    val lowQuotaAlertMb: Double = 0.0,
    val webhookUrl: String = "",
    val hideOverlayInApp: Boolean = true,
    // Overlay custom text & appearance (1TS / 1TS+ compatible DSL)
    val customOverlayTextEnabled: Boolean = false,
    val customCloseTemplate: String = "时:[time]\t#[number]\n剩:[TS]\t跳:[TD!]\t免:[FU]",
    val customOpenTemplate: String = "🔥[套餐:](#FFFF00C2)**[[name]](#FF87CEFA)**\n月用:[sum]\t月免:[[free]](#FFFF9EC6)\n通用:[TY]\t通余:[[TS]](#FF87CEFA)\n跳点:[TD!]\t本免:[[FU]](#FF30D158)\n环境:[[env]](#FF64D2FF)\t时:[time]",
    val customSuccinctTemplate: String = "跳:[TD!]",
    val showExpandedActionButtons: Boolean = true,
    val overlayTextColorHex: String = "#FFFFFFFF",
    val overlayTextSizeSp: Int = 12,
    val overlayLineSpacingPermille: Int = 1000,
    val overlayBgColorHex: String = "#EB101216",
    val overlayBorderEnabled: Boolean = true,
    val overlayCornerRadiusDp: Int = 14,
    val overlayPaddingCsv: String = "11,8,11,8",
    // Notification customization
    val customNotificationEnabled: Boolean = false,
    val notificationTitleTemplate: String = "[carrier] · 剩:[TS] · 跳:[TD] · 免:[FU]",
    val notificationBodyTemplate: String = "月用:[sum] 月免:[free] · 更新:[time] #[number]",
    val notificationHighPriority: Boolean = false,
    val notificationShowRefreshBtn: Boolean = true,
    val notificationShowResetBtn: Boolean = true,
    val notificationShowWindowBtn: Boolean = false,
    val notificationShowStopBtn: Boolean = true,
    // Alert popup & threshold auto-increment
    val alertThresholdStepMb: Double = 0.0,
    val alertPopupDialogEnabled: Boolean = true,
    val alertOnceOnly: Boolean = false,
    val alertSeparateNotifications: Boolean = false,
    val customAlertTitleTemplate: String = "流量跳点告警",
    val customAlertSubtitleTemplate: String = "[carrier] · 检测到通用流量跳点超限",
    // Advanced traffic rules, IP, power & UI
    val unlimitedCountAsFree: Boolean = false,
    val provinceCountAsFree: Boolean = false,
    val includePublicFreeInDelta: Boolean = true,
    val energySavingHideWhenScreenOff: Boolean = false,
    val networkStateAutoPause: Boolean = true,
    val dailyAutoResetBaseline: Boolean = false,
    val queryIpEnabled: Boolean = false,
    val ipQueryLimitOncePerNet: Boolean = true,
    val ipSourceIndex: Int = 0,
    val appFontScalePermille: Int = 1000,
    val exitConfirmEnabled: Boolean = true,
    // 1TS advanced notification / balance / points / auto-sign / TLS / caches / wallpaper / services
    val alertNotificationEnabled: Boolean = true,
    val queryBalanceEnabled: Boolean = true,
    val balanceQueryLimitEnabled: Boolean = true,
    val queryPointsEnabled: Boolean = true,
    val pointsQueryLimitEnabled: Boolean = true,
    val autoDailySignEnabled: Boolean = false,
    val ignoreSslCertEnabled: Boolean = false,
    val ignoreHostnameVerifierEnabled: Boolean = false,
    val cacheFlowSummaryEnabled: Boolean = true,
    val cachePackageRawEnabled: Boolean = false,
    val cacheRequestLogEnabled: Boolean = true,
    val cacheErrorLogEnabled: Boolean = true,
    val customAppBgEnabled: Boolean = false,
    val customAppBgAlphaPermille: Int = 360,
    val customAppBgNightAlphaPermille: Int = 280,
    val customAppBgBlurDp: Int = 8,
    val appCardAlphaPermille: Int = 1000,
    val appDensityScalePermille: Int = 1000,
    val customServiceLinksJson: String = "[]",
    val themePackId: String = "classic",
    val activeBgSource: String = "",
    val randomGalleryBgOnLaunch: Boolean = false,
    val overlayBgImageEnabled: Boolean = false,
    val overlayBgImageAlphaPermille: Int = 380,
    val mascotStickerEnabled: Boolean = false,
    val customStickerUsed: Boolean = false,
    val monitorDisplayMode: Int = DISPLAY_BOTH,
    val statusBarIconMode: Int = STATUS_ICON_SPEED,
    val richNotificationCardEnabled: Boolean = true,
    val dailyUsageLimitMb: Double = 0.0
) {
    val requiresOverlayPermission: Boolean
        get() = monitorDisplayMode != DISPLAY_STATUS_NOTIFICATION_ONLY

    val showsDesktopOverlay: Boolean
        get() = monitorDisplayMode != DISPLAY_STATUS_NOTIFICATION_ONLY

    companion object {
        const val DISPLAY_BOTH = 0
        const val DISPLAY_STATUS_NOTIFICATION_ONLY = 1
        const val DISPLAY_OVERLAY_ONLY = 2

        const val STATUS_ICON_SPEED = 0
        const val STATUS_ICON_JUMP = 1
        const val STATUS_ICON_REMAIN = 2
        const val STATUS_ICON_FREE = 3
        const val STATUS_ICON_WATERDROP = 4
    }
}

data class CachedLogEntry(
    val timestampMillis: Long,
    val carrierName: String,
    val accountLabel: String,
    val summary: String,
    val detail: String = "",
    val isError: Boolean = false
)

data class CustomServiceLink(
    val id: String,
    val title: String,
    val url: String,
    val carrierName: String = "ALL"
)

sealed class QueryResult {
    data class Success(val snapshot: FlowSnapshot) : QueryResult()
    data class Error(
        val message: String,
        val authExpired: Boolean = false,
        val rawDiagnostic: String = "",
        val updatedCookie: String? = null,
        val updatedToken: String? = null
    ) : QueryResult()
}

interface CarrierRepository {
    suspend fun queryFlow(account: CarrierAccount): QueryResult
}
