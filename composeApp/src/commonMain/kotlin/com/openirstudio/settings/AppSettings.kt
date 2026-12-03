package com.openirstudio.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateMapOf
import com.openirstudio.core.Calibration
import com.openirstudio.core.Environment
import com.openirstudio.core.Palette
import com.openirstudio.device.GainMode
import com.openirstudio.core.TempUnit
import com.russhwolf.settings.Settings
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

enum class ThemeMode(val label: String) { SYSTEM("Follow System"), DARK("Dark"), LIGHT("Light") }
enum class ScalingMode(val label: String) { AUTO("Auto (Safe Diagnostic Fit)"), SMOOTH("Smooth (Bicubic)"), CRISP("Crisp Pixels (Nearest)") }
enum class PipMode(val label: String) { WINDOW("Picture-in-Picture"), OVERLAY("Overlay") }
enum class HudTimeout(val label: String, val seconds: Int?) { S4("4 s", 4), S5("5 s", 5), S10("10 s", 10), S30("30 s", 30), ALWAYS("Keep Controls Visible", null) }

internal class Pref<T>(
    private val key: String, private val default: T, private val encode: (T) -> String, private val decode: (String) -> T?,
    private val store: Settings, registry: MutableList<() -> Unit>? = null, persisters: MutableList<() -> Unit>? = null,
) : ReadWriteProperty<Any?, T> {
    private var state by mutableStateOf(store.getStringOrNull(key)?.let(decode) ?: default)
    init { registry?.add { reload() }; persisters?.add { store.putString(key, encode(state)) } }
    /** Re-reads the stored value (after a JSON settings import). */
    fun reload() { state = store.getStringOrNull(key)?.let(decode) ?: default }
    override fun getValue(thisRef: Any?, property: KProperty<*>) = state
    override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) { state = value; store.putString(key, encode(value)) }
}

/** Every user setting, persisted automatically (Multiplatform Settings) and observable from Compose. */
class AppSettings(private val store: Settings = Settings()) {
    companion object {
        /** Storage key of the user's save folder; the diagnostic log reads it before the UI exists. */
        const val KEY_PHOTO_FOLDER = "photoFolder"
    }
    private val reloaders = mutableListOf<() -> Unit>()
    private val persisters = mutableListOf<() -> Unit>()
    /** Explicitly re-commits every setting to the backing store (called when leaving Settings via system Back). */
    fun flush() { persisters.forEach { it() } }
    private inline fun <reified E : Enum<E>> enumPref(key: String, default: E) =
        Pref(key, default, { it.name }, { n -> enumValues<E>().firstOrNull { it.name == n } }, store, reloaders, persisters)
    private fun boolPref(key: String, default: Boolean) = Pref(key, default, { it.toString() }, { it.toBooleanStrictOrNull() }, store, reloaders, persisters)
    private fun intPref(key: String, default: Int) = Pref(key, default, { it.toString() }, { it.toIntOrNull() }, store, reloaders, persisters)
    private fun doublePref(key: String, default: Double) = Pref(key, default, { it.toString() }, { it.toDoubleOrNull() }, store, reloaders, persisters)
    private fun strPref(key: String) = Pref<String?>(key, null, { it ?: "" }, { it.ifEmpty { null } }, store, reloaders, persisters)

    var themeMode by enumPref("themeMode", ThemeMode.SYSTEM)
    var brightnessBoost by boolPref("brightnessBoost", false)
    var palette by enumPref("palette", Palette.IRONBOW)
    var invertPalette by boolPref("invertPalette", false)
    var unit by enumPref("unit", TempUnit.CELSIUS)
    var hudTimeout by enumPref("hudTimeout", HudTimeout.S4)
    var scalingMode by enumPref("scalingMode", ScalingMode.AUTO)
    var showCenterSpot by boolPref("showCenterSpot", true)
    var showHotSpot by boolPref("showHotSpot", true)
    var showColdSpot by boolPref("showColdSpot", true)
    /** Master switch for the auto hot / cold spot markers (the HUD "Spots" button). */
    var showSpots by boolPref("showSpots", true)
    var showScaleBar by boolPref("showScaleBar", true)
    var showAverage by boolPref("showAverage", false)
    var preciseDecimals by boolPref("preciseDecimals", true)
    var snapshotOverlays by boolPref("snapshotOverlays", true)
    /** Pop up the Rename / Tag dialog right after a photo is taken or a video stops. */
    var promptRename by boolPref("promptRename", false)
    var saveRawSidecar by boolPref("saveRawSidecar", false)
    var cleanView by boolPref("cleanView", false)
    var separateFolders by boolPref("separateFolders", false)
    /** Photo (or unified) save location: filesystem path or SAF tree URI. Null = Pictures/OpenIR. */
    var photoFolder by strPref(KEY_PHOTO_FOLDER)
    var videoFolder by strPref("videoFolder")
    /** True once the one-time All Files Access prompt (Android) has been shown, so we never nag. */
    var allFilesPrompted by boolPref("allFilesPrompted", false)
    /** Temporal denoising: strictly OFF by default so the raw 25 Hz zero-latency path is untouched. */
    var denoise by enumPref("denoise", com.openirstudio.core.DenoiseMode.OFF)
    /** Shutter mode: false = Photo, true = Video. */
    var captureVideo by boolPref("captureVideo", false)
    var recordOverlay by boolPref("recordOverlay", true)
    var recordRadiometric by boolPref("recordRadiometric", false)
    /** One-time Quick-Start card: true once the user tapped "Got it". */
    var welcomeSeen by boolPref("welcomeSeen", false)
    /** Rotate the whole thermal feed 180 degrees (camera mounted upside-down). */
    var flip180 by boolPref("flip180", false)
    var gainHigh by boolPref("gainHigh", true)
    var spanLocked by boolPref("spanLocked", false)
    var userSpotX by intPref("userSpotX", -1)
    var userSpotY by intPref("userSpotY", -1)

