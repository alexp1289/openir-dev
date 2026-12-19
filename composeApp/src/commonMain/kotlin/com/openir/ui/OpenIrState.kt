package com.openir.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import com.openir.core.Analyzer
import com.openir.core.CsvSample
import com.openir.core.TemperatureCsvLogger
import com.openir.core.AutoSpan
import com.openir.core.FrameAnalysis
import com.openir.core.Calibration
import com.openir.core.SpanBounds
import com.openir.core.Radiometry
import com.openir.core.TemporalDenoiser
import com.openir.platform.CSV_DIR
import com.openir.platform.FileKind
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Density
import com.openir.device.CameraManager
import com.openir.diag.DiagnosticLogger
import com.openir.diag.OpenIrLogger
import com.openir.device.GainMode
import com.openir.device.ThermalFrame
import com.openir.platform.PlatformServices
import com.openir.settings.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.toLocalDateTime

enum class Screen(val parentName: String?) {
    LIVE(null), SETTINGS("LIVE"), CALIBRATION("LIVE"),
    /** Settings submenus (Display & GPU, HUD & Overlays, Capture & Media): Back returns to the root Settings screen. */
    SETTINGS_DISPLAY("SETTINGS"), SETTINGS_HUD("SETTINGS"), SETTINGS_CAPTURE("SETTINGS"),
    SETTINGS_DEMO("SETTINGS"), SETTINGS_HELP("SETTINGS"), SETTINGS_STORAGE("SETTINGS"), SETTINGS_REFLECTED("SETTINGS"), SETTINGS_PROFILE("SETTINGS"), SETTINGS_USB("SETTINGS"), CAMERA_DETAILS("SETTINGS"),
    /** Settings → Diagnostics, and its two sub-pages. */
    DIAGNOSTICS("SETTINGS"), DEBUG_LOGS("DIAGNOSTICS"), USB_INFO("DIAGNOSTICS"),
    /** Settings → Supported Cameras (manufacturers) → models of one manufacturer. */
    SUPPORTED_CAMERAS("SETTINGS"), SUPPORTED_MODELS("SUPPORTED_CAMERAS"),
    /** Required-description step after End Log (from the Diagnostic HUD or Debug Logs). Back keeps the staged capture; it is never lost. */
    DESCRIBE_LOG("LIVE"),
    /** Full-screen first-run welcome + save-folder pages (also replayable from the Help Guide). Never drawn over the live view. */
    ONBOARDING("LIVE");
    /** Where Back / Escape / the top-bar arrow goes: one level up. */
    val parent: Screen get() = parentName?.let { valueOf(it) } ?: LIVE
}

/** Live app state shared by the canvas, HUD and dialogs. */
@Stable
class OpenIrState(val services: PlatformServices, val settings: AppSettings, val scope: CoroutineScope) {
    val camera = CameraManager(services.usb).also { cm -> OpenIrLogger.hardwareDiagnostics = { cm.hardwareDiagnostics() } }

    var frame by mutableStateOf<ThermalFrame?>(null); private set
    var analysis by mutableStateOf<FrameAnalysis?>(null); private set
    var image by mutableStateOf<ImageBitmap?>(null); private set
    /** Display-only 2x image for CPU super-resolution (null otherwise). Measurements and saved media never use it. */
    var superResImage by mutableStateOf<ImageBitmap?>(null); private set
    private val cpuSuperRes = com.openir.core.CpuSuperRes()
    private val cpuDetail = com.openir.core.CpuDetailEnhancer()
    private var ddeRaw = IntArray(0)
    private var ddeArgb = IntArray(0)
    /** CPU Detail Enhancement (DDE) result for display (null = draw [image]). Saved media always uses the un-enhanced [image]. */
    var displayImage by mutableStateOf<ImageBitmap?>(null); private set
    /** DDE placement actually rendered (a stored GPU choice degrades to CPU without GPU shaders). */
    val ddeMode: com.openir.settings.DdeMode get() = settings.effectiveDdeMode(supportsGpuShaders)
    /** DDE strength 0..1 in effect (0 when DDE is Off). */
    val ddeStrength: Float get() = if (ddeMode == com.openir.settings.DdeMode.OFF) 0f else settings.ddeStrength
    /** Selects a DDE mode. Returns false (state unchanged) when GPU is requested but unsupported. */
    fun setDdeMode(mode: com.openir.settings.DdeMode): Boolean {
        if (!settings.setDdeMode(mode, supportsGpuShaders)) { DiagnosticLogger.i("Display", "DDE ${mode.name} rejected: GPU shaders unavailable on this device"); return false }
        DiagnosticLogger.i("Display", "DDE set to ${mode.name}")
        if (frame != null) render()
        return true
    }
    /** Sets the DDE strength (percent, snapped to steps of 5) and redraws. */
    fun setDdeStrength(percent: Int) { settings.setDdeStrength(percent); if (frame != null) render() }
    val supportsGpuShaders: Boolean get() = services.capabilities.supportsGpuShaders
    /** Super-resolution mode actually rendered (a stored GPU choice degrades to CPU where unsupported). */
    val superRes: com.openir.settings.SuperResMode get() = settings.effectiveSuperRes(supportsGpuShaders)
    /** Selects a super-resolution mode. Returns false (state unchanged) when GPU is requested but unsupported. */
    fun setSuperRes(mode: com.openir.settings.SuperResMode): Boolean {
        if (!settings.setSuperRes(mode, supportsGpuShaders)) {
            DiagnosticLogger.i("Display", "Super resolution ${mode.name} rejected: GPU shaders unavailable on this device")
            return false
        }
        DiagnosticLogger.i("Display", "Super resolution set to ${mode.name}")
        if (frame != null) render() else superResImage = null
        return true
    }
    /** Live histogram worker (bins off the UI thread); [histogramVersion] changes whenever a new result is published. */
    var histogramVersion by mutableStateOf(0); private set
    val histogram = com.openir.core.HistogramEngine(scope, onError = { com.openir.diag.FeatureDiagnostics.histogramError(it) }) { histogramVersion++ }
    private val summaryGate = com.openir.diag.FeatureDiagnostics.PeriodicGate()
    /** Logs palette values that were not used as saved (counts only, never the stored text). */
    fun logSettingsFallbacks(source: String) = com.openir.diag.FeatureDiagnostics.settingsFallbacks(settings.paletteFallbackNotes(), source)
    /** Session-header `Display:` line for a manual capture. */
    fun displayDiagnosticLine(): String {
        val tool = when { line != null -> "active"; settings.showSpots && measureTool == com.openir.core.MeasureTool.LINE -> "armed"; else -> "off" }
        return com.openir.diag.FeatureDiagnostics.displayLine(settings.palette.name, settings.invertPalette, settings.paletteFavorites.size, settings.showHistogram, tool)
    }
    /** Counters for the last / current CSV log (kept after it stops so its closing line can report them). */
    private var csvStats: com.openir.core.CsvQueueStats? = null
    private var csvSink: com.openir.core.AsyncCsvSink? = null
    private var csvDropsReported = 0L
    /** Counts-and-timing lines for the optimization counters; no temperatures or pixels. */
    fun optimizationLines(): List<String> {
        val fd = com.openir.diag.FeatureDiagnostics
        val box = if (roi != null) 1 else 0; val ln = if (line != null) 1 else 0
        return listOfNotNull(
            fd.lutSummaryText(lutStats, settings.calibrationStats),
            fd.roiSummaryText(spots.size + box + ln, spots.size, box, ln, roiCache, roiStore.staleDropped),
            csvStats?.let { fd.csvSummaryText(it) },
            fd.labelSummaryText(com.openir.ui.overlayTextStats),
        )
    }
    /** Store through which any produced ROI result must pass (counts stale ones). */
    val roiStore = com.openir.core.RoiStatsStore()
    /** Writes [optimizationLines] to the log (capture only). Called at Start Log, End Log, and every 30 s in between. */
    fun logOptimizationSummary(reason: String) {
        if (!OpenIrLogger.isLoggable(com.openir.diag.LogLevel.DEBUG)) return
        com.openir.diag.FeatureDiagnostics.perfSummary(reason, optimizationLines(), com.openir.diag.SimulatedData.note(simulatedSource))
    }
    /** Capture-only (DEBUG) totals for the histogram and line tool, at most every 30 s and only while they are in use. */
    private fun logFeatureSummaries(nowMs: Long) {
        if (!summaryGate.due(nowMs) || !OpenIrLogger.isLoggable(com.openir.diag.LogLevel.DEBUG)) return
        logOptimizationSummary("periodic")
        if (settings.showHistogram) com.openir.diag.FeatureDiagnostics.histogramSummary(histogram.stats())
        if (line != null) lineProfile()?.let { com.openir.diag.FeatureDiagnostics.lineSummary(lineCache.lookups, lineCache.samples, it.count, it.lengthPx) }
    }
    private val isoCutMemo = com.openir.core.CutRawMemo()
    private val alarmHighCutMemo = com.openir.core.CutRawMemo()
    private val alarmLowCutMemo = com.openir.core.CutRawMemo()
    /** Raw boundaries for the histogram markers (span, isotherm, high / low alarm); each search re-runs only when its threshold or the radiometry changes. */
    fun histogramCuts(): com.openir.core.HistogramCuts {
        val key = radiometryKey(); val s = settings
        return com.openir.core.HistogramCuts(
            spanLo, spanHi,
            if (s.isothermEnabled) isoCutMemo.get(s.isothermMode, s.isothermThresholdC, key, ::celsius) else null,
            if (s.alarmHighEnabled) alarmHighCutMemo.get(com.openir.core.IsothermMode.ABOVE, s.alarmHighC, key, ::celsius) else null, // alarm: pixel >= limit
            if (s.alarmLowEnabled) alarmLowCutMemo.get(com.openir.core.IsothermMode.BELOW, s.alarmLowC, key, ::celsius) else null,    // alarm: pixel <= limit
        )
    }
    var spanLo by mutableStateOf(0); private set
    var spanHi by mutableStateOf(1); private set
    var toast by mutableStateOf<String?>(null)
    /** Capture currently open in the Rename / Tag dialog (Files screen or post-capture prompt). */
    var renameTarget by mutableStateOf<com.openir.platform.StoredFile?>(null)
    /** Bumped whenever a capture is saved / renamed so the Files list reloads. */
    var filesVersion by mutableStateOf(0)
    private var recordingFileName: String? = null
    /** The single custom spot, normalised (0..1) in displayed thermal-frame space (already flip-corrected); null = none. */
    var customSpot by mutableStateOf<androidx.compose.ui.geometry.Offset?>(null)
    /** Second spot S2, normalised like [customSpot]; null = not placed. dT = |S1 - S2| is shown when both exist. */
    var customSpot2 by mutableStateOf<androidx.compose.ui.geometry.Offset?>(null)
    /** True while the scene max / min is beyond the configured high / low alarm limits. */
    var alarmHigh by mutableStateOf(false); private set
    var alarmLow by mutableStateOf(false); private set
    private val alarm = com.openir.core.ThresholdAlarm()
    private var lastAlertMs = 0L
    private val orientedProfiles = HashMap<String, com.openir.device.CameraDeviceProfile>()
    /** Per-spot emissivity override for S1; null = follow the global surface setting. */
    var customSpotEmissivity by mutableStateOf<Double?>(null)
    /** Which surface-finish picker is open (null = closed). */
    var spanDialog by mutableStateOf(false)
    var surfacePicker by mutableStateOf<SurfaceTarget?>(null)
    /** Emissivity currently in effect for S1. */
    val spotEmissivity: Double get() = customSpotEmissivity ?: settings.environment.emissivity
    fun placeCustomSpot(p: androidx.compose.ui.geometry.Offset) { customSpot = p; customSpotEmissivity = null }
    fun dismissCustomSpot() { customSpot = null; customSpotEmissivity = null; if (surfacePicker == SurfaceTarget.SPOT) surfacePicker = null }
    /** Movable spot meters (max [com.openir.core.SpotSet.MAX]) in normalised displayed-frame space. */
    var spots by mutableStateOf(com.openir.core.SpotSet())
    /** Dragged region-of-interest box; null = none. */
    var roi by mutableStateOf<com.openir.core.RoiBox?>(null)
    /** Memo for ROI statistics; see [com.openir.core.RoiStatsCache]. */
    val roiCache = com.openir.core.RoiStatsCache()
    /** Everything (besides the raw matrix) that changes raw -> Celsius; equal keys mean cached ROI stats are still valid. */
    fun radiometryKey(): Any? { val f = frame ?: return null; return listOf(settings.calibration(f.profile.id, f.gain), settings.environment, f.gain, f.profile.id) }
    /** Active Spots-mode gesture: spot meters / ROI box, or the two-point line profile. Transient (not persisted); the HUD Spot / Line buttons and Settings → HUD & Overlays → Measuring both go through [setMeasureMode]. */
    var measureTool by mutableStateOf(com.openir.core.MeasureTool.SPOT)
    /** The line probe in normalised displayed-frame space; camera-bound like [spots] and carried through orientation changes. */
    var line by mutableStateOf<com.openir.core.LineProbe?>(null)
    /** Plot / overlay cursor as a 0..1 fraction along [line] (set by scrubbing either one); null = none. */
    var lineCursor by mutableStateOf<Float?>(null)
    /** Plot x axis in percent of the line instead of native pixels (tap the plot readout to toggle). */
    var lineAxisPercent by mutableStateOf(false)
    private val lineCache = com.openir.core.LineProfileCache()
    private var radKeyCal: Any? = null; private var radKeyEnv: Any? = null; private var radKeyGain: Any? = null; private var radKeyId: String? = null; private var radKeyMemo: Any? = null
    /** [radiometryKeyMemo] for the current frame (null before the first frame); the same instance until an input changes, so per-frame callers allocate nothing. */
    fun radiometryKeyStable(): Any? { val f = frame ?: return null; return radiometryKeyMemo(f) }

