package com.iosflow.monitor.ui.screens

import android.app.AlarmManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AccessAlarm
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CardGiftcard
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Timeline
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.iosflow.monitor.service.KeepAliveScheduler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.iosflow.monitor.model.MonitorSettings
import com.iosflow.monitor.network.RedactedLogFormatter
import com.iosflow.monitor.network.WebhookNotifier
import com.iosflow.monitor.ui.components.IosGroupedSection
import com.iosflow.monitor.ui.components.IosRow
import com.iosflow.monitor.ui.components.IosRowDivider
import com.iosflow.monitor.ui.components.IosSwitch
import com.iosflow.monitor.ui.theme.LocalLiquidColors
import com.iosflow.monitor.ui.theme.ThemePackCatalog
import com.iosflow.monitor.ui.theme.rememberAdaptiveNavInset
import com.iosflow.monitor.ui.theme.rememberAdaptiveTopInset

private val SettingsAppleBlue = Color(0xFF007AFF)
private val SettingsAppleGreen = Color(0xFF34C759)
private val SettingsAppleIndigo = Color(0xFF5856D6)
private val SettingsAppleOrange = Color(0xFFFF9500)
private val SettingsAppleRed = Color(0xFFFF3B30)
private val SettingsAppleGray = Color(0xFF8E8E93)

