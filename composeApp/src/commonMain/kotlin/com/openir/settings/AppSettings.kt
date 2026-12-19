package com.openir.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateMapOf
import com.openir.core.Calibration
import com.openir.core.Environment
import com.openir.core.Palette
import com.openir.device.GainMode
import com.openir.core.TempUnit
import com.russhwolf.settings.Settings
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

enum class ThemeMode(val label: String) { SYSTEM("Follow System"), DARK("Dark"), LIGHT("Light") }
enum class ScalingMode(val label: String) { AUTO("Auto (Safe Diagnostic Fit)"), SMOOTH("Smooth (Bicubic)"), CRISP("Crisp Pixels (Nearest)") }
enum class HudTimeout(val label: String, val seconds: Int?) { S5("5 s", 5), S10("10 s", 10), S30("30 s", 30), ALWAYS("Keep Controls Visible", null) }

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

/**
 * A setting stored once per camera model (key `cam.<cameraId>.<name>`), so tuning one camera never touches another's saved values.
 * Reads and writes follow [AppSettings.activeCameraId]; Compose observes both the active id and the value.
 */
internal class CameraPref<T>(
    private val name: String, private val default: T, private val encode: (T) -> String, private val decode: (String) -> T?,
    private val store: Settings, private val active: () -> String, private val registry: MutableList<() -> Unit>,
) : ReadWriteProperty<Any?, T> {
    private val cache = mutableStateMapOf<String, T>()
    init { registry.add { cache.clear() } }
    private fun key(id: String) = AppSettings.cameraKey(id, name)
    override fun getValue(thisRef: Any?, property: KProperty<*>): T {
        val id = active()
        return cache[id] ?: (store.getStringOrNull(key(id))?.let(decode) ?: default).also { cache[id] = it }
    }
    override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) {
        val id = active()
        cache[id] = value; store.putString(key(id), encode(value))
    }
    /** Drops the cached value for [id] (after its stored key was changed behind the property's back). */
    fun forget(id: String) { cache.remove(id) }
    /** Moves a pre-per-camera global value (the old unscoped key) onto [id], unless that camera already has its own. */
    fun adoptLegacy(legacyKey: String, id: String) {
        val v = store.getStringOrNull(legacyKey) ?: return
        if (store.getStringOrNull(key(id)) == null) store.putString(key(id), v)
        store.remove(legacyKey); cache.remove(id)
    }
}

/** Every user setting, persisted automatically (Multiplatform Settings) and observable from Compose. */
class AppSettings(private val store: Settings = Settings()) {
    companion object {
        /** Storage key of the user's save folder; the diagnostic log reads it before the UI exists. */
        const val KEY_PHOTO_FOLDER = "photoFolder"
        /** Storage key of a per-camera setting. */
        fun cameraKey(cameraId: String, name: String) = "cam.$cameraId.$name"
    }
    private val reloaders = mutableListOf<() -> Unit>()
    private val persisters = mutableListOf<() -> Unit>()
    /** Explicitly re-commits every setting to the backing store (called when leaving Settings via system Back). */
    fun flush() { persisters.forEach { it() } }
    private inline fun <reified E : Enum<E>> enumPref(key: String, default: E) =
        Pref(key, default, { it.name }, { n -> enumValues<E>().firstOrNull { it.name == n } }, store, reloaders, persisters)
    private fun boolPref(key: String, default: Boolean) = Pref(key, default, { it.toString() }, { it.toBooleanStrictOrNull() }, store, reloaders, persisters)
    private fun intPref(key: String, default: Int) = Pref(key, default, { it.toString() }, { it.toIntOrNull() }, store, reloaders, persisters)
    private fun floatPref(key: String, default: Float) = Pref(key, default, { it.toString() }, { it.toFloatOrNull() }, store, reloaders, persisters)
    private fun doublePref(key: String, default: Double) = Pref(key, default, { it.toString() }, { it.toDoubleOrNull() }, store, reloaders, persisters)
    private fun strPref(key: String) = Pref<String?>(key, null, { it ?: "" }, { it.ifEmpty { null } }, store, reloaders, persisters)