    /** Bump on anything that changes what a pixel position or a frame serial means; see [com.openir.core.MeasurementEpoch]. */
    val measurementEpoch = com.openir.core.MeasurementEpoch()

    /** Table rebuild / reuse counters (diagnostics). */
    val lutStats = com.openir.core.LutStats()
    private var lutMemo: com.openir.core.RawCelsiusLut? = null
    private var lutKey: Any? = null
    /**
     * The raw -> Celsius table for the current frame's radiometry setup (camera, gain, user calibration, environment), rebuilt only when
     * one of those changes (a few ms for the 64 Ki-entry table, so never per frame). The conversion it captures is pure: it holds its
     * own copy of the calibration and environment and reads no live state. Null before the first frame.
     */
    fun radiometryLut(): com.openir.core.RawCelsiusLut? {
        val f = frame ?: return null
        val key = radiometryKeyMemo(f)
        lutMemo?.let { if (key === lutKey) { lutStats.noteHit(); return it } }
        val r = Radiometry(settings.calibration(f.profile.id, f.gain), settings.environment)
        val profile = f.profile; val gain = f.gain
        val t0 = kotlin.time.TimeSource.Monotonic.markNow()
        val built = com.openir.core.RawCelsiusLut.build { raw -> r.celsius(profile, gain, raw) }
        lutStats.noteBuild(t0.elapsedNow().inWholeNanoseconds / 1e6)
        lutMemo = built; lutKey = key
        return built
    }

    /** Same equality as [radiometryKey] but allocates only when an input changes, so the per-frame line cache lookup is churn-free. */
    private fun radiometryKeyMemo(f: ThermalFrame): Any? {
        val cal = settings.calibration(f.profile.id, f.gain); val env = settings.environment
        if (radKeyMemo == null || cal != radKeyCal || env != radKeyEnv || f.gain != radKeyGain || f.profile.id != radKeyId) {
            radKeyCal = cal; radKeyEnv = env; radKeyGain = f.gain; radKeyId = f.profile.id; radKeyMemo = listOf(cal, env, f.gain, f.profile.id)
        }
        return radKeyMemo
    }
    /** Samples of [line] on the current oriented native matrix (cached per frame / geometry / radiometry), or null without a line or frame. */
    fun lineProfile(): com.openir.core.LineProfile? {
        val l = line ?: return null; val f = analysis?.frame ?: return null
        return lineCache.get(f.raw, f.profile.width, f.profile.height, l, radiometryKeyMemo(f), ::celsius)
    }
    /**
     * Mouse-hover cursor: snaps [fraction] to the nearest sample of the cached [lineProfile] and writes [lineCursor] only when that
     * sample changes, so a hover over the same pixel costs no state write and no allocation (no re-sample, no boxing).
     */
    fun hoverLineCursor(fraction: Float) {
        val p = lineProfile() ?: return
        val i = p.indexAt(fraction)
        val cur = lineCursor
        if (cur != null && p.indexAt(cur) == i) return
        lineCursor = p.fractionOf(i)
    }
    /** Removes the line; [reason] is logged once when there was one (camera swaps log through their own line instead). */
    fun clearLine(reason: String? = "cleared") {
        if (line != null && reason != null) com.openir.diag.FeatureDiagnostics.lineRemoved(reason)
        line = null; lineCursor = null; lineCache.clear()
    }
    /** Called once when a new line gesture ends with a kept line. */
    fun noteLineDrawn() { lineProfile()?.let { val f = frame ?: return; com.openir.diag.FeatureDiagnostics.lineDrawn(it.lengthPx, f.profile.width, f.profile.height) } }
    val hasMeasurements: Boolean get() = !spots.isEmpty || roi != null || line != null || customSpot != null || customSpot2 != null
    /** Removes every spot meter, the ROI box and the line probe. */
    fun clearAllMeasurements() { spots = com.openir.core.SpotSet(); roi = null; clearLine(); dismissCustomSpot(); dismissSpot2() }
    fun placeSpot2(p: androidx.compose.ui.geometry.Offset) { customSpot2 = p }
    fun dismissSpot2() { customSpot2 = null }

    /** Factory-corrected raw word under a normalised spot of the current (displayed) frame. */
    private fun rawAt(spot: androidx.compose.ui.geometry.Offset): Int? {
        val a = analysis ?: return null
        val w = a.frame.profile.width; val h = a.frame.profile.height
        return a.frame.raw[(spot.y * h).toInt().coerceIn(0, h - 1) * w + (spot.x * w).toInt().coerceIn(0, w - 1)]
    }
    /** Live dT = |S1 - S2| in Celsius (each spot with its own emissivity), or null unless S2 is enabled and both spots are placed. */
    val spotDeltaC: Double? get() {
        if (!settings.spot2Enabled) return null
        val r1 = customSpot?.let(::rawAt) ?: return null
        val r2 = customSpot2?.let(::rawAt) ?: return null
        return com.openir.core.SpotDelta.delta(spotCelsius(r1), celsius(r2))
    }
    /** Last time a genuine frame arrived (ms, from the frame pump); drives the NUC indicator. */
    var lastFrameMs by mutableStateOf(0L); private set

