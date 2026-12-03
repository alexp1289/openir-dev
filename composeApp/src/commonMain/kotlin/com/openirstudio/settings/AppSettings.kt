package com.openirstudio.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.openirstudio.core.Palette
import com.openirstudio.core.TempUnit
import com.russhwolf.settings.Settings
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

enum class ThemeMode(val label: String) { SYSTEM("Follow System"), DARK("Dark"), LIGHT("Light") }
enum class ScalingMode(val label: String) { AUTO("Auto (Safe Diagnostic Fit)"), SMOOTH("Smooth (Bicubic)"), CRISP("Crisp Pixels (Nearest)") }
enum class HudTimeout(val label: String, val seconds: Int?) { S5("5 s", 5), S10("10 s", 10), S30("30 s", 30), ALWAYS("Keep Controls Visible", null) }

internal class Pref<T>(private val key: String, default: T, private val encode: (T) -> String, private val decode: (String) -> T?, private val store: Settings) : ReadWriteProperty<Any?, T> {
    private var state by mutableStateOf(store.getStringOrNull(key)?.let(decode) ?: default)
    override fun getValue(thisRef: Any?, property: KProperty<*>) = state
    override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) { state = value; store.putString(key, encode(value)) }
}

/** Every user setting, persisted automatically (Multiplatform Settings) and observable from Compose. */
class AppSettings(private val store: Settings = Settings()) {
    private inline fun <reified E : Enum<E>> enumPref(key: String, default: E) =
        Pref(key, default, { it.name }, { n -> enumValues<E>().firstOrNull { it.name == n } }, store)
    private fun boolPref(key: String, default: Boolean) = Pref(key, default, { it.toString() }, { it.toBooleanStrictOrNull() }, store)
    private fun intPref(key: String, default: Int) = Pref(key, default, { it.toString() }, { it.toIntOrNull() }, store)
    private fun strPref(key: String) = Pref<String?>(key, null, { it ?: "" }, { it.ifEmpty { null } }, store)

    var themeMode by enumPref("themeMode", ThemeMode.SYSTEM)
    var brightnessBoost by boolPref("brightnessBoost", false)
    var palette by enumPref("palette", Palette.IRONBOW)
    var invertPalette by boolPref("invertPalette", false)
    var unit by enumPref("unit", TempUnit.CELSIUS)
    var hudTimeout by enumPref("hudTimeout", HudTimeout.S10)
    var scalingMode by enumPref("scalingMode", ScalingMode.AUTO)
    var showCenterSpot by boolPref("showCenterSpot", true)
    var showHotSpot by boolPref("showHotSpot", true)
    var showColdSpot by boolPref("showColdSpot", true)
    var showScaleBar by boolPref("showScaleBar", true)
    var showAverage by boolPref("showAverage", false)
    var preciseDecimals by boolPref("preciseDecimals", true)
    var snapshotOverlays by boolPref("snapshotOverlays", true)
    var saveRawSidecar by boolPref("saveRawSidecar", false)
    var cleanView by boolPref("cleanView", false)
    var separateFolders by boolPref("separateFolders", false)
    /** Photo (or unified) save location: filesystem path or SAF tree URI. Null = Pictures/OpenIR. */
    var photoFolder by strPref("photoFolder")
    var videoFolder by strPref("videoFolder")
    /** True once the one-time All Files Access prompt (Android) has been shown, so we never nag. */
    var allFilesPrompted by boolPref("allFilesPrompted", false)
    /** Temporal denoising: strictly OFF by default so the raw 25 Hz zero-latency path is untouched. */
    var denoise by enumPref("denoise", com.openirstudio.core.DenoiseMode.OFF)
    var recordOverlay by boolPref("recordOverlay", true)
    var recordRadiometric by boolPref("recordRadiometric", false)
    var gainHigh by boolPref("gainHigh", true)
    var spanLocked by boolPref("spanLocked", false)
    var userSpotX by intPref("userSpotX", -1)
    var userSpotY by intPref("userSpotY", -1)

    val decimals get() = if (preciseDecimals) 1 else 0

    /** Per camera/gain calibration (slope 1.0, offset 0.0 by default). Phase 1 stores it; Phase 2 adds the editor. */
    fun calibrationKey(cameraId: String, gain: String) = "cal.$cameraId.$gain"

}