    private fun cameraBool(name: String, default: Boolean) = CameraPref(name, default, { it.toString() }, { it.toBooleanStrictOrNull() }, store, { activeCameraId }, reloaders)
    private fun cameraDouble(name: String, default: Double) = CameraPref(name, default, { it.toString() }, { it.toDoubleOrNull() }, store, { activeCameraId }, reloaders)

    /** Every saved `cam.<activeCameraId>.*` value as `name=value` lines (diagnostic report header; contains no personal data). */
    fun savedSettingsForActiveCamera(): List<String> {
        val prefix = cameraKey(activeCameraId, "")
        return store.keys.filter { it.startsWith(prefix) }.sorted().map { "${it.removePrefix(prefix)}=${store.getStringOrNull(it)}" }
    }

    private var activeCameraIdState by mutableStateOf("")
    private var activeIsSimulated = true
    /** Profile id of the camera whose hardware-specific preferences (flip, gain, emissivity / environment) are currently in effect. */
    val activeCameraId: String get() = activeCameraIdState

    private val legacyKeys = listOf("flip180", "gainHigh", "env.emissivity", "env.reflectedC", "env.distanceM", "env.humidityPct")

    /**
     * Switches the per-camera settings to [cameraId] (called on plug-in / swap / Demo toggle). Settings saved before they were
     * scoped per camera move onto the first real (non-simulated) camera that connects afterwards; every other camera starts from defaults.
     */
    fun activateCamera(cameraId: String, simulated: Boolean) {
        activeCameraIdState = cameraId; activeIsSimulated = simulated
        adoptLegacySettings()
        migrateFlip(cameraId)
    }

    /** The old "flip 180" switch became rotation = 180 degrees (per camera). */
    private fun migrateFlip(id: String) {
        val k = cameraKey(id, "flip180")
        val flipped = store.getStringOrNull(k) ?: return
        if (flipped == "true" && store.getStringOrNull(cameraKey(id, "rotation")) == null) store.putString(cameraKey(id, "rotation"), "180")
        store.remove(k); rotationPref.forget(id)
    }

    private fun adoptLegacySettings() {
        val id = activeCameraIdState
        if (id.isEmpty() || activeIsSimulated || legacyKeys.none { store.getStringOrNull(it) != null }) return
        legacyFlipPref.adoptLegacy("flip180", id); gainPref.adoptLegacy("gainHigh", id)
        emissivityPref.adoptLegacy("env.emissivity", id); reflectedPref.adoptLegacy("env.reflectedC", id)
        distancePref.adoptLegacy("env.distanceM", id); humidityPref.adoptLegacy("env.humidityPct", id)
    }

