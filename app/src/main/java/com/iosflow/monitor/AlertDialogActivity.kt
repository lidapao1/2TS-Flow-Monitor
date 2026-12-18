package com.iosflow.monitor

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.iosflow.monitor.data.FlowCalculator
import com.iosflow.monitor.data.FlowStorage
import com.iosflow.monitor.model.AlertMode
import com.iosflow.monitor.model.ThemePreference
import com.iosflow.monitor.network.RedactedLogFormatter
import com.iosflow.monitor.service.FloatWindowService

class AlertDialogActivity : ComponentActivity() {

    private data class AlertPayload(
        val jumpMb: Double,
        val thresholdMb: Double,
        val alertMode: AlertMode,
        val rootDisabled: Boolean,
        val carrierName: String,
        val customTitle: String = "",
        val customSubtitle: String = ""
    )

    private var payloadState by mutableStateOf(
        AlertPayload(
            jumpMb = 0.0,
            thresholdMb = 0.0,
            alertMode = AlertMode.SOUND_AND_VIBRATE,
            rootDisabled = false,
            carrierName = "移动流量"
        )
    )

    private var isSilencedState by mutableStateOf(false)
    private var ringtone: Ringtone? = null
    private var vibrator: Vibrator? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val autoSilenceRunnable = Runnable {
        stopAlertEffects()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun cancelAllAlertNotifications() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.cancel(FloatWindowService.ALERT_NOTIFICATION_ID)
        for (id in 2200..2249) {
            nm.cancel(id)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureAlertWindow()
        applyIntent(intent)

        setContent {
            AlertGlassOverlay(
                payload = payloadState,
                isSilenced = isSilencedState,
                onSilence = { stopAlertEffects() },
                onIgnoreOnce = {
                    stopAlertEffects()
                    cancelAllAlertNotifications()
                    finish()
                },
                onStopAndReset = {
                    stopAlertEffects()
                    cancelAllAlertNotifications()
                    val storage = FlowStorage.getInstance(this)
                    if (storage.isOverlayRunning.value) {
                        FloatWindowService.sendAction(this, FloatWindowService.ACTION_RESET_BASELINE)
                    } else {
                        storage.resetBaselineToCurrent()
                    }
                    finish()
                }
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        stopAlertEffects()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyIntent(intent)
    }

    override fun onDestroy() {
        stopAlertEffects()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun configureAlertWindow() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun applyIntent(intent: Intent?) {
        val jumpMb = intent?.getDoubleExtra(EXTRA_JUMP_MB, 0.0) ?: 0.0
        val thresholdMb = intent?.getDoubleExtra(EXTRA_THRESHOLD_MB, 0.0) ?: 0.0
        val modeName = intent?.getStringExtra(EXTRA_ALERT_MODE)
        val alertMode = modeName?.let {
            try {
                AlertMode.valueOf(it)
            } catch (_: IllegalArgumentException) {
                AlertMode.SOUND_AND_VIBRATE
            }
        } ?: AlertMode.SOUND_AND_VIBRATE
        val rootDisabled = intent?.getBooleanExtra(EXTRA_ROOT_DISABLED, false) ?: false
        val rawCarrierName = intent?.getStringExtra(EXTRA_CARRIER_NAME)?.takeIf { it.isNotBlank() } ?: "移动流量"
        val carrierName = RedactedLogFormatter.redact(rawCarrierName)
        val customTitle = intent?.getStringExtra(EXTRA_CUSTOM_TITLE)?.trim().orEmpty()
        val customSubtitle = intent?.getStringExtra(EXTRA_CUSTOM_SUBTITLE)?.trim().orEmpty()

        payloadState = AlertPayload(
            jumpMb = jumpMb,
            thresholdMb = thresholdMb,
            alertMode = alertMode,
            rootDisabled = rootDisabled,
            carrierName = carrierName,
            customTitle = customTitle,
            customSubtitle = customSubtitle
        )
        isSilencedState = false
        startAlertEffects(alertMode)
    }

    private fun startAlertEffects(mode: AlertMode) {
        mainHandler.removeCallbacks(autoSilenceRunnable)
        if (mode == AlertMode.SOUND || mode == AlertMode.SOUND_AND_VIBRATE) {
            startRingtone()
        }
        if (mode == AlertMode.VIBRATE || mode == AlertMode.SOUND_AND_VIBRATE) {
            startVibration()
        }
        mainHandler.postDelayed(autoSilenceRunnable, AUTO_SILENCE_TIMEOUT_MS)
    }

    private fun startRingtone() {
        try {
            val alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                ?: return

            val rt = RingtoneManager.getRingtone(applicationContext, alarmUri) ?: return
            rt.audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                rt.isLooping = true
            }
            rt.play()
            ringtone = rt
        } catch (_: Throwable) {
        }
    }

    @Suppress("DEPRECATION")
    private fun startVibration() {
        try {
            val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val manager = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                manager?.defaultVibrator
            } else {
                getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return

            if (!vib.hasVibrator()) return
            val pattern = longArrayOf(0L, 420L, 220L, 420L, 650L)
            vib.vibrate(VibrationEffect.createWaveform(pattern, 0))
            vibrator = vib
        } catch (_: Throwable) {
        }
    }

    private fun stopAlertEffects() {
        mainHandler.removeCallbacks(autoSilenceRunnable)
        isSilencedState = true
        try {
            ringtone?.let {
                if (it.isPlaying) {
                    it.stop()
                }
            }
        } catch (_: Throwable) {
        } finally {
            ringtone = null
        }

        try {
            vibrator?.cancel()
        } catch (_: Throwable) {
        } finally {
            vibrator = null
        }
    }

    @Composable
    private fun AlertGlassOverlay(
        payload: AlertPayload,
        isSilenced: Boolean,
        onSilence: () -> Unit,
        onIgnoreOnce: () -> Unit,
        onStopAndReset: () -> Unit
    ) {
        val storage = remember { FlowStorage.getInstance(this@AlertDialogActivity) }
        val currentSettings by storage.settings.collectAsState()
        val isDark = when (currentSettings.themePreference) {
            ThemePreference.DARK -> true
            ThemePreference.LIGHT -> false
            ThemePreference.SYSTEM -> isSystemInDarkTheme()
        }
        val pulseTransition = rememberInfiniteTransition(label = "alert_pulse")
        val pulseScale by pulseTransition.animateFloat(
            initialValue = 1.0f,
            targetValue = 1.08f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 750, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "pulse_scale"
        )

        val alertShape = RoundedCornerShape(16.dp)
        val surfaceColor = if (isDark) Color(0xF51E1E22) else Color(0xF7FFFFFF)
        val borderColor = if (isDark) Color(0x24FFFFFF) else Color(0x14000000)
        val hairlineColor = if (isDark) Color(0x33FFFFFF) else Color(0x26000000)
        val primaryTextColor = if (isDark) Color.White else Color(0xFF000000)
        val secondaryTextColor = if (isDark) Color(0xFFAEAEB2) else Color(0xFF636366)
        val statBgColor = if (isDark) Color(0x14FFFFFF) else Color(0x0D000000)
        val blueActionColor = if (isDark) Color(0xFF0A84FF) else Color(0xFF007AFF)
        val redActionColor = if (isDark) Color(0xFFFF453A) else Color(0xFFFF3B30)
        val greenColor = if (isDark) Color(0xFF30D158) else Color(0xFF34C759)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0x5C000000))
                .systemBarsPadding()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                ),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .width(286.dp)
                    .shadow(
                        elevation = 24.dp,
                        shape = alertShape,
                        ambientColor = Color.Black.copy(alpha = 0.35f),
                        spotColor = Color.Black.copy(alpha = 0.35f)
                    )
                    .clip(alertShape)
                    .background(surfaceColor, alertShape)
                    .border(0.5.dp, borderColor, alertShape),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // Centered 36.dp #FF3B30 badge
                    Box(
                        modifier = Modifier
                            .scale(if (isSilenced) 1f else pulseScale)
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFFF3B30)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    // Centered 17.sp Bold title
                    Text(
                        text = payload.customTitle.ifBlank { "流量跳点告警" },
                        color = primaryTextColor,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center
                    )

                    Spacer(modifier = Modifier.height(4.dp))

                    val subtitleBase = payload.customSubtitle.ifBlank { "检测到通用流量跳点超限" }
                    Text(
                        text = if (isSilenced) {
                            "${payload.carrierName} · 提醒已静音"
                        } else if (payload.customSubtitle.isNotBlank()) {
                            subtitleBase
                        } else {
                            "${payload.carrierName} · $subtitleBase"
                        },
                        color = secondaryTextColor,
                        fontSize = 12.5.sp,
                        textAlign = TextAlign.Center,
                        lineHeight = 17.sp
                    )

                    Spacer(modifier = Modifier.height(14.dp))

                    // Clean stat block
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(statBgColor)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        StatRow(
                            label = "当前跳值",
                            value = FlowCalculator.formatSignedMb(payload.jumpMb),
                            labelColor = secondaryTextColor,
                            valueColor = redActionColor,
                            emphasize = true
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(0.5.dp)
                                .background(hairlineColor)
                        )
                        StatRow(
                            label = "预警阈值",
                            value = FlowCalculator.formatMb(payload.thresholdMb),
                            labelColor = secondaryTextColor,
                            valueColor = primaryTextColor,
                            emphasize = false
                        )
                        StatRow(
                            label = "提醒方式",
                            value = payload.alertMode.label,
                            labelColor = secondaryTextColor,
                            valueColor = secondaryTextColor,
                            emphasize = false
                        )
                    }

