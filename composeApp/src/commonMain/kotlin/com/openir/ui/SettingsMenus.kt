package com.openir.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openir.core.DetailEnhance
import com.openir.core.Palette
import com.openir.core.PaletteGroup
import com.openir.platform.FileKind
import com.openir.settings.AppSettings
import com.openir.settings.HudTimeout
import com.openir.settings.ScalingMode
import com.openir.settings.DdeMode
import com.openir.settings.SuperResMode
import com.openir.settings.ddeSummary
import com.openir.settings.superResSummary
import com.openir.settings.ThemeMode

// ---- Root-menu summaries (pure, so they are unit-tested) -------------------------------------------------------

private fun onOff(b: Boolean) = if (b) "on" else "off"

/** One-line summary under the "Display & GPU" row. */
fun displaySummary(s: AppSettings, effectiveSuperRes: SuperResMode, frameWidth: Int? = null, frameHeight: Int? = null, dde: DdeMode = DdeMode.OFF): String =
    "Super resolution ${superResSummary(effectiveSuperRes, frameWidth, frameHeight)}${if (dde != DdeMode.OFF) " · DDE ${ddeSummary(dde, s.ddeStrengthPercent)}" else ""} · ${s.palette.label}${if (s.invertPalette) " (inverted)" else ""} · Denoise ${s.denoise.label}"

/** One-line summary under the "HUD & Overlays" row. */
fun hudSummary(s: AppSettings): String =
    "Scale bar ${onOff(s.showScaleBar)} · Isotherm ${onOff(s.isothermEnabled)} · Auto-hide ${s.hudTimeout.label}"

/** One-line summary under the "Capture & Media" row. [folderLabel] is the human description of the save folder. */
fun captureSummary(s: AppSettings, folderLabel: String): String =
    "$folderLabel · Overlays in media ${onOff(s.includeOverlaysInMedia)} · CSV every ${s.csvRate.label}"

/** One-line summary under the "File Access and Storage" row: permission state (Android only, null elsewhere) and the active save path. */
fun storageSummary(allFilesGranted: Boolean?, path: String): String =
    (allFilesGranted?.let { "All Files Access: ${if (it) "Granted" else "Not granted"} · " } ?: "") + path

/** The three Settings submenus, in root-menu order. Each returns to [Screen.SETTINGS] on Back. */
val settingsSubmenus: List<Screen> = listOf(Screen.SETTINGS_DISPLAY, Screen.SETTINGS_HUD, Screen.SETTINGS_CAPTURE)

