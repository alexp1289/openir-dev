package com.openirstudio

import androidx.compose.runtime.remember
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.openirstudio.diag.DesktopLogStore
import com.openirstudio.diag.DiagnosticLogger
import com.openirstudio.diag.installCrashHandler
import com.openirstudio.platform.DesktopServices
import com.openirstudio.settings.AppSettings
import com.russhwolf.settings.Settings
import com.openirstudio.ui.App
import com.openirstudio.ui.RetroWaveIconPainter

private const val APP_VERSION = "0.1.0"

private fun startDiagnostics(): DesktopLogStore {
    val prefs = Settings()
    val store = DesktopLogStore { prefs.getStringOrNull(AppSettings.KEY_PHOTO_FOLDER) }
    DiagnosticLogger.headerProvider = {
        listOf(
            "Open IR Studio $APP_VERSION",
            "OS ${System.getProperty("os.name")} ${System.getProperty("os.version")} (${System.getProperty("os.arch")}), Java ${System.getProperty("java.version")}",
        )
    }
    DiagnosticLogger.init(store)
    installCrashHandler()
    DiagnosticLogger.i("App", "Open IR Studio $APP_VERSION started")
    return store
}

fun main() = application {
    val services = remember { DesktopServices.create(startDiagnostics()) }
    Window(
        onCloseRequest = ::exitApplication,
        title = "Open IR Studio",
        icon = remember { RetroWaveIconPainter() },
        state = rememberWindowState(size = DpSize(1100.dp, 780.dp)),
    ) { App(services) }
}