    var themeMode by enumPref("themeMode", ThemeMode.SYSTEM)
    var brightnessBoost by boolPref("brightnessBoost", false)
    var palette by enumPref("palette", Palette.IRONBOW)
    var invertPalette by boolPref("invertPalette", false)
    /** Raw stored favourite palettes (comma-separated enum names); null = the default (original nine). Read through [paletteFavorites]. */
    private var paletteFavoritesCsv by strPref("paletteFavorites")
    /** Palettes the palette-cycle hotkey (`P`) steps through, in enum order. */
    val paletteFavorites: List<Palette> get() = com.openir.core.PaletteCycle.parse(paletteFavoritesCsv)
    /**
     * Human-readable notes (no stored text echoed) for palette values that were not used as saved: an unknown palette name or favourites
     * that were partly / fully unrecognised, e.g. from a newer profile. Empty when everything loaded as written.
     */
    fun paletteFallbackNotes(): List<String> = buildList {
        store.getStringOrNull("palette")?.let { if (it.isNotEmpty() && !Palette.isKnownName(it)) add("Saved palette not recognised; using Ironbow") }
        val r = com.openir.core.PaletteCycle.report(paletteFavoritesCsv)
        if (r.hadFallback) add("Saved palette favourites: ${r.stored} stored, ${r.kept} kept" + if (r.usedDefaults) ", using defaults" else "")
    }
    fun togglePaletteFavorite(p: Palette) {
        paletteFavoritesCsv = com.openir.core.PaletteCycle.encode(com.openir.core.PaletteCycle.toggle(paletteFavorites, p))
    }
    var unit by enumPref("unit", TempUnit.CELSIUS)
    var hudTimeout by enumPref("hudTimeout", HudTimeout.S10)
    var scalingMode by enumPref("scalingMode", ScalingMode.AUTO)
    /** Raw stored super-resolution choice; read it through [effectiveSuperRes] and change it through [setSuperRes]. */
    var superResMode by enumPref("superRes", SuperResMode.OFF)
    /** Stored DDE placement; read through [effectiveDdeMode], change through [setDdeMode]. */
    var ddeMode by enumPref("ddeMode", DdeMode.OFF)
    /** Stored DDE strength, percent (0..100, steps of 5). Read it through [ddeStrength]; change it through [setDdeStrength]. */
    var ddeStrengthPercent by intPref("ddeStrength", DDE_DEFAULT_PERCENT)
    /**
     * Selects a DDE mode unless it is [DdeMode.GPU] without GPU shaders (returns false, state unchanged). Turning DDE on from a
     * 0 % strength starts it at [DDE_DEFAULT_PERCENT].
     */
    fun setDdeMode(mode: DdeMode, supportsGpu: Boolean): Boolean {
        if (!mode.isSelectable(supportsGpu)) return false
        ddeMode = mode
        if (mode != DdeMode.OFF && ddeStrengthPercent == 0) ddeStrengthPercent = DDE_DEFAULT_PERCENT
        return true
    }
    /** Sets the DDE strength, snapped to the 0..100 % grid in steps of 5. */
    fun setDdeStrength(percent: Int) { ddeStrengthPercent = com.openir.core.DetailEnhance.snapPercent(percent) }
    fun effectiveDdeMode(supportsGpu: Boolean): DdeMode = ddeMode.effective(supportsGpu)
    /** DDE strength as 0..1. */
    val ddeStrength: Float get() = com.openir.core.DetailEnhance.strengthOf(ddeStrengthPercent)
    /** Applies [mode] unless it is [SuperResMode.GPU] on a device without GPU super-resolution. Returns whether it was accepted. */
    fun setSuperRes(mode: SuperResMode, supportsGpu: Boolean): Boolean {
        if (!mode.isSelectable(supportsGpu)) return false
        superResMode = mode
        return true
    }
    /** The mode to render with: the stored choice, with GPU degraded to CPU where unsupported. */
    fun effectiveSuperRes(supportsGpu: Boolean): SuperResMode = superResMode.effective(supportsGpu)
    var showCenterSpot by boolPref("showCenterSpot", true)
    var showHotSpot by boolPref("showHotSpot", true)
    var showColdSpot by boolPref("showColdSpot", true)
    /** Measuring is on (the HUD Spot / Line buttons): tap-to-place spots, the box, and the line. The auto hot / cold markers have their own switches. */
    var showSpots by boolPref("showSpots", false)
    var showScaleBar by boolPref("showScaleBar", true)
    /** Live raw histogram docked in the HUD (off by default so the HUD stays uncluttered). */
    var showHistogram by boolPref("showHistogram", false)
    /** Histogram bar heights: linear (false) or logarithmic (true). */
    var histogramLog by boolPref("histogramLog", false)
    var showAverage by boolPref("showAverage", false)
    var preciseDecimals by boolPref("preciseDecimals", true)
    /** Burn crosshair, spots / ROI and the colour scale into saved photos and videos (false = clean thermal frames). Sidecars are unaffected. */
    var includeOverlaysInMedia by boolPref("includeOverlaysInMedia", true)
    /** Export pipeline for saved photos / video frames, derived from [includeOverlaysInMedia] and [showScaleBar]. */
    val mediaExportPlan: com.openir.core.MediaExportPlan get() = com.openir.core.MediaExportPlan.of(includeOverlaysInMedia, showScaleBar)
    /** Record the phone microphone (narration) into video recordings where supported. Falls back to silent video if permission is denied. */
    var recordAudio by boolPref("recordAudio", true)
    /** Pop up the Rename / Tag dialog right after a photo is taken or a video stops. */
    var promptRename by boolPref("promptRename", false)
    var saveRawSidecar by boolPref("saveRawSidecar", true) // small (~one frame): on by default so a new photo can be played back right away
    var cleanView by boolPref("cleanView", false)
    /** Debug Logs HUD selection: true = Diagnostic HUD, false = Standard HUD (one setting, so the two toggles are always mutually exclusive). */
    var diagnosticHud by boolPref("diagnosticHud", false)
    /** Save root (Photos/ and Videos/ sub-folders are created inside): filesystem path or SAF tree URI. Null = the default OpenIR folder. */
    var photoFolder by strPref(KEY_PHOTO_FOLDER)
    /** True once the one-time All Files Access prompt (Android) has been shown, so we never nag. */
    var allFilesPrompted by boolPref("allFilesPrompted", false)
    /** True once the first-run welcome tip was dismissed. */
    var firstRunTipShown by boolPref("firstRunTipShown", false)
    /** Temporal denoising: strictly OFF by default so the raw 25 Hz zero-latency path is untouched. */
    var denoise by enumPref("denoise", com.openir.core.DenoiseMode.OFF)
    /** Shutter mode: false = Photo, true = Video. */
    var captureVideo by boolPref("captureVideo", false)
    var recordRadiometric by boolPref("recordRadiometric", false)
    /** Sampling rate of the live CSV temperature log. */
    var csvRate by enumPref("csvRate", com.openir.core.CsvRate.ONE)
    /** Rotate the whole thermal feed 180 degrees (camera mounted upside-down). */
    /** Only used to carry the pre-rotation global/per-camera "flip180" value over to [rotationDeg]. */
    private val legacyFlipPref = cameraBool("flip180", false)
    private val rotationPref = CameraPref("rotation", 0, { it.toString() }, { it.toIntOrNull() }, store, { activeCameraId }, reloaders)
    /** Clockwise display rotation of the active camera: 0, 90, 180 or 270. */
    var rotationDeg by rotationPref
    private val mirrorHPref = cameraBool("mirrorH", false)
    var mirrorH by mirrorHPref
    private val mirrorVPref = cameraBool("mirrorV", false)
    var mirrorV by mirrorVPref
    /** Display orientation of the active camera (rotation + mirrors), saved per camera model. */
    val orientation: com.openir.core.Orientation get() = com.openir.core.Orientation(com.openir.core.Rotation.fromDegrees(rotationDeg), mirrorH, mirrorV)
    fun setOrientation(o: com.openir.core.Orientation) { rotationDeg = o.rotation.degrees; mirrorH = o.mirrorH; mirrorV = o.mirrorV }
    private val gainPref = cameraBool("gainHigh", true)
    /** Last selected gain mode of the active camera (true = High Gain). */
    var gainHigh by gainPref
    var spanLocked by boolPref("spanLocked", false)
    /** Minimum spread (Celsius) auto-ranging may show; 0 = Off. Ignored while the span is locked. */
    var minAutoSpanC by floatPref("minAutoSpanC", com.openir.core.AutoSpan.DEFAULT_FLOOR_C)
    /** True while the colour bar is pinned to user-entered [spanMinC]..[spanMaxC] (always Celsius, whatever the display unit). */
    var spanManual by boolPref("spanManual", false)
    var spanMinC by doublePref("span.minC", 20.0)
    var spanMaxC by doublePref("span.maxC", 40.0)
    /** Second spot S2 (and the dT readout against S1). */
    var spot2Enabled by boolPref("spot2Enabled", false)
    // Temperature alarms (limits are stored in Celsius whatever the display unit is).
    var alarmHighEnabled by boolPref("alarm.highEnabled", false)
    var alarmHighC by doublePref("alarm.highC", 100.0)
    var alarmLowEnabled by boolPref("alarm.lowEnabled", false)
    var alarmLowC by doublePref("alarm.lowC", 0.0)
    var alarmSound by boolPref("alarm.sound", false)
    // Isotherm highlight (threshold stored in Celsius whatever the display unit is).
    var isothermEnabled by boolPref("isotherm.enabled", false)
    var isothermMode by enumPref("isotherm.mode", com.openir.core.IsothermMode.ABOVE)
    var isothermThresholdC by doublePref("isotherm.thresholdC", 60.0)
    var isothermColor by enumPref("isotherm.color", com.openir.core.IsothermColor.NEON_GREEN)
    /** Save `<name>.radiometric.json` (full Celsius matrix + metadata) beside every PNG snapshot. */
    var saveRadiometricJson by boolPref("saveRadiometricJson", true)
    var userSpotX by intPref("userSpotX", -1)
    var userSpotY by intPref("userSpotY", -1)