@Composable
fun SettingsScreen(
    settings: MonitorSettings,
    isBatteryOptimizationIgnored: Boolean,
    onUpdateSettings: ((MonitorSettings) -> MonitorSettings) -> Unit,
    onRequestBatteryOptimization: () -> Unit,
    onOpenSpeedTest: () -> Unit,
    onOpenHostProbe: () -> Unit = {},
    onOpenFlowHistory: () -> Unit = {},
    onOpenFreeFlowClaim: () -> Unit = {},
    onCopyKeepAliveReport: () -> String = { "" },
    onTestWebhook: (String) -> Unit = {},
    onShowToast: (String) -> Unit = {},
    onOpenAppearanceSettings: () -> Unit = {},
    onOpenOverlayStudio: () -> Unit = {},
    onOpenAlertSettings: () -> Unit = {},
    onOpenAdvancedSettings: () -> Unit = {},
    onOpenCacheViewer: () -> Unit = {},
    onOpenBackupSheet: () -> Unit = {},
    onOpenServicePortal: () -> Unit = {},
    onExitUiOnly: () -> Unit = {},
    onExitAppCompletely: () -> Unit = {},
    onShowDisclaimer: () -> Unit
) {
    val colors = LocalLiquidColors.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val topInset = rememberAdaptiveTopInset()
    val navBottom = rememberAdaptiveNavInset()
    val clipboardManager = LocalClipboardManager.current
    var showWebhookEditor by remember { mutableStateOf(false) }
    val activePack = remember(settings.themePackId) { ThemePackCatalog.findById(settings.themePackId) }

    fun checkExactAlarmAllowed(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true
            }.getOrDefault(true)
        } else {
            true
        }
    }

    var isExactAlarmAllowed by remember { mutableStateOf(checkExactAlarmAllowed()) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val allowed = checkExactAlarmAllowed()
                isExactAlarmAllowed = allowed
                if (allowed) {
                    KeepAliveScheduler.ensureScheduled(context)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = topInset),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = navBottom + 118.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Text(
                text = "设置",
                color = colors.textPrimary,
                fontSize = 34.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.8).sp,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
            )
        }

        // Card 1: 主题皮肤与高度自定义
        item {
            IosGroupedSection(
                title = "主题皮肤与高度自定义",
                footer = "主题壁纸、悬浮窗 DSL 模板、跳点弹窗与 1TS 高级参数均已整理为独立分页。"
            ) {
                IosRow(
                    icon = Icons.Rounded.Palette,
                    iconTint = activePack.accentColor,
                    title = "主题皮肤与图库",
                    subtitle = "奶龙 / 奶娃 / 二次元主题 · 自己放图片进背景与悬浮窗",
                    trailingText = "${activePack.emoji} ${activePack.name}",
                    showChevron = true,
                    onClick = onOpenAppearanceSettings
                )
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.AutoAwesome,
                    iconTint = SettingsAppleIndigo,
                    title = "悬浮窗文案与样式工坊",
                    subtitle = "1TS/1TS+ 全量变量模板、配色字号圆角与透明无底",
                    trailingText = if (settings.customOverlayTextEnabled) "已启用" else "去定制",
                    showChevron = true,
                    onClick = onOpenOverlayStudio
                )
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.NotificationsActive,
                    iconTint = SettingsAppleOrange,
                    title = "弹窗告警与常驻通知栏",
                    subtitle = "跳点阈值与自动递增、弹窗提示文案、通知按钮与 Root 断网",
                    trailingText = if (settings.alertThresholdMb > 0.0) {
                        "${formatMonitorDecimalSetting(settings.alertThresholdMb)}M"
                    } else {
                        "未设"
                    },
                    showChevron = true,
                    onClick = onOpenAlertSettings
                )
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.Tune,
                    iconTint = SettingsAppleBlue,
                    title = "1TS 高级设置",
                    subtitle = "不限量计免、IP138 多源查询、余额积分限频、每日签到与 TLS 兼容",
                    trailingText = "3项分页",
                    showChevron = true,
                    onClick = onOpenAdvancedSettings
                )
            }
        }

        // Card 2: 免流与诊断工具
        item {
            IosGroupedSection(title = "免流与诊断工具") {
                IosRow(
                    icon = Icons.Rounded.Language,
                    iconTint = SettingsAppleBlue,
                    title = "运营商营业厅百宝箱 (免重登)",
                    subtitle = "内置联通隐藏业务 / 上网记录 / 话费账单与自定义快捷网址",
                    showChevron = true,
                    onClick = onOpenServicePortal
                )
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.Speed,
                    iconTint = SettingsAppleIndigo,
                    title = "内置测速工具",
                    subtitle = "多线程直连测速，实时检测下行 / 上行 / 延迟与免流环境",
                    showChevron = true,
                    onClick = onOpenSpeedTest
                )
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.Dns,
                    iconTint = SettingsAppleGreen,
                    title = "免流 Host 探测",
                    subtitle = "批量探测三网免流域名 DNS、TLS 预热延迟与响应头",
                    showChevron = true,
                    onClick = onOpenHostProbe
                )
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.CardGiftcard,
                    iconTint = SettingsAppleOrange,
                    title = "免流福利领取中心",
                    subtitle = "聚合移动咪咕 / 云盘最高 220G 定向包及三网签到入口",
                    showChevron = true,
                    onClick = onOpenFreeFlowClaim
                )
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.Timeline,
                    iconTint = SettingsAppleIndigo,
                    title = "跳点历史记录",
                    subtitle = "查看每次查询的跳点 / 免流增量时间轴与累计统计",
                    showChevron = true,
                    onClick = onOpenFlowHistory
                )
            }
        }

        // Card 3: 保活、推送与数据管理
        item {
            val webhookConfigured = settings.webhookUrl.isNotBlank()
            val detectedChannel = remember(settings.webhookUrl) {
                WebhookNotifier.detectProviderLabel(settings.webhookUrl)
            }
            IosGroupedSection(
                title = "保活、推送与数据管理",
                footer = "开启后台无限制运行可防休眠断询；备份口令支持剪贴板或本地 .json 无损恢复。"
            ) {
                IosRow(
                    icon = Icons.Rounded.BatteryChargingFull,
                    iconTint = if (isBatteryOptimizationIgnored) SettingsAppleGreen else SettingsAppleOrange,
                    title = "后台无限制运行",
                    subtitle = if (isBatteryOptimizationIgnored) "已加入系统电池优化白名单" else "建议忽略电池优化以保持实时监测",
                    trailingText = if (isBatteryOptimizationIgnored) "已开启" else "去设置",
                    showChevron = !isBatteryOptimizationIgnored,
                    onClick = onRequestBatteryOptimization
                )
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.AccessAlarm,
                    iconTint = if (isExactAlarmAllowed) SettingsAppleGreen else SettingsAppleOrange,
                    title = "Doze 精准定时保活",
                    subtitle = if (isExactAlarmAllowed) {
                        "已授权 4 分钟 Doze 精准唤醒，防 30 分钟断线"
                    } else {
                        "建议开启闹钟与提醒权限，防止息屏省电延迟超 30 分钟断线"
                    },
                    trailingText = if (isExactAlarmAllowed) "已开启" else "去开启",
                    showChevron = !isExactAlarmAllowed,
                    onClick = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            runCatching {
                                context.startActivity(
                                    Intent(
                                        Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                        Uri.parse("package:${context.packageName}")
                                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }.onFailure {
                                onShowToast("当前系统无需或不支持单独跳转闹钟权限")
                            }
                        } else {
                            onShowToast("当前安卓版本默认已支持精准定时保活")
                        }
                    }
                )
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.VisibilityOff,
                    iconTint = SettingsAppleIndigo,
                    title = "在最近任务中隐藏",
                    subtitle = "防止误划清理后台监测服务",
                    trailingContent = {
                        IosSwitch(
                            checked = settings.hideFromRecents,
                            onCheckedChange = { checked ->
                                onUpdateSettings { it.copy(hideFromRecents = checked) }
                            }
                        )
                    }
                )
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.NotificationsActive,
                    iconTint = if (webhookConfigured) SettingsAppleGreen else SettingsAppleBlue,
                    title = "Webhook 远程推送",
                    subtitle = if (webhookConfigured) {
                        RedactedLogFormatter.redact(settings.webhookUrl)
                    } else {
                        "Bark / 飞书 / 钉钉 / 企微 / Telegram / Gotify"
                    },
                    trailingText = if (webhookConfigured) detectedChannel else "去配置",
                    showChevron = true,
                    onClick = { showWebhookEditor = true }
                )
                if (webhookConfigured) {
                    IosRowDivider()
                    IosRow(
                        icon = Icons.AutoMirrored.Rounded.Send,
                        iconTint = SettingsAppleIndigo,
                        title = "发送测试推送",
                        subtitle = "向当前通道发送一条测试通知以验证连通性",
                        showChevron = true,
                        onClick = { onTestWebhook(settings.webhookUrl) }
                    )
                }
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.Security,
                    iconTint = SettingsAppleGreen,
                    title = "复制保活巡检报告",
                    subtitle = "生成脱敏的三网会话时长、续期次数与凭证体检报告",
                    showChevron = true,
                    onClick = {
                        val report = onCopyKeepAliveReport()
                        if (report.isNotBlank()) {
                            clipboardManager.setText(AnnotatedString(report))
                            onShowToast("已复制脱敏保活巡检报告")
                        }
                    }
                )
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.BugReport,
                    iconTint = SettingsAppleOrange,
                    title = "缓存与接口诊断日志",
                    subtitle = "查看原始诊断输出、请求流水与接口报错记录",
                    showChevron = true,
                    onClick = onOpenCacheViewer
                )
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.FolderOpen,
                    iconTint = SettingsAppleBlue,
                    title = "数据备份与恢复",
                    subtitle = "导出或还原加密备份口令、脱敏配置分享与 .json 文件",
                    showChevron = true,
                    onClick = onOpenBackupSheet
                )
            }
        }

        // Card 4: 关于与退出
        item {
            IosGroupedSection(
                title = "关于与退出",
                footer = "纯净本地版：已彻底移除所有广告 SDK 与远程控制逻辑，账号凭证与自定义图片仅保存在本机私有目录。"
            ) {
                IosRow(
                    icon = Icons.Rounded.Info,
                    iconTint = SettingsAppleBlue,
                    title = "关于 2TS",
                    subtitle = "三网免流与跳点实时监测 · 点击查看免责与隐私声明",
                    trailingText = "v${com.iosflow.monitor.BuildConfig.VERSION_NAME}",
                    showChevron = true,
                    onClick = onShowDisclaimer
                )
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.VisibilityOff,
                    iconTint = SettingsAppleGray,
                    title = "退出界面 (保留后台悬浮窗)",
                    subtitle = "关闭主页面但保持桌面悬浮窗与后台保活持续运行",
                    showChevron = true,
                    onClick = onExitUiOnly
                )
                IosRowDivider()
                IosRow(
                    icon = Icons.Rounded.PowerSettingsNew,
                    iconTint = SettingsAppleRed,
                    title = "彻底退出应用",
                    subtitle = "停止悬浮窗服务并结束全部监控任务",
                    showChevron = true,
                    onClick = onExitAppCompletely
                )
            }
        }
    }

    if (showWebhookEditor) {
        WebhookConfigDialog(
            initialUrl = settings.webhookUrl,
            onPasteFromClipboard = { clipboardManager.getText()?.text?.trim().orEmpty() },
            onSave = { nextUrl ->
                onUpdateSettings { it.copy(webhookUrl = nextUrl.trim()) }
                showWebhookEditor = false
                if (nextUrl.trim().isBlank()) {
                    onShowToast("已清除远程推送通道")
                } else {
                    val label = WebhookNotifier.detectProviderLabel(nextUrl.trim())
                    onShowToast("已保存远程推送通道 ($label)")
                }
            },
            onDismiss = { showWebhookEditor = false }
        )
    }
}

