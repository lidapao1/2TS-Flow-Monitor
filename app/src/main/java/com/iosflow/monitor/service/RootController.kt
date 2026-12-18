package com.iosflow.monitor.service

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedReader
import java.io.InputStreamReader

object RootController {

    private const val COMMAND_TIMEOUT_MS = 4000L

    suspend fun checkRoot(): Boolean = withContext(Dispatchers.IO) {
        val result = runSuCommand("id")
        result.exitCode == 0 && result.output.contains("uid=0")
    }

    suspend fun disableMobileData(): Boolean = withContext(Dispatchers.IO) {
        val result = runSuCommand("svc data disable")
        result.exitCode == 0
    }

    suspend fun cycleAirplaneModeForNewIp(holdSeconds: Int = 2): Boolean = withContext(Dispatchers.IO) {
        val safeHold = holdSeconds.coerceIn(1, 5)
        val cmd = "cmd connectivity airplane-mode enable && sleep $safeHold && cmd connectivity airplane-mode disable"
        val result = runSuCommand(command = cmd, timeoutMs = safeHold * 1000L + 6000L)
        result.exitCode == 0
    }

    private data class CommandResult(val exitCode: Int, val output: String)

    private suspend fun runSuCommand(
        command: String,
        timeoutMs: Long = COMMAND_TIMEOUT_MS
    ): CommandResult = withContext(Dispatchers.IO) {
        var process: Process? = null
        try {
            process = ProcessBuilder("su", "-c", command)
                .redirectErrorStream(true)
                .start()
            val outBuffer = StringBuilder()
            val readerThread = Thread {
                runCatching {
                    BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                        outBuffer.append(reader.readText())
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }
            val finished = process.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                readerThread.join(300L)
                return@withContext CommandResult(-1, outBuffer.toString())
            }
            readerThread.join(500L)
            CommandResult(process.exitValue(), outBuffer.toString())
        } catch (_: Throwable) {
            CommandResult(-1, "")
        } finally {
            runCatching { process?.destroy() }
        }
    }
}
