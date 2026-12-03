package com.openirstudio.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import com.openirstudio.core.Analyzer
import com.openirstudio.core.FrameAnalysis
import com.openirstudio.core.Radiometry
import com.openirstudio.device.CameraManager
import com.openirstudio.device.GainMode
import com.openirstudio.device.ThermalFrame
import com.openirstudio.platform.PlatformServices
import com.openirstudio.settings.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

enum class Screen { LIVE, SETTINGS, CALIBRATION }

/** Live studio state shared by the canvas, HUD and dialogs. */
@Stable
class StudioState(val services: PlatformServices, val settings: AppSettings, val scope: CoroutineScope) {
    val camera = CameraManager(services.usb)
    val radiometry = Radiometry()

    var frame by mutableStateOf<ThermalFrame?>(null); private set
    var analysis by mutableStateOf<FrameAnalysis?>(null); private set
    var image by mutableStateOf<ImageBitmap?>(null); private set
    var spanLo by mutableStateOf(0); private set
    var spanHi by mutableStateOf(1); private set
    var toast by mutableStateOf<String?>(null)
    /** Last time a genuine frame arrived (ms, from the frame pump); drives the NUC indicator. */
    var lastFrameMs by mutableStateOf(0L); private set

    var nucActive by mutableStateOf(false)

    /** Full-screen sub-pages; system Back (Android) / Escape (desktop) always returns to [Screen.LIVE]. */
    var screen by mutableStateOf(Screen.LIVE)
    /** True once the user granted All Files Access (Android). Refreshed while the prompt / Settings are visible. */
    var allFilesGranted by mutableStateOf(services.allFilesAccess?.isGranted() ?: true); private set
    fun refreshPermissions() { allFilesGranted = services.allFilesAccess?.isGranted() ?: true }

    private var argb = IntArray(0)
    private var smoothLo = 0.0
    private var smoothHi = 0.0
    private var spanInit = false

    /** True while no genuine frame has arrived for >150 ms (mechanical NUC pause: last frame stays on screen). */
    fun updateNuc(nowMs: Long) { nucActive = frame != null && nowMs - lastFrameMs > 150 }

    fun start() = camera.start(scope)
    fun stop() = camera.stop()

    fun celsius(raw: Int): Double {
        val f = frame ?: return 0.0
        return radiometry.celsius(f.profile, f.gain, raw)
    }

    /** Called from the UI frame pump when a *new* genuine frame is available. */
    fun consume(f: ThermalFrame, nowMs: Long) {
        lastFrameMs = nowMs
        val spot = if (settings.userSpotX >= 0) settings.userSpotX to settings.userSpotY else null
        val a = Analyzer.analyze(f, spot)
        if (!settings.spanLocked) {
            if (!spanInit) { smoothLo = a.min.raw.toDouble(); smoothHi = a.max.raw.toDouble(); spanInit = true }
            else { smoothLo += (a.min.raw - smoothLo) * 0.15; smoothHi += (a.max.raw - smoothHi) * 0.15 }
            var lo = smoothLo.toInt(); var hi = smoothHi.toInt()
            // Keep at least ~2 degC (128 raw units) of span so sensor noise is not stretched into false detail.
            if (hi - lo < 128) { val mid = (hi + lo) / 2; lo = mid - 64; hi = mid + 64 }
            spanLo = lo; spanHi = hi
        }
        frame = f; analysis = a
        render()
    }

    fun toggleSpanLock() { settings.spanLocked = !settings.spanLocked }

    /** Re-colourises the current frame (also called when palette / invert change). */
    fun render() {
        val f = frame ?: return
        val n = f.profile.pixelCount
        if (argb.size != n) argb = IntArray(n)
        Analyzer.colorize(f, spanLo, spanHi, settings.palette.table(settings.invertPalette), argb)
        image = com.openirstudio.platform.argbToImageBitmap(f.profile.width, f.profile.height, argb)
    }

    fun setGain(high: Boolean) { settings.gainHigh = high; scope.launch { camera.setGain(if (high) GainMode.HIGH else GainMode.LOW) } }
    fun triggerShutter() { scope.launch { camera.triggerShutter() } }
    fun setUserSpot(x: Int, y: Int) { settings.userSpotX = x; settings.userSpotY = y }
    fun clearUserSpot() { settings.userSpotX = -1; settings.userSpotY = -1 }
    fun nextPalette() {
        val all = com.openirstudio.core.Palette.entries
        settings.palette = all[(settings.palette.ordinal + 1) % all.size]; render()
    }
}