    var nucActive by mutableStateOf(false)

    /** Interactive 3D elevation surface replaces the flat thermal canvas while true. */
    var view3d by mutableStateOf(false)
    /** Incremented on every still capture; drives the brief shutter-flash feedback. */
    var flashCount by mutableStateOf(0)
    /** Panel for the Picture-in-Picture camera (floats over the live view). */
    val visible = VisibleCameraController(this)

    /** Full-screen sub-pages; system Back (Android) / Escape (desktop) always returns to [Screen.LIVE]. */
    var screen by mutableStateOf(if (settings.firstRunTipShown) Screen.LIVE else Screen.ONBOARDING)
    /** 0 = Welcome, 1 = Save folder. Only meaningful while [screen] is [Screen.ONBOARDING]. */
    var onboardingPage by mutableStateOf(0); private set
    /** (Re)opens the onboarding pages from page 1 (Help Guide → "Replay the welcome tour"). */
    fun openOnboarding() { onboardingPage = 0; screen = Screen.ONBOARDING }
    fun onboardingNext() { onboardingPage = (onboardingPage + 1).coerceAtMost(Onboarding.LAST_PAGE) }
    /** Back / Escape: page 2 returns to page 1; page 1 leaves onboarding (same as skipping). */
    fun onboardingBack() { if (onboardingPage > 0) onboardingPage-- else finishOnboarding() }
    /** Marks first-run complete (never shown again on its own) and enters the clean live view, or opens the Help guide. */
    fun finishOnboarding(openHelp: Boolean = false) {
        settings.firstRunTipShown = true
        settings.allFilesPrompted = true // page 2 already offered All Files Access: no second pop-up over the live view
        onboardingPage = 0
        screen = if (openHelp) Screen.SETTINGS_HELP else Screen.LIVE
    }
    /** Settings search query, jump highlight and focus flag (see [SettingsSearchState]). */
    val settingsSearch = SettingsSearchState()
    /** Manufacturer whose models [Screen.SUPPORTED_MODELS] lists. */
    var supportedManufacturer by mutableStateOf<String?>(null)
    /** True once the user granted All Files Access (Android). Refreshed while the prompt / Settings are visible. */
    var allFilesGranted by mutableStateOf(services.allFilesAccess?.isGranted() ?: true); private set
    fun refreshPermissions() { allFilesGranted = services.allFilesAccess?.isGranted() ?: true }

    /** Latest genuine (unfiltered) sensor frame: raw sidecars and the radiometric stream always read from this. */
    var rawFrame: ThermalFrame? = null; private set
    private val denoiser = TemporalDenoiser()

    var recording by mutableStateOf<RecordingSession?>(null); private set
    var recordElapsedMs by mutableStateOf(0L); private set
    private var recordStarting = false
    private var csvLogger: TemperatureCsvLogger? = null
    private var csvCameraId: String? = null
    private var csvStartMs = -1L
    private var csvFileName: String? = null
    /** True while a CSV temperature log is being written. */
    var csvLogging by mutableStateOf(false); private set
    var csvElapsedMs by mutableStateOf(0L); private set
    var csvSamples by mutableStateOf(0); private set
    private var recordingCameraId: String? = null
    /** Orientation the displayed / analysed frame was built with; differs from settings for up to one frame after a Rotate tap. */
    private var frameOrientation: com.openir.core.Orientation? = null
    /** True right after a Rotate / mirror change, until the next frame arrives in the new orientation. Captures wait so files never save sideways. */
    val orientationStale: Boolean get() = playback == null && frame != null && frameOrientation != settings.orientation
    private var overlayRenderer: ((FrameAnalysis, ImageBitmap) -> IntArray)? = null

    private var argb = IntArray(0)
    private var smoothLo = 0.0
    private var smoothHi = 0.0
    private var spanInit = false

    /** True while no genuine frame has arrived for >150 ms (mechanical NUC pause: last frame stays on screen). */
    fun updateNuc(nowMs: Long) { nucActive = playback == null && frame != null && nowMs - lastFrameMs > 150 }

    /** Drops the displayed frame (idle "No thermal camera connected" screen). */
    fun clearFrame() {
        if (playback != null) return // the idle / no-camera state must not blank a file under review
        frame = null; analysis = null; image = null; displayImage = null; superResImage = null; rawFrame = null; spanInit = false
    }

    init { logSettingsFallbacks("startup") }

    // Closing the desktop window: start finishing a running recording right away, so the host can wait a short while for it.
    init { services.finalizers.onShutdown { stopRecording() } }

    init {
        // The camera kept (or booted into) another gain than the stored one, e.g. after it reset on a gain change: show the truth.
        scope.launch { camera.gainAdopted.collect { g -> settings.gainHigh = g == GainMode.HIGH; toast = "Camera restarted—now running in ${g.label}." } }
    }

    init {
        // Hardware-specific preferences (flip, gain, emissivity / environment) follow whichever camera model is active.
        scope.launch {
            camera.status.collect { st ->
                // Unplug / swap / fall back to Demo or Idle: finalise the MP4 now so it is playable instead of left half-written.
                if (shouldStopRecording(recordingCameraId, st.profile?.id) && st !is com.openir.device.CameraStatus.Starting) {
                    stopRecording(); toast = "Recording saved because the camera was disconnected."
                }
                if (csvLogging && st !is com.openir.device.CameraStatus.Starting && shouldStopRecording(csvCameraId, st.profile?.id)) stopCsvLog("camera disconnected")
                val p = st.profile ?: return@collect
                if (playback != null) return@collect // reviewing a file: its camera's settings stay active, the live camera is adopted on exit
                adoptLiveCamera(p)
            }
        }
    }

    private suspend fun adoptLiveCamera(p: com.openir.device.CameraDeviceProfile) {
        if (p.id != settings.activeCameraId) {
            settings.activateCamera(p.id, p.isSimulated)
            camera.setGain(if (settings.gainHigh) GainMode.HIGH else GainMode.LOW) // camera.setGain ignores cameras without gain switching
        }
    }

    // ---- Playback of .oir / .oirs files -----------------------------------------------------------------------------------------

    /** The file under review, or null while live. Everything live-only (camera frames, NUC / gain commands, recording, CSV, orientation) is guarded on this one field. */
    var playback by mutableStateOf<PlaybackSession?>(null); private set
    /** True while the "Open for playback" file picker is showing. */
    var playbackPicker by mutableStateOf(false)
    private var lastPlaybackTickMs = -1L

    /** Why a file cannot be opened right now (a capture is running that needs the live camera), or null. */
    fun playbackBlockReason(): String? = when {
        recording != null || recordStarting -> "Stop the video recording before opening a file"
        csvLogging || csvStarting -> "Stop the CSV log before opening a file"
        subjectActive || sequence.running || OpenIrLogger.captureState.value.active -> "End the diagnostic log capture before opening a file"
        else -> null
    }

    /** Opens a `.oir` / `.oirs` from storage (index scan runs off the UI thread) and switches to playback. Failures are toasted with a readable reason. */
    suspend fun openPlayback(file: com.openir.platform.StoredFile) {
        playbackBlockReason()?.let { toast = it; return }
        val input = services.storage.openInput(file) ?: run { toast = com.openir.platform.FriendlyMessages.cannotOpen(file.name); return }
        val source = try {
            withContext(Dispatchers.IO) { com.openir.core.openFrameSource(file.name, input, com.openir.device.CameraDriverRegistry.Default.profiles) }
        } catch (e: com.openir.core.OirFormatException) { toast = e.message; return }
        catch (e: Exception) { toast = com.openir.platform.FriendlyMessages.cannotRead(file.name, e.message); return }
        if (!enterPlayback(source)) source.close()
    }

    /**
     * Switches the pipeline to [source]. Guards (see [playbackBlockReason]) refuse while a capture needs the camera. Resets everything that
     * would otherwise leak live state into the review: the temporal denoiser (playback never denoises: scrubbing makes its history
     * meaningless), auto-span smoothing, histogram / ROI / line caches, the NUC indicator, and measurements when the sensor differs.
     * The camera session itself is left running (no USB churn); its frames are drained and dropped by the pump.
     */
    fun enterPlayback(source: com.openir.core.FrameSource): Boolean {
        playbackBlockReason()?.let { toast = it; return false }
        val prior = playback
        val liveProfile = prior?.source?.profile ?: rawFrame?.profile ?: camera.status.value.profile
        playback = null; prior?.source?.close()
        clearBaseline()
        clearFrame()
        resetFrameDerivedState()
        if (liveProfile == null || liveProfile.id != source.profile.id || liveProfile.width != source.profile.width || liveProfile.height != source.profile.height) clearMeasurementsForSwap()
        val p = source.profile
        if (p.id != settings.activeCameraId) settings.activateCamera(p.id, p.isSimulated) // per-camera calibration / environment follow the file
        playback = PlaybackSession(source)
        lastPlaybackTickMs = -1L
        DiagnosticLogger.i("Playback", "Opened ${source.name}: ${p.displayName} ${p.width}x${p.height}, ${source.frameCount} frame(s)")
        return true
    }

