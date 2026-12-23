package com.example.data.local

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Persistent breadcrumb logger stored in app-private filesDir so even if Android's
 * Low Memory Killer (LMK) or a native JNI crash terminates the process mid-load,
 * the next launch immediately detects and surfaces the exact failure stage.
 */
class EngineDiagnostics(context: Context) {
    private val logFile = File(context.filesDir, "engine_diag.log")
    private val inflightFile = File(context.filesDir, "engine_inflight.flag")
    private val fatalCrashFile = File(context.filesDir, "crash_last.log")
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Synchronized
    fun recordFatalCrash(details: String) {
        runCatching {
            fatalCrashFile.writeText(details.take(2000))
            log("FATAL", details.take(600))
        }
    }

    @Synchronized
    fun log(stage: String, message: String) {
        val line = "[${fmt.format(Date())}] [$stage] $message\n"
        runCatching {
            if (logFile.exists() && logFile.length() > MAX_LOG_FILE_BYTES) {
                val kept = logFile.readText().lines().takeLast(MAX_LOG_LINES_ON_DISK).joinToString("\n")
                logFile.writeText(kept.takeLast(16_000) + "\n")
            }
            logFile.appendText(line)
        }
    }

    @Synchronized
    fun markInflight(description: String) {
        runCatching { inflightFile.writeText(description) }
        log("STAGE", description)
    }

    @Synchronized
    fun clearInflight() {
        runCatching { if (inflightFile.exists()) inflightFile.delete() }
    }

    @Synchronized
    fun consumePreviousCrashReport(): String? {
        if (fatalCrashFile.exists()) {
            val trace = runCatching { fatalCrashFile.readText().trim() }.getOrNull().orEmpty()
            runCatching { fatalCrashFile.delete() }
            runCatching { if (inflightFile.exists()) inflightFile.delete() }
            if (trace.isNotEmpty()) {
                return "上次应用发生崩溃：${trace.lineSequence().firstOrNull().orEmpty().take(180)}（可在诊断日志查看堆栈）"
            }
        }
        if (!inflightFile.exists()) return null
        val desc = runCatching { inflightFile.readText().trim() }.getOrNull().orEmpty()
        runCatching { inflightFile.delete() }
        if (desc.isEmpty()) return null
        log("RECOVER", "上次进程在「$desc」阶段异常中断")
        return "检测到上次运行在「$desc」阶段异常闪退/被系统回收（常见原因：内存不足或模型算子冲突）。建议将上下文长度调至 1024～2048、关闭后台应用后重试。"
    }

    @Synchronized
    fun readRecentLogs(maxLines: Int = MAX_DISPLAY_LINES, maxChars: Int = MAX_DISPLAY_CHARS): String {
        return runCatching {
            if (!logFile.exists()) return@runCatching ""
            val raw = logFile.readText()
            if (raw.isBlank()) return@runCatching ""
            val lines = raw.lineSequence().filter { it.isNotBlank() }.toList()
            val trimmed = if (lines.size > maxLines) lines.takeLast(maxLines) else lines
            trimmed.joinToString("\n").takeLast(maxChars)
        }.getOrDefault("")
    }

    @Synchronized
    fun clearLogs() {
        runCatching { if (logFile.exists()) logFile.writeText("") }
    }

    companion object {
        const val MAX_DISPLAY_LINES = 40
        private const val MAX_DISPLAY_CHARS = 2_800
        private const val MAX_LOG_FILE_BYTES = 40_000L
        private const val MAX_LOG_LINES_ON_DISK = 120
    }
}