@Composable
private fun WebhookConfigDialog(
    initialUrl: String,
    onPasteFromClipboard: () -> String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = LocalLiquidColors.current
    val shape = RoundedCornerShape(16.dp)
    val borderColor = if (colors.isDark) Color(0x22FFFFFF) else Color(0x0F000000)
    var draft by remember(initialUrl) { mutableStateOf(initialUrl) }
    val previewSpec = remember(draft) {
        if (draft.isBlank()) null else WebhookNotifier.buildWebhookRequestSpec(draft, "预览", "测试")
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        val modalBg = colors.glassSurfaceStrong.copy(
            alpha = colors.glassSurfaceStrong.alpha.coerceAtLeast(0.92f)
        )
        Column(
            modifier = Modifier
                .width(326.dp)
                .clip(shape)
                .background(modalBg, shape)
                .border(0.5.dp, borderColor, shape)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "配置远程推送 Webhook",
                    color = colors.textPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "支持 Bark、飞书、钉钉、企微、Telegram、Discord、Gotify (?token=...)、ntfy.sh/<topic>、PushPlus、Server酱 或 {title}/{body} GET URL。",
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.pillTrack)
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    if (draft.isEmpty()) {
                        Text(
                            text = "https://api.day.app/YourKey",
                            color = colors.textTertiary,
                            fontSize = 13.sp,
                            maxLines = 2
                        )
                    }
                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        modifier = Modifier.fillMaxWidth(),
                        textStyle = TextStyle(
                            color = colors.textPrimary,
                            fontSize = 13.sp,
                            fontFamily = FontFamily.Monospace
                        ),
                        cursorBrush = SolidColor(colors.accentBlue)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = when {
                            draft.isBlank() -> "状态：未配置（留空保存即关闭推送）"
                            previewSpec != null -> "识别通道：${previewSpec.providerLabel}"
                            else -> "⚠️ 格式无效，需以 http:// 或 https:// 开头"
                        },
                        color = when {
                            draft.isBlank() -> colors.textTertiary
                            previewSpec != null -> SettingsAppleGreen
                            else -> colors.accentOrange
                        },
                        fontSize = 11.sp,
                        modifier = Modifier.weight(1f)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "粘贴",
                            color = colors.accentBlue,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable {
                                    val clip = onPasteFromClipboard()
                                    if (clip.isNotBlank()) draft = clip
                                }
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                        if (draft.isNotEmpty()) {
                            Text(
                                text = "清空",
                                color = colors.accentRed,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { draft = "" }
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }
            HorizontalDivider(thickness = 0.5.dp, color = colors.dividerColor)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center
                ) {
                    Text("取消", color = colors.textSecondary, fontSize = 16.sp)
                }
                VerticalDivider(
                    modifier = Modifier.fillMaxHeight(),
                    thickness = 0.5.dp,
                    color = colors.dividerColor
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable(enabled = draft.isBlank() || previewSpec != null) {
                            onSave(draft)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "保存",
                        color = if (draft.isBlank() || previewSpec != null) colors.accentBlue else colors.textTertiary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}