    /** Leaves playback and resumes the live flow: the next camera frame (or Demo) builds a fresh image, span and history. */
    fun exitPlayback() {
        val pb = playback ?: return
        playback = null; pb.source.close()
        val live = camera.status.value.profile
        clearFrame()
        resetFrameDerivedState()
        if (live == null || live.id != pb.source.profile.id || live.width != pb.source.profile.width || live.height != pb.source.profile.height) clearMeasurementsForSwap()
        live?.let { scope.launch { adoptLiveCamera(it) } }
        DiagnosticLogger.i("Playback", "Closed ${pb.source.name}; live view resumed")
    }

    private fun resetFrameDerivedState() {
        denoiser.reset(); histogram.reset(); roiCache.clear(); lineCache.clear(); measurementEpoch.bump()
        spanInit = false; nucActive = false; alarmHigh = false; alarmLow = false
    }
    private fun clearMeasurementsForSwap() { spots = com.openir.core.SpotSet(); roi = null; clearLine(reason = null) } // coordinates belong to the other sensor

    /** Per-tick playback driver (called by the frame pump, replacing live polling while a file is open): advances time, loads the frame to show off the UI thread. */
    suspend fun pumpPlayback(nowMs: Long) {
        val pb = playback ?: return
        val dt = if (lastPlaybackTickMs < 0) 0 else nowMs - lastPlaybackTickMs
        lastPlaybackTickMs = nowMs
        pb.transport.advance(dt)
        pb.sync()
        val target = pb.transport.index
        if (target == pb.shownIndex) return
        val f = try { withContext(Dispatchers.IO) { pb.source.frameAt(target) } }
        catch (e: Exception) { if (playback === pb) { toast = com.openir.platform.FriendlyMessages.playbackStopped(e.message); exitPlayback() }; return }
        if (playback !== pb) return // closed or replaced while the read was in flight
        val snap = pb.takeSnap(target)
        pb.shownIndex = target
        showPlaybackFrame(f, nowMs, snap)
    }

    private fun showPlaybackFrame(f: ThermalFrame, nowMs: Long, snapSpan: Boolean) {
        frameOrientation = settings.orientation
        lastFrameMs = nowMs
        rawFrame = f
        present(f, f, 1, nowMs, live = false, snapSpan = snapSpan)
    }

    fun start() = camera.start(scope)
    fun stop() { stopRecording(); stopCsvLog(null); camera.stop() }

    fun celsius(raw: Int): Double {
        val f = frame ?: return 0.0
        return Radiometry(settings.calibration(f.profile.id, f.gain), settings.environment).celsius(f.profile, f.gain, raw)
    }

    /** Like [celsius] but with S1's own emissivity. */
    fun spotCelsius(raw: Int): Double {
        val f = frame ?: return 0.0
        return Radiometry(settings.calibration(f.profile.id, f.gain), settings.environment.copy(emissivity = spotEmissivity)).celsius(f.profile, f.gain, raw)
    }

    /** Factory radiometry + emissivity/environment compensation, but no user calibration (input to the wizard). */
    fun uncalibratedCelsius(raw: Int): Double {
        val f = frame ?: return 0.0
        return Radiometry(Calibration(), settings.environment).celsius(f.profile, f.gain, raw)
    }

    /** 3x3 mean raw around spot S1 (or the image centre when no S1), read from the native matrix. Null without a frame. */
    fun spotRaw(): Int? {
        val f = rawFrame ?: return null
        val w = f.profile.width; val h = f.profile.height
        val cx = if (settings.userSpotX >= 0) settings.userSpotX else w / 2
        val cy = if (settings.userSpotX >= 0) settings.userSpotY else h / 2
        var sum = 0L; var n = 0
        for (y in (cy - 1).coerceAtLeast(0)..(cy + 1).coerceAtMost(h - 1)) for (x in (cx - 1).coerceAtLeast(0)..(cx + 1).coerceAtMost(w - 1)) { sum += f.raw[y * w + x]; n++ }
        return (sum / n).toInt()
    }

    /** True while any non-factory calibration / emissivity / environment value is in effect. */
    val customCorrectionActive: Boolean get() = (frame?.profile ?: camera.status.value.profile)?.let { settings.hasCustomCorrection(it.id) } ?: !settings.environment.isDefault

    /** Called from the UI frame pump when a *new* genuine frame is available. */
    fun consume(incoming: ThermalFrame, nowMs: Long) {
        if (playback != null) return // reviewing a file: live frames never reach the pipeline (the pump also drains them), see enterPlayback
        // Orientation (rotate / mirror) is applied once to the raw matrix: lossless, and every downstream consumer
        // (markers, snapshots, video, 3D, clicks) then agrees on orientation. A 90 / 270 turn swaps width and height.
        val o = settings.orientation
        frameOrientation = o
        val raw = if (o.isIdentity) incoming else ThermalFrame(
            if (o.swapsAxes) orientedProfiles.getOrPut(incoming.profile.id) { incoming.profile.transposed() } else incoming.profile,
            incoming.gain, o.apply(incoming.raw, incoming.profile.width, incoming.profile.height), incoming.serial,
        )
        rawFrame?.profile?.let { prev -> if (prev.id != raw.profile.id) onCameraChanged(prev, raw.profile) }
        // A NUC pause or gain change invalidates the averaging history (no ghosting across the shutter).
        if (nowMs - lastFrameMs > 150 || rawFrame?.gain != raw.gain) denoiser.reset()
        lastFrameMs = nowMs
        rawFrame = raw
        val logNow = OpenIrLogger.clock()
        lastFrameAtMs = logNow // streaming heartbeat for the subject sequence: every source (camera or Demo) delivers frames through here
        feedStepStats(raw, logNow)
        val depth = settings.denoise.frames
        val f = if (depth > 1) ThermalFrame(raw.profile, raw.gain, denoiser.filter(raw.raw, depth), raw.serial) else raw
        present(raw, f, depth, nowMs, live = true, snapSpan = false)
    }

    /**
     * The shared analysis / colour pipeline for one frame: live ([consume]) and playback ([showPlaybackFrame]) both end here, so spots, ROI,
     * line profile, histogram, isotherm, alarms, span, palette and unit behave identically on a recorded frame. The live-only side effects
     * (CSV rows, feature log summaries, recording, alarm sound) run only when [live]. [snapSpan] restarts the auto-span smoothing (after a seek).
     */
    private fun present(raw: ThermalFrame, f: ThermalFrame, depth: Int, nowMs: Long, live: Boolean, snapSpan: Boolean) {
        if (snapSpan) spanInit = false
        val spot = if (settings.userSpotX >= 0) settings.userSpotX to settings.userSpotY else null
        val a = Analyzer.analyze(f, spot)
        frame = f // span maths below converts raw <-> Celsius through the new frame
        if (settings.spanManual) {
            applyManualSpan()
        } else if (!settings.spanLocked) {
            if (!spanInit) { smoothLo = a.min.raw.toDouble(); smoothHi = a.max.raw.toDouble(); spanInit = true }
            else { smoothLo += (a.min.raw - smoothLo) * 0.15; smoothHi += (a.max.raw - smoothHi) * 0.15 }
            var lo = smoothLo.toInt(); var hi = smoothHi.toInt()
            if (hi - lo < 1) hi = lo + 1
            val floor = settings.minAutoSpanC
            if (floor > 0f) {
                // Floor is defined in Celsius; expand symmetrically about the midpoint, then map back to raw counts.
                val cLo = celsius(lo).toFloat(); val cHi = celsius(hi).toFloat()
                val (dLo, dHi) = AutoSpan.displayBounds(cLo, cHi, floor, locked = false)
                if (dLo != cLo || dHi != cHi) { lo = rawForCelsius(dLo.toDouble()); hi = rawForCelsius(dHi.toDouble()) }
            }
            spanLo = lo; spanHi = hi
        }
        frame = f; analysis = a
        if (settings.showHistogram) histogram.submit(f.raw, f.profile.id, f.gain, f.serial, depth, a.min.raw, a.max.raw, spanLo, spanHi)
        updateAlarm(a, nowMs, sound = live)
        if (live) { logFeatureSummaries(nowMs); feedCsv(a, nowMs) }
        render()
        if (live) recording?.let { feedRecording(it, raw, a, nowMs) }
    }

    /**
     * A different camera model is now streaming (plug / unplug / swap / Demo toggle): drop everything that is tied to the
     * old sensor geometry so nothing is drawn or measured against stale dimensions. The image / ARGB buffers re-allocate
     * on the next [render] because they are sized from the new profile.
     */
    private fun onCameraChanged(old: com.openir.device.CameraDeviceProfile, new: com.openir.device.CameraDeviceProfile) {
        DiagnosticLogger.i("Camera", "Active camera changed: ${old.displayName} ${old.width}x${old.height} -> ${new.displayName} ${new.width}x${new.height}" + if (line != null) " (line probe cleared)" else "")
        denoiser.reset(); spanInit = false; nucActive = false; histogram.reset(); clearBaseline(); measurementEpoch.bump()
        spots = com.openir.core.SpotSet(); roi = null; clearLine(reason = null) // camera-bound: coordinates belong to the old sensor
        if (old.width != new.width || old.height != new.height) {
            // Keep S1 on the same relative position of the (new) sensor; the normalised customSpot needs no change.
            if (settings.userSpotX >= 0) setUserSpot(
                (settings.userSpotX * new.width / old.width).coerceIn(0, new.width - 1),
                (settings.userSpotY * new.height / old.height).coerceIn(0, new.height - 1),
            )
        }
        if (recording != null) stopRecording() // an MP4 / .oirs stream has one fixed resolution
        // A different camera model cannot continue another model's gain plan: keep the partial data, end the subject.
        if (sequence.running) abortSequence(sequence.abort("camera changed to ${new.displayName}"), frame)
    }