    // Emissivity & environment compensation (defaults = factory assumption: no compensation).
    var emissivity by doublePref("env.emissivity", Environment.FACTORY_EMISSIVITY)
    var reflectedC by doublePref("env.reflectedC", 20.0)
    var distanceM by doublePref("env.distanceM", 1.0)
    var humidityPct by doublePref("env.humidityPct", 50.0)
    val environment get() = Environment(emissivity, reflectedC, distanceM, humidityPct)
    fun resetEnvironment() { val d = Environment(); emissivity = d.emissivity; reflectedC = d.reflectedC; distanceM = d.distanceM; humidityPct = d.humidityPct }

    // Visible-light camera Picture-in-Picture / overlay.
    var pipEnabled by boolPref("pip.enabled", false)
    var pipMode by enumPref("pip.mode", PipMode.WINDOW)
    var pipCamera by intPref("pip.camera", 0)
    var pipAlpha by doublePref("pip.alpha", 0.5)
    var pipOffsetX by doublePref("pip.offsetX", 0.0)   // fraction of the thermal image width
    var pipOffsetY by doublePref("pip.offsetY", 0.0)   // fraction of the thermal image height
    var pipScale by doublePref("pip.scale", 1.0)
    var pipMirror by boolPref("pip.mirror", false)
    var pipEdges by boolPref("pip.edges", false)
    var pipWindowSize by doublePref("pip.windowSize", 0.3) // fraction of the thermal image width

    // Per camera + gain user calibration: T_cal = slope * T_factory + offset (identity by default).
    private val calibrations = mutableStateMapOf<String, Calibration>()
    private fun calKey(cameraId: String, gain: GainMode) = "cal.$cameraId.${gain.name}"
    fun calibration(cameraId: String, gain: GainMode): Calibration {
        val k = calKey(cameraId, gain)
        return calibrations[k] ?: loadCalibration(k)
    }
    private fun loadCalibration(k: String): Calibration {
        val parts = store.getStringOrNull(k)?.split('|') ?: return Calibration()
        val slope = parts.getOrNull(0)?.toDoubleOrNull() ?: return Calibration()
        return Calibration(slope, parts.getOrNull(1)?.toDoubleOrNull() ?: 0.0)
    }
    fun setCalibration(cameraId: String, gain: GainMode, c: Calibration) {
        val k = calKey(cameraId, gain)
        if (c.isDefault) store.remove(k) else store.putString(k, "${c.slope}|${c.offsetC}")
        calibrations[k] = c
    }
    /** True when any non-factory calibration or environment value is active (drives the on-screen badge). */
    fun hasCustomCorrection(cameraId: String): Boolean =
        !environment.isDefault || GainMode.entries.any { !calibration(cameraId, it).isDefault }

    val decimals get() = if (preciseDecimals) 1 else 0

    /** Full settings profile as JSON (every stored key, including per-camera calibration). */
    fun exportJson(): String = SettingsJson.encode(store.keys.sorted().associateWith { store.getStringOrNull(it) ?: "" })

    /** Applies a profile produced by [exportJson]. Returns the number of settings restored. */
    fun importJson(text: String): Int {
        val map = SettingsJson.decode(text)
        map.forEach { (k, v) -> store.putString(k, v) }
        reloaders.forEach { it() }
        calibrations.clear()
        return map.size
    }

}
