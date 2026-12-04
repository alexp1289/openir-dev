package com.openirstudio.diag

/** Minimal mutual exclusion for the logger (JVM `synchronized` on every current target). */
expect class LogLock() {
    fun <T> withLock(block: () -> T): T
}

/** Installs a global uncaught-exception handler that flushes the stack trace into the active log first. */
expect fun installCrashHandler()

/**
 * Convenience facade over [OpenIrLogger] for app-level (non-driver) code. It writes no files of its own: saved logs are
 * only the `.md` reports under `diagnostics/logs/{manual,background,crashes}/` (see [ReportStore]).
 * Never pass photos, thermal pixel data or personal data: only events, ids and error messages.
 */
object DiagnosticLogger {
    /**
     * Environment header lines (app version, OS, device...) used at the top of every report. Set by each platform
     * before [OpenIrLogger.init].
     */
    @Volatile var headerProvider: () -> List<String> = { emptyList() }

    fun i(tag: String, message: String) = OpenIrLogger.fromLegacy(LogLevel.INFO, tag, message, null)
    fun w(tag: String, message: String, t: Throwable? = null) = OpenIrLogger.fromLegacy(LogLevel.WARN, tag, message, t)
    fun e(tag: String, message: String, t: Throwable? = null) = OpenIrLogger.fromLegacy(LogLevel.ERROR, tag, message, t)

    /** Writes a fatal crash report (synchronously: the process is about to die) to `crashes/`. */
    fun crash(threadName: String, t: Throwable) = OpenIrLogger.crash(threadName, t)
}