    private fun updateAlarm(a: FrameAnalysis, nowMs: Long, sound: Boolean = true) {
        val s = settings
        val rising = alarm.update(
            celsius(a.max.raw), celsius(a.min.raw),
            if (s.alarmHighEnabled) s.alarmHighC else null, if (s.alarmLowEnabled) s.alarmLowC else null,
        )
        alarmHigh = alarm.highActive; alarmLow = alarm.lowActive
        if (sound && s.alarmSound && (alarmHigh || alarmLow) && (rising || nowMs - lastAlertMs > ALERT_REPEAT_MS)) {
            lastAlertMs = nowMs; services.alertSound?.invoke()
        }
    }

    private fun feedCsv(a: FrameAnalysis, nowMs: Long) {
        val log = csvLogger ?: return // not logging: nothing below runs
        csvElapsedMs = nowMs - csvStartMs
        if (!log.due(nowMs)) return // between rows: no timestamp string, no Celsius conversions
        val env = settings.environment
        val t = kotlinx.datetime.Clock.System.now()
        if (log.offer(nowMs, t.toString(), CsvSample(celsius(a.center.raw), celsius(a.max.raw), celsius(a.min.raw), env.emissivity))) csvSamples = log.samples
        csvStats?.let { val lost = it.dropped + it.failures; if (lost > csvDropsReported) { csvDropsReported = lost; com.openir.diag.FeatureDiagnostics.csvWriteLosses(it.failures, it.dropped) } }
    }

    /** Toggles live CSV temperature logging (Log CSV button). */
    /** Logging-only subject brackets for a manual log capture (never touches the camera). */
    private val subjectMarker = com.openir.diag.SubjectMarker()
    /** True while the HUD Start / End Subject control shows its "End" state. */
    var subjectActive by mutableStateOf(false); private set
    var subjectNumber by mutableStateOf(0); private set
    /**
     * Start / End Subject. On a camera that declares gain switching, a start runs the whole plan (High, Low, High, Low, 90 s each) on its own
     * and ends the subject when the last step completes; a tap while it runs needs a second tap to stop it (partial data is kept and logged).
     * Without gain switching the subject is a single manual step ended by the next tap, as before.
     */
    fun tapSubject() {
        val f = frame
        val now = OpenIrLogger.clock()
        if (sequence.running) {
            if (sequence.requestAbort(now)) abortSequence(sequence.abort("stopped by user"), f)
            return
        }
        // A tap right after a sequence ended is ignored briefly, so the second tap of a stop request cannot start the next subject by accident.
        if (sequenceEndedAt?.let { now - it < com.openir.diag.GainSequenceRunner.START_LOCKOUT_MS } == true || subjectMarker.isDebounced()) return
        subjectMarker.simulated = simulatedSource
        val wasActive = subjectMarker.active
        if (wasActive) { finishStepStats(now); logGainComparison(subjectNumber) } // before the END line so they land inside the subject
        subjectMarker.tap(f?.serial, f?.gain?.name, scene = sceneSummary(f))
        subjectActive = subjectMarker.active; subjectNumber = subjectMarker.number
        if (subjectActive && !wasActive) {
            // A new subject always opens with the 90 s High Gain step; command it only when the camera declares gain switching.
            // commandGain (not setGain) so this opening command does not create / open a throwaway step before begin() below.
            val canSwitch = camera.status.value.profile?.capabilities?.gainSwitching == true
            val commanded = canSwitch && !settings.gainHigh
            if (commanded) commandGain(true)
            val stepStart = OpenIrLogger.clock()
            sequence.reset(); sequenceEndedAt = null; gainSteps.begin(settings.gainHigh, stepStart); gainStepsVersion++; stepResults.clear()
            openStepStats(settings.gainHigh, stepStart)
            if (canSwitch) { sequence.start(stepStart); if (commanded) gainSwitchTarget = GainMode.HIGH }
        } else if (!subjectActive && wasActive) { gainSteps.clear(); gainStepsVersion++ }
    }

    /** True while the active source is Demo Mode (a simulated profile): its Subject / GainStep output is tagged so it is never read as hardware data. */
    private val simulatedSource: Boolean get() = (rawFrame?.profile ?: camera.status.value.profile)?.isSimulated == true

    /** The automatic 4-step plan for the active subject (display + timing only; the gain command itself goes through [commandGain]). */
    internal val sequence = com.openir.diag.GainSequenceRunner()
    /** Gain a pending switch is waiting for; cleared by the first frame that carries it (drives the "Switching gain…" line). */
    private var gainSwitchTarget: GainMode? = null
    /** When the last sequence completed or was stopped (start-tap lockout, see [tapSubject]). */
    private var sequenceEndedAt: Long? = null
    /** [OpenIrLogger.clock] time of the newest delivered frame (null before the first); the sequence's streaming check reads this, not the status label. */
    private var lastFrameAtMs: Long? = null
    /** HUD snapshot of the sequence at [nowMs]. */
    internal fun sequenceHud(nowMs: Long): SequenceHud = SequenceHud(
        sequence.phase, sequence.stepNumber, sequence.totalSteps, if (sequence.stepHigh) "High Gain" else "Low Gain",
        sequence.secondsLeft(nowMs), sequence.abortArmed(nowMs), gainSwitchTarget != null && sequence.running,
    )

    /**
     * Advances the automatic sequence; call ~10x per second while the app is in the foreground. Switches gain at each 90 s boundary,
     * ends the subject after the last step, and aborts (keeping the partial data) if the camera stays away. A no-op unless a sequence runs.
     */
    fun tickSubjectSequence() {
        if (!sequence.running) return
        val now = OpenIrLogger.clock()
        if (!OpenIrLogger.captureState.value.active) { abortSequence(sequence.abort("log capture ended"), frame); return }
        when (val e = sequence.tick(now, com.openir.diag.GainSequenceRunner.cameraStreaming(lastFrameAtMs, now))) {
            com.openir.diag.GainSequenceRunner.Event.None -> {}
            is com.openir.diag.GainSequenceRunner.Event.Advance -> {
                finishStepStats(now); gainSteps.switchTo(e.high, now); gainStepsVersion++
                openStepStats(e.high, now)
                OpenIrLogger.i(com.openir.diag.SubjectMarker.TAG, "Sequence step ${e.stepNumber}/${sequence.totalSteps}: switching to ${if (e.high) "High Gain" else "Low Gain"} [Subject #$subjectNumber]${com.openir.diag.SimulatedData.note(simulatedSource)}")
                commandGain(e.high)
            }
            com.openir.diag.GainSequenceRunner.Event.Complete -> completeSequence(now)
            is com.openir.diag.GainSequenceRunner.Event.Abort -> abortSequence(e, frame)
        }
    }

    /** The last step ran its full duration: log its stats and the gain comparison, then end the subject (not auto-closed: it finished its plan). */
    private fun completeSequence(now: Long) {
        val f = frame
        finishStepStats(now); logGainComparison(subjectNumber)
        subjectMarker.simulated = simulatedSource
        subjectMarker.close(f?.serial, f?.gain?.name, autoClosed = false, scene = listOfNotNull(sceneSummary(f), "sequence=complete steps=${sequence.totalSteps}/${sequence.totalSteps}").joinToString(" "))
        subjectActive = false; gainSwitchTarget = null; sequenceEndedAt = now
        OpenIrLogger.i(com.openir.diag.SubjectMarker.TAG, "Subject #$subjectNumber sequence complete (${sequence.totalSteps}/${sequence.totalSteps}): safe to start Subject #${subjectNumber + 1}${com.openir.diag.SimulatedData.note(simulatedSource)}", com.openir.diag.LogMeta.of(frameSerial = f?.serial, gainMode = f?.gain?.name))
    }

