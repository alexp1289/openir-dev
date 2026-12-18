package com.openir

import android.graphics.Color
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.openir.platform.hideSystemBars
import com.openir.diag.AndroidLogStore
import com.openir.diag.DiagnosticLogger
import com.openir.diag.LogLevel
import com.openir.diag.OpenIrLogger
import com.openir.diag.installCrashHandler
import com.openir.platform.AndroidServices
import com.openir.settings.AppSettings
import com.russhwolf.settings.Settings
import com.openir.ui.App

class MainActivity : ComponentActivity() {
    private val logStore by lazy {
        val prefs = Settings()
        AndroidLogStore(applicationContext) { prefs.getStringOrNull(AppSettings.KEY_PHOTO_FOLDER) }
    }

    /** Mirrors Activity.isInMultiWindowMode so the shared UI can drop all chrome in split-screen. */
    private val multiWindow = kotlinx.coroutines.flow.MutableStateFlow(false)

    private val appInForeground = kotlinx.coroutines.flow.MutableStateFlow(true)
    override fun onStart() { super.onStart(); appInForeground.value = true }
    override fun onStop() { appInForeground.value = false; super.onStop() }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        startDiagnostics()
        // The viewfinder is always dark, so system bar icons stay light for contrast over the thermal image.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        // The camera / Demo Mode is always streaming while the app is in front.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val services = AndroidServices.create(this, logStore, multiWindow, appInForeground)
        setContent { App(services) }
        logHardwareAcceleration()
        multiWindow.value = isInMultiWindowMode
        hideSystemBars()
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        multiWindow.value = isInMultiWindowMode
    }

    /** Timestamped diagnostic log (+ crash handler) with non-identifying environment info. Never logs images or personal data. */
    private fun startDiagnostics() {
        val version = AppInfo.VERSION
        val appResources = applicationContext.resources // not the Activity: no leak, still tracks rotation
        DiagnosticLogger.headerProvider = {
            listOf(
                "OpenIR $version",
                "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
                "Device: ${Build.MANUFACTURER} ${Build.MODEL}",
                "Screen orientation: ${orientationName(appResources.configuration)}",
            )
        }
        OpenIrLogger.consoleSink = { e ->
            val line = e.format().substringAfter(": ", e.message)
            val prio = when (e.level) { LogLevel.VERBOSE -> android.util.Log.VERBOSE; LogLevel.DEBUG -> android.util.Log.DEBUG; LogLevel.INFO -> android.util.Log.INFO; LogLevel.WARN -> android.util.Log.WARN; LogLevel.ERROR -> android.util.Log.ERROR }
            android.util.Log.println(prio, "OpenIR/" + e.tag, line)
        }
        OpenIrLogger.init(logStore, background = true)
        installCrashHandler()
        DiagnosticLogger.i("App", "OpenIR $version started")
    }

    /** Logs 64-bit ABI and window hardware-acceleration status; the manifest forces it on and no view uses LAYER_TYPE_SOFTWARE. */
    private fun logHardwareAcceleration() {
        val abi = Build.SUPPORTED_64_BIT_ABIS.firstOrNull() ?: "none"
        DiagnosticLogger.i("Render", "64-bit ABIs=${Build.SUPPORTED_64_BIT_ABIS.joinToString()} (using $abi), " +
            "manifest hardwareAccelerated=true")
        window.decorView.post {
            val hw = window.decorView.isHardwareAccelerated
            DiagnosticLogger.i("Render", "Window hardware accelerated: $hw")
            if (!hw) DiagnosticLogger.e("Render", "Window is NOT hardware accelerated; OpenIR requires GPU rendering.")
        }
    }

    private fun orientationName(c: Configuration) = when (c.orientation) {
        Configuration.ORIENTATION_PORTRAIT -> "portrait"
        Configuration.ORIENTATION_LANDSCAPE -> "landscape"
        else -> "undefined"
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        multiWindow.value = isInMultiWindowMode
        DiagnosticLogger.i("App", "Screen orientation: ${orientationName(newConfig)}")
    }

    /** True immersive mode: bars stay hidden while viewing; a swipe from the edge shows them transiently. */
    private fun hideSystemBars() = window.hideSystemBars()

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }
}