                    if (payload.rootDisabled) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(greenColor.copy(alpha = 0.14f))
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Shield,
                                contentDescription = null,
                                tint = greenColor,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = "已通过 Root 自动关闭移动数据",
                                color = greenColor,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }

                    if (!isSilenced) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(statBgColor)
                                .clickable(onClick = onSilence)
                                .padding(horizontal = 12.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.NotificationsOff,
                                contentDescription = "静音",
                                tint = secondaryTextColor,
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "先静音",
                                color = secondaryTextColor,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }

                // 0.5.dp full-width horizontal divider
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(0.5.dp)
                        .background(hairlineColor)
                )

                // 46.dp-tall 50/50 split bottom action buttons separated by 0.5.dp vertical hairline
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clickable(onClick = onIgnoreOnce),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "忽略本次",
                            color = blueActionColor,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }

                    Box(
                        modifier = Modifier
                            .width(0.5.dp)
                            .fillMaxHeight()
                            .background(hairlineColor)
                    )

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clickable(onClick = onStopAndReset),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "停止并重置",
                            color = redActionColor,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun StatRow(
        label: String,
        value: String,
        labelColor: Color,
        valueColor: Color,
        emphasize: Boolean
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                color = labelColor,
                fontSize = 12.5.sp
            )
            Text(
                text = value,
                color = valueColor,
                fontSize = if (emphasize) 16.sp else 13.sp,
                fontWeight = if (emphasize) FontWeight.Bold else FontWeight.SemiBold,
                style = TextStyle(fontFeatureSettings = "tnum")
            )
        }
    }

    companion object {
        private const val AUTO_SILENCE_TIMEOUT_MS = 45_000L
        const val EXTRA_JUMP_MB = "extra_jump_mb"
        const val EXTRA_THRESHOLD_MB = "extra_threshold_mb"
        const val EXTRA_ALERT_MODE = "extra_alert_mode"
        const val EXTRA_ROOT_DISABLED = "extra_root_disabled"
        const val EXTRA_CARRIER_NAME = "extra_carrier_name"
        const val EXTRA_CUSTOM_TITLE = "extra_custom_title"
        const val EXTRA_CUSTOM_SUBTITLE = "extra_custom_subtitle"

        fun createIntent(
            context: Context,
            jumpMb: Double,
            thresholdMb: Double,
            alertMode: AlertMode,
            rootDisabled: Boolean,
            carrierName: String,
            customTitle: String = "",
            customSubtitle: String = ""
        ): Intent {
            return Intent(context, AlertDialogActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(EXTRA_JUMP_MB, jumpMb)
                putExtra(EXTRA_THRESHOLD_MB, thresholdMb)
                putExtra(EXTRA_ALERT_MODE, alertMode.name)
                putExtra(EXTRA_ROOT_DISABLED, rootDisabled)
                putExtra(EXTRA_CARRIER_NAME, carrierName)
                putExtra(EXTRA_CUSTOM_TITLE, customTitle)
                putExtra(EXTRA_CUSTOM_SUBTITLE, customSubtitle)
            }
        }
    }
}