    /**
     * Stops a running sequence but keeps what was measured: the open step is logged as ended early (marked `*` in the gain comparison)
     * and the subject is closed with autoClosed=true plus `Sequence aborted at step k/N`.
     */
    private fun abortSequence(e: com.openir.diag.GainSequenceRunner.Event.Abort, f: ThermalFrame?) {
        val now = OpenIrLogger.clock()
        finishStepStats(now); logGainComparison(subjectNumber)
        val note = "Sequence aborted at step ${e.stepNumber}/${sequence.totalSteps} (${e.reason})"
        subjectMarker.simulated = simulatedSource
        subjectMarker.close(f?.serial, f?.gain?.name, autoClosed = true, scene = listOfNotNull(sceneSummary(f), note).joinToString(" "))
        subjectActive = false; gainSwitchTarget = null; sequenceEndedAt = now
        gainSteps.stop(now); gainStepsVersion++
        OpenIrLogger.i(com.openir.diag.SubjectMarker.TAG, "$note [Subject #$subjectNumber]${com.openir.diag.SimulatedData.note(simulatedSource)}: partial data kept", com.openir.diag.LogMeta.of(frameSerial = f?.serial, gainMode = f?.gain?.name))
    }
    /** Raw min / mean / max of the displayed frame (aggregates only, no pixels) so each subject marker carries its scene. */
    private fun sceneSummary(f: ThermalFrame?): String? {
        val r = f?.raw ?: return null
        if (r.isEmpty()) return null
        var lo = Int.MAX_VALUE; var hi = Int.MIN_VALUE; var sum = 0L
        for (v in r) { if (v < lo) lo = v; if (v > hi) hi = v; sum += v }
        return "scene raw min=$lo mean=${sum / r.size} max=$hi"
    }
    /** [OpenIrLogger.clock] time of the last gain toggle during an active capture (drives the HUD 90 s countdown); null when idle / not logging. */
    internal val gainSteps = GainStepLog()
    private var stepStats: com.openir.diag.GainStepStats? = null
    private val repeatDetector = com.openir.diag.RepeatedFrameDetector()
    private val stepResults = mutableListOf<com.openir.diag.GainStepResult>()
    /** Subject-end line comparing the settled means of its gain steps (aggregates only); clears the collected results. */
    private fun logGainComparison(subject: Int) {
        val results = stepResults.toList(); stepResults.clear()
        runCatching { com.openir.diag.gainComparisonLine(subject, results, simulatedSource) }.getOrNull()?.let { OpenIrLogger.i("GainStep", it) }
    }
    /** Opens statistics for the newest gain step (read-only aggregates, logged when the step ends). */
    private fun openStepStats(high: Boolean, nowMs: Long) = runCatching {
        repeatDetector.reset()
        stepStats = com.openir.diag.GainStepStats(gainSteps.steps.size.coerceAtLeast(1), if (high) "High Gain" else "Low Gain", if (high) GainMode.HIGH.name else GainMode.LOW.name, nowMs, subjectNumber, fps = rawFrame?.profile?.nativeFps ?: 0, simulated = simulatedSource)
    }.let { }
    /** Logs the open step's summary line (once) and forgets it. */
    private fun finishStepStats(nowMs: Long) {
        val st = stepStats ?: return
        stepStats = null
        runCatching { st.finish(nowMs) }.getOrNull()?.also { st.result?.let { r -> stepResults.add(r) } }?.let { OpenIrLogger.i("GainStep", it, com.openir.diag.LogMeta.of(frameSerial = st.lastSerial, gainMode = if (st.gainLabel == "High Gain") GainMode.HIGH.name else GainMode.LOW.name)) }
    }
    private fun feedStepStats(raw: ThermalFrame, nowMs: Long) {
        if (gainSwitchTarget == raw.gain) gainSwitchTarget = null
        val st = stepStats ?: return
        if (!OpenIrLogger.captureState.value.active) { stepStats = null; return }
        // Diagnostics must never disturb the live pipeline: any failure here drops the step's statistics and nothing else.
        val done = runCatching {
            val agg = com.openir.diag.FrameAggregate.of(raw.raw, raw.celsius) ?: return
            st.add(nowMs, raw.serial, raw.gain.name, agg, nucActive = raw.hardware?.nucPhase?.let { it != com.openir.device.NucPhase.IDLE } == true, repeatedFrame = repeatDetector.isRepeat(agg))
        }.getOrElse { stepStats = null; false }
        if (done) finishStepStats(nowMs)
    }
    /** Bumped whenever [gainSteps] changes so Compose re-reads it. */
    var gainStepsVersion by mutableStateOf(0); private set
    /** HUD mode chosen on the Debug Logs screen (persisted). */
    val selectedHudMode: HudMode get() = if (settings.diagnosticHud) HudMode.DIAGNOSTIC else HudMode.STANDARD
    /** HUD mode snapshotted when the current log started; null when no log session is running. */
    var sessionHudMode: HudMode? by mutableStateOf(null); private set
    /** HUD actually shown: the session snapshot while a log runs, otherwise the selection. */
    val activeHudMode: HudMode get() = if (OpenIrLogger.captureState.value.active) sessionHudMode ?: selectedHudMode else selectedHudMode
    /** Selects a HUD. Refused (returns false) while a log session is active; never touches logging itself. */
    fun setHudMode(mode: HudMode): Boolean {
        val logActive = OpenIrLogger.captureState.value.active
        if (selectHudMode(selectedHudMode, mode, logActive) != mode) return false
        settings.diagnosticHud = mode == HudMode.DIAGNOSTIC
        return true
    }
    fun startLogCapture(header: List<String>): Boolean {
        val ok = OpenIrLogger.startCapture(header)
        if (ok) sessionHudMode = selectedHudMode
        if (ok) logOptimizationSummary("Start Log baseline")
        if (ok) { stepStats = null; stepResults.clear(); subjectMarker.reset(); sequence.reset(); gainSwitchTarget = null; sequenceEndedAt = null; subjectActive = false; subjectNumber = 0; gainSteps.clear(); gainStepsVersion++ }
        return ok
    }
    /** Ends the capture; an open subject is closed first (autoClosed=true) so its END lands inside the capture. */
    fun endLogCapture() {
        logOptimizationSummary("End Log totals")
        val f = frame
        finishStepStats(OpenIrLogger.clock())
        if (subjectActive) logGainComparison(subjectNumber)
        val abortNote = if (sequence.running) "Sequence aborted at step ${sequence.stepNumber}/${sequence.totalSteps} (log ended)" else null
        subjectMarker.simulated = simulatedSource
        subjectMarker.close(f?.serial, f?.gain?.name, scene = listOfNotNull(sceneSummary(f), abortNote).joinToString(" ").ifEmpty { null })
        if (sequence.running) sequence.abort("log ended")
        sequence.reset(); gainSwitchTarget = null; sequenceEndedAt = null
        subjectActive = false
        gainSteps.clear(); gainStepsVersion++
        OpenIrLogger.endCapture()
        sessionHudMode = null
    }
    /** End Log from any entry point: freezes the capture (kept staged in [OpenIrLogger.pendingCapture]) and goes straight to the Describe a Log screen. */
    fun endLogAndDescribe() {
        endLogCapture()
        if (OpenIrLogger.pendingCapture.value != null) screen = Screen.DESCRIBE_LOG
    }

    fun toggleCsvLog() { if (csvLogging) stopCsvLog("stopped") else startCsvLog() }

    fun startCsvLog() {
        if (csvLogging || csvStarting || playback != null) return
        val f = rawFrame ?: run { toast = com.openir.platform.FriendlyMessages.NO_PICTURE_YET; return }
        csvStarting = true
        scope.launch {
            try {
                val t = kotlinx.datetime.Clock.System.now().toLocalDateTime(kotlinx.datetime.TimeZone.currentSystemDefault())
                val name = TemperatureCsvLogger.fileName(t.year, t.monthNumber, t.dayOfMonth, t.hour, t.minute, t.second)
                val out = services.storage.openOutput(settings.photoFolder, FileKind.CSV, name, "text/csv")
                    ?: run { toast = com.openir.platform.FriendlyMessages.SAVE_FOLDER_UNAVAILABLE; return@launch }
                // The file is written by a background worker (IO dispatcher): the frame pump only queues bytes, so slow storage can't stall it.
                val sink = com.openir.core.AsyncCsvSink(object : com.openir.core.CsvSink {
                    override fun write(bytes: ByteArray) { out.write(bytes) } // a failure is counted by the sink
                    override fun finish() = out.finish()
                }, scope)
                csvStats = sink.stats; csvDropsReported = 0L; csvSink = sink
                csvFileName = name; csvCameraId = f.profile.id; csvStartMs = lastFrameMs; csvSamples = 0; csvElapsedMs = 0
                csvLogger = TemperatureCsvLogger(sink, settings.unit, settings.csvRate.ms, startMs = csvStartMs)
                csvLogging = true
            } finally { csvStarting = false }
        }
    }

    /** Flushes and closes the CSV (manual stop, camera disconnect, app backgrounded or closing). [why] null = silent. */
    fun stopCsvLog(why: String?) {
        val log = csvLogger ?: return
        csvLogger = null; csvLogging = false; csvCameraId = null
        log.stop()
        val sink = csvSink; csvSink = null
        val name = csvFileName; csvFileName = null
        val samples = log.samples
        if (sink == null) { if (why != null && name != null) { toast = "Saved $CSV_DIR/$name ($samples samples)"; filesVersion++ }; return }
        scope.launch {
            sink.awaitFinished() // the final numbers include the last writes, so the message below can be exact
            val st = sink.stats
            val lost = st.failures + st.dropped
            if (lost > 0) com.openir.diag.FeatureDiagnostics.csvWriteLosses(st.failures, st.dropped)
            if (OpenIrLogger.isLoggable(com.openir.diag.LogLevel.DEBUG)) OpenIrLogger.d("Perf", com.openir.diag.FeatureDiagnostics.csvSummaryText(st) + " (log closed)${com.openir.diag.SimulatedData.note(simulatedSource)}")
            if (why != null && name != null) {
                toast = if (lost > 0) com.openir.platform.FriendlyMessages.csvSavedWithLosses("$CSV_DIR/$name", samples, lost) else "Saved $CSV_DIR/$name ($samples samples)"
                filesVersion++
            }
        }
    }
    private var csvStarting = false