@Composable
private fun Hint(text: String) = Text(text, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

// ---- 1. Display & GPU ------------------------------------------------------------------------------------------

@Composable
fun DisplaySettingsScreen(state: OpenIrState, hud: HudController) {
    val s = state.settings
    val caps = state.services.capabilities
    SubPage(state, hud, "Display & GPU", { state.screen = Screen.SETTINGS }) {
        // Pipeline order: temporal denoiser (CPU) -> detail enhancement -> super resolution -> fit to screen.
        Section(SettingsSections.DISPLAY_DENOISE)
        Text(SettingsCatalog.MIN_SPAN.title, fontSize = 13.sp, modifier = Modifier.padding(bottom = 2.dp).settingAnchor(SettingsCatalog.MIN_SPAN.id))
        Text("Keeps the color bar at least this wide while auto-ranging, so uniform surfaces don't amplify sensor noise into false detail. Locked spans stay exact.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
        ChoiceRow(com.openir.core.AutoSpan.PRESETS_C, s.minAutoSpanC, { com.openir.core.AutoSpan.label(s.unit, it) }) { s.minAutoSpanC = it }
        Text("Temporal denoising averages recent frames (motion-gated, no ghosting) to reveal faint heat signatures. Off keeps the live view instant.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
        SettingAnchor(SettingsCatalog.DENOISE) { ChoiceRow(com.openir.core.DenoiseMode.entries, s.denoise, { it.label }) { s.denoise = it } }

        Section(SettingsSections.DISPLAY_IMAGE)
        SettingAnchor(SettingsCatalog.DDE) { DetailEnhancementSetting(state) }

        Section(SettingsSections.DISPLAY_SUPER_RES)
        SettingAnchor(SettingsCatalog.SUPER_RES) { SuperResolutionSetting(state) }

        Section(SettingsSections.DISPLAY_SCALING)
        Hint("How the picture is enlarged to fit your screen. Auto suits most people. Crisp pixels shows the sensor's real pixels with no smoothing.")
        SettingAnchor(SettingsCatalog.SCALING) { ChoiceRow(ScalingMode.entries, s.scalingMode, { it.label }) { s.scalingMode = it } }
        if (caps.brightnessBoost) SwitchRow(SettingsCatalog.BRIGHTNESS, s.brightnessBoost) { s.brightnessBoost = it }

        Section(SettingsSections.DISPLAY_COLORMAP)
        SettingAnchor(SettingsCatalog.COLORMAP) { ColormapSetting(state) }
        SwitchRow(SettingsCatalog.INVERT, s.invertPalette) { s.invertPalette = it; state.render() }

        Section(SettingsSections.DISPLAY_ORIENTATION)
        Text("Rotate or mirror the image for right-angle USB-C adapters or an upside-down mount. Spots and taps follow the image.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
        SettingAnchor(SettingsCatalog.ROTATION) { ChoiceRow(com.openir.core.Rotation.entries, s.orientation.rotation, { "${it.degrees}°" }) { state.setOrientation(s.orientation.copy(rotation = it)) } }
        SwitchRow(SettingsCatalog.MIRROR_H, s.mirrorH) { state.setOrientation(s.orientation.copy(mirrorH = it)) }
        SwitchRow(SettingsCatalog.MIRROR_V, s.mirrorV) { state.setOrientation(s.orientation.copy(mirrorV = it)) }

        Section(SettingsSections.DISPLAY_VIEW)
        SwitchRow(SettingsCatalog.VIEW_3D, state.view3d) { state.view3d = it } // the same state the HUD 3D View button and the 3 hotkey flip

        Section(SettingsSections.DISPLAY_APPEARANCE)
        SettingAnchor(SettingsCatalog.THEME) { ChoiceRow(ThemeMode.entries, s.themeMode, { it.label }) { s.themeMode = it } }
    }
}

// ---- 2. HUD & Overlays -----------------------------------------------------------------------------------------

/** True when the connected camera declares gain switching and no recorded file is open: the same rule the HUD Gain button uses. */
@Composable
internal fun gainSwitchingAvailable(state: OpenIrState): Boolean {
    val status = state.camera.status.collectAsState().value
    return status.profile?.capabilities?.gainSwitching == true && state.playback == null
}

@Composable
fun HudSettingsScreen(state: OpenIrState, hud: HudController) {
    val s = state.settings
    SubPage(state, hud, "HUD & Overlays", { state.screen = Screen.SETTINGS }) {
        Section(SettingsSections.HUD_CONTROLS)
        Text(SettingsCatalog.HUD_TIMEOUT.title, fontSize = 13.sp, modifier = Modifier.padding(bottom = 2.dp).settingAnchor(SettingsCatalog.HUD_TIMEOUT.id))
        Hint("How long the buttons stay visible after you stop touching the screen or moving the mouse. Touch or move to bring them back.")
        ChoiceRow(HudTimeout.entries, s.hudTimeout, { it.label }) { s.hudTimeout = it }

        // These mirror the buttons on the main screen. Both sides read and write the same state, so a change on either side shows up on the other at once.
        Text(SettingsCatalog.MEASURING.title, fontSize = 13.sp, modifier = Modifier.padding(bottom = 2.dp).settingAnchor(SettingsCatalog.MEASURING.id))
        // Same state as the Spot / Line buttons on the HUD. The legacy S2 flow has no line tool, so Line is not offered there.
        ChoiceRow(com.openir.core.MeasureMode.entries.filter { it != com.openir.core.MeasureMode.LINE || !s.spot2Enabled }, state.measureMode, { it.label }) { state.setMeasureMode(it) }
        Hint(SettingsCatalog.MEASURING.summary)
        SwitchRow(SettingsCatalog.CLEAN_VIEW, s.cleanView) { s.cleanView = it }
        SwitchRow(SettingsCatalog.LOCK_SPAN, state.spanLockActive) { state.setSpanLockActive(it) }
        if (state.playback == null) SwitchRow(SettingsCatalog.BASELINE, state.baselineActive) { if (it != state.baselineActive) state.toggleBaseline() }
        if (gainSwitchingAvailable(state)) {
            Text(SettingsCatalog.GAIN.title, fontSize = 13.sp, modifier = Modifier.padding(bottom = 2.dp).settingAnchor(SettingsCatalog.GAIN.id))
            ChoiceRow(listOf(true, false), s.gainHigh, { if (it) "High Gain" else "Low Gain" }) { state.setGain(it) }
            Hint(SettingsCatalog.GAIN.summary)
        }

        if (state.services.capabilities.hotkeys) Hint("Keyboard shortcuts: Space photo · R record · N refresh image (NUC) · L lock span · B ΔT baseline · P next palette · H hide / show controls · 3 3D view. Full list in Controls & Help Guide.")

        Section(SettingsSections.HUD_READOUTS)
        Text(SettingsCatalog.UNIT.title, fontSize = 13.sp, modifier = Modifier.padding(bottom = 2.dp).settingAnchor(SettingsCatalog.UNIT.id))
        ChoiceRow(com.openir.core.TempUnit.entries, s.unit, { it.symbol }) { s.unit = it } // the same property the HUD °C / °F / K buttons write
        Hint(SettingsCatalog.UNIT.summary)
        SwitchRow(SettingsCatalog.PRECISE, s.preciseDecimals) { s.preciseDecimals = it }
        SwitchRow(SettingsCatalog.SCALE_BAR, s.showScaleBar) { s.showScaleBar = it }
        SwitchRow(SettingsCatalog.HISTOGRAM, s.showHistogram) { s.showHistogram = it }
        if (s.showHistogram) {
            SwitchRow(SettingsCatalog.HISTOGRAM_LOG, s.histogramLog) { s.histogramLog = it }
        }
        SwitchRow(SettingsCatalog.CENTER_SPOT, s.showCenterSpot) { s.showCenterSpot = it }
        SwitchRow(SettingsCatalog.HOT_SPOT, s.showHotSpot) { s.showHotSpot = it }
        SwitchRow(SettingsCatalog.COLD_SPOT, s.showColdSpot) { s.showColdSpot = it }
        SwitchRow(SettingsCatalog.SPOT2, s.spot2Enabled) { s.spot2Enabled = it; if (!it) state.dismissSpot2() }
        Hint("Spot meters: choose Spot above or tap Spot in the bottom bar, then tap the image to place up to 5 spots (drag to move, tap one to remove) or drag a box for min / max / average. With the S2 switch on, you get the classic two-spot S1 / S2 mode with ΔT instead.")

        Section(SettingsSections.HUD_ISOTHERM)
        SwitchRow(SettingsCatalog.ISOTHERM, s.isothermEnabled) { s.isothermEnabled = it }
        if (s.isothermEnabled) {
            ChoiceRow(com.openir.core.IsothermMode.entries, s.isothermMode, { it.label }) { s.isothermMode = it }
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("${s.isothermMode.label} ${s.unit.format(s.isothermThresholdC, 1)}", Modifier.weight(1f), fontSize = 14.sp)
        listOf(-5.0, -1.0, 1.0, 5.0).forEach { d ->
            OutlinedButton({ s.isothermThresholdC = com.openir.core.Isotherm.step(s.isothermThresholdC, s.unit, d) }, shape = RoundedCornerShape(2.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp)) { Text(if (d > 0) "+${d.toInt()}" else "${d.toInt()}", fontSize = 13.sp) }
        }
            }
            ChoiceRow(com.openir.core.IsothermColor.entries, s.isothermColor, { it.label }) { s.isothermColor = it }
        }

        Section(SettingsSections.HUD_ALARMS)
        SwitchRow(SettingsCatalog.ALARM_HIGH, s.alarmHighEnabled) { s.alarmHighEnabled = it }
        if (s.alarmHighEnabled) ThresholdRow("Alert above", s.alarmHighC, s.unit) { s.alarmHighC = it }
        SwitchRow(SettingsCatalog.ALARM_LOW, s.alarmLowEnabled) { s.alarmLowEnabled = it }
        if (s.alarmLowEnabled) ThresholdRow("Alert below", s.alarmLowC, s.unit) { s.alarmLowC = it }
        SwitchRow(SettingsCatalog.ALARM_SOUND, s.alarmSound) { s.alarmSound = it }
        if (state.visible.available) {
            Section("Visible-light camera")
            SettingAnchor(SettingsCatalog.VISIBLE_CAMERA) { PipSettings(state) }
        }
    }
}

// ---- 3. Capture & Media ----------------------------------------------------------------------------------------

@Composable
fun CaptureSettingsScreen(state: OpenIrState, hud: HudController) {
    val s = state.settings
    SubPage(state, hud, "Capture & Media", { state.screen = Screen.SETTINGS }) {
        Section(SettingsSections.CAPTURE_PHOTOS)
        SwitchRow(SettingsCatalog.OVERLAYS_IN_MEDIA, s.includeOverlaysInMedia) { s.includeOverlaysInMedia = it }
        SwitchRow(SettingsCatalog.RAW_SIDECAR, s.saveRawSidecar) { s.saveRawSidecar = it }
        SwitchRow(SettingsCatalog.RADIOMETRIC_JSON, s.saveRadiometricJson) { s.saveRadiometricJson = it }
        SwitchRow(SettingsCatalog.PROMPT_RENAME, s.promptRename) { s.promptRename = it }

        Text("Look back at a photo or video you saved earlier and measure it—no camera needed. Only captures saved with “saving for playback” turned on can be opened. Video playback files are large, so they use noticeably more storage than the video alone.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
        OutlinedButton({ state.playbackPicker = true }, Modifier.padding(top = 4.dp), shape = RoundedCornerShape(2.dp)) { Text("Open a Saved Capture for Playback…") }
        Text("Playback needs the same fast, solid-state storage. Slower storage, such as SD cards, USB drives, hard drives, or network shares, can't keep up with frame-by-frame reads, so stuttering or failed playback from them is expected and comes from the storage, not from OpenIR. Copy your files to fast internal storage before opening them.",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

        if (state.services.videoEncoder != null) {
            Section(SettingsSections.CAPTURE_MODE)
            Text(SettingsCatalog.CAPTURE_MODE_ENTRY.title, fontSize = 13.sp, modifier = Modifier.padding(bottom = 2.dp).settingAnchor(SettingsCatalog.CAPTURE_MODE_ENTRY.id))
            ChoiceRow(listOf(false, true), s.captureVideo, { if (it) "Record video" else "Take photo" }) { s.captureVideo = it } // same setting as the HUD Photo / Video buttons
            Hint(SettingsCatalog.CAPTURE_MODE_ENTRY.summary)
        }

        Section(SettingsSections.CAPTURE_VIDEO)
        SwitchRow(SettingsCatalog.RECORD_RADIOMETRIC, s.recordRadiometric) { s.recordRadiometric = it }
        if (state.services.microphone != null) {
            SwitchRow(SettingsCatalog.RECORD_AUDIO, s.recordAudio) { s.recordAudio = it }
            Text("Adds the default microphone to saved videos. Android asks for permission when you start recording. If the microphone is unavailable or permission is denied, the video is saved without sound.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        Section(SettingsSections.CAPTURE_CSV)
        Text("Log CSV on the main screen saves the center, max, and min temperature over time to the CSV/ folder inside your save folder—a tiny alternative to video. Sample every:", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
        SettingAnchor(SettingsCatalog.CSV_RATE) { ChoiceRow(com.openir.core.CsvRate.entries, s.csvRate, { it.label }) { s.csvRate = it } }
    }
}

/** Subtitle under the Detail Enhancement (DDE) strength slider. */
const val DDE_SUBTITLE = "Boosts subtle trace and component contrast without affecting spot or ROI temperatures"

/**
 * Colormaps grouped by [PaletteGroup], as wrapping swatch chips (no fixed column count, so nothing clips at 250% DPI). The star beside
 * a chip puts that palette in the palette-cycle hotkey (`P`) / color-bar-tap cycle; the last favourite cannot be removed.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColormapSetting(state: OpenIrState) {
    val s = state.settings
    val favorites = s.paletteFavorites
    val rect = RoundedCornerShape(2.dp)
    Hint("Tap a colormap to use it. ★ adds it to the palette cycle—press the P key on a keyboard, or tap the color bar on any device.")
    PaletteGroup.entries.forEach { group ->
        Text(group.label, Modifier.padding(top = 8.dp, bottom = 4.dp), fontSize = 13.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Palette.inGroup(group).forEach { p ->
                val sel = s.palette == p
                val brush = remember(p, s.invertPalette) { paletteBrush(p, s.invertPalette) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier.heightIn(min = 48.dp)
                            .background(if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant, rect)
                            .clickable { s.palette = p; state.render() }.padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(width = 44.dp, height = 14.dp).background(brush, RoundedCornerShape(2.dp)))
                        Spacer(Modifier.size(8.dp))
                        Text(p.label, fontSize = 13.sp, maxLines = 1, color = if (sel) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    val fav = p in favorites
                    Box(Modifier.size(40.dp).clickable { s.togglePaletteFavorite(p) }, contentAlignment = Alignment.Center) {
                        Text(if (fav) "★" else "☆", fontSize = 18.sp, color = if (fav) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

/** Detail Enhancement (DDE): Off / CPU / GPU selector plus a 0-100 % strength slider in steps of 5 % (enabled while DDE is on). */
@Composable
private fun DetailEnhancementSetting(state: OpenIrState) {
    DetailEnhancementModeSetting(state)
    val on = state.ddeMode != DdeMode.OFF
    val pct = state.settings.ddeStrengthPercent
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Strength", Modifier.weight(1f), fontSize = 15.sp)
        Text("$pct%", fontSize = 14.sp, color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f))
    }
    androidx.compose.material3.Slider(
        value = pct.toFloat(), onValueChange = { state.setDdeStrength(it.toInt()) }, enabled = on,
        valueRange = 0f..DetailEnhance.MAX_PERCENT.toFloat(), steps = DetailEnhance.MAX_PERCENT / DetailEnhance.STEP_PERCENT - 1,
    )
    Hint(DDE_SUBTITLE)
}

// ---- File Access and Storage -----------------------------------------------------------------------------------

/** Settings → File Access and Storage: permission status, the active save path and the Change Save Folder action. */
@Composable
fun StorageSettingsScreen(state: OpenIrState, hud: HudController, onPickFolder: () -> Unit) {
    val s = state.settings
    val path = state.services.storage.describe(s.photoFolder, FileKind.DATA)
    SubPage(state, hud, "File Access and Storage", { state.screen = Screen.SETTINGS }) {
        Section(SettingsSections.STORAGE_LOCATION)
        SettingAnchor(SettingsCatalog.SAVE_FOLDER) {
            Text(if (s.photoFolder == null) "Using the default folder" else "Using a folder you chose", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(path, Modifier.padding(vertical = 4.dp), fontSize = 16.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.material3.Button(onPickFolder, shape = RoundedCornerShape(4.dp)) { Text("Change Save Folder") }
                if (s.photoFolder != null) androidx.compose.material3.TextButton({ s.photoFolder = null; state.toast = "Save folder: " + state.services.storage.describe(null, FileKind.DATA) }, shape = RoundedCornerShape(2.dp)) { Text("Use default") }
            }
        }
        Hint("OpenIR creates Photos/, Videos/, CSV/, and Diagnostics/ folders inside this one. Pick any internal folder, microSD card, USB drive, or network share—you can create a new folder right in the picker.")
        Hint(com.openir.platform.FriendlyMessages.SLOW_STORAGE_WARNING)

        Section(SettingsSections.STORAGE_ACCESS)
        val access = state.services.allFilesAccess
        if (access == null) {
            Hint("No special permission is needed on this device—OpenIR can save your files to any folder you pick.")
        } else {
            val ok = state.allFilesGranted
            SettingAnchor(SettingsCatalog.ALL_FILES) {
                androidx.compose.material3.Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(4.dp), color = if (ok) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.errorContainer) {
                    androidx.compose.foundation.layout.Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("All Files Access: ${if (ok) "Granted" else "Not granted"}", fontSize = 16.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                        Text(
                            if (ok) "Your files are saved in /OpenIR on internal storage by default."
                            else "Without it, your files are saved in Downloads/OpenIR with the same folder layout (photos, videos, CSV, and logs). Grant access to use /OpenIR on internal storage instead.",
                            fontSize = 13.sp,
                        )
                        if (!ok) androidx.compose.material3.Button(access::request, Modifier.fillMaxWidth(), shape = RoundedCornerShape(4.dp)) { Text("Grant All Files Access") }
                    }
                }
            }
        }
    }
}
