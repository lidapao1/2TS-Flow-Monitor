package com.iosflow.monitor

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import com.iosflow.monitor.data.FlowStorage
import com.iosflow.monitor.service.FloatWindowService

/**
 * Lightweight invisible shortcut trampoline Activity for launcher long-press / pinned shortcuts.
 * Mirrors 1TS's TrafficToggleShortcut & TrafficWindowToggleShortcut plus ResetBaseline.
 */
class ShortcutActionActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val storage = FlowStorage.getInstance(applicationContext)
        when (intent?.action) {
            ACTION_TOGGLE_MONITOR -> {
                val canRun = FloatWindowService.canRunMonitor(applicationContext, storage.settings.value)
                if (storage.isOverlayRunning.value) {
                    FloatWindowService.stop(applicationContext)
                    Toast.makeText(applicationContext, "已关闭 2TS 流量监控", Toast.LENGTH_SHORT).show()
                } else if (!canRun || storage.activeAccount == null) {
                    Toast.makeText(
                        applicationContext,
                        if (!canRun) "请先授予悬浮窗权限或切换为仅状态栏模式" else "请先添加运营商账号",
                        Toast.LENGTH_SHORT
                    ).show()
                    packageManager.getLaunchIntentForPackage(packageName)?.apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }?.let(::startActivity)
                } else {
                    FloatWindowService.start(applicationContext)
                    Toast.makeText(applicationContext, "已开启 2TS 流量监控", Toast.LENGTH_SHORT).show()
                }
            }

            ACTION_TOGGLE_WINDOW -> {
                if (storage.isOverlayRunning.value) {
                    FloatWindowService.sendAction(applicationContext, FloatWindowService.ACTION_TOGGLE_WINDOW_VISIBILITY)
                } else if (Settings.canDrawOverlays(applicationContext) && storage.activeAccount != null) {
                    FloatWindowService.start(applicationContext)
                } else {
                    packageManager.getLaunchIntentForPackage(packageName)?.apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }?.let(::startActivity)
                }
            }

            ACTION_RESET_BASELINE -> {
                if (storage.isOverlayRunning.value) {
                    FloatWindowService.sendAction(applicationContext, FloatWindowService.ACTION_RESET_BASELINE)
                } else {
                    storage.resetBaselineToCurrent()
                }
                Toast.makeText(applicationContext, "已重置 2TS 跳点基准", Toast.LENGTH_SHORT).show()
            }
        }
        finish()
    }

    companion object {
        const val ACTION_TOGGLE_MONITOR = "com.iosflow.monitor.shortcut.TOGGLE_MONITOR"
        const val ACTION_TOGGLE_WINDOW = "com.iosflow.monitor.shortcut.TOGGLE_WINDOW"
        const val ACTION_RESET_BASELINE = "com.iosflow.monitor.shortcut.RESET_BASELINE"
    }
}
