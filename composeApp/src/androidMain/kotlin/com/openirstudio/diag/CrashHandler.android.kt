package com.openirstudio.diag

private var installed = false

actual fun installCrashHandler() {
    synchronized(DiagnosticLogger) {
        if (installed) return
        installed = true
    }
    val previous = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { thread, error ->
        runCatching { DiagnosticLogger.crash(thread.name, error) }
        previous?.uncaughtException(thread, error) // keep the default system crash behaviour
    }
}
