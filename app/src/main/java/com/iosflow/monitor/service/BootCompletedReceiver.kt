package com.iosflow.monitor.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.iosflow.monitor.data.FlowStorage

internal fun shouldAutoStartOverlayForAction(
    action: String?,
    isOverlayDesired: Boolean,
    autoStartOnBoot: Boolean
): Boolean {
    return when (action) {
        Intent.ACTION_MY_PACKAGE_REPLACED -> isOverlayDesired
        Intent.ACTION_BOOT_COMPLETED -> isOverlayDesired || autoStartOnBoot
        else -> false
    }
}

class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        val appContext = context.applicationContext
        val storage = FlowStorage.getInstance(appContext)
        KeepAliveScheduler.ensureScheduled(appContext, storageOverride = storage)
        com.iosflow.monitor.widget.FlowAppWidgetProvider.updateAll(appContext)
        QuickMonitorTileService.requestSync(appContext)
        val settings = storage.settings.value
        val shouldStart = shouldAutoStartOverlayForAction(
            action = action,
            isOverlayDesired = storage.isOverlayDesired(),
            autoStartOnBoot = settings.autoStartOnBoot
        )
        if (!shouldStart) return
        if (!FloatWindowService.canRunMonitor(appContext, settings)) return
        if (storage.activeAccount == null) return
        runCatching { FloatWindowService.start(appContext) }
    }
}
