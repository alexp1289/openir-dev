package com.openir

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.openir.diag.DesktopLogStore
import com.openir.diag.DiagnosticLogger
import com.openir.diag.OpenIrLogger
import com.openir.diag.installCrashHandler
import com.openir.platform.DesktopServices
import com.openir.platform.HardwareGuard
import com.openir.platform.PendingFinalizers
import com.openir.settings.AppSettings
import com.russhwolf.settings.Settings
import com.openir.ui.App
import com.openir.ui.RetroWaveIconPainter
import kotlinx.coroutines.runBlocking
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
    OpenIrLogger.consoleSink = { e -> println(e.format()) }
    OpenIrLogger.init(store, background = true)
    installCrashHandler()
    DiagnosticLogger.i("App", "OpenIR $APP_VERSION started")
    return store
}

fun main() {
    HardwareGuard.configureBeforeUi() // 64-bit check + skiko.fallbackToSoftware=false, before any UI class loads
    runCatching { runApp() }.onFailure { HardwareGuard.fail("The GPU render pipeline could not be initialized (${it.message}).", it) }
}

private fun runApp() {
    val services = DesktopServices.create(startDiagnostics())
    application {
        var closing by remember { mutableStateOf(false) }
        Window(
            // The window disappears at once; a running recording is told to finish, and the process waits for it after the window loop ends.
            onCloseRequest = { closing = true; services.finalizers.runShutdownHooks(); exitApplication() },
            visible = !closing,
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
    // Give a recording that was still running a few seconds to write its index and publish the file, then exit regardless.
    val finished = runBlocking { services.finalizers.awaitAll(PendingFinalizers.SHUTDOWN_WAIT_MS) }
    if (!finished) OpenIrLogger.w("Recording", "Closing OpenIR before a recording finished writing; the file may be incomplete")
}
