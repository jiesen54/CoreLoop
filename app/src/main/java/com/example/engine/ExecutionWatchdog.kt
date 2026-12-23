package com.example.engine

/**
 * Monitors long-running local model tasks without imposing any total runtime cap.
 * Aborts ONLY when the task has been completely idle for at least [longIdleAbortMs]
 * AND at least one execution error is currently active.
 */
class ExecutionWatchdog(
    private val longIdleAbortMs: Long = DEFAULT_LONG_IDLE_ABORT_MS,
    private val nowMs: () -> Long = { android.os.SystemClock.elapsedRealtime() }
) {
    data class Snapshot(
        val elapsedSeconds: Int,
        val idleSeconds: Int,
        val phase: String,
        val errorCount: Int,
        val lastError: String,
        val shouldAbort: Boolean
    )

    private val lock = Any()
    private var startedAt: Long = nowMs()
    private var lastActivityAt: Long = startedAt
    private var phase: String = "准备中"
    private var errorCount: Int = 0
    private var lastError: String = ""

    fun start(initialPhase: String = "预填充提示词") {
        val now = nowMs()
        synchronized(lock) {
            startedAt = now
            lastActivityAt = now
            phase = initialPhase
            errorCount = 0
            lastError = ""
        }
    }

    fun recordActivity(newPhase: String? = null) {
        val now = nowMs()
        synchronized(lock) {
            lastActivityAt = now
            if (!newPhase.isNullOrBlank()) phase = newPhase
        }
    }

    fun setPhase(newPhase: String) {
        synchronized(lock) {
            phase = newPhase
        }
    }

    fun recordError(message: String) {
        synchronized(lock) {
            errorCount++
            lastError = message.replace('\n', ' ').trim().take(160)
        }
    }

    fun clearErrorsOnProgress() {
        synchronized(lock) {
            errorCount = 0
            lastError = ""
        }
    }

    fun shouldAbort(): Boolean = snapshot().shouldAbort

    fun snapshot(): Snapshot {
        val now = nowMs()
        synchronized(lock) {
            val elapsedMs = (now - startedAt).coerceAtLeast(0L)
            val idleMs = (now - lastActivityAt).coerceAtLeast(0L)
            val abort = idleMs >= longIdleAbortMs && errorCount > 0
            val effectivePhase = if (idleMs >= longIdleAbortMs && errorCount == 0) {
                "长时间等待中（无报错，继续运行）"
            } else {
                phase
            }
            return Snapshot(
                elapsedSeconds = (elapsedMs / 1000L).toInt(),
                idleSeconds = (idleMs / 1000L).toInt(),
                phase = effectivePhase,
                errorCount = errorCount,
                lastError = lastError,
                shouldAbort = abort
            )
        }
    }

    companion object {
        const val DEFAULT_LONG_IDLE_ABORT_MS = 90_000L
    }
}