    private fun feedRecording(r: RecordingSession, raw: ThermalFrame, a: FrameAnalysis, nowMs: Long) {
        if (r.startMs < 0) r.startMs = nowMs
        val img = image ?: return
        val renderer = overlayRenderer
        val pixels = if (renderer != null) renderer(a, img) else (cleanArgb ?: argb).copyOf()
        r.offer(RecordingSession.Pending(pixels, renderer == null, (nowMs - r.startMs) * 1000, if (settings.recordRadiometric) raw.raw else null, raw.gain))
        recordElapsedMs = nowMs - r.startMs
    }

    /** Starts an H.264 MP4 (hardware accelerated where available), 1 encoded frame per genuine sensor frame. */
    fun startRecording(measurer: TextMeasurer, density: Density) {
        if (recording != null || recordStarting || playback != null) return
        val factory = services.videoEncoder ?: run { toast = com.openir.platform.FriendlyMessages.NO_VIDEO_SUPPORT; return }
        val f = rawFrame ?: run { toast = com.openir.platform.FriendlyMessages.NO_PICTURE_YET; return }
        if (orientationStale) { toast = com.openir.platform.FriendlyMessages.ORIENTATION_BUSY; return }
        recordStarting = true
        scope.launch {
            try {
                val s = settings; val prof = f.profile
                val up = 3
                val w = prof.width * up; val h = prof.height * up
                val plan = s.mediaExportPlan
                val overlays = plan.overlays
                val bar = plan.scaleBar
                val barW = if (bar) (w * 0.16f).toInt() and 1.inv() else 0
                val name = timestampName()
                val loc = s.photoFolder
                val video = services.storage.openOutput(loc, FileKind.VIDEO, "$name.mp4", "video/mp4")
                    ?: run { toast = com.openir.platform.FriendlyMessages.SAVE_FOLDER_UNAVAILABLE; return@launch }
                // One record per frame is small; batch them (1 MB or 2 s, whichever comes first, and on stop) instead of one disk write per frame.
                val rad = if (s.recordRadiometric) services.storage.openOutput(loc, FileKind.VIDEO_DATA, "$name.oirs", "application/octet-stream")?.let { com.openir.platform.BufferedStorageOutput(it) } else null
                // Microphone narration: ask for permission only now, and fall back to silent video if it is refused.
                val mic = services.microphone
                var wantAudio = false
                if (mic != null && s.recordAudio) {
                    wantAudio = mic.isGranted() || mic.request()
                    if (!wantAudio) toast = com.openir.platform.FriendlyMessages.MIC_DENIED
                }
                val enc = factory()
                try { enc.start(w + barW, h, prof.nativeFps, video) }
                catch (t: Throwable) { video.abort(); rad?.abort(); toast = com.openir.platform.FriendlyMessages.encoderFailed(t.message); return@launch }
                if (wantAudio && !runCatching { enc.enableAudio() }.getOrDefault(false)) toast = com.openir.platform.FriendlyMessages.MIC_UNAVAILABLE
                rad?.write(OirStream.header(prof))
                overlayRenderer = if (overlays) ({ a: FrameAnalysis, img: ImageBitmap -> renderSnapshot(this@OpenIrState, a, img, w, h, measurer, density, plan) }) else null
                recordElapsedMs = 0
                recordingFileName = "$name.mp4"
                recording = RecordingSession(enc, video, rad, prof.width, prof.height, up, scope)
                recordingCameraId = prof.id
            } finally { recordStarting = false }
        }
    }

    /**
     * Stops the recording and finishes its file. The finishing runs in [PlatformServices.finalizers], not in this screen's
     * scope, so closing the app or leaving the screen can't cancel it halfway (see [com.openir.platform.PendingFinalizers]).
     * [message] is put in front of the result toast for stops the user didn't ask for (the app going to the background).
     */
    fun stopRecording(message: String? = null) {
        val r = recording ?: return
        recording = null; overlayRenderer = null; recordingCameraId = null
        val saved = recordingFileName
        val result = services.finalizers.launch { r.finish() }
        scope.launch {
            val text = result.await()
            toast = if (message != null) "$message $text" else text // a stop the user didn't ask for says why first
            filesVersion++
            if (settings.promptRename && saved != null) promptRenameFor(saved)
        }
    }

    /** Opens the Rename / Tag dialog for a just-saved capture (used by "Prompt to name after capture"). */
    suspend fun promptRenameFor(fileName: String) {
        val s = settings
        services.storage.listCaptures(s.photoFolder).firstOrNull { it.name == fileName }?.let { renameTarget = it }
    }

    fun toggleRecording(measurer: TextMeasurer, density: Density) { if (recording != null) stopRecording() else startRecording(measurer, density) }

    /**
     * Changes the display orientation of the active camera (saved per camera model) and carries S1 / S2 along so they stay on the
     * same physical spot. An MP4 has one fixed resolution, so an active recording is stopped.
     */
    fun setOrientation(new: com.openir.core.Orientation) {
        if (playback != null) { toast = "Recorded frames keep the orientation they were saved in."; return }
        val old = settings.orientation
        if (old == new) return
        clearBaseline() // the saved picture would no longer line up with the turned / mirrored one
        val p = rawFrame?.profile
        fun remap(o: androidx.compose.ui.geometry.Offset?) = o?.let { old.remapNormalized(it.x, it.y, new).let { (x, y) -> androidx.compose.ui.geometry.Offset(x, y) } }
        customSpot = remap(customSpot); customSpot2 = remap(customSpot2)
        if (line != null) com.openir.diag.FeatureDiagnostics.lineRemapped()
        line = line?.remapped(old, new) // both endpoints follow the same physical line; the cursor fraction is orientation-independent
        if (p != null && settings.userSpotX >= 0) {
            val (nw, nh) = if (old.swapsAxes) p.height to p.width else p.width to p.height
            val (x, y) = old.remapPixel(settings.userSpotX.coerceIn(0, p.width - 1), settings.userSpotY.coerceIn(0, p.height - 1), nw, nh, new)
            setUserSpot(x, y)
        }
        measurementEpoch.bump() // positions and dimensions change meaning: no earlier ROI result may be shown
        settings.setOrientation(new)
        denoiser.reset(); spanInit = false
        if (recording != null) { stopRecording(); toast = "Recording stopped because the picture was rotated—a video keeps one orientation." }
    }

    /** True in High Gain when the hottest pixel is within ~10 degC of the High Gain ceiling (~150 degC). */
    val highTempHint: Boolean get() {
        if (playback != null) return false
        val a = analysis ?: return false
        val f = a.frame
        if (f.gain != GainMode.HIGH || !f.profile.capabilities.gainSwitching) return false
        return f.profile.rawToCelsius(a.max.raw, f.gain) >= f.profile.rangeCelsius(GainMode.HIGH).endInclusive - 10.0
    }

    /** Lock Span is "on" for both a frozen auto-range and a manual span. */
    val spanLockActive: Boolean get() = settings.spanLocked || settings.spanManual

    /** Tapping while locked (frozen or manual) returns to auto-ranging; otherwise freezes the current range. */
    fun toggleSpanLock() {
        if (spanLockActive) { settings.spanManual = false; settings.spanLocked = false; spanInit = false }
        else settings.spanLocked = true
        if (frame != null) render()
    }

    /** The one place Lock Span is set from a switch (Settings): same effect as the HUD button, only when the state actually changes. */
    fun setSpanLockActive(on: Boolean) { if (on != spanLockActive) toggleSpanLock() }

    /** Returns to auto-ranging (no-op when already auto). */
    fun toggleSpanLockOff() { if (spanLockActive) toggleSpanLock() }

    /** Current colour-bar span as Celsius bounds (shown in the dialog, in the active unit). */
    fun currentSpanBounds(): SpanBounds =
        if (settings.spanManual) SpanBounds(settings.spanMinC, settings.spanMaxC) else SpanBounds(celsius(spanLo), celsius(spanHi))

    /**
     * Drags one colour-bar endpoint by [deltaC] (difference, Celsius). Dragging in Auto or frozen mode first adopts the
     * current span, then engages the manual lock; the other endpoint stays put. Returns false if nothing could change.
     */
    fun dragSpanEndpoint(maxEnd: Boolean, deltaC: Double): Boolean = if (baselineActive) false else
        applyManualSpan(currentSpanBounds().dragged(maxEnd, deltaC, com.openir.core.SpanBounds.minSpreadC(settings.unit)))

    /** Locks the span to exact Celsius bounds (validate with [SpanBounds.fromUnit] first). False when min >= max. */
    fun applyManualSpan(b: SpanBounds): Boolean {
        if (!(b.maxC > b.minC)) return false
        settings.spanMinC = b.minC; settings.spanMaxC = b.maxC; settings.spanManual = true; settings.spanLocked = true
        applyManualSpan(); if (frame != null) render()
        return true
    }

    /** Maps the manual Celsius bounds onto raw counts for the current frame (calibration / emissivity aware). */
    private fun applyManualSpan() {
        if (frame == null) return
        val lo = rawForCelsius(settings.spanMinC); val hi = rawForCelsius(settings.spanMaxC)
        spanLo = lo; spanHi = if (hi > lo) hi else lo + 1
    }

    /** Smallest raw count whose displayed Celsius is >= [c] (celsius() is monotonic in raw). */
    private fun rawForCelsius(c: Double): Int {
        var a = 0; var b = 65535
        while (a < b) { val m = (a + b) ushr 1; if (celsius(m) >= c) b = m else a = m + 1 }
        return a
    }