    // Emissivity & environment compensation (defaults = factory assumption: no compensation).
    // Stored per camera model: a new camera starts at the factory assumption and never changes another camera's values.
    private val emissivityPref = cameraDouble("env.emissivity", Environment.FACTORY_EMISSIVITY)
    var emissivity by emissivityPref
    private val reflectedPref = cameraDouble("env.reflectedC", Environment.DEFAULT_REFLECTED_C)
    var reflectedC by reflectedPref
    private val distancePref = cameraDouble("env.distanceM", 1.0)
    var distanceM by distancePref
    private val humidityPref = cameraDouble("env.humidityPct", 50.0)
    var humidityPct by humidityPref
    val environment get() = Environment(emissivity, reflectedC, distanceM, humidityPct)
    fun resetEnvironment() { val d = Environment(); emissivity = d.emissivity; reflectedC = d.reflectedC; distanceM = d.distanceM; humidityPct = d.humidityPct }

    // Visible-light camera Picture-in-Picture (the only optical camera mode).
    var pipEnabled by boolPref("pip.enabled", false)
    var pipCamera by intPref("pip.camera", 0)
    var pipMirror by boolPref("pip.mirror", false)

    /** Overlay mode (blend / edge outline), the manual window size, and the alignment offsets and scale were removed; forget their saved values, including any in an imported profile. */
    private fun dropRetiredPipKeys() { listOf("pip.mode", "pip.alpha", "pip.edges", "pip.windowSize", "pip.offsetX", "pip.offsetY", "pip.scale").forEach { store.remove(it) } }
    init { dropRetiredPipKeys() }

