package com.openirstudio

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.openirstudio.diag.DesktopLogStore
import com.openirstudio.diag.DiagnosticLogger
import com.openirstudio.diag.OpenIrLogger
import com.openirstudio.diag.installCrashHandler
import com.openirstudio.platform.DesktopServices
import com.openirstudio.platform.HardwareGuard
import com.openirstudio.settings.AppSettings
import com.russhwolf.settings.Settings
import com.openirstudio.ui.App
import com.openirstudio.ui.RetroWaveIconPainter
import org.jetbrains.skiko.GraphicsApi

private const val APP_VERSION = "0.1.0"

private fun startDiagnostics(): DesktopLogStore {
    val prefs = Settings()
    val store = DesktopLogStore { prefs.getStringOrNull(AppSettings.KEY_PHOTO_FOLDER) }
    DiagnosticLogger.headerProvider = {
        listOf(
            "OpenIR $APP_VERSION",
            "OS ${System.getProperty("os.name")} ${System.getProperty("os.version")} (${System.getProperty("os.arch")}), Java ${System.getProperty("java.version")}",
        )
    }
    DiagnosticLogger.init(store)
    OpenIrLogger.consoleSink = { e -> println(e.format()) }
    OpenIrLogger.init(store)
    installCrashHandler()
    DiagnosticLogger.i("App", "OpenIR $APP_VERSION started")
    return store
}

fun main() {
    HardwareGuard.configureBeforeUi() // 64-bit check + skiko.fallbackToSoftware=false, before any UI class loads
    runCatching { runApp() }.onFailure { HardwareGuard.fail("The GPU render pipeline could not be initialised (${it.message}).", it) }
}

private fun runApp() = application {
    val services = remember { DesktopServices.create(startDiagnostics()) }
    Window(
        onCloseRequest = ::exitApplication,
        title = "OpenIR",
        icon = remember { RetroWaveIconPainter() },
        state = rememberWindowState(size = DpSize(1100.dp, 780.dp)),
    ) {
        // Skiko resolves the real render API once the window's layer is up; software/unknown means no GPU acceleration.
        LaunchedEffect(Unit) {
            var api = window.renderApi
            repeat(50) { if (api == GraphicsApi.UNKNOWN) { kotlinx.coroutines.delay(100); api = window.renderApi } }
            HardwareGuard.verifyRenderApi(api)
        }
        App(services)
    }
}
