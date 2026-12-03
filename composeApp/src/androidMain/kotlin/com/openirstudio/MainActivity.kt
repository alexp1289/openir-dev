package com.openirstudio

import android.graphics.Color
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.openirstudio.diag.AndroidLogStore
import com.openirstudio.diag.DiagnosticLogger
import com.openirstudio.diag.installCrashHandler
import com.openirstudio.platform.AndroidServices
import com.openirstudio.settings.AppSettings
import com.russhwolf.settings.Settings
import com.openirstudio.ui.App

class MainActivity : ComponentActivity() {
    private val logStore by lazy {
        val prefs = Settings()
        AndroidLogStore(applicationContext) { prefs.getStringOrNull(AppSettings.KEY_PHOTO_FOLDER) }
    }

    /** Mirrors Activity.isInMultiWindowMode so the shared UI can drop all chrome in split-screen. */
    private val multiWindow = kotlinx.coroutines.flow.MutableStateFlow(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        startDiagnostics()
        // The viewfinder is always dark, so system bar icons stay light for contrast over the thermal image.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        // The camera / Demo Mode is always streaming while the app is in front.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val services = AndroidServices.create(this, logStore, multiWindow)
        setContent { App(services) }
        multiWindow.value = isInMultiWindowMode
        hideSystemBars()
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        multiWindow.value = isInMultiWindowMode
    }

    /** Timestamped diagnostic log (+ crash handler) with non-identifying environment info. Never logs images or personal data. */
    private fun startDiagnostics() {
        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "unknown"
        val appResources = applicationContext.resources // not the Activity: no leak, still tracks rotation
        DiagnosticLogger.headerProvider = {
            listOf(
                "Open IR Studio $version",
                "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
                "Device: ${Build.MANUFACTURER} ${Build.MODEL}",
                "Screen orientation: ${orientationName(appResources.configuration)}",
            )
        }
        DiagnosticLogger.init(logStore)
        installCrashHandler()
        DiagnosticLogger.i("App", "Open IR Studio $version started")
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
    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }
}
