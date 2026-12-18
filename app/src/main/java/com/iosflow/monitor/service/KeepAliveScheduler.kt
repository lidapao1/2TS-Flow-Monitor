package com.iosflow.monitor.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.iosflow.monitor.data.FlowStorage
import com.iosflow.monitor.network.RedactedLogFormatter
import com.iosflow.monitor.model.Carrier
import com.iosflow.monitor.model.QueryResult
import com.iosflow.monitor.network.KeepAliveCookieInspector
import com.iosflow.monitor.network.MobileClient
import com.iosflow.monitor.network.MultiCarrierRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Coordinates 24/7 Doze-resilient China Mobile cookie heartbeats and automatic
 * overlay service resurrection after OEM background process stops (e.g. ColorOS o-stop).
 */
object KeepAliveScheduler {

    const val JOB_ID = 202601
    private const val ALARM_REQ_CODE = 202602
    private const val ACTION_HEARTBEAT = "com.iosflow.monitor.action.KEEP_ALIVE_HEARTBEAT"
    private const val ALARM_INTERVAL_MS = 4 * 60_000L
    private const val MOBILE_MIN_PING_GAP_MS = 3 * 60_000L

    private val lastHeartbeatByAccount = ConcurrentHashMap<String, Long>()

    fun ensureScheduled(context: Context) {
        val appCtx = context.applicationContext
        runCatching {
            val js = appCtx.getSystemService(JobScheduler::class.java)
            if (js != null && js.getPendingJob(JOB_ID) == null) {
                val jobInfo = JobInfo.Builder(
                    JOB_ID,
                    ComponentName(appCtx, KeepAliveJobService::class.java)
                )
                    .setPeriodic(15 * 60_000L)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)
                    .build()
                js.schedule(jobInfo)
            }
        }
        scheduleNextAlarm(appCtx, ALARM_INTERVAL_MS)
    }

    fun scheduleNextAlarm(context: Context, delayMs: Long = ALARM_INTERVAL_MS) {
        val appCtx = context.applicationContext
        runCatching {
            val am = appCtx.getSystemService(AlarmManager::class.java) ?: return
            val pi = buildAlarmPendingIntent(appCtx)
            val triggerAt = SystemClock.elapsedRealtime() + delayMs.coerceAtLeast(1_500L)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S && am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            }
        }
    }

    private fun buildAlarmPendingIntent(appCtx: Context): PendingIntent {
        val intent = Intent(appCtx, KeepAliveAlarmReceiver::class.java).apply {
            action = ACTION_HEARTBEAT
        }
        return PendingIntent.getBroadcast(
            appCtx,
            ALARM_REQ_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    suspend fun runKeepAliveTick(context: Context, source: String) {
        val appCtx = context.applicationContext
        val storage = FlowStorage.getInstance(appCtx)

        // Auto-resurrect overlay if user desired it running and OS cleared the process
        if (storage.isOverlayDesired() &&
            !storage.isOverlayRunning.value &&
            Settings.canDrawOverlays(appCtx) &&
            storage.activeAccount != null
        ) {
            runCatching { FloatWindowService.start(appCtx) }
        }

        val mobileAccounts = storage.accounts.value.filter {
            KeepAliveCookieInspector.hasMobileKeepAliveMaterial(it)
        }
        if (mobileAccounts.isEmpty()) return

        val now = System.currentTimeMillis()
        val activeId = storage.activeAccountId.value
        val overlayActive = storage.isOverlayRunning.value

        for (acc in mobileAccounts) {
            val latestTs = maxOf(acc.lastRefreshTime, lastHeartbeatByAccount[acc.id] ?: 0L)
            if (acc.id == activeId) {
                if (overlayActive && (now - latestTs) < MOBILE_MIN_PING_GAP_MS) {
                    Log.i("2TSCellularReauth", "tick[$source] active skipped gap=${(now - latestTs) / 1000}s")
                    continue
                }
                when (val res = MultiCarrierRepository.queryFlow(acc)) {
                    is QueryResult.Success -> {
                        val isRenew = FlowStorage.shouldCountSnapshotAsSsoRenewal(
                            res.snapshot.rawSummary,
                            res.snapshot.updatedCookie
                        )
                        storage.recordSnapshot(res.snapshot)
                        storage.setAccountQueryError(acc.id, null)
                        storage.recordBackgroundHeartbeat(acc.id, ssoRenewed = isRenew)
                        lastHeartbeatByAccount[acc.id] = System.currentTimeMillis()
                        storage.setDiagnosticLog("[移动长效守护][$source] 主卡自动续期刷新成功")
                        Log.i("2TSCellularReauth", RedactedLogFormatter.redact("tick[$source] active SUCCESS: ${res.snapshot.rawSummary}"))
                    }
                    is QueryResult.Error -> {
                        if (res.authExpired) {
                            storage.setAccountQueryError(acc.id, res.message)
                        }
                        if (res.rawDiagnostic.isNotBlank()) {
                            storage.setDiagnosticLog("[移动长效守护][$source] ${res.message}\n${res.rawDiagnostic}")
                        }
                        Log.i("2TSCellularReauth", RedactedLogFormatter.redact("tick[$source] active ERROR(expired=${res.authExpired}): ${res.message} | ${res.rawDiagnostic.take(260)}"))
                    }
                }
            } else {
                if (source != "ForceVerify" && (now - latestTs) < MOBILE_MIN_PING_GAP_MS) {
                    Log.i("2TSCellularReauth", "tick[$source] secondary skipped gap=${(now - latestTs) / 1000}s")
                    continue
                }
                val outcome = MultiCarrierRepository.withAccountLock(acc.id) {
                    val resolved = MultiCarrierRepository.resolveEffectiveAccount(acc)
                    val res = MobileClient.keepAliveSession(resolved)
                    if (!res.updatedCookie.isNullOrBlank() || !res.updatedToken.isNullOrBlank()) {
                        MultiCarrierRepository.recordCredentialRotation(
                            accountId = acc.id,
                            previousCookie = resolved.cookie,
                            updatedCookie = res.updatedCookie,
                            previousToken = resolved.token,
                            updatedToken = res.updatedToken
                        )
                    }
                    res
                }
                if (!outcome.updatedCookie.isNullOrBlank() || !outcome.updatedToken.isNullOrBlank()) {
                    storage.updateAccountCookieSilently(
                        acc.id,
                        outcome.updatedCookie.orEmpty(),
                        outcome.updatedToken
                    )
                }
                if (outcome.alive) {
                    storage.recordBackgroundHeartbeat(acc.id, ssoRenewed = outcome.ssoRenewed)
                    storage.setAccountQueryError(acc.id, null)
                    lastHeartbeatByAccount[acc.id] = System.currentTimeMillis()
                    Log.i("2TSCellularReauth", RedactedLogFormatter.redact("tick[$source] secondary ALIVE: ${outcome.channelNote}"))
                } else if (outcome.authExpired) {
                    storage.setAccountQueryError(acc.id, "后台会话已过期（${outcome.channelNote}），请点击编辑/重登续期")
                    Log.i("2TSCellularReauth", RedactedLogFormatter.redact("tick[$source] secondary EXPIRED: ${outcome.channelNote}"))
                } else {
                    Log.i("2TSCellularReauth", RedactedLogFormatter.redact("tick[$source] secondary TRANSIENT: ${outcome.channelNote}"))
                }
            }
        }
    }
}

class KeepAliveAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val appCtx = context.applicationContext
        KeepAliveScheduler.scheduleNextAlarm(appCtx)

        val pm = appCtx.getSystemService(PowerManager::class.java)
        val wl = runCatching {
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "IosFlowMonitor::KeepAliveAlarm")?.apply {
                setReferenceCounted(false)
                acquire(32_000L)
            }
        }.getOrNull()

        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                withTimeoutOrNull(29_000L) {
                    KeepAliveScheduler.runKeepAliveTick(appCtx, "Alarm4m")
                }
            } finally {
                runCatching { if (wl?.isHeld == true) wl.release() }
                runCatching { pending.finish() }
            }
        }
    }
}

class KeepAliveJobService : JobService() {

    private var jobScope: CoroutineScope? = null

    override fun onStartJob(params: JobParameters?): Boolean {
        val appCtx = applicationContext
        KeepAliveScheduler.scheduleNextAlarm(appCtx)
        jobScope?.cancel()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        jobScope = scope
        scope.launch {
            try {
                withTimeoutOrNull(38_000L) {
                    KeepAliveScheduler.runKeepAliveTick(appCtx, "Job15m")
                }
            } finally {
                runCatching { jobFinished(params, false) }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        jobScope?.cancel()
        jobScope = null
        return true
    }
}