    // Per camera + gain user calibration: T_cal = slope * T_factory + offset (identity by default).
    private val calibrations = mutableStateMapOf<String, Calibration>()
    private fun calKey(cameraId: String, gain: GainMode) = "cal.$cameraId.${gain.name}"
    /**
     * Store reads are remembered here, including "nothing saved" (the factory default). Without it every call for a camera the user
     * never calibrated went back to the settings store, and the ROI scan calls this once per pixel. Copy-on-write and tiny
     * (cameras x gains), so it is safe to read from any thread; [setCalibration] and [importJson] drop stale entries.
     */
    @Volatile private var loadedCalibrations: Map<String, Calibration> = emptyMap()
    /** How `calibration()` was answered (user value, remembered read, or a real store read); diagnostics only. */
    val calibrationStats = com.openir.core.CalibrationLookupStats()
    fun calibration(cameraId: String, gain: GainMode): Calibration {
        val k = calKey(cameraId, gain)
        calibrations[k]?.let { calibrationStats.noteOverride(); return it }
        loadedCalibrations[k]?.let { calibrationStats.noteMemo(); return it }
        val c = loadCalibration(k)
        calibrationStats.noteStoreRead(foundNothing = c.isDefault)
        loadedCalibrations = loadedCalibrations + (k to c)
        return c
    }
    private fun loadCalibration(k: String): Calibration {
        val parts = store.getStringOrNull(k)?.split('|') ?: return Calibration()
        val slope = parts.getOrNull(0)?.toDoubleOrNull() ?: return Calibration()
        return Calibration(slope, parts.getOrNull(1)?.toDoubleOrNull() ?: 0.0)
    }
    fun setCalibration(cameraId: String, gain: GainMode, c: Calibration) {
        val k = calKey(cameraId, gain)
        if (c.isDefault) store.remove(k) else store.putString(k, "${c.slope}|${c.offsetC}")
        loadedCalibrations = loadedCalibrations - k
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
        dropRetiredPipKeys()
        reloaders.forEach { it() }
        loadedCalibrations = emptyMap()
        calibrations.clear()
        adoptLegacySettings() // an old (pre per-camera) profile moves onto the active camera
        activeCameraId.takeIf { it.isNotEmpty() }?.let { migrateFlip(it) }
        return map.size
    }

}