    // --- Baseline ΔT view (key B): colors the image by change since a captured moment; measurements stay absolute. ---
    private var baselineC: FloatArray? = null
    private var baselineProfileId: String? = null
    private var baselineDiff = FloatArray(0)
    /** Smoothed half-range (°C) of the ΔT color scale; 0 until the first frame after capture. */
    var baselineHalfC by mutableStateOf(0f); private set
    var baselineActive by mutableStateOf(false); private set

    /** Reused per-frame scratch for the calibrated °C of the live frame; sized with [baselineDiff] and reallocated only when the sensor size changes. */
    private var nowC = FloatArray(0)

    /** Writes the per-pixel calibrated °C of [f] into [out] (same maths as every readout, one Radiometry per frame). No per-pixel or per-frame array allocation. */
    private fun calibratedCelsius(f: ThermalFrame, out: FloatArray) {
        val r = Radiometry(settings.calibration(f.profile.id, f.gain), settings.environment)
        val raw = f.raw
        for (i in raw.indices) out[i] = r.celsius(f.profile, f.gain, raw[i]).toFloat()
    }

    /** Test hook: identities of the baseline buffers (captured, scratch, diff) so tests can prove they are reused across frames. */
    internal fun baselineBufferIdentities(): List<Any?> = listOf(baselineC, nowC, baselineDiff)

    /** Key B / HUD button: captures the current frame as the baseline, or clears it when one is active. Live view only. */
    fun toggleBaseline() {
        if (playback != null) return
        if (baselineActive) { clearBaseline(); toast = "ΔT baseline cleared. Showing normal temperature colors again."; if (frame != null) render(); return }
        val f = frame ?: run { toast = "No picture yet. Connect a camera or turn on Demo Mode, then press B to set a baseline."; return }
        baselineC = FloatArray(f.raw.size).also { calibratedCelsius(f, it) } // the one allocation, per capture (not per frame)
        baselineProfileId = f.profile.id; baselineHalfC = 0f; baselineActive = true
        toast = "ΔT baseline set. Colors now show change since now (warmer = hot end). Press B again to clear."
        render()
    }

    /** Drops the baseline (camera swap, rotate / mirror, opening a file, or the user toggled it off). */
    fun clearBaseline() { baselineC = null; baselineProfileId = null; baselineHalfC = 0f; baselineActive = false }

    /** Re-colourises the current frame (also called when palette / invert change). */
    fun render() {
        val f = frame ?: return
        val n = f.profile.pixelCount
        if (argb.size != n) argb = IntArray(n)
        Analyzer.colorize(f, spanLo, spanHi, settings.palette.table(settings.invertPalette), argb)
        val base = baselineC
        val deltaView = base != null && baselineProfileId == f.profile.id && base.size == n
        if (base != null && !deltaView) clearBaseline() // sensor geometry changed under it
        if (deltaView && base != null) {
            if (nowC.size != n) { nowC = FloatArray(n); baselineDiff = FloatArray(n) }
            calibratedCelsius(f, nowC)
            val peak = com.openir.core.BaselineDelta.diff(nowC, base, baselineDiff)
            baselineHalfC = com.openir.core.BaselineDelta.nextHalf(baselineHalfC, peak)
            com.openir.core.BaselineDelta.colorize(baselineDiff, baselineHalfC, settings.palette.table(settings.invertPalette), argb)
        }
        // Saved media follows includeOverlaysInMedia: keep an un-highlighted copy when overlays are to be left out of photos / videos.
        cleanArgb = if (settings.isothermEnabled && !settings.includeOverlaysInMedia) argb.copyOf() else null
        isothermCount = if (settings.isothermEnabled) com.openir.core.Isotherm.apply(
            f.raw, argb, settings.isothermMode, com.openir.core.Isotherm.cutRaw(settings.isothermMode, settings.isothermThresholdC, ::celsius), settings.isothermColor.argb,
        ) else 0
        image = com.openir.platform.argbToImageBitmap(f.profile.width, f.profile.height, argb)
        // Detail Enhancement (CPU): enhance a display-only copy of the (denoised) counts before colour mapping. Measurements,
        // isotherm thresholds and saved media keep using f.raw / argb.
        val shown = if (!deltaView && ddeMode == com.openir.settings.DdeMode.CPU && ddeStrength > 0f) {
            if (ddeRaw.size != n) { ddeRaw = IntArray(n); ddeArgb = IntArray(n) }
            cpuDetail.enhance(f.raw, f.profile.width, f.profile.height, spanLo, spanHi, ddeStrength, ddeRaw)
            Analyzer.colorize(ddeRaw, spanLo, spanHi, settings.palette.table(settings.invertPalette), ddeArgb)
            if (settings.isothermEnabled) com.openir.core.Isotherm.apply(
                f.raw, ddeArgb, settings.isothermMode, com.openir.core.Isotherm.cutRaw(settings.isothermMode, settings.isothermThresholdC, ::celsius), settings.isothermColor.argb,
            )
            displayImage = com.openir.platform.argbToImageBitmap(f.profile.width, f.profile.height, ddeArgb)
            ddeArgb
        } else { displayImage = null; argb }
        superResImage = if (superRes == com.openir.settings.SuperResMode.CPU) {
            val up = cpuSuperRes.upscale(shown, f.profile.width, f.profile.height) // reused buffer, no per-frame allocation
            com.openir.platform.argbToImageBitmap(cpuSuperRes.outWidth, cpuSuperRes.outHeight, up)
        } else null
    }
    /** Pixels currently painted by the isotherm (0 when off or nothing matches); drives the HUD badge. */
    var isothermCount by mutableStateOf(0); private set
    /** The palette-only frame (no isotherm paint) while saved media must be clean; null = use the displayed frame. */
    private var cleanArgb: IntArray? = null
    /** Frame image for saved photos: the displayed image, or the clean one when isotherm paint is an overlay excluded from media. */
    fun mediaImage(): ImageBitmap? {
        val c = cleanArgb ?: return image
        val f = frame ?: return image
        return com.openir.platform.argbToImageBitmap(f.profile.width, f.profile.height, c)
    }

    fun setGain(high: Boolean) {
        if (sequence.running) return // the automatic plan owns gain until the subject completes or is stopped
        // Only an actual HIGH <-> LOW toggle on a gain-switching camera while a log is recording (re)starts the countdown.
        // Rows exist only while a subject is active: the green Subject button starts the first one, gain toggles stack the rest.
        if (subjectActive && OpenIrLogger.captureState.value.active && high != settings.gainHigh && camera.status.value.profile?.capabilities?.gainSwitching == true) {
            val now = OpenIrLogger.clock()
            finishStepStats(now); gainSteps.switchTo(high, now); gainStepsVersion++
            openStepStats(high, now)
        }
        commandGain(high)
    }
    /** The one place a gain command leaves the UI: the existing capability-gated [CameraManager.setGain] (it refuses a camera without gain switching). */
    private fun commandGain(high: Boolean) {
        if (playback != null) return // hardware commands never leave the app while a file is under review
        settings.gainHigh = high
        gainSwitchTarget = if (sequence.running) (if (high) GainMode.HIGH else GainMode.LOW) else null
        scope.launch { camera.setGain(if (high) GainMode.HIGH else GainMode.LOW) }
    }
    fun triggerShutter() { if (playback != null) return; scope.launch { camera.triggerShutter() } }
    fun setUserSpot(x: Int, y: Int) { settings.userSpotX = x; settings.userSpotY = y }
    /** The one place Spots turns on or off (HUD button and Settings switch): turning it off also clears every placed spot, box, and line. */
    fun setSpotsEnabled(on: Boolean) { settings.showSpots = on; if (!on) clearAllMeasurements() }
    /** Off, Spot, or Line: the one measuring mode shared by the HUD Spot / Line buttons and the Settings row. */
    val measureMode: com.openir.core.MeasureMode get() = com.openir.core.MeasureMode.of(settings.showSpots, measureTool, settings.spot2Enabled)
    /** Sets the measuring mode. Off clears every spot, box, and line; Spot and Line keep what is already placed. Line is refused in the legacy S2 flow. */
    fun setMeasureMode(mode: com.openir.core.MeasureMode) {
        when (mode) {
            com.openir.core.MeasureMode.OFF -> setSpotsEnabled(false)
            com.openir.core.MeasureMode.SPOT -> { measureTool = com.openir.core.MeasureTool.SPOT; settings.showSpots = true }
            com.openir.core.MeasureMode.LINE -> if (!settings.spot2Enabled) { measureTool = com.openir.core.MeasureTool.LINE; settings.showSpots = true }
        }
    }
    /** A tap on the HUD Spot or Line button: the lit one turns measuring off, the other one switches to it. */
    fun tapMeasureButton(button: com.openir.core.MeasureMode) = setMeasureMode(com.openir.core.MeasureMode.afterTap(measureMode, button))
    fun clearUserSpot() { settings.userSpotX = -1; settings.userSpotY = -1 }
    fun nextPalette() {
        settings.palette = com.openir.core.PaletteCycle.next(settings.palette, settings.paletteFavorites); render()
    }
}

private const val ALERT_REPEAT_MS = 5_000L

enum class SurfaceTarget { GLOBAL, SPOT }
